package com.typographust.ui.widgets;

import com.typographust.ui.Theme;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.RoundRectangle2D;
import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JTextArea;

/**
 * Rounded inline callout matching {@code Note} in {@code components/ui.tsx}.
 */
public final class NoteBanner extends JPanel {
    public enum Tone {
        MUTED, WARN, DANGER
    }

    private final Tone tone;
    private final JTextArea label;

    public NoteBanner(Tone tone, String text) {
        super(new BorderLayout());
        this.tone = tone;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));

        label = new JTextArea(text);
        label.setEditable(false);
        label.setFocusable(false);
        label.setOpaque(false);
        label.setLineWrap(true);
        label.setWrapStyleWord(true);
        label.setFont(Theme.SANS_12);
        label.setForeground(switch (tone) {
            case MUTED -> Theme.MUTED;
            case WARN -> Theme.WARN;
            case DANGER -> Theme.DANGER;
        });
        add(label, BorderLayout.CENTER);
    }

    public void setText(String text) {
        label.setText(text);
        revalidate();
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.enableQualityHints(g2);
        Color bg = switch (tone) {
            case MUTED -> Theme.rgba(255, 255, 255, 0.03);
            case WARN -> Theme.WARN_BG;
            case DANGER -> Theme.DANGER_BG;
        };
        Color border = switch (tone) {
            case MUTED -> Theme.LINE;
            case WARN -> Theme.WARN_BORDER;
            case DANGER -> Theme.DANGER_BORDER;
        };
        RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 8f, 8f);
        g2.setColor(bg);
        g2.fill(shape);
        g2.setColor(border);
        g2.draw(shape);
        g2.dispose();
        super.paintComponent(g);
    }
}
