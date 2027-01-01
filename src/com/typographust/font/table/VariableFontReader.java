package com.typographust.font.table;

import com.typographust.font.container.FontContainerReader;
import com.typographust.font.container.RawFace;
import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.TableSource;
import com.typographust.font.io.TempStore;
import com.typographust.font.outline.CompactGlyph;
import com.typographust.font.outline.FontMetrics;
import com.typographust.font.outline.GlyfGlyphReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Disk-backed read-only variable font reader powering 60fps Swing preview at constant heap.
 * <p>
 * Keeps only {@code cmap}, {@code loca}, {@code gvar} offsets, {@code sharedTuples}, and a
 * 512-entry LRU cache of decoded {@code (baseGlyph, gvarTuples)} records. Dragging axis sliders
 * applies {@code gvar} deltas only to the ~20–150 glyphs visible on screen.
 */
public final class VariableFontReader implements AutoCloseable {
    private static final int EMBEDDED_PEAK_TUPLE = 0x8000;
    private static final int INTERMEDIATE_REGION = 0x4000;
    private static final int PRIVATE_POINT_NUMBERS = 0x2000;
    private static final int TUPLE_INDEX_MASK = 0x0FFF;
    private static final int SHARED_POINT_NUMBERS = 0x8000;
    private static final int TUPLE_COUNT_MASK = 0x0FFF;
    private static final int DELTAS_ARE_ZERO = 0x80;
    private static final int DELTAS_ARE_WORDS = 0x40;
    private static final int RUN_COUNT_MASK = 0x3F;

    private static final int DEFAULT_CACHE_SIZE = 512;

    public final Path filePath;
    public final FontMetrics metrics;
    public final Map<Integer, Integer> cmap;
    public final int axisCount;
    public final boolean hasGvar;

    private final TempStore tempStore;
    private final boolean deleteOnClose;
    private final GlyfGlyphReader glyfReader;
    private final TableSource gvar;
    private final int sharedTupleCount;
    private final double[][] sharedTuples;
    private final long[] gvarOffsets;
    private final long gvarDataArrayOffset;
    private final Map<Integer, CachedGlyph> cache;
    private final double[] scalarScratch;
    private final Map<Integer, Integer> tnumMap;
    private final Map<Integer, Integer> pnumMap;

    private record TupleDelta(
            double[] peak,
            double[] start,
            double[] end,
            int[] dx,
            int[] dy,
            int dAdvance
    ) {}

    private record CachedGlyph(CompactGlyph base, TupleDelta[] tuples) {}

    public VariableFontReader(Path vfPath, TempStore tempStore) throws IOException {
        this(vfPath, tempStore, DEFAULT_CACHE_SIZE, true);
    }

    public VariableFontReader(Path vfPath, TempStore tempStore, int cacheCapacity) throws IOException {
        this(vfPath, tempStore, cacheCapacity, true);
    }

