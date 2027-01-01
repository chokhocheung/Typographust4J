package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import com.typographust.ui.widgets.NoteBanner;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.RadialGradientPaint;
import java.awt.datatransfer.DataFlavor;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDragEvent;
import java.awt.dnd.DropTargetDropEvent;
import java.awt.dnd.DropTargetEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Arc2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.Timer;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * Initial full-screen dropzone view matching {@code components/Dropzone.tsx}.
 */
public final class DropzonePanel extends JPanel {
    private final EditorState state;
    private final DropCard card;
    private final NoteBanner errorNote;

    public DropzonePanel(EditorState state) {
        super(new GridBagLayout());
        this.state = state;
        setBackground(Theme.BG);

        JPanel stack = new JPanel();
        stack.setOpaque(false);
        stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
        stack.setMaximumSize(new Dimension(520, 600));
        stack.setPreferredSize(new Dimension(520, 440));

        JLabel title = new JLabel("Make it variable", SwingConstants.CENTER);
        title.setAlignmentX(CENTER_ALIGNMENT);
        title.setFont(Theme.SANS_30_BOLD);
        title.setForeground(Theme.TEXT);
        stack.add(title);
        stack.add(Box.createVerticalStrut(10));

        JLabel sub = new JLabel(
                "<html><div style='text-align:center;width:390px;'>"
                        + "Drop one font, or a whole family. Extra weights and italics become real masters; "
                        + "whatever is missing is synthesised. Export a single variable <span style='font-family:monospace;'>.ttf</span>."
                        + "</div></html>",
                SwingConstants.CENTER);
        sub.setAlignmentX(CENTER_ALIGNMENT);
        sub.setFont(Theme.SANS_13);
        sub.setForeground(Theme.MUTED);
        stack.add(sub);
        stack.add(Box.createVerticalStrut(32));

        card = new DropCard();
        card.setAlignmentX(CENTER_ALIGNMENT);
        stack.add(card);
        stack.add(Box.createVerticalStrut(14));

        errorNote = new NoteBanner(NoteBanner.Tone.DANGER, "");
        errorNote.setAlignmentX(CENTER_ALIGNMENT);
        errorNote.setVisible(false);
        stack.add(errorNote);
        stack.add(Box.createVerticalStrut(24));

        JLabel footer = new JLabel(
                "<html><div style='text-align:center;width:480px;'>"
                        + "Streaming per-glyph engine: handles huge CJK fonts cleanly with constant heap memory."
                        + "</div></html>",
                SwingConstants.CENTER);
        footer.setAlignmentX(CENTER_ALIGNMENT);
        footer.setMaximumSize(new Dimension(520, 48));
        footer.setFont(Theme.SANS_11);
        footer.setForeground(Theme.FAINT);
        stack.add(footer);

        add(stack, new GridBagConstraints());
    }

    public void updateSnapshot(EditorSnapshot snap) {
        card.setLoading(snap.loading());
        boolean hasError = snap.loadError() != null && !snap.loadError().isBlank();
        errorNote.setVisible(hasError);
        if (hasError) errorNote.setText(snap.loadError());
        revalidate();
        repaint();
    }

    private void chooseFiles() {
        JFileChooser chooser = new JFileChooser();
        chooser.setMultiSelectionEnabled(true);
        chooser.setFileFilter(new FileNameExtensionFilter(
                "Font files (*.ttf, *.otf, *.woff, *.ttc, *.otc)",
                "ttf", "otf", "woff", "woff2", "ttc", "otc"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File[] files = chooser.getSelectedFiles();
            if (files != null && files.length > 0) {
                state.loadFiles(java.util.Arrays.stream(files).map(File::toPath).toList());
            }
        }
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        // Subtle radial .grain spotlight at top center
        Graphics2D g2 = (Graphics2D) g.create();
        int w = getWidth();
        int h = getHeight();
        float radius = Math.max(w, h) * 0.55f;
        if (radius > 0) {
            RadialGradientPaint paint = new RadialGradientPaint(
                    new Point2D.Float(w / 2f, 0f),
                    radius,
                    new float[]{0f, 1f},
                    new Color[]{Theme.rgba(255, 255, 255, 0.045), Theme.rgba(255, 255, 255, 0.0)});
            g2.setPaint(paint);
            g2.fillRect(0, 0, w, h);
        }
        g2.dispose();
    }

    private final class DropCard extends JPanel {
        private boolean hover;
        private boolean dragOver;
        private boolean loading;
        private float angle;
        private final Timer spinTimer = new Timer(16, _ -> {
            angle = (angle + 9f) % 360f;
            repaint();
        });

        DropCard() {
            setOpaque(false);
            setPreferredSize(new Dimension(520, 210));
            setMaximumSize(new Dimension(520, 210));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    repaint();
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    if (!loading) chooseFiles();
                }
            });

