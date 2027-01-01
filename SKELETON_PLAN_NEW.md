# Typographust4J 實作架構與骨架書（新版 — `SKELETON_PLAN_NEW.md`）

> 本文件反映 `Typographust4J` **現時已完工版本（M1–M6 + 所有後續改良）**的真實專案架構、套件分層、核心介面與設計決策，並與 [SPEC_NEW.md](SPEC_NEW.md) 一一對應。原始規劃檔 [SKELETON_PLAN.md](SKELETON_PLAN.md) 保持不變以供對照。

---

## 1. 技術棧與環境基準

| 項目 | 現行決策 | 說明 |
| --- | --- | --- |
| 建置方式 | **IntelliJ 原生 `.iml`**（無 Gradle / Maven） | `src/` 為唯一 source root；編譯參數 `-Xlint:all,-serial -encoding UTF-8`。 |
| JDK 版本 | **OpenJDK 27.0.1.1** | 使用 `record`、`sealed interface`、switch expressions、`Math.clamp`、`var`、Virtual Threads（`Thread.ofVirtual()`）。 |
| GUI 框架 | **Swing + Graphics2D**（零外部 UI 依賴） | `Theme` 採深色實色輸入框（`alpha = 255`）避免局部重繪殘影。 |
| 記憶體架構 | **Constant-Heap ($O(1)$) Per-Glyph Streaming** | `TableSource`（`FileChannel.read` pread）+ `CompactGlyph`（SoA）+ `CompiledModel` + 64 KB 串流 `SfntBuilder` + 單實例串流 `StaticZipWriter`。 |
| 即時預覽 | **Disk-Backed `VariableFontReader`** | 直接讀取暫存 `preview_<ticket>.ttf` 之 `glyf` + `gvar`（含 **IUP 還原**與 `tnum`/`pnum` 對映表）+ **512-entry LRU**。 |
| 可選依賴 | `org.brotli:dec` JAR（僅 WOFF2） | 未放入 classpath 時仍完整編譯與支援 `.ttf`/`.otf`/`.ttc`/`.otc`/`.woff`；透過反射動態載入 `org.brotli.dec.BrotliInputStream`。 |

---

## 2. 分層架構與資料流

```mermaid
flowchart TD
    UI["com.typographust.ui + widgets<br/>(23 檔 · Swing + Graphics2D · JSplitPane · Preferences)"]
    CLI["com.typographust.cli<br/>(SmokeCli · 無介面驗證/壓測)"]
    APP["com.typographust.app<br/>(4 檔 · EditorState · BuildScheduler · EditorSnapshot · PreviewTextLayout)"]
    FONT["com.typographust.font<br/>(34 檔 · 純 Java 串流字型引擎，零 AWT/Swing 依賴)"]
    DISK[("Session TempStore<br/>FileChannel pread + 自動清理")]

    UI --> APP
    UI --> FONT
    CLI --> FONT
    APP --> FONT
    FONT <--> DISK
```

- **單向依賴**：`com.typographust.font` 完全不匯入 `java.awt.*` 或 `javax.swing.*`。
- **雙執行緒分離**：
  - 預覽建置走 `BuildScheduler`（`260ms` debounce + `AtomicLong` ticket 合作式取消）。
  - 檔案載入與 `StaticZipWriter` 匯出走獨立 **Virtual Threads**（匯出前先建立穩定暫存快照副本，避免被預覽重建誤刪）。

---

## 3. 現時完整目錄結構（共 63 個 `.java` 檔）

