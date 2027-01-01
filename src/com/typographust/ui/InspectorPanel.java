package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import com.typographust.ui.widgets.DarkScrollBarUI;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Rectangle;
import javax.swing.BoxLayout;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Scrollable;

/**
 * Right scrollable inspector sidebar (default 360px, user-resizable) hosting {@link SourceCard},
 * {@link NumbersCard}, {@link InstanceListCard}, and {@link ExportCard}.
 */
public final class InspectorPanel extends JPanel {
    private final SourceCard sourceCard;
    private final NumbersCard numbersCard;
    private final InstanceListCard instanceCard;
    private final ExportCard exportCard;

    public InspectorPanel(EditorState state) {
        super(new BorderLayout());
        setBackground(Theme.PANEL);
        setPreferredSize(new Dimension(360, 0));
        setMinimumSize(new Dimension(280, 0));

        // Track viewport width so cards always fill the sidebar cleanly without horizontal clipping
        JPanel stack = new ScrollableStackPanel();
        stack.setBackground(Theme.PANEL);
        stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));

        sourceCard = new SourceCard(state);
        numbersCard = new NumbersCard(state);
        instanceCard = new InstanceListCard(state);
        exportCard = new ExportCard(state);

        stack.add(sourceCard);
        stack.add(separator());
        stack.add(numbersCard);
        stack.add(separator());
        stack.add(instanceCard);

        JScrollPane scroll = new JScrollPane(stack);
        scroll.setBorder(null);
        scroll.getViewport().setBackground(Theme.PANEL);
        scroll.getVerticalScrollBar().setUI(new DarkScrollBarUI());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        add(scroll, BorderLayout.CENTER);

        // Pin ExportCard at the bottom so Download .ttf and Statics .zip are always visible without scrolling
        JPanel exportWrap = new JPanel(new BorderLayout());
        exportWrap.setOpaque(false);
        exportWrap.add(separator(), BorderLayout.NORTH);
        exportWrap.add(exportCard, BorderLayout.CENTER);
        add(exportWrap, BorderLayout.SOUTH);
    }

    public void updateSnapshot(EditorSnapshot snap) {
        sourceCard.updateSnapshot(snap);
        numbersCard.updateSnapshot(snap);
        instanceCard.updateSnapshot(snap);
        exportCard.updateSnapshot(snap);
    }

    private static JPanel separator() {
        JPanel sep = new JPanel();
        sep.setOpaque(true);
        sep.setBackground(Theme.LINE_SOLID);
        sep.setAlignmentX(Component.LEFT_ALIGNMENT);
        sep.setPreferredSize(new Dimension(0, 1));
        sep.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        return sep;
    }

    private static final class ScrollableStackPanel extends JPanel implements Scrollable {
        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 16;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            return Math.max(32, visibleRect.height - 24);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }
}
