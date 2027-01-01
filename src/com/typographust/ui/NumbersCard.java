package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import com.typographust.font.synthesis.FigurePlanner;
import com.typographust.ui.widgets.CardSlider;
import com.typographust.ui.widgets.NoteBanner;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;

/**
 * Inspector card configuring tabular ({@code tnum}) / proportional ({@code pnum}) figure generation.
 */
public final class NumbersCard extends JPanel {
    private final EditorState state;
    private final JLabel defaultVal;
    private final JLabel hasVal;
    private final JCheckBox enableBox;
    private CardSlider widthSlider;
    private final NoteBanner statusNote;
    private final JLabel descLabel;
    private EditorSnapshot latest;
    private int lastMinW = -1;
    private int lastMaxW = -1;
    private int lastWidest = -1;

    public NumbersCard(EditorState state) {
        super(new BorderLayout());
        this.state = state;
        setOpaque(false);
        setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel hdr = new JPanel(new BorderLayout());
        hdr.setOpaque(false);
        hdr.setPreferredSize(new Dimension(0, 36));
        hdr.setBorder(BorderFactory.createEmptyBorder(0, 16, 0, 16));
        JLabel title = new JLabel("NUMBERS");
        title.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        title.setForeground(Theme.FAINT);
        hdr.add(title, BorderLayout.WEST);
        add(hdr, BorderLayout.NORTH);

        JPanel content = new JPanel();
        content.setOpaque(false);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(0, 16, 14, 16));

        defaultVal = addRow(content, "Default figures");
        content.add(Box.createVerticalStrut(4));
        hasVal = addRow(content, "Source has");
        content.add(Box.createVerticalStrut(8));

        statusNote = new NoteBanner(NoteBanner.Tone.MUTED, "");
        statusNote.setAlignmentX(Component.LEFT_ALIGNMENT);
        statusNote.setVisible(false);
        content.add(statusNote);

        enableBox = new JCheckBox();
        enableBox.setOpaque(false);
        enableBox.setFocusPainted(false);
        enableBox.setFont(Theme.SANS_12);
        enableBox.setForeground(Theme.TEXT);
        enableBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        enableBox.addActionListener(_ -> {
            if (latest != null) {
                state.setFigures(latest.figures().withEnabled(enableBox.isSelected()));
            }
        });
        content.add(enableBox);
        content.add(Box.createVerticalStrut(6));

        widthSlider = new CardSlider(
                null, "Tabular width", 600, 100, 1200, 1, "u", 600.0, true, true,
                v -> {
                    if (latest != null) {
                        state.setFigures(latest.figures().withTabularWidth((int) Math.round(v)));
                    }
                });
        widthSlider.setAlignmentX(Component.LEFT_ALIGNMENT);
        widthSlider.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        widthSlider.setVisible(false);
        content.add(widthSlider);
        content.add(Box.createVerticalStrut(6));

        descLabel = new JLabel();
        descLabel.setFont(Theme.SANS_11);
        descLabel.setForeground(Theme.FAINT);
        descLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(descLabel);

        add(content, BorderLayout.CENTER);
    }

    public void updateSnapshot(EditorSnapshot snap) {
        this.latest = snap;
        FigurePlanner.FigureInfo info = snap.figureInfo();
        if (info == null) return;

        defaultVal.setText(info.digits() == null ? "—" : (info.tabular() ? "Tabular" : "Proportional"));
        List<String> tags = List.of("tnum", "pnum").stream().filter(t -> info.features().contains(t)).toList();
        hasVal.setText(tags.isEmpty() ? "no tnum / pnum" : String.join(" · ", tags));

        if (info.digits() == null) {
            statusNote.setVisible(true);
            statusNote.setText("This font does not map all ten digits (0–9), so there are no figures to re-space.");
            enableBox.setVisible(false);
            widthSlider.setVisible(false);
            descLabel.setVisible(false);
            return;
        }
        if (info.generates() == null) {
            statusNote.setVisible(true);
            statusNote.setText("Both spacings (tnum & pnum) are already present in this font.");
            enableBox.setVisible(false);
            widthSlider.setVisible(false);
            descLabel.setVisible(false);
            return;
        }

        statusNote.setVisible(false);
        boolean genTabular = info.generates() == FigurePlanner.FigureKind.TABULAR;
        enableBox.setVisible(true);
        enableBox.setText(genTabular ? "Add tabular figures (tnum)" : "Add proportional figures (pnum)");
        enableBox.setSelected(snap.figures().enabled());

        boolean showWidth = snap.figures().enabled() && genTabular;
        widthSlider.setVisible(showWidth);
        if (showWidth) {
            int minW = info.minWidth();
            int maxW = Math.max((int) Math.round(info.widest() * 1.5), minW + 1);
            int curW = snap.figures().tabularWidth() != null ? snap.figures().tabularWidth() : info.widest();
            if (minW != lastMinW || maxW != lastMaxW || info.widest() != lastWidest) {
                lastMinW = minW;
                lastMaxW = maxW;
                lastWidest = info.widest();
                // Recreate slider bounds cleanly if source font changed
                Container parent = widthSlider.getParent();
                if (parent != null) {
                    int idx = parent.getComponentZOrder(widthSlider);
                    parent.remove(widthSlider);
                    CardSlider fresh = new CardSlider(
                            null, "Tabular width", curW, minW, maxW, 1, "u", (double) info.widest(), true, true,
                            v -> {
                                if (latest != null) {
                                    state.setFigures(latest.figures().withTabularWidth((int) Math.round(v)));
                                }
                            });
                    fresh.setAlignmentX(Component.LEFT_ALIGNMENT);
                    fresh.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
                    parent.add(fresh, idx);
                    this.widthSlider = fresh;
                    parent.revalidate();
                    return;
                }
            }
            widthSlider.setValue(curW);
        }

        descLabel.setVisible(true);
        descLabel.setText(genTabular
                ? "<html>Every digit gets the same advance, centred optically so columns line up.</html>"
                : "<html>Tightens loose sidebearings (e.g. '1') to fit digit shapes.</html>");
    }

    private static JLabel addRow(JPanel parent, String key) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));
        JLabel k = new JLabel(key);
        k.setFont(Theme.SANS_11);
        k.setForeground(Theme.FAINT);
        JLabel v = new JLabel("—");
        v.setFont(Theme.MONO_11);
        v.setForeground(Theme.MUTED);
        row.add(k, BorderLayout.WEST);
        row.add(v, BorderLayout.EAST);
        parent.add(row);
        return v;
    }
}
