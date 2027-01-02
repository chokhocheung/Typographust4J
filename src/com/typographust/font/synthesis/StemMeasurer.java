package com.typographust.font.synthesis;

import com.typographust.font.outline.CompactGlyph;
import com.typographust.font.outline.GlyphReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Automated, zero-user-intervention stem measurement and script-aware weight calibration
 * (see {@code STEM_WEIGHT_DESIGN.md}).
 * <p>
 * Separates three quantities so mixed Latin/CJK fonts never mis-anchor or crush thin strokes:
 * <ul>
 *   <li>{@code anchorStem} + {@code regularRatio}: used to infer {@code measuredWeight}</li>
 *   <li>{@code transformStem}: drives synthetic {@code wght} / {@code opsz} / {@code GRAD} offsets</li>
 *   <li>{@code minStroke}: protects thin horizontal strokes (Ming/Song) and tapered terminals (Kai) in strain warnings</li>
 * </ul>
 * Samples at most ~300–500 glyphs using a single reusable {@link CompactGlyph}.
 */
public final class StemMeasurer {
    /** Stem thickness of a nominal Regular Latin sans/serif, as a fraction of the em. */
    private static final double GENERAL_REGULAR_RATIO = 0.082;
    /** CJK Hei/Sans regular vertical stem ratio (per-glyph median, calibrated across Noto Sans TC & MSJH). */
    private static final double CJK_SANS_REGULAR_RATIO = 0.060;
    /** CJK Ming/Song regular vertical stem ratio (per-glyph median, calibrated across Noto Serif TC & MingLiU). */
    private static final double CJK_CONTRAST_REGULAR_RATIO = 0.054;
    /** CJK Kai/Brush regular mid-stroke ratio (per-glyph median, calibrated on KaiU). */
    private static final double CJK_BRUSH_REGULAR_RATIO = 0.050;

    private static final double CJK_RATIO_THRESHOLD = 0.25;
    private static final double STYLE_CONTRAST_THRESHOLD = 1.35;
    private static final double BRUSH_TAPER_THRESHOLD = 1.65;

    private static final String STRAIGHT_LATIN = "HIEFLTNMnmhlbpqd1";

    /** Each +100 weight steps multiplies stem thickness by this ratio (geometric ramp). */
    public static final double WEIGHT_RATIO = 1.17;
    private static final double LOG_WEIGHT_RATIO = Math.log(WEIGHT_RATIO);

    public enum StemKind {
        GENERAL("General", 1.17, 1.17, 1.0),
        CJK_SANS("CJK Sans", 1.15, 1.36, 0.92),
        CJK_HIGH_CONTRAST("CJK Ming/Song", 1.18, 1.24, 0.08),
        CJK_BRUSH("CJK Brush/Kai", 1.12, 1.25, 0.70);

        public final String displayName;
        /** Geometric stem growth ratio per +100 weight steps above the anchor weight. */
        public final double weightRatio;
        /** Geometric stem reduction ratio per -100 weight steps below the anchor weight. */
        public final double lightWeightRatio;
        /** Vertical (horizontal-stroke) offset ratio relative to horizontal (vertical-stroke) offset. */
        public final double yWeightRatio;

        StemKind(String displayName, double weightRatio, double lightWeightRatio, double yWeightRatio) {
            this.displayName = displayName;
            this.weightRatio = weightRatio;
            this.lightWeightRatio = lightWeightRatio;
            this.yWeightRatio = yWeightRatio;
        }
    }

    public record StemProfile(
            StemKind kind,
            double anchorStem,
            double transformStem,
            double minStroke,
            double latinStem,
            double regularRatio,
            double cjkRatio,
            int measuredWeight,
            int mismatchThreshold
    ) {}

    private StemMeasurer() {}

