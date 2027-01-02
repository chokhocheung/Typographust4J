package com.typographust.font;

import com.typographust.font.container.RawFace;
import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.TableSource;
import com.typographust.font.outline.CffGlyphReader;
import com.typographust.font.outline.FontMetrics;
import com.typographust.font.outline.GlyfGlyphReader;
import com.typographust.font.outline.GlyphReader;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.synthesis.StemMeasurer;
import com.typographust.font.table.CmapParser;
import com.typographust.font.table.NameCodec;
import com.typographust.font.table.PostCodec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * One uploaded font face, measured and indexed, keeping all tables and glyph outlines disk-backed.
 * Never loads the full glyph set into memory.
 */
public final class SourceFace implements AutoCloseable {
    private static final AtomicLong FACE_COUNTER = new AtomicLong();
    private static final Pattern ITALIC_RE = Pattern.compile("italic|oblique|slanted", Pattern.CASE_INSENSITIVE);

    public final String id;
    public final String fileName;
    public final long fileSize;
    public final String format;
    public final int index;
    public final int count;

    public final Map<String, TableSource> tables;
    public final GlyphReader glyphReader;
    public final boolean cubic;
    public final String[] names;
    public final Map<Integer, Integer> cmap;

    public final FontMetrics metrics;
    public final String familyName;
    public final String subfamilyName;
    public final String version;

    public final int declaredWeight;
    public final StemMeasurer.StemProfile stemProfile;
    public final double stem;
    public final int measuredWeight;
    public final boolean italic;
    public final double italicAngle;
    public final int widthClass;
    public final boolean isVariable;

    private SourceFace(
            String id, String fileName, long fileSize, String format, int index, int count,
            Map<String, TableSource> tables, GlyphReader glyphReader, boolean cubic, String[] names,
            Map<Integer, Integer> cmap, FontMetrics metrics, String familyName, String subfamilyName,
            String version, int declaredWeight, StemMeasurer.StemProfile stemProfile, boolean italic,
            double italicAngle, int widthClass, boolean isVariable) {
        this.id = id;
        this.fileName = fileName;
        this.fileSize = fileSize;
        this.format = format;
        this.index = index;
        this.count = count;
        this.tables = tables;
        this.glyphReader = glyphReader;
        this.cubic = cubic;
        this.names = names;
        this.cmap = cmap;
        this.metrics = metrics;
        this.familyName = familyName;
        this.subfamilyName = subfamilyName;
        this.version = version;
        this.declaredWeight = declaredWeight;
        this.stemProfile = stemProfile;
        this.stem = stemProfile.transformStem();
        this.measuredWeight = stemProfile.measuredWeight();
        this.italic = italic;
        this.italicAngle = italicAngle;
        this.widthClass = widthClass;
        this.isVariable = isVariable;
    }

    public static SourceFace read(RawFace raw, Path sourcePath) throws IOException {
        Map<String, TableSource> tables = raw.tables();
        FontMetrics metrics = GlyfGlyphReader.readMetrics(tables);

        GlyphReader reader;
        boolean cubic;
        String[] cffNames = null;
        if (raw.outlines() == RawFace.Outlines.GLYF) {
            reader = new GlyfGlyphReader(tables);
            cubic = false;
        } else {
            boolean cff2 = (raw.outlines() == RawFace.Outlines.CFF2);
            CffGlyphReader cffReader = new CffGlyphReader(tables, cff2);
            reader = cffReader;
            cffNames = cffReader.glyphNames();
            cubic = true;
        }

        String[] names = cffNames != null ? cffNames : PostCodec.parseNames(tables.get("post"), metrics.numGlyphs());
        Map<Integer, Integer> cmap = CmapParser.parse(tables.get("cmap"));

        List<NameCodec.NameRecord> nameRecords = NameCodec.parse(tables.get("name"));
        String fileName = sourcePath.getFileName().toString();
        String baseName = fileName.replaceFirst("\\.[^.]+$", "");
        String familyName = firstNonNull(NameCodec.getName(nameRecords, 16), NameCodec.getName(nameRecords, 1), baseName);
        String subfamilyName = firstNonNull(NameCodec.getName(nameRecords, 17), NameCodec.getName(nameRecords, 2), "Regular");
        String version = firstNonNull(NameCodec.getName(nameRecords, 5), null, "Version 1.000");

        int declaredWeight = 400;
        int widthClass = 5;
        int fsSelection = 0;
        TableSource os2 = tables.get("OS/2");
        if (os2 != null && os2.length() >= 8) {
            int readLen = (int) Math.min(os2.length(), 64);
            BinaryReader r = new BinaryReader(os2.readSlice(0, readLen));
            int w = r.seek(4).u16();
            if (w >= 1 && w <= 1000) declaredWeight = w;
            int wc = r.seek(6).u16();
            if (wc != 0) widthClass = wc;
            if (readLen >= 64) fsSelection = r.seek(62).u16();
        }

        int macStyle = 0;
        TableSource head = tables.get("head");
        if (head != null && head.length() >= 46) {
            macStyle = new BinaryReader(head.readSlice(44, 2)).u16();
        }
        double angle = PostCodec.italicAngle(tables.get("post"));
        boolean italic = (fsSelection & 0x0001) != 0
                || (fsSelection & 0x0200) != 0
                || (macStyle & 0x0002) != 0
                || ITALIC_RE.matcher(subfamilyName).find();
        double effectiveAngle = (italic && angle == 0.0) ? -11.0 : angle;

        StemMeasurer.StemProfile stemProfile = StemMeasurer.measureProfile(reader, cmap, metrics.unitsPerEm());
        long fileSize = Files.exists(sourcePath) ? Files.size(sourcePath) : 0;

        String id = "face-" + FACE_COUNTER.incrementAndGet();
        return new SourceFace(
                id, fileName, fileSize, raw.format(), raw.index(), raw.count(),
                tables, reader, cubic, names, cmap, metrics,
                familyName, subfamilyName, version,
                declaredWeight, stemProfile, italic, effectiveAngle, widthClass,
                tables.containsKey("fvar"));
    }

    public AxisModels.FontShape shape(double weight) {
        return new AxisModels.FontShape(
                metrics.unitsPerEm(),
                Math.min(1000, Math.max(1, weight)),
                stem,
                stemProfile.minStroke(),
                stemProfile.kind().weightRatio,
                stemProfile.kind().lightWeightRatio,
                stemProfile.kind().yWeightRatio);
    }

    public String label() {
        return count > 1 ? subfamilyName + " (" + (index + 1) + "/" + count + ")" : subfamilyName;
    }

    private static String firstNonNull(String a, String b, String fallback) {
        if (a != null && !a.isBlank()) return a;
        if (b != null && !b.isBlank()) return b;
        return fallback;
    }

    @Override
    public void close() {
        glyphReader.close();
    }
}
