package com.typographust.font;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.BinaryWriter;
import com.typographust.font.io.SfntBuilder;
import com.typographust.font.io.TableSource;
import com.typographust.font.io.TempStore;
import com.typographust.font.outline.CompactGlyph;
import com.typographust.font.outline.CurveAligner;
import com.typographust.font.outline.GlyfGlyphReader;
import com.typographust.font.outline.GlyphReader;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.synthesis.CompiledModel;
import com.typographust.font.synthesis.Deformation;
import com.typographust.font.synthesis.FigurePlanner;
import com.typographust.font.table.FvarStatBuilder;
import com.typographust.font.table.GsubEditor;
import com.typographust.font.table.GvarBuilder;
import com.typographust.font.table.NameCodec;
import com.typographust.font.table.PostCodec;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Constant-heap, per-glyph streaming variable font builder.
 * <p>
 * Supports single-face synthetic builds, multi-face drawn masters, corner masters (e.g. Bold Italic
 * at {@code wght=700, ital=1}), CFF/CFF2 joint quadratization, and synthetic stops extrapolated from
 * the nearest drawn master — all processed <b>one glyph at a time</b> with O(1) heap usage.
 */
public final class FontBuilder {
    private static final int STREAM_BUF = 64 * 1024;

    private static final List<String> DROPPED = List.of(
            "fpgm", "prep", "cvt ", "hdmx", "LTSH", "VDMX", "DSIG",
            // Embedded bitmap caches no longer match deformed outlines or advances
            "EBDT", "EBLC", "EBSC", "CBDT", "CBLC", "sbix",
            "fvar", "gvar", "avar", "cvar", "HVAR", "VVAR", "MVAR", "STAT"
    );

    private record WidthEntry(double wdth, int os2Class, String label) {}

    private static final List<WidthEntry> WIDTH_TABLE = List.of(
            new WidthEntry(50, 1, "UltraCondensed"),
            new WidthEntry(62.5, 2, "ExtraCondensed"),
            new WidthEntry(75, 3, "Condensed"),
            new WidthEntry(87.5, 4, "SemiCondensed"),
            new WidthEntry(100, 5, "Normal"),
            new WidthEntry(112.5, 6, "SemiExpanded"),
            new WidthEntry(125, 7, "Expanded"),
            new WidthEntry(150, 8, "ExtraExpanded"),
            new WidthEntry(200, 9, "UltraExpanded")
    );

    private FontBuilder() {}

    public record BuildOptions(
            String familyName,
            List<AxisModels.AxisDef> axes,
            List<AxisModels.NamedInstance> instances,
            List<AxisModels.CornerMaster> corners,
            FigurePlanner.FigureOptions figures,
            Deformation baseDeformation
    ) {
        public BuildOptions(String familyName, List<AxisModels.AxisDef> axes, List<AxisModels.NamedInstance> instances) {
            this(familyName, axes, instances, List.of(), FigurePlanner.FigureOptions.DEFAULT, Deformation.IDENTITY);
        }

        public BuildOptions(
                String familyName,
                List<AxisModels.AxisDef> axes,
                List<AxisModels.NamedInstance> instances,
                List<AxisModels.CornerMaster> corners) {
            this(familyName, axes, instances, corners, FigurePlanner.FigureOptions.DEFAULT, Deformation.IDENTITY);
        }

        public BuildOptions(
                String familyName,
                List<AxisModels.AxisDef> axes,
                List<AxisModels.NamedInstance> instances,
                List<AxisModels.CornerMaster> corners,
                FigurePlanner.FigureOptions figures) {
            this(familyName, axes, instances, corners, figures, Deformation.IDENTITY);
        }
    }

    public record BuildResult(
            Path outputFile,
            long fileSize,
            int masterCount,
            int[] drawnMatchCounts,
            List<String> warnings
    ) {}

    private record DrawnSlot(
            int drawnIndex,
            DrawnFace face,
            double[] location,
            boolean corner,
            Deformation extraDeformation,
            Deformation fallbackDeformation
    ) {}

    private record SyntheticSlot(
            double[] location,
            double[] anchor,
            Deformation deformation
    ) {}

    private static final class NameBuilder {
        private final Map<Integer, String> entries = new LinkedHashMap<>();
        private final Map<String, Integer> reuse = new LinkedHashMap<>();
        private int next = 256;

        void set(int id, String value) {
            entries.put(id, value);
        }

        int add(String value) {
            Integer existing = reuse.get(value);
            if (existing != null) return existing;
            int id = next++;
            entries.put(id, value);
            reuse.put(value, id);
            return id;
        }

        byte[] build() {
            return NameCodec.build(entries);
        }
    }

    public static BuildResult buildVariableFont(
            SourceFont source,
            BuildOptions options,
            Path outputFile,
            TempStore tempStore) throws IOException {
        return buildVariableFont(source, options, outputFile, tempStore, () -> false);
    }

    public static BuildResult buildVariableFont(
            SourceFont source,
            BuildOptions options,
            Path outputFile,
            TempStore tempStore,
            BooleanSupplier cancelled) throws IOException {
        List<AxisModels.AxisDef> axes = options.axes();
        List<String> problems = AxisModels.validateAxes(axes);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("Invalid axes: " + String.join("; ", problems));
        }

        List<String> warnings = new ArrayList<>();
        int axisCount = axes.size();
        int origNumGlyphs = source.metrics().numGlyphs();
        if (origNumGlyphs > 0xFFFF) {
            throw new IllegalArgumentException("numGlyphs exceeds OpenType uint16 limit: " + origNumGlyphs);
        }

        // Plan optional tabular/proportional figures (~10–30 glyphs total)
        FigurePlanner.FigureInfo figInfo = FigurePlanner.analyze(source);
        FigurePlanner.FigurePlan figPlan = FigurePlanner.plan(source, figInfo, options.figures());
        if (options.figures() != null && options.figures().enabled()
                && figInfo.generates() != null && figPlan == null) {
            warnings.add("Adding figure glyphs would exceed the 65,535 glyph limit, so figure generation was skipped.");
        }
        int addedFigCount = (figPlan != null) ? figPlan.sources().length : 0;
        int numGlyphs = origNumGlyphs + addedFigCount;
        int[] tabularDigits = figInfo.tabular() ? figInfo.digits() : null;
        int tabularDefaultWidth = 0;
        if (tabularDigits != null) {
            for (int adv : figInfo.advances()) tabularDefaultWidth = Math.max(tabularDefaultWidth, adv);
        }

