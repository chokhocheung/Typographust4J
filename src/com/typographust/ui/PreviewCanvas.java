package com.typographust.ui;

import com.typographust.app.EditorSnapshot;
import com.typographust.app.PreviewTextLayout;
import com.typographust.font.outline.CompactGlyph;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.table.VariableFontReader;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.io.IOException;
import java.util.List;
import javax.swing.JPanel;

/**
 * High-DPI Graphics2D preview surface rendering live {@code gvar}-interpolated outlines directly
 * from {@link VariableFontReader} (only visible glyphs are decoded; zero full-font RAM usage).
 */
public final class PreviewCanvas extends JPanel {
    private static final int[] WATERFALL_SIZES = {14, 18, 24, 32, 44, 60, 84};
    private static final String GLYPH_SET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
                    + ".,;:!?'\"()[]{}@#$%&*+-=/\\<>~^"
                    + "ÀÁÂÃÄÅÇÈÉÊËÌÍÎÏÑÒÓÔÕÖÙÚÛÜàáâãäåçèéêëìíîïñòóôõöùúûüß";

    private static final String[][] LEDGER = {
            {"Revenue", "1,111.11"},
            {"Costs", "808.47"},
            {"Margin", "9,302.64"},
            {"Growth", "17.10%"},
            {"Accounts", "41,071"},
            {"Total", "52,310.32"}
    };

    private static final int PAD_X = 32;
    private static final int PAD_Y = 36;

    private EditorSnapshot snapshot;
    private final CompactGlyph scratchGlyph = new CompactGlyph();
    private final Path2D.Double scratchPath = new Path2D.Double(Path2D.WIND_NON_ZERO);

    public PreviewCanvas() {
        setBackground(Theme.BG);
        setOpaque(true);
    }

    public void updateSnapshot(EditorSnapshot next) {
        this.snapshot = next;
        updatePreferredSize();
        repaint();
    }

    /** Recomputes preferred canvas dimensions (including horizontal width for overflow scrollbars). */
    public void refreshSize() {
        updatePreferredSize();
    }

    private void updatePreferredSize() {
        if (snapshot == null) {
            setPreferredSize(new Dimension(600, 400));
            return;
        }
        int availW = getParent() != null && getParent().getWidth() > 0 ? getParent().getWidth() : 800;
        EditorSnapshot.PreviewSettings p = snapshot.preview();
        VariableFontReader reader = snapshot.previewReader();
        double[] normCoords = (reader != null) ? normalizedCoords(snapshot.axes(), snapshot.coords(), reader) : null;

        int w = availW;
        int h = switch (p.mode()) {
            case TEXT -> {
                String[] lines = p.text().split("\n", -1);
                if (reader != null) {
                    double scale = p.size() / reader.metrics.unitsPerEm();
                    double trackingPx = p.letterSpacing() * p.size();
                    double maxLineW = 0;
                    for (String line : lines) {
                        int[] gids = PreviewTextLayout.toGlyphIds(line, reader);
                        double lw = measureLineWidth(gids, reader, normCoords, scale, trackingPx);
                        if (lw > maxLineW) maxLineW = lw;
                    }
                    w = Math.max(availW, (int) Math.ceil(maxLineW) + PAD_X * 2);
                }
                yield Math.max(400, PAD_Y * 2 + (int) Math.ceil(lines.length * p.size() * p.lineHeight()) + 60);
            }
            case WATERFALL -> {
                double total = PAD_Y * 2;
                String firstLine = p.text().split("\n", -1)[0];
                if (firstLine.isBlank()) firstLine = "Handgloves";
                int[] gids = (reader != null) ? PreviewTextLayout.toGlyphIds(firstLine, reader) : null;
                double maxLineW = 0;
                for (int sz : WATERFALL_SIZES) {
                    if (reader != null) {
                        double scale = (double) sz / reader.metrics.unitsPerEm();
                        double trackingPx = p.letterSpacing() * sz;
                        double lw = measureLineWidth(gids, reader, normCoords, scale, trackingPx);
                        if (lw > maxLineW) maxLineW = lw;
                    }
                    total += sz * p.lineHeight() + 20;
                }
                if (reader != null) {
                    w = Math.max(availW, (int) Math.ceil(maxLineW) + PAD_X * 2 + 48);
                }
                yield Math.max(420, (int) Math.ceil(total));
            }
            case GLYPHS -> {
                int innerW = Math.max(144, availW - PAD_X * 2);
                int cols = Math.max(1, innerW / 72);
                int rows = (GLYPH_SET.length() + cols - 1) / cols;
                yield Math.max(420, PAD_Y * 2 + rows * 72);
            }
            case NUMBERS -> {
                w = Math.max(availW, 560);
                yield 500;
            }
        };

        Dimension nextPref = new Dimension(w, h);
        if (!nextPref.equals(getPreferredSize())) {
            setPreferredSize(nextPref);
            revalidate();
        }
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.enableQualityHints(g2);

        if (snapshot == null || snapshot.previewReader() == null) {
            g2.setFont(Theme.SANS_13);
            g2.setColor(Theme.FAINT);
            String msg = (snapshot != null && snapshot.building()) ? "Compiling preview…" : "Waiting for font…";
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(msg, (getWidth() - fm.stringWidth(msg)) / 2, getHeight() / 2);
            g2.dispose();
            return;
        }

        if (snapshot.building()) {
            Composite dim = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.45f);
            g2.setComposite(dim);
        }

