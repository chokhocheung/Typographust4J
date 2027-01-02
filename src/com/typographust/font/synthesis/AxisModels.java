package com.typographust.font.synthesis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Axis definitions, registered axis presets, strain checks, validation, normalization,
 * and default named-instance generation (ported from {@code lib/font/axes.ts}).
 */
public final class AxisModels {
    private static final AtomicLong ID_COUNTER = new AtomicLong();
    private static final Pattern TAG_RE = Pattern.compile("^[\\x20-\\x7E]{4}$");

    private AxisModels() {}

    public record FontShape(
            int upem,
            double weight,
            double stem,
            double minStroke,
            double weightRatio,
            double lightWeightRatio,
            double yWeightRatio
    ) {
        public FontShape(int upem, double weight, double stem) {
            this(upem, weight, stem, stem, StemMeasurer.WEIGHT_RATIO, StemMeasurer.WEIGHT_RATIO, 1.0);
        }

        public FontShape(int upem, double weight, double stem, double minStroke) {
            this(upem, weight, stem, minStroke, StemMeasurer.WEIGHT_RATIO, StemMeasurer.WEIGHT_RATIO, 1.0);
        }

        public FontShape(
                int upem, double weight, double stem, double minStroke, double weightRatio, double yWeightRatio) {
            this(upem, weight, stem, minStroke, weightRatio, weightRatio, yWeightRatio);
        }

        public FontShape withWeight(double newWeight) {
            return new FontShape(
                    upem, Math.min(1000, Math.max(1, newWeight)), stem, minStroke,
                    weightRatio, lightWeightRatio, yWeightRatio);
        }
    }

    public record AxisStop(String id, double at, Deformation deformation, String faceId) {
        public AxisStop(String id, double at, Deformation deformation) {
            this(id, at, deformation, null);
        }
    }

    public record CornerMaster(String id, String faceId, Map<String, Double> coords) {}

    public record AxisDef(
            String id,
            String tag,
            String name,
            double min,
            double def,
            double max,
            boolean hidden,
            List<AxisStop> stops
    ) {}

    public record NamedInstance(String id, String name, Map<String, Double> coords) {}

    public record RegisteredAxis(String tag, String name, double min, double def, double max) {}

    public static final List<RegisteredAxis> REGISTERED_AXES = List.of(
            new RegisteredAxis("wght", "Weight", 100, 400, 900),
            new RegisteredAxis("wdth", "Width", 75, 100, 125),
            new RegisteredAxis("slnt", "Slant", -12, 0, 0),
            new RegisteredAxis("ital", "Italic", 0, 0, 1),
            new RegisteredAxis("opsz", "Optical Size", 8, 14, 144),
            new RegisteredAxis("GRAD", "Grade", -200, 0, 150)
    );

    private record WeightEntry(int weight, String name) {}

    private static final List<WeightEntry> WEIGHT_NAMES = List.of(
            new WeightEntry(100, "Thin"),
            new WeightEntry(200, "ExtraLight"),
            new WeightEntry(300, "Light"),
            new WeightEntry(400, "Regular"),
            new WeightEntry(500, "Medium"),
            new WeightEntry(600, "SemiBold"),
            new WeightEntry(700, "Bold"),
            new WeightEntry(800, "ExtraBold"),
            new WeightEntry(900, "Black")
    );

    public static String newId(String prefix) {
        return prefix + "-" + ID_COUNTER.incrementAndGet();
    }

    public static AxisStop makeStop(double at, Deformation d) {
        return new AxisStop(newId("stop"), at, d, null);
    }

    public static AxisStop makeStop(double at, Deformation d, String faceId) {
        return new AxisStop(newId("stop"), at, d, faceId);
    }

    private static double weightOffset(double target, FontShape shape) {
        return (StemMeasurer.stemAt(
                target, shape.weight(), shape.stem(), shape.weightRatio(), shape.lightWeightRatio()) - shape.stem()) / 2.0;
    }