        // Track only the ~10–30 figure source glyphs across masters (negligible heap: < 200 KB)
        int figSourceCount = (figPlan != null) ? figPlan.sources().length : 0;
        CompactGlyph[] figBaseSources = (figPlan != null) ? new CompactGlyph[figSourceCount] : null;
        CompactGlyph[][] figMasterSources = null;
        Map<Integer, Integer> figSourceIndex = null;
        if (figPlan != null) {
            figSourceIndex = new HashMap<>(figSourceCount * 2);
            for (int i = 0; i < figSourceCount; i++) figSourceIndex.put(figPlan.sources()[i], i);
        }

        List<DrawnFace> drawnFaces = source.drawn();
        Map<String, Integer> drawnIndexById = new HashMap<>();
        for (int i = 0; i < drawnFaces.size(); i++) {
            drawnIndexById.put(drawnFaces.get(i).id(), i);
        }

        // 1. Plan on-axis drawn slots, corner slots, and synthetic slots
        double[] extentLo = new double[axisCount];
        double[] extentHi = new double[axisCount];
        Set<String> seenLocs = new HashSet<>();

        List<DrawnSlot> onAxisSlots = new ArrayList<>();
        List<DrawnSlot> cornerSlots = new ArrayList<>();

        for (int a = 0; a < axisCount; a++) {
            AxisModels.AxisDef axis = axes.get(a);
            for (AxisModels.AxisStop stop : axis.stops()) {
                if (stop.faceId() == null) continue;
                Integer dIdx = drawnIndexById.get(stop.faceId());
                if (dIdx == null) continue;
                double norm = AxisModels.normalize(axis, stop.at());
                if (norm == 0.0) continue;
                double[] loc = new double[axisCount];
                loc[a] = norm;
                if (seenLocs.add(locKey(loc))) {
                    DrawnFace df = drawnFaces.get(dIdx);
                    onAxisSlots.add(new DrawnSlot(
                            dIdx, df, loc, false, stop.deformation(), fallbackDeformation(source, df)));
                    if (norm < extentLo[a]) extentLo[a] = norm;
                    if (norm > extentHi[a]) extentHi[a] = norm;
                }
            }
        }

        for (AxisModels.CornerMaster corner : options.corners()) {
            Integer dIdx = drawnIndexById.get(corner.faceId());
            if (dIdx == null) continue;
            if (!corner.coords().keySet().stream().allMatch(tag -> findAxis(axes, tag) != null)) continue;
            double[] loc = new double[axisCount];
            int nonZero = 0;
            for (int a = 0; a < axisCount; a++) {
                AxisModels.AxisDef axis = axes.get(a);
                Double userVal = corner.coords().get(axis.tag());
                if (userVal != null) {
                    loc[a] = AxisModels.normalize(axis, userVal);
                    if (loc[a] != 0.0) nonZero++;
                }
            }
            if (nonZero < 2) continue;
            if (seenLocs.add(locKey(loc))) {
                DrawnFace df = drawnFaces.get(dIdx);
                cornerSlots.add(new DrawnSlot(
                        dIdx, df, loc, true, Deformation.IDENTITY, fallbackDeformation(source, df)));
            }
        }

        List<DrawnSlot> allDrawnSlots = new ArrayList<>(onAxisSlots.size() + cornerSlots.size());
        allDrawnSlots.addAll(onAxisSlots);
        allDrawnSlots.addAll(cornerSlots);

        List<SyntheticSlot> syntheticSlots = new ArrayList<>();
        for (int a = 0; a < axisCount; a++) {
            AxisModels.AxisDef axis = axes.get(a);
            for (AxisModels.AxisStop stop : axis.stops()) {
                if (stop.faceId() != null && drawnIndexById.containsKey(stop.faceId())) continue;
                double norm = AxisModels.normalize(axis, stop.at());
                if (norm == 0.0) continue;
                double[] loc = new double[axisCount];
                loc[a] = norm;
                double[] anchor = new double[axisCount];
                anchor[a] = Math.min(extentHi[a], Math.max(extentLo[a], norm));
                syntheticSlots.add(new SyntheticSlot(loc, anchor, stop.deformation()));
            }
        }

        // Mixed CJK/Latin per-glyph stroke scaling: when a CJK font has measurably thicker embedded
        // Latin stems (e.g. msjh.ttc: CJK 103u vs Latin 170u), scale Latin/ASCII glyph strokes by
        // (latinStem / cjkStem) so mixed text stays optically balanced at zero extra point cost.
        boolean[] isLatinGlyph = null;
        double latinStrokeScale = 1.0;
        var prof = source.stemProfile();
        boolean isCjkFont = prof.kind() != com.typographust.font.synthesis.StemMeasurer.StemKind.GENERAL;
        int upem = source.metrics().unitsPerEm();
        if (isCjkFont && prof.transformStem() > 0.0 && prof.latinStem() > prof.transformStem() * 1.15) {
            latinStrokeScale = Math.min(2.0, prof.latinStem() / prof.transformStem());
            isLatinGlyph = new boolean[origNumGlyphs];
            for (Map.Entry<Integer, Integer> entry : source.cmap().entrySet()) {
                int cp = entry.getKey();
                int g = entry.getValue();
                if (g > 0 && g < origNumGlyphs && cp >= 0x20 && cp <= 0x024F) {
                    isLatinGlyph[g] = true;
                }
            }
        }

        // Precompute Latin-scaled synthetic deformations if needed (no extra per-glyph allocations)
        Deformation[] latinSynDefs = null;
        if (isLatinGlyph != null && !syntheticSlots.isEmpty()) {
            latinSynDefs = new Deformation[syntheticSlots.size()];
            for (int s = 0; s < syntheticSlots.size(); s++) {
                Deformation d = syntheticSlots.get(s).deformation();
                latinSynDefs[s] = d.withScaledStroke(latinStrokeScale).withYWeightRatio(1.0);
            }
        }

