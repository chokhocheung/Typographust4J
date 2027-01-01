# Typographust4J 實作骨架規劃書

> 本文件依據 [SPEC.md](SPEC.md) 與已確認的技術決策制定，作為後續在 IntelliJ IDEA 逐檔開發的實作藍圖（**目前僅規劃骨架，尚未建立 `.java` 檔案**）。
>
> > [!IMPORTANT]
> > **針對數萬字巨大 CJK 字型的低記憶體／串流架構升級**，請一併參閱 [LARGE_FONT_ARCHITECTURE.md](LARGE_FONT_ARCHITECTURE.md)。實際開發時將以該文件的 `TableSource`、`CompactGlyph`、`GlyphReader`、`CompiledModel`、串流 `SfntBuilder` 與 `VariableFontReader` 預覽快取為準，取代任何全量 `byte[]` / `Glyph[]` 駐留設計。

## 1. 已確認的技術決策

| 項目 | 決策 | 說明 |
| --- | --- | --- |
| 建置工具 | **IntelliJ 原生 `.iml`**（無 Gradle / Maven） | 維持 `src/` 作為 source root；若需 WOFF2 解壓，將 `org.brotli:dec` JAR 放入 `lib/` 並手動加入 Module Dependencies。 |
| JDK 版本 | **Java 25+**（對齊現有 `src/Main.java`） | 善用 `record`、`sealed interface`、switch expressions、`Math.clamp`、`var`。 |
| GUI 與即時預覽 | **Swing + Graphics2D**（零外部 UI 框架） | 直接由 `FontBuilder.instantiate(base, masters, coords)` 取得展平輪廓，轉 `Path2D.Double` 自繪即時預覽。 |
| 非同步排程 | **JDK 內建並發 API** | `ScheduledExecutorService`（260ms debounce）+ `ExecutorService` + `AtomicLong buildTicket` + 合作式中斷檢查。 |
| 驗證方式 | **CLI `SmokeCli` + `fontTools`** | 核心字型引擎完全不依賴 Swing/AWT，可獨立於 headless 環境編譯與驗證。 |

---

## 2. 分層架構與依賴方向

嚴格維持**單向依賴**，`font` 核心層完全零 UI、零 `java.awt` 依賴：

```mermaid
flowchart TD
    UI["com.typographust.ui<br/>(Swing + Graphics2D + 自訂 CardSlider)"]
    CLI["com.typographust.cli<br/>(SmokeCli 無介面驗證)"]
    APP["com.typographust.app<br/>(EditorState, BuildScheduler, PreviewLayout)"]
    FONT["com.typographust.font<br/>(純 Java 字型引擎，零 UI/AWT 依賴)"]

    UI --> APP
    UI --> FONT
    CLI --> FONT
    APP --> FONT
```

- **Swing 即時預覽效能與低記憶體策略（已對齊 [LARGE_FONT_ARCHITECTURE.md](LARGE_FONT_ARCHITECTURE.md)）**：
  - 編輯 `axes` / `stops` / `deformation` / `figures` / `faces` → 觸發 `BuildScheduler`（debounce 260ms）背景以 **per-glyph streaming** 方式重算並輸出 **`preview_<ticket>.ttf`** 至 session 暫存目錄。
  - 拖動底部軸滑桿（`coords`）→ **不需重編譯整份字型，也不需將 65k 字的 `DesignSpace` 常駐記憶體**！改由唯讀的 `VariableFontReader`（`FileChannel` + 512 字元 LRU 快取）只針對畫面可見的 20–150 個字元即時讀取 `glyf` + `gvar` shared tuples 累加 deltas 並繪製 `Graphics2D`。

---

## 3. 目錄與檔案骨架（`src/com/typographust/`）

