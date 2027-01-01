package com.typographust.font;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.SfntBuilder;
import com.typographust.font.io.TableSource;
import com.typographust.font.io.TempStore;
import com.typographust.font.outline.CompactGlyph;
import com.typographust.font.outline.GlyfGlyphReader;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.table.NameCodec;
import com.typographust.font.table.VariableFontReader;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Streaming exporter that flattens every named instance directly from a built variable {@code .ttf}
 * one instance at a time and streams each static {@code .ttf} straight into a {@code STORED} ZIP.
 * <p>
 * Keeps peak heap constant (< 20 MB) even when exporting 18 giant CJK static fonts.
 */
public final class StaticZipWriter {
    private static final int STREAM_BUF = 64 * 1024;
    private static final Set<String> RIBBI = Set.of("Regular", "Bold");
    private static final List<String> VF_ONLY_TABLES = List.of(
            "fvar", "gvar", "avar", "cvar", "HVAR", "VVAR", "MVAR", "STAT", "DSIG"
    );

    private record WidthEntry(double wdth, int os2Class) {}

    private static final List<WidthEntry> WIDTH_TABLE = List.of(
            new WidthEntry(50, 1), new WidthEntry(62.5, 2), new WidthEntry(75, 3),
            new WidthEntry(87.5, 4), new WidthEntry(100, 5), new WidthEntry(112.5, 6),
            new WidthEntry(125, 7), new WidthEntry(150, 8), new WidthEntry(200, 9)
    );

    private StaticZipWriter() {}

    public record Progress(int current, int total, String styleName) {}

    /**
     * Flattens all {@code options.instances()} from {@code variableFontPath} into {@code outputZip}.
     * Uses exact {@code gvar} delta summation so every static matches the variable font pixel-for-pixel.
     */
    public static int exportFromVariableFont(
            Path variableFontPath,
            SourceFont source,
            FontBuilder.BuildOptions options,
            Path outputZip,
            TempStore tempStore,
            BooleanSupplier cancelled,
            Consumer<Progress> onProgress) throws IOException {
        return exportFromVariableFont(variableFontPath, source, options, null, outputZip, tempStore, cancelled, onProgress);
    }

