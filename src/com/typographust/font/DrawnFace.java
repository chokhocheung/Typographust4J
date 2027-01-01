package com.typographust.font;

import com.typographust.font.outline.GlyphReader;
import com.typographust.font.synthesis.AxisModels;

/**
 * Lightweight disk-backed descriptor for a non-default uploaded master face.
 * Keeps only the {@link GlyphReader} and {@code int[] glyphMap} (mapping default gid → face gid,
 * {@code -1} if unmatched). Actual outline alignment runs per glyph inside {@link FontBuilder}
 * to maintain O(1) heap usage even for huge CJK font families.
 */
public record DrawnFace(
        String id,
        String label,
        String fileName,
        double weight,
        boolean italic,
        double italicAngle,
        AxisModels.FontShape shape,
        GlyphReader reader,
        boolean cubic,
        int[] glyphMap,
        int drawnCount
) {}