    /** Builds a sensible preset axis calibrated against {@code shape}. */
    public static AxisDef makeAxis(String tag, FontShape shape) {
        double s = shape.upem() / 1000.0;
        String id = newId("axis");
        double yRatio = shape.yWeightRatio();

        return switch (tag) {
            case "wght" -> {
                double def = Math.min(900, Math.max(100, shape.weight()));
                List<AxisStop> stops = new ArrayList<>();
                // Default to compact anchor stops (100, 700, 900) so gvar stays ~3x smaller;
                // users can insert intermediate stops anytime with '+'.
                for (int value : new int[]{100, 700, 900}) {
                    if (value == def) continue;
                    stops.add(makeStop(value, Deformation.IDENTITY
                            .withWeight(weightOffset(value, shape))
                            .withYWeightRatio(yRatio)));
                }
                yield new AxisDef(id, "wght", "Weight", 100, def, 900, false, stops);
            }
            case "wdth" -> new AxisDef(id, "wdth", "Width", 75, 100, 125, false, List.of(
                    makeStop(75, Deformation.IDENTITY.withWidthScale(0.75)),
                    makeStop(125, Deformation.IDENTITY.withWidthScale(1.25))
            ));
            case "slnt" -> new AxisDef(id, "slnt", "Slant", -12, 0, 0, false, List.of(
                    // OpenType slnt is counter-clockwise: negative leans right
                    makeStop(-12, Deformation.IDENTITY.withSlant(12))
            ));
            case "ital" -> new AxisDef(id, "ital", "Italic", 0, 0, 1, false, List.of(
                    makeStop(1, Deformation.IDENTITY
                            .withSlant(11)
                            .withWidthScale(0.97)
                            .withWeight(-shape.stem() * 0.04)
                            .withYWeightRatio(yRatio))
            ));
            case "opsz" -> new AxisDef(id, "opsz", "Optical Size", 8, 14, 144, false, List.of(
                    makeStop(8, Deformation.IDENTITY
                            .withWeight(shape.stem() * 0.09)
                            .withYWeightRatio(yRatio)
                            .withTracking(28 * s)
                            .withWidthScale(1.015)),
                    makeStop(144, Deformation.IDENTITY
                            .withWeight(-shape.stem() * 0.1)
                            .withYWeightRatio(yRatio)
                            .withTracking(-20 * s)
                            .withWidthScale(0.99))
            ));
            case "GRAD" -> new AxisDef(id, "GRAD", "Grade", -200, 0, 150, false, List.of(
                    makeStop(-200, Deformation.IDENTITY
                            .withGrade(weightOffset(shape.weight() - 200, shape))
                            .withYWeightRatio(yRatio)),
                    makeStop(150, Deformation.IDENTITY
                            .withGrade(weightOffset(shape.weight() + 150, shape))
                            .withYWeightRatio(yRatio))
            ));
            default -> {
                RegisteredAxis preset = findRegistered(tag);
                double min = preset != null ? preset.min() : 0;
                double max = preset != null ? preset.max() : 100;
                double def = preset != null ? preset.def() : 0;
                String name = preset != null ? preset.name() : tag;
                List<AxisStop> stops = new ArrayList<>();
                if (min != def) stops.add(makeStop(min, Deformation.IDENTITY));
                if (max != def) stops.add(makeStop(max, Deformation.IDENTITY));
                yield new AxisDef(id, tag, name, min, def, max, false, stops);
            }
        };
    }

    public record DrawnStyle(
            String id,
            double weight,
            boolean italic,
            double italicAngle,
            FontShape shape
    ) {}

    public record FamilyAxes(List<AxisDef> axes, List<CornerMaster> corners) {}

