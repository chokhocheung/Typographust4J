package com.typographust.ui;

import com.typographust.font.outline.CompactGlyph;
import java.awt.geom.Path2D;

/**
 * Converts TrueType quadratic {@link CompactGlyph} contours into a Java 2D {@link Path2D.Double},
 * properly handling implied on-curve midpoints and all-off-curve closed circles.
 */
public final class GlyphPathConverter {
    private GlyphPathConverter() {}

    /**
     * Appends {@code glyph} onto {@code path} using font coordinates flipped to screen space:
     * {@code screenX = originX + fontX * scale}, {@code screenY = baselineY - fontY * scale}.
     */
    public static void appendGlyph(
            CompactGlyph glyph, double originX, double baselineY, double scale, Path2D.Double path) {
        int start = 0;
        for (int c = 0; c < glyph.contourCount; c++) {
            int end = glyph.endPts[c];
            int count = end - start + 1;
            if (count >= 2) {
                appendContour(glyph, start, count, originX, baselineY, scale, path);
            }
            start = end + 1;
        }
    }

    private static void appendContour(
            CompactGlyph g, int start, int n, double ox, double by, double s, Path2D.Double path) {
        // Find first on-curve point
        int firstOn = -1;
        for (int i = 0; i < n; i++) {
            if (g.onCurve[start + i] != 0) {
                firstOn = i;
                break;
            }
        }

        double startX;
        double startY;
        int idx;
        int steps;

        if (firstOn < 0) {
            // Legal TrueType all-off-curve contour: start at midpoint between last and first point
            int last = start + n - 1;
            startX = (g.xs[last] + g.xs[start]) * 0.5;
            startY = (g.ys[last] + g.ys[start]) * 0.5;
            idx = 0;
            steps = n;
        } else {
            int p0 = start + firstOn;
            startX = g.xs[p0];
            startY = g.ys[p0];
            idx = (firstOn + 1) % n;
            steps = n - 1;
        }

        path.moveTo(ox + startX * s, by - startY * s);

        boolean havePendingOff = false;
        double offX = 0;
        double offY = 0;

        for (int k = 0; k < steps; k++) {
            int pi = start + idx;
            double x = g.xs[pi];
            double y = g.ys[pi];
            boolean on = g.onCurve[pi] != 0;

            if (on) {
                if (havePendingOff) {
                    path.quadTo(ox + offX * s, by - offY * s, ox + x * s, by - y * s);
                    havePendingOff = false;
                } else {
                    path.lineTo(ox + x * s, by - y * s);
                }
            } else {
                if (havePendingOff) {
                    double mx = (offX + x) * 0.5;
                    double my = (offY + y) * 0.5;
                    path.quadTo(ox + offX * s, by - offY * s, ox + mx * s, by - my * s);
                }
                offX = x;
                offY = y;
                havePendingOff = true;
            }
            idx = (idx + 1) % n;
        }

        if (havePendingOff) {
            path.quadTo(ox + offX * s, by - offY * s, ox + startX * s, by - startY * s);
        }
        path.closePath();
    }
}
