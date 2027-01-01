package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.prefs.Preferences;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.border.Border;
import javax.swing.plaf.basic.BasicSplitPaneDivider;
import javax.swing.plaf.basic.BasicSplitPaneUI;

/**
 * Complete three-column editor shell matching {@code components/Editor.tsx}:
 * <ul>
 *   <li>NORTH: {@link HeaderBar} (48px)</li>
 *   <li>WEST: {@link AxisPanel} (resizable, default 360px, remembered)</li>
 *   <li>CENTER: {@link PreviewPanel} (flex-1)</li>
 *   <li>EAST: {@link InspectorPanel} (resizable, default 360px, remembered)</li>
 * </ul>
 */
public final class EditorPanel extends JPanel {
    private static final int DEFAULT_LEFT_WIDTH = 360;
    private static final int MIN_LEFT_WIDTH = 240;
    private static final int MIN_PREVIEW_WIDTH = 360;
    private static final int DEFAULT_RIGHT_WIDTH = 360;
    private static final int MIN_RIGHT_WIDTH = 280;
    private static final int DIVIDER_SIZE = 5;

    private static final String PREF_LEFT_W = "leftSidebarWidth";
    private static final String PREF_RIGHT_W = "rightSidebarWidth";
    private static final Preferences PREFS = Preferences.userNodeForPackage(EditorPanel.class);

    private final HeaderBar headerBar;
    private final AxisPanel axisPanel;
    private final PreviewPanel previewPanel;
    private final InspectorPanel inspectorPanel;
    private final JSplitPane leftSplit;
    private final JSplitPane mainSplit;
    private boolean initializedDividers;
    private int desiredLeftWidth;
    private int desiredRightWidth;

