package com.typographust.ui;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/**
 * Dark-theme visual design tokens ported directly from Typographust {@code app/globals.css}.
 */
public final class Theme {
    private Theme() {}

    public static final Color BG = new Color(0x08, 0x08, 0x0A);
    public static final Color PANEL = new Color(0x0E, 0x0E, 0x11);
    public static final Color PANEL_2 = new Color(0x13, 0x13, 0x17);
    /** Solid opaque backgrounds for Swing text/input components (translucent alpha breaks RepaintManager clearing). */
    public static final Color INPUT_BG = new Color(0x15, 0x15, 0x19);
    public static final Color INPUT_BG_HEADER = new Color(0x10, 0x10, 0x13);
    public static final Color INPUT_BG_SLIDER_EDIT = new Color(0x28, 0x28, 0x2E);
    public static final Color ROW_ACTIVE_BG = new Color(0x1B, 0x1B, 0x20);
    public static final Color WARN_BG_SOLID = new Color(0x20, 0x1B, 0x12);
    public static final Color INPUT_BORDER = new Color(0x26, 0x26, 0x2B);
    public static final Color LINE_SOLID = new Color(0x1E, 0x1E, 0x22);
    public static final Color TEXT = new Color(0xED, 0xED, 0xF0);
    public static final Color MUTED = new Color(0x8A, 0x8A, 0x94);
    public static final Color FAINT = new Color(0x5C, 0x5C, 0x66);
    public static final Color ACCENT = new Color(0xF5, 0xF5, 0xF7);
    public static final Color DANGER = new Color(0xFF, 0x6B, 0x5E);
    public static final Color WARN = new Color(0xF0, 0xB4, 0x29);

    public static final Color LINE = rgba(255, 255, 255, 0.07);
    public static final Color LINE_SUBTLE = rgba(255, 255, 255, 0.06);
    public static final Color LINE_STRONG = rgba(255, 255, 255, 0.14);
    public static final Color SURFACE_IDLE = rgba(255, 255, 255, 0.028);
    public static final Color SURFACE_HOVER = rgba(255, 255, 255, 0.055);
    public static final Color FILL_IDLE = rgba(255, 255, 255, 0.07);
    public static final Color FILL_LIT = rgba(255, 255, 255, 0.11);
    public static final Color DANGER_BG = rgba(0xFF, 0x6B, 0x5E, 0.10);
    public static final Color DANGER_BORDER = rgba(0xFF, 0x6B, 0x5E, 0.25);
    public static final Color WARN_BG = rgba(0xF0, 0xB4, 0x29, 0.08);
    public static final Color WARN_BORDER = rgba(0xF0, 0xB4, 0x29, 0.25);

    public static final Font SANS_11 = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
    public static final Font SANS_12 = new Font(Font.SANS_SERIF, Font.PLAIN, 12);
    public static final Font SANS_13 = new Font(Font.SANS_SERIF, Font.PLAIN, 13);
    public static final Font SANS_13_MED = new Font(Font.SANS_SERIF, Font.BOLD, 13);
    public static final Font SANS_30_BOLD = new Font(Font.SANS_SERIF, Font.BOLD, 30);

    public static final Font MONO_10 = new Font(Font.MONOSPACED, Font.PLAIN, 10);
    public static final Font MONO_11 = new Font(Font.MONOSPACED, Font.PLAIN, 11);
    public static final Font MONO_12 = new Font(Font.MONOSPACED, Font.PLAIN, 12);

    public static Color rgba(int r, int g, int b, double alpha) {
        return new Color(r, g, b, (int) Math.round(Math.clamp(alpha, 0.0, 1.0) * 255.0));
    }

    public static void enableQualityHints(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g2.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
    }
}
