package com.typographust.ui;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import javax.swing.JComponent;

/**
 * Brand mark ported from {@code components/LogoMark.tsx}:
 * a "d" whose bowl starts light and thickens into the stem.
 */
public final class LogoIcon extends JComponent {
    private static final Path2D.Double MARK = buildMark();

    private final int iconHeight;

    public LogoIcon(int iconHeight) {
        this.iconHeight = iconHeight;
        setOpaque(false);
        Dimension d = new Dimension(iconHeight, iconHeight);
        setPreferredSize(d);
        setMinimumSize(d);
        setMaximumSize(d);
    }

    private static Path2D.Double buildMark() {
        Path2D.Double p = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        // Outer "d" contour (viewBox 4 2 40 44)
        p.moveTo(32, 2);
        p.lineTo(44, 2);
        p.lineTo(44, 46);
        p.lineTo(32, 46);
        p.lineTo(32, 40.58);
        p.curveTo(29.07, 43.9, 24.78, 46, 20, 46);
        p.curveTo(11.16, 46, 4, 38.84, 4, 30);
        p.curveTo(4, 21.16, 11.16, 14, 20, 14);
        p.curveTo(24.78, 14, 29.07, 16.1, 32, 19.42);
        p.closePath();
        // Inner counter
        p.moveTo(27.5, 30);
        p.curveTo(27.5, 24.48, 23.02, 20, 17.5, 20);
        p.curveTo(11.98, 20, 7.5, 24.48, 7.5, 30);
        p.curveTo(7.5, 35.52, 11.98, 40, 17.5, 40);
        p.curveTo(23.02, 40, 27.5, 35.52, 27.5, 30);
        p.closePath();
        return p;
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.enableQualityHints(g2);
        double scale = iconHeight / 44.0;
        double drawW = 40.0 * scale;
        double tx = (getWidth() - drawW) / 2.0 - 4.0 * scale;
        double ty = (getHeight() - iconHeight) / 2.0 - 2.0 * scale;
        g2.translate(tx, ty);
        g2.scale(scale, scale);
        g2.setColor(Theme.TEXT);
        g2.fill(MARK);
        g2.dispose();
    }
}