```text
Typographust4J/
├── Typographust4J.iml
├── SPEC.md / SKELETON_PLAN.md              # 原始規劃文件（保留未改）
├── SPEC_NEW.md / SKELETON_PLAN_NEW.md      # 現時版本基準文件
├── LARGE_FONT_ARCHITECTURE.md              # 巨大 CJK 串流低記憶體架構設計
├── STEM_WEIGHT_DESIGN.md                   # 自動化筆畫分類與字重校正設計
├── CJK_BOLD_TUNING_DESIGN.md               # CJK Bold 光學調校設計
├── DEFORMATION_IMPROVEMENTS.md             # 內腔夾緊 / 精確直線求交 / 混合分區縮放設計
└── src/
    ├── Main.java                                     (6L)   SwingUtilities.invokeLater(MainFrame::launch)
    └── com/typographust/
        ├── font/
        │   ├── io/
        │   │   ├── BinaryReader.java               (127L)   Big-Endian 讀取（含 fixed / f2dot14）
        │   │   ├── BinaryWriter.java               (135L)   可重用 Big-Endian 寫入（back-patch + f2dot14 clamp）
        │   │   ├── TempStore.java                  (133L)   Session 暫存目錄、共用 FileChannel pread、shutdown hook
        │   │   ├── TableSource.java                (112L)   sealed interface: FileSlice | MemoryBytes
        │   │   └── SfntBuilder.java                (254L)   64KB 串流複製、table checksum、head.checkSumAdjustment
        │   ├── container/
        │   │   ├── RawFace.java                     (19L)   record: tables, Outlines(GLYF/CFF/CFF2), format, index, count
        │   │   ├── FontContainerReader.java        (265L)   TTF/OTF/TTC/OTC 零複製、WOFF1 串流 inflate、WOFF2 派發
        │   │   └── Woff2Decoder.java               (478L)   反射載入 Brotli + 串流重建 transformed glyf/loca/hmtx
        │   ├── outline/
        │   │   ├── CompactGlyph.java               (114L)   SoA 原始型別陣列（~9 B/pt）+ 重用 / detachedCopy
        │   │   ├── FontMetrics.java                 (12L)   record: upem, numGlyphs, ascender, descender, indexToLocFormat
        │   │   ├── GlyphReader.java                 (25L)   按需單字元讀取介面
        │   │   ├── GlyfGlyphReader.java            (421L)   loca/hmtx 索引 + 256 LRU composite 分解 + writeGlyph
        │   │   ├── CffGlyphReader.java             (769L)   CFF1/CFF2 索引 + Type 2 charstring + 256 LRU seac
        │   │   ├── CurveAligner.java               (789L)   去斜切對齊、區段升階 harmonize、聯合二次化 emitTogether
        │   │   └── StandardNames.java               (17L)   Mac 258 / CFF 391 / StandardEncoding 256 常數表
        │   ├── table/
        │   │   ├── CmapParser.java                 (169L)   format 0/4/6/12/13 + symbol U+F020..F0FF 鏡射
        │   │   ├── PostCodec.java                  (153L)   post format 1/2/3 名稱與 italicAngle
        │   │   ├── NameCodec.java                  (130L)   format 0 讀寫（Win UTF-16BE + Mac ASCII）+ postScriptSafe
        │   │   ├── FvarStatBuilder.java            (101L)   fvar v1.0 & STAT v1.2 format-1 axis values
        │   │   ├── GsubEditor.java                 (565L)   Type 7 Extension + transferTo 無損擴充 + singleSubstitutionMap
        │   │   ├── GvarBuilder.java                (459L)   Shared Tuples + 無損 IUP 稀疏點剪枝 + 4 phantom points
        │   │   └── VariableFontReader.java         (474L)   Disk-backed 預覽（512 LRU + applyIup + tnum/pnum 對映）
        │   ├── synthesis/
        │   │   ├── StemMeasurer.java               (347L)   自動分類 GENERAL/CJK_SANS/CJK_HIGH_CONTRAST/CJK_BRUSH + latinStem
        │   │   ├── Deformation.java                (339L)   內腔/減細夾緊 + 精確直線求交 + 各向異性 yWeightRatio + withScaledStroke
        │   │   ├── AxisModels.java                 (450L)   精簡預設 wght(100,700,900) + pruneIntermediateStops + makeFamilyAxes
        │   │   ├── CompiledModel.java              (337L)   預計算 VariationModel 拓樸（<10KB）+ 單字元 solveGlyph
        │   │   └── FigurePlanner.java              (281L)   0–9 及變體分析、numGlyphs<=65535 保護、.tf/.pf 間距推導
        │   ├── FaceRole.java                        (18L)   sealed interface: Default | Master | Excluded
        │   ├── DrawnFace.java                       (24L)   磁碟後備 drawn master（GlyphReader + int[] glyphMap）
        │   ├── SourceFace.java                     (179L)   單一已量測字型檔（整合 StemProfile）
        │   ├── SourceFont.java                      (75L)   已組裝家族模型（withEffectiveWeight / withDrawnCounts）
        │   ├── FamilyAssembler.java                (334L)   家族篩選、placeWeights、matchGlyphs、stripVariationData
        │   ├── FontBuilder.java                   (1031L)   逐字元串流建置（混合拉丁縮放、IUP、移除點陣表、GSUB 擴充）
        │   └── StaticZipWriter.java                (363L)   單實例串流展平 + fileNamePrefix + 雙軌 RIBBI 命名 + STORED ZIP
        ├── app/
        │   ├── EditorSnapshot.java                 (152L)   不可變快照 + deriveOutputFileName + sanitizeFileStem
        │   ├── EditorState.java                    (809L)   多檔家族、weightAnchor、Axis/Stop/Prune/Instance CRUD、非同步匯出回呼
        │   ├── BuildScheduler.java                 (103L)   260ms debounce + AtomicLong ticket 合作式取消
        │   └── PreviewTextLayout.java               (23L)   支援 surrogate pair 的 Unicode -> gid 轉換
        ├── cli/
        │   └── SmokeCli.java                       (386L)   單/多檔建置、roundtrip、checksum 與 0 embedded peaks 驗證
        └── ui/
            ├── Theme.java                           (65L)   深色色票 + 實色輸入框色票（alpha=255 防殘影）
            ├── LogoIcon.java                        (65L)   Graphics2D 品牌 d 圖示
            ├── GlyphPathConverter.java              (98L)   TrueType 二次貝茲（含隱含中點與全 off-curve 圓）轉 Path2D
            ├── MainFrame.java                      (103L)   getMaximumWindowBounds() 自適應尺寸 + System.exit(0) 退出
            ├── DropzonePanel.java                  (284L)   拖放/選檔起始頁 + 旋轉載入指示 + headless 保護
            ├── EditorPanel.java                    (205L)   雙 JSplitPane 可拖曳三欄（預設 360/flex/360）+ Preferences 記憶
            ├── HeaderBar.java                      (125L)   Logo + Family 標籤與實色名稱欄 + compiling 狀態
            ├── AxisPanel.java                      (337L)   ScrollableStackPanel + WrapFlowLayout AddAxis 抽屜 + 卡片列表
            ├── AxisCard.java                       (603L)   手風琴、Prune 按鈕、StopChips、strain 警告、8 項 Deformation 滑桿
            ├── PreviewPanel.java                   (192L)   WrapFlowLayout 自動換行工具列 + 雙向捲軸 + JTextArea IME 編輯框
            ├── PreviewCanvas.java                  (377L)   四模式自繪 + 實際寬度量測（水平捲軸）+ GSUB tnum/pnum 切換
            ├── AxisSliderBar.java                   (80L)   底部即時軸滑桿（直接驅動 VariableFontReader，不重編字型）
            ├── InspectorPanel.java                 (106L)   ScrollableStackPanel + ExportCard 固定於 BorderLayout.SOUTH
            ├── SourceCard.java                     (397L)   Add/Replace、角色清單、Profile/minStroke、Auto/Declared/Manual 切換
            ├── NumbersCard.java                    (191L)   預設數字類型、tnum/pnum 核取方塊、動態 Tabular width 滑桿
            ├── InstanceListCard.java               (208L)   Auto/Capture、▸ 跳轉、DocumentListener 同步重繪更名、高亮、刪除
            ├── ExportCard.java                     (265L)   Masters/Size、獨立 File name 實色欄、雙匯出按鈕與完成對話方塊
            └── widgets/
                ├── CardSlider.java                 (500L)   全幅卡片滑桿（磁吸、橡皮筋、800ms 長按實色編輯、避讓、防連發）
                ├── DarkScrollBarUI.java             (69L)   細暗色捲軸
                ├── FlatButton.java                 (125L)   SOLID / GHOST / QUIET / DANGER 四變體按鈕
                ├── NoteBanner.java                  (73L)   MUTED / WARN / DANGER 提示框
                ├── ScrubNumberField.java           (155L)   Framer 式標籤拖曳數字欄（含 DocumentListener 重繪）
                └── SegmentedToggle.java            (126L)   分段切換膠囊
```

