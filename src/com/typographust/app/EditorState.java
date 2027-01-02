package com.typographust.app;

import com.typographust.font.DrawnFace;
import com.typographust.font.FaceRole;
import com.typographust.font.FamilyAssembler;
import com.typographust.font.FontBuilder;
import com.typographust.font.SourceFace;
import com.typographust.font.SourceFont;
import com.typographust.font.StaticZipWriter;
import com.typographust.font.container.FontContainerReader;
import com.typographust.font.container.RawFace;
import com.typographust.font.io.TempStore;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.synthesis.Deformation;
import com.typographust.font.synthesis.FigurePlanner;
import com.typographust.font.synthesis.StemMeasurer;
import com.typographust.font.table.VariableFontReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;

/**
 * Central application state and session lifecycle manager (Swing equivalent of {@code lib/store.ts}).
 * Supports multi-file family uploads, drawn masters, corner masters, default/toggle/remove actions,
 * and constant-heap background variable-font builds.
 */
public final class EditorState implements AutoCloseable {
    private final TempStore tempStore;
    private final BuildScheduler scheduler;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private final List<SourceFace> faces = new ArrayList<>();
    private String defaultFaceId;
    private final Set<String> excludedFaceIds = new LinkedHashSet<>();

    private SourceFont baseSource;
    private SourceFont source;
    private EditorSnapshot.WeightAnchorMode weightAnchorMode = EditorSnapshot.WeightAnchorMode.AUTO;
    private int manualWeight = 400;
    private EditorSnapshot.WeightOverrideMode weightOverrideMode = EditorSnapshot.WeightOverrideMode.BAKE;
    private Deformation baseDeformation = Deformation.IDENTITY;
    private FigurePlanner.FigureOptions figures = FigurePlanner.FigureOptions.DEFAULT;
    private FigurePlanner.FigureInfo figureInfo;

    private boolean loading;
    private String loadError;

    private String familyName = "";
    private String outputFileName = "";
    private List<AxisModels.AxisDef> axes = List.of();
    private List<AxisModels.CornerMaster> corners = List.of();
    private List<AxisModels.NamedInstance> instances = List.of();
    private String selectedAxisId;
    private Map<String, Double> coords = new LinkedHashMap<>();
    private EditorSnapshot.PreviewSettings preview = EditorSnapshot.PreviewSettings.defaults();

    private VariableFontReader previewReader;
    private Path previewFile;
    private long previewSizeBytes;
    private int masterCount;
    private List<String> buildWarnings = List.of();
    private boolean building;
    private boolean exportingStatics;
    private String exportProgress = "";
    private String buildError;
    private List<String> issues = List.of();
    private long activeTicket = -1;

    public EditorState() throws IOException {
        this.tempStore = new TempStore("typographust4j-ui-");
        this.scheduler = new BuildScheduler(tempStore);
    }

    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    public EditorSnapshot snapshot() {
        return new EditorSnapshot(
                source,
                List.copyOf(faces),
                weightAnchorMode,
                manualWeight,
                weightOverrideMode,
                figures,
                figureInfo,
                loading,
                loadError,
                familyName,
                outputFileName,
                List.copyOf(axes),
                List.copyOf(corners),
                List.copyOf(instances),
                selectedAxisId,
                Map.copyOf(coords),
                preview,
                previewReader,
                previewFile,
                previewSizeBytes,
                masterCount,
                List.copyOf(buildWarnings),
                building,
                exportingStatics,
                exportProgress,
                buildError,
                List.copyOf(issues));
    }