    /**
     * Builds {@code wght} and {@code ital} axes for a multi-face family.
     * Uploaded uprights become drawn stops on {@code wght}; synthetic stops are added only outside
     * the drawn range (anchored to the nearest drawn extreme). Non-default-weight italics become
     * multi-axis {@link CornerMaster}s.
     */
    public static FamilyAxes makeFamilyAxes(
            FontShape shape, List<DrawnStyle> faces, boolean italicDefault) {
        List<DrawnStyle> uprights = faces.stream().filter(f -> !f.italic()).toList();
        List<DrawnStyle> italics = faces.stream().filter(DrawnStyle::italic).toList();
        double def = Math.min(1000, Math.max(1, shape.weight()));

        double min = Math.min(100, def);
        double max = Math.max(900, def);
        for (DrawnStyle f : faces) {
            min = Math.min(min, f.weight());
            max = Math.max(max, f.weight());
        }

        record LadderItem(double weight, FontShape shape) {}
        List<LadderItem> ladder = new ArrayList<>();
        ladder.add(new LadderItem(def, shape));
        for (DrawnStyle f : uprights) ladder.add(new LadderItem(f.weight(), f.shape()));
        ladder.sort(Comparator.comparingDouble(LadderItem::weight));
        LadderItem lightest = ladder.getFirst();
        LadderItem heaviest = ladder.getLast();

        List<AxisStop> stops = new ArrayList<>();
        for (DrawnStyle f : uprights) {
            stops.add(makeStop(f.weight(), Deformation.IDENTITY, f.id()));
        }
        // Keep drawn masters intact; only add synthetic endpoints outside the drawn range
        if (100 < lightest.weight()) {
            stops.add(makeStop(100, Deformation.IDENTITY
                    .withWeight(weightOffset(100, lightest.shape()))
                    .withYWeightRatio(lightest.shape().yWeightRatio())));
        }
        if (900 > heaviest.weight()) {
            stops.add(makeStop(900, Deformation.IDENTITY
                    .withWeight(weightOffset(900, heaviest.shape()))
                    .withYWeightRatio(heaviest.shape().yWeightRatio())));
        }
        stops.sort(Comparator.comparingDouble(AxisStop::at));

        AxisDef wght = new AxisDef(newId("axis"), "wght", "Weight", min, def, max, false, stops);
        if (italicDefault) return new FamilyAxes(List.of(wght), List.of());
        if (italics.isEmpty()) return new FamilyAxes(List.of(wght, makeAxis("ital", shape)), List.of());

        DrawnStyle atDefault = null;
        double angleSum = 0.0;
        for (DrawnStyle f : italics) {
            if (f.weight() == def && atDefault == null) atDefault = f;
            angleSum += f.italicAngle();
        }
        double avgAngle = angleSum / italics.size();
        AxisStop italStop = (atDefault != null)
                ? makeStop(1, Deformation.IDENTITY, atDefault.id())
                : makeStop(1, Deformation.IDENTITY
                        .withSlant(avgAngle != 0.0 ? -avgAngle : 11.0)
                        .withWidthScale(0.97)
                        .withWeight(-shape.stem() * 0.04));
        AxisDef ital = new AxisDef(newId("axis"), "ital", "Italic", 0, 0, 1, false, List.of(italStop));

        List<CornerMaster> corners = new ArrayList<>();
        for (DrawnStyle f : italics) {
            if (f == atDefault) continue;
            Map<String, Double> coords = new LinkedHashMap<>();
            coords.put("wght", f.weight());
            coords.put("ital", 1.0);
            corners.add(new CornerMaster(newId("corner"), f.id(), coords));
        }
        return new FamilyAxes(List.of(wght, ital), corners);
    }