---

## 4. 關鍵設計不變量（維護與擴充時必守）

1. **記憶體不變量**：禁止將整張 `glyf`/`gvar`/`CFF ` 表或全字集 `CompactGlyph[]` 放進 Heap；所有大型資料一律透過 `TableSource.FileSlice` + `TempStore` + 逐字元迴圈處理。
2. **Windows 暫存檔安全**：一律使用 `FileChannel.read(dst, pos)` pread，禁止使用 `MappedByteBuffer` 讀寫暫存檔。
3. **`gvar` 編碼安全**：
   - 必須使用 `sharedTuples`，**嚴禁設定 `EMBEDDED_PEAK_TUPLE (0x8000)`**。
   - `IUP` 稀疏點剪枝必須與 `VariableFontReader.applyIup` 採完全相同的 `iupInterp` 與四捨五入邏輯，且每個 tuple 皆比較 dense/sparse 位元組長度取較小者。
4. **合成輪廓不變量**：`Deformation.applyInto` 絕不可增減或重排點數；所有改良（內腔防填滿、細線防反轉、精確直線求交、各向異性 `yWeightRatio`、混合拉丁縮放）皆為原地頂點座標計算。
5. **Swing 繪圖不變量**：凡 `isOpaque() == true` 的元件（特別是 `JTextField`、分隔線、啟用列背景）必須使用 **`alpha == 255` 實色背景**，避免局部重繪產生殘影與穿透；透明 `JTextField` 須透過 `DocumentListener` 觸發父容器重繪。
6. **命名分離不變量**：
   - `familyName` 只寫入 OpenType `name` 表（`HeaderBar` `Family` 欄位，修改觸發重建）。
   - `outputFileName` 只控制輸出檔名 `<stem>.ttf`、`<stem>-static.zip` 與 ZIP 內靜態檔名 `<stem>-<psStyle>.ttf`（`ExportCard` `File name` 欄位，修改不觸發重建）。