```text
Typographust4J/
├── Typographust4J.iml              # 維持現狀（未來需要 WOFF2 時於 lib/ 加 JAR 並設為 Module Library）
├── SPEC.md                         # 完整功能與演算法規格書
├── SKELETON_PLAN.md                # 本文件
├── lib/                            # （選用，之後需要 WOFF2 時才建立）放入 brotli decoder JAR
└── src/
    ├── Main.java                   # 啟動入口：SwingUtilities.invokeLater(MainFrame::launch)
    └── com/typographust/
        ├── font/
        │   ├── io/
        │   │   ├── BinaryReader.java         # Big-Endian 讀取器 (u8/i8/u16/i16/u32/i32/f2dot14/tag)
        │   │   ├── BinaryWriter.java         # Big-Endian 寫入器 (fixed/f2dot14/pad/patchU16/patchU32)
        │   │   ├── TempStore.java            # Session 暫存目錄管理與自動清理
        │   │   ├── TableSource.java          # FileSlice / MemoryBytes（避免大表駐留 byte[]）
        │   │   └── SfntBuilder.java          # Streaming 表目錄、transferTo、64KB 緩衝 checksum
        │   ├── container/
        │   │   ├── RawFace.java              # record: Map<String, TableSource>, outlines, format, index, count
        │   │   ├── FontContainerReader.java  # TTF/OTF/TTC/OTC/WOFF1(串流暫存)/WOFF2 派發
        │   │   └── Woff2Decoder.java         # 串流 Brotli 解壓暫存 + 逐字元 reconstructGlyf/Hmtx
        │   ├── outline/
        │   │   ├── CompactGlyph.java         # SoA 原始型別陣列 (~9 B/pt) + GlyphScratch 重用緩衝
        │   │   ├── GlyphReader.java          # 按需單字元讀取介面 (FileChannel + LRU cache)
        │   │   ├── FontMetrics.java          # record FontMetrics(int unitsPerEm, int numGlyphs, int ascender, int descender)
        │   │   ├── GlyfGlyphReader.java      # TrueType 單字元讀取、composite 分解(LRU 256)、writeGlyph
        │   │   ├── CffGlyphReader.java       # CFF1/CFF2 索引常駐 + 單字元 Type 2 charstring 直譯
        │   │   ├── CurveAligner.java         # 單字元對齊/升階/聯合二次化 (CompactGlyph 版)
        │   │   └── StandardNames.java        # MAC_GLYPH_NAMES(258), CFF_STANDARD_STRINGS(391), STANDARD_ENCODING
        │   ├── table/
        │   │   ├── CmapParser.java           # format 0/4/6/12/13 + symbol U+F020..F0FF 鏡射
        │   │   ├── PostCodec.java            # format 1/2/3 解析、italicAngle、buildPostWithNames、uniqueNames
        │   │   ├── NameCodec.java            # format 0 讀寫、Windows 3/1/0x0409 優先、postScriptSafe
        │   │   ├── GsubEditor.java           # 串流前置 Type 7 Extension + transferTo 保留原 GSUB
        │   │   ├── FvarStatBuilder.java      # fvar v1.0 & STAT v1.2 (format 1 axis values)
        │   │   ├── GvarBuilder.java          # 單字元 RLE tuple 編碼、Shared Tuples、4 phantom points
        │   │   └── VariableFontReader.java   # Disk-backed 預覽讀取器 (glyf + gvar + 512 LRU)
        │   ├── synthesis/
        │   │   ├── StemMeasurer.java         # 抽樣 ≤500 字元掃描線量測 stem、WEIGHT_RATIO=1.17、inferWeight
        │   │   ├── Deformation.java          # 8 欄位 record + IDENTITY/embolden/apply/lerp
        │   │   ├── AxisModels.java           # AxisStop/CornerMaster/AxisDef/NamedInstance/預設配方/驗證/strain
        │   │   ├── FigurePlanner.java        # 僅預處理 0–9 及其 GSUB 變體 (~10–30 字元)
        │   │   └── VariationModel.java       # CompiledModel (預計算拓樸) + 單字元增量求解
        │   ├── SourceFace.java               # 持有 GlyphReader + TableSource (無全量 glyphs)
        │   ├── DrawnFace.java                # 持有 GlyphReader + int[] glyphMap (無全量展開)
        │   ├── FaceRole.java                 # sealed interface: Default | Master | Excluded
        │   ├── SourceFont.java               # 已組裝家族模型 (disk-backed)
        │   ├── FamilyAssembler.java          # 分群、placeWeights、matchGlyphs、stripVariationData
        │   ├── FontBuilder.java              # per-glyph streaming 建置 variable .ttf & 單實例 static .ttf
        │   └── StaticZipWriter.java          # 一次展平一個 instance 串流寫入 ZipOutputStream
        ├── app/
        │   ├── EditorSnapshot.java           # 不可變 UI 快照 record（供 Swing EDT 安全讀取）
        │   ├── EditorState.java              # 狀態管理（對應 store.ts：assemble 保留規則、CRUD、變更通知）
        │   ├── BuildScheduler.java           # 260ms debounce + buildTicket + 合作式取消 + 獨立 static export 執行緒
        │   └── PreviewTextLayout.java        # 文字→gid 序列、cmap 查詢、tnum/pnum 即時對映表（供 PreviewCanvas）
        ├── cli/
        │   └── SmokeCli.java                 # 對應 scripts/smoke.ts：命令列建置 variable .ttf + 抽樣 static .ttf
        └── ui/
            ├── Theme.java                    # SPEC §3.1 深色色票、字型、圓角、間距常數
            ├── LogoIcon.java                 # Graphics2D 繪製品牌 "d" 圖示
            ├── MainFrame.java                # 頂層 JFrame：切換 DropzonePanel 與 EditorPanel
            ├── DropzonePanel.java            # 拖放上傳起始頁 + Spinner + 錯誤提示
            ├── EditorPanel.java              # Header + 三欄式 BorderLayout / SplitPane 骨架
            ├── HeaderBar.java                # Logo + 標題 + FamilyNameField + compiling 指示
            ├── AxisPanel.java                # 左欄 320px：AddAxis 展開區 + AxisCard 列表 + validation notes
            ├── AxisCard.java                 # 手風琴卡片：name/tag/min/def/max/StopChips/DeformationEditor/hidden/Remove
            ├── InspectorPanel.java           # 右欄 300px：整體可捲動容器
            ├── SourceCard.java               # Sources 角色清單（default 單選、drawn%、▲、啟用勾選、×）、資訊表、警告
            ├── NumbersCard.java              # tnum/pnum 狀態、開關核取方塊、Tabular width 滑桿
            ├── InstanceListCard.java         # Auto / Capture、行內更名、▸ 跳轉、高亮目前座標、× 刪除
            ├── ExportCard.java               # Masters/Size、Download variable .ttf、Statics .zip · N files
            ├── PreviewPanel.java             # 中欄：工具列（4 模式 Toggle + size/lh/ls/align）+ 畫布 + AxisSliderBar
            ├── PreviewCanvas.java            # Graphics2D 自繪 Text / Waterfall / Glyphs / Numbers（60fps instantiate）
            ├── GlyphPathConverter.java       # TrueType Glyph (含隱含 on-curve 與全 off-curve) → Path2D.Double
            ├── AxisSliderBar.java            # 底部 RWD 網格即時軸滑桿列
            └── widgets/
                ├── CardSlider.java           # 全幅卡片式滑桿（磁吸、橡皮筋、800ms 長按編輯、避讓、鍵盤連發修正）
                ├── ScrubNumberField.java     # 標籤水平拖曳數字欄（size/lh/ls）
                ├── SegmentedToggle.java      # 分段切換按鈕組
                ├── FlatButton.java           # solid / ghost / quiet / danger 四變體按鈕
                ├── NoteBanner.java           # muted / warn / danger 圓角提示框
                └── DarkScrollBarUI.java      # 對應 .scroll-thin 細暗色捲軸
```