    public VariableFontReader(Path vfPath, TempStore tempStore, int cacheCapacity, boolean deleteOnClose)
            throws IOException {
        this.filePath = vfPath;
        this.tempStore = tempStore;
        this.deleteOnClose = deleteOnClose;
        List<RawFace> faces = FontContainerReader.open(vfPath, tempStore);
        Map<String, TableSource> tables = faces.getFirst().tables();
        this.metrics = GlyfGlyphReader.readMetrics(tables);
        this.cmap = CmapParser.parse(tables.get("cmap"));
        this.glyfReader = new GlyfGlyphReader(tables, 128);

        TableSource fvar = tables.get("fvar");
        if (fvar != null && fvar.length() >= 16) {
            BinaryReader fr = new BinaryReader(fvar.readSlice(0, 16));
            this.axisCount = fr.seek(8).u16();
        } else {
            this.axisCount = 0;
        }

        TableSource gvarTbl = tables.get("gvar");
        if (gvarTbl != null && gvarTbl.length() >= 20 && axisCount > 0) {
            this.gvar = gvarTbl;
            this.hasGvar = true;
            BinaryReader gr = new BinaryReader(gvarTbl.readSlice(0, 20));
            gr.skip(4); // major, minor
            int gvarAxes = gr.u16();
            this.sharedTupleCount = gr.u16();
            long sharedTuplesOffset = gr.u32();
            int glyphCount = gr.u16();
            int flags = gr.u16();
            this.gvarDataArrayOffset = gr.u32();

            int entrySize = (flags & 1) != 0 ? 4 : 2;
            byte[] offBytes = gvarTbl.readSlice(20, (glyphCount + 1) * entrySize);
            BinaryReader or = new BinaryReader(offBytes);
            this.gvarOffsets = new long[glyphCount + 1];
            for (int i = 0; i <= glyphCount; i++) {
                this.gvarOffsets[i] = (flags & 1) != 0 ? or.u32() : or.u16() * 2L;
            }

            this.sharedTuples = new double[sharedTupleCount][gvarAxes];
            if (sharedTupleCount > 0) {
                byte[] stBytes = gvarTbl.readSlice(sharedTuplesOffset, sharedTupleCount * gvarAxes * 2);
                BinaryReader sr = new BinaryReader(stBytes);
                for (int t = 0; t < sharedTupleCount; t++) {
                    for (int a = 0; a < gvarAxes; a++) {
                        this.sharedTuples[t][a] = sr.f2dot14();
                    }
                }
            }
        } else {
            this.gvar = null;
            this.hasGvar = false;
            this.sharedTupleCount = 0;
            this.sharedTuples = new double[0][];
            this.gvarOffsets = new long[0];
            this.gvarDataArrayOffset = 0;
        }

        int cap = Math.max(64, cacheCapacity);
        this.cache = new LinkedHashMap<>(cap, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, CachedGlyph> eldest) {
                return size() > cap;
            }
        };
        this.scalarScratch = new double[Math.max(1, axisCount)];
        TableSource gsubTbl = tables.get("GSUB");
        this.tnumMap = Collections.unmodifiableMap(GsubEditor.singleSubstitutionMap(gsubTbl, "tnum"));
        this.pnumMap = Collections.unmodifiableMap(GsubEditor.singleSubstitutionMap(gsubTbl, "pnum"));
    }

    public int glyphIdForCodePoint(int codePoint) {
        return cmap.getOrDefault(codePoint, 0);
    }

    /** Returns the glyph ID mapped by {@code tnum} (tabular) or {@code pnum} (proportional) SingleSubst. */
    public int substituteFigure(int gid, String featureTag) {
        if ("tnum".equals(featureTag)) return tnumMap.getOrDefault(gid, gid);
        if ("pnum".equals(featureTag)) return pnumMap.getOrDefault(gid, gid);
        return gid;
    }

    public boolean hasFigureFeature(String featureTag) {
        if ("tnum".equals(featureTag)) return !tnumMap.isEmpty();
        if ("pnum".equals(featureTag)) return !pnumMap.isEmpty();
        return false;
    }

    /**
     * Instantiates a single glyph at {@code normalizedCoords} (one value per fvar axis in [-1, 1])
     * into caller-supplied {@code out}. Safe to call at 60fps on the Swing EDT.
     */
    public synchronized void instantiateGlyph(int gid, double[] normalizedCoords, CompactGlyph out) throws IOException {
        if (gid < 0 || gid >= metrics.numGlyphs()) {
            out.clear();
            return;
        }

        CachedGlyph entry = cache.get(gid);
        if (entry == null) {
            entry = loadGlyph(gid);
            cache.put(gid, entry);
        }

        CompactGlyph base = entry.base();
        out.copyFrom(base);

        TupleDelta[] tuples = entry.tuples();
        if (tuples.length == 0 || normalizedCoords == null || normalizedCoords.length == 0) {
            return;
        }

        int n = base.pointCount;
        double adv = base.advance;
        boolean modified = false;

        for (TupleDelta td : tuples) {
            double scalar = regionScalar(td, normalizedCoords);
            if (scalar == 0.0) continue;
            modified = true;
            int[] dx = td.dx();
            int[] dy = td.dy();
            for (int i = 0; i < n; i++) {
                out.xs[i] = (float) (out.xs[i] + dx[i] * scalar);
                out.ys[i] = (float) (out.ys[i] + dy[i] * scalar);
            }
            adv += td.dAdvance() * scalar;
        }

        if (modified) {
            out.advance = (int) Math.max(0, Math.round(adv));
            if (n > 0) {
                float xMin = Float.POSITIVE_INFINITY;
                for (int i = 0; i < n; i++) {
                    if (out.xs[i] < xMin) xMin = out.xs[i];
                }
                out.lsb = Math.round(xMin);
            }
        }
    }

    private CachedGlyph loadGlyph(int gid) throws IOException {
        CompactGlyph base = new CompactGlyph();
        glyfReader.readGlyph(gid, base);
        CompactGlyph detached = base.detachedCopy();

        if (!hasGvar || gid >= gvarOffsets.length - 1) {
            return new CachedGlyph(detached, new TupleDelta[0]);
        }

        long start = gvarOffsets[gid];
        long end = gvarOffsets[gid + 1];
        if (end <= start) {
            return new CachedGlyph(detached, new TupleDelta[0]);
        }

        byte[] raw = gvar.readSlice(gvarDataArrayOffset + start, (int) (end - start));
        TupleDelta[] tuples = decodeGlyphTuples(raw, detached);
        return new CachedGlyph(detached, tuples);
    }

    private TupleDelta[] decodeGlyphTuples(byte[] raw, CompactGlyph base) {
        int pointCount = base.pointCount;
        BinaryReader r = new BinaryReader(raw);
        int tupleVarCountRaw = r.u16();
        int tupleCount = tupleVarCountRaw & TUPLE_COUNT_MASK;
        int dataOffset = r.u16();
        boolean hasSharedPoints = (tupleVarCountRaw & SHARED_POINT_NUMBERS) != 0;

        int totalWithPhantoms = pointCount + 4;
        int posData = dataOffset;
        int[] sharedPointNums = null;
        if (hasSharedPoints) {
            PackedPoints pp = readPackedPointNumbers(raw, posData);
            sharedPointNums = pp.points();
            posData = pp.nextPos();
        }

        TupleDelta[] result = new TupleDelta[tupleCount];
        int valid = 0;

        for (int t = 0; t < tupleCount; t++) {
            int dataSize = r.u16();
            int tupleIndexAndFlags = r.u16();
            boolean embedded = (tupleIndexAndFlags & EMBEDDED_PEAK_TUPLE) != 0;
            boolean inter = (tupleIndexAndFlags & INTERMEDIATE_REGION) != 0;
            boolean privatePoints = (tupleIndexAndFlags & PRIVATE_POINT_NUMBERS) != 0;
            int sharedIdx = tupleIndexAndFlags & TUPLE_INDEX_MASK;

            double[] peak = new double[axisCount];
            if (embedded) {
                for (int a = 0; a < axisCount; a++) peak[a] = r.f2dot14();
            } else if (sharedIdx < sharedTupleCount) {
                double[] sp = sharedTuples[sharedIdx];
                System.arraycopy(sp, 0, peak, 0, Math.min(axisCount, sp.length));
            }

            double[] start = new double[axisCount];
            double[] end = new double[axisCount];
            if (inter) {
                for (int a = 0; a < axisCount; a++) start[a] = r.f2dot14();
                for (int a = 0; a < axisCount; a++) end[a] = r.f2dot14();
            } else {
                for (int a = 0; a < axisCount; a++) {
                    start[a] = Math.min(peak[a], 0.0);
                    end[a] = Math.max(peak[a], 0.0);
                }
            }

            int tupleEnd = Math.min(raw.length, posData + dataSize);
            int cur = posData;
            int[] pointNums = sharedPointNums;
            if (privatePoints) {
                PackedPoints pp = readPackedPointNumbers(raw, cur);
                pointNums = pp.points();
                cur = pp.nextPos();
            }

            int deltaCount = (pointNums == null) ? totalWithPhantoms : pointNums.length;
            int[] rawDx = new int[deltaCount];
            int[] rawDy = new int[deltaCount];
            BinaryReader dr = new BinaryReader(raw, 0, tupleEnd, cur);
            unpackDeltas(dr, rawDx, deltaCount);
            unpackDeltas(dr, rawDy, deltaCount);

            int[] dx = new int[pointCount];
            int[] dy = new int[pointCount];
            int dAdv = 0;
            if (pointNums == null) {
                System.arraycopy(rawDx, 0, dx, 0, pointCount);
                System.arraycopy(rawDy, 0, dy, 0, pointCount);
                if (pointCount + 1 < deltaCount) dAdv = rawDx[pointCount + 1];
            } else {
                boolean[] touched = new boolean[pointCount];
                for (int i = 0; i < pointNums.length; i++) {
                    int idx = pointNums[i];
                    if (idx < pointCount) {
                        dx[idx] = rawDx[i];
                        dy[idx] = rawDy[i];
                        touched[idx] = true;
                    } else if (idx == pointCount + 1) {
                        dAdv = rawDx[i];
                    }
                }
                // Reconstruct untouched points via standard OpenType IUP per contour
                applyIup(base, touched, dx, dy);
            }

            result[valid++] = new TupleDelta(peak, start, end, dx, dy, dAdv);
            posData = tupleEnd;
        }

        if (valid == result.length) return result;
        TupleDelta[] trimmed = new TupleDelta[valid];
        System.arraycopy(result, 0, trimmed, 0, valid);
        return trimmed;
    }

    private record PackedPoints(int[] points, int nextPos) {}

    private static PackedPoints readPackedPointNumbers(byte[] data, int pos) {
        int b0 = data[pos++] & 0xFF;
        if (b0 == 0) return new PackedPoints(null, pos); // 0 = all points
        int count = (b0 & 0x80) != 0 ? (((b0 & 0x7F) << 8) | (data[pos++] & 0xFF)) : b0;
        int[] pts = new int[count];
        int i = 0;
        int prev = 0;
        while (i < count && pos < data.length) {
            int ctrl = data[pos++] & 0xFF;
            boolean words = (ctrl & 0x80) != 0;
            int run = (ctrl & 0x7F) + 1;
            for (int k = 0; k < run && i < count; k++) {
                int delta = words
                        ? (((data[pos++] & 0xFF) << 8) | (data[pos++] & 0xFF))
                        : (data[pos++] & 0xFF);
                prev += delta;
                pts[i++] = prev;
            }
        }
        return new PackedPoints(pts, pos);
    }

    /**
     * Standard OpenType IUP (Interpolation of Untouched Points) per contour.
     * Reconstructs sparse tuples identically to HarfBuzz / FreeType / DirectWrite.
     */
    private static void applyIup(CompactGlyph base, boolean[] touched, int[] dx, int[] dy) {
        int start = 0;
        for (int c = 0; c < base.contourCount; c++) {
            int end = base.endPts[c];
            int len = end - start + 1;
            if (len <= 0) {
                start = end + 1;
                continue;
            }

            int touchedCount = 0;
            int firstTouched = -1;
            for (int i = 0; i < len; i++) {
                if (touched[start + i]) {
                    if (firstTouched < 0) firstTouched = i;
                    touchedCount++;
                }
            }

            if (touchedCount == 0) {
                // Entire contour untouched -> zero delta
            } else if (touchedCount == 1) {
                // Single reference point -> uniform shift across contour
                int ref = start + firstTouched;
                int sdx = dx[ref];
                int sdy = dy[ref];
                for (int i = 0; i < len; i++) {
                    int p = start + i;
                    if (!touched[p]) {
                        dx[p] = sdx;
                        dy[p] = sdy;
                    }
                }
            } else {
                // Interpolate each untouched span between its enclosing touched points
                int prev = firstTouched;
                while (true) {
                    int next = (prev + 1) % len;
                    while (!touched[start + next]) next = (next + 1) % len;

                    int i1 = start + prev;
                    int i2 = start + next;
                    int x1 = Math.round(base.xs[i1]);
                    int y1 = Math.round(base.ys[i1]);
                    int x2 = Math.round(base.xs[i2]);
                    int y2 = Math.round(base.ys[i2]);
                    int dx1 = dx[i1], dy1 = dy[i1];
                    int dx2 = dx[i2], dy2 = dy[i2];

                    int cur = (prev + 1) % len;
                    while (cur != next) {
                        int p = start + cur;
                        int bx = Math.round(base.xs[p]);
                        int by = Math.round(base.ys[p]);
                        dx[p] = (int) Math.round(GvarBuilder.iupInterp(bx, x1, x2, dx1, dx2));
                        dy[p] = (int) Math.round(GvarBuilder.iupInterp(by, y1, y2, dy1, dy2));
                        cur = (cur + 1) % len;
                    }

                    prev = next;
                    if (prev == firstTouched) break;
                }
            }
            start = end + 1;
        }
    }

    private static void unpackDeltas(BinaryReader r, int[] out, int count) {
        int i = 0;
        while (i < count && r.remaining() > 0) {
            int ctrl = r.u8();
            int run = (ctrl & RUN_COUNT_MASK) + 1;
            if ((ctrl & DELTAS_ARE_ZERO) != 0) {
                i += run;
            } else if ((ctrl & DELTAS_ARE_WORDS) != 0) {
                for (int k = 0; k < run && i < count && r.remaining() >= 2; k++) {
                    out[i++] = r.i16();
                }
            } else {
                for (int k = 0; k < run && i < count && r.remaining() >= 1; k++) {
                    out[i++] = r.i8();
                }
            }
        }
    }

    private double regionScalar(TupleDelta td, double[] coords) {
        double scalar = 1.0;
        int len = Math.min(axisCount, coords.length);
        for (int a = 0; a < len; a++) {
            double p = td.peak()[a];
            if (p == 0.0) continue;
            double v = coords[a];
            if (v == p) continue;
            double lo = td.start()[a];
            double hi = td.end()[a];
            if (v <= lo || v >= hi) return 0.0;
            scalar *= (v < p) ? (v - lo) / (p - lo) : (hi - v) / (hi - p);
        }
        return scalar;
    }

    public double[] scratchCoords() {
        return scalarScratch;
    }

    @Override
    public void close() {
        glyfReader.close();
        if (deleteOnClose) tempStore.deleteTemp(filePath);
    }
}
