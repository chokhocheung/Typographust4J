package com.typographust.font.synthesis;

import com.typographust.font.outline.CompactGlyph;

/**
 * Outline deformation recipe for synthetic masters.
 * Every operation strictly preserves contour count, point count, and point order so
 * {@code gvar} deltas can be computed by subtracting the default master.
 * <p>
 * Enhancements over naive vertex-normal offsetting:
 * <ol>
 *   <li><b>Counter clamping &amp; thin-stroke anti-inversion:</b> detects inner counters (opposite
 *       winding to the outer contour) and caps inward expansion to a safe fraction of each counter's
 *       own width/height so holes (e.g. {@code e}, {@code o}, {@code 口}, {@code 目}, {@code 國})
 *       never collapse or self-invert; clamps thinning against glyph bounds to prevent breakups.</li>
 *   <li><b>Exact line-line offset intersection + curve tangent compensation:</b> on-curve corner
 *       vertices intersect the offset adjacent edges directly for crisp corners (clamped by
 *       {@link #MAX_MITER} to suppress acute spikes), while off-curve Bezier controls track smooth
 *       averaged normals.</li>
 *   <li><b>Anisotropic emboldening:</b> scales vertical (horizontal-stroke) offset by
 *       {@code yWeightRatio} (e.g. {@code 0.45} for Ming/Song fonts).</li>
 * </ol>
 */
