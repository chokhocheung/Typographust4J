package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import com.typographust.font.FaceRole;
import com.typographust.font.SourceFace;
import com.typographust.font.SourceFont;
import com.typographust.font.synthesis.StemMeasurer;
import com.typographust.ui.widgets.CardSlider;
import com.typographust.ui.widgets.DarkScrollBarUI;
import com.typographust.ui.widgets.FlatButton;
import com.typographust.ui.widgets.NoteBanner;
import com.typographust.ui.widgets.SegmentedToggle;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * Inspector card managing the uploaded font family: {@code Add} extra weights/italics,
 * {@code Replace}, default-face radio, master enable checkboxes, drawn-glyph coverage,
 * auto stem classification, and {@code Auto} / {@code Declared} / {@code Manual} weight override.
 */
public final class SourceCard extends JPanel {
    private final EditorState state;
    private final JLabel titleLabel;
    private final JPanel rolesList;
    private final JPanel kvList;
    private final SegmentedToggle<EditorSnapshot.WeightAnchorMode> anchorToggle;
    private final JPanel manualControls;
    private final CardSlider manualWeightSlider;
    private final SegmentedToggle<EditorSnapshot.WeightOverrideMode> overrideModeToggle;
    private final FlatButton overrideBtn;
    private final FlatButton resetBtn;
    private final JPanel notesBox;
    private int pendingManualWeight = 400;
    private EditorSnapshot.WeightOverrideMode pendingOverrideMode = EditorSnapshot.WeightOverrideMode.BAKE;
    private String lastRolesSig = "";
    private String lastMetaSig = "";
    private String lastNotesSig = "";
    private EditorSnapshot latest;

