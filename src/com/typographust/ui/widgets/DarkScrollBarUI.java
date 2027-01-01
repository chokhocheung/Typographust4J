package com.typographust.ui.widgets;

import com.typographust.ui.Theme;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.RoundRectangle2D;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.plaf.basic.BasicScrollBarUI;

/**
 * Slim translucent dark scrollbar matching CSS {@code .scroll-thin}.
 */
public final class DarkScrollBarUI extends BasicScrollBarUI {
    private static final int SIZE = 8;

    @Override
    protected void configureScrollBarColors() {
        thumbColor = Theme.rgba(255, 255, 255, 0.14);
        trackColor = Theme.BG;
    }

    @Override
    protected JButton createDecreaseButton(int orientation) {
        return zeroButton();
    }

    @Override
    protected JButton createIncreaseButton(int orientation) {
        return zeroButton();
    }

    private static JButton zeroButton() {
        JButton b = new JButton();
        b.setPreferredSize(new Dimension(0, 0));
        b.setMinimumSize(new Dimension(0, 0));
        b.setMaximumSize(new Dimension(0, 0));
        return b;
    }

    @Override
    protected void paintTrack(Graphics g, JComponent c, Rectangle trackBounds) {
        g.setColor(c.getBackground());
        g.fillRect(trackBounds.x, trackBounds.y, trackBounds.width, trackBounds.height);
    }

    @Override
    protected void paintThumb(Graphics g, JComponent c, Rectangle thumbBounds) {
        if (thumbBounds.isEmpty() || !scrollbar.isEnabled()) return;
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.enableQualityHints(g2);
        g2.setColor(isThumbRollover() || isDragging
                ? Theme.rgba(255, 255, 255, 0.28)
                : Theme.rgba(255, 255, 255, 0.14));
        g2.fill(new RoundRectangle2D.Float(
                thumbBounds.x + 1, thumbBounds.y + 1,
                Math.max(2, thumbBounds.width - 2), Math.max(2, thumbBounds.height - 2), 8, 8));
        g2.dispose();
    }

    @Override
    public Dimension getPreferredSize(JComponent c) {
        return scrollbar.getOrientation() == java.awt.Adjustable.VERTICAL
                ? new Dimension(SIZE, 48)
                : new Dimension(48, SIZE);
    }
}
