package com.typographust.font.outline;

import java.io.IOException;

/**
 * On-demand per-glyph outline reader backed by lightweight offset tables and disk pread.
 */
public interface GlyphReader extends AutoCloseable {
    int numGlyphs();

    boolean isCubic();

    int advance(int gid);

    int lsb(int gid);

    /**
     * Decodes glyph {@code gid} (including recursive composite / {@code seac} decomposition)
     * into the caller-supplied reusable {@code target}.
     */
    void readGlyph(int gid, CompactGlyph target) throws IOException;

    @Override
    default void close() {}
}
