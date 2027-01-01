package com.typographust.ui.widgets;

import com.typographust.ui.Theme;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import javax.swing.JButton;

/**
 * Custom dark button with four variants matching {@code components/ui.tsx}:
 * {@code SOLID}, {@code GHOST}, {@code QUIET}, {@code DANGER}.
 */
public final class FlatButton extends JButton {
    public enum Variant {
        SOLID, GHOST, QUIET, DANGER
    }

    private final Variant variant;
    private boolean hovered;
    private boolean pressed;

    public FlatButton(String text, Variant variant) {
        super(text);
        this.variant = variant;
        setOpaque(false);
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setFont(variant == Variant.SOLID ? Theme.SANS_13_MED : Theme.SANS_12);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                hovered = true;
                repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hovered = false;
                pressed = false;
                repaint();
            }

            @Override
            public void mousePressed(MouseEvent e) {
                pressed = true;
                repaint();
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                pressed = false;
                repaint();
            }
        });
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics fm = getFontMetrics(getFont());
        int padX = (variant == Variant.SOLID || variant == Variant.GHOST) ? 28 : 16;
        int h = (variant == Variant.SOLID || variant == Variant.GHOST) ? 32 : 28;
        return new Dimension(fm.stringWidth(getText()) + padX, h);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.enableQualityHints(g2);
        int w = getWidth();
        int h = getHeight();
        boolean en = isEnabled();

        Color bg = null;
        Color border = null;
        Color fg = Theme.TEXT;

        switch (variant) {
            case SOLID -> {
                bg = en ? (pressed ? Theme.rgba(255, 255, 255, 0.85) : hovered ? Theme.rgba(255, 255, 255, 0.92) : Color.WHITE)
                        : Theme.rgba(255, 255, 255, 0.10);
                fg = en ? Color.BLACK : Theme.FAINT;
            }
            case GHOST -> {
                bg = en && hovered ? Theme.rgba(255, 255, 255, 0.08) : Theme.rgba(255, 255, 255, 0.03);
                border = en && hovered ? Theme.rgba(255, 255, 255, 0.22) : Theme.rgba(255, 255, 255, 0.10);
                fg = en ? Theme.TEXT : Theme.FAINT;
            }
            case QUIET -> {
                bg = en && hovered ? Theme.rgba(255, 255, 255, 0.06) : null;
                fg = en ? (hovered ? Theme.TEXT : Theme.MUTED) : Theme.FAINT;
            }
            case DANGER -> {
                bg = en && hovered ? Theme.DANGER_BG : null;
                fg = en ? (hovered ? Theme.DANGER : Theme.MUTED) : Theme.FAINT;
            }
        }

        RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 8f, 8f);
        if (bg != null) {
            g2.setColor(bg);
            g2.fill(shape);
        }
        if (border != null) {
            g2.setColor(border);
            g2.draw(shape);
        }

        g2.setFont(getFont());
        g2.setColor(fg);
        FontMetrics fm = g2.getFontMetrics();
        int tx = (w - fm.stringWidth(getText())) / 2;
        int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
        g2.drawString(getText(), tx, ty);
        g2.dispose();
    }
}
