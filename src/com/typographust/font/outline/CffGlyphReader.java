package com.typographust.font.outline;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.TableSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Disk-backed random-access CFF / CFF2 outline reader with a Type 2 charstring interpreter.
 * <p>
 * Keeps only {@code CharStrings} INDEX offsets, subroutine INDEX offsets, {@code FDSelect},
 * {@code charset} names, {@code hmtx}, and a small 256-entry LRU cache (for deprecated {@code seac}
 * lookups). Never decodes the full font into RAM — suitable for huge CJK OTFs.
 * <p>
 * Output cubic contours use {@code on, off, off, on, ...} reversed to TrueType CW winding.
 * CFF2 {@code blend} operators keep their default values and discard deltas.
 */
public final class CffGlyphReader implements GlyphReader {
    private static final String[] REAL_NIBBLES = {
            "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "E", "E-", "", "-", ""
    };
    private static final int MAX_SUBR_DEPTH = 12;
    private static final int DEFAULT_CACHE_SIZE = 256;

    private record IndexSlices(long[] starts, int[] lengths) {
        int count() {
            return lengths.length;
        }
    }

    private record PrivateInfo(IndexSlices subrs, int vsindex) {}

    private final TableSource cff;
    private final boolean cff2;
    private final IndexSlices charStrings;
    private final IndexSlices gsubrs;
    private final PrivateInfo[] privates;
    private final int[] fdSelect; // null when single Private DICT
    private final int[] regionCounts;
    private final String[] names; // null for CFF2
    private final Map<String, Integer> nameToGid;
    private final int[] advances;
    private final short[] lsbs;
    private final int numGlyphs;
    private final Map<Integer, CompactGlyph> seacCache;

