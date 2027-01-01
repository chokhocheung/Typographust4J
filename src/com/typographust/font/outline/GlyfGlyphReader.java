package com.typographust.font.outline;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.BinaryWriter;
import com.typographust.font.io.TableSource;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Disk-backed random-access TrueType ({@code glyf}/{@code loca}/{@code hmtx}) glyph reader and writer.
 * Keeps only {@code loca} offsets (~256 KB for 65k glyphs), {@code hmtx} metrics (~384 KB for 65k glyphs),
 * and a small 256-entry LRU cache for decomposed composite components.
 */
public final class GlyfGlyphReader implements GlyphReader {
    private static final int ARG_1_AND_2_ARE_WORDS = 0x0001;
    private static final int ARGS_ARE_XY_VALUES = 0x0002;
    private static final int WE_HAVE_A_SCALE = 0x0008;
    private static final int MORE_COMPONENTS = 0x0020;
    private static final int WE_HAVE_AN_X_AND_Y_SCALE = 0x0040;
    private static final int WE_HAVE_A_TWO_BY_TWO = 0x0080;
    private static final int WE_HAVE_INSTRUCTIONS = 0x0100;
    private static final int SCALED_COMPONENT_OFFSET = 0x0800;
    private static final int UNSCALED_COMPONENT_OFFSET = 0x1000;

    private static final int ON_CURVE = 0x01;
    private static final int X_SHORT = 0x02;
    private static final int Y_SHORT = 0x04;
    private static final int REPEAT_FLAG = 0x08;
    private static final int X_SAME_OR_POSITIVE = 0x10;
    private static final int Y_SAME_OR_POSITIVE = 0x20;

    private static final int MAX_COMPOSITE_DEPTH = 8;
    private static final int DEFAULT_CACHE_SIZE = 256;

    private final TableSource glyf;
    private final long[] locaOffsets;
    private final int[] advances;
    private final short[] lsbs;
    private final int numGlyphs;
    private final Map<Integer, CompactGlyph> componentCache;

    public GlyfGlyphReader(Map<String, TableSource> tables) throws IOException {
        this(tables, DEFAULT_CACHE_SIZE);
    }

