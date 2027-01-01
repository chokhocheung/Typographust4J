package com.typographust.ui.widgets;

import com.typographust.ui.Theme;
import java.awt.BorderLayout;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.function.DoubleConsumer;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingConstants;

/**
 * Framer-style numeric field where dragging the label horizontally scrubs the value.
 */
public final class ScrubNumberField extends JPanel {
    private final double min;
    private final double max;
    private final double step;
    private final DoubleConsumer onChange;
    private final JTextField input;
    private double value;
    private boolean focused;
    private int dragStartX;
    private double dragStartVal;

    public ScrubNumberField(
            String labelText, String suffix, double initial, double min, double max, double step,
            int preferredWidth, DoubleConsumer onChange) {
        super(new BorderLayout(4, 0));
        this.value = initial;
        this.min = min;
        this.max = max;
        this.step = step;
        this.onChange = onChange;

        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
        setPreferredSize(new Dimension(preferredWidth, 30));

        JLabel label = new JLabel(labelText);
        label.setFont(Theme.SANS_11);
        label.setForeground(Theme.FAINT);
        label.setCursor(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR));
        label.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                dragStartX = e.getXOnScreen();
                dragStartVal = value;
            }
        });
        label.addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseDragged(MouseEvent e) {
                int dx = e.getXOnScreen() - dragStartX;
                double next = clamp(dragStartVal + dx * step);
                value = next;
                input.setText(format(next));
                onChange.accept(next);
            }
        });
        add(label, BorderLayout.WEST);

        input = new JTextField(format(initial));
        input.setOpaque(false);
        input.setBorder(null);
        input.setForeground(Theme.TEXT);
        input.setCaretColor(Theme.TEXT);
        input.setFont(Theme.MONO_12);
        input.setHorizontalAlignment(SwingConstants.RIGHT);
        input.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private void sync() { ScrubNumberField.this.repaint(); }
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { sync(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { sync(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { sync(); }
        });
        input.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                focused = true;
                input.selectAll();
                repaint();
            }

            @Override
            public void focusLost(FocusEvent e) {
                focused = false;
                commitText();
                repaint();
            }
        });
        input.addActionListener(_ -> {
            commitText();
            transferFocus();
        });
        add(input, BorderLayout.CENTER);

        if (suffix != null && !suffix.isEmpty()) {
            JLabel sfx = new JLabel(suffix);
            sfx.setFont(Theme.SANS_11);
            sfx.setForeground(Theme.FAINT);
            add(sfx, BorderLayout.EAST);
        }
    }

    public void setValue(double v) {
        if (!focused && Math.abs(v - value) > 1e-9) {
            value = v;
            input.setText(format(v));
        }
    }

    private void commitText() {
        try {
            double parsed = Double.parseDouble(input.getText().trim());
            if (Double.isFinite(parsed)) {
                value = clamp(parsed);
                onChange.accept(value);
            }
        } catch (NumberFormatException ignored) {
        }
        input.setText(format(value));
    }

    private double clamp(double v) {
        return Math.clamp(v, min, max);
    }

    private static String format(double v) {
        double rounded = Math.round(v * 1000.0) / 1000.0;
        if (rounded == Math.rint(rounded)) return String.valueOf((long) rounded);
        return String.valueOf(rounded);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.enableQualityHints(g2);
        RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 6f, 6f);
        g2.setColor(Theme.rgba(255, 255, 255, 0.03));
        g2.fill(shape);
        g2.setColor(focused ? Theme.rgba(255, 255, 255, 0.25) : Theme.LINE);
        g2.draw(shape);
        g2.dispose();
        super.paintComponent(g);
    }
}
