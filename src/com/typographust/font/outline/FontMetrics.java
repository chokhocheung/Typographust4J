package com.typographust.font.outline;

/**
 * Core font-level metrics read from {@code head}, {@code maxp}, and {@code hhea}.
 */
public record FontMetrics(
        int unitsPerEm,
        int numGlyphs,
        int ascender,
        int descender,
        int indexToLocFormat
) {}