    public EditorPanel(EditorState state) {
        super(new BorderLayout());
        setBackground(Theme.BG);
        headerBar = new HeaderBar(state);
        axisPanel = new AxisPanel(state);
        previewPanel = new PreviewPanel(state);
        inspectorPanel = new InspectorPanel(state);

        desiredLeftWidth = Math.max(MIN_LEFT_WIDTH, PREFS.getInt(PREF_LEFT_W, DEFAULT_LEFT_WIDTH));
        desiredRightWidth = Math.max(MIN_RIGHT_WIDTH, PREFS.getInt(PREF_RIGHT_W, DEFAULT_RIGHT_WIDTH));

        axisPanel.setMinimumSize(new Dimension(MIN_LEFT_WIDTH, 0));
        axisPanel.setPreferredSize(new Dimension(desiredLeftWidth, 0));
        previewPanel.setMinimumSize(new Dimension(MIN_PREVIEW_WIDTH, 0));
        inspectorPanel.setMinimumSize(new Dimension(MIN_RIGHT_WIDTH, 0));
        inspectorPanel.setPreferredSize(new Dimension(desiredRightWidth, 0));

        leftSplit = createDarkSplitPane(axisPanel, previewPanel, 0.0);
        leftSplit.setDividerLocation(desiredLeftWidth);

        mainSplit = createDarkSplitPane(leftSplit, inspectorPanel, 1.0);

        // Apply saved right-sidebar width reliably on first layout (after CardLayout shows editor)
        mainSplit.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                int totalW = mainSplit.getWidth();
                if (!initializedDividers && totalW > MIN_LEFT_WIDTH + MIN_PREVIEW_WIDTH + MIN_RIGHT_WIDTH) {
                    initializedDividers = true;
                    int maxRight = totalW - MIN_LEFT_WIDTH - MIN_PREVIEW_WIDTH - DIVIDER_SIZE * 2;
                    int rightW = Math.clamp(desiredRightWidth, MIN_RIGHT_WIDTH, Math.max(MIN_RIGHT_WIDTH, maxRight));
                    mainSplit.setDividerLocation(totalW - rightW - DIVIDER_SIZE);
                    leftSplit.setDividerLocation(Math.clamp(desiredLeftWidth, MIN_LEFT_WIDTH, Math.max(MIN_LEFT_WIDTH, totalW - rightW - MIN_PREVIEW_WIDTH - DIVIDER_SIZE * 2)));
                }
            }
        });

        // Persist user-dragged divider widths across launches
        leftSplit.addPropertyChangeListener(JSplitPane.DIVIDER_LOCATION_PROPERTY, _ -> {
            if (!initializedDividers) return;
            int loc = leftSplit.getDividerLocation();
            if (loc >= MIN_LEFT_WIDTH) {
                desiredLeftWidth = loc;
                PREFS.putInt(PREF_LEFT_W, loc);
            }
        });
        mainSplit.addPropertyChangeListener(JSplitPane.DIVIDER_LOCATION_PROPERTY, _ -> {
            if (!initializedDividers) return;
            int totalW = mainSplit.getWidth();
            int rightW = totalW - mainSplit.getDividerLocation() - DIVIDER_SIZE;
            if (rightW >= MIN_RIGHT_WIDTH && totalW > 0) {
                desiredRightWidth = rightW;
                PREFS.putInt(PREF_RIGHT_W, rightW);
            }
        });

        add(headerBar, BorderLayout.NORTH);
        add(mainSplit, BorderLayout.CENTER);
    }

    /** Exposed for tests / programmatic layout adjustments. */
    public int leftDividerLocation() {
        return leftSplit.getDividerLocation();
    }

    public void setLeftDividerLocation(int px) {
        desiredLeftWidth = px;
        leftSplit.setDividerLocation(px);
    }

    public int rightPanelWidth() {
        return mainSplit.getWidth() - mainSplit.getDividerLocation() - DIVIDER_SIZE;
    }

    public void setRightPanelWidth(int px) {
        desiredRightWidth = px;
        int totalW = mainSplit.getWidth();
        if (totalW > px + DIVIDER_SIZE) {
            mainSplit.setDividerLocation(totalW - px - DIVIDER_SIZE);
        }
    }

    private static JSplitPane createDarkSplitPane(java.awt.Component left, java.awt.Component right, double resizeWeight) {
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setBorder(null);
        split.setOpaque(true);
        split.setBackground(Theme.BG);
        split.setContinuousLayout(true);
        split.setDividerSize(DIVIDER_SIZE);
        split.setResizeWeight(resizeWeight);
        split.setUI(new DarkSplitPaneUI());
        return split;
    }

    public void updateSnapshot(EditorSnapshot snap) {
        headerBar.updateSnapshot(snap);
        axisPanel.updateSnapshot(snap);
        previewPanel.updateSnapshot(snap);
        inspectorPanel.updateSnapshot(snap);
    }

    /** Minimal dark split-pane divider with subtle 1px hairline and hover highlight. */
    private static final class DarkSplitPaneUI extends BasicSplitPaneUI {
        @Override
        public BasicSplitPaneDivider createDefaultDivider() {
            return new BasicSplitPaneDivider(this) {
                private boolean hovered;

                {
                    setBackground(Theme.BG);
                    setCursor(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR));
                    addMouseListener(new MouseAdapter() {
                        @Override
                        public void mouseEntered(MouseEvent e) {
                            hovered = true;
                            repaint();
                        }

                        @Override
                        public void mouseExited(MouseEvent e) {
                            hovered = false;
                            repaint();
                        }
                    });
                }

                @Override
                public void setBorder(Border b) {
                    // Remove default 3D beveled divider border
                }

                @Override
                public void paint(Graphics g) {
                    int w = getWidth();
                    int h = getHeight();
                    g.setColor(Theme.PANEL);
                    g.fillRect(0, 0, w / 2, h);
                    g.setColor(Theme.BG);
                    g.fillRect(w / 2, 0, w - w / 2, h);

                    Color lineColor = hovered ? Theme.rgba(255, 255, 255, 0.24) : Theme.LINE_SUBTLE;
                    g.setColor(lineColor);
                    g.fillRect(w / 2, 0, hovered ? 2 : 1, h);

                    if (hovered) {
                        g.setColor(Theme.rgba(255, 255, 255, 0.45));
                        int gripH = 28;
                        g.fillRect(w / 2, (h - gripH) / 2, 2, gripH);
                    }
                }
            };
        }
    }
}
