package com.typographust.ui.widgets;

import com.typographust.ui.Theme;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.JComponent;

/**
 * Segmented toggle pill control matching {@code Toggle} in {@code components/ui.tsx}.
 */
public final class SegmentedToggle<T> extends JComponent {
    public record Option<T>(T value, String label) {}

    private final List<Option<T>> options;
    private final Consumer<T> onChange;
    private T selected;
    private int hoverIndex = -1;

    public SegmentedToggle(List<Option<T>> options, T initial, Consumer<T> onChange) {
        this.options = options;
        this.selected = initial;
        this.onChange = onChange;
        setOpaque(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setFont(Theme.SANS_12);

        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                int idx = indexAt(e.getX());
                if (idx >= 0 && idx < options.size()) {
                    T next = options.get(idx).value();
                    if (!Objects.equals(next, selected)) {
                        selected = next;
                        repaint();
                        onChange.accept(next);
                    }
                }
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hoverIndex = -1;
                repaint();
            }
        });
        addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                int idx = indexAt(e.getX());
                if (idx != hoverIndex) {
                    hoverIndex = idx;
                    repaint();
                }
            }
        });
    }

    public void setSelected(T value) {
        if (!Objects.equals(selected, value)) {
            selected = value;
            repaint();
        }
    }

    private int indexAt(int x) {
        if (options.isEmpty() || getWidth() <= 0) return -1;
        int idx = (int) ((x - 2.0) / ((getWidth() - 4.0) / options.size()));
        return Math.clamp(idx, 0, options.size() - 1);
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics fm = getFontMetrics(getFont());
        int maxW = 0;
        for (Option<T> o : options) maxW = Math.max(maxW, fm.stringWidth(o.label()));
        return new Dimension((maxW + 22) * options.size() + 4, 30);
    }

    @Override
    public Dimension getMinimumSize() {
        return getPreferredSize();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.enableQualityHints(g2);
        int w = getWidth();
        int h = getHeight();

        RoundRectangle2D outer = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 8f, 8f);
        g2.setColor(Theme.rgba(255, 255, 255, 0.02));
        g2.fill(outer);
        g2.setColor(Theme.LINE);
        g2.draw(outer);

        float segW = (w - 4f) / Math.max(1, options.size());
        g2.setFont(getFont());
        FontMetrics fm = g2.getFontMetrics();

        for (int i = 0; i < options.size(); i++) {
            Option<T> opt = options.get(i);
            boolean active = Objects.equals(opt.value(), selected);
            float x = 2f + i * segW;
            if (active) {
                g2.setColor(Theme.rgba(255, 255, 255, 0.10));
                g2.fill(new RoundRectangle2D.Float(x, 2f, segW, h - 4f, 6f, 6f));
            }
            g2.setColor(active ? Theme.TEXT : (i == hoverIndex ? Theme.MUTED : Theme.FAINT));
            int tx = Math.round(x + (segW - fm.stringWidth(opt.label())) / 2f);
            int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
            g2.drawString(opt.label(), tx, ty);
        }
        g2.dispose();
    }
}