        // Optional base-outline baking (used by Manual weight "Bake glyf" override mode on single-face builds)
        Deformation baseDef = options.baseDeformation() != null ? options.baseDeformation() : Deformation.IDENTITY;
        boolean hasBaseDef = !baseDef.isIdentity() && allDrawnSlots.isEmpty();
        Deformation latinBaseDef = (hasBaseDef && isLatinGlyph != null)
                ? baseDef.withScaledStroke(latinStrokeScale).withYWeightRatio(1.0)
                : null;

        // Precompile variation model topologies (< 10 KB total, reused for all glyphs!)
        CompiledModel onAxisModel = CompiledModel.compile(locationsOf(onAxisSlots), axisCount);
        CompiledModel drawnModel = CompiledModel.compile(locationsOf(allDrawnSlots), axisCount);

        int totalMasters = allDrawnSlots.size() + syntheticSlots.size();
        double[][] fullLocs = new double[totalMasters][];
        for (int i = 0; i < allDrawnSlots.size(); i++) fullLocs[i] = allDrawnSlots.get(i).location();
        for (int i = 0; i < syntheticSlots.size(); i++) fullLocs[allDrawnSlots.size() + i] = syntheticSlots.get(i).location();
        CompiledModel fullModel = CompiledModel.compile(fullLocs, axisCount);
        int masterCount = fullModel.masterCount;

        if (masterCount == 0) {
            warnings.add("No axis produces any outline change, so the exported font has no variation.");
        }
        if (source.isAlreadyVariable()) {
            warnings.add("The source already had variation data; it was replaced by the axes defined here.");
        }

        Path glyfTmp = tempStore.newTempFile("vf-glyf", ".bin");
        Path hmtxTmp = tempStore.newTempFile("vf-hmtx", ".bin");
        Path tuplesTmp = tempStore.newTempFile("vf-gvar-tuples", ".bin");
        Path gvarTmp = tempStore.newTempFile("vf-gvar", ".bin");
        Path gsubTmp = tempStore.newTempFile("vf-gsub", ".bin");

        long[] locaOffsets = new long[numGlyphs + 1];
        long[] gvarOffsets = new long[numGlyphs + 1];
        int[] drawnMatchCounts = new int[drawnFaces.size()];
        if (figPlan != null && masterCount > 0) {
            figMasterSources = new CompactGlyph[masterCount][figSourceCount];
        }

        int maxPoints = 0;
        int maxContours = 0;
        int advanceWidthMax = 0;
        int minLsb = Integer.MAX_VALUE;
        int minRsb = Integer.MAX_VALUE;
        int xMaxExtent = Integer.MIN_VALUE;
        double bboxXMin = Double.POSITIVE_INFINITY;
        double bboxYMin = Double.POSITIVE_INFINITY;
        double bboxXMax = Double.NEGATIVE_INFINITY;
        double bboxYMax = Double.NEGATIVE_INFINITY;

        double tolerance = Math.max(0.5, source.metrics().unitsPerEm() / 1000.0);
        int drawnCount = allDrawnSlots.size();
        boolean hasDrawnSlots = drawnCount > 0;
        boolean hasCorners = !cornerSlots.isEmpty();

        // Single-glyph reusable scratch buffers (O(1) heap regardless of numGlyphs!)
        CompactGlyph rawDef = new CompactGlyph();
        CompactGlyph rawBase = hasBaseDef ? new CompactGlyph() : null;
        CompactGlyph base = new CompactGlyph();
        CompactGlyph basisBuf = new CompactGlyph();
        CompactGlyph tempBuf = new CompactGlyph();

        CompactGlyph[] rawDrawn = new CompactGlyph[drawnCount];
        CompactGlyph[] alignedDrawn = new CompactGlyph[drawnCount];
        boolean[] drawnCubic = new boolean[drawnCount];
        double[] drawnAngle = new double[drawnCount];
        boolean[] drawnPresent = new boolean[drawnCount];
        boolean[] drawnMatched = new boolean[drawnCount];
        for (int k = 0; k < drawnCount; k++) {
            rawDrawn[k] = new CompactGlyph();
            alignedDrawn[k] = new CompactGlyph();
            drawnCubic[k] = allDrawnSlots.get(k).face().cubic();
            drawnAngle[k] = allDrawnSlots.get(k).face().italicAngle();
        }

        CompactGlyph[] masterGlyphs = new CompactGlyph[masterCount];
        for (int m = 0; m < masterCount; m++) masterGlyphs[m] = new CompactGlyph();

        int[][] dx = allocDeltaRows(masterCount, 128);
        int[][] dy = allocDeltaRows(masterCount, 128);
        int[] dAdvance = new int[masterCount];

        int[][] drawnDx = allocDeltaRows(drawnModel.masterCount, 128);
        int[][] drawnDy = allocDeltaRows(drawnModel.masterCount, 128);
        int[] drawnDAdv = new int[drawnModel.masterCount];

        int[][] onAxisDx = allocDeltaRows(onAxisModel.masterCount, 128);
        int[][] onAxisDy = allocDeltaRows(onAxisModel.masterCount, 128);
        int[] onAxisDAdv = new int[onAxisModel.masterCount];

        int[] box = new int[4];
        byte[] hmtxEntry = new byte[4];
        BinaryWriter glyfWriter = new BinaryWriter(2048);
        BinaryWriter gvarRecordWriter = new BinaryWriter(2048);
        GvarBuilder.Scratch gvarScratch = masterCount > 0 ? new GvarBuilder.Scratch(masterCount) : null;