    /**
     * Removes redundant synthetic intermediate stops (keeping all drawn stops and the outermost
     * synthetic stop on each side of {@code def}) to drastically shrink {@code gvar} file size.
     */
    public static AxisDef pruneIntermediateStops(AxisDef axis) {
        AxisStop minSyn = null;
        AxisStop maxSyn = null;
        List<AxisStop> kept = new ArrayList<>();
        for (AxisStop s : axis.stops()) {
            if (s.faceId() != null) {
                kept.add(s);
            } else if (s.at() < axis.def()) {
                if (minSyn == null || s.at() < minSyn.at()) minSyn = s;
            } else if (s.at() > axis.def()) {
                if (maxSyn == null || s.at() > maxSyn.at()) maxSyn = s;
            }
        }
        if (minSyn != null) kept.add(minSyn);
        if (maxSyn != null) kept.add(maxSyn);
        kept.sort(Comparator.comparingDouble(AxisStop::at));
        return new AxisDef(axis.id(), axis.tag(), axis.name(), axis.min(), axis.def(), axis.max(), axis.hidden(), kept);
    }

    public static RegisteredAxis findRegistered(String tag) {
        for (RegisteredAxis r : REGISTERED_AXES) {
            if (r.tag().equals(tag)) return r;
        }
        return null;
    }

    /** Returns a warning string when a stop pushes synthesis past believable limits, or {@code null}. */
    public static String masterStrain(AxisStop stop, FontShape shape) {
        Deformation d = stop.deformation();
        double thickness = 2.0 * (d.weight() + d.grade());
        if (thickness > shape.stem() * 0.6) {
            return "Stems more than half again as thick as the original — counters and joins will start to fill in.";
        }
        // Thinning checks against minStroke so fragile Ming/Song horizontals or Kai tips are protected
        double thinLimit = Math.min(shape.stem(), shape.minStroke());
        if (thickness < -thinLimit * 0.6) {
            return "Thin strokes reduced by more than 60% — hairlines or terminals may break up or vanish.";
        }
        if (d.widthScale() < 0.85 || d.widthScale() > 1.2) {
            return "Scaled horizontally past ±20%, which distorts stems and curves rather than redrawing them.";
        }
        if (Math.abs(d.slant()) > 15.0) {
            return "Sheared past 15°, well beyond the angle any italic uses.";
        }
        return null;
    }

    /** Linearly interpolates what {@code axis} already produces at {@code at}. */
    public static Deformation deformationAt(AxisDef axis, double at) {
        record Sample(double at, Deformation d) {}
        List<Sample> points = new ArrayList<>(axis.stops().size() + 1);
        points.add(new Sample(axis.def(), Deformation.IDENTITY));
        for (AxisStop s : axis.stops()) points.add(new Sample(s.at(), s.deformation()));
        points.sort(Comparator.comparingDouble(Sample::at));

        for (Sample p : points) {
            if (p.at() == at) return p.d();
        }
        if (at <= points.getFirst().at()) return points.getFirst().d();
        if (at >= points.getLast().at()) return points.getLast().d();

        Sample lower = points.getFirst();
        Sample upper = points.getLast();
        for (Sample p : points) {
            if (p.at() <= at && p.at() >= lower.at()) lower = p;
        }
        for (int i = points.size() - 1; i >= 0; i--) {
            Sample p = points.get(i);
            if (p.at() >= at && p.at() <= upper.at()) upper = p;
        }
        if (lower.at() == upper.at()) return lower.d();
        double t = (at - lower.at()) / (upper.at() - lower.at());
        return Deformation.lerp(lower.d(), upper.d(), t);
    }