    public GlyfGlyphReader(Map<String, TableSource> tables, int cacheCapacity) throws IOException {
        FontMetrics metrics = readMetrics(tables);
        this.numGlyphs = metrics.numGlyphs();
        this.glyf = tables.get("glyf");
        if (this.glyf == null) {
            throw new IOException("Font has no 'glyf' table (not a TrueType outline font).");
        }
        this.locaOffsets = readLoca(tables.get("loca"), numGlyphs, metrics.indexToLocFormat());
        HmtxData hmtx = readHmtx(tables, numGlyphs);
        this.advances = hmtx.advances();
        this.lsbs = hmtx.lsbs();

        int cap = Math.max(16, cacheCapacity);
        this.componentCache = new LinkedHashMap<>(cap, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, CompactGlyph> eldest) {
                return size() > cap;
            }
        };
    }

    public record HmtxData(int[] advances, short[] lsbs) {}

    public static FontMetrics readMetrics(Map<String, TableSource> tables) throws IOException {
        TableSource head = tables.get("head");
        TableSource maxp = tables.get("maxp");
        TableSource hhea = tables.get("hhea");
        if (head == null || maxp == null || hhea == null) {
            throw new IOException("Font is missing head, maxp, or hhea table.");
        }

        BinaryReader h = new BinaryReader(head.readSlice(0, 54));
        int unitsPerEm = h.seek(18).u16();
        int indexToLocFormat = h.seek(50).i16();

        BinaryReader m = new BinaryReader(maxp.readSlice(0, 6));
        int numGlyphs = m.seek(4).u16();

        BinaryReader a = new BinaryReader(hhea.readSlice(0, 36));
        int ascender = a.seek(4).i16();
        int descender = a.i16();

        return new FontMetrics(unitsPerEm, numGlyphs, ascender, descender, indexToLocFormat);
    }

    public static long[] readLoca(TableSource loca, int numGlyphs, int indexToLocFormat) throws IOException {
        if (loca == null) {
            throw new IOException("Font has no 'loca' table (not a TrueType outline font).");
        }
        int entrySize = indexToLocFormat == 0 ? 2 : 4;
        byte[] bytes = loca.readSlice(0, (numGlyphs + 1) * entrySize);
        BinaryReader r = new BinaryReader(bytes);
        long[] offsets = new long[numGlyphs + 1];
        for (int i = 0; i <= numGlyphs; i++) {
            offsets[i] = indexToLocFormat == 0 ? r.u16() * 2L : r.u32();
        }
        return offsets;
    }

    public static HmtxData readHmtx(Map<String, TableSource> tables, int numGlyphs) throws IOException {
        TableSource hhea = tables.get("hhea");
        int numHMetrics = new BinaryReader(hhea.readSlice(34, 2)).u16();

        int[] advances = new int[numGlyphs];
        short[] lsbs = new short[numGlyphs];
        TableSource hmtx = tables.get("hmtx");
        if (hmtx == null) return new HmtxData(advances, lsbs);

        byte[] bytes = hmtx.readAll(Math.max(1024, numGlyphs * 4 + 16));
        BinaryReader r = new BinaryReader(bytes);
        int last = 0;
        for (int i = 0; i < numGlyphs; i++) {
            if (i < numHMetrics && r.remaining() >= 4) {
                last = r.u16();
                advances[i] = last;
                lsbs[i] = (short) r.i16();
            } else {
                advances[i] = last;
                lsbs[i] = (short) (r.remaining() >= 2 ? r.i16() : 0);
            }
        }
        return new HmtxData(advances, lsbs);
    }

    @Override
    public int numGlyphs() {
        return numGlyphs;
    }

    @Override
    public boolean isCubic() {
        return false;
    }

    @Override
    public int advance(int gid) {
        return (gid >= 0 && gid < numGlyphs) ? advances[gid] : 0;
    }

    @Override
    public int lsb(int gid) {
        return (gid >= 0 && gid < numGlyphs) ? lsbs[gid] : 0;
    }

    @Override
    public void readGlyph(int gid, CompactGlyph target) throws IOException {
        target.clear();
        if (gid < 0 || gid >= numGlyphs) return;

        long start = locaOffsets[gid];
        long end = locaOffsets[gid + 1];
        if (end > start && start < glyf.length()) {
            long len = Math.min(end, glyf.length()) - start;
            if (len >= 10) {
                byte[] raw = glyf.readSlice(start, (int) len);
                decodeInto(raw, 0, target);
            }
        }
        target.advance = advances[gid];
        target.lsb = lsbs[gid];
    }

    /** Synchronized LRU read for composite component glyphs. */
    private CompactGlyph readComponentCached(int gid, int depth) throws IOException {
        if (depth > MAX_COMPOSITE_DEPTH || gid < 0 || gid >= numGlyphs) {
            return new CompactGlyph(0, 0);
        }
        synchronized (componentCache) {
            CompactGlyph cached = componentCache.get(gid);
            if (cached != null) return cached;
        }

        CompactGlyph decoded = new CompactGlyph(4, 32);
        long start = locaOffsets[gid];
        long end = locaOffsets[gid + 1];
        if (end > start && start < glyf.length()) {
            long len = Math.min(end, glyf.length()) - start;
            if (len >= 10) {
                byte[] raw = glyf.readSlice(start, (int) len);
                decodeInto(raw, depth, decoded);
            }
        }
        CompactGlyph stored = decoded.detachedCopy();
        synchronized (componentCache) {
            componentCache.put(gid, stored);
        }
        return stored;
    }

    private void decodeInto(byte[] raw, int depth, CompactGlyph target) throws IOException {
        BinaryReader r = new BinaryReader(raw);
        int numberOfContours = r.i16();
        r.skip(8); // bbox (recomputed on write)

        if (numberOfContours >= 0) {
            readSimpleGlyph(r, numberOfContours, target);
        } else {
            readCompositeGlyph(r, depth, target);
        }
    }

    private static void readSimpleGlyph(BinaryReader r, int numberOfContours, CompactGlyph target) {
        if (numberOfContours == 0) return;

        target.ensureContours(numberOfContours);
        int numPoints = 0;
        for (int i = 0; i < numberOfContours; i++) {
            int endPt = r.u16();
            target.addContourEnd(endPt);
            numPoints = endPt + 1;
        }

        int instructionLength = r.u16();
        r.skip(instructionLength);

        if (numPoints == 0) return;
        target.ensurePoints(numPoints);

        byte[] flags = new byte[numPoints];
        int fi = 0;
        while (fi < numPoints) {
            int flag = r.u8();
            flags[fi++] = (byte) flag;
            if ((flag & REPEAT_FLAG) != 0) {
                int repeat = r.u8();
                for (int k = 0; k < repeat && fi < numPoints; k++) {
                    flags[fi++] = (byte) flag;
                }
            }
        }

        int x = 0;
        for (int i = 0; i < numPoints; i++) {
            int flag = flags[i] & 0xFF;
            if ((flag & X_SHORT) != 0) {
                int d = r.u8();
                x += (flag & X_SAME_OR_POSITIVE) != 0 ? d : -d;
            } else if ((flag & X_SAME_OR_POSITIVE) == 0) {
                x += r.i16();
            }
            target.xs[i] = x;
            target.onCurve[i] = (flag & ON_CURVE) != 0 ? (byte) 1 : (byte) 0;
        }

        int y = 0;
        for (int i = 0; i < numPoints; i++) {
            int flag = flags[i] & 0xFF;
            if ((flag & Y_SHORT) != 0) {
                int d = r.u8();
                y += (flag & Y_SAME_OR_POSITIVE) != 0 ? d : -d;
            } else if ((flag & Y_SAME_OR_POSITIVE) == 0) {
                y += r.i16();
            }
            target.ys[i] = y;
        }
        target.pointCount = numPoints;
    }

    private void readCompositeGlyph(BinaryReader r, int depth, CompactGlyph target) throws IOException {
        int flags = MORE_COMPONENTS;
        while ((flags & MORE_COMPONENTS) != 0) {
            flags = r.u16();
            int glyphIndex = r.u16();

            boolean xy = (flags & ARGS_ARE_XY_VALUES) != 0;
            int arg1;
            int arg2;
            if ((flags & ARG_1_AND_2_ARE_WORDS) != 0) {
                arg1 = xy ? r.i16() : r.u16();
                arg2 = xy ? r.i16() : r.u16();
            } else {
                arg1 = xy ? r.i8() : r.u8();
                arg2 = xy ? r.i8() : r.u8();
            }

            double a = 1, b = 0, c = 0, d = 1;
            if ((flags & WE_HAVE_A_SCALE) != 0) {
                a = d = r.f2dot14();
            } else if ((flags & WE_HAVE_AN_X_AND_Y_SCALE) != 0) {
                a = r.f2dot14();
                d = r.f2dot14();
            } else if ((flags & WE_HAVE_A_TWO_BY_TWO) != 0) {
                a = r.f2dot14();
                b = r.f2dot14();
                c = r.f2dot14();
                d = r.f2dot14();
            }

            CompactGlyph sub = readComponentCached(glyphIndex, depth + 1);
            int subPts = sub.pointCount;
            if (subPts == 0) continue;

            double dx = 0;
            double dy = 0;
            if (xy) {
                dx = arg1;
                dy = arg2;
                // Apple convention: offset is transformed when SCALED && !UNSCALED
                if ((flags & SCALED_COMPONENT_OFFSET) != 0 && (flags & UNSCALED_COMPONENT_OFFSET) == 0) {
                    dx = a * arg1 + c * arg2;
                    dy = b * arg1 + d * arg2;
                }
            } else if (arg1 < target.pointCount && arg2 < subPts) {
                double tx = a * sub.xs[arg2] + c * sub.ys[arg2];
                double ty = b * sub.xs[arg2] + d * sub.ys[arg2];
                dx = target.xs[arg1] - tx;
                dy = target.ys[arg1] - ty;
            }

            int basePoint = target.pointCount;
            target.ensurePoints(basePoint + subPts);
            for (int i = 0; i < subPts; i++) {
                double px = sub.xs[i];
                double py = sub.ys[i];
                target.xs[basePoint + i] = (float) (a * px + c * py + dx);
                target.ys[basePoint + i] = (float) (b * px + d * py + dy);
                target.onCurve[basePoint + i] = sub.onCurve[i];
            }
            target.pointCount = basePoint + subPts;

            target.ensureContours(target.contourCount + sub.contourCount);
            for (int i = 0; i < sub.contourCount; i++) {
                target.addContourEnd(basePoint + sub.endPts[i]);
            }
        }
        // Composite instructions are intentionally dropped (decomposed outlines cannot run original hints).
    }

    /**
     * Serialises a simple (non-composite) glyph into {@code out} using shortest delta encoding
     * and flag RLE compression. Empty glyphs write 0 bytes.
     */
    public static void writeGlyph(CompactGlyph g, BinaryWriter out) {
        if (g.pointCount == 0 || g.contourCount == 0) return;

        int[] box = new int[4];
        g.bounds(box);
        out.i16(g.contourCount);
        out.i16(box[0]).i16(box[1]).i16(box[2]).i16(box[3]);
        for (int i = 0; i < g.contourCount; i++) {
            out.u16(g.endPts[i]);
        }
        out.u16(0); // instructionLength

        int n = g.pointCount;
        byte[] flags = new byte[n];
        int[] xs = new int[n];
        int[] ys = new int[n];
        int xLen = 0;
        int yLen = 0;
        int prevX = 0;
        int prevY = 0;

        for (int i = 0; i < n; i++) {
            int x = Math.round(g.xs[i]);
            int y = Math.round(g.ys[i]);
            int flag = g.onCurve[i] != 0 ? ON_CURVE : 0;

            int dx = x - prevX;
            int dy = y - prevY;
            prevX = x;
            prevY = y;

            if (dx == 0) {
                flag |= X_SAME_OR_POSITIVE;
            } else if (dx >= -255 && dx <= 255) {
                flag |= X_SHORT;
                if (dx > 0) flag |= X_SAME_OR_POSITIVE;
                xs[xLen++] = Math.abs(dx);
            } else {
                xs[xLen++] = dx;
            }

            if (dy == 0) {
                flag |= Y_SAME_OR_POSITIVE;
            } else if (dy >= -255 && dy <= 255) {
                flag |= Y_SHORT;
                if (dy > 0) flag |= Y_SAME_OR_POSITIVE;
                ys[yLen++] = Math.abs(dy);
            } else {
                ys[yLen++] = dy;
            }
            flags[i] = (byte) flag;
        }

        // Run-length encode identical consecutive flags (up to 256 per run)
        for (int i = 0; i < n; ) {
            int flag = flags[i] & 0xFF;
            int run = 1;
            while (i + run < n && (flags[i + run] & 0xFF) == flag && run < 256) run++;
            if (run > 1) {
                out.u8(flag | REPEAT_FLAG).u8(run - 1);
            } else {
                out.u8(flag);
            }
            i += run;
        }

        int xi = 0;
        for (int i = 0; i < n; i++) {
            int flag = flags[i] & 0xFF;
            if ((flag & X_SHORT) != 0) out.u8(xs[xi++]);
            else if ((flag & X_SAME_OR_POSITIVE) == 0) out.i16(xs[xi++]);
        }

        int yi = 0;
        for (int i = 0; i < n; i++) {
            int flag = flags[i] & 0xFF;
            if ((flag & Y_SHORT) != 0) out.u8(ys[yi++]);
            else if ((flag & Y_SAME_OR_POSITIVE) == 0) out.i16(ys[yi++]);
        }

        out.pad(2);
    }
}