        try {
            GlyphReader defReader = source.defaultReader();
            boolean defCubic = defReader.isCubic();
            double defAngle = source.italic() ? source.italicAngle() : 0.0;
            long glyfPos = 0;
            long tuplesPos = 0;

            try (OutputStream glyfOut = new BufferedOutputStream(
                         Files.newOutputStream(glyfTmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING),
                         STREAM_BUF);
                 OutputStream hmtxOut = new BufferedOutputStream(
                         Files.newOutputStream(hmtxTmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING),
                         STREAM_BUF);
                 OutputStream tuplesOut = masterCount > 0
                         ? new BufferedOutputStream(
                                 Files.newOutputStream(tuplesTmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING),
                                 STREAM_BUF)
                         : OutputStream.nullOutputStream()) {

                for (int gid = 0; gid < origNumGlyphs; gid++) {
                    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                        throw new CancellationException("Variable font build cancelled at glyph " + gid);
                    }

                    // 1. Read default + corresponding drawn-master outlines for this single glyph
                    defReader.readGlyph(gid, rawDef);
                    if (hasDrawnSlots) {
                        for (int k = 0; k < drawnCount; k++) {
                            DrawnSlot slot = allDrawnSlots.get(k);
                            int otherGid = slot.face().glyphMap()[gid];
                            if (otherGid >= 0) {
                                slot.face().reader().readGlyph(otherGid, rawDrawn[k]);
                                drawnPresent[k] = true;
                            } else {
                                rawDrawn[k].clear();
                                drawnPresent[k] = false;
                            }
                        }
                        CurveAligner.assembleGlyph(
                                rawDef, defCubic, defAngle,
                                rawDrawn, drawnCubic, drawnAngle, drawnPresent,
                                tolerance, base, alignedDrawn, drawnMatched);
                        for (int k = 0; k < drawnCount; k++) {
                            if (drawnMatched[k]) {
                                drawnMatchCounts[allDrawnSlots.get(k).drawnIndex()]++;
                            }
                        }
                    } else if (defCubic) {
                        CurveAligner.quadratize(rawDef, tolerance, base);
                    } else {
                        base.copyFrom(rawDef);
                    }

                    // Equalize default tabular digit widths inside the base outline if needed
                    if (tabularDigits != null && FigurePlanner.indexOf(tabularDigits, gid) >= 0
                            && base.advance != tabularDefaultWidth) {
                        int shift = (int) Math.round((tabularDefaultWidth - base.advance) / 2.0);
                        for (int i = 0; i < base.pointCount; i++) base.xs[i] += shift;
                        base.advance = tabularDefaultWidth;
                        base.lsb += shift;
                    }

                    // Bake manual weight offset into the stored base glyf outline (preserving rawBase for synthetic stops)
                    boolean cjkFixedAdv = isCjkFont && base.advance == upem
                            && (isLatinGlyph == null || !isLatinGlyph[gid]);
                    if (hasBaseDef) {
                        rawBase.copyFrom(base);
                        Deformation bd = (latinBaseDef != null && isLatinGlyph[gid]) ? latinBaseDef : baseDef;
                        bd.applyInto(rawBase, base, cjkFixedAdv);
                    }

                    int n = base.pointCount;

                    // Capture tiny subset (~10–30 glyphs) for figure derivation at the end of the loop
                    Integer figSlot = (figSourceIndex != null) ? figSourceIndex.get(gid) : null;
                    if (figSlot != null) {
                        figBaseSources[figSlot] = base.detachedCopy();
                    }

                    // 2. Write simple glyf entry (4-byte padded)
                    locaOffsets[gid] = glyfPos;
                    glyfWriter.reset();
                    GlyfGlyphReader.writeGlyph(base, glyfWriter);
                    if (glyfWriter.length() > 0) {
                        glyfWriter.pad(4);
                        glyfOut.write(glyfWriter.buffer(), 0, glyfWriter.length());
                        glyfPos += glyfWriter.length();
                    }

                    // 3. Write hmtx entry & update hhea / maxp / head stats
                    base.bounds(box);
                    int lsb = n > 0 ? box[0] : base.lsb;
                    int adv = Math.max(0, base.advance);
                    hmtxEntry[0] = (byte) ((adv >>> 8) & 0xFF);
                    hmtxEntry[1] = (byte) (adv & 0xFF);
                    hmtxEntry[2] = (byte) ((lsb >>> 8) & 0xFF);
                    hmtxEntry[3] = (byte) (lsb & 0xFF);
                    hmtxOut.write(hmtxEntry);

                    if (adv > advanceWidthMax) advanceWidthMax = adv;
                    if (n > 0) {
                        int inkWidth = box[2] - box[0];
                        if (lsb < minLsb) minLsb = lsb;
                        int rsb = adv - (lsb + inkWidth);
                        if (rsb < minRsb) minRsb = rsb;
                        int extent = lsb + inkWidth;
                        if (extent > xMaxExtent) xMaxExtent = extent;

                        if (box[0] < bboxXMin) bboxXMin = box[0];
                        if (box[1] < bboxYMin) bboxYMin = box[1];
                        if (box[2] > bboxXMax) bboxXMax = box[2];
                        if (box[3] > bboxYMax) bboxYMax = box[3];

                        if (n > maxPoints) maxPoints = n;
                        if (base.contourCount > maxContours) maxContours = base.contourCount;
                    }

                    if (masterCount == 0) continue;

                    ensureDeltaRows(dx, dy, n);
                    ensureDeltaRows(drawnDx, drawnDy, n);
                    ensureDeltaRows(onAxisDx, onAxisDy, n);

                    // 4a. Prepare on-axis drawn master glyphs (fallback to synthesis + hint when unmatched)
                    for (int k = 0; k < onAxisSlots.size(); k++) {
                        DrawnSlot slot = onAxisSlots.get(k);
                        CompactGlyph dst = masterGlyphs[k];
                        if (drawnMatched[k]) {
                            if (slot.extraDeformation().isIdentity()) {
                                dst.copyFrom(alignedDrawn[k]);
                            } else {
                                slot.extraDeformation().applyInto(alignedDrawn[k], dst);
                            }
                        } else {
                            slot.fallbackDeformation().applyInto(base, dst);
                            if (drawnPresent[k]) {
                                fitToHintInPlace(dst, rawDrawn[k].advance, CurveAligner.inkCenter(rawDrawn[k]));
                            }
                            if (!slot.extraDeformation().isIdentity()) {
                                slot.extraDeformation().applyInto(dst, tempBuf);
                                dst.copyFrom(tempBuf);
                            }
                        }
                    }

                    // 4b. Prepare corner masters (unmatched glyphs start from on-axis model prediction)
                    if (hasCorners) {
                        onAxisModel.solveGlyph(base, masterGlyphs, onAxisDx, onAxisDy, onAxisDAdv);
                        for (int ci = 0; ci < cornerSlots.size(); ci++) {
                            int k = onAxisSlots.size() + ci;
                            DrawnSlot slot = cornerSlots.get(ci);
                            if (drawnMatched[k]) {
                                masterGlyphs[k].copyFrom(alignedDrawn[k]);
                            } else if (drawnPresent[k]) {
                                instantiateOne(base, onAxisModel, onAxisDx, onAxisDy, onAxisDAdv, slot.location(), masterGlyphs[k]);
                                fitToHintInPlace(masterGlyphs[k], rawDrawn[k].advance, CurveAligner.inkCenter(rawDrawn[k]));
                            } else {
                                masterGlyphs[k] = null; // keep prediction (zero delta)
                            }
                        }
                    }

                    // 4c. Solve drawn masters so synthetic stops beyond drawn range start from the drawn extreme
                    if (!syntheticSlots.isEmpty()) {
                        if (hasDrawnSlots) {
                            drawnModel.solveGlyph(base, masterGlyphs, drawnDx, drawnDy, drawnDAdv);
                        }
                        for (int s = 0; s < syntheticSlots.size(); s++) {
                            SyntheticSlot syn = syntheticSlots.get(s);
                            Deformation synDef = (latinSynDefs != null && isLatinGlyph[gid])
                                    ? latinSynDefs[s]
                                    : syn.deformation();
                            int targetIdx = drawnCount + s;
                            // Restore slot if a corner master previously set it null
                            if (masterGlyphs[targetIdx] == null) masterGlyphs[targetIdx] = new CompactGlyph();

                            boolean atZero = isZero(syn.anchor());
                            if (atZero || !hasDrawnSlots) {
                                synDef.applyInto(hasBaseDef ? rawBase : base, masterGlyphs[targetIdx], cjkFixedAdv);
                            } else {
                                instantiateOne(base, drawnModel, drawnDx, drawnDy, drawnDAdv, syn.anchor(), basisBuf);
                                synDef.applyInto(basisBuf, masterGlyphs[targetIdx], cjkFixedAdv);
                            }
                        }
                    }

                    // 4d. Solve full model & encode gvar tuples
                    if (figSlot != null && figMasterSources != null) {
                        for (int m = 0; m < masterCount; m++) {
                            if (masterGlyphs[m] != null) {
                                figMasterSources[m][figSlot] = masterGlyphs[m].detachedCopy();
                            }
                        }
                    }
                    fullModel.solveGlyph(base, masterGlyphs, dx, dy, dAdvance);

                    // Restore any nulled corner slots for next glyph iteration
                    if (hasCorners) {
                        for (int ci = 0; ci < cornerSlots.size(); ci++) {
                            int k = onAxisSlots.size() + ci;
                            if (masterGlyphs[k] == null) masterGlyphs[k] = new CompactGlyph();
                        }
                    }

                    for (int m = 0; m < masterCount; m++) {
                        int[] mdx = dx[m];
                        int[] mdy = dy[m];
                        for (int i = 0; i < n; i++) {
                            double mx = base.xs[i] + mdx[i];
                            double my = base.ys[i] + mdy[i];
                            if (mx < bboxXMin) bboxXMin = mx;
                            if (mx > bboxXMax) bboxXMax = mx;
                            if (my < bboxYMin) bboxYMin = my;
                            if (my > bboxYMax) bboxYMax = my;
                        }
                    }

                    gvarOffsets[gid] = tuplesPos;
                    GvarBuilder.encodeGlyph(base, n, fullModel, dx, dy, dAdvance, gvarScratch, gvarRecordWriter);
                    if (gvarRecordWriter.length() > 0) {
                        tuplesOut.write(gvarRecordWriter.buffer(), 0, gvarRecordWriter.length());
                        tuplesPos += gvarRecordWriter.length();
                    }
                }

                // Append the ~10–30 generated tabular/proportional figure glyphs (derived per master)
                if (figPlan != null) {
                    CompactGlyph[] baseFigs = FigurePlanner.deriveFigureGlyphs(figBaseSources, figPlan);
                    CompactGlyph[][] masterFigs = (masterCount > 0) ? new CompactGlyph[masterCount][] : null;
                    if (masterCount > 0 && figMasterSources != null) {
                        for (int m = 0; m < masterCount; m++) {
                            masterFigs[m] = FigurePlanner.deriveFigureGlyphs(figMasterSources[m], figPlan);
                        }
                    }
                    if (baseFigs != null) {
                        for (int fi = 0; fi < addedFigCount; fi++) {
                            int gid = origNumGlyphs + fi;
                            CompactGlyph fg = baseFigs[fi];
                            int n = fg.pointCount;

                            locaOffsets[gid] = glyfPos;
                            glyfWriter.reset();
                            GlyfGlyphReader.writeGlyph(fg, glyfWriter);
                            if (glyfWriter.length() > 0) {
                                glyfWriter.pad(4);
                                glyfOut.write(glyfWriter.buffer(), 0, glyfWriter.length());
                                glyfPos += glyfWriter.length();
                            }

                            fg.bounds(box);
                            int lsb = n > 0 ? box[0] : fg.lsb;
                            int adv = Math.max(0, fg.advance);
                            hmtxEntry[0] = (byte) ((adv >>> 8) & 0xFF);
                            hmtxEntry[1] = (byte) (adv & 0xFF);
                            hmtxEntry[2] = (byte) ((lsb >>> 8) & 0xFF);
                            hmtxEntry[3] = (byte) (lsb & 0xFF);
                            hmtxOut.write(hmtxEntry);
                            if (adv > advanceWidthMax) advanceWidthMax = adv;
                            if (n > 0) {
                                int inkWidth = box[2] - box[0];
                                if (lsb < minLsb) minLsb = lsb;
                                int rsb = adv - (lsb + inkWidth);
                                if (rsb < minRsb) minRsb = rsb;
                                if (lsb + inkWidth > xMaxExtent) xMaxExtent = lsb + inkWidth;
                                if (box[0] < bboxXMin) bboxXMin = box[0];
                                if (box[1] < bboxYMin) bboxYMin = box[1];
                                if (box[2] > bboxXMax) bboxXMax = box[2];
                                if (box[3] > bboxYMax) bboxYMax = box[3];
                                if (n > maxPoints) maxPoints = n;
                                if (fg.contourCount > maxContours) maxContours = fg.contourCount;
                            }

                            if (masterCount > 0) {
                                ensureDeltaRows(dx, dy, n);
                                CompactGlyph[] fgMasters = new CompactGlyph[masterCount];
                                for (int m = 0; m < masterCount; m++) {
                                    fgMasters[m] = (masterFigs != null && masterFigs[m] != null) ? masterFigs[m][fi] : null;
                                }
                                fullModel.solveGlyph(fg, fgMasters, dx, dy, dAdvance);
                                gvarOffsets[gid] = tuplesPos;
                                GvarBuilder.encodeGlyph(fg, n, fullModel, dx, dy, dAdvance, gvarScratch, gvarRecordWriter);
                                if (gvarRecordWriter.length() > 0) {
                                    tuplesOut.write(gvarRecordWriter.buffer(), 0, gvarRecordWriter.length());
                                    tuplesPos += gvarRecordWriter.length();
                                }
                            }
                        }
                    }
                }
                locaOffsets[numGlyphs] = glyfPos;
                gvarOffsets[numGlyphs] = tuplesPos;
            }