    /** Full script-aware profiling using {@code cmap} when available. */
    public static StemProfile measureProfile(GlyphReader reader, Map<Integer, Integer> cmap, int upem)
            throws IOException {
        int numGlyphs = reader.numGlyphs();
        if (numGlyphs <= 0) {
            double fallback = upem * GENERAL_REGULAR_RATIO;
            return new StemProfile(StemKind.GENERAL, fallback, fallback, fallback, fallback, GENERAL_REGULAR_RATIO, 0.0, 400, 100);
        }

        List<Integer> cjkGids = new ArrayList<>();
        List<Integer> straightLatinGids = new ArrayList<>();
        int totalMapped = 0;

        if (cmap != null && !cmap.isEmpty()) {
            totalMapped = cmap.size();
            for (Map.Entry<Integer, Integer> entry : cmap.entrySet()) {
                int cp = entry.getKey();
                int gid = entry.getValue();
                if (gid <= 0 || gid >= numGlyphs) continue;
                if (isCjkIdeograph(cp)) {
                    cjkGids.add(gid);
                }
            }
            for (int i = 0; i < STRAIGHT_LATIN.length(); i++) {
                Integer gid = cmap.get((int) STRAIGHT_LATIN.charAt(i));
                if (gid != null && gid > 0 && gid < numGlyphs) {
                    straightLatinGids.add(gid);
                }
            }
        }

        double cjkRatio = totalMapped > 0 ? (double) cjkGids.size() / totalMapped : 0.0;

        // CJK path: classify pure-geometrically into Sans (Hei), High-Contrast (Ming/Song), or Brush (Kai)
        // Uses per-glyph median runs for transform/anchor stems (monotonic across 100–900) and keeps
        // per-glyph minimums for taper detection (Kai/Brush) and thin-stroke strain protection.
        if (cjkRatio >= CJK_RATIO_THRESHOLD && cjkGids.size() >= 10) {
            double cjkMedH = measureSubset(reader, upem, cjkGids, false, RunMode.MEDIAN_PER_GLYPH);
            double cjkMedV = measureSubset(reader, upem, cjkGids, true, RunMode.MEDIAN_PER_GLYPH);
            double cjkMinH = measureSubset(reader, upem, cjkGids, false, RunMode.MIN_PER_GLYPH);
            double cjkMinV = measureSubset(reader, upem, cjkGids, true, RunMode.MIN_PER_GLYPH);

            if (!Double.isFinite(cjkMedH) || cjkMedH <= 0) {
                double glob = measure(reader, upem);
                return new StemProfile(
                        StemKind.GENERAL, glob, glob, glob, glob, GENERAL_REGULAR_RATIO, cjkRatio,
                        inferWeight(glob, upem, GENERAL_REGULAR_RATIO, 25), 100);
            }

            // Measure embedded Latin straight stems (if present) for mixed CJK/Latin per-glyph scaling
            double latinStem = Double.NaN;
            if (straightLatinGids.size() >= 5) {
                latinStem = measureSubset(reader, upem, straightLatinGids, false, RunMode.MIN_PER_GLYPH);
            }

            double hvRatio = (Double.isFinite(cjkMedV) && cjkMedV > 0) ? (cjkMedH / cjkMedV) : 1.0;
            double taperH = (Double.isFinite(cjkMinH) && cjkMinH > 0) ? (cjkMedH / cjkMinH) : 1.0;
            double taperV = (Double.isFinite(cjkMinV) && cjkMinV > 0) ? (cjkMedV / cjkMinV) : 1.0;
            double safeMin = (Double.isFinite(cjkMinV) && cjkMinV > 0)
                    ? Math.min(cjkMedH, cjkMinV)
                    : cjkMedH;

            StemKind kind;
            double anchorStem;
            double regularRatio;
            int mismatchThreshold;

            if (hvRatio >= STYLE_CONTRAST_THRESHOLD) {
                kind = StemKind.CJK_HIGH_CONTRAST;
                anchorStem = cjkMedH;
                regularRatio = CJK_CONTRAST_REGULAR_RATIO;
                mismatchThreshold = 125;
            } else if (taperH >= BRUSH_TAPER_THRESHOLD && taperV >= BRUSH_TAPER_THRESHOLD) {
                kind = StemKind.CJK_BRUSH;
                anchorStem = cjkMedH;
                regularRatio = CJK_BRUSH_REGULAR_RATIO;
                mismatchThreshold = 125;
            } else {
                kind = StemKind.CJK_SANS;
                anchorStem = cjkMedH;
                regularRatio = CJK_SANS_REGULAR_RATIO;
                mismatchThreshold = 100;
            }

            int measured = inferWeight(
                    anchorStem, upem, regularRatio, kind.weightRatio, kind.lightWeightRatio, 25);
            double resolvedLatin = (Double.isFinite(latinStem) && latinStem > 0) ? latinStem : anchorStem;
            return new StemProfile(
                    kind, anchorStem, anchorStem, safeMin, resolvedLatin, regularRatio, cjkRatio, measured, mismatchThreshold);
        }

        // Latin / General path: prefer straight vertical stems when present, fallback to global scanline
        double stem = Double.NaN;
        if (straightLatinGids.size() >= 5) {
            stem = measureSubset(reader, upem, straightLatinGids, false, RunMode.MIN_PER_GLYPH);
        }
        if (!Double.isFinite(stem) || stem <= 0) {
            stem = measure(reader, upem);
        }
        int measured = inferWeight(stem, upem, GENERAL_REGULAR_RATIO, 25);
        return new StemProfile(StemKind.GENERAL, stem, stem, stem, stem, GENERAL_REGULAR_RATIO, cjkRatio, measured, 100);
    }

