package com.typographust.font.synthesis;

import com.typographust.font.outline.CompactGlyph;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Precomputed topology of fontTools' {@code VariationModel}.
 * <p>
 * Region ordering, box-cutting support triples, and upstream blending weights depend <em>only</em>
 * on master coordinates (never on glyph outlines), so they are computed once (< 10 KB) and reused
 * for every single glyph in our constant-heap streaming pipeline.
 */
public final class CompiledModel {
    public static final int MAX_MASTERS = 0x0FFF; // gvar tuple index fits in 12 bits

    public record Contribution(int masterIndex, double scalar) {}

    public final int axisCount;
    public final int masterCount;
    /** Maps solved model index {@code i} back to the caller's original input spec index. */
    public final int[] inputOrder;
    public final double[][] peaks;
    public final double[][] starts;
    public final double[][] ends;
    public final boolean[] intermediate;
    /** Upstream master contributions at master {@code i}'s own location. */
    public final Contribution[][] weights;

    private record Triple(double lower, double peak, double upper) {}

    private record SortKey(int rank, int negOnPoint, int[] order, int[] signs, double[] magnitudes)
            implements Comparable<SortKey> {
        @Override
        public int compareTo(SortKey o) {
            if (rank != o.rank) return Integer.compare(rank, o.rank);
            if (negOnPoint != o.negOnPoint) return Integer.compare(negOnPoint, o.negOnPoint);
            int c = compareIntArray(order, o.order);
            if (c != 0) return c;
            c = compareIntArray(signs, o.signs);
            if (c != 0) return c;
            int minLen = Math.min(magnitudes.length, o.magnitudes.length);
            for (int i = 0; i < minLen; i++) {
                c = Double.compare(magnitudes[i], o.magnitudes[i]);
                if (c != 0) return c;
            }
            return Integer.compare(magnitudes.length, o.magnitudes.length);
        }

        private static int compareIntArray(int[] a, int[] b) {
            int minLen = Math.min(a.length, b.length);
            for (int i = 0; i < minLen; i++) {
                if (a[i] != b[i]) return Integer.compare(a[i], b[i]);
            }
            return Integer.compare(a.length, b.length);
        }
    }

    private CompiledModel(
            int axisCount,
            int[] inputOrder,
            double[][] peaks,
            double[][] starts,
            double[][] ends,
            boolean[] intermediate,
            Contribution[][] weights) {
        this.axisCount = axisCount;
        this.masterCount = inputOrder.length;
        this.inputOrder = inputOrder;
        this.peaks = peaks;
        this.starts = starts;
        this.ends = ends;
        this.intermediate = intermediate;
        this.weights = weights;
    }

