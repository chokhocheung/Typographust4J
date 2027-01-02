# Typographust4J

[繁體中文](README.md) | **English**

**Typographust4J** is a desktop **Variable Font creator and editor** rewritten in pure Java (OpenJDK 27 + Swing). Upload a single static font (or multiple weights and italics from the same family), synthesize or combine `wght`, `wdth`, `slnt`, `ital`, `opsz`, `GRAD`, and custom axes, preview every coordinate live, and export either a standard OpenType **variable `.ttf`** or a **`.zip` of flattened static `.ttf` files**.

> **Credit & Origin**: This project is derived from [**delarryguilherme-ctrl/Typographust**](https://github.com/delarryguilherme-ctrl/Typographust/) by **Guilherme Delarry**. Its core feature set, UI concept, variation model, and foundational algorithms originate from and pay credit to the original repository.

---

## What is a Variable Font?

An **OpenType Variable Font** packs an entire range of font styles—such as weights, widths, slants, and optical sizes—into a **single font file**.

Instead of shipping separate static `.ttf`/`.otf` files for Thin, Light, Regular, Bold, Black, and Italic, a variable font stores one base outline table (`glyf`) plus per-point coordinate deltas (`gvar`) along continuous design axes (e.g., `wght`, `wdth`, `slnt`). Operating systems, browsers, and design tools can smoothly interpolate any intermediate style while still exposing familiar **Named Instances** (such as `Regular`, `SemiBold`, and `Bold`) in standard font menus.

---

## Features

### Shared Core Features (from the Original Typographust)
- **Multi-format font input**: Supports `.ttf`, `.otf` (CFF / CFF2), `.woff`, `.woff2` (optional `org.brotli:dec`), `.ttc`, and `.otc` collections.
- **Single-font synthesis & multi-face families**:
  - Synthesize weight, width, slant, optical size, and grade axes from a single static master.
  - Upload multiple weights or italics from the same family to assemble **drawn masters** and **corner masters** (e.g., Bold Italic), automatically falling back to synthesis for unmatched glyphs.
- **Axis & per-position master editing**:
  - 6 built-in registered OpenType axis presets: `wght` (Weight), `wdth` (Width), `slnt` (Slant), `ital` (Italic), `opsz` (Optical Size), and `GRAD` (Grade).
  - Add custom 4-character axis tags.
  - Insert or remove stops (masters) at any position, fine-tune 8 deformation controls, and inspect strain warnings.
- **Tabular / proportional figure generation (`tnum` / `pnum`)**: Detects digits and figure alternates, derives `.tf`/`.pf` glyphs, and writes `GSUB` Type 7 Extension substitutions.
- **Named Instances management**: Generates standard instances automatically; supports capturing current coordinates, inline renaming, jumping to an instance, and deletion.
- **Four-mode live preview**:
  - **Text**: Large editable specimen with size, line height, tracking, and alignment controls.
  - **Waterfall**: Multi-size readability stack.
  - **Glyphs**: Full glyph repertoire grid.
  - **Numbers**: Side-by-side `tnum` / `pnum` figure comparison.
- **Dual export**:
  - Export a single OpenType **variable `.ttf`** (`fvar`, `gvar`, `STAT`, `OS/2`, etc.).
  - Export a **`.zip` archive** containing flattened static `.ttf` files for every named instance.

### Additions & Improvements in Typographust4J
- **Automated script-aware stem & weight profiling (`Auto` / `Declared` / `Manual`)**: Classifies Latin, CJK sans, high-contrast serif (Ming/Song), and brush/calligraphic faces automatically, with manual weight anchor override and a **`Reset`** button.
- **Dual-mode `Manual weight` override**:
  - **`Bake glyf` (default)**: Keeps `fvar.wght.def` and `OS/2.usWeightClass` at the font's declared weight while baking the stroke offset directly into the base `glyf` outlines, so every app (including non-VF apps) displays the bolder/thinner default immediately. Keeps compact `100, 700, 900` anchor stops with **no extra master bloat**.
  - **`Re-anchor`**: Leaves base `glyf` untouched and moves `wght.def` and `OS/2.usWeightClass` to the overridden weight.
- **`Prune` button for compact masters**: Removes redundant intermediate synthetic stops to substantially shrink `gvar` and output file size.
- **Separated `Family` name vs. `File name`**: Header `Family` writes to OpenType `name` records, while Export `File name` defaults to the source filename stripped of weight/italic/VF tokens plus `-VF` (no `[wght,ital]` suffix). Static `.zip` entries use the same prefix.
- **Export completion dialogs**: Shows a confirmation or error dialog with output path and file size when writing `.ttf` or `.zip` finishes.

---

## Main Differences from the Original `Typographust`

| Area | Original `Typographust` (Web / TypeScript) | `Typographust4J` (Desktop / Java) |
| --- | --- | --- |
| **Platform & dependencies** | Browser-based web app | Native desktop app (OpenJDK 27 + Swing + Graphics2D, **zero external UI frameworks**, no Gradle/Maven) |
| **Large-font memory architecture** | Loads entire font bytes, full glyph arrays, and master deltas into memory (tens of thousands of CJK glyphs easily OOM) | **Per-Glyph Streaming** + disk-backed `TempStore` + `FileChannel.read` pread + SoA `CompactGlyph` (~9 B/pt). Tested on **49,370-glyph** `mingliub.ttc` under **`-Xmx32m`** |
| **Live preview engine** | Loads full generated `.ttf` Blob into browser `@font-face` | **`VariableFontReader`** decodes `preview.ttf` and `gvar` directly from disk (**IUP decoding** + **512-entry LRU**), computing only visible glyphs |
| **CJK weight detection** | Single constant `REGULAR_STEM_RATIO = 0.082` (misclassifies most CJK fonts as weight `100`) | Pure-geometry auto-classification: `GENERAL`, `CJK_SANS`, `CJK_HIGH_CONTRAST`, `CJK_BRUSH`; separates `anchorStem`, `transformStem`, `minStroke`, and `latinStem` |
| **CJK Bold & outline quality** | Uniform `WEIGHT_RATIO = 1.17`, isotropic offset, `MAX_MITER = 2.0`, no counter/thin-stroke clamping | Calibrated across 23 real CJK fonts (incl. **`Noto Sans TC`** & **`Noto Serif TC`**) with asymmetric bold/light ratios and `yWeightRatio` (`0.08` for Ming/Song hairlines), `MAX_MITER = 1.45`, `ADVANCE_COMPENSATION = 0.55`, centered fixed-advance full-width CJK glyphs, counter-fill & thin-stroke clamping, exact line-line intersections, and per-glyph Latin/CJK stroke scaling |
| **Manual weight override** | Not available | `Auto` / `Declared` / `Manual` toggle with **`Bake glyf`** and **`Re-anchor`** override modes |
| **Output size optimization** | 8 default `wght` stops; dense `gvar` point encoding; keeps stale bitmap cache tables | Compact default stops (**`100, 700, 900`**) + `Prune` button; lossless **`gvar` IUP sparse encoding**; drops stale `EBDT`/`EBLC`/`EBSC`/`CBDT`/`CBLC`/`sbix` tables |
| **Static `.zip` export** | Keeps all static `.ttf` outputs and full `.zip` in memory | **`StaticZipWriter`** flattens one instance at a time directly into a `STORED` ZIP on a background virtual thread from a stable temp copy |
| **File naming & desktop UX** | Single `familyName` with `[wght,ital]` in filenames; fixed sidebar layout | Separated `Family` & `File name` (no `[wght,ital]`); resizable, persisted `JSplitPane` sidebars; wrapping toolbar; horizontal & vertical preview scrollbars; pinned `ExportCard`; DPI-aware initial window sizing; solid-opaque inputs preventing repaint ghosting |

---

## Quick Start

### Requirements
- **OpenJDK 27** (or compatible JDK with `javac` and `jar`)
- *Optional*: `org.brotli:dec` JAR on the classpath (only required to decode `.woff2` files)

### Build the Executable JAR

**Windows (PowerShell):**
```powershell
.\build-jar.ps1
```

**macOS / Linux:**
```bash
chmod +x build-jar.sh
./build-jar.sh
```

This creates `dist/Typographust4J.jar`.

### Run
```bash
java -jar dist/Typographust4J.jar
```

You can also pass a custom heap size (e.g., `-Xmx256m`) if desired.

---

## Limitations

- Synthetic weights are in-place vertex offsets (improved with counter clamping, thin-stroke protection, exact line-line intersections, and anisotropic compensation, though still not a substitute for hand-drawn masters).
- Synthetic italics apply geometric shear only and do not redesign glyph topology (e.g., single-storey `a` or cursive joins).
- Bitmap-only and SVG-only fonts are rejected.
- CFF2 variable sources are read at their default instance only.
- WOFF2 decoding requires adding `org.brotli:dec` to the classpath.

---

## Detailed Documentation

- [SPEC_NEW.md](SPEC_NEW.md) — Current full technical specification (with `[★ 改良]` markers)
- [SKELETON_PLAN_NEW.md](SKELETON_PLAN_NEW.md) — Current architecture & milestone plan
- [LARGE_FONT_ARCHITECTURE.md](LARGE_FONT_ARCHITECTURE.md) — Constant-heap streaming architecture for huge CJK fonts
- [STEM_WEIGHT_DESIGN.md](STEM_WEIGHT_DESIGN.md) — Automated CJK/Latin stem classification & weight calibration
- [CJK_BOLD_TUNING_DESIGN.md](CJK_BOLD_TUNING_DESIGN.md) — CJK Bold (700) optical tuning design
- [DEFORMATION_IMPROVEMENTS.md](DEFORMATION_IMPROVEMENTS.md) — Outline deformation quality improvements
- Original baseline docs: [SPEC.md](SPEC.md) · [SKELETON_PLAN.md](SKELETON_PLAN.md)
