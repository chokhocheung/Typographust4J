package com.typographust.font.synthesis;

import com.typographust.font.SourceFont;
import com.typographust.font.outline.CompactGlyph;
import com.typographust.font.outline.GlyphReader;
import com.typographust.font.table.GsubEditor;
import com.typographust.font.table.PostCodec;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Analyzes default digits (0–9) and plans re-spaced tabular ({@code tnum}) or proportional
 * ({@code pnum}) figure glyphs (ported from {@code lib/font/figures.ts}).
 * <p>
 * Only ~10–30 digit glyphs are ever touched, so planning and per-master figure derivation
 * stay well under 100 KB even on 65k-glyph CJK fonts.
 */
public final class FigurePlanner {
    private static final Pattern VARIANT_FEATURES = Pattern.compile("^(zero|onum|lnum|salt|ss\\d\\d|cv\\d\\d)$");
    private static final String[] DIGIT_NAMES = {
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine"
    };

    private FigurePlanner() {}

    public enum FigureKind {
        TABULAR, PROPORTIONAL
    }

    public record FigureOptions(boolean enabled, Integer tabularWidth) {
        public static final FigureOptions DEFAULT = new FigureOptions(true, null);

        public FigureOptions withEnabled(boolean v) {
            return new FigureOptions(v, tabularWidth);
        }

        public FigureOptions withTabularWidth(Integer w) {
            return new FigureOptions(enabled, w);
        }
    }

    public record FigureInfo(
            int[] digits,
            int[] advances,
            boolean tabular,
            int widest,
            int minWidth,
            List<String> features,
            FigureKind generates
    ) {}

    public record FigurePlan(
            FigureKind kind,
            int[] digits,
            int[] sources,
            int firstNew,
            int width,
            int widest,
            List<String> names,
            List<GsubEditor.SubstitutionFeature> features
    ) {}

    public static FigureInfo analyze(SourceFont source) {
        List<String> features = GsubEditor.featureTags(source.tables().get("GSUB"));
        int[] gids = new int[10];
        boolean complete = true;
        int numGlyphs = source.metrics().numGlyphs();
        for (int i = 0; i < 10; i++) {
            Integer gid = source.cmap().get(0x30 + i);
            if (gid == null || gid <= 0 || gid >= numGlyphs) {
                complete = false;
                break;
            }
            gids[i] = gid;
        }
        if (!complete) {
            return new FigureInfo(null, new int[0], false, 0, 0, features, null);
        }

        int[] advances = new int[10];
        int widest = 0;
        int narrowest = Integer.MAX_VALUE;
        int minWidth = 0;
        CompactGlyph scratch = new CompactGlyph();
        int[] box = new int[4];
        GlyphReader reader = source.defaultReader();

        for (int i = 0; i < 10; i++) {
            int adv = reader.advance(gids[i]);
            advances[i] = adv;
            if (adv > widest) widest = adv;
            if (adv < narrowest) narrowest = adv;
            try {
                reader.readGlyph(gids[i], scratch);
                if (scratch.pointCount > 0) {
                    scratch.bounds(box);
                    minWidth = Math.max(minWidth, box[2] - box[0]);
                }
            } catch (IOException ignored) {
            }
        }

        boolean tabular = (widest - narrowest) <= 1;
        FigureKind generates = null;
        if (tabular && !features.contains("pnum")) generates = FigureKind.PROPORTIONAL;
        if (!tabular && !features.contains("tnum")) generates = FigureKind.TABULAR;

        return new FigureInfo(gids, advances, tabular, widest, minWidth, features, generates);
    }