    /** Loads one or more font files off the EDT and adds them into the active family. */
    public void loadFiles(List<Path> files) {
        if (files == null || files.isEmpty()) return;
        loading = true;
        loadError = null;
        notifyListeners();

        Thread.ofVirtual().name("typographust4j-loader").start(() -> {
            List<SourceFace> added = new ArrayList<>();
            List<String> failed = new ArrayList<>();
            for (Path file : files) {
                try {
                    List<RawFace> raws = FontContainerReader.open(file, tempStore);
                    for (RawFace raw : raws) {
                        added.add(SourceFace.read(raw, file));
                    }
                } catch (Exception e) {
                    failed.add(file.getFileName() + ": "
                            + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
                }
            }
            String err = failed.isEmpty() ? null : String.join("\n", failed);
            if (added.isEmpty()) {
                SwingUtilities.invokeLater(() -> {
                    loading = false;
                    loadError = err;
                    notifyListeners();
                });
                return;
            }

            SwingUtilities.invokeLater(() -> {
                try {
                    faces.addAll(added);
                    reassemble();
                    loading = false;
                    loadError = err;
                    buildError = null;
                    notifyListeners();
                    rebuild();
                } catch (Exception e) {
                    loading = false;
                    loadError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    notifyListeners();
                }
            });
        });
    }

    public void setDefaultFace(String id) {
        if (id == null || faces.stream().noneMatch(f -> f.id.equals(id))) return;
        defaultFaceId = id;
        excludedFaceIds.remove(id);
        try {
            reassemble();
            notifyListeners();
            rebuild();
        } catch (IOException e) {
            loadError = e.getMessage();
            notifyListeners();
        }
    }

    public void toggleFace(String id) {
        if (id == null || id.equals(defaultFaceId)) return;
        if (!excludedFaceIds.remove(id)) excludedFaceIds.add(id);
        try {
            reassemble();
            notifyListeners();
            rebuild();
        } catch (IOException e) {
            loadError = e.getMessage();
            notifyListeners();
        }
    }

    public void removeFace(String id) {
        SourceFace removed = null;
        for (int i = 0; i < faces.size(); i++) {
            if (faces.get(i).id.equals(id)) {
                removed = faces.remove(i);
                break;
            }
        }
        if (removed != null) removed.close();
        if (faces.isEmpty()) {
            reset();
            return;
        }
        excludedFaceIds.remove(id);
        if (id.equals(defaultFaceId)) defaultFaceId = null;
        try {
            reassemble();
            notifyListeners();
            rebuild();
        } catch (IOException e) {
            loadError = e.getMessage();
            notifyListeners();
        }
    }

    /** Re-assembles the family preserving user edits whenever drawn signature stays unchanged. */
    private void reassemble() throws IOException {
        SourceFont prev = baseSource;
        SourceFont assembled = FamilyAssembler.assembleFamily(
                faces, new FamilyAssembler.FamilyChoice(defaultFaceId, excludedFaceIds));

        String nextDefaultId = assembled.roles().stream()
                .filter(r -> r instanceof FaceRole.Default)
                .map(FaceRole::id)
                .findFirst()
                .orElse(null);

        boolean sameSig = prev != null && drawnSignature(prev).equals(drawnSignature(assembled));
        List<AxisModels.AxisDef> nextAxes;
        List<AxisModels.CornerMaster> nextCorners;

        if (sameSig) {
            nextAxes = axes;
            nextCorners = corners;
        } else {
            List<AxisModels.AxisDef> familyAxes;
            if (!assembled.drawn().isEmpty()) {
                List<AxisModels.DrawnStyle> styles = assembled.drawn().stream()
                        .map(d -> new AxisModels.DrawnStyle(d.id(), d.weight(), d.italic(), d.italicAngle(), d.shape()))
                        .toList();
                AxisModels.FamilyAxes fa = AxisModels.makeFamilyAxes(assembled.shape(), styles, assembled.italic());
                familyAxes = fa.axes();
                nextCorners = fa.corners();
            } else {
                familyAxes = assembled.italic()
                        ? List.of(AxisModels.makeAxis("wght", assembled.shape()))
                        : List.of(
                                AxisModels.makeAxis("wght", assembled.shape()),
                                AxisModels.makeAxis("ital", assembled.shape()));
                nextCorners = List.of();
            }
            List<AxisModels.AxisDef> kept = axes.stream()
                    .filter(a -> !"wght".equals(a.tag()) && !"ital".equals(a.tag())
                            && a.stops().stream().noneMatch(s -> s.faceId() != null))
                    .toList();
            nextAxes = new ArrayList<>(familyAxes);
            nextAxes.addAll(kept);
        }

        boolean sameTags = !instances.isEmpty() && tagSet(axes).equals(tagSet(nextAxes));
        List<AxisModels.NamedInstance> nextInstances;
        if (sameTags) {
            nextInstances = instances.stream()
                    .map(i -> new AxisModels.NamedInstance(i.id(), i.name(), clampCoords(nextAxes, i.coords())))
                    .toList();
        } else {
            nextInstances = AxisModels.defaultInstances(nextAxes, assembled.italic());
        }

        boolean sameFamily = prev != null
                && prev.familyName().equals(assembled.familyName())
                && prev.metrics().unitsPerEm() == assembled.metrics().unitsPerEm();

        baseSource = assembled;
        source = assembled;
        figureInfo = FigurePlanner.analyze(assembled);
        if (!sameFamily) {
            weightAnchorMode = EditorSnapshot.WeightAnchorMode.AUTO;
            manualWeight = (int) Math.round(assembled.shape().weight());
            weightOverrideMode = EditorSnapshot.WeightOverrideMode.BAKE;
            baseDeformation = Deformation.IDENTITY;
            familyName = assembled.familyName() + " VF";
            outputFileName = EditorSnapshot.deriveOutputFileName(assembled.fileName());
            figures = FigurePlanner.FigureOptions.DEFAULT;
        }
        defaultFaceId = nextDefaultId;
        axes = new ArrayList<>(nextAxes);
        corners = new ArrayList<>(nextCorners);
        instances = new ArrayList<>(nextInstances);
        if (axes.stream().noneMatch(a -> a.id().equals(selectedAxisId))) {
            selectedAxisId = axes.isEmpty() ? null : axes.getFirst().id();
        }
        coords = clampCoords(axes, sameTags ? coords : Map.of());
        issues = AxisModels.validateAxes(axes);
    }

    public void reset() {
        scheduler.cancelAll();
        activeTicket = -1;
        closeActivePreview();
        for (SourceFace f : faces) f.close();
        faces.clear();
        defaultFaceId = null;
        excludedFaceIds.clear();
        baseSource = null;
        source = null;
        weightAnchorMode = EditorSnapshot.WeightAnchorMode.AUTO;
        manualWeight = 400;
        weightOverrideMode = EditorSnapshot.WeightOverrideMode.BAKE;
        baseDeformation = Deformation.IDENTITY;
        figures = FigurePlanner.FigureOptions.DEFAULT;
        figureInfo = null;
        familyName = "";
        outputFileName = "";
        axes = List.of();
        corners = List.of();
        instances = List.of();
        selectedAxisId = null;
        coords = new LinkedHashMap<>();
        buildWarnings = List.of();
        building = false;
        exportingStatics = false;
        exportProgress = "";
        buildError = null;
        loadError = null;
        issues = List.of();
        notifyListeners();
    }

    /** Switches default weight anchoring between Auto (script-aware), Declared (OS/2), or Manual override. */
    public void setWeightAnchor(EditorSnapshot.WeightAnchorMode mode, int newManualWeight) {
        setWeightAnchor(mode, newManualWeight, this.weightOverrideMode);
    }

    /** Switches default weight anchoring and manual override mode (Re-anchor def vs Bake into base glyf). */
    public void setWeightAnchor(
            EditorSnapshot.WeightAnchorMode mode,
            int newManualWeight,
            EditorSnapshot.WeightOverrideMode newOverrideMode) {
        if (baseSource == null) return;
        this.weightAnchorMode = mode;
        this.manualWeight = Math.clamp(newManualWeight, 100, 900);
        this.weightOverrideMode = newOverrideMode != null
                ? newOverrideMode
                : EditorSnapshot.WeightOverrideMode.BAKE;

        if (mode == EditorSnapshot.WeightAnchorMode.MANUAL
                && this.weightOverrideMode == EditorSnapshot.WeightOverrideMode.BAKE
                && baseSource.drawn().isEmpty()) {
            double declaredW = Math.min(900, Math.max(100, baseSource.declaredWeight()));
            AxisModels.FontShape manualShape = baseSource.shape().withWeight(this.manualWeight);
            double baseOffset = (StemMeasurer.stemAt(
                    declaredW, manualShape.weight(), manualShape.stem(),
                    manualShape.weightRatio(), manualShape.lightWeightRatio())
                    - manualShape.stem()) / 2.0;
            this.baseDeformation = Math.abs(baseOffset) < 1e-6
                    ? Deformation.IDENTITY
                    : Deformation.IDENTITY.withWeight(baseOffset).withYWeightRatio(manualShape.yWeightRatio());
            this.source = baseSource.withEffectiveWeight(declaredW, false);
        } else {
            this.baseDeformation = Deformation.IDENTITY;
            double effectiveWeight = switch (mode) {
                case AUTO -> baseSource.shape().weight();
                case DECLARED -> baseSource.declaredWeight();
                case MANUAL -> this.manualWeight;
            };
            boolean mismatchFlag = (mode == EditorSnapshot.WeightAnchorMode.AUTO) && baseSource.weightMismatch();
            this.source = baseSource.withEffectiveWeight(effectiveWeight, mismatchFlag);
        }

        recalibrateWeightAxis();
        notifyListeners();
        rebuild();
    }

    /**
     * Reverts weight anchoring back to the font's initial automatic measurement and rebuilds {@code wght}.
     */
    public void resetWeightAnchor() {
        if (baseSource == null) return;
        this.weightAnchorMode = EditorSnapshot.WeightAnchorMode.AUTO;
        this.manualWeight = (int) Math.round(baseSource.shape().weight());
        this.baseDeformation = Deformation.IDENTITY;
        this.source = baseSource;

        recalibrateWeightAxis();
        notifyListeners();
        rebuild();
    }

    private void recalibrateWeightAxis() {
        boolean bakeActive = weightAnchorMode == EditorSnapshot.WeightAnchorMode.MANUAL
                && weightOverrideMode == EditorSnapshot.WeightOverrideMode.BAKE
                && baseSource != null
                && baseSource.drawn().isEmpty();

        List<AxisModels.AxisDef> next = new ArrayList<>(axes.size());
        boolean hadWght = false;
        for (AxisModels.AxisDef a : axes) {
            if ("wght".equals(a.tag()) && a.stops().stream().noneMatch(s -> s.faceId() != null)) {
                AxisModels.AxisDef rebuilt;
                if (bakeActive) {
                    AxisModels.FontShape manualShape = baseSource.shape().withWeight(manualWeight);
                    AxisModels.AxisDef fromManual = AxisModels.makeAxis("wght", manualShape);
                    double declaredDef = Math.min(900, Math.max(100, baseSource.declaredWeight()));
                    List<AxisModels.AxisStop> stops = new ArrayList<>();
                    // Keep compact anchor stops relative to manualWeight (no extra stop at manualWeight,
                    // avoiding an additional gvar master and keeping output file size unchanged).
                    for (AxisModels.AxisStop s : fromManual.stops()) {
                        if (Math.abs(s.at() - declaredDef) > 1e-6) {
                            stops.add(s);
                        }
                    }
                    stops.sort(Comparator.comparingDouble(AxisModels.AxisStop::at));
                    rebuilt = new AxisModels.AxisDef(
                            a.id(), a.tag(), a.name(), 100, declaredDef, 900, a.hidden(), stops);
                } else {
                    AxisModels.AxisDef r = AxisModels.makeAxis("wght", source.shape());
                    rebuilt = new AxisModels.AxisDef(
                            a.id(), a.tag(), a.name(), r.min(), r.def(), r.max(), a.hidden(), r.stops());
                }
                next.add(rebuilt);
                hadWght = true;
            } else {
                next.add(a);
            }
        }
        if (hadWght) {
            axes = next;
            coords = clampCoords(axes, coords);
            issues = AxisModels.validateAxes(axes);
        }
    }

    public void setFamilyName(String name) {
        familyName = name != null ? name : "";
        notifyListeners();
        rebuild();
    }

    /** Updates the output base file name (used for VF .ttf and as prefix for static .ttf entries inside .zip). */
    public void setOutputFileName(String name) {
        outputFileName = EditorSnapshot.sanitizeFileStem(name);
        notifyListeners();
    }

    // --- Axis CRUD -------------------------------------------------------------------------

    public void selectAxis(String id) {
        selectedAxisId = id;
        notifyListeners();
    }

    public void addAxis(String tag) {
        if (source == null || tag == null) return;
        if (axes.stream().anyMatch(a -> a.tag().equals(tag))) return;
        AxisModels.AxisDef axis;
        if (("wght".equals(tag) || "ital".equals(tag)) && !source.drawn().isEmpty()) {
            List<AxisModels.DrawnStyle> styles = source.drawn().stream()
                    .map(d -> new AxisModels.DrawnStyle(d.id(), d.weight(), d.italic(), d.italicAngle(), d.shape()))
                    .toList();
            AxisModels.FamilyAxes fa = AxisModels.makeFamilyAxes(source.shape(), styles, source.italic());
            corners = new ArrayList<>(fa.corners());
            axis = fa.axes().stream().filter(a -> a.tag().equals(tag)).findFirst()
                    .orElseGet(() -> AxisModels.makeAxis(tag, source.shape()));
        } else {
            axis = AxisModels.makeAxis(tag, source.shape());
        }
        List<AxisModels.AxisDef> next = new ArrayList<>(axes);
        next.add(axis);
        axes = next;
        selectedAxisId = axis.id();
        coords = clampCoords(axes, coords);
        issues = AxisModels.validateAxes(axes);
        notifyListeners();
        rebuild();
    }

    public void removeAxis(String id) {
        List<AxisModels.AxisDef> next = axes.stream().filter(a -> !a.id().equals(id)).toList();
        axes = new ArrayList<>(next);
        coords = clampCoords(axes, coords);
        if (id.equals(selectedAxisId)) {
            selectedAxisId = axes.isEmpty() ? null : axes.getFirst().id();
        }
        issues = AxisModels.validateAxes(axes);
        notifyListeners();
        rebuild();
    }

    public void updateAxis(
            String id, String name, String tag, Double min, Double def, Double max, Boolean hidden) {
        AxisModels.AxisDef before = null;
        List<AxisModels.AxisDef> next = new ArrayList<>(axes.size());
        for (AxisModels.AxisDef a : axes) {
            if (!a.id().equals(id)) {
                next.add(a);
                continue;
            }
            before = a;
            next.add(new AxisModels.AxisDef(
                    a.id(),
                    tag != null ? tag : a.tag(),
                    name != null ? name : a.name(),
                    min != null ? min : a.min(),
                    def != null ? def : a.def(),
                    max != null ? max : a.max(),
                    hidden != null ? hidden : a.hidden(),
                    a.stops()));
        }
        if (before == null) return;
        axes = next;

        if (tag != null && !tag.equals(before.tag())) {
            String oldTag = before.tag();
            coords = retagMap(coords, oldTag, tag);
            corners = corners.stream()
                    .map(c -> new AxisModels.CornerMaster(c.id(), c.faceId(), retagMap(c.coords(), oldTag, tag)))
                    .toList();
            instances = instances.stream()
                    .map(i -> new AxisModels.NamedInstance(i.id(), i.name(), retagMap(i.coords(), oldTag, tag)))
                    .toList();
        }
        coords = clampCoords(axes, coords);
        issues = AxisModels.validateAxes(axes);
        notifyListeners();
        rebuild();
    }

    // --- Stop CRUD -------------------------------------------------------------------------

    public String addStop(String axisId, double at) {
        AxisModels.AxisDef axis = findAxis(axisId);
        if (axis == null) return null;
        double rounded = Math.round(at * 10000.0) / 10000.0;
        if (rounded == axis.def() || axis.stops().stream().anyMatch(s -> s.at() == rounded)) {
            return null;
        }
        Deformation interpolated = AxisModels.deformationAt(axis, rounded);
        AxisModels.AxisStop stop = AxisModels.makeStop(rounded, interpolated);
        List<AxisModels.AxisStop> stops = new ArrayList<>(axis.stops());
        stops.add(stop);
        stops.sort(Comparator.comparingDouble(AxisModels.AxisStop::at));
        replaceAxisStops(axisId, stops);
        issues = AxisModels.validateAxes(axes);
        notifyListeners();
        rebuild();
        return stop.id();
    }

    public void removeStop(String axisId, String stopId) {
        AxisModels.AxisDef axis = findAxis(axisId);
        if (axis == null) return;
        List<AxisModels.AxisStop> stops = axis.stops().stream().filter(s -> !s.id().equals(stopId)).toList();
        replaceAxisStops(axisId, stops);
        issues = AxisModels.validateAxes(axes);
        notifyListeners();
        rebuild();
    }

    /** Removes redundant synthetic intermediate stops on an axis to reduce gvar size. */
    public void pruneAxisStops(String axisId) {
        AxisModels.AxisDef axis = findAxis(axisId);
        if (axis == null) return;
        AxisModels.AxisDef pruned = AxisModels.pruneIntermediateStops(axis);
        if (pruned.stops().size() == axis.stops().size()) return;
        replaceAxisStops(axisId, pruned.stops());
        issues = AxisModels.validateAxes(axes);
        notifyListeners();
        rebuild();
    }

    public void updateStopPosition(String axisId, String stopId, double newAt) {
        AxisModels.AxisDef axis = findAxis(axisId);
        if (axis == null) return;
        List<AxisModels.AxisStop> stops = new ArrayList<>(axis.stops().size());
        for (AxisModels.AxisStop s : axis.stops()) {
            stops.add(s.id().equals(stopId)
                    ? new AxisModels.AxisStop(s.id(), newAt, s.deformation(), s.faceId())
                    : s);
        }
        stops.sort(Comparator.comparingDouble(AxisModels.AxisStop::at));
        replaceAxisStops(axisId, stops);
        coords.put(axis.tag(), AxisModels.clampAxis(axis, newAt));
        issues = AxisModels.validateAxes(axes);
        notifyListeners();
        rebuild();
    }

    public void updateStopDeformation(String axisId, String stopId, Deformation newDeformation) {
        AxisModels.AxisDef axis = findAxis(axisId);
        if (axis == null) return;
        List<AxisModels.AxisStop> stops = new ArrayList<>(axis.stops().size());
        double stopAt = axis.def();
        for (AxisModels.AxisStop s : axis.stops()) {
            if (s.id().equals(stopId)) {
                stopAt = s.at();
                stops.add(new AxisModels.AxisStop(s.id(), s.at(), newDeformation, s.faceId()));
            } else {
                stops.add(s);
            }
        }
        replaceAxisStops(axisId, stops);
        coords.put(axis.tag(), AxisModels.clampAxis(axis, stopAt));
        notifyListeners();
        rebuild();
    }

    // --- Named Instance CRUD ---------------------------------------------------------------

    public void captureInstance() {
        Set<String> taken = new HashSet<>();
        for (AxisModels.NamedInstance i : instances) taken.add(i.name().trim());
        int n = instances.size() + 1;
        for (int k = 1; k <= instances.size() + 1; k++) {
            if (!taken.contains("Instance " + k)) {
                n = k;
                break;
            }
        }
        Map<String, Double> snapCoords = new LinkedHashMap<>();
        for (AxisModels.AxisDef a : axes) {
            snapCoords.put(a.tag(), coords.getOrDefault(a.tag(), a.def()));
        }
        List<AxisModels.NamedInstance> next = new ArrayList<>(instances);
        next.add(new AxisModels.NamedInstance(AxisModels.newId("inst"), "Instance " + n, snapCoords));
        instances = next;
        notifyListeners();
        rebuild();
    }

    public void removeInstance(String id) {
        instances = new ArrayList<>(instances.stream().filter(i -> !i.id().equals(id)).toList());
        notifyListeners();
        rebuild();
    }

    public void renameInstance(String id, String newName) {
        instances = new ArrayList<>(instances.stream()
                .map(i -> i.id().equals(id) ? new AxisModels.NamedInstance(i.id(), newName, i.coords()) : i)
                .toList());
        notifyListeners();
        rebuild();
    }

    public void regenerateInstances() {
        if (source == null) return;
        instances = new ArrayList<>(AxisModels.defaultInstances(axes, source.italic()));
        notifyListeners();
        rebuild();
    }

    public void applyInstance(String id) {
        for (AxisModels.NamedInstance i : instances) {
            if (i.id().equals(id)) {
                coords = clampCoords(axes, i.coords());
                notifyListeners();
                return;
            }
        }
    }

    public void setCoord(String tag, double value) {
        coords.put(tag, value);
        notifyListeners();
    }

    public void setPreview(EditorSnapshot.PreviewSettings next) {
        preview = next;
        notifyListeners();
    }

    public void setFigures(FigurePlanner.FigureOptions next) {
        this.figures = next != null ? next : FigurePlanner.FigureOptions.DEFAULT;
        notifyListeners();
        rebuild();
    }

    public void exportStaticsZip(Path destinationZip, java.util.function.Consumer<Integer> onComplete,
            java.util.function.Consumer<String> onError) {
        if (source == null || previewFile == null || exportingStatics || instances.isEmpty() || !issues.isEmpty()) {
            return;
        }
        Path vfSnapshotPath = previewFile;
        SourceFont srcSnapshot = source;
        String filePrefixSnapshot = EditorSnapshot.sanitizeFileStem(outputFileName);
        FontBuilder.BuildOptions optsSnapshot = new FontBuilder.BuildOptions(
                familyName, List.copyOf(axes), List.copyOf(instances), List.copyOf(corners), figures, baseDeformation);

        exportingStatics = true;
        exportProgress = "Preparing…";
        buildError = null;
        notifyListeners();

        Thread.ofVirtual().name("typographust4j-static-export").start(() -> {
            try {
                int exportedCount;
                // Copy previewFile immediately so a concurrent preview rebuild cannot delete it mid-export
                Path stableCopy = tempStore.newTempFile("static-src", ".ttf");
                try {
                    Files.copy(vfSnapshotPath, stableCopy, StandardCopyOption.REPLACE_EXISTING);
                    exportedCount = StaticZipWriter.exportFromVariableFont(
                            stableCopy, srcSnapshot, optsSnapshot, filePrefixSnapshot, destinationZip, tempStore,
                            () -> false,
                            prog -> SwingUtilities.invokeLater(() -> {
                                exportProgress = prog.current() + "/" + prog.total() + " · " + prog.styleName();
                                notifyListeners();
                            }));
                } finally {
                    tempStore.deleteTemp(stableCopy);
                }
                int finalCount = exportedCount;
                SwingUtilities.invokeLater(() -> {
                    exportingStatics = false;
                    exportProgress = "";
                    notifyListeners();
                    if (onComplete != null) onComplete.accept(finalCount);
                });
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                SwingUtilities.invokeLater(() -> {
                    exportingStatics = false;
                    exportProgress = "";
                    buildError = "Static export failed: " + msg;
                    notifyListeners();
                    if (onError != null) onError.accept(msg);
                });
            }
        });
    }

    public void exportStaticsZip(Path destinationZip) {
        exportStaticsZip(destinationZip, null, null);
    }

    public void exportVariableFont(Path destination) throws IOException {
        if (previewFile == null || !Files.exists(previewFile)) {
            throw new IOException("No built font is available to export yet.");
        }
        Files.copy(previewFile, destination, StandardCopyOption.REPLACE_EXISTING);
    }

    public void rebuild() {
        if (source == null) return;
        List<String> nextIssues = AxisModels.validateAxes(axes);
        issues = nextIssues;
        if (!nextIssues.isEmpty()) {
            scheduler.cancelAll();
            building = false;
            notifyListeners();
            return;
        }

        building = true;
        buildError = null;
        FontBuilder.BuildOptions opts = new FontBuilder.BuildOptions(
                familyName, List.copyOf(axes), List.copyOf(instances), List.copyOf(corners), figures, baseDeformation);
        activeTicket = scheduler.scheduleBuild(source, opts, this::onBuildOutcome);
        notifyListeners();
    }

    private void onBuildOutcome(BuildScheduler.BuildOutcome outcome) {
        if (outcome.ticket() != activeTicket) {
            if (outcome instanceof BuildScheduler.BuildOutcome.Built b) {
                tempStore.deleteTemp(b.result().outputFile());
            }
            return;
        }
        switch (outcome) {
            case BuildScheduler.BuildOutcome.Built b -> {
                Path newFile = b.result().outputFile();
                VariableFontReader newReader;
                try {
                    newReader = new VariableFontReader(newFile, tempStore);
                } catch (IOException e) {
                    tempStore.deleteTemp(newFile);
                    building = false;
                    buildError = "Failed to open generated preview font: " + e.getMessage();
                    notifyListeners();
                    return;
                }
                VariableFontReader oldReader = previewReader;
                previewReader = newReader;
                previewFile = newFile;
                previewSizeBytes = b.result().fileSize();
                masterCount = b.result().masterCount();
                buildWarnings = b.result().warnings();
                if (source != null && b.result().drawnMatchCounts() != null) {
                    source = source.withDrawnCounts(b.result().drawnMatchCounts());
                }
                building = false;
                buildError = null;
                notifyListeners();
                if (oldReader != null) oldReader.close();
            }
            case BuildScheduler.BuildOutcome.Failed f -> {
                building = false;
                buildError = f.message();
                notifyListeners();
            }
        }
    }

    private static String drawnSignature(SourceFont s) {
        String defId = s.roles().stream()
                .filter(r -> r instanceof FaceRole.Default)
                .map(FaceRole::id)
                .findFirst().orElse("");
        String drawn = s.drawn().stream()
                .map(d -> d.id() + ":" + d.weight() + ":" + d.italic())
                .sorted()
                .collect(Collectors.joining("|"));
        return defId + "|" + s.italic() + "|" + drawn;
    }

    private static String tagSet(List<AxisModels.AxisDef> list) {
        return list.stream().map(AxisModels.AxisDef::tag).sorted().collect(Collectors.joining(","));
    }

    private AxisModels.AxisDef findAxis(String axisId) {
        for (AxisModels.AxisDef a : axes) {
            if (a.id().equals(axisId)) return a;
        }
        return null;
    }

    private void replaceAxisStops(String axisId, List<AxisModels.AxisStop> stops) {
        List<AxisModels.AxisDef> next = new ArrayList<>(axes.size());
        for (AxisModels.AxisDef a : axes) {
            next.add(a.id().equals(axisId)
                    ? new AxisModels.AxisDef(a.id(), a.tag(), a.name(), a.min(), a.def(), a.max(), a.hidden(), stops)
                    : a);
        }
        axes = next;
    }

    private static Map<String, Double> retagMap(Map<String, Double> src, String oldTag, String newTag) {
        if (!src.containsKey(oldTag)) return src;
        Map<String, Double> out = new LinkedHashMap<>();
        for (Map.Entry<String, Double> e : src.entrySet()) {
            out.put(e.getKey().equals(oldTag) ? newTag : e.getKey(), e.getValue());
        }
        return out;
    }

    private static Map<String, Double> clampCoords(List<AxisModels.AxisDef> axes, Map<String, Double> current) {
        Map<String, Double> next = new LinkedHashMap<>();
        for (AxisModels.AxisDef a : axes) {
            Double v = current.get(a.tag());
            next.put(a.tag(), v == null ? a.def() : AxisModels.clampAxis(a, v));
        }
        return next;
    }

    private void closeActivePreview() {
        if (previewReader != null) {
            previewReader.close();
            previewReader = null;
        }
        previewFile = null;
        previewSizeBytes = 0;
        masterCount = 0;
    }

    private void notifyListeners() {
        for (Runnable r : listeners) r.run();
    }

    @Override
    public void close() {
        scheduler.close();
        closeActivePreview();
        for (SourceFace f : faces) f.close();
        faces.clear();
        tempStore.close();
    }
}