            if (!java.awt.GraphicsEnvironment.isHeadless()) {
                new DropTarget(this, DnDConstants.ACTION_COPY, new DropTargetAdapter() {
                @Override
                public void dragEnter(DropTargetDragEvent dtde) {
                    dragOver = true;
                    repaint();
                }

                @Override
                public void dragExit(DropTargetEvent dte) {
                    dragOver = false;
                    repaint();
                }

                @Override
                @SuppressWarnings("unchecked")
                public void drop(DropTargetDropEvent dtde) {
                    dragOver = false;
                    repaint();
                    try {
                        dtde.acceptDrop(DnDConstants.ACTION_COPY);
                        List<File> files = (List<File>) dtde.getTransferable()
                                .getTransferData(DataFlavor.javaFileListFlavor);
                        if (files != null && !files.isEmpty()) {
                            List<Path> paths = files.stream().map(File::toPath).toList();
                            state.loadFiles(paths);
                        }
                        dtde.dropComplete(true);
                    } catch (Exception e) {
                        dtde.dropComplete(false);
                    }
                }
                }, true);
            }
        }

        void setLoading(boolean value) {
            if (this.loading == value) return;
            this.loading = value;
            if (value) spinTimer.start();
            else spinTimer.stop();
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.enableQualityHints(g2);
            int w = getWidth();
            int h = getHeight();

            RoundRectangle2D outer = new RoundRectangle2D.Float(1f, 1f, w - 2f, h - 2f, 16f, 16f);
            g2.setColor(dragOver ? Theme.rgba(255, 255, 255, 0.05)
                    : hover ? Theme.rgba(255, 255, 255, 0.035) : Theme.rgba(255, 255, 255, 0.02));
            g2.fill(outer);

            g2.setColor(dragOver ? Theme.rgba(255, 255, 255, 0.35)
                    : hover ? Theme.rgba(255, 255, 255, 0.25) : Theme.rgba(255, 255, 255, 0.12));
            g2.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                    1f, new float[]{5f, 5f}, 0f));
            g2.draw(outer);

            // Center glyph icon box
            int boxSize = 44;
            int bx = (w - boxSize) / 2;
            int by = 48 - (hover ? 2 : 0);
            RoundRectangle2D iconBox = new RoundRectangle2D.Float(bx, by, boxSize, boxSize, 12f, 12f);
            g2.setStroke(new BasicStroke(1f));
            g2.setColor(Theme.rgba(255, 255, 255, 0.04));
            g2.fill(iconBox);
            g2.setColor(Theme.rgba(255, 255, 255, 0.10));
            g2.draw(iconBox);

            if (loading) {
                g2.setColor(Theme.rgba(255, 255, 255, 0.20));
                g2.setStroke(new BasicStroke(1.8f));
                g2.drawOval(bx + 14, by + 14, 16, 16);
                g2.setColor(Theme.rgba(255, 255, 255, 0.85));
                g2.draw(new Arc2D.Float(bx + 14, by + 14, 16, 16, angle, 95, Arc2D.OPEN));
            } else {
                g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 18));
                g2.setColor(Theme.TEXT);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString("A", bx + (boxSize - fm.stringWidth("A")) / 2, by + (boxSize - fm.getHeight()) / 2 + fm.getAscent());
            }

            // Labels
            String mainText = loading ? "Reading outlines…" : "Drop fonts, or click to browse";
            g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
            g2.setColor(Theme.TEXT);
            FontMetrics mfm = g2.getFontMetrics();
            g2.drawString(mainText, (w - mfm.stringWidth(mainText)) / 2, by + boxSize + 30);

            String hint = ".ttf · .otf · .woff · .ttc · .otc  (WOFF2 lands in M5)";
            g2.setFont(Theme.SANS_11);
            g2.setColor(Theme.FAINT);
            FontMetrics hfm = g2.getFontMetrics();
            g2.drawString(hint, (w - hfm.stringWidth(hint)) / 2, by + boxSize + 52);

            g2.dispose();
        }
    }
}
