package com.typographust.ui.widgets;

import com.typographust.ui.Theme;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.function.DoubleConsumer;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.Timer;

/**
 * Full-bleed card slider faithfully implementing {@code components/Slider.tsx}:
 * <ul>
 *   <li>Continuous dragging (even outside track bounds)</li>
 *   <li>Rubber-band over-drag past either end after a 20px dead zone (max 26px)</li>
 *   <li>Short click decile snap within ±3.5% zone with spring animation</li>
 *   <li>800ms press-and-hold on value text to enter exact inline editing</li>
 *   <li>Handle dodging when near label or value text</li>
 *   <li>Keyboard arrows (Shift ×10), Home/End, Enter, double-click reset (key-repeat-safe)</li>
 * </ul>
 */
public final class CardSlider extends JPanel {
    private static final int HANDLE_INSET = 9;
    private static final int HANDLE_MIN_LEFT = 6;
    private static final int DRAG_THRESHOLD = 4;
    private static final int EDIT_HOLD_MS = 800;
    private static final double SNAP_ZONE = 0.035;
    private static final double RUBBER_DEAD_ZONE = 20.0;
    private static final double RUBBER_MAX = 26.0;
    private static final double[] TICKS = {0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9};

    // Damped spring matching stiffness=420, damping=34, mass=0.7
    private static final double STIFFNESS = 420.0;
    private static final double DAMPING = 34.0;
    private static final double MASS = 0.7;

    private final String tag;
    private final String label;
    private final double min;
    private final double max;
    private final double step;
    private final int decimals;
    private final String suffix;
    private final Double resetTo;
    private final boolean clampInput;
    private final DoubleConsumer onChange;

    private double value;
    private double latestValue;
    private double pct;
    private double targetPct;
    private double pctVel;

    private double stretch;
    private double targetStretch;
    private double stretchVel;

    private double litAlpha;
    private double targetLit;

    private boolean hover;
    private boolean active;
    private boolean dragging;
    private int pressStartX;
    private Rectangle valueHitBounds = new Rectangle();
    private double labelEndX;
    private double valueStartX = Double.POSITIVE_INFINITY;

    private final Timer animTimer;
    private final Timer holdTimer;
    private JTextField editor;

    public CardSlider(
            String tag,
            String label,
            double value,
            double min,
            double max,
            double step,
            String suffix,
            Double resetTo,
            boolean compact,
            boolean clampInput,
            DoubleConsumer onChange) {
        super(null);
        this.tag = tag;
        this.label = label;
        this.min = min;
        this.max = max;
        this.step = step;
        this.decimals = decimalsOf(step);
        this.suffix = suffix != null ? suffix : "";
        this.resetTo = resetTo;
        this.clampInput = clampInput;
        this.onChange = onChange;

        this.value = value;
        this.latestValue = value;
        this.pct = toPct(value);
        this.targetPct = this.pct;

        setOpaque(false);
        setFocusable(true);
        setCursor(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR));
        int h = compact ? 32 : 38;
        setPreferredSize(new Dimension(240, h));
        setMinimumSize(new Dimension(160, h));