    public static FigurePlan plan(SourceFont source, FigureInfo info, FigureOptions options) {
        if (options == null || !options.enabled() || info == null || info.digits() == null || info.generates() == null) {
            return null;
        }

        int numGlyphs = source.metrics().numGlyphs();
        Set<Integer> digitSet = new HashSet<>();
        for (int g : info.digits()) digitSet.add(g);

        List<Integer> rawVariants = GsubEditor.substitutesOf(
                source.tables().get("GSUB"), digitSet, tag -> VARIANT_FEATURES.matcher(tag).matches());
        CompactGlyph scratch = new CompactGlyph();
        int[] box = new int[4];
        List<Integer> variants = new ArrayList<>();
        int minWidth = info.minWidth();

        for (int gid : rawVariants) {
            if (gid <= 0 || gid >= numGlyphs) continue;
            try {
                source.defaultReader().readGlyph(gid, scratch);
                if (scratch.pointCount > 0) {
                    variants.add(gid);
                    scratch.bounds(box);
                    minWidth = Math.max(minWidth, box[2] - box[0]);
                }
            } catch (IOException ignored) {
            }
        }

        int[] sources = new int[10 + variants.size()];
        System.arraycopy(info.digits(), 0, sources, 0, 10);
        for (int i = 0; i < variants.size(); i++) sources[10 + i] = variants.get(i);

        // Guard OpenType uint16 numGlyphs ceiling (critical for massive CJK fonts!)
        if (numGlyphs + sources.length > 0xFFFF) {
            return null;
        }

        int firstNew = numGlyphs;
        List<GsubEditor.GlyphPair> forward = new ArrayList<>(sources.length);
        List<GsubEditor.GlyphPair> backward = new ArrayList<>(sources.length);
        for (int i = 0; i < sources.length; i++) {
            forward.add(new GsubEditor.GlyphPair(sources[i], firstNew + i));
            backward.add(new GsubEditor.GlyphPair(firstNew + i, sources[i]));
        }

        FigureKind kind = info.generates();
        List<GsubEditor.SubstitutionFeature> features = new ArrayList<>(2);
        if (kind == FigureKind.TABULAR) {
            features.add(new GsubEditor.SubstitutionFeature("tnum", forward));
            if (!info.features().contains("pnum")) {
                features.add(new GsubEditor.SubstitutionFeature("pnum", backward));
            }
        } else {
            features.add(new GsubEditor.SubstitutionFeature("pnum", forward));
            if (!info.features().contains("tnum")) {
                features.add(new GsubEditor.SubstitutionFeature("tnum", backward));
            }
        }

        String suffix = (kind == FigureKind.TABULAR) ? ".tf" : ".pf";
        List<String> baseNames = new ArrayList<>(sources.length);
        for (int i = 0; i < sources.length; i++) {
            int gid = sources[i];
            String orig = (source.glyphNames() != null && gid < source.glyphNames().length
                    && source.glyphNames()[gid] != null && !source.glyphNames()[gid].isEmpty())
                    ? source.glyphNames()[gid]
                    : (i < 10 ? DIGIT_NAMES[i] : "glyph" + gid);
            baseNames.add(orig + suffix);
        }
        List<String> names = PostCodec.uniqueNames(source.glyphNames(), baseNames);

        int width = Math.max(minWidth, Math.round(options.tabularWidth() != null ? options.tabularWidth() : info.widest()));
        return new FigurePlan(kind, info.digits(), sources, firstNew, width, info.widest(), names, features);
    }

    /** Equalizes default tabular digits in-place to the widest digit within a single master. */
    public static void equalizeDigits(CompactGlyph[] digitGlyphs) {
        int widest = 0;
        for (CompactGlyph g : digitGlyphs) {
            if (g != null && g.advance > widest) widest = g.advance;
        }
        for (CompactGlyph g : digitGlyphs) {
            if (g != null && g.advance != widest) {
                int shift = (int) Math.round((widest - g.advance) / 2.0);
                respaceInPlace(g, shift, widest);
            }
        }
    }

    /**
     * Derives re-spaced figure glyphs from one master's source digit outlines.
     * Returns {@code null} if any source glyph is missing.
     */
    public static CompactGlyph[] deriveFigureGlyphs(CompactGlyph[] sourceDigits, FigurePlan plan) {
        for (CompactGlyph g : sourceDigits) {
            if (g == null) return null;
        }
        int[] box = new int[4];
        CompactGlyph[] out = new CompactGlyph[sourceDigits.length];

        if (plan.kind() == FigureKind.TABULAR) {
            int widest = 0;
            for (int i = 0; i < 10; i++) widest = Math.max(widest, sourceDigits[i].advance);
            int width = Math.max(1, Math.round(plan.width() + (widest - plan.widest())));
            for (int i = 0; i < sourceDigits.length; i++) {
                CompactGlyph copy = sourceDigits[i].detachedCopy();
                int shift = (int) Math.round((width - copy.advance) / 2.0);
                respaceInPlace(copy, shift, width);
                out[i] = copy;
            }
            return out;
        }

        // Proportional: tighten loose sidebearings down to what the widest digit uses
        int refIdx = 0;
        int refInk = -1;
        int[] inkWidths = new int[10];
        int[][] boxes = new int[10][4];
        for (int i = 0; i < 10; i++) {
            sourceDigits[i].bounds(boxes[i]);
            inkWidths[i] = sourceDigits[i].pointCount > 0 ? boxes[i][2] - boxes[i][0] : 0;
            if (inkWidths[i] > refInk) {
                refInk = inkWidths[i];
                refIdx = i;
            }
        }
        int refLsb = boxes[refIdx][0];
        int refRsb = sourceDigits[refIdx].advance - boxes[refIdx][2];
        int refSide = (int) Math.round((refLsb + refRsb) / 2.0);

        for (int i = 0; i < sourceDigits.length; i++) {
            CompactGlyph copy = sourceDigits[i].detachedCopy();
            if (copy.pointCount > 0) {
                copy.bounds(box);
                int lsb = box[0];
                int rsb = copy.advance - box[2];
                int newL = Math.min(lsb, refSide);
                int newR = Math.min(rsb, refSide);
                int newAdv = Math.max(1, newL + (box[2] - box[0]) + newR);
                respaceInPlace(copy, newL - lsb, newAdv);
            }
            out[i] = copy;
        }
        return out;
    }

    private static void respaceInPlace(CompactGlyph g, int shift, int newAdvance) {
        if (shift != 0) {
            for (int i = 0; i < g.pointCount; i++) g.xs[i] += shift;
        }
        g.advance = newAdvance;
        g.lsb += shift;
    }

    public static int indexOf(int[] arr, int target) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == target) return i;
        }
        return -1;
    }

    public static int[] emptyIntArray() {
        return Arrays.copyOf(new int[0], 0);
    }
}