    public SourceCard(EditorState state) {
        super(new BorderLayout());
        this.state = state;
        setOpaque(false);
        setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel hdr = new JPanel(new BorderLayout());
        hdr.setOpaque(false);
        hdr.setPreferredSize(new Dimension(0, 36));
        hdr.setBorder(BorderFactory.createEmptyBorder(0, 16, 0, 10));

        titleLabel = new JLabel("SOURCES · 0");
        titleLabel.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        titleLabel.setForeground(Theme.FAINT);
        hdr.add(titleLabel, BorderLayout.WEST);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 4));
        actions.setOpaque(false);
        FlatButton addBtn = new FlatButton("Add", FlatButton.Variant.QUIET);
        addBtn.setToolTipText("Add weights or italics of this family");
        addBtn.addActionListener(_ -> browseMoreFiles());
        FlatButton replaceBtn = new FlatButton("Replace", FlatButton.Variant.QUIET);
        replaceBtn.setToolTipText("Start over with other fonts");
        replaceBtn.addActionListener(_ -> state.reset());
        actions.add(addBtn);
        actions.add(replaceBtn);
        hdr.add(actions, BorderLayout.EAST);
        add(hdr, BorderLayout.NORTH);

        JPanel content = new JPanel();
        content.setOpaque(false);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(0, 12, 14, 12));

        rolesList = new JPanel();
        rolesList.setOpaque(false);
        rolesList.setLayout(new BoxLayout(rolesList, BoxLayout.Y_AXIS));
        JScrollPane rolesScroll = new JScrollPane(rolesList);
        rolesScroll.setBorder(null);
        rolesScroll.setOpaque(false);
        rolesScroll.getViewport().setOpaque(false);
        rolesScroll.getVerticalScrollBar().setUI(new DarkScrollBarUI());
        rolesScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        rolesScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        rolesScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, 168));
        content.add(rolesScroll);
        content.add(Box.createVerticalStrut(8));

        kvList = new JPanel();
        kvList.setOpaque(false);
        kvList.setLayout(new BoxLayout(kvList, BoxLayout.Y_AXIS));
        kvList.setAlignmentX(Component.LEFT_ALIGNMENT);
        kvList.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE_SUBTLE),
                BorderFactory.createEmptyBorder(8, 4, 0, 4)));
        content.add(kvList);
        content.add(Box.createVerticalStrut(10));

        // Weight anchor mode override: Auto / Declared / Manual
        JPanel anchorPad = new JPanel();
        anchorPad.setOpaque(false);
        anchorPad.setLayout(new BoxLayout(anchorPad, BoxLayout.Y_AXIS));
        anchorPad.setAlignmentX(Component.LEFT_ALIGNMENT);
        anchorPad.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));

        JLabel anchorLbl = new JLabel("WEIGHT ANCHOR");
        anchorLbl.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        anchorLbl.setForeground(Theme.FAINT);
        anchorLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        anchorPad.add(anchorLbl);
        anchorPad.add(Box.createVerticalStrut(5));

        anchorToggle = new SegmentedToggle<>(
                List.of(
                        new SegmentedToggle.Option<>(EditorSnapshot.WeightAnchorMode.AUTO, "Auto"),
                        new SegmentedToggle.Option<>(EditorSnapshot.WeightAnchorMode.DECLARED, "Declared"),
                        new SegmentedToggle.Option<>(EditorSnapshot.WeightAnchorMode.MANUAL, "Manual")),
                EditorSnapshot.WeightAnchorMode.AUTO,
                mode -> {
                    int mw = latest != null ? latest.manualWeight() : 400;
                    EditorSnapshot.WeightOverrideMode om = latest != null
                            ? latest.weightOverrideMode()
                            : EditorSnapshot.WeightOverrideMode.BAKE;
                    pendingManualWeight = mw;
                    pendingOverrideMode = om;
                    state.setWeightAnchor(mode, mw, om);
                });
        anchorToggle.setAlignmentX(Component.LEFT_ALIGNMENT);
        anchorToggle.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        anchorPad.add(anchorToggle);

        manualControls = new JPanel();
        manualControls.setOpaque(false);
        manualControls.setLayout(new BoxLayout(manualControls, BoxLayout.Y_AXIS));
        manualControls.setAlignmentX(Component.LEFT_ALIGNMENT);
        manualControls.setVisible(false);

        manualWeightSlider = new CardSlider(
                null, "Manual weight", 400, 100, 900, 10, "", 400.0, true, true,
                v -> {
                    pendingManualWeight = (int) Math.round(v);
                    updateManualButtons();
                });
        manualWeightSlider.setAlignmentX(Component.LEFT_ALIGNMENT);
        manualWeightSlider.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        manualControls.add(Box.createVerticalStrut(6));
        manualControls.add(manualWeightSlider);
        manualControls.add(Box.createVerticalStrut(6));

        JLabel modeLbl = new JLabel("OVERRIDE MODE");
        modeLbl.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        modeLbl.setForeground(Theme.FAINT);
        modeLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        manualControls.add(modeLbl);
        manualControls.add(Box.createVerticalStrut(4));

        overrideModeToggle = new SegmentedToggle<>(
                List.of(
                        new SegmentedToggle.Option<>(EditorSnapshot.WeightOverrideMode.BAKE, "Bake glyf"),
                        new SegmentedToggle.Option<>(EditorSnapshot.WeightOverrideMode.REANCHOR, "Re-anchor")),
                EditorSnapshot.WeightOverrideMode.BAKE,
                om -> {
                    pendingOverrideMode = om;
                    updateManualButtons();
                });
        overrideModeToggle.setToolTipText(
                "Bake glyf: keep declared default weight and thicken/thin base outlines immediately. "
                        + "Re-anchor: keep base outlines untouched and move wght.def / OS/2 weight.");
        overrideModeToggle.setAlignmentX(Component.LEFT_ALIGNMENT);
        overrideModeToggle.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        manualControls.add(overrideModeToggle);
        manualControls.add(Box.createVerticalStrut(6));

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 2));
        btnRow.setOpaque(false);
        btnRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        btnRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));

        resetBtn = new FlatButton("Reset", FlatButton.Variant.QUIET);
        resetBtn.setToolTipText("Reset weight anchor back to initial auto measurement");
        resetBtn.addActionListener(_ -> state.resetWeightAnchor());

        overrideBtn = new FlatButton("Override", FlatButton.Variant.GHOST);
        overrideBtn.setToolTipText("Apply manual weight override and recalculate all synthetic masters");
        overrideBtn.addActionListener(_ ->
                state.setWeightAnchor(EditorSnapshot.WeightAnchorMode.MANUAL, pendingManualWeight, pendingOverrideMode));

        btnRow.add(resetBtn);
        btnRow.add(overrideBtn);
        manualControls.add(btnRow);
        anchorPad.add(manualControls);
        content.add(anchorPad);

        notesBox = new JPanel();
        notesBox.setOpaque(false);
        notesBox.setLayout(new BoxLayout(notesBox, BoxLayout.Y_AXIS));
        notesBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        notesBox.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        content.add(Box.createVerticalStrut(8));
        content.add(notesBox);

        add(content, BorderLayout.CENTER);
    }

    public void updateSnapshot(EditorSnapshot snap) {
        this.latest = snap;
        SourceFont src = snap.source();
        if (src == null) return;

        titleLabel.setText("SOURCES · " + snap.faces().size());

        // Rebuild family role rows when roles/match counts change
        StringBuilder rs = new StringBuilder();
        for (FaceRole r : src.roles()) {
            rs.append(r.id()).append(':').append(r.getClass().getSimpleName()).append(':').append(r.weight()).append(':');
            if (r instanceof FaceRole.Master m) rs.append(m.drawn());
            if (r instanceof FaceRole.Excluded x) rs.append(x.reason());
            rs.append(';');
        }
        String rolesSig = rs.toString();
        if (!rolesSig.equals(lastRolesSig)) {
            lastRolesSig = rolesSig;
            rebuildRoleRows(snap, src);
        }

        StemMeasurer.StemProfile prof = src.stemProfile();
        String metaSig = src.fileName() + "|" + src.shape().weight() + "|" + prof.kind() + "|" + src.metrics().numGlyphs();
        if (!metaSig.equals(lastMetaSig)) {
            lastMetaSig = metaSig;
            kvList.removeAll();
            addRow("Format", src.converted() ? src.format() + " → TrueType" : src.format());
            addRow("Glyphs", String.format("%,d", src.metrics().numGlyphs()));
            addRow("Units per em", String.valueOf(src.metrics().unitsPerEm()));
            addRow("Profile", prof.kind().displayName);
            addRow("Measured stem", Math.round(prof.transformStem()) + " u"
                    + (Math.abs(prof.minStroke() - prof.transformStem()) > 1.0
                    ? " (min " + Math.round(prof.minStroke()) + " u)" : ""));
            addRow("Declared / Auto", src.declaredWeight() + " / " + prof.measuredWeight());
            addRow("Default weight", String.valueOf(Math.round(src.shape().weight())));
        }

        boolean single = src.drawn().isEmpty();
        anchorToggle.setVisible(single);
        anchorToggle.setSelected(snap.weightAnchorMode());
        boolean showManual = single && snap.weightAnchorMode() == EditorSnapshot.WeightAnchorMode.MANUAL;
        if (showManual && !manualControls.isVisible()) {
            pendingManualWeight = snap.manualWeight();
            pendingOverrideMode = snap.weightOverrideMode();
            manualWeightSlider.setValue(pendingManualWeight);
            overrideModeToggle.setSelected(pendingOverrideMode);
        } else if (!showManual) {
            pendingManualWeight = snap.manualWeight();
            pendingOverrideMode = snap.weightOverrideMode();
            manualWeightSlider.setValue(pendingManualWeight);
            overrideModeToggle.setSelected(pendingOverrideMode);
        }
        manualControls.setVisible(showManual);
        updateManualButtons();

        StringBuilder ns = new StringBuilder();
        ns.append(src.weightMismatch()).append('|').append(src.isAlreadyVariable()).append('|')
                .append(snap.weightAnchorMode()).append('|').append(snap.weightOverrideMode()).append('|')
                .append(snap.manualWeight()).append('|').append(src.drawn().size()).append('|')
                .append(String.join("|", src.notes())).append('|').append(snap.loadError());
        String notesSig = ns.toString();
        if (!notesSig.equals(lastNotesSig)) {
            lastNotesSig = notesSig;
            notesBox.removeAll();
            if (snap.loadError() != null && !snap.loadError().isBlank()) {
                addNote(NoteBanner.Tone.DANGER, snap.loadError());
            }
            if (single && snap.weightAnchorMode() == EditorSnapshot.WeightAnchorMode.MANUAL) {
                if (snap.weightOverrideMode() == EditorSnapshot.WeightOverrideMode.BAKE) {
                    addNote(NoteBanner.Tone.MUTED,
                            "Bake glyf: default weight stays " + src.declaredWeight()
                                    + "; stroke offset from " + snap.manualWeight() + " → " + src.declaredWeight()
                                    + " is baked into base outlines.");
                } else {
                    addNote(NoteBanner.Tone.MUTED,
                            "Re-anchor: base outlines are unchanged; wght.def and OS/2 move to "
                                    + snap.manualWeight() + ".");
                }
            }
            if (src.weightMismatch() && snap.weightAnchorMode() == EditorSnapshot.WeightAnchorMode.AUTO) {
                addNote(NoteBanner.Tone.WARN,
                        "OS/2 declares weight " + src.declaredWeight() + ", but " + prof.kind().displayName
                                + " stems measure like " + prof.measuredWeight()
                                + ". Using measurement (override above if desired).");
            }
            for (String n : src.notes()) addNote(NoteBanner.Tone.WARN, n);
            if (src.isAlreadyVariable()) {
                addNote(NoteBanner.Tone.WARN,
                        "This font was already variable. Its default instance is used as the single master.");
            }
            if (!src.drawn().isEmpty()) {
                addNote(NoteBanner.Tone.MUTED,
                        "Outlines come from every source; kerning, features and names come from the default only.");
            }
        }
        revalidate();
        repaint();
    }

    private void updateManualButtons() {
        if (latest == null) return;
        boolean dirty = pendingManualWeight != latest.manualWeight()
                || pendingOverrideMode != latest.weightOverrideMode();
        overrideBtn.setEnabled(dirty);
        boolean modifiedFromAuto = latest.weightAnchorMode() != EditorSnapshot.WeightAnchorMode.AUTO;
        resetBtn.setEnabled(modifiedFromAuto || dirty);
    }

    private void rebuildRoleRows(EditorSnapshot snap, SourceFont src) {
        rolesList.removeAll();
        Map<String, SourceFace> byId = new HashMap<>();
        for (SourceFace f : snap.faces()) byId.put(f.id, f);

        boolean anyUpright = src.roles().stream()
                .anyMatch(r -> !(r instanceof FaceRole.Excluded) && !r.italic());
        boolean anyItalic = src.roles().stream()
                .anyMatch(r -> !(r instanceof FaceRole.Excluded) && r.italic());

        for (FaceRole role : src.roles()) {
            SourceFace face = byId.get(role.id());
            if (face == null) continue;
            boolean isDefault = role instanceof FaceRole.Default;
            boolean isExcluded = role instanceof FaceRole.Excluded;
            boolean canDefault = !isDefault && (!role.italic() || !anyUpright);

            JPanel row = new JPanel(new BorderLayout(6, 0));
            row.setOpaque(isDefault);
            if (isDefault) row.setBackground(Theme.ROW_ACTIVE_BG);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
            row.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 4));
            row.setToolTipText(face.fileName + " · " + face.format);

            // Default radio dot
            JPanel radio = new JPanel() {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    Theme.enableQualityHints(g2);
                    int cy = getHeight() / 2;
                    g2.setColor(isDefault ? Theme.rgba(255, 255, 255, 0.75) : Theme.rgba(255, 255, 255, 0.25));
                    g2.draw(new Ellipse2D.Float(1, cy - 6, 12, 12));
                    if (isDefault) {
                        g2.setColor(Theme.TEXT);
                        g2.fill(new Ellipse2D.Float(4, cy - 3, 6, 6));
                    }
                    g2.dispose();
                }
            };
            radio.setOpaque(false);
            radio.setPreferredSize(new Dimension(16, 16));
            if (canDefault) {
                radio.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                radio.setToolTipText("Make this the default source");
                radio.addMouseListener(new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        state.setDefaultFace(role.id());
                    }
                });
            }
            row.add(radio, BorderLayout.WEST);

            // Labels
            JPanel textStack = new JPanel();
            textStack.setOpaque(false);
            textStack.setLayout(new BoxLayout(textStack, BoxLayout.Y_AXIS));

            JLabel nameLbl = new JLabel(face.label());
            nameLbl.setFont(Theme.SANS_12);
            nameLbl.setForeground(isExcluded ? Theme.FAINT : Theme.TEXT);
            textStack.add(nameLbl);

            String sub;
            boolean lowCoverage = false;
            if (role instanceof FaceRole.Excluded x) {
                sub = x.reason();
            } else if (isDefault) {
                sub = "default · " + Math.round(role.weight()) + (role.italic() && anyItalic ? " italic" : "");
            } else if (role instanceof FaceRole.Master m) {
                double share = m.drawn() / (double) Math.max(1, m.total());
                lowCoverage = share < 0.9;
                sub = Math.round(m.weight()) + (m.italic() ? " italic" : "") + " · " + Math.round(share * 100) + "% drawn";
            } else {
                sub = "";
            }
            JLabel subLbl = new JLabel((lowCoverage ? "▲ " : "") + sub);
            subLbl.setFont(Theme.SANS_11);
            subLbl.setForeground(lowCoverage ? Theme.WARN : Theme.FAINT);
            textStack.add(subLbl);
            row.add(textStack, BorderLayout.CENTER);

            // Enable checkbox + remove button
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 4));
            right.setOpaque(false);
            if (!isDefault) {
                JCheckBox enableBox = new JCheckBox();
                enableBox.setOpaque(false);
                enableBox.setFocusPainted(false);
                enableBox.setSelected(role instanceof FaceRole.Master);
                boolean canToggle = !(role instanceof FaceRole.Excluded x) || "Turned off".equals(x.reason());
                enableBox.setEnabled(canToggle);
                enableBox.setToolTipText("Use as a master");
                enableBox.addActionListener(_ -> state.toggleFace(role.id()));
                right.add(enableBox);
            }
            JLabel rm = new JLabel("×");
            rm.setFont(Theme.SANS_12);
            rm.setForeground(Theme.FAINT);
            rm.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            rm.setToolTipText("Remove this file");
            rm.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) { rm.setForeground(Theme.DANGER); }

                @Override
                public void mouseExited(MouseEvent e) { rm.setForeground(Theme.FAINT); }

                @Override
                public void mousePressed(MouseEvent e) { state.removeFace(role.id()); }
            });
            right.add(rm);
            row.add(right, BorderLayout.EAST);

            rolesList.add(row);
            rolesList.add(Box.createVerticalStrut(2));
        }
        rolesList.revalidate();
        rolesList.repaint();
    }

    private void addRow(String key, String value) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        JLabel k = new JLabel(key);
        k.setFont(Theme.SANS_11);
        k.setForeground(Theme.FAINT);
        JLabel v = new JLabel(value);
        v.setFont(Theme.MONO_11);
        v.setForeground(Theme.MUTED);
        row.add(k, BorderLayout.WEST);
        row.add(v, BorderLayout.EAST);
        kvList.add(row);
    }

    private void addNote(NoteBanner.Tone tone, String text) {
        NoteBanner nb = new NoteBanner(tone, text);
        nb.setAlignmentX(Component.LEFT_ALIGNMENT);
        notesBox.add(nb);
        notesBox.add(Box.createVerticalStrut(6));
    }

    private void browseMoreFiles() {
        JFileChooser chooser = new JFileChooser();
        chooser.setMultiSelectionEnabled(true);
        chooser.setFileFilter(new FileNameExtensionFilter(
                "Font files (*.ttf, *.otf, *.woff, *.woff2, *.ttc, *.otc)",
                "ttf", "otf", "woff", "woff2", "ttc", "otc"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File[] files = chooser.getSelectedFiles();
            if (files != null && files.length > 0) {
                state.loadFiles(java.util.Arrays.stream(files).map(File::toPath).toList());
            }
        }
    }
}
