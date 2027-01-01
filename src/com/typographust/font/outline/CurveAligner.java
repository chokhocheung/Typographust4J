package com.typographust.font.outline;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Per-glyph outline alignment, segment degree promotion (harmonisation), and joint
 * cubic-to-quadratic conversion operating directly on {@link CompactGlyph}s.
 * <p>
 * Faithful Java port of {@code lib/font/curves.ts} designed for O(1) heap streaming:
 * every glyph is aligned independently on demand inside the build loop.
 */
public final class CurveAligner {
    private static final double MAX_DRIFT = 0.35;
    private static final double FAST_PATH_DRIFT = 0.08;
    private static final double SQRT3_OVER_36 = Math.sqrt(3.0) / 36.0;

    private CurveAligner() {}

    /** Normalized slant-compensated bounding box for comparing upright and italic masters. */
    public record Frame(double xMin, double yMin, double w, double h, double shear) {}

    private record Pt(double x, double y) {}

    private record Segment(Pt start, Pt[] controls) {
        int degree() {
            return controls.length + 1; // 1=line, 2=quadratic, 3=cubic
        }
    }

    private record ContourStats(int size, double cx, double cy, double w, double h, int sign) {}

    public record AlignResult(boolean matchedAny) {}

    public static Frame frameOf(CompactGlyph glyph, double italicAngle) {
        double shear = Math.tan(italicAngle * Math.PI / 180.0);
        if (glyph.pointCount == 0) return new Frame(0, 0, 1, 1, shear);

        double xMin = Double.POSITIVE_INFINITY;
        double yMin = Double.POSITIVE_INFINITY;
        double xMax = Double.NEGATIVE_INFINITY;
        double yMax = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < glyph.pointCount; i++) {
            double y = glyph.ys[i];
            double x = glyph.xs[i] + shear * y;
            if (x < xMin) xMin = x;
            if (x > xMax) xMax = x;
            if (y < yMin) yMin = y;
            if (y > yMax) yMax = y;
        }
        return new Frame(xMin, yMin, Math.max(1.0, xMax - xMin), Math.max(1.0, yMax - yMin), shear);
    }

    private static Pt norm(double x, double y, Frame f) {
        return new Pt((x + f.shear() * y - f.xMin()) / f.w(), (y - f.yMin()) / f.h());
    }

    /** Reverses every contour in place while keeping its first point first (CFF CCW → TrueType CW). */
    public static void reverseContoursInPlace(CompactGlyph g) {
        int start = 0;
        for (int c = 0; c < g.contourCount; c++) {
            int end = g.endPts[c];
            int left = start + 1;
            int right = end;
            while (left < right) {
                float tx = g.xs[left]; g.xs[left] = g.xs[right]; g.xs[right] = tx;
                float ty = g.ys[left]; g.ys[left] = g.ys[right]; g.ys[right] = ty;
                byte to = g.onCurve[left]; g.onCurve[left] = g.onCurve[right]; g.onCurve[right] = to;
                left++;
                right--;
            }
            start = end + 1;
        }
    }

    /** Computes the horizontal ink center of a glyph (falls back to advance/2 when empty). */
    public static double inkCenter(CompactGlyph g) {
        if (g.pointCount == 0) return g.advance / 2.0;
        float xMin = Float.POSITIVE_INFINITY;
        float xMax = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < g.pointCount; i++) {
            float x = g.xs[i];
            if (x < xMin) xMin = x;
            if (x > xMax) xMax = x;
        }
        return (xMin + xMax) / 2.0;
    }

    /**
     * Aligns {@code others} against {@code def} for a single glyph ID.
     * <ul>
     *   <li>{@code outBase} receives the (possibly harmonized/quadratized) default outline</li>
     *   <li>{@code outAligned[k]} receives the aligned master outline when matched; {@code matched[k]} reports success</li>
     * </ul>
     * When all faces are quadratic and already point-compatible, keeps {@code def}'s own points untouched.
     */
    public static boolean assembleGlyph(
            CompactGlyph def,
            boolean defCubic,
            double defItalicAngle,
            CompactGlyph[] others,
            boolean[] otherCubic,
            double[] otherItalicAngle,
            boolean[] present,
            double tolerance,
            CompactGlyph outBase,
            CompactGlyph[] outAligned,
            boolean[] matched) {
        int count = others.length;
        Arrays.fill(matched, false);

        boolean allQuadratic = !defCubic;
        for (int k = 0; k < count; k++) {
            if (present[k] && otherCubic[k]) {
                allQuadratic = false;
                break;
            }
        }

        Frame defFrame = frameOf(def, defItalicAngle);
        Frame[] frames = new Frame[count];
        for (int k = 0; k < count; k++) {
            if (present[k]) frames[k] = frameOf(others[k], otherItalicAngle[k]);
        }

        // Fast path for pure-quadratic families (keeps exact original points & implied midpoints)
        if (allQuadratic) {
            boolean allMatched = true;
            for (int k = 0; k < count; k++) {
                if (!present[k]) continue;
                if (alignPoints(def, defFrame, others[k], frames[k], outAligned[k])) {
                    matched[k] = true;
                } else {
                    allMatched = false;
                }
            }
            if (allMatched) {
                outBase.copyFrom(def);
                return true;
            }
        }

        // Segment-level path: handles CFF cubic <-> quadratic and differing on/off optimizations
        List<List<Segment>> baseContours = toContours(def, defCubic);
        if (baseContours == null) {
            if (defCubic) quadratize(def, tolerance, outBase);
            else outBase.copyFrom(def);
            Arrays.fill(matched, false);
            return false;
        }

        List<List<List<Segment>>> otherContours = new ArrayList<>(count);
        for (int k = 0; k < count; k++) otherContours.add(null);
        boolean segmentGainedNothing = allQuadratic;
        int memberCount = 0;

        for (int k = 0; k < count; k++) {
            if (!present[k]) continue;
            if (matched[k]) {
                List<List<Segment>> cs = toContours(outAligned[k], false);
                otherContours.set(k, cs);
                if (cs != null) memberCount++;
                continue;
            }
            List<List<Segment>> cs = toContours(others[k], otherCubic[k]);
            if (cs != null) {
                List<List<Segment>> aligned = alignContours(baseContours, defFrame, cs, frames[k]);
                if (aligned != null) {
                    otherContours.set(k, aligned);
                    memberCount++;
                    segmentGainedNothing = false;
                }
            }
        }

        if (segmentGainedNothing) {
            outBase.copyFrom(def);
            return memberCount > 0;
        }

        if (memberCount == 0) {
            if (defCubic) quadratize(def, tolerance, outBase);
            else outBase.copyFrom(def);
            Arrays.fill(matched, false);
            return false;
        }

        // Harmonize base + all matched masters together
        List<List<List<Segment>>> sets = new ArrayList<>(memberCount + 1);
        int[] memberIndices = new int[memberCount];
        sets.add(baseContours);
        int mi = 0;
        for (int k = 0; k < count; k++) {
            List<List<Segment>> oc = otherContours.get(k);
            if (oc != null) {
                memberIndices[mi++] = k;
                sets.add(oc);
            }
        }

        List<List<List<Segment>>> harmonized = harmonize(sets);
        CompactGlyph[] emitted = new CompactGlyph[harmonized.size()];
        emitted[0] = outBase;
        for (int i = 0; i < memberCount; i++) {
            emitted[i + 1] = outAligned[memberIndices[i]];
        }
        emitTogether(harmonized, tolerance, emitted);

        outBase.advance = def.advance;
        outBase.lsb = def.lsb;
        Arrays.fill(matched, false);
        for (int i = 0; i < memberCount; i++) {
            int k = memberIndices[i];
            matched[k] = true;
            outAligned[k].advance = others[k].advance;
            outAligned[k].lsb = others[k].lsb;
        }
        return true;
    }

    /** Converts a single cubic outline to quadratic (used when a CFF glyph has no matched partners). */
    public static void quadratize(CompactGlyph glyph, double tolerance, CompactGlyph out) {
        if (glyph.pointCount == 0) {
            out.clear();
            out.advance = glyph.advance;
            out.lsb = glyph.lsb;
            return;
        }
        List<List<Segment>> contours = toContours(glyph, true);
        if (contours != null) {
            emitTogether(List.of(contours), tolerance, new CompactGlyph[]{out});
            out.advance = glyph.advance;
            out.lsb = glyph.lsb;
            return;
        }
        // Fallback for malformed cubic contour: keep only on-curve points
        out.clear();
        int start = 0;
        for (int c = 0; c < glyph.contourCount; c++) {
            int end = glyph.endPts[c];
            int before = out.pointCount;
            for (int i = start; i <= end; i++) {
                if (glyph.onCurve[i] != 0) out.addPoint(glyph.xs[i], glyph.ys[i], true);
            }
            if (out.pointCount > before) out.addContourEnd(out.pointCount - 1);
            start = end + 1;
        }
        out.advance = glyph.advance;
        out.lsb = glyph.lsb;
    }

    /** Point-level alignment for pure-quadratic glyphs sharing identical point structure. */
    private static boolean alignPoints(
            CompactGlyph base, Frame baseFrame, CompactGlyph other, Frame otherFrame, CompactGlyph out) {
        if (base.pointCount != other.pointCount || base.contourCount != other.contourCount) return false;
        if (base.pointCount == 0) {
            out.clear();
            out.advance = other.advance;
            out.lsb = other.lsb;
            return true;
        }

        int cc = base.contourCount;
        // Fast path: identical contour order, on/off pattern, winding, and small drift
        boolean sameOrder = true;
        int start = 0;
        for (int c = 0; c < cc && sameOrder; c++) {
            int endA = base.endPts[c];
            int endB = other.endPts[c];
            if (endA != endB) {
                sameOrder = false;
                break;
            }
            for (int i = start; i <= endA; i++) {
                if (base.onCurve[i] != other.onCurve[i]) {
                    sameOrder = false;
                    break;
                }
            }
            if (sameOrder && Math.signum(contourAreaPoints(base, start, endA))
                    != Math.signum(contourAreaPoints(other, start, endB))) {
                sameOrder = false;
            }
            start = endA + 1;
        }

        if (sameOrder) {
            double drift = 0.0;
            for (int i = 0; i < base.pointCount; i++) {
                Pt p = norm(base.xs[i], base.ys[i], baseFrame);
                Pt q = norm(other.xs[i], other.ys[i], otherFrame);
                drift += Math.hypot(p.x() - q.x(), p.y() - q.y());
            }
            if (drift / base.pointCount < FAST_PATH_DRIFT) {
                out.copyFrom(other);
                return true;
            }
        }

        // General point-level pairing + rotation search
        List<ContourStats> statsA = new ArrayList<>(cc);
        List<ContourStats> statsB = new ArrayList<>(cc);
        int[] startA = new int[cc];
        int[] lenA = new int[cc];
        int[] startB = new int[cc];
        int[] lenB = new int[cc];

        int sA = 0;
        int sB = 0;
        for (int c = 0; c < cc; c++) {
            startA[c] = sA;
            lenA[c] = base.endPts[c] - sA + 1;
            statsA.add(statsOfPoints(base, sA, base.endPts[c], baseFrame));
            sA = base.endPts[c] + 1;

            startB[c] = sB;
            lenB[c] = other.endPts[c] - sB + 1;
            statsB.add(statsOfPoints(other, sB, other.endPts[c], otherFrame));
            sB = other.endPts[c] + 1;
        }

        int[] assigned = pairContours(statsA, statsB);
        if (assigned == null) return false;

        out.clear();
        out.ensureContours(cc);
        out.ensurePoints(base.pointCount);

        for (int c = 0; c < cc; c++) {
            int j = assigned[c];
            int n = lenA[c];
            int sa = startA[c];
            int sb = startB[j];

            double[] bx = new double[n];
            double[] by = new double[n];
            byte[] bon = new byte[n];
            for (int k = 0; k < n; k++) {
                bx[k] = other.xs[sb + k];
                by[k] = other.ys[sb + k];
                bon[k] = other.onCurve[sb + k];
            }

            double areaA = contourAreaPoints(base, sa, sa + n - 1);
            double areaB = contourAreaArrays(bx, by, n);
            if (areaB != 0.0 && Math.signum(areaB) != Math.signum(areaA)) {
                for (int l = 1, r = n - 1; l < r; l++, r--) {
                    double tx = bx[l]; bx[l] = bx[r]; bx[r] = tx;
                    double ty = by[l]; by[l] = by[r]; by[r] = ty;
                    byte to = bon[l]; bon[l] = bon[r]; bon[r] = to;
                }
            }

            Pt[] pa = new Pt[n];
            Pt[] pb = new Pt[n];
            for (int k = 0; k < n; k++) {
                pa[k] = norm(base.xs[sa + k], base.ys[sa + k], baseFrame);
                pb[k] = norm(bx[k], by[k], otherFrame);
            }

            int best = -1;
            double bestCost = Double.POSITIVE_INFINITY;
            for (int rot = 0; rot < n; rot++) {
                boolean ok = true;
                for (int k = 0; k < n; k++) {
                    if (base.onCurve[sa + k] != bon[(k + rot) % n]) {
                        ok = false;
                        break;
                    }
                }
                if (!ok) continue;
                double cost = rotationCost(pa, pb, rot);
                if (cost < bestCost - 1e-9) {
                    best = rot;
                    bestCost = cost;
                }
            }
            if (best < 0 || bestCost > MAX_DRIFT) return false;

            for (int k = 0; k < n; k++) {
                int srcIdx = (k + best) % n;
                out.addPoint((float) bx[srcIdx], (float) by[srcIdx], bon[srcIdx] != 0);
            }
            out.addContourEnd(out.pointCount - 1);
        }
        out.advance = other.advance;
        out.lsb = other.lsb;
        return true;
    }

    private static List<List<Segment>> toContours(CompactGlyph g, boolean cubic) {
        List<List<Segment>> out = new ArrayList<>(g.contourCount);
        int start = 0;
        for (int c = 0; c < g.contourCount; c++) {
            int end = g.endPts[c];
            int n = end - start + 1;
            start = end + 1;
            if (n <= 0) continue;
            List<Segment> contour = cubic ? cubicContour(g, start - n, n) : quadraticContour(g, start - n, n);
            if (contour == null) return null;
            if (!contour.isEmpty()) out.add(contour);
        }
        return out;
    }

    private static List<Segment> cubicContour(CompactGlyph g, int start, int n) {
        if (g.onCurve[start] == 0) return null;
        List<Segment> segs = new ArrayList<>();
        int i = 0;
        while (i < n) {
            int p0 = start + i;
            int p1 = start + (i + 1) % n;
            if (n == 1 || g.onCurve[p1] != 0) {
                segs.add(new Segment(new Pt(g.xs[p0], g.ys[p0]), new Pt[0]));
                i += 1;
            } else {
                int p2 = start + (i + 2) % n;
                if (g.onCurve[p2] != 0) return null;
                segs.add(new Segment(
                        new Pt(g.xs[p0], g.ys[p0]),
                        new Pt[]{new Pt(g.xs[p1], g.ys[p1]), new Pt(g.xs[p2], g.ys[p2])}));
                i += 3;
            }
        }
        return i == n ? segs : null;
    }

    private static List<Segment> quadraticContour(CompactGlyph g, int start, int n) {
        int first = -1;
        for (int i = 0; i < n; i++) {
            if (g.onCurve[start + i] != 0) {
                first = i;
                break;
            }
        }

        List<Pt> ringPt = new ArrayList<>(n + 1);
        List<Boolean> ringOn = new ArrayList<>(n + 1);
        if (first < 0) {
            Pt p0 = new Pt(g.xs[start], g.ys[start]);
            Pt p1 = new Pt(g.xs[start + (1 % n)], g.ys[start + (1 % n)]);
            ringPt.add(mid(p0, p1));
            ringOn.add(true);
            for (int i = 1; i < n; i++) {
                ringPt.add(new Pt(g.xs[start + i], g.ys[start + i]));
                ringOn.add(false);
            }
            ringPt.add(p0);
            ringOn.add(false);
        } else {
            for (int k = 0; k < n; k++) {
                int idx = start + (first + k) % n;
                ringPt.add(new Pt(g.xs[idx], g.ys[idx]));
                ringOn.add(g.onCurve[idx] != 0);
            }
        }

        List<Segment> segs = new ArrayList<>();
        int m = ringPt.size();
        int i = 0;
        while (i < m) {
            Pt sp = ringPt.get(i);
            List<Pt> offs = new ArrayList<>();
            int j = i + 1;
            while (j < m && !ringOn.get(j)) {
                offs.add(ringPt.get(j));
                j++;
            }
            if (offs.isEmpty()) {
                segs.add(new Segment(sp, new Pt[0]));
            } else {
                Pt s = sp;
                for (int k = 0; k < offs.size(); k++) {
                    segs.add(new Segment(s, new Pt[]{offs.get(k)}));
                    if (k < offs.size() - 1) s = mid(offs.get(k), offs.get(k + 1));
                }
            }
            i = j;
        }
        return segs;
    }

    private static List<List<Segment>> alignContours(
            List<List<Segment>> base, Frame baseFrame, List<List<Segment>> other, Frame otherFrame) {
        if (base.size() != other.size()) return null;

        List<ContourStats> statsA = new ArrayList<>(base.size());
        List<ContourStats> statsB = new ArrayList<>(other.size());
        for (List<Segment> c : base) statsA.add(statsOfContour(c, baseFrame));
        for (List<Segment> c : other) statsB.add(statsOfContour(c, otherFrame));

        int[] assigned = pairContours(statsA, statsB);
        if (assigned == null) return null;

        List<List<Segment>> out = new ArrayList<>(base.size());
        for (int i = 0; i < base.size(); i++) {
            List<Segment> bSegs = base.get(i);
            List<Segment> oSegs = other.get(assigned[i]);
            double areaB = contourArea(bSegs);
            double areaO = contourArea(oSegs);
            if (areaO != 0.0 && Math.signum(areaO) != Math.signum(areaB)) {
                oSegs = reverseContour(oSegs);
            }

            int n = bSegs.size();
            Pt[] pa = new Pt[n];
            Pt[] pb = new Pt[n];
            for (int k = 0; k < n; k++) {
                pa[k] = norm(bSegs.get(k).start().x(), bSegs.get(k).start().y(), baseFrame);
                pb[k] = norm(oSegs.get(k).start().x(), oSegs.get(k).start().y(), otherFrame);
            }

            int best = 0;
            double bestCost = rotationCost(pa, pb, 0);
            if (bestCost > 0.02) {
                for (int r = 1; r < n; r++) {
                    double cost = rotationCost(pa, pb, r);
                    if (cost < bestCost - 1e-9) {
                        best = r;
                        bestCost = cost;
                    }
                }
            }
            if (bestCost > MAX_DRIFT) return null;

            List<Segment> rotated = new ArrayList<>(n);
            for (int k = 0; k < n; k++) rotated.add(oSegs.get((k + best) % n));
            out.add(rotated);
        }
        return out;
    }

    private static List<Segment> reverseContour(List<Segment> c) {
        int n = c.size();
        List<Segment> out = new ArrayList<>(n);
        out.add(new Segment(c.getFirst().start(), reversePts(c.get(n - 1).controls())));
        for (int k = n - 1; k >= 1; k--) {
            out.add(new Segment(c.get(k).start(), reversePts(c.get(k - 1).controls())));
        }
        return out;
    }

    private static Pt[] reversePts(Pt[] src) {
        Pt[] out = new Pt[src.length];
        for (int i = 0; i < src.length; i++) out[i] = src[src.length - 1 - i];
        return out;
    }

    private static List<List<List<Segment>>> harmonize(List<List<List<Segment>>> sets) {
        List<List<List<Segment>>> out = new ArrayList<>(sets.size());
        for (List<List<Segment>> set : sets) {
            List<List<Segment>> newSet = new ArrayList<>(set.size());
            for (int c = 0; c < set.size(); c++) {
                List<Segment> contour = set.get(c);
                List<Segment> newContour = new ArrayList<>(contour.size());
                for (int s = 0; s < contour.size(); s++) {
                    int maxDeg = 1;
                    for (List<List<Segment>> other : sets) {
                        maxDeg = Math.max(maxDeg, other.get(c).get(s).degree());
                    }
                    Segment seg = contour.get(s);
                    Pt end = contour.get((s + 1) % contour.size()).start();
                    newContour.add(elevate(seg, end, maxDeg));
                }
                newSet.add(newContour);
            }
            out.add(newSet);
        }
        return out;
    }

    private static Segment elevate(Segment seg, Pt end, int degree) {
        int have = seg.degree();
        if (have >= degree) return seg;
        Pt p0 = seg.start();
        if (have == 1) {
            if (degree == 2) return new Segment(p0, new Pt[]{mid(p0, end)});
            return new Segment(p0, new Pt[]{lerp(p0, end, 1.0 / 3.0), lerp(p0, end, 2.0 / 3.0)});
        }
        // Quadratic -> cubic (exact)
        Pt q = seg.controls()[0];
        return new Segment(p0, new Pt[]{lerp(p0, q, 2.0 / 3.0), lerp(end, q, 2.0 / 3.0)});
    }

    private static void emitTogether(List<List<List<Segment>>> sets, double tolerance, CompactGlyph[] outs) {
        List<List<Segment>> first = sets.getFirst();
        int cc = first.size();
        int[][] pieces = new int[cc][];
        for (int c = 0; c < cc; c++) {
            List<Segment> fc = first.get(c);
            pieces[c] = new int[fc.size()];
            for (int s = 0; s < fc.size(); s++) {
                if (fc.get(s).controls().length < 2) {
                    pieces[c][s] = 1;
                    continue;
                }
                int maxPieces = 1;
                for (List<List<Segment>> set : sets) {
                    List<Segment> cs = set.get(c);
                    Segment sg = cs.get(s);
                    Pt end = cs.get((s + 1) % cs.size()).start();
                    maxPieces = Math.max(maxPieces,
                            piecesFor(sg.start(), sg.controls()[0], sg.controls()[1], end, tolerance));
                }
                pieces[c][s] = maxPieces;
            }
        }

        for (int m = 0; m < sets.size(); m++) {
            List<List<Segment>> set = sets.get(m);
            CompactGlyph out = outs[m];
            out.clear();
            for (int c = 0; c < set.size(); c++) {
                List<Segment> contour = set.get(c);
                for (int s = 0; s < contour.size(); s++) {
                    Segment seg = contour.get(s);
                    Pt end = contour.get((s + 1) % contour.size()).start();
                    out.addPoint(Math.round(seg.start().x()), Math.round(seg.start().y()), true);
                    if (seg.controls().length == 1) {
                        Pt q = seg.controls()[0];
                        out.addPoint(Math.round(q.x()), Math.round(q.y()), false);
                    } else if (seg.controls().length == 2) {
                        int count = pieces[c][s];
                        for (int k = 0; k < count; k++) {
                            Pt[] sub = subCubic(
                                    seg.start(), seg.controls()[0], seg.controls()[1], end,
                                    (double) k / count, (double) (k + 1) / count);
                            double qx = (3.0 * (sub[1].x() + sub[2].x()) - (sub[0].x() + sub[3].x())) / 4.0;
                            double qy = (3.0 * (sub[1].y() + sub[2].y()) - (sub[0].y() + sub[3].y())) / 4.0;
                            out.addPoint(Math.round(qx), Math.round(qy), false);
                            if (k < count - 1) {
                                out.addPoint(Math.round(sub[3].x()), Math.round(sub[3].y()), true);
                            }
                        }
                    }
                }
                out.addContourEnd(out.pointCount - 1);
            }
        }
    }

    private static int piecesFor(Pt p0, Pt p1, Pt p2, Pt p3, double tolerance) {
        double x = p0.x() - 3 * p1.x() + 3 * p2.x() - p3.x();
        double y = p0.y() - 3 * p1.y() + 3 * p2.y() - p3.y();
        double error = SQRT3_OVER_36 * Math.hypot(x, y);
        if (error <= tolerance) return 1;
        return Math.min(16, (int) Math.ceil(Math.cbrt(error / tolerance)));
    }

    private static Pt[] subCubic(Pt p0, Pt p1, Pt p2, Pt p3, double t0, double t1) {
        Pt[] right = t0 > 0 ? splitCubic(p0, p1, p2, p3, t0)[1] : new Pt[]{p0, p1, p2, p3};
        if (t1 >= 1.0) return right;
        return splitCubic(right[0], right[1], right[2], right[3], (t1 - t0) / (1.0 - t0))[0];
    }

    private static Pt[][] splitCubic(Pt a, Pt b, Pt c, Pt d, double t) {
        Pt ab = lerp(a, b, t);
        Pt bc = lerp(b, c, t);
        Pt cd = lerp(c, d, t);
        Pt abc = lerp(ab, bc, t);
        Pt bcd = lerp(bc, cd, t);
        Pt m = lerp(abc, bcd, t);
        return new Pt[][]{{a, ab, abc, m}, {m, bcd, cd, d}};
    }

    private static int[] pairContours(List<ContourStats> a, List<ContourStats> b) {
        record Pair(int i, int j, double d) {}
        List<Pair> pairs = new ArrayList<>();
        for (int i = 0; i < a.size(); i++) {
            ContourStats p = a.get(i);
            for (int j = 0; j < b.size(); j++) {
                ContourStats q = b.get(j);
                if (p.size() != q.size()) continue;
                double d = Math.hypot(p.cx() - q.cx(), p.cy() - q.cy())
                        + 0.5 * (Math.abs(p.w() - q.w()) + Math.abs(p.h() - q.h()))
                        + (p.sign() != q.sign() ? 10.0 : 0.0)
                        + (i == j ? -1e-6 : 0.0);
                pairs.add(new Pair(i, j, d));
            }
        }
        pairs.sort(Comparator.comparingDouble(Pair::d));
        int[] assigned = new int[a.size()];
        Arrays.fill(assigned, -1);
        boolean[] used = new boolean[b.size()];
        for (Pair p : pairs) {
            if (assigned[p.i()] >= 0 || used[p.j()]) continue;
            assigned[p.i()] = p.j();
            used[p.j()] = true;
        }
        for (int v : assigned) if (v < 0) return null;
        return assigned;
    }

    private static double rotationCost(Pt[] a, Pt[] b, int r) {
        double sum = 0.0;
        int n = a.length;
        for (int i = 0; i < n; i++) {
            Pt p = a[i];
            Pt q = b[(i + r) % n];
            sum += Math.hypot(p.x() - q.x(), p.y() - q.y());
        }
        return sum / n;
    }

    private static ContourStats statsOfContour(List<Segment> c, Frame f) {
        double xMin = Double.POSITIVE_INFINITY;
        double yMin = Double.POSITIVE_INFINITY;
        double xMax = Double.NEGATIVE_INFINITY;
        double yMax = Double.NEGATIVE_INFINITY;
        for (Segment seg : c) {
            Pt q = norm(seg.start().x(), seg.start().y(), f);
            if (q.x() < xMin) xMin = q.x();
            if (q.x() > xMax) xMax = q.x();
            if (q.y() < yMin) yMin = q.y();
            if (q.y() > yMax) yMax = q.y();
            for (Pt ctrl : seg.controls()) {
                Pt cq = norm(ctrl.x(), ctrl.y(), f);
                if (cq.x() < xMin) xMin = cq.x();
                if (cq.x() > xMax) xMax = cq.x();
                if (cq.y() < yMin) yMin = cq.y();
                if (cq.y() > yMax) yMax = cq.y();
            }
        }
        double area = contourArea(c);
        return new ContourStats(c.size(), (xMin + xMax) / 2.0, (yMin + yMax) / 2.0,
                xMax - xMin, yMax - yMin, (int) Math.signum(area));
    }

    private static ContourStats statsOfPoints(CompactGlyph g, int start, int end, Frame f) {
        double xMin = Double.POSITIVE_INFINITY;
        double yMin = Double.POSITIVE_INFINITY;
        double xMax = Double.NEGATIVE_INFINITY;
        double yMax = Double.NEGATIVE_INFINITY;
        for (int i = start; i <= end; i++) {
            Pt q = norm(g.xs[i], g.ys[i], f);
            if (q.x() < xMin) xMin = q.x();
            if (q.x() > xMax) xMax = q.x();
            if (q.y() < yMin) yMin = q.y();
            if (q.y() > yMax) yMax = q.y();
        }
        double area = contourAreaPoints(g, start, end);
        return new ContourStats(end - start + 1, (xMin + xMax) / 2.0, (yMin + yMax) / 2.0,
                xMax - xMin, yMax - yMin, (int) Math.signum(area));
    }

    private static double contourArea(List<Segment> c) {
        List<Pt> poly = new ArrayList<>();
        for (Segment seg : c) {
            poly.add(seg.start());
            poly.addAll(Arrays.asList(seg.controls()));
        }
        double area = 0.0;
        int n = poly.size();
        for (int i = 0; i < n; i++) {
            Pt a = poly.get(i);
            Pt b = poly.get((i + 1) % n);
            area += a.x() * b.y() - b.x() * a.y();
        }
        return area / 2.0;
    }

    private static double contourAreaPoints(CompactGlyph g, int start, int end) {
        double area = 0.0;
        for (int i = start; i <= end; i++) {
            int j = (i == end) ? start : i + 1;
            area += (double) g.xs[i] * g.ys[j] - (double) g.xs[j] * g.ys[i];
        }
        return area / 2.0;
    }

    private static double contourAreaArrays(double[] xs, double[] ys, int n) {
        double area = 0.0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            area += xs[i] * ys[j] - xs[j] * ys[i];
        }
        return area / 2.0;
    }

    private static Pt mid(Pt a, Pt b) {
        return new Pt((a.x() + b.x()) * 0.5, (a.y() + b.y()) * 0.5);
    }

    private static Pt lerp(Pt a, Pt b, double t) {
        return new Pt(a.x() + (b.x() - a.x()) * t, a.y() + (b.y() - a.y()) * t);
    }
}