    /** Legacy global scanline measurement (requires no {@code cmap}). */
    public static double measure(GlyphReader reader, int upem) throws IOException {
        int numGlyphs = reader.numGlyphs();
        if (numGlyphs <= 0) return upem * GENERAL_REGULAR_RATIO;

        double noiseFloor = upem * 0.004;
        double ceiling = upem * 0.5;
        double minHeight = upem * 0.15;
        int stride = Math.max(1, numGlyphs / 500);

        double[] samples = new double[(numGlyphs / stride) + 2];
        int sampleCount = 0;

        CompactGlyph glyph = new CompactGlyph();
        int[] box = new int[4];
        double[] xsBuf = new double[64];

        for (int i = 0; i < numGlyphs; i += stride) {
            reader.readGlyph(i, glyph);
            if (glyph.pointCount < 4 || glyph.contourCount == 0) continue;

            glyph.bounds(box);
            double height = box[3] - box[1];
            if (height < minHeight) continue;

            double y = box[1] + height / 2.0;
            int crossCount = scanline(glyph, y, false, xsBuf);
            if (crossCount > xsBuf.length) {
                xsBuf = new double[crossCount * 2];
                crossCount = scanline(glyph, y, false, xsBuf);
            }
            if (crossCount < 2) continue;

            Arrays.sort(xsBuf, 0, crossCount);
            double narrowest = Double.POSITIVE_INFINITY;
            for (int k = 0; k + 1 < crossCount; k += 2) {
                double width = xsBuf[k + 1] - xsBuf[k];
                if (width >= noiseFloor && width <= ceiling && width < narrowest) {
                    narrowest = width;
                }
            }
            if (Double.isFinite(narrowest)) {
                if (sampleCount == samples.length) samples = Arrays.copyOf(samples, samples.length * 2);
                samples[sampleCount++] = narrowest;
            }
        }

        if (sampleCount == 0) return upem * GENERAL_REGULAR_RATIO;
        Arrays.sort(samples, 0, sampleCount);
        return samples[sampleCount / 2];
    }

    private enum RunMode {
        MIN_PER_GLYPH,
        MEDIAN_PER_GLYPH,
        ALL_RUNS
    }

    private static double measureSubset(
            GlyphReader reader, int upem, List<Integer> gids, boolean verticalScan, RunMode mode)
            throws IOException {
        if (gids.isEmpty()) return Double.NaN;

        double noiseFloor = upem * 0.004;
        double ceiling = upem * 0.25;
        double minSpan = upem * 0.15;
        int stride = Math.max(1, gids.size() / 300);

        double[] samples = new double[Math.max(16, (gids.size() / stride) + 2)];
        int sampleCount = 0;

        CompactGlyph glyph = new CompactGlyph();
        int[] box = new int[4];
        double[] crossBuf = new double[64];
        double[] runsBuf = new double[64];

        for (int i = 0; i < gids.size(); i += stride) {
            reader.readGlyph(gids.get(i), glyph);
            if (glyph.pointCount < 4 || glyph.contourCount == 0) continue;

            glyph.bounds(box);
            double span = verticalScan ? (box[2] - box[0]) : (box[3] - box[1]);
            if (span < minSpan) continue;

            double line = verticalScan ? (box[0] + span / 2.0) : (box[1] + span / 2.0);
            int crossCount = scanline(glyph, line, verticalScan, crossBuf);
            if (crossCount > crossBuf.length) {
                crossBuf = new double[crossCount * 2];
                crossCount = scanline(glyph, line, verticalScan, crossBuf);
            }
            if (crossCount < 2) continue;

            Arrays.sort(crossBuf, 0, crossCount);
            if (mode == RunMode.ALL_RUNS) {
                for (int k = 0; k + 1 < crossCount; k += 2) {
                    double width = crossBuf[k + 1] - crossBuf[k];
                    if (width >= noiseFloor && width <= ceiling) {
                        if (sampleCount == samples.length) samples = Arrays.copyOf(samples, samples.length * 2);
                        samples[sampleCount++] = width;
                    }
                }
            } else {
                int runCount = 0;
                for (int k = 0; k + 1 < crossCount; k += 2) {
                    double width = crossBuf[k + 1] - crossBuf[k];
                    if (width >= noiseFloor && width <= ceiling) {
                        if (runCount == runsBuf.length) runsBuf = Arrays.copyOf(runsBuf, runsBuf.length * 2);
                        runsBuf[runCount++] = width;
                    }
                }
                if (runCount > 0) {
                    Arrays.sort(runsBuf, 0, runCount);
                    double chosen = (mode == RunMode.MIN_PER_GLYPH) ? runsBuf[0] : runsBuf[runCount / 2];
                    if (sampleCount == samples.length) samples = Arrays.copyOf(samples, samples.length * 2);
                    samples[sampleCount++] = chosen;
                }
            }
        }

        if (sampleCount == 0) return Double.NaN;
        Arrays.sort(samples, 0, sampleCount);
        return samples[sampleCount / 2];
    }

