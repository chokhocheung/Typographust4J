package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import com.typographust.ui.widgets.FlatButton;
import com.typographust.ui.widgets.NoteBanner;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.io.File;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/**
 * Right-sidebar export card showing master count, output size, editable output file name,
 * build warnings, and export buttons.
 */
public final class ExportCard extends JPanel {
    private final EditorState state;
    private final JLabel mastersVal;
    private final JLabel sizeVal;
    private final JPanel warningsBox;
    private final JTextField fileNameField;
    private final FlatButton downloadBtn;
    private final FlatButton staticsBtn;
    private boolean editingFileName;
    private EditorSnapshot latest;
    private String lastWarnSig = "";

    public ExportCard(EditorState state) {
        super(new BorderLayout());
        this.state = state;
        setOpaque(false);
        setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel hdr = new JPanel(new BorderLayout());
        hdr.setOpaque(false);
        hdr.setPreferredSize(new Dimension(0, 36));
        hdr.setBorder(BorderFactory.createEmptyBorder(0, 16, 0, 16));
        JLabel title = new JLabel("EXPORT");
        title.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        title.setForeground(Theme.FAINT);
        hdr.add(title, BorderLayout.WEST);
        add(hdr, BorderLayout.NORTH);

        JPanel content = new JPanel();
        content.setOpaque(false);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(0, 16, 16, 16));

        mastersVal = addStatRow(content, "Masters");
        content.add(Box.createVerticalStrut(4));
        sizeVal = addStatRow(content, "Output size");
        content.add(Box.createVerticalStrut(10));

        warningsBox = new JPanel();
        warningsBox.setOpaque(false);
        warningsBox.setLayout(new BoxLayout(warningsBox, BoxLayout.Y_AXIS));
        warningsBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(warningsBox);

        JLabel fileLbl = new JLabel("File name");
        fileLbl.setFont(Theme.SANS_11);
        fileLbl.setForeground(Theme.FAINT);
        fileLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(fileLbl);
        content.add(Box.createVerticalStrut(4));