    public static int exportFromVariableFont(
            Path variableFontPath,
            SourceFont source,
            FontBuilder.BuildOptions options,
            String fileNamePrefix,
            Path outputZip,
            TempStore tempStore,
            BooleanSupplier cancelled,
            Consumer<Progress> onProgress) throws IOException {
        List<AxisModels.AxisDef> axes = options.axes();
        List<AxisModels.NamedInstance> instances = options.instances();
        if (instances == null || instances.isEmpty()) {
            throw new IllegalArgumentException("No named instances to export.");
        }

        String family = (options.familyName() == null || options.familyName().isBlank())
                ? source.familyName()
                : options.familyName().trim();
        String psFamily = NameCodec.postScriptSafe(family.replaceAll("\\s+", ""));
        String entryPrefix = (fileNamePrefix == null || fileNamePrefix.isBlank())
                ? psFamily
                : fileNamePrefix.trim().replaceFirst("(?i)\\.ttf$", "").replaceAll("[\\\\/:*?\"<>|]", "");
        if (entryPrefix.isBlank()) entryPrefix = psFamily;
        Set<String> usedNames = new HashSet<>();

        int italIdx = indexOfTag(axes, "ital");
        int slntIdx = indexOfTag(axes, "slnt");
        int wghtIdx = indexOfTag(axes, "wght");
        int wdthIdx = indexOfTag(axes, "wdth");

        Path singleStaticTmp = tempStore.newTempFile("static-inst", ".ttf");
        Path glyfTmp = tempStore.newTempFile("static-glyf", ".bin");
        Path hmtxTmp = tempStore.newTempFile("static-hmtx", ".bin");

        // Open VariableFontReader WITHOUT deleting variableFontPath on close (use non-deleting view)
        try (TempStore readerTemp = new TempStore("typographust4j-static-read-")) {
            Path vfLink = readerTemp.newTempFile("vf-src", ".ttf");
            Files.copy(variableFontPath, vfLink, java.nio.file.StandardCopyOption.REPLACE_EXISTING);

            try (VariableFontReader reader = new VariableFontReader(vfLink, readerTemp, 16);
                 ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(
                         Files.newOutputStream(outputZip, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING),
                         STREAM_BUF))) {
                zos.setMethod(ZipOutputStream.STORED);

                Map<String, TableSource> baseTables = com.typographust.font.container.FontContainerReader
                        .open(vfLink, readerTemp).getFirst().tables();
                int numGlyphs = reader.metrics.numGlyphs();
                byte[] copyBuf = new byte[STREAM_BUF];
                CompactGlyph glyph = new CompactGlyph();
                com.typographust.font.io.BinaryWriter gw = new com.typographust.font.io.BinaryWriter(2048);
                int[] box = new int[4];
                byte[] hmtxEntry = new byte[4];

                for (int idx = 0; idx < instances.size(); idx++) {
                    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                        throw new CancellationException("Static export cancelled.");
                    }

                    AxisModels.NamedInstance inst = instances.get(idx);
                    String style = (inst.name() == null || inst.name().isBlank()) ? "Regular" : inst.name().trim();
                    if (onProgress != null) onProgress.accept(new Progress(idx + 1, instances.size(), style));

                    double[] coords = new double[axes.size()];
                    double[] norm = new double[axes.size()];
                    for (int a = 0; a < axes.size(); a++) {
                        AxisModels.AxisDef axis = axes.get(a);
                        coords[a] = AxisModels.clampAxis(axis, inst.coords().getOrDefault(axis.tag(), axis.def()));
                        norm[a] = AxisModels.normalize(axis, coords[a]);
                    }

                    boolean italic = source.italic()
                            || style.toLowerCase().contains("italic")
                            || style.toLowerCase().contains("oblique")
                            || (italIdx >= 0 && coords[italIdx] >= 0.5)
                            || (slntIdx >= 0 && coords[slntIdx] != axes.get(slntIdx).def());

                    String weightPart = style.replaceAll("(?i)\\s*(italic|oblique)\\s*", "").trim();
                    if (weightPart.isEmpty()) weightPart = "Regular";
                    boolean isBold = "Bold".equals(weightPart);

                    // Flatten every glyph into temp glyf/hmtx files
                    long[] locaOffsets = new long[numGlyphs + 1];
                    long glyfPos = 0;
                    int maxPoints = 0;
                    int maxContours = 0;
                    int advMax = 0;
                    int minLsb = Integer.MAX_VALUE;
                    int minRsb = Integer.MAX_VALUE;
                    int xMaxExtent = Integer.MIN_VALUE;
                    double xMin = Double.POSITIVE_INFINITY;
                    double yMin = Double.POSITIVE_INFINITY;
                    double xMax = Double.NEGATIVE_INFINITY;
                    double yMax = Double.NEGATIVE_INFINITY;

                    try (OutputStream glyfOut = new BufferedOutputStream(
                                 Files.newOutputStream(glyfTmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING),
                                 STREAM_BUF);
                         OutputStream hmtxOut = new BufferedOutputStream(
                                 Files.newOutputStream(hmtxTmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING),
                                 STREAM_BUF)) {
                        for (int gid = 0; gid < numGlyphs; gid++) {
                            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                                throw new CancellationException("Static export cancelled.");
                            }
                            reader.instantiateGlyph(gid, norm, glyph);
                            int n = glyph.pointCount;

                            locaOffsets[gid] = glyfPos;
                            gw.reset();
                            GlyfGlyphReader.writeGlyph(glyph, gw);
                            if (gw.length() > 0) {
                                gw.pad(4);
                                glyfOut.write(gw.buffer(), 0, gw.length());
                                glyfPos += gw.length();
                            }

                            glyph.bounds(box);
                            int lsb = n > 0 ? box[0] : glyph.lsb;
                            int adv = Math.max(0, glyph.advance);
                            hmtxEntry[0] = (byte) ((adv >>> 8) & 0xFF);
                            hmtxEntry[1] = (byte) (adv & 0xFF);
                            hmtxEntry[2] = (byte) ((lsb >>> 8) & 0xFF);
                            hmtxEntry[3] = (byte) (lsb & 0xFF);
                            hmtxOut.write(hmtxEntry);

                            if (adv > advMax) advMax = adv;
                            if (n > 0) {
                                int inkW = box[2] - box[0];
                                if (lsb < minLsb) minLsb = lsb;
                                int rsb = adv - (lsb + inkW);
                                if (rsb < minRsb) minRsb = rsb;
                                if (lsb + inkW > xMaxExtent) xMaxExtent = lsb + inkW;
                                if (box[0] < xMin) xMin = box[0];
                                if (box[1] < yMin) yMin = box[1];
                                if (box[2] > xMax) xMax = box[2];
                                if (box[3] > yMax) yMax = box[3];
                                if (n > maxPoints) maxPoints = n;
                                if (glyph.contourCount > maxContours) maxContours = glyph.contourCount;
                            }
                        }
                        locaOffsets[numGlyphs] = glyfPos;
                    }

                    // Assemble single static SFNT
                    Map<String, TableSource> tables = new LinkedHashMap<>(baseTables);
                    for (String tag : VF_ONLY_TABLES) tables.remove(tag);

                    tables.put("glyf", new TableSource.FileSlice(readerTemp.openRead(glyfTmp), 0, glyfPos));
                    tables.put("hmtx", new TableSource.FileSlice(readerTemp.openRead(hmtxTmp), 0, numGlyphs * 4L));

                    com.typographust.font.io.BinaryWriter loca = new com.typographust.font.io.BinaryWriter((numGlyphs + 1) * 4);
                    for (int i = 0; i <= numGlyphs; i++) loca.u32(locaOffsets[i]);
                    tables.put("loca", new TableSource.MemoryBytes(loca.toBytes()));

                    byte[] hhea = baseTables.get("hhea").readSlice(0, (int) baseTables.get("hhea").length());
                    putU16(hhea, 10, advMax);
                    putI16(hhea, 12, minLsb == Integer.MAX_VALUE ? 0 : minLsb);
                    putI16(hhea, 14, minRsb == Integer.MAX_VALUE ? 0 : minRsb);
                    putI16(hhea, 16, xMaxExtent == Integer.MIN_VALUE ? 0 : xMaxExtent);
                    putU16(hhea, 34, numGlyphs);
                    tables.put("hhea", new TableSource.MemoryBytes(hhea));

                    com.typographust.font.io.BinaryWriter maxp = new com.typographust.font.io.BinaryWriter(32);
                    maxp.u32(0x00010000).u16(numGlyphs)
                            .u16(Math.min(0xFFFF, maxPoints)).u16(Math.min(0xFFFF, maxContours))
                            .u16(0).u16(0).u16(1);
                    for (int i = 0; i < 8; i++) maxp.u16(0);
                    tables.put("maxp", new TableSource.MemoryBytes(maxp.toBytes()));

                    byte[] head = baseTables.get("head").readSlice(0, 54);
                    if (!Double.isFinite(xMin)) xMin = yMin = xMax = yMax = 0;
                    putI16(head, 36, clampI16(xMin));
                    putI16(head, 38, clampI16(yMin));
                    putI16(head, 40, clampI16(xMax));
                    putI16(head, 42, clampI16(yMax));
                    putI16(head, 50, 1);

                    int macStyle = new BinaryReader(head, 44).u16() & ~0x0003;
                    if (isBold) macStyle |= 0x0001;
                    if (italic) macStyle |= 0x0002;
                    putU16(head, 44, macStyle);
                    tables.put("head", new TableSource.MemoryBytes(head));

                    TableSource os2Src = baseTables.get("OS/2");
                    if (os2Src != null) {
                        byte[] os2 = os2Src.readAll(64 * 1024);
                        if (wghtIdx >= 0 && os2.length >= 6) {
                            putU16(os2, 4, (int) Math.round(Math.min(1000, Math.max(1, coords[wghtIdx]))));
                        }
                        if (wdthIdx >= 0 && os2.length >= 8) {
                            putU16(os2, 6, widthClass(coords[wdthIdx]));
                        }
                        if (os2.length >= 64) {
                            int fs = new BinaryReader(os2, 62).u16() & ~(0x0001 | 0x0020 | 0x0040);
                            if (italic) fs |= 0x0001;
                            if (isBold) fs |= 0x0020;
                            if (!italic && !isBold) fs |= 0x0040;
                            putU16(os2, 62, fs);
                        }
                        tables.put("OS/2", new TableSource.MemoryBytes(os2));
                    }

                    // Dual naming model: Typographic (16/17) + legacy RIBBI (1/2)
                    String legacyFamily = RIBBI.contains(weightPart) ? family : family + " " + weightPart;
                    String legacyStyle;
                    if (RIBBI.contains(weightPart)) {
                        String s = ((isBold ? "Bold " : "") + (italic ? "Italic" : "")).trim();
                        legacyStyle = s.isEmpty() ? "Regular" : s;
                    } else {
                        legacyStyle = italic ? "Italic" : "Regular";
                    }

                    String basePsStyle = NameCodec.postScriptSafe(style.replaceAll("\\s+", ""));
                    String psStyle = basePsStyle;
                    for (int suffix = 2; usedNames.contains(psStyle.toLowerCase()); suffix++) {
                        psStyle = basePsStyle + suffix;
                    }
                    usedNames.add(psStyle.toLowerCase());

                    Map<Integer, String> nameMap = new LinkedHashMap<>();
                    nameMap.put(1, legacyFamily);
                    nameMap.put(2, legacyStyle);
                    nameMap.put(3, family + " " + style + "; " + source.version());
                    nameMap.put(4, family + " " + style);
                    nameMap.put(5, source.version());
                    nameMap.put(6, psFamily + "-" + psStyle);
                    nameMap.put(16, family);
                    nameMap.put(17, style);
                    tables.put("name", new TableSource.MemoryBytes(NameCodec.build(nameMap)));

                    long staticSize = SfntBuilder.writeTo(tables, singleStaticTmp);
                    // Close cached read channels on temp glyf/hmtx before next iteration overwrites them
                    readerTemp.deleteTemp(glyfTmp);
                    readerTemp.deleteTemp(hmtxTmp);

                    // Compute CRC32 streaming, then write STORED entry straight into ZIP
                    String entryName = entryPrefix + "-" + psStyle + ".ttf";
                    CRC32 crc = new CRC32();
                    try (InputStream in = Files.newInputStream(singleStaticTmp)) {
                        int n;
                        while ((n = in.read(copyBuf)) != -1) crc.update(copyBuf, 0, n);
                    }
                    ZipEntry ze = new ZipEntry(entryName);
                    ze.setMethod(ZipEntry.STORED);
                    ze.setSize(staticSize);
                    ze.setCompressedSize(staticSize);
                    ze.setCrc(crc.getValue());
                    zos.putNextEntry(ze);
                    try (InputStream in = Files.newInputStream(singleStaticTmp)) {
                        int n;
                        while ((n = in.read(copyBuf)) != -1) zos.write(copyBuf, 0, n);
                    }
                    zos.closeEntry();
                    Files.deleteIfExists(singleStaticTmp);
                }
                return instances.size();
            }
        } finally {
            tempStore.deleteTemp(singleStaticTmp);
            tempStore.deleteTemp(glyfTmp);
            tempStore.deleteTemp(hmtxTmp);
        }
    }

    private static int indexOfTag(List<AxisModels.AxisDef> axes, String tag) {
        for (int i = 0; i < axes.size(); i++) {
            if (axes.get(i).tag().equals(tag)) return i;
        }
        return -1;
    }

    private static int widthClass(double wdth) {
        WidthEntry best = WIDTH_TABLE.get(4);
        for (WidthEntry e : WIDTH_TABLE) {
            if (Math.abs(e.wdth() - wdth) < Math.abs(best.wdth() - wdth)) best = e;
        }
        return best.os2Class();
    }

    private static int clampI16(double v) {
        return (int) Math.max(-32768, Math.min(32767, Math.round(v)));
    }

    private static void putU16(byte[] arr, int offset, int v) {
        arr[offset] = (byte) ((v >>> 8) & 0xFF);
        arr[offset + 1] = (byte) (v & 0xFF);
    }

    private static void putI16(byte[] arr, int offset, int v) {
        putU16(arr, offset, v);
    }
}
