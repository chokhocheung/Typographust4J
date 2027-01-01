package com.typographust.font;

import com.typographust.font.io.TableSource;
import com.typographust.font.outline.FontMetrics;
import com.typographust.font.outline.GlyphReader;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.synthesis.StemMeasurer;
import java.util.List;
import java.util.Map;

/**
 * Assembled disk-backed source font family ready for streaming variable-font synthesis.
 * Holds only lightweight metadata, {@link TableSource} slices, {@link GlyphReader}s,
 * and per-face {@code int[] glyphMap} arrays (never full-font glyph copies).
 */
public record SourceFont(
        Map<String, TableSource> tables,
        GlyphReader defaultReader,
        FontMetrics metrics,
        String familyName,
        String subfamilyName,
        String version,
        int declaredWeight,
        StemMeasurer.StemProfile stemProfile,
        AxisModels.FontShape shape,
        boolean weightMismatch,
        boolean isAlreadyVariable,
        String fileName,
        long fileSize,
        String format,
        boolean converted,
        String[] glyphNames,
        Map<Integer, Integer> cmap,
        boolean italic,
        double italicAngle,
        List<DrawnFace> drawn,
        List<FaceRole> roles,
        List<String> notes
) {
    /** Returns a copy with an overridden effective default weight (e.g. from Declared or Manual mode). */
    public SourceFont withEffectiveWeight(double newWeight, boolean mismatchFlag) {
        double clamped = Math.min(1000, Math.max(1, newWeight));
        AxisModels.FontShape nextShape = shape.withWeight(clamped);
        List<FaceRole> nextRoles = roles.stream()
                .map(r -> r instanceof FaceRole.Default d ? new FaceRole.Default(d.id(), clamped, d.italic()) : r)
                .toList();
        return new SourceFont(
                tables, defaultReader, metrics, familyName, subfamilyName, version, declaredWeight,
                stemProfile, nextShape, mismatchFlag, isAlreadyVariable, fileName, fileSize, format,
                converted, glyphNames, cmap, italic, italicAngle, drawn, nextRoles, notes);
    }

    /** Returns a copy with updated drawn match counts after a streaming build completes. */
    public SourceFont withDrawnCounts(int[] drawnCounts) {
        if (drawnCounts == null || drawnCounts.length != drawn.size()) return this;
        List<DrawnFace> nextDrawn = new java.util.ArrayList<>(drawn.size());
        Map<String, Integer> countById = new java.util.HashMap<>();
        for (int i = 0; i < drawn.size(); i++) {
            DrawnFace d = drawn.get(i);
            nextDrawn.add(new DrawnFace(
                    d.id(), d.label(), d.fileName(), d.weight(), d.italic(), d.italicAngle(),
                    d.shape(), d.reader(), d.cubic(), d.glyphMap(), drawnCounts[i]));
            countById.put(d.id(), drawnCounts[i]);
        }
        List<FaceRole> nextRoles = roles.stream()
                .map(r -> r instanceof FaceRole.Master m && countById.containsKey(m.id())
                        ? new FaceRole.Master(m.id(), m.weight(), m.italic(), countById.get(m.id()), m.total())
                        : r)
                .toList();
        return new SourceFont(
                tables, defaultReader, metrics, familyName, subfamilyName, version, declaredWeight,
                stemProfile, shape, weightMismatch, isAlreadyVariable, fileName, fileSize, format,
                converted, glyphNames, cmap, italic, italicAngle, nextDrawn, nextRoles, notes);
    }
}