    public CffGlyphReader(Map<String, TableSource> tables, boolean cff2) throws IOException {
        this.cff2 = cff2;
        this.cff = tables.get(cff2 ? "CFF2" : "CFF ");
        if (this.cff == null) {
            throw new IOException("Font has no '" + (cff2 ? "CFF2" : "CFF ") + "' table.");
        }

        byte[] hdr4 = cff.readSlice(0, Math.min(5, (int) cff.length()));
        int major = hdr4[0] & 0xFF;
        if (cff2) {
            if (major != 2) throw new IOException("CFF2: unsupported version " + major);
            int hdrSize = hdr4[2] & 0xFF;
            int topDictLen = ((hdr4[3] & 0xFF) << 8) | (hdr4[4] & 0xFF);
            Map<Integer, double[]> top = parseDict(cff.readSlice(hdrSize, topDictLen));
            long posAfterTop = hdrSize + topDictLen;
            long[] endHolder = new long[1];
            this.gsubrs = readIndex(cff, posAfterTop, true, endHolder);

            double[] csOff = top.get(17);
            if (csOff == null) throw new IOException("CFF2: no CharStrings.");
            this.charStrings = readIndex(cff, (long) csOff[0], true, endHolder);
            this.numGlyphs = charStrings.count();

            double[] vstoreOff = top.get(24);
            this.regionCounts = vstoreOff != null ? readRegionCounts(cff, (long) vstoreOff[0]) : new int[0];

            double[] fdArrayOff = top.get(1236);
            if (fdArrayOff == null) throw new IOException("CFF2: no FDArray.");
            IndexSlices fdArray = readIndex(cff, (long) fdArrayOff[0], true, endHolder);
            this.privates = new PrivateInfo[fdArray.count()];
            for (int i = 0; i < fdArray.count(); i++) {
                byte[] fdBytes = cff.readSlice(fdArray.starts()[i], fdArray.lengths()[i]);
                double[] privPair = parseDict(fdBytes).getOrDefault(18, new double[]{0, 0});
                this.privates[i] = readPrivate(cff, (long) privPair[0], (long) privPair[1], true);
            }

            double[] fdSelOff = top.get(1237);
            this.fdSelect = (fdSelOff != null && privates.length > 1)
                    ? readFdSelect(cff, (long) fdSelOff[0], numGlyphs)
                    : null;
            this.names = null;
            this.nameToGid = Map.of();
        } else {
            if (major != 1) throw new IOException("CFF: unsupported version " + major);
            int hdrSize = hdr4[2] & 0xFF;
            long[] endHolder = new long[1];
            readIndex(cff, hdrSize, false, endHolder); // Font Name INDEX
            long topDictsPos = endHolder[0];
            IndexSlices topDicts = readIndex(cff, topDictsPos, false, endHolder);
            if (topDicts.count() == 0) throw new IOException("CFF: no Top DICT.");
            IndexSlices strings = readIndex(cff, endHolder[0], false, endHolder);
            this.gsubrs = readIndex(cff, endHolder[0], false, endHolder);

            byte[] topBytes = cff.readSlice(topDicts.starts()[0], topDicts.lengths()[0]);
            Map<Integer, double[]> top = parseDict(topBytes);
            double[] csType = top.get(1206);
            if (csType != null && csType[0] != 2) {
                throw new IOException("CFF: only Type 2 charstrings are supported.");
            }
            double[] csOff = top.get(17);
            if (csOff == null) throw new IOException("CFF: no CharStrings.");
            this.charStrings = readIndex(cff, (long) csOff[0], false, endHolder);
            this.numGlyphs = charStrings.count();
            this.regionCounts = new int[0];

            if (top.containsKey(1230)) { // ROS -> CIDFont
                IndexSlices fdArray = readIndex(cff, (long) top.get(1236)[0], false, endHolder);
                this.privates = new PrivateInfo[fdArray.count()];
                for (int i = 0; i < fdArray.count(); i++) {
                    byte[] fdBytes = cff.readSlice(fdArray.starts()[i], fdArray.lengths()[i]);
                    double[] privPair = parseDict(fdBytes).getOrDefault(18, new double[]{0, 0});
                    this.privates[i] = readPrivate(cff, (long) privPair[0], (long) privPair[1], false);
                }
                this.fdSelect = readFdSelect(cff, (long) top.get(1237)[0], numGlyphs);
                this.names = readCharset(cff, (long) top.getOrDefault(15, new double[]{0})[0], numGlyphs, strings, true);
            } else {
                double[] privPair = top.getOrDefault(18, new double[]{0, 0});
                this.privates = new PrivateInfo[]{readPrivate(cff, (long) privPair[0], (long) privPair[1], false)};
                this.fdSelect = null;
                this.names = readCharset(cff, (long) top.getOrDefault(15, new double[]{0})[0], numGlyphs, strings, false);
            }

            Map<String, Integer> map = new HashMap<>(names.length * 2);
            for (int gid = 0; gid < names.length; gid++) {
                map.putIfAbsent(names[gid], gid);
            }
            this.nameToGid = map;
        }

        GlyfGlyphReader.HmtxData hmtx = GlyfGlyphReader.readHmtx(tables, numGlyphs);
        this.advances = hmtx.advances();
        this.lsbs = hmtx.lsbs();

        int cap = DEFAULT_CACHE_SIZE;
        this.seacCache = new LinkedHashMap<>(cap, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, CompactGlyph> eldest) {
                return size() > cap;
            }
        };
    }

    public String[] glyphNames() {
        return names;
    }

    @Override
    public int numGlyphs() {
        return numGlyphs;
    }

    @Override
    public boolean isCubic() {
        return true;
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

        decodeInto(gid, 0, target);
        // CFF draws outer contours CCW; TrueType expects CW winding
        CurveAligner.reverseContoursInPlace(target);
        target.advance = advances[gid];
        target.lsb = lsbs[gid];
    }

    private CompactGlyph readSeacCached(int code, int depth) throws IOException {
        if (depth > 2 || code < 0 || code >= StandardNames.STANDARD_ENCODING.length) return null;
        Integer gid = nameToGid.get(StandardNames.STANDARD_ENCODING[code]);
        if (gid == null) return null;
        synchronized (seacCache) {
            CompactGlyph cached = seacCache.get(gid);
            if (cached != null) return cached;
        }
        CompactGlyph g = new CompactGlyph();
        decodeInto(gid, depth + 1, g);
        CompactGlyph detached = g.detachedCopy();
        synchronized (seacCache) {
            seacCache.put(gid, detached);
        }
        return detached;
    }

    private void decodeInto(int gid, int seacDepth, CompactGlyph target) throws IOException {
        int len = charStrings.lengths()[gid];
        if (len <= 0) return;
        byte[] code = cff.readSlice(charStrings.starts()[gid], len);
        int fd = (fdSelect != null) ? fdSelect[gid] : 0;
        PrivateInfo priv = (fd >= 0 && fd < privates.length) ? privates[fd] : privates[0];
        runCharstring(code, priv, seacDepth, target);
    }

    private void runCharstring(byte[] rootCode, PrivateInfo priv, int seacDepth, CompactGlyph out) throws IOException {
        PathBuilder path = new PathBuilder();
        double[] stack = new double[128];
        int[] sp = {0};
        double[] trans = new double[32];
        int[] nStems = {0};
        boolean[] haveWidth = {cff2}; // CFF2 carries no width
        int[] vsindex = {priv.vsindex()};
        boolean[] done = {false};
        int[] depth = {0};
        int[][] seacParts = {null};

        execCharstring(rootCode, priv.subrs(), path, stack, sp, trans, nStems, haveWidth, vsindex, done, depth, seacParts);
        path.close();

        if (seacParts[0] != null && seacDepth <= 2) {
            int adx = seacParts[0][0];
            int ady = seacParts[0][1];
            int baseCode = seacParts[0][2];
            int accentCode = seacParts[0][3];
            appendSeacPart(baseCode, 0, 0, seacDepth, path);
            appendSeacPart(accentCode, adx, ady, seacDepth, path);
        }

        path.writeInto(out);
    }

    private void appendSeacPart(int code, int ox, int oy, int depth, PathBuilder path) throws IOException {
        CompactGlyph part = readSeacCached(code, depth);
        if (part == null) return;
        int start = 0;
        for (int c = 0; c < part.contourCount; c++) {
            int end = part.endPts[c];
            List<float[]> contour = new ArrayList<>(end - start + 1);
            for (int i = start; i <= end; i++) {
                contour.add(new float[]{part.xs[i] + ox, part.ys[i] + oy, part.onCurve[i]});
            }
            path.contours.add(contour);
            start = end + 1;
        }
    }

    private void execCharstring(
            byte[] bytes,
            IndexSlices lsubrs,
            PathBuilder path,
            double[] stack,
            int[] sp,
            double[] trans,
            int[] nStems,
            boolean[] haveWidth,
            int[] vsindex,
            boolean[] done,
            int[] depth,
            int[][] seacParts) throws IOException {
        if (++depth[0] > MAX_SUBR_DEPTH) throw new IOException("CFF: subroutines nest too deeply.");
        int i = 0;
        while (i < bytes.length && !done[0]) {
            int b0 = bytes[i++] & 0xFF;
            if (b0 >= 32 || b0 == 28) {
                double val;
                if (b0 == 28) {
                    val = (short) (((bytes[i] & 0xFF) << 8) | (bytes[i + 1] & 0xFF));
                    i += 2;
                } else if (b0 <= 246) {
                    val = b0 - 139;
                } else if (b0 <= 250) {
                    val = (b0 - 247) * 256 + (bytes[i++] & 0xFF) + 108;
                } else if (b0 <= 254) {
                    val = -(b0 - 251) * 256 - (bytes[i++] & 0xFF) - 108;
                } else {
                    int fixed = ((bytes[i] & 0xFF) << 24)
                            | ((bytes[i + 1] & 0xFF) << 16)
                            | ((bytes[i + 2] & 0xFF) << 8)
                            | (bytes[i + 3] & 0xFF);
                    val = fixed / 65536.0;
                    i += 4;
                }
                stack[sp[0]++] = val;
                continue;
            }

            switch (b0) {
                case 1, 3, 18, 23 -> { // hstem, vstem, hstemhm, vstemhm
                    takeWidth(stack, sp, haveWidth, (sp[0] % 2) == 1);
                    nStems[0] += sp[0] >> 1;
                    sp[0] = 0;
                }
                case 19, 20 -> { // hintmask, cntrmask
                    takeWidth(stack, sp, haveWidth, (sp[0] % 2) == 1);
                    nStems[0] += sp[0] >> 1;
                    sp[0] = 0;
                    i += (nStems[0] + 7) >> 3;
                }
                case 21 -> { // rmoveto
                    int base = takeWidth(stack, sp, haveWidth, sp[0] > 2);
                    path.moveTo(stack[base], stack[base + 1]);
                    sp[0] = 0;
                }
                case 22 -> { // hmoveto
                    int base = takeWidth(stack, sp, haveWidth, sp[0] > 1);
                    path.moveTo(stack[base], 0);
                    sp[0] = 0;
                }
                case 4 -> { // vmoveto
                    int base = takeWidth(stack, sp, haveWidth, sp[0] > 1);
                    path.moveTo(0, stack[base]);
                    sp[0] = 0;
                }
                case 5 -> { // rlineto
                    for (int k = 0; k + 1 < sp[0]; k += 2) path.lineTo(stack[k], stack[k + 1]);
                    sp[0] = 0;
                }
                case 6, 7 -> { // hlineto, vlineto
                    boolean horiz = (b0 == 6);
                    for (int k = 0; k < sp[0]; k++) {
                        if (horiz) path.lineTo(stack[k], 0);
                        else path.lineTo(0, stack[k]);
                        horiz = !horiz;
                    }
                    sp[0] = 0;
                }
                case 8 -> { // rrcurveto
                    for (int k = 0; k + 5 < sp[0]; k += 6) {
                        path.curveTo(stack[k], stack[k + 1], stack[k + 2], stack[k + 3], stack[k + 4], stack[k + 5]);
                    }
                    sp[0] = 0;
                }
                case 24 -> { // rcurveline
                    int k = 0;
                    for (; k + 5 < sp[0] - 2; k += 6) {
                        path.curveTo(stack[k], stack[k + 1], stack[k + 2], stack[k + 3], stack[k + 4], stack[k + 5]);
                    }
                    path.lineTo(stack[k], stack[k + 1]);
                    sp[0] = 0;
                }
                case 25 -> { // rlinecurve
                    int k = 0;
                    for (; k + 1 < sp[0] - 6; k += 2) path.lineTo(stack[k], stack[k + 1]);
                    path.curveTo(stack[k], stack[k + 1], stack[k + 2], stack[k + 3], stack[k + 4], stack[k + 5]);
                    sp[0] = 0;
                }
                case 26 -> { // vvcurveto
                    int k = 0;
                    double dx1 = 0;
                    if ((sp[0] % 2) == 1) dx1 = stack[k++];
                    for (; k + 3 < sp[0]; k += 4) {
                        path.curveTo(dx1, stack[k], stack[k + 1], stack[k + 2], 0, stack[k + 3]);
                        dx1 = 0;
                    }
                    sp[0] = 0;
                }
                case 27 -> { // hhcurveto
                    int k = 0;
                    double dy1 = 0;
                    if ((sp[0] % 2) == 1) dy1 = stack[k++];
                    for (; k + 3 < sp[0]; k += 4) {
                        path.curveTo(stack[k], dy1, stack[k + 1], stack[k + 2], stack[k + 3], 0);
                        dy1 = 0;
                    }
                    sp[0] = 0;
                }
                case 30, 31 -> { // vhcurveto, hvcurveto
                    boolean horiz = (b0 == 31);
                    int k = 0;
                    while (k + 3 < sp[0]) {
                        boolean last = (sp[0] - (k + 4)) == 1;
                        double extra = last ? stack[k + 4] : 0;
                        if (horiz) path.curveTo(stack[k], 0, stack[k + 1], stack[k + 2], extra, stack[k + 3]);
                        else path.curveTo(0, stack[k], stack[k + 1], stack[k + 2], stack[k + 3], extra);
                        k += last ? 5 : 4;
                        horiz = !horiz;
                    }
                    sp[0] = 0;
                }
                case 10, 29 -> { // callsubr, callgsubr
                    IndexSlices subrs = (b0 == 10) ? lsubrs : gsubrs;
                    int idx = (int) stack[--sp[0]] + subrBias(subrs.count());
                    if (idx < 0 || idx >= subrs.count()) {
                        throw new IOException("CFF: call to missing subroutine " + idx);
                    }
                    byte[] subr = cff.readSlice(subrs.starts()[idx], subrs.lengths()[idx]);
                    execCharstring(subr, lsubrs, path, stack, sp, trans, nStems, haveWidth, vsindex, done, depth, seacParts);
                }
                case 11 -> { // return
                    depth[0]--;
                    return;
                }
                case 14 -> { // endchar
                    if (!cff2) {
                        int base = 0;
                        if (sp[0] == 5 || sp[0] == 1) base = takeWidth(stack, sp, haveWidth, true);
                        if (sp[0] - base == 4) {
                            seacParts[0] = new int[]{
                                    (int) Math.round(stack[base]),
                                    (int) Math.round(stack[base + 1]),
                                    (int) Math.round(stack[base + 2]),
                                    (int) Math.round(stack[base + 3])
                            };
                        }
                    }
                    sp[0] = 0;
                    done[0] = true;
                }
                case 15 -> { // vsindex (CFF2)
                    vsindex[0] = (int) stack[--sp[0]];
                    sp[0] = 0;
                }
                case 16 -> { // blend (CFF2): keep n default values, discard n*k deltas
                    int n = (int) stack[--sp[0]];
                    int k = (vsindex[0] >= 0 && vsindex[0] < regionCounts.length) ? regionCounts[vsindex[0]] : 0;
                    sp[0] = Math.max(0, sp[0] - n * k);
                }
                case 12 -> {
                    int op = bytes[i++] & 0xFF;
                    execEscape(op, path, stack, sp, trans);
                }
                default -> sp[0] = 0;
            }
        }
        depth[0]--;
    }

    private static int takeWidth(double[] stack, int[] sp, boolean[] haveWidth, boolean present) {
        if (!haveWidth[0] && present && sp[0] > 0) {
            haveWidth[0] = true;
            return 1;
        }
        haveWidth[0] = true;
        return 0;
    }

    private static void execEscape(int op, PathBuilder path, double[] s, int[] sp, double[] trans) {
        switch (op) {
            case 35 -> { // flex
                path.curveTo(s[0], s[1], s[2], s[3], s[4], s[5]);
                path.curveTo(s[6], s[7], s[8], s[9], s[10], s[11]);
                sp[0] = 0;
            }
            case 34 -> { // hflex
                path.curveTo(s[0], 0, s[1], s[2], s[3], 0);
                path.curveTo(s[4], 0, s[5], -s[2], s[6], 0);
                sp[0] = 0;
            }
            case 36 -> { // hflex1
                path.curveTo(s[0], s[1], s[2], s[3], s[4], 0);
                path.curveTo(s[5], 0, s[6], s[7], s[8], -(s[1] + s[3] + s[7]));
                sp[0] = 0;
            }
            case 37 -> { // flex1
                double dx = s[0] + s[2] + s[4] + s[6] + s[8];
                double dy = s[1] + s[3] + s[5] + s[7] + s[9];
                path.curveTo(s[0], s[1], s[2], s[3], s[4], s[5]);
                if (Math.abs(dx) > Math.abs(dy)) path.curveTo(s[6], s[7], s[8], s[9], s[10], -dy);
                else path.curveTo(s[6], s[7], s[8], s[9], -dx, s[10]);
                sp[0] = 0;
            }
            case 3 -> { double b = s[--sp[0]], a = s[--sp[0]]; s[sp[0]++] = (a != 0 && b != 0) ? 1 : 0; }
            case 4 -> { double b = s[--sp[0]], a = s[--sp[0]]; s[sp[0]++] = (a != 0 || b != 0) ? 1 : 0; }
            case 5 -> { double a = s[--sp[0]]; s[sp[0]++] = (a == 0) ? 1 : 0; }
            case 9 -> { s[sp[0] - 1] = Math.abs(s[sp[0] - 1]); }
            case 10 -> { double b = s[--sp[0]]; s[sp[0] - 1] += b; }
            case 11 -> { double b = s[--sp[0]]; s[sp[0] - 1] -= b; }
            case 12 -> { double b = s[--sp[0]], a = s[--sp[0]]; s[sp[0]++] = b == 0 ? 0 : a / b; }
            case 14 -> { s[sp[0] - 1] = -s[sp[0] - 1]; }
            case 15 -> { double b = s[--sp[0]], a = s[--sp[0]]; s[sp[0]++] = (a == b) ? 1 : 0; }
            case 18 -> { if (sp[0] > 0) sp[0]--; }
            case 20 -> { int idx = (int) s[--sp[0]]; double val = s[--sp[0]]; if (idx >= 0 && idx < trans.length) trans[idx] = val; }
            case 21 -> { int idx = (int) s[--sp[0]]; s[sp[0]++] = (idx >= 0 && idx < trans.length) ? trans[idx] : 0; }
            case 22 -> { double v2 = s[--sp[0]], v1 = s[--sp[0]], s2 = s[--sp[0]], s1 = s[--sp[0]]; s[sp[0]++] = v1 <= v2 ? s1 : s2; }
            case 23 -> { s[sp[0]++] = Math.random(); }
            case 24 -> { double b = s[--sp[0]]; s[sp[0] - 1] *= b; }
            case 26 -> { s[sp[0] - 1] = Math.sqrt(Math.abs(s[sp[0] - 1])); }
            case 27 -> { double top = s[sp[0] - 1]; s[sp[0]++] = top; }
            case 28 -> { double b = s[sp[0] - 1]; s[sp[0] - 1] = s[sp[0] - 2]; s[sp[0] - 2] = b; }
            case 29 -> {
                int idx = Math.max(0, (int) s[--sp[0]]);
                int pos = sp[0] - 1 - idx;
                s[sp[0]++] = (pos >= 0) ? s[pos] : 0;
            }
            case 30 -> {
                int j = (int) s[--sp[0]];
                int n = (int) s[--sp[0]];
                if (n > 0 && n <= sp[0]) {
                    int base = sp[0] - n;
                    double[] tmp = Arrays.copyOfRange(s, base, sp[0]);
                    int shift = ((j % n) + n) % n;
                    for (int k = 0; k < n; k++) {
                        s[base + k] = tmp[(n - shift + k) % n];
                    }
                }
            }
            default -> sp[0] = 0;
        }
    }

    private static final class PathBuilder {
        final List<List<float[]>> contours = new ArrayList<>();
        private List<float[]> current;
        double x;
        double y;

        void moveTo(double dx, double dy) {
            close();
            x += dx;
            y += dy;
            current = new ArrayList<>();
            current.add(new float[]{(float) x, (float) y, 1});
        }

        void lineTo(double dx, double dy) {
            if (current == null) moveTo(0, 0);
            x += dx;
            y += dy;
            current.add(new float[]{(float) x, (float) y, 1});
        }

        void curveTo(double dx1, double dy1, double dx2, double dy2, double dx3, double dy3) {
            if (current == null) moveTo(0, 0);
            double c1x = x + dx1;
            double c1y = y + dy1;
            double c2x = c1x + dx2;
            double c2y = c1y + dy2;
            x = c2x + dx3;
            y = c2y + dy3;
            current.add(new float[]{(float) c1x, (float) c1y, 0});
            current.add(new float[]{(float) c2x, (float) c2y, 0});
            current.add(new float[]{(float) x, (float) y, 1});
        }

        void close() {
            if (current == null) return;
            if (current.size() >= 2) {
                float[] first = current.getFirst();
                float[] last = current.getLast();
                if (last[2] != 0 && last[0] == first[0] && last[1] == first[1]) {
                    current.removeLast();
                }
            }
            if (current.size() >= 2) contours.add(current);
            current = null;
        }

        void writeInto(CompactGlyph out) {
            out.clear();
            for (List<float[]> c : contours) {
                for (float[] p : c) out.addPoint(p[0], p[1], p[2] != 0);
                out.addContourEnd(out.pointCount - 1);
            }
        }
    }

    // --- Table helpers (disk-backed slices only) ---

    private static IndexSlices readIndex(TableSource src, long pos, boolean cff2, long[] outEnd) throws IOException {
        byte[] countBytes = src.readSlice(pos, cff2 ? 4 : 2);
        BinaryReader cr = new BinaryReader(countBytes);
        long countL = cff2 ? cr.u32() : cr.u16();
        long cur = pos + (cff2 ? 4 : 2);
        if (countL == 0) {
            outEnd[0] = cur;
            return new IndexSlices(new long[0], new int[0]);
        }
        int count = (int) countL;
        int offSize = src.readSlice(cur, 1)[0] & 0xFF;
        if (offSize < 1 || offSize > 4) throw new IOException("CFF: invalid INDEX offset size " + offSize);
        cur += 1;

        byte[] offTable = src.readSlice(cur, (count + 1) * offSize);
        long[] offsets = new long[count + 1];
        int op = 0;
        for (int i = 0; i <= count; i++) {
            long v = 0;
            for (int k = 0; k < offSize; k++) v = (v << 8) | (offTable[op++] & 0xFF);
            offsets[i] = v;
        }
        long base = cur + (long) (count + 1) * offSize - 1; // 1-based offsets
        long[] starts = new long[count];
        int[] lengths = new int[count];
        for (int i = 0; i < count; i++) {
            starts[i] = base + offsets[i];
            lengths[i] = (int) (offsets[i + 1] - offsets[i]);
        }
        outEnd[0] = base + offsets[count];
        return new IndexSlices(starts, lengths);
    }

    private static Map<Integer, double[]> parseDict(byte[] bytes) {
        Map<Integer, double[]> dict = new HashMap<>();
        double[] operands = new double[48];
        int opLen = 0;
        int i = 0;
        while (i < bytes.length) {
            int b0 = bytes[i] & 0xFF;
            if (b0 <= 21 || b0 == 23 || b0 == 24) {
                int op = b0;
                i++;
                if (b0 == 12) op = 1200 + (bytes[i++] & 0xFF);
                if (op == 23) {
                    opLen = 0; // CFF2 Private blend discarded
                    continue;
                }
                dict.put(op, Arrays.copyOf(operands, opLen));
                opLen = 0;
            } else if (b0 == 28) {
                operands[opLen++] = (short) (((bytes[i + 1] & 0xFF) << 8) | (bytes[i + 2] & 0xFF));
                i += 3;
            } else if (b0 == 29) {
                operands[opLen++] = ((bytes[i + 1] & 0xFF) << 24)
                        | ((bytes[i + 2] & 0xFF) << 16)
                        | ((bytes[i + 3] & 0xFF) << 8)
                        | (bytes[i + 4] & 0xFF);
                i += 5;
            } else if (b0 == 30) {
                StringBuilder sb = new StringBuilder();
                i++;
                outer:
                while (i < bytes.length) {
                    int b = bytes[i++] & 0xFF;
                    for (int nib : new int[]{b >> 4, b & 0xF}) {
                        if (nib == 0xF) break outer;
                        sb.append(REAL_NIBBLES[nib]);
                    }
                }
                double v = 0;
                try {
                    if (!sb.isEmpty()) v = Double.parseDouble(sb.toString());
                } catch (NumberFormatException ignored) {
                }
                operands[opLen++] = v;
            } else if (b0 >= 32 && b0 <= 246) {
                operands[opLen++] = b0 - 139;
                i++;
            } else if (b0 >= 247 && b0 <= 250) {
                operands[opLen++] = (b0 - 247) * 256 + (bytes[i + 1] & 0xFF) + 108;
                i += 2;
            } else if (b0 >= 251 && b0 <= 254) {
                operands[opLen++] = -(b0 - 251) * 256 - (bytes[i + 1] & 0xFF) - 108;
                i += 2;
            } else {
                i++;
            }
        }
        return dict;
    }

    private static PrivateInfo readPrivate(TableSource src, long size, long offset, boolean cff2) throws IOException {
        if (size <= 0) return new PrivateInfo(new IndexSlices(new long[0], new int[0]), 0);
        Map<Integer, double[]> dict = parseDict(src.readSlice(offset, (int) size));
        double[] subrsOff = dict.get(19);
        long[] endHolder = new long[1];
        IndexSlices subrs = subrsOff != null
                ? readIndex(src, offset + (long) subrsOff[0], cff2, endHolder)
                : new IndexSlices(new long[0], new int[0]);
        double[] vsi = dict.get(22);
        return new PrivateInfo(subrs, vsi != null ? (int) vsi[0] : 0);
    }

    private static int[] readFdSelect(TableSource src, long pos, int numGlyphs) throws IOException {
        int format = src.readSlice(pos, 1)[0] & 0xFF;
        int[] out = new int[numGlyphs];
        if (format == 0) {
            byte[] data = src.readSlice(pos + 1, numGlyphs);
            for (int g = 0; g < numGlyphs; g++) out[g] = data[g] & 0xFF;
        } else if (format == 3 || format == 4) {
            boolean wide = (format == 4);
            int hdrLen = wide ? 4 : 2;
            int nRanges = wide
                    ? (int) new BinaryReader(src.readSlice(pos + 1, 4)).u32()
                    : new BinaryReader(src.readSlice(pos + 1, 2)).u16();
            int entryLen = wide ? 6 : 3;
            byte[] body = src.readSlice(pos + 1 + hdrLen, nRanges * entryLen + hdrLen);
            BinaryReader r = new BinaryReader(body);
            int first = wide ? (int) r.u32() : r.u16();
            for (int i = 0; i < nRanges; i++) {
                int fd = wide ? r.u16() : r.u8();
                int next = wide ? (int) r.u32() : r.u16();
                for (int g = first; g < next && g < numGlyphs; g++) out[g] = fd;
                first = next;
            }
        } else {
            throw new IOException("CFF: unsupported FDSelect format " + format);
        }
        return out;
    }

    private static String[] readCharset(
            TableSource src, long offset, int numGlyphs, IndexSlices strings, boolean cid) throws IOException {
        String[] names = new String[numGlyphs];
        names[0] = ".notdef";
        if (offset <= 2) {
            for (int g = 1; g < numGlyphs; g++) names[g] = sidToName(src, g, strings, cid);
            return names;
        }
        int format = src.readSlice(offset, 1)[0] & 0xFF;
        long cur = offset + 1;
        int filled = 1;
        if (format == 0) {
            byte[] data = src.readSlice(cur, (numGlyphs - 1) * 2);
            BinaryReader r = new BinaryReader(data);
            while (filled < numGlyphs) names[filled++] = sidToName(src, r.u16(), strings, cid);
        } else if (format == 1 || format == 2) {
            while (filled < numGlyphs) {
                int recLen = (format == 1) ? 3 : 4;
                byte[] rec = src.readSlice(cur, recLen);
                cur += recLen;
                BinaryReader r = new BinaryReader(rec);
                int first = r.u16();
                int left = (format == 1) ? r.u8() : r.u16();
                for (int k = 0; k <= left && filled < numGlyphs; k++) {
                    names[filled++] = sidToName(src, first + k, strings, cid);
                }
            }
        } else {
            throw new IOException("CFF: unsupported charset format " + format);
        }
        return names;
    }

    private static String sidToName(TableSource src, int sid, IndexSlices strings, boolean cid) throws IOException {
        if (cid) return sid == 0 ? ".notdef" : String.format("cid%05d", sid);
        if (sid < StandardNames.CFF_STANDARD_STRINGS.length) return StandardNames.CFF_STANDARD_STRINGS[sid];
        int idx = sid - StandardNames.CFF_STANDARD_STRINGS.length;
        if (idx >= 0 && idx < strings.count()) {
            byte[] b = src.readSlice(strings.starts()[idx], strings.lengths()[idx]);
            return new String(b, StandardCharsets.ISO_8859_1);
        }
        return "glyph" + sid;
    }

    private static int[] readRegionCounts(TableSource src, long offset) throws IOException {
        long base = offset + 2; // skip uint16 length prefix
        BinaryReader r = new BinaryReader(src.readSlice(base, 8));
        r.u16(); // format
        r.u32(); // regionListOffset
        int count = r.u16();
        byte[] offBytes = src.readSlice(base + 8, count * 4);
        BinaryReader or = new BinaryReader(offBytes);
        int[] counts = new int[count];
        for (int i = 0; i < count; i++) {
            long dataOff = or.u32();
            BinaryReader dr = new BinaryReader(src.readSlice(base + dataOff, 6));
            dr.u16(); // itemCount
            dr.u16(); // wordDeltaCount
            counts[i] = dr.u16(); // regionIndexCount
        }
        return counts;
    }

    private static int subrBias(int count) {
        return count < 1240 ? 107 : count < 33900 ? 1131 : 32768;
    }
}
