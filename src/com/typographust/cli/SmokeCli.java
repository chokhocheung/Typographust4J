package com.typographust.cli;

import com.typographust.font.DrawnFace;
import com.typographust.font.FaceRole;
import com.typographust.font.FamilyAssembler;
import com.typographust.font.FontBuilder;
import com.typographust.font.SourceFace;
import com.typographust.font.SourceFont;
import com.typographust.font.container.FontContainerReader;
import com.typographust.font.container.RawFace;
import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.SfntBuilder;
import com.typographust.font.io.TableSource;
import com.typographust.font.io.TempStore;
import com.typographust.font.outline.CompactGlyph;
import com.typographust.font.outline.FontMetrics;
import com.typographust.font.outline.GlyfGlyphReader;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.synthesis.Deformation;
import com.typographust.font.table.CmapParser;
import com.typographust.font.table.NameCodec;
import com.typographust.font.table.PostCodec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Headless CLI smoke test supporting M1 (inspect / round-trip), M2 (single synthetic VF),
 * and M5 (multi-face family with drawn + corner masters + CFF/CFF2).
 *
 * <pre>
 *   SmokeCli &lt;input&gt;                                       # inspect only
 *   SmokeCli &lt;input1&gt; [input2 ...] &lt;output-vf.ttf&gt;         # build variable TTF + verify
 *   SmokeCli --roundtrip &lt;input&gt; &lt;output.ttf&gt;              # raw SFNT round-trip
 * </pre>
 */
