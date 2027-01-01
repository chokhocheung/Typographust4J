package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.ui.widgets.CardSlider;
import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.JPanel;

/**
 * Bottom bar displaying live preview axis sliders driven directly against {@code VariableFontReader}.
 */
public final class AxisSliderBar extends JPanel {
    private final EditorState state;
    private final JPanel grid;
    private final Map<String, CardSlider> slidersByTag = new LinkedHashMap<>();
    private String axisSignature = "";

    public AxisSliderBar(EditorState state) {
        super(new BorderLayout());
        this.state = state;
        setBackground(Theme.PANEL);
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.LINE_SUBTLE),
                BorderFactory.createEmptyBorder(12, 16, 12, 16)));

        grid = new JPanel(new GridLayout(0, 2, 8, 8));
        grid.setOpaque(false);
        add(grid, BorderLayout.CENTER);
    }

    public void updateSnapshot(EditorSnapshot snap) {
        List<AxisModels.AxisDef> axes = snap.axes();
        String sig = axes.stream()
                .map(a -> a.id() + ":" + a.tag() + ":" + a.min() + ":" + a.def() + ":" + a.max())
                .collect(Collectors.joining("|"));

        if (!sig.equals(axisSignature)) {
            axisSignature = sig;
            slidersByTag.clear();
            grid.removeAll();
            int cols = Math.max(1, Math.min(3, axes.size()));
            grid.setLayout(new GridLayout(0, cols, 8, 8));
            for (AxisModels.AxisDef axis : axes) {
                double step = (axis.max() - axis.min() <= 4.0) ? 0.01 : 1.0;
                double val = snap.coords().getOrDefault(axis.tag(), axis.def());
                CardSlider slider = new CardSlider(
                        axis.tag().trim(),
                        axis.name(),
                        val,
                        axis.min(),
                        axis.max(),
                        step,
                        "",
                        axis.def(),
                        false,
                        true,
                        v -> state.setCoord(axis.tag(), v));
                slidersByTag.put(axis.tag(), slider);
                grid.add(slider);
            }
            setVisible(!axes.isEmpty());
            revalidate();
            repaint();
        } else {
            for (AxisModels.AxisDef axis : axes) {
                CardSlider s = slidersByTag.get(axis.tag());
                if (s != null) {
                    s.setValue(snap.coords().getOrDefault(axis.tag(), axis.def()));
                }
            }
        }
    }
}
