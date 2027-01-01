package com.typographust.font.container;

import com.typographust.font.io.TableSource;
import java.util.Map;

/**
 * Unwrapped SFNT face whose tables remain disk-backed via {@link TableSource}.
 */
public record RawFace(
        Map<String, TableSource> tables,
        Outlines outlines,
        String format,
        int index,
        int count
) {
    public enum Outlines {
        GLYF, CFF, CFF2
    }
}