    /**
     * Finds crossings along a horizontal ({@code verticalScan=false}) or vertical ({@code true})
     * scanline. Returns total count found (if greater than {@code out.length}, caller should grow buffer).
     */
    private static int scanline(CompactGlyph glyph, double line, boolean verticalScan, double[] out) {
        int count = 0;
        int start = 0;

        for (int c = 0; c < glyph.contourCount; c++) {
            int end = glyph.endPts[c];
            int n = end - start + 1;
            if (n >= 2) {
                for (int i = start; i <= end; i++) {
                    int j = (i == end) ? start : i + 1;
                    double a1 = verticalScan ? glyph.xs[i] : glyph.ys[i];
                    double b1 = verticalScan ? glyph.xs[j] : glyph.ys[j];
                    if ((a1 <= line) == (b1 <= line)) continue;
                    double a2 = verticalScan ? glyph.ys[i] : glyph.xs[i];
                    double b2 = verticalScan ? glyph.ys[j] : glyph.xs[j];
                    double v = a2 + ((line - a1) / (b1 - a1)) * (b2 - a2);
                    if (count < out.length) out[count] = v;
                    count++;
                }
            }
            start = end + 1;
        }
        return count;
    }

    private static boolean isCjkIdeograph(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF)
                || (cp >= 0x3400 && cp <= 0x4DBF)
                || (cp >= 0x20000 && cp <= 0x2A6DF)
                || (cp >= 0x2A700 && cp <= 0x2CEAF);
    }

    /** Stem thickness at {@code weight}, given {@code sourceStem} measured at {@code sourceWeight}. */
    public static double stemAt(double weight, double sourceWeight, double sourceStem) {
        return stemAt(weight, sourceWeight, sourceStem, WEIGHT_RATIO);
    }

    /** Stem thickness at {@code weight} using a script-calibrated {@code weightRatio}. */
    public static double stemAt(double weight, double sourceWeight, double sourceStem, double weightRatio) {
        return stemAt(weight, sourceWeight, sourceStem, weightRatio, weightRatio);
    }

    /**
     * Stem thickness at {@code weight} using asymmetric bold/light geometric ratios.
     * Calibrated on Noto Sans TC (100–900) and Microsoft JhengHei (290/400/700).
     */
    public static double stemAt(
            double weight, double sourceWeight, double sourceStem, double boldRatio, double lightRatio) {
        double ratio = weight >= sourceWeight ? boldRatio : lightRatio;
        return sourceStem * Math.pow(ratio, (weight - sourceWeight) / 100.0);
    }

    /** Infers weight class using the given script-specific {@code regularRatio} and asymmetric bold/light ratios. */
    public static int inferWeight(
            double stem, int upem, double regularRatio, double boldRatio, double lightRatio, int step) {
        double reference = regularRatio * upem;
        double safeStem = Math.max(1e-6, stem);
        double logR = Math.log(safeStem >= reference ? boldRatio : lightRatio);
        double weight = 400.0 + (100.0 * Math.log(safeStem / reference)) / logR;
        int rounded = (int) (Math.round(weight / step) * step);
        return Math.max(100, Math.min(900, rounded));
    }

    /** Infers weight class using the given script-specific {@code regularRatio}. */
    public static int inferWeight(double stem, int upem, double regularRatio, int step) {
        double reference = regularRatio * upem;
        double safeStem = Math.max(1e-6, stem);
        double weight = 400.0 + (100.0 * Math.log(safeStem / reference)) / LOG_WEIGHT_RATIO;
        int rounded = (int) (Math.round(weight / step) * step);
        return Math.max(100, Math.min(900, rounded));
    }

    public static int inferWeight(double stem, int upem, int step) {
        return inferWeight(stem, upem, GENERAL_REGULAR_RATIO, step);
    }

    public static int inferWeight(double stem, int upem) {
        return inferWeight(stem, upem, GENERAL_REGULAR_RATIO, 25);
    }
}