    public static List<String> validateAxes(List<AxisDef> axes) {
        List<String> problems = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (AxisDef a : axes) {
            boolean validTag = TAG_RE.matcher(a.tag()).matches();
            if (!validTag) {
                problems.add("Tag \"" + a.tag() + "\" must be exactly 4 printable ASCII characters.");
            }
            if (!seen.add(a.tag())) {
                problems.add("Duplicate axis tag \"" + a.tag() + "\".");
            }
            boolean registered = findRegistered(a.tag()) != null;
            if (!registered && validTag && a.tag().equals(a.tag().toLowerCase())) {
                problems.add("\"" + a.tag() + "\" is not a registered axis, so its tag must contain an uppercase letter (e.g. \""
                        + a.tag().toUpperCase() + "\").");
            }
            if (!(a.min() <= a.def() && a.def() <= a.max())) {
                problems.add("Axis \"" + a.tag() + "\": min <= default <= max is not satisfied.");
            }
            if (a.min() == a.max()) {
                problems.add("Axis \"" + a.tag() + "\" has a zero-length range and would do nothing.");
            }

            Set<Double> positions = new HashSet<>();
            for (AxisStop stop : a.stops()) {
                if (stop.at() < a.min() || stop.at() > a.max()) {
                    problems.add("Axis \"" + a.tag() + "\": the master at " + stop.at() + " sits outside the axis range.");
                }
                if (stop.at() == a.def()) {
                    problems.add("Axis \"" + a.tag() + "\": a master at the default (" + a.def() + ") is the source outline — remove it.");
                }
                if (!positions.add(stop.at())) {
                    problems.add("Axis \"" + a.tag() + "\" has two masters at " + stop.at() + ".");
                }
            }
        }

        if (axes.isEmpty()) problems.add("Add at least one axis before exporting.");
        if (axes.size() > 64) problems.add("A font cannot have more than 64 axes.");
        return problems;
    }

    /** Maps a user-space coordinate onto the normalised {@code [-1, 1]} range used by {@code fvar}/{@code gvar}. */
    public static double normalize(AxisDef axis, double value) {
        double v = Math.min(axis.max(), Math.max(axis.min(), value));
        if (v == axis.def()) return 0.0;
        if (v < axis.def()) {
            return axis.def() == axis.min() ? 0.0 : -(axis.def() - v) / (axis.def() - axis.min());
        }
        return axis.max() == axis.def() ? 0.0 : (v - axis.def()) / (axis.max() - axis.def());
    }

    public static double clampAxis(AxisDef axis, double value) {
        return Math.min(axis.max(), Math.max(axis.min(), value));
    }

    public static String weightName(double w) {
        WeightEntry best = WEIGHT_NAMES.getFirst();
        for (WeightEntry entry : WEIGHT_NAMES) {
            if (Math.abs(entry.weight() - w) < Math.abs(best.weight() - w)) best = entry;
        }
        return best.name();
    }

    public static List<NamedInstance> defaultInstances(List<AxisDef> axes, boolean italicDefault) {
        AxisDef wght = findAxis(axes, "wght");
        AxisDef ital = findAxis(axes, "ital");
        AxisDef slnt = findAxis(axes, "slnt");

        Map<String, Double> base = new LinkedHashMap<>();
        for (AxisDef a : axes) base.put(a.tag(), a.def());

        if (wght == null) {
            return List.of(new NamedInstance(newId("inst"), "Regular", base));
        }

        List<WeightEntry> steps = WEIGHT_NAMES.stream()
                .filter(e -> e.weight() >= wght.min() && e.weight() <= wght.max())
                .toList();

        List<NamedInstance> out = new ArrayList<>();
        for (WeightEntry step : steps) {
            Map<String, Double> coords = new LinkedHashMap<>(base);
            coords.put("wght", (double) step.weight());
            String label = italicDefault
                    ? ("Regular".equals(step.name()) ? "Italic" : step.name() + " Italic")
                    : step.name();
            out.add(new NamedInstance(newId("inst"), label, coords));
        }

        AxisDef slantAxis = ital != null ? ital : slnt;
        if (slantAxis == null) return out;

        double slantValue = ital != null ? ital.max() : slnt.min();
        for (WeightEntry step : steps) {
            Map<String, Double> coords = new LinkedHashMap<>(base);
            coords.put("wght", (double) step.weight());
            coords.put(slantAxis.tag(), slantValue);
            String label = "Regular".equals(step.name()) ? "Italic" : step.name() + " Italic";
            out.add(new NamedInstance(newId("inst"), label, coords));
        }
        return out;
    }

    private static AxisDef findAxis(List<AxisDef> axes, String tag) {
        for (AxisDef a : axes) {
            if (a.tag().equals(tag)) return a;
        }
        return null;
    }
}