public final class SmokeCli {
    private SmokeCli() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: SmokeCli [--roundtrip] <input...> [output.ttf]");
            System.exit(1);
        }

        boolean roundtrip = "--roundtrip".equals(args[0]);
        int startIdx = roundtrip ? 1 : 0;
        if (startIdx >= args.length) {
            System.err.println("Missing input file.");
            System.exit(1);
        }

        Runtime rt = Runtime.getRuntime();
        try (TempStore temp = new TempStore("typographust4j-cli-")) {
            if (args.length - startIdx == 1) {
                Path input = Path.of(args[startIdx]);
                List<RawFace> rawFaces = FontContainerReader.open(input, temp);
                System.out.printf("Opened %s (%d face%s)%n",
                        input.getFileName(), rawFaces.size(), rawFaces.size() == 1 ? "" : "s");
                for (RawFace raw : rawFaces) inspectFace(raw, rt);
                return;
            }

            Path output = Path.of(args[args.length - 1]);
            List<Path> inputs = new ArrayList<>();
            for (int i = startIdx; i < args.length - 1; i++) inputs.add(Path.of(args[i]));

            if (roundtrip) {
                RawFace first = FontContainerReader.open(inputs.getFirst(), temp).getFirst();
                long w0 = System.nanoTime();
                long bytes = SfntBuilder.writeTo(first.tables(), output);
                System.out.printf("Round-tripped -> %s (%d bytes) in %.1f ms%n",
                        output, bytes, elapsedMs(w0));
                verifySfntChecksums(output);
                return;
            }

            List<SourceFace> loaded = new ArrayList<>();
            try {
                for (Path p : inputs) {
                    for (RawFace rf : FontContainerReader.open(p, temp)) {
                        loaded.add(SourceFace.read(rf, p));
                    }
                }

                long a0 = System.nanoTime();
                SourceFont source = FamilyAssembler.assembleFamily(loaded, FamilyAssembler.FamilyChoice.defaults());
                System.out.printf(
                        "Source: %s / %s [%s] · %d glyphs · %d upem · weight=%.0f (%s, stem=%.1fu) · assembled in %.1f ms%n",
                        source.familyName(), source.subfamilyName(), source.format(),
                        source.metrics().numGlyphs(), source.metrics().unitsPerEm(),
                        source.shape().weight(), source.stemProfile().kind(), source.shape().stem(),
                        elapsedMs(a0));

                for (FaceRole role : source.roles()) {
                    SourceFace f = loaded.stream().filter(x -> x.id.equals(role.id())).findFirst().orElse(null);
                    String detail = switch (role) {
                        case FaceRole.Default _ -> "default";
                        case FaceRole.Master m -> m.drawn() + "/" + m.total() + " mapped";
                        case FaceRole.Excluded x -> x.reason();
                    };
                    System.out.printf("  %-8s %-18s w%.0f%s · %s%n",
                            role.getClass().getSimpleName().toLowerCase(),
                            f != null ? f.label() : "?",
                            role.weight(), role.italic() ? " italic" : "", detail);
                }
                for (String n : source.notes()) System.out.println("  note: " + n);

                List<AxisModels.AxisDef> axes = new ArrayList<>();
                List<AxisModels.CornerMaster> corners;
                if (!source.drawn().isEmpty()) {
                    List<AxisModels.DrawnStyle> styles = source.drawn().stream()
                            .map(d -> new AxisModels.DrawnStyle(d.id(), d.weight(), d.italic(), d.italicAngle(), d.shape()))
                            .toList();
                    AxisModels.FamilyAxes fa = AxisModels.makeFamilyAxes(source.shape(), styles, source.italic());
                    axes.addAll(fa.axes());
                    corners = fa.corners();
                } else {
                    axes.add(AxisModels.makeAxis("wght", source.shape()));
                    axes.add(AxisModels.makeAxis("slnt", source.shape()));
                    corners = List.of();
                }

                AxisModels.AxisDef wdth = AxisModels.makeAxis("wdth", source.shape());
                List<AxisModels.AxisStop> wdthStops = new ArrayList<>(wdth.stops());
                wdthStops.add(AxisModels.makeStop(112, Deformation.IDENTITY.withWidthScale(1.05).withWeight(12)));
                wdthStops.sort(Comparator.comparingDouble(AxisModels.AxisStop::at));
                axes.add(new AxisModels.AxisDef(
                        wdth.id(), wdth.tag(), wdth.name(), wdth.min(), wdth.def(), wdth.max(), wdth.hidden(), wdthStops));
                axes.add(AxisModels.makeAxis("opsz", source.shape()));
                axes.add(AxisModels.makeAxis("GRAD", source.shape()));

                for (AxisModels.AxisDef a : axes) {
                    String stops = a.stops().stream()
                            .map(s -> formatCoord(s.at()) + (s.faceId() != null ? "*" : ""))
                            .reduce((x, y) -> x + " " + y)
                            .orElse("(none)");
                    System.out.printf("  axis %-4s %s–%s–%s: %s%n",
                            a.tag(), formatCoord(a.min()), formatCoord(a.def()), formatCoord(a.max()), stops);
                }
                for (AxisModels.CornerMaster c : corners) {
                    System.out.println("  corner: " + c.coords());
                }

                List<AxisModels.NamedInstance> instances = AxisModels.defaultInstances(axes, source.italic());
                FontBuilder.BuildOptions opts = new FontBuilder.BuildOptions(
                        source.familyName() + " VF", axes, instances, corners);

                long b0 = System.nanoTime();
                FontBuilder.BuildResult result = FontBuilder.buildVariableFont(source, opts, output, temp);
                long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
                long maxMb = rt.maxMemory() / (1024 * 1024);
                System.out.printf("Built %s (%,d bytes, %d masters + default, %d instances) in %.1f ms%n",
                        output.getFileName(), result.fileSize(), result.masterCount(), instances.size(), elapsedMs(b0));
                if (result.drawnMatchCounts() != null) {
                    for (int i = 0; i < source.drawn().size(); i++) {
                        DrawnFace d = source.drawn().get(i);
                        System.out.printf("  drawn match: %-18s %d/%d glyphs aligned (%.1f%%)%n",
                                d.label(), result.drawnMatchCounts()[i], source.metrics().numGlyphs(),
                                100.0 * result.drawnMatchCounts()[i] / Math.max(1, source.metrics().numGlyphs()));
                    }
                }
                System.out.printf("Heap status: used=%d MB / max=%d MB%n", usedMb, maxMb);
                for (String w : result.warnings()) System.out.println("  warning: " + w);

                verifySfntChecksums(output);
                verifyVariableTables(output, temp, axes.size(), result.masterCount());
            } finally {
                for (SourceFace f : loaded) f.close();
            }
        }
    }

    private static void inspectFace(RawFace face, Runtime rt) throws IOException {
        Map<String, TableSource> tables = face.tables();
        FontMetrics metrics = GlyfGlyphReader.readMetrics(tables);
        List<NameCodec.NameRecord> names = NameCodec.parse(tables.get("name"));
        String family = orDash(NameCodec.getName(names, 16), NameCodec.getName(names, 1));
        String subfamily = orDash(NameCodec.getName(names, 17), NameCodec.getName(names, 2));
        Map<Integer, Integer> cmap = CmapParser.parse(tables.get("cmap"));
        String[] postNames = PostCodec.parseNames(tables.get("post"), metrics.numGlyphs());
        double italicAngle = PostCodec.italicAngle(tables.get("post"));

        System.out.printf("%n--- Face %d/%d [%s] ---%n", face.index() + 1, face.count(), face.format());
        System.out.printf("  Family:  %s / %s%n", family, subfamily);
        System.out.printf("  Metrics: upem=%d, glyphs=%d, asc=%d, desc=%d%n",
                metrics.unitsPerEm(), metrics.numGlyphs(), metrics.ascender(), metrics.descender());
        System.out.printf("  Cmap:    %d code points, Post names=%s, italicAngle=%.2f deg%n",
                cmap.size(), postNames == null ? "none" : String.valueOf(postNames.length), italicAngle);
        if (face.outlines() == RawFace.Outlines.GLYF) {
            long s0 = System.nanoTime();
            int nonEmpty = 0;
            CompactGlyph scratch = new CompactGlyph();
            try (GlyfGlyphReader reader = new GlyfGlyphReader(tables)) {
                for (int gid = 0; gid < reader.numGlyphs(); gid++) {
                    reader.readGlyph(gid, scratch);
                    if (scratch.pointCount > 0) nonEmpty++;
                }
            }
            long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
            System.out.printf("  Glyf:    %d/%d non-empty in %.1f ms (heap used=%d MB)%n",
                    nonEmpty, metrics.numGlyphs(), elapsedMs(s0), usedMb);
        }
    }

    private static void verifyVariableTables(Path vfPath, TempStore temp, int expectedAxes, int expectedMasters)
            throws IOException {
        RawFace vf = FontContainerReader.open(vfPath, temp).getFirst();
        Map<String, TableSource> tables = vf.tables();

        TableSource fvar = tables.get("fvar");
        TableSource gvar = tables.get("gvar");
        TableSource stat = tables.get("STAT");
        if (fvar == null || gvar == null || stat == null) {
            throw new IllegalStateException("Missing required VF table (fvar/gvar/STAT).");
        }

        BinaryReader fr = new BinaryReader(fvar.readSlice(0, 16));
        int fvarMajor = fr.u16();
        fr.skip(6);
        int axisCount = fr.u16();
        fr.skip(2);
        int instanceCount = fr.u16();
        if (fvarMajor != 1 || axisCount != expectedAxes) {
            throw new IllegalStateException("Unexpected fvar header: major=" + fvarMajor + " axes=" + axisCount);
        }

        BinaryReader gr = new BinaryReader(gvar.readSlice(0, 20));
        int gvarMajor = gr.u16();
        gr.skip(2);
        int gvarAxes = gr.u16();
        int sharedTupleCount = gr.u16();
        long sharedTuplesOffset = gr.u32();
        int glyphCount = gr.u16();
        int flags = gr.u16();
        long dataArrayOffset = gr.u32();
        if (gvarMajor != 1 || gvarAxes != expectedAxes || sharedTupleCount != expectedMasters || flags != 1) {
            throw new IllegalStateException("Unexpected gvar header.");
        }

        byte[] offBytes = gvar.readSlice(20, (glyphCount + 1) * 4);
        BinaryReader or = new BinaryReader(offBytes);
        long[] offsets = new long[glyphCount + 1];
        for (int i = 0; i <= glyphCount; i++) offsets[i] = or.u32();

        int intermediateHeaders = 0;
        int glyphsWithData = 0;
        for (int gid = 0; gid < glyphCount; gid++) {
            long start = offsets[gid];
            long end = offsets[gid + 1];
            if (end <= start) continue;
            glyphsWithData++;
            byte[] gHdr = gvar.readSlice(dataArrayOffset + start, 4);
            int tupleCount = new BinaryReader(gHdr).u16() & 0x0FFF;
            int headerBytes = 4 + tupleCount * (4 + expectedAxes * 4);
            byte[] fullHdr = gvar.readSlice(dataArrayOffset + start, (int) Math.min(headerBytes, end - start));
            BinaryReader tr = new BinaryReader(fullHdr, 4);
            for (int t = 0; t < tupleCount; t++) {
                tr.u16();
                int idxAndFlags = tr.u16();
                if ((idxAndFlags & 0x8000) != 0) {
                    throw new IllegalStateException("FORBIDDEN EMBEDDED_PEAK_TUPLE (0x8000) found at gid=" + gid);
                }
                if ((idxAndFlags & 0x4000) != 0) {
                    intermediateHeaders++;
                    tr.skip(expectedAxes * 4);
                }
            }
        }

        System.out.printf("  fvar OK:      v%d, %d axes, %d instances%n", fvarMajor, axisCount, instanceCount);
        System.out.printf("  gvar OK:      v%d, sharedTuples=%d (@%d), glyphsWithDeltas=%d/%d, intermediateTuples=%d (0 embedded peaks)%n",
                gvarMajor, sharedTupleCount, sharedTuplesOffset, glyphsWithData, glyphCount, intermediateHeaders);
    }

    private static void verifySfntChecksums(Path file) throws IOException {
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            long fileLen = ch.size();
            ByteBuffer hdrBuf = ByteBuffer.allocate(12);
            readFully(ch, 0, hdrBuf);
            BinaryReader hr = new BinaryReader(hdrBuf.array());
            int version = hr.i32();
            int numTables = hr.u16();

            ByteBuffer dirBuf = ByteBuffer.allocate(numTables * 16);
            readFully(ch, 12, dirBuf);
            BinaryReader r = new BinaryReader(dirBuf.array());

            byte[] buf = new byte[64 * 1024];
            ByteBuffer io = ByteBuffer.wrap(buf);

            for (int i = 0; i < numTables; i++) {
                String tag = r.tag();
                int expected = r.i32();
                long offset = r.u32();
                long length = r.u32();
                int actual = checksumSlice(ch, offset, length, "head".equals(tag), buf, io);
                if (actual != expected) {
                    throw new IllegalStateException(String.format(
                            "Checksum mismatch for table '%s': expected=0x%08X actual=0x%08X", tag, expected, actual));
                }
            }
            int whole = checksumSlice(ch, 0, fileLen, false, buf, io);
            if (whole != 0xB1B0AFBA) {
                throw new IllegalStateException(String.format(
                        "Whole-file checksum mismatch: expected=0xB1B0AFBA actual=0x%08X", whole));
            }
            System.out.printf("  Checksum OK:  version=0x%08X, %d tables verified, wholeFile=0x%08X%n",
                    version, numTables, whole);
        }
    }

    private static int checksumSlice(
            FileChannel ch, long start, long length, boolean zeroHeadAdj, byte[] buf, ByteBuffer io)
            throws IOException {
        int sum = 0;
        int carry = 0;
        int carryCount = 0;
        long pos = 0;
        while (pos < length) {
            int chunk = (int) Math.min(buf.length, length - pos);
            io.clear().limit(chunk);
            readFully(ch, start + pos, io);
            if (zeroHeadAdj && pos < 12 && pos + chunk > 8) {
                int zs = (int) Math.max(0, 8 - pos);
                int ze = (int) Math.min(chunk, 12 - pos);
                for (int z = zs; z < ze; z++) buf[z] = 0;
            }
            int i = 0;
            if (carryCount > 0) {
                while (carryCount < 4 && i < chunk) {
                    carry = (carry << 8) | (buf[i++] & 0xFF);
                    carryCount++;
                }
                if (carryCount == 4) {
                    sum += carry;
                    carry = 0;
                    carryCount = 0;
                }
            }
            int fullEnd = i + ((chunk - i) / 4) * 4;
            for (; i < fullEnd; i += 4) {
                sum += ((buf[i] & 0xFF) << 24)
                        | ((buf[i + 1] & 0xFF) << 16)
                        | ((buf[i + 2] & 0xFF) << 8)
                        | (buf[i + 3] & 0xFF);
            }
            while (i < chunk) {
                carry = (carry << 8) | (buf[i++] & 0xFF);
                carryCount++;
            }
            pos += chunk;
        }
        if (carryCount > 0) sum += carry << ((4 - carryCount) * 8);
        return sum;
    }

    private static void readFully(FileChannel ch, long pos, ByteBuffer dst) throws IOException {
        while (dst.hasRemaining()) {
            int n = ch.read(dst, pos);
            if (n < 0) throw new IOException("Unexpected EOF at " + pos);
            pos += n;
        }
    }

    private static String formatCoord(double v) {
        if (v == Math.rint(v)) return String.valueOf((long) v);
        return String.valueOf(Math.round(v * 100.0) / 100.0);
    }

    private static String orDash(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) return primary;
        if (fallback != null && !fallback.isBlank()) return fallback;
        return "—";
    }

    private static double elapsedMs(long startNano) {
        return (System.nanoTime() - startNano) / 1_000_000.0;
    }
}