        JPanel fileRow = new JPanel(new BorderLayout(4, 0));
        fileRow.setOpaque(false);
        fileRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        fileRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));

        fileNameField = new JTextField();
        fileNameField.setOpaque(true);
        fileNameField.setBackground(Theme.INPUT_BG);
        fileNameField.setForeground(Theme.TEXT);
        fileNameField.setCaretColor(Theme.TEXT);
        fileNameField.setFont(Theme.MONO_12);
        fileNameField.setToolTipText("Output file name stem (used for VF .ttf and static .ttf entries inside .zip)");
        fileNameField.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.INPUT_BORDER),
                BorderFactory.createEmptyBorder(0, 8, 0, 8)));
        fileNameField.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                editingFileName = true;
            }

            @Override
            public void focusLost(FocusEvent e) {
                editingFileName = false;
                commitFileName();
            }
        });
        fileNameField.addActionListener(_ -> {
            commitFileName();
            fileNameField.transferFocus();
        });
        fileRow.add(fileNameField, BorderLayout.CENTER);

        JLabel extLbl = new JLabel(".ttf");
        extLbl.setFont(Theme.MONO_11);
        extLbl.setForeground(Theme.FAINT);
        fileRow.add(extLbl, BorderLayout.EAST);
        content.add(fileRow);
        content.add(Box.createVerticalStrut(10));

        downloadBtn = new FlatButton("Download variable .ttf", FlatButton.Variant.SOLID);
        downloadBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        downloadBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        downloadBtn.setPreferredSize(new Dimension(260, 38));
        downloadBtn.addActionListener(_ -> {
            commitFileName();
            exportVariableFont();
        });
        content.add(downloadBtn);
        content.add(Box.createVerticalStrut(8));

        staticsBtn = new FlatButton("Statics .zip", FlatButton.Variant.GHOST);
        staticsBtn.setEnabled(false);
        staticsBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        staticsBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        staticsBtn.setPreferredSize(new Dimension(260, 34));
        staticsBtn.setToolTipText("One flattened static .ttf per named instance, streamed into a ZIP");
        staticsBtn.addActionListener(_ -> {
            commitFileName();
            exportStatics();
        });
        content.add(staticsBtn);

        add(content, BorderLayout.CENTER);
    }

    public void updateSnapshot(EditorSnapshot snap) {
        this.latest = snap;
        mastersVal.setText(snap.previewFile() != null ? String.valueOf(snap.masterCount() + 1) : "—");
        sizeVal.setText(snap.previewFile() != null ? formatBytes(snap.previewSizeBytes()) : "—");

        String warnSig = String.join("\n", snap.buildWarnings());
        if (!warnSig.equals(lastWarnSig)) {
            lastWarnSig = warnSig;
            warningsBox.removeAll();
            for (String w : snap.buildWarnings()) {
                NoteBanner nb = new NoteBanner(NoteBanner.Tone.WARN, w);
                nb.setAlignmentX(Component.LEFT_ALIGNMENT);
                warningsBox.add(nb);
                warningsBox.add(Box.createVerticalStrut(6));
            }
        }

        if (!editingFileName) {
            String stem = snap.sanitizedOutputFileStem();
            if (!fileNameField.getText().equals(stem)) fileNameField.setText(stem);
        }
        boolean ready = snap.canExport();
        downloadBtn.setEnabled(ready);
        downloadBtn.setText(snap.building()
                ? "Building…"
                : !snap.issues().isEmpty() ? "Fix axis errors" : "Download variable .ttf");
        downloadBtn.setToolTipText(snap.suggestedFileName());
        boolean canStatics = ready && !snap.instances().isEmpty() && !snap.exportingStatics();
        staticsBtn.setEnabled(canStatics);
        staticsBtn.setToolTipText(snap.suggestedStaticZipName());
        if (snap.exportingStatics()) {
            String prog = snap.exportProgress();
            staticsBtn.setText(prog.isBlank() ? "Flattening…" : "Flattening " + prog);
        } else {
            staticsBtn.setText("Statics .zip · " + snap.instances().size() + " files");
        }
        revalidate();
        repaint();
    }

    private void commitFileName() {
        if (latest == null) return;
        String next = EditorSnapshot.sanitizeFileStem(fileNameField.getText());
        if (!next.equals(latest.outputFileName())) {
            state.setOutputFileName(next);
        }
        if (!fileNameField.getText().equals(next)) {
            fileNameField.setText(next);
        }
    }

    private void exportStatics() {
        if (latest == null || !latest.canExport() || latest.instances().isEmpty()) return;
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File(latest.suggestedStaticZipName()));
        if (chooser.showSaveDialog(SwingUtilities.getWindowAncestor(this)) == JFileChooser.APPROVE_OPTION) {
            File target = chooser.getSelectedFile();
            state.exportStaticsZip(
                    target.toPath(),
                    count -> {
                        String size = formatBytes(target.length());
                        JOptionPane.showMessageDialog(
                                SwingUtilities.getWindowAncestor(this),
                                "Exported " + count + " static fonts to:\n" + target.getAbsolutePath() + "\n(" + size + ")",
                                "Export Complete",
                                JOptionPane.INFORMATION_MESSAGE);
                    },
                    err -> JOptionPane.showMessageDialog(
                            SwingUtilities.getWindowAncestor(this),
                            err,
                            "Export Failed",
                            JOptionPane.ERROR_MESSAGE));
        }
    }

    private void exportVariableFont() {
        if (latest == null || !latest.canExport()) return;
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File(latest.suggestedFileName()));
        if (chooser.showSaveDialog(SwingUtilities.getWindowAncestor(this)) == JFileChooser.APPROVE_OPTION) {
            File target = chooser.getSelectedFile();
            try {
                state.exportVariableFont(target.toPath());
                String size = formatBytes(target.length());
                JOptionPane.showMessageDialog(
                        SwingUtilities.getWindowAncestor(this),
                        "Saved variable font to:\n" + target.getAbsolutePath() + "\n(" + size + ")",
                        "Export Complete",
                        JOptionPane.INFORMATION_MESSAGE);
            } catch (Exception e) {
                JOptionPane.showMessageDialog(
                        SwingUtilities.getWindowAncestor(this),
                        e.getMessage(),
                        "Export Failed",
                        JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private static JLabel addStatRow(JPanel parent, String key) {
        JPanel row = new JPanel(new BorderLayout());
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

    private static String formatBytes(long bytes) {
        if (bytes >= 1024 * 1024) return String.format("%.2f MB", bytes / (1024.0 * 1024.0));
        return String.format("%.1f KB", bytes / 1024.0);
    }
}