    public static CompiledModel compile(double[][] locations, int axisCount) {
        int m = locations.length;
        if (m > MAX_MASTERS) {
            throw new IllegalArgumentException(
                    "Too many masters (" + m + ") — OpenType gvar supports at most " + MAX_MASTERS + " regions.");
        }
        if (m == 0) {
            return new CompiledModel(
                    axisCount, new int[0], new double[0][], new double[0][],
                    new double[0][], new boolean[0], new Contribution[0][]);
        }

        // Collect on-axis coordinates per axis
        Map<Integer, Set<Double>> axisPoints = new HashMap<>();
        for (double[] loc : locations) {
            int nonZeroCount = 0;
            int axis = -1;
            double val = 0;
            for (int a = 0; a < axisCount; a++) {
                if (loc[a] != 0.0) {
                    nonZeroCount++;
                    axis = a;
                    val = loc[a];
                }
            }
            if (nonZeroCount == 1) {
                axisPoints.computeIfAbsent(axis, _ -> {
                    Set<Double> s = new HashSet<>();
                    s.add(0.0);
                    return s;
                }).add(val);
            }
        }

        record Entry(int inputIdx, double[] loc, SortKey key) {}
        List<Entry> entries = new ArrayList<>(m);
        for (int i = 0; i < m; i++) {
            entries.add(new Entry(i, locations[i], keyOf(locations[i], axisCount, axisPoints)));
        }
        entries.sort(Comparator.comparing(Entry::key).thenComparingInt(Entry::inputIdx));

        int[] inputOrder = new int[m];
        double[][] sortedLocs = new double[m][];
        for (int i = 0; i < m; i++) {
            inputOrder[i] = entries.get(i).inputIdx();
            sortedLocs[i] = entries.get(i).loc();
        }

        List<Map<Integer, Triple>> supports = computeSupports(sortedLocs, axisCount);

        double[][] peaks = new double[m][axisCount];
        double[][] starts = new double[m][axisCount];
        double[][] ends = new double[m][axisCount];
        boolean[] intermediate = new boolean[m];

        for (int i = 0; i < m; i++) {
            Map<Integer, Triple> reg = supports.get(i);
            boolean needInter = false;
            for (int a = 0; a < axisCount; a++) {
                Triple t = reg.get(a);
                if (t != null) {
                    starts[i][a] = t.lower();
                    peaks[i][a] = t.peak();
                    ends[i][a] = t.upper();
                    if (t.lower() != Math.min(t.peak(), 0.0) || t.upper() != Math.max(t.peak(), 0.0)) {
                        needInter = true;
                    }
                }
            }
            intermediate[i] = needInter;
        }

        Contribution[][] weights = new Contribution[m][];
        for (int i = 0; i < m; i++) {
            List<Contribution> list = new ArrayList<>();
            for (int j = 0; j < i; j++) {
                double s = supportScalar(sortedLocs[i], supports.get(j));
                if (s != 0.0) list.add(new Contribution(j, s));
            }
            weights[i] = list.toArray(new Contribution[0]);
        }

        return new CompiledModel(axisCount, inputOrder, peaks, starts, ends, intermediate, weights);
    }

    /**
     * Solves deltas for a SINGLE glyph into caller-supplied scratch arrays.
     * {@code masterGlyphs} is indexed by the <em>original</em> input spec index (before sorting);
     * a {@code null} entry or mismatched point count leaves that master's delta at zero.
     */
    public void solveGlyph(
            CompactGlyph base,
            CompactGlyph[] masterGlyphs,
            int[][] outDx,
            int[][] outDy,
            int[] outDAdvance) {
        int n = base.pointCount;
        for (int i = 0; i < masterCount; i++) {
            int[] dx = outDx[i];
            int[] dy = outDy[i];
            Arrays.fill(dx, 0, n, 0);
            Arrays.fill(dy, 0, n, 0);
            outDAdvance[i] = 0;

            CompactGlyph value = masterGlyphs[inputOrder[i]];
            if (value == null || value.pointCount != n) continue;

            Contribution[] ws = weights[i];
            for (int k = 0; k < n; k++) {
                double x = (double) value.xs[k] - base.xs[k];
                double y = (double) value.ys[k] - base.ys[k];
                for (Contribution c : ws) {
                    x -= outDx[c.masterIndex()][k] * c.scalar();
                    y -= outDy[c.masterIndex()][k] * c.scalar();
                }
                // Rounded at each step (matching fontTools) so rounding errors do not accumulate
                dx[k] = (int) Math.round(x);
                dy[k] = (int) Math.round(y);
            }
            double adv = (double) value.advance - base.advance;
            for (Contribution c : ws) {
                adv -= outDAdvance[c.masterIndex()] * c.scalar();
            }
            outDAdvance[i] = (int) Math.round(adv);
        }
    }

    /** Evaluates master {@code i}'s region tent scalar at normalized {@code coords}. */
    public double regionScalar(int masterIdx, double[] coords) {
        double scalar = 1.0;
        double[] peak = peaks[masterIdx];
        double[] start = starts[masterIdx];
        double[] end = ends[masterIdx];
        for (int a = 0; a < axisCount; a++) {
            double p = peak[a];
            if (p == 0.0) continue;
            double v = coords[a];
            if (v == p) continue;
            double lo = start[a];
            double hi = end[a];
            if (v <= lo || v >= hi) return 0.0;
            scalar *= (v < p) ? (v - lo) / (p - lo) : (hi - v) / (hi - p);
        }
        return scalar;
    }