            // Build table map for streaming SFNT assembly
            Map<String, TableSource> tables = new LinkedHashMap<>(source.tables());
            for (String tag : DROPPED) tables.remove(tag);

            // Update GSUB, post, and vmtx for generated figures
            if (figPlan != null) {
                try {
                    TableSource newGsub = GsubEditor.addSubstitutions(
                            tables.get("GSUB"), figPlan.features(), gsubTmp, tempStore);
                    tables.put("GSUB", newGsub);
                } catch (IOException e) {
                    String tags = figPlan.features().stream()
                            .map(GsubEditor.SubstitutionFeature::tag)
                            .reduce((a, b) -> a + "/" + b).orElse("");
                    warnings.add("Figures were added, but GSUB could not take " + tags + ": " + e.getMessage());
                }

                TableSource postSrc = tables.get("post");
                String[] existingNames = com.typographust.font.table.PostCodec.parseNames(postSrc, origNumGlyphs);
                if (existingNames != null) {
                    List<String> allNames = new ArrayList<>(origNumGlyphs + addedFigCount);
                    allNames.addAll(Arrays.asList(existingNames));
                    allNames.addAll(figPlan.names());
                    tables.put("post", new TableSource.MemoryBytes(
                            com.typographust.font.table.PostCodec.buildPostWithNames(postSrc, allNames)));
                } else if (postSrc != null && postSrc.length() >= 32
                        && new BinaryReader(postSrc.readSlice(0, 4)).i32() != 0x00030000) {
                    byte[] v3 = postSrc.readSlice(0, 32);
                    v3[0] = 0x00; v3[1] = 0x03; v3[2] = 0x00; v3[3] = 0x00;
                    tables.put("post", new TableSource.MemoryBytes(v3));
                }

                updateVerticalMetrics(tables, origNumGlyphs, figPlan);
            }

