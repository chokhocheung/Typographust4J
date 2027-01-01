package com.typographust.app;

import com.typographust.font.SourceFace;
import com.typographust.font.SourceFont;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.synthesis.FigurePlanner;
import com.typographust.font.table.VariableFontReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Immutable UI snapshot of editor state, published cleanly onto the Swing EDT.
 */
public record EditorSnapshot(
        SourceFont source,
        List<SourceFace> faces,
        WeightAnchorMode weightAnchorMode,
        int manualWeight,
        WeightOverrideMode weightOverrideMode,
        FigurePlanner.FigureOptions figures,
        FigurePlanner.FigureInfo figureInfo,
        boolean loading,
        String loadError,
        String familyName,
        String outputFileName,
        List<AxisModels.AxisDef> axes,
        List<AxisModels.CornerMaster> corners,
        List<AxisModels.NamedInstance> instances,
        String selectedAxisId,
        Map<String, Double> coords,
        PreviewSettings preview,
        VariableFontReader previewReader,
        Path previewFile,
        long previewSizeBytes,
        int masterCount,
        List<String> buildWarnings,
        boolean building,
        boolean exportingStatics,
        String exportProgress,
        String buildError,
        List<String> issues
) {
    public enum WeightAnchorMode {
        AUTO, DECLARED, MANUAL
    }

    public enum WeightOverrideMode {
        REANCHOR, BAKE
    }

    public enum PreviewMode {
        TEXT, WATERFALL, GLYPHS, NUMBERS
    }

    public enum TextAlign {
        LEFT, CENTER
    }

    public record PreviewSettings(
            PreviewMode mode,
            String text,
            double size,
            double lineHeight,
            double letterSpacing,
            TextAlign align
    ) {
        public static final String DEFAULT_SAMPLE = "Handgloves\nVariable typography 0123";

        public static PreviewSettings defaults() {
            return new PreviewSettings(PreviewMode.TEXT, DEFAULT_SAMPLE, 96, 1.15, 0.0, TextAlign.LEFT);
        }

        public PreviewSettings withMode(PreviewMode v) {
            return new PreviewSettings(v, text, size, lineHeight, letterSpacing, align);
        }

        public PreviewSettings withText(String v) {
            return new PreviewSettings(mode, v, size, lineHeight, letterSpacing, align);
        }

        public PreviewSettings withSize(double v) {
            return new PreviewSettings(mode, text, v, lineHeight, letterSpacing, align);
        }

        public PreviewSettings withLineHeight(double v) {
            return new PreviewSettings(mode, text, size, v, letterSpacing, align);
        }

        public PreviewSettings withLetterSpacing(double v) {
            return new PreviewSettings(mode, text, size, lineHeight, v, align);
        }

        public PreviewSettings withAlign(TextAlign v) {
            return new PreviewSettings(mode, text, size, lineHeight, letterSpacing, v);
        }
    }

    public boolean canExport() {
        return previewFile != null && !building && issues.isEmpty();
    }

    public String sanitizedOutputFileStem() {
        String raw = (outputFileName == null || outputFileName.isBlank())
                ? deriveOutputFileName(source != null ? source.fileName() : familyName)
                : outputFileName;
        return sanitizeFileStem(raw);
    }

    public String suggestedFileName() {
        return sanitizedOutputFileStem() + ".ttf";
    }

    public String suggestedStaticZipName() {
        return sanitizedOutputFileStem() + "-static.zip";
    }

    /**
     * Derives the default output file name stem from the uploaded source font file name:
     * strips extension, weight/italic/VF tokens, cleans dangling separators, and appends {@code "-VF"}.
     */
    public static String deriveOutputFileName(String sourceFileName) {
        if (sourceFileName == null || sourceFileName.isBlank()) return "Font-VF";
        String stem = sourceFileName.replaceFirst("\\.[^.]+$", "").trim();
        String original = stem;

        String prev;
        do {
            prev = stem;
            // Remove delimiter-bounded weight/style/VF tokens (case-insensitive)
            stem = stem.replaceAll(
                    "(?i)(?:^|[-_\\s]+)(?:extralight|ultralight|semibold|demibold|extrabold|ultrabold|thin|hairline|light|regular|normal|book|roman|medium|bold|black|heavy|italic|oblique|slanted|variable|vf)(?=$|[-_\\s]+)",
                    "");
            // Remove trailing CamelCase weight/style/VF tokens (e.g. RobotoBoldItalic -> Roboto)
            stem = stem.replaceAll(
                    "(?<=[a-z0-9])(?:ExtraLight|UltraLight|SemiBold|DemiBold|ExtraBold|UltraBold|Thin|Hairline|Light|Regular|Normal|Book|Roman|Medium|Bold|Black|Heavy|Italic|Oblique|Slanted|Variable|VF)$",
                    "");
            // Clean leading/trailing separators
            stem = stem.replaceAll("^[-_\\s]+|[-_\\s]+$", "");
        } while (!stem.equals(prev));

        // Collapse multiple separators
        stem = stem.replaceAll("\\s+", " ").replaceAll("[-_]{2,}", "-");
        if (stem.isBlank()) {
            stem = original.isBlank() ? "Font" : original;
        }
        return sanitizeFileStem(stem) + "-VF";
    }

    /** Strips illegal filesystem characters and any trailing {@code .ttf} extension from a file stem. */
    public static String sanitizeFileStem(String raw) {
        if (raw == null) return "Font-VF";
        String s = raw.trim().replaceFirst("(?i)\\.ttf$", "");
        s = s.replaceAll("[\\\\/:*?\"<>|]", "").trim();
        return s.isEmpty() ? "Font-VF" : s;
    }
}