    private static SortKey keyOf(double[] loc, int axisCount, Map<Integer, Set<Double>> axisPoints) {
        int rank = 0;
        for (int a = 0; a < axisCount; a++) {
            if (loc[a] != 0.0) rank++;
        }
        int[] order = new int[rank];
        int[] signs = new int[rank];
        double[] mags = new double[rank];
        int onPoint = 0;
        int k = 0;
        for (int a = 0; a < axisCount; a++) {
            double v = loc[a];
            if (v == 0.0) continue;
            order[k] = a;
            signs[k] = v > 0 ? 1 : -1;
            mags[k] = Math.abs(v);
            Set<Double> pts = axisPoints.get(a);
            if (pts != null && pts.contains(v)) onPoint++;
            k++;
        }
        return new SortKey(rank, -onPoint, order, signs, mags);
    }

    private static double supportScalar(double[] loc, Map<Integer, Triple> region) {
        double scalar = 1.0;
        for (Map.Entry<Integer, Triple> e : region.entrySet()) {
            Triple t = e.getValue();
            if (t.peak() == 0.0) continue;
            double v = loc[e.getKey()];
            if (v == t.peak()) continue;
            if (v <= t.lower() || v >= t.upper()) return 0.0;
            scalar *= (v < t.peak())
                    ? (v - t.lower()) / (t.peak() - t.lower())
                    : (t.upper() - v) / (t.upper() - t.peak());
        }
        return scalar;
    }

    private static List<Map<Integer, Triple>> computeSupports(double[][] locs, int axisCount) {
        double[] minV = new double[axisCount];
        double[] maxV = new double[axisCount];
        for (double[] loc : locs) {
            for (int a = 0; a < axisCount; a++) {
                if (loc[a] < minV[a]) minV[a] = loc[a];
                if (loc[a] > maxV[a]) maxV[a] = loc[a];
            }
        }

        List<Map<Integer, Triple>> regions = new ArrayList<>(locs.length);
        for (double[] loc : locs) {
            Map<Integer, Triple> reg = new LinkedHashMap<>();
            for (int a = 0; a < axisCount; a++) {
                double v = loc[a];
                if (v > 0.0) reg.put(a, new Triple(0.0, v, maxV[a]));
                else if (v < 0.0) reg.put(a, new Triple(minV[a], v, 0.0));
            }
            regions.add(reg);
        }

        // Box-cut each region wherever an earlier master on the exact same axis subset sits inside it
        for (int i = 0; i < regions.size(); i++) {
            Map<Integer, Triple> region = regions.get(i);
            for (int j = 0; j < i; j++) {
                Map<Integer, Triple> prev = regions.get(j);
                if (!prev.keySet().equals(region.keySet())) continue;

                boolean inside = true;
                for (Map.Entry<Integer, Triple> e : region.entrySet()) {
                    double p = prev.get(e.getKey()).peak();
                    Triple t = e.getValue();
                    if (!(p == t.peak() || (t.lower() < p && p < t.upper()))) {
                        inside = false;
                        break;
                    }
                }
                if (!inside) continue;

                double bestRatio = -1.0;
                Map<Integer, Triple> best = new LinkedHashMap<>();
                for (Map.Entry<Integer, Triple> e : prev.entrySet()) {
                    int axis = e.getKey();
                    double p = e.getValue().peak();
                    Triple cur = region.get(axis);
                    double ratio;
                    Triple cut;
                    if (p < cur.peak()) {
                        ratio = (p - cur.peak()) / (cur.lower() - cur.peak());
                        cut = new Triple(p, cur.peak(), cur.upper());
                    } else if (cur.peak() < p) {
                        ratio = (p - cur.peak()) / (cur.upper() - cur.peak());
                        cut = new Triple(cur.lower(), cur.peak(), p);
                    } else {
                        continue;
                    }
                    if (ratio > bestRatio) {
                        best.clear();
                        bestRatio = ratio;
                    }
                    if (ratio == bestRatio) {
                        best.put(axis, cut);
                    }
                }
                region.putAll(best);
            }
        }
        return regions;
    }
}