共約 **54 個檔案**（核心字型引擎 24 個、應用層 4 個、CLI 1 個、UI 層 25 個），職責與 [SPEC.md](SPEC.md) 原專案一一對應，沒有多餘的抽象框架層。

---

## 4. 核心型別與關鍵介面簽章

### 4.1 輪廓與字型建置層（`com.typographust.font`）

```java
// outline/
public record Point(double x, double y, boolean on) {}
public record Glyph(int[] endPts, Point[] points, int advance, int lsb) {}
public record FontMetrics(int unitsPerEm, int numGlyphs, int ascender, int descender) {}

// synthesis/
public record Deformation(
    double weight, double grade, double slant,
    double widthScale, double heightScale,
    double tracking, double advanceDelta, double yShift
) {
    public static final Deformation IDENTITY = new Deformation(0, 0, 0, 1, 1, 0, 0, 0);
    public boolean isIdentity() { ... }
    public Glyph applyTo(Glyph source) { ... }
    public static Deformation lerp(Deformation a, Deformation b, double t) { ... }
}

// FaceRole.java
public sealed interface FaceRole permits FaceRole.Default, FaceRole.Master, FaceRole.Excluded {
    String id(); double weight(); boolean italic();
    record Default(String id, double weight, boolean italic) implements FaceRole {}
    record Master(String id, double weight, boolean italic, int drawn, int total) implements FaceRole {}
    record Excluded(String id, double weight, boolean italic, String reason) implements FaceRole {}
}

// FontBuilder.java — 關鍵：提供只針對部分 glyph IDs 的 instantiate() 重載，讓 Swing 預覽零卡頓
public record DesignSpace(Glyph[] base, Master[] masters, FigurePlan plan) {}
public record BuildOptions(String familyName, List<AxisDef> axes, List<NamedInstance> instances,
                           List<CornerMaster> corners, FigureOptions figures) {}
public record BuildResult(byte[] data, int masterCount, List<String> warnings) {}
public record StaticFont(String fileName, String styleName, byte[] data) {}

public final class FontBuilder {
    public static DesignSpace designSpace(SourceFont source, BuildOptions options);
    public static Glyph[] instantiate(Glyph[] base, Master[] masters, double[] normalizedCoords);
    public static Glyph instantiateGlyph(Glyph[] base, int[] pointOffsets, Master[] masters,
                                         double[] normalizedCoords, int gid);
    public static BuildResult buildVariableFont(SourceFont source, BuildOptions options, DesignSpace ds);
    public static List<StaticFont> buildStaticFonts(SourceFont source, BuildOptions options, DesignSpace ds);
}
```

