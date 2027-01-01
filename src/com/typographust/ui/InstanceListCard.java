package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.ui.widgets.FlatButton;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;

/**
 * Inspector card managing named instances: {@code Auto} ladder rebuild, {@code Capture} current
 * preview coords, jump ({@code ▸}), inline rename, active highlight, and remove ({@code ×}).
 */
public final class InstanceListCard extends JPanel {
    private final EditorState state;
    private final JLabel titleLabel;
    private final JPanel listPanel;
    private String lastSig = "";

    public InstanceListCard(EditorState state) {
        super(new BorderLayout());
        this.state = state;
        setOpaque(false);
        setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel hdr = new JPanel(new BorderLayout());
        hdr.setOpaque(false);
        hdr.setPreferredSize(new Dimension(0, 36));
        hdr.setBorder(BorderFactory.createEmptyBorder(0, 16, 0, 10));

        titleLabel = new JLabel("INSTANCES · 0");
        titleLabel.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        titleLabel.setForeground(Theme.FAINT);
        hdr.add(titleLabel, BorderLayout.WEST);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 4));
        actions.setOpaque(false);
        FlatButton autoBtn = new FlatButton("Auto", FlatButton.Variant.QUIET);
        autoBtn.setToolTipText("Rebuild the standard weight ladder");
        autoBtn.addActionListener(_ -> state.regenerateInstances());
        FlatButton capBtn = new FlatButton("Capture", FlatButton.Variant.QUIET);
        capBtn.setToolTipText("Save the current preview position as an instance");
        capBtn.addActionListener(_ -> state.captureInstance());
        actions.add(autoBtn);
        actions.add(capBtn);
        hdr.add(actions, BorderLayout.EAST);
        add(hdr, BorderLayout.NORTH);

        listPanel = new JPanel();
        listPanel.setOpaque(false);
        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        listPanel.setBorder(BorderFactory.createEmptyBorder(0, 12, 12, 12));
        add(listPanel, BorderLayout.CENTER);
    }

    public void updateSnapshot(EditorSnapshot snap) {
        List<AxisModels.NamedInstance> instances = snap.instances();
        List<AxisModels.AxisDef> axes = snap.axes();
        titleLabel.setText("INSTANCES · " + instances.size());

        StringBuilder sig = new StringBuilder();
        for (AxisModels.AxisDef a : axes) sig.append(a.tag()).append(',');
        sig.append('|');
        for (AxisModels.NamedInstance inst : instances) {
            boolean active = isActive(inst.coords(), axes, snap.coords());
            sig.append(inst.id()).append(':').append(inst.name()).append(':').append(active).append(';');
        }
        String sigStr = sig.toString();
        if (sigStr.equals(lastSig)) return;
        lastSig = sigStr;

        listPanel.removeAll();
        if (instances.isEmpty()) {
            JLabel empty = new JLabel("<html>No named instances. Apps still see axes, but get no preset list.</html>");
            empty.setFont(Theme.SANS_11);
            empty.setForeground(Theme.FAINT);
            empty.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
            empty.setAlignmentX(Component.LEFT_ALIGNMENT);
            listPanel.add(empty);
        } else {
            for (AxisModels.NamedInstance inst : instances) {
                boolean active = isActive(inst.coords(), axes, snap.coords());
                listPanel.add(buildRow(inst, axes, active));
                listPanel.add(Box.createVerticalStrut(2));
            }
        }
        revalidate();
        repaint();
    }

    private JPanel buildRow(AxisModels.NamedInstance inst, List<AxisModels.AxisDef> axes, boolean active) {
        JPanel row = new JPanel(new BorderLayout(4, 0)) {
            @Override
            protected void paintComponent(Graphics g) {
                if (!active) return;
                Graphics2D g2 = (Graphics2D) g.create();
                Theme.enableQualityHints(g2);
                RoundRectangle2D r = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 7, 7);
                g2.setColor(Theme.rgba(255, 255, 255, 0.055));
                g2.fill(r);
                g2.setColor(Theme.rgba(255, 255, 255, 0.18));
                g2.draw(r);
                g2.dispose();
            }
        };
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        row.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));

        JLabel play = new JLabel("▸");
        play.setFont(Theme.SANS_11);
        play.setForeground(active ? Theme.TEXT : Theme.FAINT);
        play.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        play.setToolTipText("Jump preview to this instance");
        play.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                state.applyInstance(inst.id());
            }
        });
        row.add(play, BorderLayout.WEST);

        JTextField nameField = new JTextField(inst.name());
        nameField.setOpaque(false);
        nameField.setBorder(null);
        nameField.setFont(Theme.SANS_12);
        nameField.setForeground(active ? Theme.TEXT : Theme.MUTED);
        nameField.setCaretColor(Theme.TEXT);
        nameField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private void sync() { row.repaint(); }
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { sync(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { sync(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { sync(); }
        });
        nameField.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                String txt = nameField.getText();
                if (!txt.equals(inst.name())) state.renameInstance(inst.id(), txt);
            }
        });
        nameField.addActionListener(_ -> {
            state.renameInstance(inst.id(), nameField.getText());
            nameField.transferFocus();
        });
        row.add(nameField, BorderLayout.CENTER);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 2));
        right.setOpaque(false);
        String summary = axes.stream()
                .map(a -> String.valueOf(Math.round(inst.coords().getOrDefault(a.tag(), a.def()))))
                .reduce((x, y) -> x + " " + y)
                .orElse("");
        JLabel coordsLbl = new JLabel(summary);
        coordsLbl.setFont(Theme.MONO_10);
        coordsLbl.setForeground(Theme.FAINT);
        right.add(coordsLbl);

        JLabel rm = new JLabel("×");
        rm.setFont(Theme.SANS_12);
        rm.setForeground(Theme.FAINT);
        rm.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        rm.setToolTipText("Remove instance");
        rm.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) { rm.setForeground(Theme.DANGER); }

            @Override
            public void mouseExited(MouseEvent e) { rm.setForeground(Theme.FAINT); }

            @Override
            public void mousePressed(MouseEvent e) { state.removeInstance(inst.id()); }
        });
        right.add(rm);
        row.add(right, BorderLayout.EAST);
        return row;
    }

    private static boolean isActive(
            Map<String, Double> instCoords, List<AxisModels.AxisDef> axes, Map<String, Double> curCoords) {
        for (AxisModels.AxisDef a : axes) {
            double iv = instCoords.getOrDefault(a.tag(), a.def());
            double cv = curCoords.getOrDefault(a.tag(), a.def());
            if (Math.abs(iv - cv) >= 0.01) return false;
        }
        return !axes.isEmpty();
    }
}