        this.animTimer = new Timer(16, _ -> stepSpring());
        this.holdTimer = new Timer(EDIT_HOLD_MS, _ -> startInlineEdit());
        this.holdTimer.setRepeats(false);

        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                hover = true;
                updateTargetLit();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hover = false;
                updateTargetLit();
            }

            @Override
            public void mousePressed(MouseEvent e) {
                if (editor != null) return;
                requestFocusInWindow();
                if (e.getClickCount() == 2 && resetTo != null) {
                    applyAndAnimate(resetTo);
                    return;
                }
                active = true;
                dragging = false;
                pressStartX = e.getX();
                updateTargetLit();
                if (valueHitBounds.contains(e.getPoint())) {
                    holdTimer.restart();
                }
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                if (editor != null || !active) return;
                if (!dragging && Math.abs(e.getX() - pressStartX) < DRAG_THRESHOLD) return;
                if (!dragging) {
                    dragging = true;
                    holdTimer.stop();
                }
                double rawPct = clamp01((double) e.getX() / Math.max(1, getWidth()));
                double next = quantize(min + rawPct * span(), true);
                pct = toPct(next);
                targetPct = pct;
                pctVel = 0;
                latestValue = next;
                CardSlider.this.value = next;
                onChange.accept(next);

                if (e.getX() < 0) {
                    stretch = -rubber(-e.getX());
                    targetStretch = stretch;
                } else if (e.getX() > getWidth()) {
                    stretch = rubber(e.getX() - getWidth());
                    targetStretch = stretch;
                } else {
                    stretch = 0;
                    targetStretch = 0;
                }
                stretchVel = 0;
                repaint();
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                holdTimer.stop();
                if (!active) return;
                if (!dragging) {
                    // Click: assist by snapping to nearest decile inside ±3.5% zone
                    double raw = clamp01((double) e.getX() / Math.max(1, getWidth()));
                    double decile = Math.round(raw * 10.0) / 10.0;
                    double snapped = Math.abs(raw - decile) <= SNAP_ZONE ? decile : raw;
                    double next = quantize(min + snapped * span(), true);
                    applyAndAnimate(next);
                }
                active = false;
                dragging = false;
                targetStretch = 0;
                updateTargetLit();
                ensureAnimating();
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);

        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (editor != null) return;
                double big = e.isShiftDown() ? 10.0 : 1.0;
                // Step from latestValue so fast key-repeat never drops updates
                double from = latestValue;
                Double next = switch (e.getKeyCode()) {
                    case KeyEvent.VK_LEFT, KeyEvent.VK_DOWN -> from - step * big;
                    case KeyEvent.VK_RIGHT, KeyEvent.VK_UP -> from + step * big;
                    case KeyEvent.VK_HOME -> min;
                    case KeyEvent.VK_END -> max;
                    case KeyEvent.VK_ENTER -> {
                        startInlineEdit();
                        yield null;
                    }
                    default -> null;
                };
                if (next == null) return;
                e.consume();
                double q = quantize(next, clampInput);
                applyAndAnimate(q);
            }
        });

        addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                repaint();
            }

            @Override
            public void focusLost(FocusEvent e) {
                repaint();
            }
        });
    }

    public void setValue(double v) {
        if (dragging || editor != null) return;
        this.value = v;
        this.latestValue = v;
        this.pct = toPct(v);
        this.targetPct = this.pct;
        this.pctVel = 0;
        repaint();
    }

    private void applyAndAnimate(double next) {
        latestValue = next;
        value = next;
        targetPct = toPct(next);
        onChange.accept(next);
        ensureAnimating();
    }

    private void startInlineEdit() {
        if (editor != null) return;
        active = false;
        dragging = false;
        JTextField tf = new JTextField(format(latestValue));
        tf.setFont(Theme.MONO_12);
        tf.setOpaque(true);
        tf.setForeground(Theme.TEXT);
        tf.setBackground(Theme.INPUT_BG_SLIDER_EDIT);
        tf.setCaretColor(Theme.TEXT);
        tf.setHorizontalAlignment(SwingConstants.RIGHT);
        tf.setBorder(null);
        int w = 74;
        int h = Math.max(18, getHeight() - 10);
        tf.setBounds(getWidth() - w - 10, (getHeight() - h) / 2, w, h);
        editor = tf;
        add(tf);
        tf.requestFocusInWindow();
        tf.selectAll();

        Runnable cancel = () -> {
            if (editor == null) return;
            remove(editor);
            editor = null;
            repaint();
            requestFocusInWindow();
        };
        Runnable commit = () -> {
            if (editor == null) return;
            String text = editor.getText().trim();
            remove(editor);
            editor = null;
            try {
                double parsed = Double.parseDouble(text);
                if (Double.isFinite(parsed)) {
                    applyAndAnimate(quantize(parsed, clampInput));
                }
            } catch (NumberFormatException ignored) {
            }
            repaint();
        };

        tf.addActionListener(_ -> commit.run());
        tf.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                commit.run();
            }
        });
        tf.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) cancel.run();
            }
        });
        repaint();
    }

    private void updateTargetLit() {
        targetLit = (hover || active) ? 1.0 : 0.0;
        ensureAnimating();
    }

    private void ensureAnimating() {
        if (!animTimer.isRunning()) animTimer.start();
    }

    private void stepSpring() {
        double dt = 0.016;
        // Spring for pct
        double fPct = STIFFNESS * (targetPct - pct) - DAMPING * pctVel;
        pctVel += (fPct / MASS) * dt;
        pct += pctVel * dt;
        if (Math.abs(targetPct - pct) < 0.0005 && Math.abs(pctVel) < 0.001) {
            pct = targetPct;
            pctVel = 0;
        }

        // Spring for rubber stretch
        double fStr = STIFFNESS * (targetStretch - stretch) - DAMPING * stretchVel;
        stretchVel += (fStr / MASS) * dt;
        stretch += stretchVel * dt;
        if (Math.abs(targetStretch - stretch) < 0.05 && Math.abs(stretchVel) < 0.2) {
            stretch = targetStretch;
            stretchVel = 0;
        }

        // Smooth fade for hover/ticks
        litAlpha += (targetLit - litAlpha) * 0.28;
        if (Math.abs(targetLit - litAlpha) < 0.01) litAlpha = targetLit;

        repaint();

        if (pct == targetPct && pctVel == 0
                && stretch == targetStretch && stretchVel == 0
                && litAlpha == targetLit) {
            animTimer.stop();
        }
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.enableQualityHints(g2);

        int w = getWidth();
        int h = getHeight();
        float drawX = (float) (stretch < 0 ? Math.max(-6, stretch * 0.25) : 0);
        float drawW = (float) (w + Math.min(6, Math.abs(stretch) * 0.25));

        RoundRectangle2D card = new RoundRectangle2D.Float(drawX + 0.5f, 0.5f, drawW - 1f, h - 1f, 8f, 8f);
        g2.setColor(blend(Theme.SURFACE_IDLE, Theme.SURFACE_HOVER, litAlpha));
        g2.fill(card);

        // Clip progress fill inside rounded card
        Shape oldClip = g2.getClip();
        g2.clip(card);

        float fillW = (float) (clamp01(pct) * drawW);
        g2.setColor(blend(Theme.FILL_IDLE, Theme.FILL_LIT, litAlpha));
        g2.fillRect(Math.round(drawX), 0, Math.round(fillW), h);

        // Decile ticks (visible when hovered/active)
        if (litAlpha > 0.02) {
            g2.setColor(Theme.rgba(255, 255, 255, 0.14 * litAlpha));
            int tickY = (h - 8) / 2;
            for (double t : TICKS) {
                int tx = Math.round(drawX + (float) (t * drawW));
                g2.fillRect(tx, tickY, 1, 8);
            }
        }

        // Handle bar with text dodging
        if (litAlpha > 0.02) {
            double hx = Math.max(HANDLE_MIN_LEFT, clamp01(pct) * w - HANDLE_INSET);
            boolean dodging = hx < labelEndX + 6 || hx > valueStartX - 6;
            double alpha = litAlpha * (dodging ? 0.2 : 0.85);
            float hw = dodging ? 1.5f : 3f;
            float hh = dodging ? 10f : 16f;
            g2.setColor(Theme.rgba(255, 255, 255, alpha));
            g2.fill(new RoundRectangle2D.Float((float) hx, (h - hh) / 2f, hw, hh, 3f, 3f));
        }

        g2.setClip(oldClip);

        // Border (brighter on hover or focus)
        g2.setColor(hasFocus()
                ? Theme.rgba(255, 255, 255, 0.30)
                : blend(Theme.LINE, Theme.LINE_STRONG, litAlpha));
        g2.draw(card);

        // Tag + Label on left
        int padX = 12;
        float textX = padX;
        if (tag != null && !tag.isEmpty()) {
            g2.setFont(Theme.MONO_11);
            FontMetrics tfm = g2.getFontMetrics();
            g2.setColor(Theme.FAINT);
            int ty = (h - tfm.getHeight()) / 2 + tfm.getAscent();
            g2.drawString(tag, textX, ty);
            textX += tfm.stringWidth(tag) + 6;
        }
        g2.setFont(Theme.SANS_12);
        FontMetrics lfm = g2.getFontMetrics();
        g2.setColor(Theme.MUTED);
        int ly = (h - lfm.getHeight()) / 2 + lfm.getAscent();
        g2.drawString(label, textX, ly);
        labelEndX = textX + lfm.stringWidth(label);

        // Value + suffix on right
        if (editor == null) {
            String valText = format(value) + suffix;
            g2.setFont(Theme.MONO_12);
            FontMetrics vfm = g2.getFontMetrics();
            int vw = vfm.stringWidth(valText);
            int vx = w - padX - vw;
            int vy = (h - vfm.getHeight()) / 2 + vfm.getAscent();
            g2.setColor(Theme.TEXT);
            g2.drawString(valText, vx, vy);
            valueStartX = vx;
            valueHitBounds = new Rectangle(vx - 6, 0, vw + 14, h);
        }

        g2.dispose();
    }

    private double span() {
        return (max - min) == 0 ? 1.0 : (max - min);
    }

    private double toPct(double v) {
        return clamp01((v - min) / span());
    }

    private double quantize(double raw, boolean clamp) {
        double snapped = Math.round(raw / step) * step;
        double bounded = clamp ? Math.clamp(snapped, min, max) : snapped;
        double factor = Math.pow(10, decimals);
        return Math.round(bounded * factor) / factor;
    }

    private static double rubber(double distance) {
        double past = distance - RUBBER_DEAD_ZONE;
        if (past <= 0) return 0;
        return Math.min(RUBBER_MAX, (past * 0.5) / (1.0 + past / 220.0));
    }

    private static double clamp01(double v) {
        return Math.clamp(v, 0.0, 1.0);
    }

    private static int decimalsOf(double step) {
        if (!Double.isFinite(step) || step <= 0) return 0;
        String s = Double.toString(step);
        int dot = s.indexOf('.');
        if (dot < 0) return 0;
        String frac = s.substring(dot + 1).replaceAll("0+$", "");
        return frac.length();
    }

    private String format(double v) {
        if (decimals <= 0) return String.valueOf(Math.round(v));
        String s = String.format("%." + decimals + "f", v);
        return s.replaceAll("(\\.\\d*?)0+$", "$1").replaceAll("\\.$", "");
    }

    private static Color blend(Color a, Color b, double t) {
        double k = clamp01(t);
        int r = Math.toIntExact(Math.round(a.getRed() + (b.getRed() - a.getRed()) * k));
        int g = Math.toIntExact(Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * k));
        int bl = Math.toIntExact(Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * k));
        int al = Math.toIntExact(Math.round(a.getAlpha() + (b.getAlpha() - a.getAlpha()) * k));
        return new Color(r, g, bl, al);
    }
}
