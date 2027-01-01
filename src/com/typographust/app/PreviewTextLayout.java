package com.typographust.app;

import com.typographust.font.table.VariableFontReader;

/**
 * Lightweight Unicode-to-glyph-ID helper for Swing preview rendering (handles surrogate pairs).
 */
public final class PreviewTextLayout {
    private PreviewTextLayout() {}

    public static int[] toGlyphIds(String text, VariableFontReader reader) {
        if (text == null || text.isEmpty() || reader == null) return new int[0];
        int cpCount = text.codePointCount(0, text.length());
        int[] gids = new int[cpCount];
        int i = 0;
        for (int offset = 0; offset < text.length(); ) {
            int cp = text.codePointAt(offset);
            gids[i++] = reader.glyphIdForCodePoint(cp);
            offset += Character.charCount(cp);
        }
        return gids;
    }
}