### 4.2 WOFF2 解碼器的無依賴隔離（`Woff2Decoder.java`）

因為目前不導入 Gradle/Maven，`Woff2Decoder` 建議透過最小解壓介面隔離 `org.brotli:dec`：
- 未放入 `lib/dec-*.jar` 時，整個專案仍可**零外部依賴直接編譯與執行**（支援 `.ttf`、`.otf`、`.ttc`、`.otc`、`.woff`）。
- 嘗試開啟 `.woff2` 時，若 classpath 找不到 `org.brotli.dec.BrotliInputStream`，直接回傳明確訊息：`"WOFF2 需要將 brotli decoder JAR (org.brotli:dec) 加入 lib/ 與模組依賴"`。
- 放入 JAR 後以 `ServiceLoader` 或反射 `Class.forName("org.brotli.dec.BrotliInputStream")` 呼叫即可啟用完整 WOFF2 支援。

### 4.3 應用層狀態與取消機制（`com.typographust.app`）

```java
// BuildScheduler.java
public final class BuildScheduler implements AutoCloseable {
    // 260ms debounce + AtomicLong ticket + 單一預覽背景執行緒 + 獨立 static 匯出執行緒
    public void schedulePreviewBuild(SourceFont source, BuildOptions options, Consumer<BuildOutcome> onEdt);
    public void cancelPreviewBuild();
    public void exportStatics(SourceFont source, BuildOptions options, Consumer<StaticExportOutcome> onEdt);
}
```

- 在 `FamilyAssembler`、`FontBuilder.designSpace()`、`VariationModel.solve()`、`GvarBuilder.build()` 的主要字元迴圈內提供可選的 `LongSupplier / BooleanSupplier cancelled` 檢查（或 `Thread.currentThread().isInterrupted()`），讓過時編譯能於數毫秒內收斂退出。
- 所有對 Swing UI 的回呼統一經 `SwingUtilities.invokeLater(...)` 送回 EDT。

---

## 5. Swing + Graphics2D 關鍵設計細節

### 5.1 `GlyphPathConverter`（TrueType 二次貝茲轉 `Path2D.Double`）

