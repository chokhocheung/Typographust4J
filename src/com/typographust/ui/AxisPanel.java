package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.ui.widgets.DarkScrollBarUI;
import com.typographust.ui.widgets.FlatButton;
import com.typographust.ui.widgets.NoteBanner;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.geom.RoundRectangle2D;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.Scrollable;

/**
 * Left resizable sidebar managing variation axes, registered/custom axis creation, and validation notes.
 */
public final class AxisPanel extends JPanel {
    private final EditorState state;
    private final FlatButton addToggleBtn;
    private final JPanel addDrawer;
    private final JPanel presetRow;
    private final JTextField customTagInput;
    private final JPanel cardsList;
    private final JPanel issuesBox;
    private final Map<String, AxisCard> cardMap = new LinkedHashMap<>();
    private boolean adding;
    private String lastPresetSig = "";
    private String lastIssuesSig = "";

    public AxisPanel(EditorState state) {
        super(new BorderLayout());
        this.state = state;
        setBackground(Theme.PANEL);
        setPreferredSize(new Dimension(360, 0));
        setMinimumSize(new Dimension(240, 0));

        // Panel header
        JPanel hdr = new JPanel(new BorderLayout());
        hdr.setOpaque(false);
        hdr.setPreferredSize(new Dimension(0, 36));
        hdr.setBorder(BorderFactory.createEmptyBorder(0, 16, 0, 10));
        JLabel title = new JLabel("AXES");
        title.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        title.setForeground(Theme.FAINT);
        hdr.add(title, BorderLayout.WEST);

        addToggleBtn = new FlatButton("+", FlatButton.Variant.QUIET);
        addToggleBtn.setPreferredSize(new Dimension(26, 26));
        addToggleBtn.setToolTipText("Add axis");
        addToggleBtn.addActionListener(_ -> toggleAddDrawer());
        hdr.add(addToggleBtn, BorderLayout.EAST);

        // Collapsible AddAxis drawer
        addDrawer = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                Theme.enableQualityHints(g2);
                RoundRectangle2D r = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 12, 12);
                g2.setColor(Theme.rgba(255, 255, 255, 0.02));
                g2.fill(r);
                g2.setColor(Theme.LINE);
                g2.draw(r);
                g2.dispose();
            }
        };
        addDrawer.setOpaque(false);
        addDrawer.setLayout(new BoxLayout(addDrawer, BoxLayout.Y_AXIS));
        addDrawer.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        addDrawer.setVisible(false);

        presetRow = new JPanel(new WrapFlowLayout(FlowLayout.LEFT, 5, 5));
        presetRow.setOpaque(false);
        presetRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        addDrawer.add(presetRow);
        addDrawer.add(Box.createVerticalStrut(6));

        JPanel customRow = new JPanel(new BorderLayout(6, 0));
        customRow.setOpaque(false);
        customRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        customRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        customRow.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE),
                BorderFactory.createEmptyBorder(8, 0, 0, 0)));

        customTagInput = new JTextField();
        customTagInput.setPreferredSize(new Dimension(80, 28));
        customTagInput.setOpaque(true);
        customTagInput.setBackground(Theme.INPUT_BG);
        customTagInput.setForeground(Theme.TEXT);
        customTagInput.setCaretColor(Theme.TEXT);
        customTagInput.setFont(Theme.MONO_12);
        customTagInput.setToolTipText("4-char custom tag (must include an uppercase letter, e.g. TRML)");
        customTagInput.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.INPUT_BORDER),
                BorderFactory.createEmptyBorder(0, 8, 0, 8)));
        customRow.add(customTagInput, BorderLayout.WEST);

        FlatButton addCustomBtn = new FlatButton("Add custom", FlatButton.Variant.GHOST);
        addCustomBtn.addActionListener(_ -> {
            String raw = customTagInput.getText().trim();
            if (!raw.isEmpty()) {
                String tag = String.format("%-4s", raw.length() > 4 ? raw.substring(0, 4) : raw);
                state.addAxis(tag);
                customTagInput.setText("");
                adding = false;
                addToggleBtn.setText("+");
                addDrawer.setVisible(false);
            }
        });
        customRow.add(addCustomBtn, BorderLayout.CENTER);
        addDrawer.add(customRow);

        JPanel northWrap = new JPanel(new BorderLayout());
        northWrap.setOpaque(false);
        northWrap.add(hdr, BorderLayout.NORTH);
        JPanel drawerPad = new JPanel(new BorderLayout());
        drawerPad.setOpaque(false);
        drawerPad.setBorder(BorderFactory.createEmptyBorder(0, 12, 8, 12));
        drawerPad.add(addDrawer, BorderLayout.CENTER);
        northWrap.add(drawerPad, BorderLayout.CENTER);
        add(northWrap, BorderLayout.NORTH);

        // Scrollable stack of AxisCards + validation notes (tracks viewport width so content wraps/resizes cleanly)
        JPanel scrollContent = new ScrollableStackPanel();
        scrollContent.setBackground(Theme.PANEL);
        scrollContent.setLayout(new BoxLayout(scrollContent, BoxLayout.Y_AXIS));
        scrollContent.setBorder(BorderFactory.createEmptyBorder(0, 12, 16, 12));

        cardsList = new JPanel();
        cardsList.setOpaque(false);
        cardsList.setLayout(new BoxLayout(cardsList, BoxLayout.Y_AXIS));
        cardsList.setAlignmentX(Component.LEFT_ALIGNMENT);
        scrollContent.add(cardsList);

        issuesBox = new JPanel();
        issuesBox.setOpaque(false);
        issuesBox.setLayout(new BoxLayout(issuesBox, BoxLayout.Y_AXIS));
        issuesBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        scrollContent.add(Box.createVerticalStrut(8));
        scrollContent.add(issuesBox);

        JScrollPane scroll = new JScrollPane(scrollContent);
        scroll.setBorder(null);
        scroll.getViewport().setBackground(Theme.PANEL);
        scroll.getVerticalScrollBar().setUI(new DarkScrollBarUI());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        add(scroll, BorderLayout.CENTER);
    }

    public void updateSnapshot(EditorSnapshot snap) {
        List<AxisModels.AxisDef> axes = snap.axes();
        Set<String> usedTags = new HashSet<>();
        for (AxisModels.AxisDef a : axes) usedTags.add(a.tag());

        // Rebuild AddAxis preset buttons when used tag set changes
        String presetSig = String.join(",", usedTags.stream().sorted().toList());
        if (!presetSig.equals(lastPresetSig)) {
            lastPresetSig = presetSig;
            presetRow.removeAll();
            int avail = 0;
            for (AxisModels.RegisteredAxis r : AxisModels.REGISTERED_AXES) {
                if (usedTags.contains(r.tag())) continue;
                avail++;
                FlatButton btn = new FlatButton(r.tag() + " " + r.name(), FlatButton.Variant.GHOST);
                btn.setFont(Theme.MONO_11);
                btn.addActionListener(_ -> {
                    state.addAxis(r.tag());
                    adding = false;
                    addToggleBtn.setText("+");
                    addDrawer.setVisible(false);
                });
                presetRow.add(btn);
            }
            if (avail == 0) {
                JLabel done = new JLabel("All registered axes added.");
                done.setFont(Theme.SANS_11);
                done.setForeground(Theme.FAINT);
                presetRow.add(done);
            }
        }

        // Sync AxisCard instances preserving expand/edit state
        Set<String> liveIds = new HashSet<>();
        boolean structureChanged = axes.size() != cardMap.size();
        for (AxisModels.AxisDef a : axes) {
            liveIds.add(a.id());
            if (!cardMap.containsKey(a.id())) structureChanged = true;
        }
        cardMap.keySet().retainAll(liveIds);
        if (structureChanged) {
            cardsList.removeAll();
            for (AxisModels.AxisDef a : axes) {
                AxisCard card = cardMap.computeIfAbsent(a.id(), _ -> new AxisCard(state, a));
                cardsList.add(card);
                cardsList.add(Box.createVerticalStrut(6));
            }
        }
        for (AxisModels.AxisDef a : axes) {
            AxisCard card = cardMap.get(a.id());
            if (card != null) card.update(a, snap);
        }

        // Validation error notes
        String issuesSig = String.join("\n", snap.issues());
        if (!issuesSig.equals(lastIssuesSig)) {
            lastIssuesSig = issuesSig;
            issuesBox.removeAll();
            for (String issue : snap.issues()) {
                NoteBanner nb = new NoteBanner(NoteBanner.Tone.DANGER, issue);
                nb.setAlignmentX(Component.LEFT_ALIGNMENT);
                issuesBox.add(nb);
                issuesBox.add(Box.createVerticalStrut(6));
            }
        }

        revalidate();
        repaint();
    }

    private void toggleAddDrawer() {
        adding = !adding;
        addToggleBtn.setText(adding ? "×" : "+");
        addDrawer.setVisible(adding);
        revalidate();
        repaint();
    }

    /** Vertical panel that always matches the scroll viewport width so cards and notes resize smoothly. */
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

    /** {@link FlowLayout} that computes wrapped height correctly inside {@link BoxLayout}. */
    static final class WrapFlowLayout extends FlowLayout {
        WrapFlowLayout(int align, int hgap, int vgap) {
            super(align, hgap, vgap);
        }

        @Override
        public Dimension preferredLayoutSize(Container target) {
            return layoutSize(target, true);
        }

        @Override
        public Dimension minimumLayoutSize(Container target) {
            Dimension min = layoutSize(target, false);
            min.width = Math.max(0, min.width - (getHgap() + 1));
            return min;
        }

        private Dimension layoutSize(Container target, boolean preferred) {
            synchronized (target.getTreeLock()) {
                int targetWidth = target.getSize().width;
                if (targetWidth == 0) {
                    Container parent = target.getParent();
                    while (parent != null && parent.getSize().width == 0) {
                        parent = parent.getParent();
                    }
                    targetWidth = (parent != null && parent.getSize().width > 0) ? parent.getSize().width : 320;
                }
                Insets insets = target.getInsets();
                int hgap = getHgap();
                int vgap = getVgap();
                int maxWidth = Math.max(1, targetWidth - (insets.left + insets.right + hgap * 2));

                Dimension dim = new Dimension(0, 0);
                int rowWidth = 0;
                int rowHeight = 0;
                int nmembers = target.getComponentCount();
                for (int i = 0; i < nmembers; i++) {
                    Component m = target.getComponent(i);
                    if (!m.isVisible()) continue;
                    Dimension d = preferred ? m.getPreferredSize() : m.getMinimumSize();
                    if (rowWidth + d.width > maxWidth && rowWidth > 0) {
                        dim.width = Math.max(dim.width, rowWidth);
                        dim.height += rowHeight + vgap;
                        rowWidth = 0;
                        rowHeight = 0;
                    }
                    if (rowWidth != 0) rowWidth += hgap;
                    rowWidth += d.width;
                    rowHeight = Math.max(rowHeight, d.height);
                }
                dim.width = Math.max(dim.width, rowWidth);
                dim.height += rowHeight;
                dim.width += insets.left + insets.right + hgap * 2;
                dim.height += insets.top + insets.bottom + vgap * 2;
                return dim;
            }
        }
    }
}