public record Deformation(
        double weight,
        double grade,
        double slant,
        double widthScale,
        double heightScale,
        double tracking,
        double advanceDelta,
        double yShift,
        double yWeightRatio
) {
    /** How much of the outline growth is returned to proportional advance width (calibrated on Noto Sans TC: ~0.53–0.56). */
    private static final double ADVANCE_COMPENSATION = 0.55;
    /** Preserves right angles (sqrt(2) = 1.414) while preventing 2x spikes at acute CJK hooks/joins. */
    private static final double MAX_MITER = 1.45;
    /** Maximum fraction of a counter's width/height consumed by both opposing walls during emboldening. */
    private static final double MAX_COUNTER_FILL = 0.72; // 0.36 per side
    /** Maximum fraction of a contour's width/height removed during thinning to avoid contour inversion. */
    private static final double MAX_THIN_RATIO = 0.72; // 0.36 per side

    public static final Deformation IDENTITY = new Deformation(0, 0, 0, 1, 1, 0, 0, 0, 1.0);

    public Deformation(
            double weight,
            double grade,
            double slant,
            double widthScale,
            double heightScale,
            double tracking,
            double advanceDelta,
            double yShift) {
        this(weight, grade, slant, widthScale, heightScale, tracking, advanceDelta, yShift, 1.0);
    }

    public boolean isIdentity() {
        return weight == 0
                && grade == 0
                && slant == 0
                && widthScale == 1
                && heightScale == 1
                && tracking == 0
                && advanceDelta == 0
                && yShift == 0;
    }

    public Deformation withWeight(double v) {
        return new Deformation(v, grade, slant, widthScale, heightScale, tracking, advanceDelta, yShift, yWeightRatio);
    }

    public Deformation withGrade(double v) {
        return new Deformation(weight, v, slant, widthScale, heightScale, tracking, advanceDelta, yShift, yWeightRatio);
    }

    public Deformation withSlant(double v) {
        return new Deformation(weight, grade, v, widthScale, heightScale, tracking, advanceDelta, yShift, yWeightRatio);
    }

    public Deformation withWidthScale(double v) {
        return new Deformation(weight, grade, slant, v, heightScale, tracking, advanceDelta, yShift, yWeightRatio);
    }

    public Deformation withHeightScale(double v) {
        return new Deformation(weight, grade, slant, widthScale, v, tracking, advanceDelta, yShift, yWeightRatio);
    }

    public Deformation withTracking(double v) {
        return new Deformation(weight, grade, slant, widthScale, heightScale, v, advanceDelta, yShift, yWeightRatio);
    }

    public Deformation withAdvanceDelta(double v) {
        return new Deformation(weight, grade, slant, widthScale, heightScale, tracking, v, yShift, yWeightRatio);
    }

    public Deformation withYShift(double v) {
        return new Deformation(weight, grade, slant, widthScale, heightScale, tracking, advanceDelta, v, yWeightRatio);
    }

    public Deformation withYWeightRatio(double v) {
        return new Deformation(weight, grade, slant, widthScale, heightScale, tracking, advanceDelta, yShift, v);
    }

    /** Returns a copy with weight and grade scaled (used for per-glyph mixed CJK/Latin scaling). */
    public Deformation withScaledStroke(double factor) {
        if (factor == 1.0 || (weight == 0.0 && grade == 0.0)) return this;
        return new Deformation(
                weight * factor, grade * factor, slant, widthScale, heightScale,
                tracking, advanceDelta, yShift, yWeightRatio);
    }

    /**
     * Applies this deformation to {@code source} and writes the result into reusable {@code target}.
     * Zero per-point heap allocations.
     */
    public void applyInto(CompactGlyph source, CompactGlyph target) {
        applyInto(source, target, false);
    }

    /**
     * Applies this deformation to {@code source} and writes the result into reusable {@code target}.
     * When {@code fixedAdvance} is {@code true} (used for full-width CJK ideographs), emboldening
     * stays centered inside the em box and {@code advance} is preserved unchanged.
     */
    public void applyInto(CompactGlyph source, CompactGlyph target, boolean fixedAdvance) {
        int n = source.pointCount;
        int cc = source.contourCount;
        target.ensureContours(cc);
        target.ensurePoints(n);
        System.arraycopy(source.endPts, 0, target.endPts, 0, cc);
        System.arraycopy(source.onCurve, 0, target.onCurve, 0, n);
        target.contourCount = cc;
        target.pointCount = n;

        double thickness = weight + grade;
        if (thickness != 0 && n > 0) {
            emboldenInto(source, target, thickness, yWeightRatio);
        } else if (n > 0) {
            System.arraycopy(source.xs, 0, target.xs, 0, n);
            System.arraycopy(source.ys, 0, target.ys, 0, n);
        }

        double shear = Math.tan(slant * Math.PI / 180.0);
        double weightShift = fixedAdvance ? 0.0 : weight;
        double trackingShift = tracking / 2.0;

        float xMin = Float.POSITIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            double y = target.ys[i] * heightScale + yShift;
            double x = target.xs[i] * widthScale + shear * y + weightShift + trackingShift;
            float fx = (float) x;
            target.xs[i] = fx;
            target.ys[i] = (float) y;
            if (fx < xMin) xMin = fx;
        }

        double adv = source.advance;
        if (fixedAdvance) {
            adv = Math.max(0.0, adv * widthScale + tracking + advanceDelta);
        } else if (adv > 0) {
            adv = adv * widthScale + 2.0 * weight * ADVANCE_COMPENSATION + tracking + advanceDelta;
            adv = Math.max(0.0, adv);
        }
        target.advance = (int) Math.round(adv);
        target.lsb = n > 0 ? Math.round(xMin) : source.lsb;
    }

    /**
     * Offsets each contour with:
     * <ul>
     *   <li>Per-contour counter clamping (prevents inner holes from collapsing when emboldening)</li>
     *   <li>Per-contour thin-stroke clamping (prevents outer contours from inverting when thinning)</li>
     *   <li>Exact line-line offset intersection on on-curve corners (sharp edges stay crisp)</li>
     *   <li>Smooth tangent-averaged normals on off-curve Bezier control points</li>
     * </ul>
     */
    private static void emboldenInto(CompactGlyph src, CompactGlyph dst, double amount, double yRatio) {
        double totalArea = 0.0;
        int start = 0;
        for (int c = 0; c < src.contourCount; c++) {
            int end = src.endPts[c];
            totalArea += signedArea(src, start, end);
            start = end + 1;
        }
        // TrueType outer contours are CW (negative area); PostScript outer contours are CCW (positive area)
        double winding = totalArea > 0.0 ? -1.0 : 1.0;
        double outerSign = totalArea > 0.0 ? 1.0 : -1.0;

        start = 0;
        for (int c = 0; c < src.contourCount; c++) {
            int end = src.endPts[c];
            int len = end - start + 1;
            if (len < 2) {
                for (int i = start; i <= end; i++) {
                    dst.xs[i] = src.xs[i];
                    dst.ys[i] = src.ys[i];
                }
                start = end + 1;
                continue;
            }

            // Compute contour bounds & orientation for counter / thinning clamping
            double cArea = signedArea(src, start, end);
            boolean isCounter = (cArea * outerSign) < 0.0;
            double cMinX = Double.POSITIVE_INFINITY, cMaxX = Double.NEGATIVE_INFINITY;
            double cMinY = Double.POSITIVE_INFINITY, cMaxY = Double.NEGATIVE_INFINITY;
            for (int i = start; i <= end; i++) {
                double px = src.xs[i];
                double py = src.ys[i];
                if (px < cMinX) cMinX = px;
                if (px > cMaxX) cMaxX = px;
                if (py < cMinY) cMinY = py;
                if (py > cMaxY) cMaxY = py;
            }
            double cw = Math.max(0.0, cMaxX - cMinX);
            double ch = Math.max(0.0, cMaxY - cMinY);

            double amtX = amount;
            double amtY = amount * yRatio;

            if (amount > 0.0 && isCounter) {
                // Emboldening shrinks counters inward: cap so opposing walls leave breathing room
                double maxPerSideX = cw * (MAX_COUNTER_FILL * 0.5);
                double maxPerSideY = ch * (MAX_COUNTER_FILL * 0.5);
                if (amtX > maxPerSideX) amtX = maxPerSideX;
                if (amtY > maxPerSideY) amtY = maxPerSideY;
            } else if (amount < 0.0 && !isCounter) {
                // Thinning shrinks outer contours inward: cap to prevent contour inversion / vanishing
                double maxThinX = cw * (MAX_THIN_RATIO * 0.5);
                double maxThinY = ch * (MAX_THIN_RATIO * 0.5);
                if (-amtX > maxThinX) amtX = -maxThinX;
                if (-amtY > maxThinY) amtY = -maxThinY;
            }

            // Zero-clamped contour keeps its original coordinates untouched
            if (amtX == 0.0 && amtY == 0.0) {
                for (int i = start; i <= end; i++) {
                    dst.xs[i] = src.xs[i];
                    dst.ys[i] = src.ys[i];
                }
                start = end + 1;
                continue;
            }

            double maxDispX = Math.abs(amtX) * MAX_MITER;
            double maxDispY = Math.abs(amtY) * MAX_MITER;

            for (int i = start; i <= end; i++) {
                int prev = (i == start) ? end : i - 1;
                int next = (i == end) ? start : i + 1;

                double cx = src.xs[i];
                double cy = src.ys[i];
                double inDx = cx - src.xs[prev];
                double inDy = cy - src.ys[prev];
                double outDx = src.xs[next] - cx;
                double outDy = src.ys[next] - cy;

                double inLen = Math.hypot(inDx, inDy);
                double outLen = Math.hypot(outDx, outDy);
                if (inLen < 1e-9 && outLen < 1e-9) {
                    dst.xs[i] = (float) cx;
                    dst.ys[i] = (float) cy;
                    continue;
                }

                // Unit outward normals (pointing away from ink after multiplying by winding)
                double inNx = inLen < 1e-9 ? 0.0 : (-inDy / inLen) * winding;
                double inNy = inLen < 1e-9 ? 0.0 : (inDx / inLen) * winding;
                double outNx = outLen < 1e-9 ? 0.0 : (-outDy / outLen) * winding;
                double outNy = outLen < 1e-9 ? 0.0 : (outDx / outLen) * winding;

                // Exact line-line offset intersection for on-curve corners (keeps right/angled corners crisp)
                if (src.onCurve[i] != 0 && inLen >= 1e-9 && outLen >= 1e-9) {
                    double ux1 = inDx / inLen, uy1 = inDy / inLen;
                    double ux2 = outDx / outLen, uy2 = outDy / outLen;
                    double denom = ux1 * uy2 - uy1 * ux2;

                    if (Math.abs(denom) > 1e-4) {
                        double p1x = cx + inNx * amtX;
                        double p1y = cy + inNy * amtY;
                        double p2x = cx + outNx * amtX;
                        double p2y = cy + outNy * amtY;

                        double rx = p2x - p1x;
                        double ry = p2y - p1y;
                        double t = (rx * uy2 - ry * ux2) / denom;
                        double offX = (p1x + t * ux1) - cx;
                        double offY = (p1y + t * uy1) - cy;

                        double limit = Math.hypot(maxDispX, maxDispY);
                        double mag = Math.hypot(offX, offY);
                        if (mag <= limit && Double.isFinite(offX) && Double.isFinite(offY)) {
                            dst.xs[i] = (float) (cx + offX);
                            dst.ys[i] = (float) (cy + offY);
                            continue;
                        }
                    }
                }

                // Smooth averaged-normal fallback (off-curve Bezier controls, colinear joints, extreme acute angles)
                double nx = inNx + outNx;
                double ny = inNy + outNy;
                double nLen = Math.hypot(nx, ny);
                if (nLen < 1e-9) {
                    dst.xs[i] = (float) cx;
                    dst.ys[i] = (float) cy;
                    continue;
                }
                nx /= nLen;
                ny /= nLen;

                double dot = inNx * outNx + inNy * outNy;
                double halfCos = Math.sqrt(Math.max(0.0, (1.0 + dot) / 2.0));
                double miter = Math.min(MAX_MITER, 1.0 / Math.max(0.35, halfCos));

                dst.xs[i] = (float) (cx + nx * amtX * miter);
                dst.ys[i] = (float) (cy + ny * amtY * miter);
            }
            start = end + 1;
        }
    }

    private static double signedArea(CompactGlyph g, int start, int end) {
        double area = 0.0;
        for (int i = start; i <= end; i++) {
            int j = (i == end) ? start : i + 1;
            area += (double) g.xs[i] * g.ys[j] - (double) g.xs[j] * g.ys[i];
        }
        return area / 2.0;
    }

    public static Deformation lerp(Deformation a, Deformation b, double t) {
        return new Deformation(
                mix(a.weight, b.weight, t),
                mix(a.grade, b.grade, t),
                mix(a.slant, b.slant, t),
                mix(a.widthScale, b.widthScale, t),
                mix(a.heightScale, b.heightScale, t),
                mix(a.tracking, b.tracking, t),
                mix(a.advanceDelta, b.advanceDelta, t),
                mix(a.yShift, b.yShift, t),
                mix(a.yWeightRatio, b.yWeightRatio, t));
    }

    private static double mix(double x, double y, double t) {
        return x + (y - x) * t;
    }
}