TrueType `glyf` 輪廓需要正確處理三種狀況（與 `curves.ts` 規則一致）：
1. **一般點序**：`on` → `off` → `on` 使用 `path.quadTo(off.x, off.y, nextOn.x, nextOn.y)`。
2. **連續兩個 `off` 點**：兩者中點 `((p1.x + p2.x)/2, (p1.y + p2.y)/2)` 是隱含的 `on` 點。
3. **整條輪廓全是 `off` 點**（合法 TrueType 圓形）：以 `mid(pts[0], pts[n-1])` 作為起點與終點，`moveTo` 後依序 `quadTo`。
4. **座標軸翻轉**：字型座標 Y 向上、Swing Y 向下；對每個點套用 `sx = originX + x * scale`、`sy = baselineY - y * scale`（或直接用 `AffineTransform.translate + scale(scale, -scale)` 繪製，並使用 `Path2D.WIND_NON_ZERO`）。

### 5.2 `PreviewCanvas` 四模式繪製規格

| 模式 | 資料來源 | 排版與渲染要點 |
| --- | --- | --- |
| **Text** | `preview.text` | 依 `\n` 換行，逐字查 `cmap` 取得 `gid` → 呼叫 `instantiateGlyph` → 累計 `advance + letterSpacing * em` 繪製。編輯支援：點擊或按編輯鈕切換至覆蓋的透明／深色 `JTextArea`（完整支援系統輸入法與中文組字！），完成後立即更新 `preview.text`。 |
| **Waterfall** | `preview.text` 首行（空則 `"Handgloves"`） | 依序以 `[14, 18, 24, 32, 44, 60, 84]` px 繪製，左側寬 `36px` 畫 monospace 字級標籤，超出畫布寬度直接 clip。 |
| **Glyphs** | 固定 133 字元 `GLYPH_SET` | 自適應網格（欄最小寬 `72px`、格高 `72px`、字級 `30px`）；只 `instantiateGlyph` 目前捲動可視範圍（`getClipBounds()`）內的格子，確保極大字型也流暢。 |
| **Numbers** | 固定 6 列 `LEDGER` | 透過 `PreviewTextLayout` 直接區分原生數字與 `FigurePlan` 生成的 `.tf`/`.pf` 字元；右對齊計算整列寬度後從右往左定位繪製，無需依賴 OS OpenType shaper 即可準確呈現 `pnum` / `tnum` 對齊差異！ |

### 5.3 `CardSlider`（對應原 `Slider.tsx`）

- 繪製層（`paintComponent`）：圓角背景、左側填色進度條、9 條 10% 十分位刻度線（僅 hover/active 淡入）、左側 `tag + label`、右側 `value + suffix`、寬 `3px` 圓角把手（靠近文字時自動縮小降透明度 dodging）。
- 動畫驅動：單一 `javax.swing.Timer(16, ...)` 執行阻尼彈簧積分（目標 `pct`、`stretch`、`hoverAlpha`），靜止時自動 `timer.stop()` 不耗 CPU。
- 互動：
  - `MouseAdapter` + `MouseMotionAdapter`：拖曳超過 `4px` 即連續更新；拖出左右邊界超過 `20px` 死區套用 `rubber(d)` 曲線（最大 `26px`），必要時延伸繪製於預留 padding 或 `Border`。
  - 短按點擊：距十分位 `±0.035` 內磁吸並以 spring 動畫移動。
  - 數值區按住 `800ms`（一次性 `Timer`）：切換內嵌 `JTextField`（自動全選，`Enter`/focusLost 提交，`Esc` 取消）。
  - 雙擊：有 `resetTo` 時直接重置。
  - 鍵盤：`Left/Down/Right/Up`（`Shift` ×10）、`Home`/`End`、`Enter`，內部維護 `double latestValue` 防止 key repeat 吃步。

### 5.4 `DropzonePanel` 與拖放支援
- 使用 `new DropTarget(component, new DropTargetAdapter() { ... })` 處理 `DataFlavor.javaFileListFlavor`。
- `DropzonePanel` 與 `SourceCard` 共用同一個拖放過濾 helper（副檔名僅作提示，實際格式交由 `FontContainerReader` 依 magic bytes 判斷）。

---

## 6. 無 Gradle/Maven 的驗證與除錯方案