---

## 5. 建置、執行與驗證指令

### 編譯全部原始碼（OpenJDK 27）
```powershell
$javac = 'C:\Users\chokh\.jdks\openjdk-27.0.1.1\bin\javac.exe'
$out = 'C:\Users\chokh\IdeaProjects\Typographust4J\out\production\Typographust4J'
$files = Get-ChildItem -Recurse 'C:\Users\chokh\IdeaProjects\Typographust4J\src' -Filter '*.java' | Select-Object -ExpandProperty FullName
& $javac -Xlint:all,-serial -encoding UTF-8 -d $out $files
```

### 啟動桌面編輯器
- 在 IntelliJ IDEA 直接執行 `src/Main.java`。
- 或命令列執行：
  ```powershell
  & 'C:\Users\chokh\.jdks\openjdk-27.0.1.1\bin\java.exe' -Xmx128m -cp $out Main
  ```

### 無介面 CLI 壓測與結構驗證（`SmokeCli`）
```powershell
# 檢視單一字型
java -Xmx32m -cp $out com.typographust.cli.SmokeCli C:\Windows\Fonts\msjh.ttc

# 合成多軸可變字型 + 串流 checksum + 檢查 0 embedded peaks
java -Xmx32m -cp $out com.typographust.cli.SmokeCli C:\Windows\Fonts\msjh.ttc out-vf.ttf

# 多字型家族（drawn masters + corner masters）
java -Xmx32m -cp $out com.typographust.cli.SmokeCli `
    C:\Windows\Fonts\arial.ttf C:\Windows\Fonts\arialbd.ttf `
    C:\Windows\Fonts\ariali.ttf C:\Windows\Fonts\arialbi.ttf arial-vf.ttf
```

---

## 6. 里程碑完成狀態

| 里程碑 | 狀態 | 關鍵交付 |
| --- | :---: | --- |
| **M1** 基礎 I/O 與 TTF 讀取 | ✅ 完成 | `TempStore`, `TableSource`, `SfntBuilder`, `CompactGlyph`, `GlyfGlyphReader`, `CmapParser`, `PostCodec`, `NameCodec` |
| **M2** 單母版串流變體引擎 | ✅ 完成 | `StemMeasurer`, `Deformation`, `AxisModels`, `CompiledModel`, `GvarBuilder`, `FvarStatBuilder`, `FontBuilder` |
| **M3** Swing 原型與即時預覽 | ✅ 完成 | `VariableFontReader`, `EditorState`, `BuildScheduler`, `CardSlider`, `DropzonePanel`, `PreviewCanvas` |
| **M4** 完整三欄編輯器 + 自動字重校正 | ✅ 完成 | `AxisPanel`, `AxisCard`, `InspectorPanel`, `SourceCard` (`Auto`/`Declared`/`Manual`), `InstanceListCard`, `ExportCard` |
| **M5** 多字型家族、CFF 與 WOFF2 | ✅ 完成 | `CurveAligner`, `CffGlyphReader`, `Woff2Decoder`, `DrawnFace`, `makeFamilyAxes`, Corner Masters |
| **M6** 數字特性與靜態 ZIP 匯出 | ✅ 完成 | `GsubEditor` (Type 7 Extension), `FigurePlanner`, `NumbersCard`, `StaticZipWriter` |
| **後續改良** 品質／瘦身／UI 體驗 | ✅ 完成 | CJK Bold 調校、內腔/減細 clamping、精確直線求交、混合字型拉丁縮放、預設 stops 精簡 + `Prune`、無損 IUP、移除點陣表、可記憶側欄寬度、自動換行工具列、實色防殘影、DPI 視窗自適應、檔名分離、匯出完成對話方塊 |

---

## 7. 未來可選擴充方向

- **有損 1u 容差 IUP 選項**（類似 `fontTools` `iup_delta_optimize` 預設）：在可變字型體積優先時進一步壓縮 `gvar`。
- **靜態 `.ttf` 匯出後處理（Boolean Union）**：在展平為靜態字型後消除重疊輪廓（不影響可變字型 `gvar`）。
- **實測真實 `.otf`（CFF/CFF2）與 `.woff2`（放入 `lib/dec-*.jar`）**。
- **`ExportCard` 顯示更細緻的 master 組成**：例如 `5 (1 def + 4 var)`。
