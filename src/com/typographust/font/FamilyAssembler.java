package com.typographust.font;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.TableSource;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.synthesis.StemMeasurer;
import com.typographust.font.table.PostCodec;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Assembles a disk-backed {@link SourceFont} from one or more uploaded {@link SourceFace}s.
 * <p>
 * Keeps memory usage O(1) per glyph: only lightweight {@code cmap}, {@code int[] glyphMap},
 * and {@link SourceFace#glyphReader} references are held. Actual contour alignment and joint
 * quadratization happen per glyph inside {@link FontBuilder}.
 */
public final class FamilyAssembler {
    private static final List<String> DROP_FROM_CFF = List.of("CFF ", "CFF2", "VORG");

    private FamilyAssembler() {}

    public record FamilyChoice(String defaultId, Set<String> excludedIds) {
        public static FamilyChoice defaults() {
            return new FamilyChoice(null, Set.of());
        }
    }

    public static SourceFont assembleSingle(SourceFace def) throws IOException {
        return assembleFamily(List.of(def), FamilyChoice.defaults());
    }

    public static SourceFont assembleFamily(List<SourceFace> faces, FamilyChoice choice) throws IOException {
        if (faces == null || faces.isEmpty()) throw new IllegalArgumentException("No fonts loaded.");
        Set<String> excluded = choice != null && choice.excludedIds() != null ? choice.excludedIds() : Set.of();
        String requestedDefault = choice != null ? choice.defaultId() : null;
        List<String> notes = new ArrayList<>();

        // Pick family anchor: explicit choice, otherwise the familyName with the most uploaded files
        Map<String, Integer> familyCounts = new HashMap<>();
        for (SourceFace f : faces) familyCounts.merge(f.familyName, 1, Integer::sum);

        SourceFace anchor = findById(faces, requestedDefault);
        if (anchor == null) {
            anchor = faces.getFirst();
            int bestCount = familyCounts.getOrDefault(anchor.familyName, 0);
            for (SourceFace f : faces) {
                int c = familyCounts.getOrDefault(f.familyName, 0);
                if (c > bestCount) {
                    anchor = f;
                    bestCount = c;
                }
            }
        }

        Map<String, String> reasons = new HashMap<>();
        List<SourceFace> eligible = new ArrayList<>();
        for (SourceFace f : faces) {
            if (f.id.equals(anchor.id)) {
                eligible.add(f);
                continue;
            }
            if (excluded.contains(f.id)) {
                reasons.put(f.id, "Turned off");
            } else if (!f.familyName.equals(anchor.familyName)) {
                reasons.put(f.id, "Different family (" + f.familyName + ")");
            } else if (f.widthClass != anchor.widthClass) {
                reasons.put(f.id, "Different width — not a weight or italic of this one");
            } else if (f.metrics.unitsPerEm() != anchor.metrics.unitsPerEm()) {
                reasons.put(f.id, "Different units per em (" + f.metrics.unitsPerEm() + ")");
            } else {
                eligible.add(f);
            }
        }

        Map<String, Double> placement = placeWeights(eligible, notes);

        // Pick default: upright closest to 400 whenever any upright exists
        boolean allItalic = eligible.stream().allMatch(f -> f.italic);
        SourceFace def = findById(eligible, requestedDefault);
        if (def != null && !allItalic && def.italic) def = null;
        if (def == null) {
            List<SourceFace> pool = allItalic
                    ? eligible
                    : eligible.stream().filter(f -> !f.italic).toList();
            def = pool.getFirst();
            double bestDist = Math.abs(placement.get(def.id) - 400.0);
            for (SourceFace f : pool) {
                double d = Math.abs(placement.get(f.id) - 400.0);
                if (d < bestDist) {
                    def = f;
                    bestDist = d;
                }
            }
        }

        // Deduplicate styles (first uploaded wins)
        Map<String, SourceFace> styles = new HashMap<>();
        boolean defIsItalic = def.italic && !allItalic;
        styles.put(styleKey(placement.get(def.id), defIsItalic), def);
        List<SourceFace> masters = new ArrayList<>();
        for (SourceFace f : eligible) {
            if (f.id.equals(def.id)) continue;
            boolean fItalic = f.italic && !allItalic;
            String key = styleKey(placement.get(f.id), fItalic);
            SourceFace taken = styles.get(key);
            if (taken != null) {
                reasons.put(f.id, "Same style as " + taken.label());
            } else {
                styles.put(key, f);
                masters.add(f);
            }
        }

        // Build lightweight per-face glyph maps (code point -> name -> glyph order)
        List<DrawnFace> drawn = new ArrayList<>(masters.size());
        Map<String, DrawnFace> drawnById = new HashMap<>();
        for (SourceFace m : masters) {
            int[] glyphMap = matchGlyphs(def, m);
            int mappedCount = 0;
            for (int g : glyphMap) if (g >= 0) mappedCount++;
            double w = placement.get(m.id);
            boolean mItalic = m.italic && !allItalic;
            AxisModels.FontShape mShape = new AxisModels.FontShape(
                    m.metrics.unitsPerEm(), w, m.stem, m.stemProfile.minStroke(),
                    m.stemProfile.kind().weightRatio, m.stemProfile.kind().lightWeightRatio,
                    m.stemProfile.kind().yWeightRatio);
            DrawnFace df = new DrawnFace(
                    m.id, m.label(), m.fileName, w, mItalic, m.italicAngle, mShape,
                    m.glyphReader, m.cubic, glyphMap, mappedCount);
            drawn.add(df);
            drawnById.put(m.id, df);
        }

        // Copy default tables, stripping CFF or stale variation tables when needed
        Map<String, TableSource> tables = new LinkedHashMap<>(def.tables);
        if (def.cubic) {
            for (String tag : DROP_FROM_CFF) tables.remove(tag);
            if (def.names != null) {
                byte[] postBytes = PostCodec.buildPostWithNames(def.tables.get("post"), Arrays.asList(def.names));
                tables.put("post", new TableSource.MemoryBytes(postBytes));
            }
        }
        if (def.isVariable) {
            stripVariationData(tables);
        }

        boolean single = masters.isEmpty();
        boolean weightMismatch = single
                && Math.abs(def.measuredWeight - def.declaredWeight) > def.stemProfile.mismatchThreshold();
        double effectiveWeight = single
                ? (weightMismatch ? def.measuredWeight : def.declaredWeight)
                : placement.get(def.id);
        AxisModels.FontShape shape = new AxisModels.FontShape(
                def.metrics.unitsPerEm(),
                Math.min(1000, Math.max(1, effectiveWeight)),
                def.stem,
                def.stemProfile.minStroke(),
                def.stemProfile.kind().weightRatio,
                def.stemProfile.kind().lightWeightRatio,
                def.stemProfile.kind().yWeightRatio);

        List<FaceRole> roles = new ArrayList<>(faces.size());
        for (SourceFace f : faces) {
            double w = placement.getOrDefault(f.id, (double) f.declaredWeight);
            if (f.id.equals(def.id)) {
                roles.add(new FaceRole.Default(f.id, w, f.italic));
            } else if (reasons.containsKey(f.id)) {
                roles.add(new FaceRole.Excluded(f.id, w, f.italic, reasons.get(f.id)));
            } else {
                DrawnFace df = drawnById.get(f.id);
                roles.add(new FaceRole.Master(f.id, w, df.italic(), df.drawnCount(), def.metrics.numGlyphs()));
            }
        }

        return new SourceFont(
                tables,
                def.glyphReader,
                def.metrics,
                def.familyName,
                def.subfamilyName,
                def.version,
                def.declaredWeight,
                def.stemProfile,
                shape,
                weightMismatch,
                def.isVariable,
                def.fileName,
                def.fileSize,
                def.format,
                def.cubic,
                def.names,
                def.cmap,
                def.italic,
                def.italicAngle,
                drawn,
                roles,
                notes);
    }

    /**
     * Checks whether declared weights rise monotonically with measured stems; if they clash,
     * places every face using its script-aware inferred weight so axis ordering stays valid.
     */
    private static Map<String, Double> placeWeights(List<SourceFace> faces, List<String> notes) {
        Map<String, Double> placement = new HashMap<>();
        boolean declaredOk = true;
        if (faces.size() > 1) {
            for (boolean ital : new boolean[]{false, true}) {
                List<SourceFace> group = faces.stream()
                        .filter(f -> f.italic == ital)
                        .sorted(Comparator.comparingInt(f -> f.declaredWeight))
                        .toList();
                for (int i = 1; i < group.size(); i++) {
                    SourceFace lighter = group.get(i - 1);
                    SourceFace heavier = group.get(i);
                    boolean sameStem = Math.abs(lighter.stem - heavier.stem) <= 0.03 * Math.max(lighter.stem, heavier.stem);
                    if (heavier.declaredWeight == lighter.declaredWeight) {
                        if (!sameStem) declaredOk = false;
                    } else if (heavier.stem < lighter.stem * 0.98) {
                        declaredOk = false;
                    }
                }
            }
            if (!declaredOk) {
                notes.add("The declared weights clash with how heavy the drawings measure, so measured weights place the masters.");
            }
        }

        for (SourceFace f : faces) {
            double w = (declaredOk || faces.size() == 1)
                    ? f.declaredWeight
                    : StemMeasurer.inferWeight(f.stemProfile.anchorStem(), f.metrics.unitsPerEm(),
                            f.stemProfile.regularRatio(), 1);
            placement.put(f.id, w);
        }
        return placement;
    }

    /**
     * Maps every default glyph ID to its partner in {@code face}:
     * code point → glyph name → identical glyph order (> 98% agreement).
     */
    private static int[] matchGlyphs(SourceFace def, SourceFace face) {
        int n = def.metrics.numGlyphs();
        int[] map = new int[n];
        Arrays.fill(map, -1);
        if (n > 0) map[0] = 0; // .notdef

        for (Map.Entry<Integer, Integer> e : def.cmap.entrySet()) {
            int gid = e.getValue();
            if (gid < 0 || gid >= n || map[gid] >= 0) continue;
            Integer other = face.cmap.get(e.getKey());
            if (other != null && other >= 0 && other < face.metrics.numGlyphs()) {
                map[gid] = other;
            }
        }

        if (def.names != null && face.names != null) {
            Map<String, Integer> otherByName = new HashMap<>(face.names.length * 2);
            for (int gid = 0; gid < face.names.length; gid++) {
                otherByName.putIfAbsent(face.names[gid], gid);
            }
            for (int gid = 0; gid < Math.min(n, def.names.length); gid++) {
                if (map[gid] >= 0) continue;
                Integer other = otherByName.get(def.names[gid]);
                if (other != null && other < face.metrics.numGlyphs()) map[gid] = other;
            }
        }

        if (n == face.metrics.numGlyphs()) {
            int agree = 0;
            int total = 0;
            for (Map.Entry<Integer, Integer> e : def.cmap.entrySet()) {
                Integer other = face.cmap.get(e.getKey());
                if (other == null) continue;
                total++;
                if (other.equals(e.getValue())) agree++;
            }
            if (total > 0 && (double) agree / total > 0.98) {
                for (int gid = 0; gid < n; gid++) {
                    if (map[gid] < 0) map[gid] = gid;
                }
            }
        }
        return map;
    }

    private static String styleKey(double weight, boolean italic) {
        return weight + "-" + italic;
    }

    private static SourceFace findById(List<SourceFace> faces, String id) {
        if (id == null) return null;
        for (SourceFace f : faces) {
            if (f.id.equals(id)) return f;
        }
        return null;
    }

    /**
     * Nulls out stale variation store / feature-variation offsets on a copied table slice
     * so replacing axes does not trigger "Variations: Axis count mismatch" in OTS/HarfBuzz.
     */
    static void stripVariationData(Map<String, TableSource> tables) throws IOException {
        zero32(tables, "GDEF", 14, 3); // itemVarStoreOffset
        zero32(tables, "GSUB", 10, 1); // featureVariationsOffset
        zero32(tables, "GPOS", 10, 1); // featureVariationsOffset
        zero32(tables, "BASE", 8, 1);  // itemVarStoreOffset
    }

    private static void zero32(Map<String, TableSource> tables, String tag, int at, int minMinorVersion)
            throws IOException {
        TableSource src = tables.get(tag);
        if (src == null || src.length() < at + 4) return;
        byte[] hdr = src.readSlice(0, at + 4);
        BinaryReader r = new BinaryReader(hdr);
        int major = r.u16();
        int minor = r.u16();
        if (major != 1 || minor < minMinorVersion) return;
        if (r.seek(at).u32() == 0) return;

        if (src.length() <= 16 * 1024 * 1024) {
            byte[] copy = src.readSlice(0, (int) src.length());
            copy[at] = copy[at + 1] = copy[at + 2] = copy[at + 3] = 0;
            tables.put(tag, new TableSource.MemoryBytes(copy));
        }
    }
}