        VariableFontReader reader = snapshot.previewReader();
        double[] normCoords = normalizedCoords(snapshot.axes(), snapshot.coords(), reader);
        EditorSnapshot.PreviewSettings p = snapshot.preview();

        switch (p.mode()) {
            case TEXT -> paintText(g2, reader, normCoords, p);
            case WATERFALL -> paintWaterfall(g2, reader, normCoords, p);
            case GLYPHS -> paintGlyphs(g2, reader, normCoords);
            case NUMBERS -> paintNumbers(g2, reader, normCoords, p);
        }
        g2.dispose();
    }

    private void paintText(
            Graphics2D g2, VariableFontReader reader, double[] normCoords, EditorSnapshot.PreviewSettings p) {
        double size = p.size();
        double scale = size / reader.metrics.unitsPerEm();
        double ascPx = reader.metrics.ascender() * scale;
        double lineAdvance = size * p.lineHeight();
        double trackingPx = p.letterSpacing() * size;
        int innerW = Math.max(100, getWidth() - PAD_X * 2);

        String[] lines = p.text().split("\n", -1);
        double baselineY = PAD_Y + ascPx;
        g2.setColor(Theme.TEXT);

        for (String line : lines) {
            int[] gids = PreviewTextLayout.toGlyphIds(line, reader);
            double lineW = measureLineWidth(gids, reader, normCoords, scale, trackingPx);
            double x = p.align() == EditorSnapshot.TextAlign.CENTER
                    ? PAD_X + (innerW - lineW) / 2.0
                    : PAD_X;
            drawGlyphRun(g2, gids, reader, normCoords, x, baselineY, scale, trackingPx);
            baselineY += lineAdvance;
        }
    }

    private void paintWaterfall(
            Graphics2D g2, VariableFontReader reader, double[] normCoords, EditorSnapshot.PreviewSettings p) {
        String firstLine = p.text().split("\n", -1)[0];
        if (firstLine.isBlank()) firstLine = "Handgloves";
        int[] gids = PreviewTextLayout.toGlyphIds(firstLine, reader);

        double y = PAD_Y;
        for (int sz : WATERFALL_SIZES) {
            double scale = (double) sz / reader.metrics.unitsPerEm();
            double ascPx = reader.metrics.ascender() * scale;
            double trackingPx = p.letterSpacing() * sz;
            double baselineY = y + ascPx;

            g2.setFont(Theme.MONO_10);
            g2.setColor(Theme.FAINT);
            String label = String.valueOf(sz);
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(label, PAD_X + 28 - fm.stringWidth(label), (int) Math.round(baselineY));

            g2.setColor(Theme.TEXT);
            drawGlyphRun(g2, gids, reader, normCoords, PAD_X + 48, baselineY, scale, trackingPx);
            y += sz * p.lineHeight() + 20;
        }
    }

    private void paintGlyphs(Graphics2D g2, VariableFontReader reader, double[] normCoords) {
        int innerW = Math.max(144, getWidth() - PAD_X * 2);
        int cell = 72;
        int cols = Math.max(1, innerW / cell);
        double gridW = cols * cell;
        int totalRows = (GLYPH_SET.length() + cols - 1) / cols;
        int gridH = totalRows * cell;

        // Outer hairline border
        g2.setColor(Theme.LINE);
        g2.draw(new RoundRectangle2D.Double(PAD_X, PAD_Y, gridW, gridH, 10, 10));

        double fontSize = 30.0;
        double scale = fontSize / reader.metrics.unitsPerEm();
        double ascPx = reader.metrics.ascender() * scale;
        double descPx = reader.metrics.descender() * scale;
        double vertCenterOffset = (ascPx + descPx) / 2.0;

        Rectangle clip = g2.getClipBounds();
        int[] gids = PreviewTextLayout.toGlyphIds(GLYPH_SET, reader);

        for (int i = 0; i < gids.length; i++) {
            int col = i % cols;
            int row = i / cols;
            int cx = PAD_X + col * cell;
            int cy = PAD_Y + row * cell;
            if (clip != null && (cy + cell < clip.y || cy > clip.y + clip.height)) continue;

            g2.setColor(Theme.LINE_SUBTLE);
            if (col > 0) g2.drawLine(cx, cy, cx, cy + cell);
            if (row > 0) g2.drawLine(cx, cy, cx + cell, cy);

            try {
                reader.instantiateGlyph(gids[i], normCoords, scratchGlyph);
                double advPx = scratchGlyph.advance * scale;
                double gx = cx + (cell - advPx) / 2.0;
                double baselineY = cy + cell / 2.0 + vertCenterOffset;
                scratchPath.reset();
                GlyphPathConverter.appendGlyph(scratchGlyph, gx, baselineY, scale, scratchPath);
                g2.setColor(Theme.TEXT);
                g2.fill(scratchPath);
            } catch (IOException ignored) {
            }
        }
    }

    private void paintNumbers(
            Graphics2D g2, VariableFontReader reader, double[] normCoords, EditorSnapshot.PreviewSettings p) {
        int fontSize = (int) Math.round(Math.max(14, Math.min(p.size() * 0.42, 46)));
        double scale = (double) fontSize / reader.metrics.unitsPerEm();
        double ascPx = reader.metrics.ascender() * scale;
        int gap = 24;
        int innerW = Math.max(300, getWidth() - PAD_X * 2);
        int colW = (innerW - gap) / 2;

        boolean hasPnum = reader.hasFigureFeature("pnum");
        boolean hasTnum = reader.hasFigureFeature("tnum");

        paintLedgerColumn(g2, reader, normCoords, PAD_X, PAD_Y, colW, fontSize, scale, ascPx,
                "PROPORTIONAL", "pnum", hasPnum ? "pnum" : null, !hasPnum);
        paintLedgerColumn(g2, reader, normCoords, PAD_X + colW + gap, PAD_Y, colW, fontSize, scale, ascPx,
                "TABULAR", "tnum", hasTnum ? "tnum" : null, !hasTnum);

        g2.setFont(Theme.SANS_11);
        g2.setColor(Theme.FAINT);
        int noteY = PAD_Y + 30 + LEDGER.length * (fontSize + 18) + 22;
        g2.drawString(
                "Both columns are right-aligned using GSUB pnum/tnum substitutions from the built variable font.",
                PAD_X, noteY);
    }

    private void paintLedgerColumn(
            Graphics2D g2, VariableFontReader reader, double[] normCoords,
            int x, int y, int w, int fontSize, double scale, double ascPx,
            String title, String tag, String featureTag, boolean missing) {
        g2.setFont(Theme.SANS_11);
        g2.setColor(Theme.FAINT);
        g2.drawString(title, x, y + 12);
        int tagX = x + g2.getFontMetrics().stringWidth(title) + 8;
        g2.setFont(Theme.MONO_10);
        g2.setColor(Theme.FAINT);
        g2.drawString(tag, tagX, y + 12);
        if (missing) {
            int warnX = tagX + g2.getFontMetrics().stringWidth(tag) + 8;
            g2.setColor(Theme.WARN);
            g2.drawString("not in this font", warnX, y + 12);
        }

        int tableY = y + 24;
        int rowH = fontSize + 18;
        int tableH = rowH * LEDGER.length;
        RoundRectangle2D card = new RoundRectangle2D.Float(x + 0.5f, tableY + 0.5f, w - 1f, tableH - 1f, 10f, 10f);
        g2.setColor(Theme.LINE);
        g2.draw(card);

        for (int i = 0; i < LEDGER.length; i++) {
            int ry = tableY + i * rowH;
            if (i > 0) {
                g2.setColor(Theme.LINE_SUBTLE);
                g2.drawLine(x + 1, ry, x + w - 1, ry);
            }
            g2.setFont(Theme.SANS_12);
            g2.setColor(Theme.FAINT);
            FontMetrics lfm = g2.getFontMetrics();
            g2.drawString(LEDGER[i][0], x + 16, ry + (rowH - lfm.getHeight()) / 2 + lfm.getAscent());

            int[] gids = PreviewTextLayout.toGlyphIds(LEDGER[i][1], reader);
            if (featureTag != null) {
                for (int k = 0; k < gids.length; k++) {
                    gids[k] = reader.substituteFigure(gids[k], featureTag);
                }
            }
            double lineW = measureLineWidth(gids, reader, normCoords, scale, 0);
            double gx = x + w - 16 - lineW;
            double baselineY = ry + (rowH - fontSize) / 2.0 + ascPx;
            g2.setColor(Theme.TEXT);
            drawGlyphRun(g2, gids, reader, normCoords, gx, baselineY, scale, 0);
        }
    }

    private double measureLineWidth(
            int[] gids, VariableFontReader reader, double[] normCoords, double scale, double trackingPx) {
        double w = 0;
        for (int i = 0; i < gids.length; i++) {
            try {
                reader.instantiateGlyph(gids[i], normCoords, scratchGlyph);
                w += scratchGlyph.advance * scale;
                if (i < gids.length - 1) w += trackingPx;
            } catch (IOException ignored) {
            }
        }
        return w;
    }

    private void drawGlyphRun(
            Graphics2D g2, int[] gids, VariableFontReader reader, double[] normCoords,
            double startX, double baselineY, double scale, double trackingPx) {
        double x = startX;
        for (int gid : gids) {
            try {
                reader.instantiateGlyph(gid, normCoords, scratchGlyph);
                if (scratchGlyph.pointCount > 0) {
                    scratchPath.reset();
                    GlyphPathConverter.appendGlyph(scratchGlyph, x, baselineY, scale, scratchPath);
                    g2.fill(scratchPath);
                }
                x += scratchGlyph.advance * scale + trackingPx;
            } catch (IOException ignored) {
            }
        }
    }

    private static double[] normalizedCoords(
            List<AxisModels.AxisDef> axes, java.util.Map<String, Double> coords, VariableFontReader reader) {
        double[] norm = reader.scratchCoords();
        int count = Math.min(norm.length, axes.size());
        for (int i = 0; i < count; i++) {
            AxisModels.AxisDef a = axes.get(i);
            double userVal = coords.getOrDefault(a.tag(), a.def());
            norm[i] = AxisModels.normalize(a, userVal);
        }
        return norm;
    }
}
