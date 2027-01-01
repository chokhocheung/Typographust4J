package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import com.typographust.ui.widgets.DarkScrollBarUI;
import com.typographust.ui.widgets.FlatButton;
import com.typographust.ui.widgets.NoteBanner;
import com.typographust.ui.widgets.ScrubNumberField;
import com.typographust.ui.widgets.SegmentedToggle;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;

/**
 * Center preview panel combining mode toolbar, error banner, scrollable {@link PreviewCanvas},
 * and bottom live {@link AxisSliderBar}.
 */
public final class PreviewPanel extends JPanel {
    private final EditorState state;
    private final SegmentedToggle<EditorSnapshot.PreviewMode> modeToggle;
    private final ScrubNumberField sizeField;
    private final ScrubNumberField lhField;
    private final ScrubNumberField lsField;
    private final SegmentedToggle<EditorSnapshot.TextAlign> alignToggle;
    private final NoteBanner errorBanner;
    private final PreviewCanvas canvas;
    private final AxisSliderBar sliderBar;
    private EditorSnapshot latest;

    public PreviewPanel(EditorState state) {
        super(new BorderLayout());
        this.state = state;
        setBackground(Theme.BG);

        // Top toolbar: auto-wraps cleanly into 2–3 rows when center column narrows (no overlapping controls)
        JPanel toolbar = new JPanel(new AxisPanel.WrapFlowLayout(FlowLayout.LEFT, 8, 6));
        toolbar.setBackground(Theme.BG);
        toolbar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.LINE_SUBTLE),
                BorderFactory.createEmptyBorder(4, 12, 4, 12)));

        modeToggle = new SegmentedToggle<>(
                List.of(
                        new SegmentedToggle.Option<>(EditorSnapshot.PreviewMode.TEXT, "Text"),
                        new SegmentedToggle.Option<>(EditorSnapshot.PreviewMode.WATERFALL, "Waterfall"),
                        new SegmentedToggle.Option<>(EditorSnapshot.PreviewMode.GLYPHS, "Glyphs"),
                        new SegmentedToggle.Option<>(EditorSnapshot.PreviewMode.NUMBERS, "Numbers")),
                EditorSnapshot.PreviewMode.TEXT,
                m -> {
                    if (latest != null) state.setPreview(latest.preview().withMode(m));
                });

        FlatButton editTextBtn = new FlatButton("Edit text", FlatButton.Variant.QUIET);
        editTextBtn.addActionListener(_ -> openTextEditor());

        sizeField = new ScrubNumberField("size", "px", 96, 8, 400, 1, 96,
                v -> { if (latest != null) state.setPreview(latest.preview().withSize(v)); });
        lhField = new ScrubNumberField("lh", "", 1.15, 0.6, 3.0, 0.01, 78,
                v -> { if (latest != null) state.setPreview(latest.preview().withLineHeight(v)); });
        lsField = new ScrubNumberField("ls", "em", 0.0, -0.2, 1.0, 0.005, 92,
                v -> { if (latest != null) state.setPreview(latest.preview().withLetterSpacing(v)); });
        alignToggle = new SegmentedToggle<>(
                List.of(
                        new SegmentedToggle.Option<>(EditorSnapshot.TextAlign.LEFT, "Left"),
                        new SegmentedToggle.Option<>(EditorSnapshot.TextAlign.CENTER, "Center")),
                EditorSnapshot.TextAlign.LEFT,
                a -> { if (latest != null) state.setPreview(latest.preview().withAlign(a)); });

        toolbar.add(modeToggle);
        toolbar.add(editTextBtn);
        toolbar.add(sizeField);
        toolbar.add(lhField);
        toolbar.add(lsField);
        toolbar.add(alignToggle);

        // Re-evaluate wrapped toolbar height & canvas scroll area whenever center panel width changes
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                toolbar.setSize(getWidth(), toolbar.getPreferredSize().height);
                toolbar.revalidate();
                canvas.refreshSize();
                revalidate();
                doLayout();
            }
        });

        // Center stage with optional error banner + scrollable canvas
        JPanel stage = new JPanel(new BorderLayout());
        stage.setBackground(Theme.BG);

        errorBanner = new NoteBanner(NoteBanner.Tone.DANGER, "");
        errorBanner.setVisible(false);
        JPanel bannerWrap = new JPanel(new BorderLayout());
        bannerWrap.setOpaque(false);
        bannerWrap.setBorder(BorderFactory.createEmptyBorder(10, 16, 0, 16));
        bannerWrap.add(errorBanner, BorderLayout.CENTER);
        stage.add(bannerWrap, BorderLayout.NORTH);

        canvas = new PreviewCanvas();
        canvas.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && latest != null
                        && latest.preview().mode() == EditorSnapshot.PreviewMode.TEXT) {
                    openTextEditor();
                }
            }
        });

        JScrollPane scroll = new JScrollPane(canvas);
        scroll.setBorder(null);
        scroll.getViewport().setBackground(Theme.BG);
        scroll.getVerticalScrollBar().setUI(new DarkScrollBarUI());
        scroll.getHorizontalScrollBar().setUI(new DarkScrollBarUI());
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        scroll.getHorizontalScrollBar().setUnitIncrement(18);
        stage.add(scroll, BorderLayout.CENTER);

        sliderBar = new AxisSliderBar(state);

        add(toolbar, BorderLayout.NORTH);
        add(stage, BorderLayout.CENTER);
        add(sliderBar, BorderLayout.SOUTH);
    }

    public void updateSnapshot(EditorSnapshot snap) {
        this.latest = snap;
        EditorSnapshot.PreviewSettings p = snap.preview();
        modeToggle.setSelected(p.mode());
        sizeField.setValue(p.size());
        lhField.setValue(p.lineHeight());
        lsField.setValue(p.letterSpacing());
        alignToggle.setSelected(p.align());

        boolean hasError = snap.buildError() != null && !snap.buildError().isBlank();
        errorBanner.setVisible(hasError);
        if (hasError) errorBanner.setText(snap.buildError());

        canvas.updateSnapshot(snap);
        sliderBar.updateSnapshot(snap);
    }

    /** Clean multiline dialog using native JTextArea so OS IME / Traditional Chinese input works properly. */
    private void openTextEditor() {
        if (latest == null) return;
        JDialog dialog = new JDialog(
                SwingUtilities.getWindowAncestor(this),
                "Edit Preview Text",
                JDialog.ModalityType.APPLICATION_MODAL);
        dialog.getContentPane().setBackground(Theme.PANEL);
        dialog.setLayout(new BorderLayout(0, 12));
        ((JPanel) dialog.getContentPane()).setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));

        JTextArea area = new JTextArea(latest.preview().text(), 5, 36);
        area.setBackground(Theme.PANEL_2);
        area.setForeground(Theme.TEXT);
        area.setCaretColor(Theme.TEXT);
        area.setFont(Theme.SANS_13);
        area.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.LINE_STRONG),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        dialog.add(new JScrollPane(area), BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actions.setOpaque(false);
        FlatButton cancel = new FlatButton("Cancel", FlatButton.Variant.GHOST);
        cancel.addActionListener(_ -> dialog.dispose());
        FlatButton apply = new FlatButton("Apply", FlatButton.Variant.SOLID);
        apply.addActionListener(_ -> {
            state.setPreview(latest.preview().withText(area.getText()));
            dialog.dispose();
        });
        actions.add(cancel);
        actions.add(apply);
        dialog.add(actions, BorderLayout.SOUTH);

        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }
}
