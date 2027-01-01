package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.synthesis.Deformation;
import com.typographust.ui.widgets.CardSlider;
import com.typographust.ui.widgets.FlatButton;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;

/**
 * Collapsible accordion card for a single variation axis, including its range sliders,
 * per-position master chips, strain warnings, and 8-parameter {@link Deformation} editor.
 */
public final class AxisCard extends JPanel {
    private record RangeSpec(double lo, double hi, double step) {}

    private final EditorState state;
    private final String axisId;
    private AxisModels.AxisDef axis;
    private boolean selected;
    private String selectedStopId;

    private final JLabel tagBadge;
    private final JLabel nameLabel;
    private final JLabel rangeLabel;
    private final JLabel chevron;
    private final JPanel body;

    private final JTextField nameInput;
    private final JTextField tagInput;
    private final CardSlider minSlider;
    private final CardSlider defSlider;
    private final CardSlider maxSlider;
    private final JPanel chipsRow;
    private final FlatButton pruneStopsBtn;
    private final JTextArea italNote;
    private final JTextArea strainNote;
    private final JPanel stopEditorWrap;
    private final JCheckBox hiddenBox;

    private boolean editingName;
    private boolean editingTag;
    private String lastChipSig = "";
    private String lastStopEditorId;
    private CardSlider posSlider;
    private CardSlider[] defSliders;

