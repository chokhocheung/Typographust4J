package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.geom.RoundRectangle2D;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;

/**
 * 48px top header bar matching {@code components/Editor.tsx}: logo, title, family name, and compiling indicator.
 * Export and Replace actions now live in the right-hand {@link InspectorPanel}.
 */
public final class HeaderBar extends JPanel {
    private final EditorState state;
    private final JTextField familyField;
    private final JLabel statusLabel;
    private boolean editingFamily;
    private EditorSnapshot latest;

    public HeaderBar(EditorState state) {
        super(new BorderLayout(12, 0));
        this.state = state;
        setBackground(Theme.BG);
        setPreferredSize(new Dimension(0, 48));
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.LINE_SUBTLE),
                BorderFactory.createEmptyBorder(0, 16, 0, 16)));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        left.setOpaque(false);

        JPanel logoBox = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                Theme.enableQualityHints(g2);
                RoundRectangle2D r = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 6f, 6f);
                g2.setColor(Theme.rgba(255, 255, 255, 0.05));
                g2.fill(r);
                g2.setColor(Theme.rgba(255, 255, 255, 0.10));
                g2.draw(r);
                g2.dispose();
            }
        };
        logoBox.setOpaque(false);
        logoBox.setPreferredSize(new Dimension(26, 26));
        logoBox.add(new LogoIcon(15), BorderLayout.CENTER);
        left.add(logoBox);

        JLabel title = new JLabel("Typographust4J");
        title.setFont(Theme.SANS_13_MED);
        title.setForeground(Theme.TEXT);
        left.add(title);

        JPanel divider = new JPanel();
        divider.setBackground(Theme.INPUT_BORDER);
        divider.setPreferredSize(new Dimension(1, 16));
        left.add(divider);

        JLabel familyLbl = new JLabel("Family");
        familyLbl.setFont(Theme.SANS_11);
        familyLbl.setForeground(Theme.FAINT);
        left.add(familyLbl);

        familyField = new JTextField();
        familyField.setPreferredSize(new Dimension(220, 30));
        familyField.setOpaque(true);
        familyField.setBackground(Theme.INPUT_BG_HEADER);
        familyField.setForeground(Theme.TEXT);
        familyField.setCaretColor(Theme.TEXT);
        familyField.setFont(Theme.SANS_13);
        familyField.setToolTipText("Font family name stored inside the OpenType name table");
        familyField.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.INPUT_BORDER),
                BorderFactory.createEmptyBorder(0, 10, 0, 10)));
        familyField.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                editingFamily = true;
            }

            @Override
            public void focusLost(FocusEvent e) {
                editingFamily = false;
                if (latest != null && !familyField.getText().equals(latest.familyName())) {
                    state.setFamilyName(familyField.getText());
                }
            }
        });
        familyField.addActionListener(_ -> {
            state.setFamilyName(familyField.getText());
            transferFocus();
        });
        left.add(familyField);
        add(left, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 15));
        right.setOpaque(false);

        statusLabel = new JLabel("• compiling");
        statusLabel.setFont(Theme.SANS_12);
        statusLabel.setForeground(Theme.MUTED);
        statusLabel.setVisible(false);
        right.add(statusLabel);

        add(right, BorderLayout.EAST);
    }

    public void updateSnapshot(EditorSnapshot snap) {
        this.latest = snap;
        if (!editingFamily && !familyField.getText().equals(snap.familyName())) {
            familyField.setText(snap.familyName());
        }
        statusLabel.setVisible(snap.building());
    }
}
