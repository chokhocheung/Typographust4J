package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.EditorState;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * Top-level desktop window switching between {@link DropzonePanel} and {@link EditorPanel}.
 */
public final class MainFrame extends JFrame {
    private static final String CARD_DROP = "drop";
    private static final String CARD_EDITOR = "editor";

    private final EditorState state;
    private final CardLayout cards = new CardLayout();
    private final JPanel root = new JPanel(cards);
    private final DropzonePanel dropzone;
    private final EditorPanel editor;

    public MainFrame(EditorState state) {
        super("Typographust4J — Variable Font Editor");
        this.state = state;

        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);

        // Fit initial & minimum window sizes strictly within usable screen bounds (excludes taskbar & honors DPI scaling)
        Rectangle usable = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int minW = Math.min(960, Math.max(640, usable.width - 40));
        int minH = Math.min(580, Math.max(480, usable.height - 40));
        setMinimumSize(new Dimension(minW, minH));

        int targetW = Math.min(1440, (int) Math.round(usable.width * 0.90));
        int targetH = Math.min(840, (int) Math.round(usable.height * 0.88));
        int initW = Math.clamp(targetW, minW, Math.max(minW, usable.width));
        int initH = Math.clamp(targetH, minH, Math.max(minH, usable.height));
        setSize(initW, initH);
        setLocation(
                usable.x + Math.max(0, (usable.width - initW) / 2),
                usable.y + Math.max(0, (usable.height - initH) / 2));
        getContentPane().setBackground(Theme.BG);

        dropzone = new DropzonePanel(state);
        editor = new EditorPanel(state);
        root.setBackground(Theme.BG);
        root.add(dropzone, CARD_DROP);
        root.add(editor, CARD_EDITOR);
        setContentPane(root);

        state.addListener(this::refresh);
        refresh();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                state.close();
                dispose();
                System.exit(0);
            }
        });
    }

    private void refresh() {
        Runnable apply = () -> {
            EditorSnapshot snap = state.snapshot();
            if (snap.source() == null) {
                dropzone.updateSnapshot(snap);
                cards.show(root, CARD_DROP);
            } else {
                editor.updateSnapshot(snap);
                cards.show(root, CARD_EDITOR);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) apply.run();
        else SwingUtilities.invokeLater(apply);
    }

    public static void launch() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        try {
            EditorState state = new EditorState();
            MainFrame frame = new MainFrame(state);
            frame.setVisible(true);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(
                    null, "Failed to initialize temporary workspace: " + e.getMessage(),
                    "Startup Error", JOptionPane.ERROR_MESSAGE);
        }
    }
}