    public AxisCard(EditorState state, AxisModels.AxisDef initial) {
        super(new BorderLayout());
        this.state = state;
        this.axisId = initial.id();
        this.axis = initial;
        this.selectedStopId = initial.stops().isEmpty() ? null : initial.stops().getLast().id();
        setOpaque(false);
        setAlignmentX(Component.LEFT_ALIGNMENT);

        // --- Header row ---
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        header.setBorder(BorderFactory.createEmptyBorder(9, 10, 9, 10));
        header.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        JPanel leftHdr = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        leftHdr.setOpaque(false);
        tagBadge = new JLabel(initial.tag().trim()) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                Theme.enableQualityHints(g2);
                g2.setColor(Theme.rgba(255, 255, 255, 0.07));
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 5, 5));
                g2.dispose();
                super.paintComponent(g);
            }
        };
        tagBadge.setFont(Theme.MONO_10);
        tagBadge.setForeground(Theme.MUTED);
        tagBadge.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        leftHdr.add(tagBadge);

        nameLabel = new JLabel(initial.name());
        nameLabel.setFont(Theme.SANS_13);
        nameLabel.setForeground(Theme.TEXT);
        leftHdr.add(nameLabel);
        header.add(leftHdr, BorderLayout.CENTER);

        JPanel rightHdr = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        rightHdr.setOpaque(false);
        rangeLabel = new JLabel();
        rangeLabel.setFont(Theme.MONO_10);
        rangeLabel.setForeground(Theme.FAINT);
        rightHdr.add(rangeLabel);

        chevron = new JLabel("›");
        chevron.setFont(Theme.SANS_13);
        chevron.setForeground(Theme.FAINT);
        rightHdr.add(chevron);
        header.add(rightHdr, BorderLayout.EAST);

        MouseAdapter toggle = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                state.selectAxis(selected ? null : axisId);
            }
        };
        header.addMouseListener(toggle);
        leftHdr.addMouseListener(toggle);
        rightHdr.addMouseListener(toggle);
        // Header row: use GridBag/BorderLayout properly so range badge never clips name
        add(header, BorderLayout.NORTH);

        // --- Collapsible body ---
        body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE),
                BorderFactory.createEmptyBorder(10, 10, 10, 10)));

        // Name + Tag fields
        JPanel nameRow = new JPanel(new BorderLayout(6, 0));
        nameRow.setOpaque(false);
        nameRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        nameRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));

        nameInput = styledField(initial.name(), false);
        nameInput.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) { editingName = true; }

            @Override
            public void focusLost(FocusEvent e) {
                editingName = false;
                if (!nameInput.getText().equals(axis.name())) {
                    state.updateAxis(axisId, nameInput.getText(), null, null, null, null, null);
                }
            }
        });
        nameInput.addActionListener(_ -> {
            state.updateAxis(axisId, nameInput.getText(), null, null, null, null, null);
            nameInput.transferFocus();
        });
        nameRow.add(nameInput, BorderLayout.CENTER);

        tagInput = styledField(initial.tag(), true);
        tagInput.setPreferredSize(new Dimension(64, 30));
        tagInput.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) { editingTag = true; }

            @Override
            public void focusLost(FocusEvent e) {
                editingTag = false;
                String t = trimTo4(tagInput.getText());
                if (!t.equals(axis.tag())) {
                    state.updateAxis(axisId, null, t, null, null, null, null);
                }
            }
        });
        tagInput.addActionListener(_ -> {
            state.updateAxis(axisId, null, trimTo4(tagInput.getText()), null, null, null, null);
            tagInput.transferFocus();
        });
        nameRow.add(tagInput, BorderLayout.EAST);
        body.add(nameRow);
        body.add(Box.createVerticalStrut(10));

        // Min / Default / Max sliders
        RangeSpec range = axisRange(initial);
        minSlider = compactSlider("Minimum", initial.min(), range.lo(), range.hi(), range.step(), "", null, false,
                v -> state.updateAxis(axisId, null, null, v, null, null, null));
        defSlider = compactSlider("Default", initial.def(), range.lo(), range.hi(), range.step(), "", null, false,
                v -> state.updateAxis(axisId, null, null, null, v, null, null));
        maxSlider = compactSlider("Maximum", initial.max(), range.lo(), range.hi(), range.step(), "", null, false,
                v -> state.updateAxis(axisId, null, null, null, null, v, null));
        body.add(minSlider);
        body.add(Box.createVerticalStrut(4));
        body.add(defSlider);
        body.add(Box.createVerticalStrut(4));
        body.add(maxSlider);
        body.add(Box.createVerticalStrut(12));

        // Masters header
        JPanel mastersHdr = new JPanel(new BorderLayout());
        mastersHdr.setOpaque(false);
        mastersHdr.setAlignmentX(Component.LEFT_ALIGNMENT);
        mastersHdr.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
        JLabel mastersTitle = new JLabel("MASTERS");
        mastersTitle.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        mastersTitle.setForeground(Theme.FAINT);
        mastersHdr.add(mastersTitle, BorderLayout.WEST);

        JPanel mastersActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        mastersActions.setOpaque(false);

        pruneStopsBtn = new FlatButton("Prune", FlatButton.Variant.QUIET);
        pruneStopsBtn.setPreferredSize(new Dimension(50, 22));
        pruneStopsBtn.setFont(Theme.SANS_11);
        pruneStopsBtn.setToolTipText("Remove intermediate synthetic stops (keeps drawn stops and outer extremes) to shrink file size");
        pruneStopsBtn.addActionListener(_ -> state.pruneAxisStops(axisId));
        mastersActions.add(pruneStopsBtn);

        FlatButton addStopBtn = new FlatButton("+", FlatButton.Variant.QUIET);
        addStopBtn.setPreferredSize(new Dimension(24, 22));
        addStopBtn.setToolTipText("Add a master at the current preview position");
        addStopBtn.addActionListener(_ -> insertStop());
        mastersActions.add(addStopBtn);
        mastersHdr.add(mastersActions, BorderLayout.EAST);
        body.add(mastersHdr);
        body.add(Box.createVerticalStrut(6));

        chipsRow = new JPanel(new AxisPanel.WrapFlowLayout(FlowLayout.LEFT, 4, 4));
        chipsRow.setOpaque(false);
        chipsRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(chipsRow);

        italNote = inlineNote(
                "Italic here is the roman sheared over, not a cursive redrawing — no single-storey 'a'.",
                Theme.FAINT, null, null);
        italNote.setVisible(false);
        body.add(italNote);

        strainNote = inlineNote("", Theme.WARN, Theme.WARN_BG_SOLID, Theme.WARN_BORDER);
        strainNote.setVisible(false);
        body.add(strainNote);

        stopEditorWrap = new JPanel();
        stopEditorWrap.setOpaque(false);
        stopEditorWrap.setLayout(new BoxLayout(stopEditorWrap, BoxLayout.Y_AXIS));
        stopEditorWrap.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(Box.createVerticalStrut(6));
        body.add(stopEditorWrap);

        // Footer: hidden checkbox + Remove button
        body.add(Box.createVerticalStrut(10));
        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        footer.setAlignmentX(Component.LEFT_ALIGNMENT);
        footer.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE),
                BorderFactory.createEmptyBorder(8, 0, 0, 0)));

        hiddenBox = new JCheckBox("Hidden from font pickers");
        hiddenBox.setOpaque(false);
        hiddenBox.setFocusPainted(false);
        hiddenBox.setFont(Theme.SANS_11);
        hiddenBox.setForeground(Theme.MUTED);
        hiddenBox.addActionListener(_ ->
                state.updateAxis(axisId, null, null, null, null, null, hiddenBox.isSelected()));
        footer.add(hiddenBox, BorderLayout.CENTER);

        FlatButton removeBtn = new FlatButton("Remove", FlatButton.Variant.DANGER);
        removeBtn.addActionListener(_ -> state.removeAxis(axisId));
        footer.add(removeBtn, BorderLayout.EAST);
        body.add(footer);

        add(body, BorderLayout.CENTER);
    }

    public String axisId() {
        return axisId;
    }

    public void update(AxisModels.AxisDef next, EditorSnapshot snap) {
        this.axis = next;
        this.selected = next.id().equals(snap.selectedAxisId());
        if (selectedStopId == null || next.stops().stream().noneMatch(s -> s.id().equals(selectedStopId))) {
            selectedStopId = next.stops().isEmpty() ? null : next.stops().getFirst().id();
        }

        tagBadge.setText(next.tag().trim());
        nameLabel.setText(next.name());
        rangeLabel.setText(fmt(next.min()) + "–" + fmt(next.max()));
        chevron.setText(selected ? "⌄" : "›");
        body.setVisible(selected);

        if (!selected) {
            revalidate();
            repaint();
            return;
        }

        if (!editingName && !nameInput.getText().equals(next.name())) nameInput.setText(next.name());
        if (!editingTag && !tagInput.getText().equals(next.tag())) tagInput.setText(next.tag());
        minSlider.setValue(next.min());
        defSlider.setValue(next.def());
        maxSlider.setValue(next.max());
        hiddenBox.setSelected(next.hidden());

        AxisModels.FontShape shape = snap.source() != null ? snap.source().shape() : null;
        AxisModels.AxisStop activeStop = findStop(selectedStopId);

        // Rebuild stop chips only when structure/selection/strain changes
        StringBuilder sig = new StringBuilder();
        sig.append(next.def()).append('|').append(selectedStopId).append('|');
        for (AxisModels.AxisStop s : next.stops()) {
            boolean str = shape != null && AxisModels.masterStrain(s, shape) != null;
            sig.append(s.id()).append(':').append(s.at()).append(':').append(str).append(',');
        }
        String sigStr = sig.toString();
        if (!sigStr.equals(lastChipSig)) {
            lastChipSig = sigStr;
            rebuildChips(next, shape);
        }

        italNote.setVisible("ital".equals(next.tag()));
        boolean canPrune = AxisModels.pruneIntermediateStops(next).stops().size() < next.stops().size();
        pruneStopsBtn.setVisible(canPrune);
        String strain = (activeStop != null && shape != null) ? AxisModels.masterStrain(activeStop, shape) : null;
        strainNote.setVisible(strain != null);
        if (strain != null) strainNote.setText(strain);

        int upem = snap.source() != null ? snap.source().metrics().unitsPerEm() : 1000;
        updateStopEditor(next, activeStop, upem);
        revalidate();
        repaint();
    }

    private void insertStop() {
        EditorSnapshot snap = state.snapshot();
        double here = snap.coords().getOrDefault(axis.tag(), axis.def());
        boolean taken = here == axis.def() || axis.stops().stream().anyMatch(s -> s.at() == here);
        double at = taken ? Math.round(((axis.def() + axis.max()) / 2.0) * 100.0) / 100.0 : here;
        String id = state.addStop(axisId, at);
        if (id != null) {
            selectedStopId = id;
            state.setCoord(axis.tag(), at);
        }
    }

    private void rebuildChips(AxisModels.AxisDef next, AxisModels.FontShape shape) {
        chipsRow.removeAll();
        record Chip(boolean isDefault, String id, double at, String strain) {}
        List<Chip> entries = new ArrayList<>();
        entries.add(new Chip(true, "default", next.def(), null));
        for (AxisModels.AxisStop s : next.stops()) {
            entries.add(new Chip(false, s.id(), s.at(), shape != null ? AxisModels.masterStrain(s, shape) : null));
        }
        entries.sort(Comparator.comparingDouble(Chip::at));

        for (Chip c : entries) {
            if (c.isDefault()) {
                JLabel defLbl = new JLabel(fmt(c.at()));
                defLbl.setFont(Theme.MONO_11);
                defLbl.setForeground(Theme.FAINT);
                defLbl.setToolTipText("Axis default — the uploaded source outline");
                defLbl.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createDashedBorder(Theme.LINE_STRONG, 3, 2),
                        BorderFactory.createEmptyBorder(2, 6, 2, 6)));
                chipsRow.add(defLbl);
            } else {
                boolean isSel = c.id().equals(selectedStopId);
                boolean warned = c.strain() != null;
                JPanel chip = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0)) {
                    @Override
                    protected void paintComponent(Graphics g) {
                        Graphics2D g2 = (Graphics2D) g.create();
                        Theme.enableQualityHints(g2);
                        RoundRectangle2D r = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 6, 6);
                        g2.setColor(isSel ? Theme.rgba(255, 255, 255, 0.12) : Theme.rgba(255, 255, 255, 0.03));
                        g2.fill(r);
                        g2.setColor(isSel ? Theme.rgba(255, 255, 255, 0.30) : Theme.LINE);
                        g2.draw(r);
                        g2.dispose();
                    }
                };
                chip.setOpaque(false);
                chip.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 4));
                chip.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                chip.setToolTipText(warned ? c.strain() : "Synthesised master");

                JLabel lbl = new JLabel(fmt(c.at()) + (warned ? " ▲" : ""));
                lbl.setFont(Theme.MONO_11);
                lbl.setForeground(warned ? Theme.WARN : (isSel ? Theme.TEXT : Theme.MUTED));
                chip.add(lbl);

                JLabel rm = new JLabel("×");
                rm.setFont(Theme.SANS_11);
                rm.setForeground(Theme.FAINT);
                rm.setToolTipText("Remove master");
                rm.addMouseListener(new MouseAdapter() {
                    @Override
                    public void mouseEntered(MouseEvent e) { rm.setForeground(Theme.DANGER); }

                    @Override
                    public void mouseExited(MouseEvent e) { rm.setForeground(Theme.FAINT); }

                    @Override
                    public void mousePressed(MouseEvent e) {
                        state.removeStop(axisId, c.id());
                    }
                });
                chip.add(rm);

                MouseAdapter pick = new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        selectedStopId = c.id();
                        state.setCoord(axis.tag(), c.at());
                        lastChipSig = "";
                    }
                };
                chip.addMouseListener(pick);
                lbl.addMouseListener(pick);
                chipsRow.add(chip);
            }
        }
        chipsRow.revalidate();
        chipsRow.repaint();
    }

    private void updateStopEditor(AxisModels.AxisDef next, AxisModels.AxisStop stop, int upem) {
        if (stop == null) {
            lastStopEditorId = null;
            stopEditorWrap.removeAll();
            JLabel empty = new JLabel("<html>No masters, so this axis has no effect. Click + above to add one.</html>");
            empty.setFont(Theme.SANS_11);
            empty.setForeground(Theme.FAINT);
            empty.setAlignmentX(Component.LEFT_ALIGNMENT);
            stopEditorWrap.add(empty);
            return;
        }

        if (!stop.id().equals(lastStopEditorId) || posSlider == null || defSliders == null) {
            lastStopEditorId = stop.id();
            stopEditorWrap.removeAll();
            RangeSpec range = axisRange(next);
            String sid = stop.id();

            posSlider = compactSlider("Position", stop.at(), next.min(), next.max(), range.step(), "", null, true,
                    v -> state.updateStopPosition(axisId, sid, v));
            stopEditorWrap.add(posSlider);
            stopEditorWrap.add(Box.createVerticalStrut(4));

            Deformation d = stop.deformation();
            defSliders = new CardSlider[8];
            defSliders[0] = compactSlider("Weight", d.weight(), Math.round(-0.12 * upem), Math.round(0.12 * upem), 0.5, "u", 0.0, false,
                    v -> mutateStopDeform(sid, cur -> cur.withWeight(v)));
            defSliders[1] = compactSlider("Grade", d.grade(), Math.round(-0.12 * upem), Math.round(0.12 * upem), 0.5, "u", 0.0, false,
                    v -> mutateStopDeform(sid, cur -> cur.withGrade(v)));
            defSliders[2] = compactSlider("Slant", d.slant(), -30, 30, 0.25, "°", 0.0, false,
                    v -> mutateStopDeform(sid, cur -> cur.withSlant(v)));
            defSliders[3] = compactSlider("Width", d.widthScale() * 100.0, 50, 160, 0.5, "%", 100.0, false,
                    v -> mutateStopDeform(sid, cur -> cur.withWidthScale(v / 100.0)));
            defSliders[4] = compactSlider("Height", d.heightScale() * 100.0, 50, 160, 0.5, "%", 100.0, false,
                    v -> mutateStopDeform(sid, cur -> cur.withHeightScale(v / 100.0)));
            defSliders[5] = compactSlider("Tracking", d.tracking(), Math.round(-0.15 * upem), Math.round(0.30 * upem), 1.0, "u", 0.0, false,
                    v -> mutateStopDeform(sid, cur -> cur.withTracking(v)));
            defSliders[6] = compactSlider("Advance", d.advanceDelta(), Math.round(-0.30 * upem), Math.round(0.30 * upem), 1.0, "u", 0.0, false,
                    v -> mutateStopDeform(sid, cur -> cur.withAdvanceDelta(v)));
            defSliders[7] = compactSlider("Y shift", d.yShift(), Math.round(-0.30 * upem), Math.round(0.30 * upem), 1.0, "u", 0.0, false,
                    v -> mutateStopDeform(sid, cur -> cur.withYShift(v)));

            for (CardSlider s : defSliders) {
                stopEditorWrap.add(s);
                stopEditorWrap.add(Box.createVerticalStrut(4));
            }
        } else {
            posSlider.setValue(stop.at());
            Deformation d = stop.deformation();
            defSliders[0].setValue(d.weight());
            defSliders[1].setValue(d.grade());
            defSliders[2].setValue(d.slant());
            defSliders[3].setValue(d.widthScale() * 100.0);
            defSliders[4].setValue(d.heightScale() * 100.0);
            defSliders[5].setValue(d.tracking());
            defSliders[6].setValue(d.advanceDelta());
            defSliders[7].setValue(d.yShift());
        }
    }

    private void mutateStopDeform(String stopId, java.util.function.UnaryOperator<Deformation> fn) {
        AxisModels.AxisStop cur = findStop(stopId);
        if (cur == null) return;
        state.updateStopDeformation(axisId, stopId, fn.apply(cur.deformation()));
    }

    private AxisModels.AxisStop findStop(String stopId) {
        if (stopId == null) return null;
        for (AxisModels.AxisStop s : axis.stops()) {
            if (s.id().equals(stopId)) return s;
        }
        return null;
    }

    private static CardSlider compactSlider(
            String label, double value, double min, double max, double step,
            String suffix, Double resetTo, boolean clampInput, java.util.function.DoubleConsumer onChange) {
        CardSlider s = new CardSlider(null, label, value, min, max, step, suffix, resetTo, true, clampInput, onChange);
        s.setAlignmentX(Component.LEFT_ALIGNMENT);
        s.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        return s;
    }

    private static JTextField styledField(String text, boolean mono) {
        JTextField tf = new JTextField(text);
        tf.setOpaque(true);
        tf.setBackground(Theme.INPUT_BG);
        tf.setForeground(Theme.TEXT);
        tf.setCaretColor(Theme.TEXT);
        tf.setFont(mono ? Theme.MONO_12 : Theme.SANS_13);
        tf.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.INPUT_BORDER),
                BorderFactory.createEmptyBorder(0, 8, 0, 8)));
        return tf;
    }

    private static JTextArea inlineNote(String text, Color fg, Color bg, Color border) {
        JTextArea area = new JTextArea(text);
        area.setEditable(false);
        area.setFocusable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFont(Theme.SANS_11);
        area.setForeground(fg);
        area.setOpaque(bg != null);
        if (bg != null) area.setBackground(bg);
        if (border != null) {
            area.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(border),
                    BorderFactory.createEmptyBorder(6, 8, 6, 8)));
        } else {
            area.setBorder(BorderFactory.createEmptyBorder(4, 2, 2, 2));
        }
        area.setAlignmentX(Component.LEFT_ALIGNMENT);
        return area;
    }

    private static RangeSpec axisRange(AxisModels.AxisDef axis) {
        return switch (axis.tag()) {
            case "wght" -> new RangeSpec(1, 1000, 1);
            case "wdth" -> new RangeSpec(25, 200, 0.5);
            case "slnt" -> new RangeSpec(-90, 90, 0.5);
            case "ital" -> new RangeSpec(0, 1, 0.01);
            case "opsz" -> new RangeSpec(5, 300, 0.5);
            case "GRAD" -> new RangeSpec(-1000, 1000, 1);
            default -> {
                double span = Math.max(1, axis.max() - axis.min());
                double lo = axis.min() - span;
                double hi = axis.max() + span;
                yield new RangeSpec(lo, hi, hi - lo <= 4 ? 0.01 : 1);
            }
        };
    }

    private static String trimTo4(String s) {
        String trimmed = s.length() > 4 ? s.substring(0, 4) : s;
        return String.format("%-4s", trimmed);
    }

    private static String fmt(double v) {
        if (v == Math.rint(v)) return String.valueOf((long) v);
        return String.valueOf(Math.round(v * 100.0) / 100.0);
    }

    @Override
    public Dimension getMaximumSize() {
        Dimension pref = getPreferredSize();
        return new Dimension(Integer.MAX_VALUE, pref.height);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.enableQualityHints(g2);
        RoundRectangle2D r = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 12, 12);
        g2.setColor(selected ? Theme.rgba(255, 255, 255, 0.045) : Theme.rgba(255, 255, 255, 0.02));
        g2.fill(r);
        g2.setColor(selected ? Theme.rgba(255, 255, 255, 0.18) : Theme.LINE);
        g2.draw(r);
        g2.dispose();
    }
}