            tables.put("glyf", new TableSource.FileSlice(tempStore.openRead(glyfTmp), 0, glyfPos));
            tables.put("hmtx", new TableSource.FileSlice(tempStore.openRead(hmtxTmp), 0, numGlyphs * 4L));

            BinaryWriter loca = new BinaryWriter((numGlyphs + 1) * 4);
            for (int i = 0; i <= numGlyphs; i++) loca.u32(locaOffsets[i]);
            tables.put("loca", new TableSource.MemoryBytes(loca.toBytes()));

            byte[] hhea = source.tables().get("hhea").readSlice(0, (int) source.tables().get("hhea").length());
            putU16(hhea, 10, advanceWidthMax);
            putI16(hhea, 12, minLsb == Integer.MAX_VALUE ? 0 : minLsb);
            putI16(hhea, 14, minRsb == Integer.MAX_VALUE ? 0 : minRsb);
            putI16(hhea, 16, xMaxExtent == Integer.MIN_VALUE ? 0 : xMaxExtent);
            putU16(hhea, 34, numGlyphs);
            tables.put("hhea", new TableSource.MemoryBytes(hhea));

            BinaryWriter maxp = new BinaryWriter(32);
            maxp.u32(0x00010000);
            maxp.u16(numGlyphs);
            maxp.u16(Math.min(0xFFFF, maxPoints));
            maxp.u16(Math.min(0xFFFF, maxContours));
            maxp.u16(0);
            maxp.u16(0);
            maxp.u16(1);
            for (int i = 0; i < 8; i++) maxp.u16(0);
            tables.put("maxp", new TableSource.MemoryBytes(maxp.toBytes()));

            byte[] head = source.tables().get("head").readSlice(0, 54);
            if (!Double.isFinite(bboxXMin)) {
                bboxXMin = bboxYMin = bboxXMax = bboxYMax = 0;
            }
            putI16(head, 36, clampI16(bboxXMin));
            putI16(head, 38, clampI16(bboxYMin));
            putI16(head, 40, clampI16(bboxXMax));
            putI16(head, 42, clampI16(bboxYMax));
            putI16(head, 50, 1);

            AxisModels.AxisDef wghtAxis = findAxis(axes, "wght");
            AxisModels.AxisDef wdthAxis = findAxis(axes, "wdth");
            patchOs2AndMacStyle(tables, source.tables().get("OS/2"), head,
                    wghtAxis != null ? wghtAxis.def() : null,
                    wdthAxis != null ? wdthAxis.def() : null,
                    source.italic(),
                    false);
            tables.put("head", new TableSource.MemoryBytes(head));