1. **獨立 `SmokeCli`**：
   - 在 IntelliJ 新增 Run Configuration 指向 `com.typographust.cli.SmokeCli`，參數格式完全比照原專案：
     `<input1.ttf> [input2.otf ...] <output.ttf>`
   - 輸出每個 face 角色、`stem`、字重校正結果、`figures` 狀態、各軸與 corner masters、耗時與 warnings，並同時輸出幾組 static `.ttf` 供檢查。
2. **結構與引擎 A/B 驗證（建議沿用 `SPEC.md §6`）**：
   - 透過 Python `fontTools` 讀取 `output.ttf`，檢查 `fvar`、`gvar`（確認為 **shared tuples** 而非 embedded peaks）、`STAT`、`head.checkSumAdjustment`、`maxp`、`OS/2`、`GSUB`、`name`。
   - 特別量測**兩母版之間的中間座標**（例如 `wdth=106, 112, 118`），確認與 `fontTools` 重存後的字型渲染結果完全一致。

---

## 7. 建議實作順序（6 個里程碑）

每個里程碑完成後都必須編譯通過並具備明確的驗收方式：

| 階段 | 預計撰寫檔案 | 驗收標準 |
| --- | --- | --- |
| **M1 — 基礎 I/O 與 TTF 讀取** | `BinaryReader/Writer`, `SfntBuilder`, `RawFace`, `FontContainerReader`（TTF/TTC/WOFF1）, `Point/Glyph/FontMetrics`, `GlyfCodec`, `CmapParser`, `PostCodec`, `NameCodec`, `StandardNames` | 用 `SmokeCli` 讀取本機 Arial / Noto 等 `.ttf`，印出正確 `numGlyphs`, `upem`, `cmap` 與 `familyName`，且原樣 `SfntBuilder` 重存後 `fontTools` 可正常開啟。 |
| **M2 — 單母版變體引擎** | `StemMeasurer`, `Deformation`, `AxisModels`, `GvarBuilder`, `FvarStatBuilder`, `SourceFace`, `DrawnFace`, `FaceRole`, `SourceFont`, `FamilyAssembler`(單檔模式), `FontBuilder`(單母版), `SmokeCli` | 單一 `.ttf` 可產出含 `fvar`/`gvar`(shared tuples)/`STAT`/`name` 的可變 `.ttf`；`fontTools` 驗證無誤且瀏覽器可拖動 `wght`/`wdth`/`ital`。 |
| **M3 — Swing 原型與即時預覽** | `Theme`, `LogoIcon`, `GlyphPathConverter`, `EditorSnapshot`, `EditorState`, `BuildScheduler`, `PreviewTextLayout`, `widgets/*`(含 `CardSlider`), `DropzonePanel`, `MainFrame`, `EditorPanel`, `HeaderBar`, `PreviewPanel`, `PreviewCanvas`, `AxisSliderBar`, `Main.java` | 可拖放 `.ttf` 開啟，在四種預覽模式間切換，拖動底部軸滑桿可 60fps 即時看到輪廓變化（先只接預覽與簡易匯出）。 |
| **M4 — 完整三欄編輯器 UI** | `AxisPanel`, `AxisCard`, `InspectorPanel`, `SourceCard`, `NumbersCard`, `InstanceListCard`, `ExportCard` | 完整支援新增/刪除/編輯軸與 Stop、strain 警示、Named Instance CRUD、下載 variable `.ttf`。 |
| **M5 — 多字型家族、CFF 與 WOFF2** | `CurveAligner`, `VariationModel`, 完整 `FamilyAssembler`（多字重+斜體+CornerMaster）, `CffParser`, `Woff2Decoder`（選配 `lib/dec-*.jar`） | 多字重家族（如 Regular + Bold + Italic + Bold Italic）組裝後，中間座標插值與 `fontTools` 完全一致；`.otf` 與 `.woff2` 正常轉二次曲線匯出。 |
| **M6 — 數字特性與靜態匯出** | `GsubEditor`, `FigurePlanner`, `FontBuilder.buildStaticFonts`, `StaticZipWriter` | `Numbers` 雙欄模式正確顯示比例 vs 等寬對齊；匯出 `.zip` 內所有靜態 `.ttf` 命名（RIBBI + Typographic）與輪廓皆與可變字型該座標完全一致。 |