            NameBuilder names = new NameBuilder();
            String family = (options.familyName() == null || options.familyName().isBlank())
                    ? source.familyName()
                    : options.familyName().trim();
            String psFamily = NameCodec.postScriptSafe(family.replaceAll("\\s+", ""));
            String defaultStyle = source.italic() ? "Italic" : "Regular";

            names.set(1, family);
            names.set(2, defaultStyle);
            names.set(3, family + "; " + source.version() + "; variable");
            names.set(4, family + " " + defaultStyle);
            names.set(5, source.version());
            names.set(6, psFamily + "-" + defaultStyle);
            names.set(16, family);
            names.set(17, defaultStyle);
            names.set(25, psFamily);

            int[] axisNameIDs = new int[axisCount];
            for (int i = 0; i < axisCount; i++) {
                AxisModels.AxisDef a = axes.get(i);
                axisNameIDs[i] = names.add(a.name().isBlank() ? a.tag() : a.name().trim());
            }

            List<FvarStatBuilder.InstanceEntry> instanceEntries = new ArrayList<>(options.instances().size());
            for (AxisModels.NamedInstance inst : options.instances()) {
                String label = (inst.name() == null || inst.name().isBlank()) ? "Instance" : inst.name().trim();
                double[] coords = new double[axisCount];
                for (int i = 0; i < axisCount; i++) {
                    AxisModels.AxisDef a = axes.get(i);
                    coords[i] = AxisModels.clampAxis(a, inst.coords().getOrDefault(a.tag(), a.def()));
                }
                int subId = names.add(label);
                int psId = names.add(psFamily + "-" + NameCodec.postScriptSafe(label.replaceAll("\\s+", "")));
                instanceEntries.add(new FvarStatBuilder.InstanceEntry(subId, psId, coords));
            }

            List<FvarStatBuilder.AxisValueEntry> statValues = buildStatValues(axes, names);
            int elidedFallbackNameID = names.add(defaultStyle);

            tables.put("name", new TableSource.MemoryBytes(names.build()));
            tables.put("fvar", new TableSource.MemoryBytes(FvarStatBuilder.buildFvar(axes, axisNameIDs, instanceEntries)));
            tables.put("STAT", new TableSource.MemoryBytes(
                    FvarStatBuilder.buildStat(axes, axisNameIDs, statValues, elidedFallbackNameID)));

            if (masterCount > 0) {
                TableSource gvarSource = GvarBuilder.assembleTable(
                        numGlyphs, fullModel, tuplesTmp, gvarOffsets, gvarTmp, tempStore);
                tables.put("gvar", gvarSource);
            }

            long outputSize = SfntBuilder.writeTo(tables, outputFile);
            return new BuildResult(outputFile, outputSize, masterCount, drawnMatchCounts, warnings);
        } finally {
            tempStore.deleteTemp(glyfTmp);
            tempStore.deleteTemp(hmtxTmp);
            tempStore.deleteTemp(tuplesTmp);
            tempStore.deleteTemp(gvarTmp);
            tempStore.deleteTemp(gsubTmp);
        }
    }

    private static void updateVerticalMetrics(
            Map<String, TableSource> tables, int origNumGlyphs, FigurePlanner.FigurePlan plan) throws IOException {
        TableSource vheaSrc = tables.get("vhea");
        TableSource vmtxSrc = tables.get("vmtx");
        if (vheaSrc == null || vmtxSrc == null || vheaSrc.length() < 36) return;

        byte[] vhea = vheaSrc.readSlice(0, (int) vheaSrc.length());
        int numLong = new BinaryReader(vhea, 34).u16();
        byte[] vmtxBytes = vmtxSrc.readAll(Math.max(1024, origNumGlyphs * 4 + 64));
        BinaryReader r = new BinaryReader(vmtxBytes);
        int[] heights = new int[origNumGlyphs + plan.sources().length];
        int[] tsbs = new int[origNumGlyphs + plan.sources().length];
        int last = 0;
        for (int gid = 0; gid < origNumGlyphs; gid++) {
            if (gid < numLong && r.remaining() >= 4) {
                last = r.u16();
                tsbs[gid] = r.i16();
            } else {
                tsbs[gid] = r.remaining() >= 2 ? r.i16() : 0;
            }
            heights[gid] = last;
        }
        for (int i = 0; i < plan.sources().length; i++) {
            int srcGid = plan.sources()[i];
            heights[origNumGlyphs + i] = srcGid < origNumGlyphs ? heights[srcGid] : last;
            tsbs[origNumGlyphs + i] = srcGid < origNumGlyphs ? tsbs[srcGid] : 0;
        }
        BinaryWriter w = new BinaryWriter(heights.length * 4);
        for (int i = 0; i < heights.length; i++) {
            w.u16(heights[i]).i16(tsbs[i]);
        }
        tables.put("vmtx", new TableSource.MemoryBytes(w.toBytes()));
        putU16(vhea, 34, heights.length);
        tables.put("vhea", new TableSource.MemoryBytes(vhea));
    }

    private static Deformation fallbackDeformation(SourceFont source, DrawnFace face) {
        double weightDelta = (face.shape().stem() - source.shape().stem()) / 2.0;
        double slant = (face.italic() && !source.italic()) ? -face.italicAngle() : 0.0;
        return Deformation.IDENTITY.withWeight(weightDelta).withSlant(slant);
    }

    private static void fitToHintInPlace(CompactGlyph g, int hintAdvance, double hintCenter) {
        if (g.pointCount == 0) {
            g.advance = hintAdvance;
            return;
        }
        float xMin = Float.POSITIVE_INFINITY;
        float xMax = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < g.pointCount; i++) {
            if (g.xs[i] < xMin) xMin = g.xs[i];
            if (g.xs[i] > xMax) xMax = g.xs[i];
        }
        int shift = (int) Math.round(hintCenter - (xMin + xMax) / 2.0);
        for (int i = 0; i < g.pointCount; i++) g.xs[i] += shift;
        g.advance = hintAdvance;
        g.lsb += shift;
    }

    private static void instantiateOne(
            CompactGlyph base, CompiledModel model, int[][] dx, int[][] dy, int[] dAdv,
            double[] coords, CompactGlyph out) {
        out.copyFrom(base);
        int n = base.pointCount;
        double adv = base.advance;
        for (int m = 0; m < model.masterCount; m++) {
            double s = model.regionScalar(m, coords);
            if (s == 0.0) continue;
            int[] mdx = dx[m];
            int[] mdy = dy[m];
            for (int i = 0; i < n; i++) {
                out.xs[i] = (float) (out.xs[i] + mdx[i] * s);
                out.ys[i] = (float) (out.ys[i] + mdy[i] * s);
            }
            adv += dAdv[m] * s;
        }
        out.advance = (int) Math.max(0, Math.round(adv));
        if (n > 0) {
            float xMin = Float.POSITIVE_INFINITY;
            for (int i = 0; i < n; i++) if (out.xs[i] < xMin) xMin = out.xs[i];
            out.lsb = Math.round(xMin);
        }
    }

    private static double[][] locationsOf(List<DrawnSlot> slots) {
        double[][] locs = new double[slots.size()][];
        for (int i = 0; i < slots.size(); i++) locs[i] = slots.get(i).location();
        return locs;
    }

    private static String locKey(double[] loc) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < loc.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(loc[i]);
        }
        return sb.toString();
    }

    private static boolean isZero(double[] loc) {
        for (double v : loc) if (v != 0.0) return false;
        return true;
    }

    private static int[][] allocDeltaRows(int rows, int cols) {
        int[][] arr = new int[rows][];
        for (int i = 0; i < rows; i++) arr[i] = new int[cols];
        return arr;
    }

    private static void ensureDeltaRows(int[][] dx, int[][] dy, int pointCount) {
        for (int i = 0; i < dx.length; i++) {
            if (dx[i].length < pointCount) {
                int cap = dx[i].length;
                while (cap < pointCount) cap *= 2;
                dx[i] = new int[cap];
                dy[i] = new int[cap];
            }
        }
    }

    private static void patchOs2AndMacStyle(
            Map<String, TableSource> tables,
            TableSource os2Source,
            byte[] head,
            Double weight,
            Double width,
            boolean italic,
            boolean bold) throws IOException {
        if (os2Source != null) {
            byte[] os2 = os2Source.readAll(64 * 1024);
            if (weight != null && os2.length >= 6) {
                putU16(os2, 4, (int) Math.round(Math.min(1000, Math.max(1, weight))));
            }
            if (width != null && os2.length >= 8) {
                putU16(os2, 6, widthClass(width));
            }
            if (os2.length >= 64) {
                int ITALIC = 0x0001;
                int BOLD = 0x0020;
                int REGULAR = 0x0040;
                int fsSelection = new BinaryReader(os2, 62).u16() & ~(ITALIC | BOLD | REGULAR);
                if (italic) fsSelection |= ITALIC;
                if (bold) fsSelection |= BOLD;
                if (!italic && !bold) fsSelection |= REGULAR;
                putU16(os2, 62, fsSelection);
            }
            tables.put("OS/2", new TableSource.MemoryBytes(os2));
        }

        int macStyle = new BinaryReader(head, 44).u16() & ~0x0003;
        if (bold) macStyle |= 0x0001;
        if (italic) macStyle |= 0x0002;
        putU16(head, 44, macStyle);
    }

    private static int widthClass(double wdth) {
        WidthEntry best = WIDTH_TABLE.get(4);
        for (WidthEntry entry : WIDTH_TABLE) {
            if (Math.abs(entry.wdth() - wdth) < Math.abs(best.wdth() - wdth)) best = entry;
        }
        return best.os2Class();
    }

    private static List<FvarStatBuilder.AxisValueEntry> buildStatValues(
            List<AxisModels.AxisDef> axes, NameBuilder names) {
        List<FvarStatBuilder.AxisValueEntry> out = new ArrayList<>();
        for (int axisIndex = 0; axisIndex < axes.size(); axisIndex++) {
            AxisModels.AxisDef axis = axes.get(axisIndex);
            switch (axis.tag()) {
                case "wght" -> {
                    for (int w = 100; w <= 900; w += 100) {
                        if (w < axis.min() || w > axis.max()) continue;
                        out.add(new FvarStatBuilder.AxisValueEntry(
                                axisIndex, w, names.add(AxisModels.weightName(w)), w == 400));
                    }
                }
                case "wdth" -> {
                    for (WidthEntry entry : WIDTH_TABLE) {
                        if (entry.wdth() < axis.min() || entry.wdth() > axis.max()) continue;
                        out.add(new FvarStatBuilder.AxisValueEntry(
                                axisIndex, entry.wdth(), names.add(entry.label()), entry.wdth() == 100));
                    }
                }
                case "ital" -> {
                    if (axis.min() <= 0) {
                        out.add(new FvarStatBuilder.AxisValueEntry(axisIndex, 0, names.add("Roman"), true));
                    }
                    if (axis.max() >= 1) {
                        out.add(new FvarStatBuilder.AxisValueEntry(axisIndex, 1, names.add("Italic"), false));
                    }
                }
                case "slnt" -> {
                    if (axis.min() <= 0 && axis.max() >= 0) {
                        out.add(new FvarStatBuilder.AxisValueEntry(axisIndex, 0, names.add("Roman"), true));
                    }
                    if (axis.min() < 0) {
                        out.add(new FvarStatBuilder.AxisValueEntry(axisIndex, axis.min(), names.add("Slanted"), false));
                    }
                }
                default -> {}
            }
        }
        return out;
    }

    private static AxisModels.AxisDef findAxis(List<AxisModels.AxisDef> axes, String tag) {
        for (AxisModels.AxisDef a : axes) {
            if (a.tag().equals(tag)) return a;
        }
        return null;
    }

    private static int clampI16(double v) {
        return (int) Math.max(-32768, Math.min(32767, Math.round(v)));
    }

    private static void putU16(byte[] arr, int offset, int v) {
        arr[offset] = (byte) ((v >>> 8) & 0xFF);
        arr[offset + 1] = (byte) (v & 0xFF);
    }

    private static void putI16(byte[] arr, int offset, int v) {
        putU16(arr, offset, v);
    }
}
