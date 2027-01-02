# Typographust4J 技術規格書（新版 — `SPEC_NEW.md`）

> 本文件為 `Typographust4J` **現行實作基準版**的完整規格書，完整保留原版 [SPEC.md](SPEC.md) 的功能範圍，並納入所有在 Java 重寫與實測過程中完成的**架構、演算法、檔案瘦身與介面體驗改良**。
>
> **標示規則**：凡相對原版 `delarryguilherme-ctrl/Typographust`（commit `f39ab52accd35e119d500018063a5637b13c7103`）有所改良之處，皆以 **`[★ 改良]`** 明確標記，並可於 [§1.4 改良總覽表](#14-相對原版的改良總覽表) 快速索引。
>
> - **保留之原始文件**：[SPEC.md](SPEC.md) · [SKELETON_PLAN.md](SKELETON_PLAN.md)
> - **專題設計文件**：[LARGE_FONT_ARCHITECTURE.md](LARGE_FONT_ARCHITECTURE.md) · [STEM_WEIGHT_DESIGN.md](STEM_WEIGHT_DESIGN.md) · [CJK_BOLD_TUNING_DESIGN.md](CJK_BOLD_TUNING_DESIGN.md) · [DEFORMATION_IMPROVEMENTS.md](DEFORMATION_IMPROVEMENTS.md)
> - **目前技術棧**：OpenJDK 27（IntelliJ IDEA 原生 `.iml`，零 Gradle/Maven）、Swing + Graphics2D（零外部 UI 框架依賴）、可選 `org.brotli:dec` JAR（僅 WOFF2 需要）

---

## 目錄

1. [專案概述與改良總覽](#1-專案概述與改良總覽)
2. [功能需求總覽](#2-功能需求總覽)
3. [介面設計與互動規格](#3-介面設計與互動規格)
4. [核心資料模型與狀態管理](#4-核心資料模型與狀態管理)
5. [字型處理管線與演算法規格](#5-字型處理管線與演算法規格)
6. [關鍵實作陷阱與驗證策略](#6-關鍵實作陷阱與驗證策略)
7. [附錄：原始碼檔案與行數對照表](#7-附錄原始碼檔案與行數對照表)

---

## 1. 專案概述與改良總覽

### 1.1 核心目的

將單一靜態字型（或同一字型家族的多個字重／斜體檔案）匯入後：
1. 以**零全檔駐留**的方式開啟容器並按需讀取輪廓（TrueType 二次貝茲或 CFF/CFF2 三次貝茲）。
2. **`[★ 改良]`** 自動辨識拉丁／CJK 字型與黑體／明體／楷體幾何風格，分離量測字重錨定值、變形筆畫、最細筆畫與內嵌拉丁主幹。
3. 支援多字型家族 **drawn masters** 與 **corner masters**，並可在軸線任意位置建立 **synthetic masters**。
4. 可選擇性自動產生等寬數字（`tnum`）或比例數字（`pnum`）及其 OpenType `GSUB` Type 7 Extension 無損擴充。
5. 提供四模式即時預覽（直接解碼磁碟上的 `preview.ttf` 與 `gvar` shared tuples，不駐留全字集）。
6. 匯出符合 OpenType 規格的**單一可變字型 `.ttf`**（支援 IUP 稀疏點瘦身），或將每個 named instance 逐一串流展平為**靜態 `.ttf` 壓縮包（`.zip`）**。

### 1.2 核心技術約束

- **`gvar` delta 嚴格依賴點索引對應（per-point index）**：所有母版必須與 default master 具有相同輪廓數、相同點數與相同點順序。
- 因此 composite glyphs 必須分解、合成變形必須保持點數、原始 TrueType Hinting（`fpgm`, `prep`, `cvt `）必須捨棄；多字型家族須經逐字元對齊、區段升階與聯合二次化。
- **`[★ 改良]` 巨大 CJK 字型常數級 Heap 約束**：任何表或全字集輪廓皆不得整份駐留於 JVM Heap。

### 1.3 產品誠實限制

- 合成字重仍屬原地頂點偏移近似（雖已加入內腔防填滿、細線防反轉、精確直線求交與各向異性補償，仍無法取代設計師繪製的真實字重，亦無法執行會改動點數的布林聯集）。
- 合成斜體僅對羅馬體切變（shear），不會產生真斜體（如單層 `a`、草寫連筆）。
- 純點陣或純 SVG 字型將被拒絕。
- CFF2 可變字型僅讀取預設實例（捨棄 `blend` deltas）。
- WOFF2 採零編譯期依賴隔離；需在 classpath 放置 `org.brotli:dec` JAR 才可解碼。

### 1.4 相對原版的改良總覽表

| 編號 | 改良領域 | 原版行為 | 現時版本改良（`Typographust4J`） | 實測效益／文件 |
| --- | --- | --- | --- | --- |
| **IMP-01** | **低記憶體串流架構** | 全檔讀入 `byte[]`、全字集 `Glyph[]` 與 `Master.dx/dy` 駐留記憶體（65k CJK 必 OOM，需 5–10+ GB Heap） | **Per-Glyph Streaming** + `TempStore` + `TableSource`（`FileChannel.read` pread，避開 Windows `MappedByteBuffer` 鎖檔）+ `CompactGlyph`（SoA ~9 B/pt）+ `CompiledModel` + 64 KB 串流 `SfntBuilder` | `-Xmx32m` 穩定處理 **49,370 字 / 1,290 萬點** `mingliub.ttc`（輸出 **456 MB**，Heap 僅 **9 MB**）· [LARGE_FONT_ARCHITECTURE.md](LARGE_FONT_ARCHITECTURE.md) |
| **IMP-02** | **Disk-Backed 即時預覽** | 瀏覽器重新載入完整 `.ttf` Blob 進 `@font-face` | **`VariableFontReader`** 直接讀磁碟上的 `preview.ttf` 之 `glyf` + `gvar`（含 **IUP 解碼**與 **512-entry LRU**），拖動軸滑桿只計算畫面可見 ~20–150 字 | 1,000 次快取實例化僅 **`3.15 ms`**；`msjh.ttc` 預覽 Heap 僅 **24 MB / 64 MB** |
| **IMP-03** | **自動化 CJK/拉丁字重校正** | 單一常數 `REGULAR_STEM_RATIO = 0.082`（所有黑體／明體／楷體皆誤判為 `100` 並觸發 `MISMATCH`） | **`StemMeasurer.measureProfile`** 純幾何自動分類：`GENERAL` (`0.082`)、`CJK_SANS` (`0.060`)、`CJK_HIGH_CONTRAST` (`0.054`)、`CJK_BRUSH` (`0.050`)；改採逐字中位數（`MEDIAN_PER_GLYPH`）與雙向漸細偵測，分離 `anchorStem` / `transformStem` / `minStroke` / `latinStem` | 系統 6/6 CJK + `Noto Serif TC` 8/8 零誤判 · [STEM_WEIGHT_DESIGN.md](STEM_WEIGHT_DESIGN.md) |
| **IMP-04** | **手動字重錨點覆寫** | 無 | `SourceCard` 提供 **`Auto` / `Declared` / `Manual`** 三段切換與手動 100–900 滑桿（單母版時自動重算 `wght` stops） | 使用者遇到非典型字型可一鍵覆寫 |
| **IMP-05** | **CJK 筆畫與字寬光學調校** | 全字型統一 `WEIGHT_RATIO = 1.17`、等向性偏移 `yRatio = 1.0`、`MAX_MITER = 2.0`、`ADVANCE_COMPENSATION = 0.80`（CJK 過黑、明體橫筆膨脹 ~2× 且全形字寬漂移） | 依 `StemKind` 套用非對稱 `weightRatio`/`lightWeightRatio` 與 `yWeightRatio`（`CJK_SANS: 1.15/1.36/0.92`、`CJK_HIGH_CONTRAST: 1.18/1.24/0.08`、`CJK_BRUSH: 1.12/1.25/0.70`）；`MAX_MITER = 1.45`；`ADVANCE_COMPENSATION = 0.55`；全形 CJK 啟用 `fixedAdvance` 置中 | `Noto Serif TC` 端對端 **`日V MAPE 6.4%`** / `日H 11.6%`；`Noto Sans TC` **`日V 11.1%`** / `adv中` 0 偏移 · [CJK_BOLD_TUNING_DESIGN.md](CJK_BOLD_TUNING_DESIGN.md) |
| **IMP-06** | **合成輪廓品質三項強化** | 單純平均頂點法線偏移、無內腔與減細保護、混合字型單一偏移量 | 1. **內腔防填滿 & 細線防反轉夾緊**（`MAX_COUNTER_FILL = 0.72`, `MAX_THIN_RATIO = 0.72`）<br>2. **`on-curve` 精確直線求交 Offset** + `off-curve` 平滑法線<br>3. **混合字型拉丁／CJK 分區筆畫縮放**（`U+0020..U+024F`） | 40×40 內洞極端 +50u 仍保留 `11.2×11.2`；`msjh` `'H'` +60 / `'中'` +36 · [DEFORMATION_IMPROVEMENTS.md](DEFORMATION_IMPROVEMENTS.md) |
| **IMP-07** | **預設 stops 精簡與 `Prune`** | 預設 `wght` 建 8 個 stops（`100..900`）導致 `gvar` 膨脹 | 預設改為 **`100, 700, 900`**；多字型家族僅補外部端點；`AxisCard` 提供 **`Prune`** 按鈕一鍵移除中間 synthetic stops | `msjh.ttc` 輸出 `54.89 MB → 29.27 MB`（按 `Prune` 再降至 **`24.03 MB`**，省 **56.2%**） |
| **IMP-08** | **無損 `gvar` IUP 稀疏編碼** | 固定寫 `packed point numbers = 0`（強制存所有點） | `GvarBuilder` 逐輪廓執行 **zero-tolerance IUP 點剪枝**、單點平移與省略零值 phantom points，dense/sparse 取較小者；`VariableFontReader` 實作 `applyIup` | 4,652 字 / 325,130 點位驗證 `maxCoordDiff ≤ 1u`；約 12.3% tuples 採用 sparse 編碼 |
| **IMP-09** | **移除過時內嵌點陣快取表** | 保留 `EBDT`/`EBLC`/`EBSC`/`CBDT`/`CBLC`/`sbix` | 加入 `FontBuilder.DROPPED` 清單，避免變形後仍夾帶不相符的舊點陣圖 | `mingliu.ttc` 立即再省 **`4.60 MB`**（`72.01 → 67.41 MB`） |
| **IMP-10** | **串流 `StaticZipWriter`** | 全部 static `.ttf` 與整個 `.zip` 同時駐留 `Uint8Array` | 一次只展平一個 instance 寫入暫存檔並串流計算 CRC32 寫進 `STORED` ZIP；使用獨立虛擬執行緒與穩定快照副本，不被預覽重建中斷 | 匯出 18 個 Arial 靜態 `.ttf` 僅 **`2.32 s`**，Heap **`18 MB / 32 MB`** |
| **IMP-11** | **字型名稱與文件名稱分離** | 單一 `familyName`，檔名強制含 `[wght,ital]` | 分離 **`Family`**（Header，寫入 `name` 表）與 **`File name`**（ExportCard，預設自來源檔名移除 weight/italic/VF 並加 `-VF`）；VF `.ttf` 與 `.zip` 內各靜態 `.ttf` 皆以前者開頭 | 例：`Inter-SemiBoldItalic.otf` → `Inter-VF.ttf` 與 `Inter-VF-Bold.ttf` |
| **IMP-12** | **桌面 UI 可用性改良** | 固定側欄寬度、單行工具列、捲動到底才見 Export、硬編碼視窗大小 | 可拖曳並透過 `Preferences` 記憶左右側欄寬度（預設各 `360px`）；工具列 `WrapFlowLayout` 自動折 1–3 行；預覽雙向捲軸；`ExportCard` 固定於右欄底部；`MainFrame` 依 `getMaximumWindowBounds()` 自適應縮放／DPI；所有 `isOpaque` 元件採實色背景消除殘影；匯出完成跳出對話方塊；關閉視窗明確 `System.exit(0)` | 視窗不超出工作列、無文字殘影與按鈕重疊、匯出完成有明確通知 |

---

## 2. 功能需求總覽

| 編號 | 功能模組 | 詳細說明 |
| --- | --- | --- |
| F-01 | 多格式串流讀取 | 支援 `.ttf`、`.otf`（CFF / CFF2）、`.woff`、`.woff2`（需 `org.brotli:dec` JAR）、`.ttc`、`.otc`、WOFF2 collection。依檔頭 magic bytes 判斷格式。**`[★ 改良]`** TTF/OTF/TTC/OTC 零複製 `FileSlice`；WOFF1/WOFF2 串流解壓至 `TempStore`。 |
| F-02 | **`[★ 改良]`** 筆畫分類與字重校正 | 自動依 `cjkRatio` 與 `cjkH/cjkV`、`cjkAllRun/cjkH` 分類為 `GENERAL` / `CJK_SANS` / `CJK_HIGH_CONTRAST` / `CJK_BRUSH`，並量測內嵌 `latinStem` 與 `minStroke`。另支援 `Auto`/`Declared`/`Manual` 覆寫。 |
| F-03 | 多字型家族組裝 | 自動選出同家族（相同 `familyName`、`widthClass`、`upem`），預設最接近 400 的直立體為 default。**`[★ 改良]`** 僅持有 `GlyphReader` 與 `int[] glyphMap`，對齊改在建置迴圈逐字元執行。 |
| F-04 | 輪廓點級對齊與回退 | `codepoint → glyph name → glyph order (>98%)` 匹配；純二次快速點對齊，失敗走區段級對齊與升階、聯合二次化；仍失敗則回退合成並以 `fitToHintInPlace` 保留真實 advance 與 ink center。 |
| F-05 | 變體軸管理 | 內建 6 個註冊軸預設（`wght`, `wdth`, `slnt`, `ital`, `opsz`, `GRAD`），支援自訂 4 字元軸標籤（必須含至少一個大寫字母）。 |
| F-06 | **`[★ 改良]`** 每位置母版與 `Prune` | 預設 `wght` 為 `100, 700, 900`（多字型家族僅補外部端點 `100`/`900`）；支援手動 `+` 插入 stops、編輯 8 種變形參數，並提供 **`Prune`** 一鍵精簡中間 synthetic stops。 |
| F-07 | **`[★ 改良]`** 變形過度警告（Strain） | 增粗檢查 `2*(weight+grade) > 0.6 * stem`；減細改依 **`min(stem, minStroke)`** 檢查，保護明體細橫筆與楷體筆鋒。 |
| F-08 | 表格／比例數字生成 | 偵測 0–9 並掃描 `zero`/`onum`/`lnum`/`salt`/`ssXX`/`cvXX` 變體，產生 `.tf`/`.pf` 字元並以 Type 7 Extension 無損擴充 `GSUB`。**`[★ 改良]`** 內建 `numGlyphs <= 65,535` 保護與 `FileChannel.transferTo` 串流拼接。 |
| F-09 | Named Instances 管理 | 預設依 `wght` 與 `ital`/`slnt` 產生標準階梯；支援 Auto 重建、Capture、行內更名、跳轉、刪除。 |
| F-10 | **`[★ 改良]`** 四模式即時預覽 | **Text** / **Waterfall** / **Glyphs**（捲動視窗裁剪）/ **Numbers**（直接讀取 `GSUB` `pnum`/`tnum` 替換表）。支援水平／垂直雙向暗色細捲軸、`JTextArea` 對話框支援中文/IME。 |
| F-11 | **`[★ 改良]`** 匯出可變 `.ttf` | 採用 **Shared Tuples** + **無損 IUP 稀疏編碼**；移除 `fpgm`/`prep`/`cvt ` 等 15 張表及 `EBDT`/`EBLC`/`EBSC`/`CBDT`/`CBLC`/`sbix`；預設檔名 `<outputFileName>.ttf`（不含 `[wght,ital]`）；完成跳出通知對話方塊。 |
| F-12 | **`[★ 改良]`** 匯出靜態 `.zip` | 單實例串流展平進 `STORED` ZIP，雙軌命名（Typographic `16/17` + legacy RIBBI `1/2`）；ZIP 內檔名前綴使用 **`<outputFileName>`**；顯示進度並於完成後跳出通知對話方塊。 |
| F-13 | 家族來源管理 | 支援 Add 多檔、Replace 重置、切換 default、勾選啟用／停用、刪除單檔，並以 `drawnSignature` 保留使用者編輯。 |

---

## 3. 介面設計與互動規格

### 3.1 視覺設計系統（Dark Theme Tokens — `Theme.java`）

| Token | 色碼 / 值 | 用途 |
| --- | --- | --- |
| `BG` | `#08080A` | 主畫布背景 |
| `PANEL` | `#0E0E11` | 左右側邊欄背景 |
| `PANEL_2` | `#131317` | 對話框編輯區背景 |
| **`[★ 改良]`** `INPUT_BG` / `INPUT_BG_HEADER` / `INPUT_BG_SLIDER_EDIT` | `#151519` / `#101013` / `#28282E` | 所有不透明 `JTextField` **實色背景（`alpha = 255`）**，防止 Swing 局部重繪殘影與穿透 |
| **`[★ 改良]`** `ROW_ACTIVE_BG` / `WARN_BG_SOLID` | `#1B1B20` / `#201B12` | 啟用列與警告框實色背景 |
| **`[★ 改良]`** `INPUT_BORDER` / `LINE_SOLID` | `#26262B` / `#1E1E22` | 輸入框邊框與實色分隔線 |
| `TEXT` / `MUTED` / `FAINT` | `#EDEDF0` / `#8A8A94` / `#5C5C66` | 文字階層 |
| `DANGER` / `WARN` | `#FF6B5E` / `#F0B429` | 錯誤／警告 |

### 3.2 視窗尺寸與佈局（`MainFrame` / `EditorPanel`）

- **`[★ 改良]` 自適應初始視窗**：透過 `GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds()` 取得扣除工作列與套用 DPI 縮放後的 `usable` 範圍；初始大小取 `min(1440, 90% width) × min(840, 88% height)` 並置中於 `usable`。
- **`[★ 改良]` 正常退出**：`windowClosing` 依序執行 `state.close()` → `dispose()` → `System.exit(0)`。
- **`[★ 改良]` 可調整三欄 `JSplitPane`**：
  - 左欄 `AxisPanel`：預設 **`360px`**（最小 `240px`），內部使用 `ScrollableStackPanel`（`getScrollableTracksViewportWidth() = true`）與 `WrapFlowLayout`。
  - 中欄 `PreviewPanel`：最小保留 `360px`。
  - 右欄 `InspectorPanel`：預設 **`360px`**（最小 `280px`），內部使用 `ScrollableStackPanel`；**`ExportCard` 固定於 `BorderLayout.SOUTH`**，無須捲動即常駐可見。
  - 左右拖曳寬度透過 `java.util.prefs.Preferences` 自動持久化至下次啟動。

### 3.3 各面板規格重點

- **`HeaderBar`（48px）**：Logo + `Typographust4J` + **`[★ 改良]` `Family` 標籤** + 家族名稱實色輸入框（`220px`，寫入 OpenType `name` 表，失焦／Enter 觸發重建）+ 右側 `• compiling` 指示。
- **`AxisPanel` / `AxisCard`**：
  - `AddAxis` 抽屜：`WrapFlowLayout` 排列註冊軸膠囊與 4 字元自訂軸輸入。
  - 手風琴卡片：名稱／標籤（實色輸入框）、`Minimum`/`Default`/`Maximum` 滑桿、`MASTERS` 標題列含 **`[★ 改良]` `Prune` 按鈕**（僅有可精簡 stops 時顯示）與 `+` 插入按鈕、`StopChips`（`WrapFlowLayout`）、情境提示／strain 警示、`Position` + 8 項 `Deformation` 滑桿、`Hidden from font pickers` 與 `Remove`。
- **`PreviewPanel` / `PreviewCanvas`**：
  - **`[★ 改良]` 工具列自動換行**：採用 `WrapFlowLayout`，隨中欄寬度自動折為 **1–3 行**，零重疊。
  - **雙向捲軸**：`PreviewCanvas.updatePreferredSize()` 依實際文字寬度計算（Text / Waterfall），長文字自動出現水平暗色細捲軸；`unitIncrement = 18`。
  - **Numbers 模式**：**`[★ 改良]`** 直接呼叫 `VariableFontReader.substituteFigure(gid, "pnum" / "tnum")` 套用實際 `GSUB` 替換；缺該特性時標示 `not in this font`。
  - **Text 編輯**：雙擊畫布或點 `Edit text` 開啟原生 `JTextArea` 對話框，完整支援系統 IME／繁中輸入法。
- **`InspectorPanel`**：
  - **`SourceCard`**：`Add` / `Replace`、家族角色清單（default 單選、啟用勾選、排除原因、`% drawn` 覆蓋率與 `< 90%` `▲` 警告、`×` 刪除）、資訊清單（含 **`Profile`** 與 **`min`** 筆畫）、**`[★ 改良]` `WEIGHT ANCHOR` 三段切換（`Auto` / `Declared` / `Manual` + 手動 100–900 滑桿）**。
  - **`NumbersCard`**：顯示預設數字類型與原生 `tnum`/`pnum`、啟用核取方塊、生成 `tnum` 時動態顯示 `Tabular width` 滑桿。
  - **`InstanceListCard`**：`Auto` / `Capture` / `▸` 跳轉 / 行內更名（含 `DocumentListener` 同步重繪父列避免透明框殘影）/ 高亮 / `×` 刪除。
  - **`ExportCard`（固定底部）**：`Masters`、`Output size`、警告訊息、**`[★ 改良]` 可編輯 `File name` 實色輸入框**（不含 `.ttf`，修改不觸發重編譯）、`Download variable .ttf`、`Statics .zip · N files`（匯出中顯示 `Flattening X/Y · <Style>`）。**`[★ 改良]`** 兩者完成或失敗皆跳出對話方塊通知路徑與檔案大小。

---

## 4. 核心資料模型與狀態管理

- **`CompactGlyph`（SoA）** **`[★ 改良]`**：`int[] endPts`, `float[] xs/ys`, `byte[] onCurve`（~9 B/pt），支援 `clear()` 重用與 `detachedCopy()`（給 256/512 LRU 快取）。
- **`TableSource`** **`[★ 改良]`**：`sealed interface`（`FileSlice` / `MemoryBytes`），大表透過 `FileChannel.read(dst, pos)` pread 與 `transferTo` 存取。
- **`StemProfile`** **`[★ 改良]`**：`(kind, anchorStem, transformStem, minStroke, latinStem, regularRatio, cjkRatio, measuredWeight, mismatchThreshold)`。
- **`Deformation`** **`[★ 改良]`**：在原本 8 欄位外新增 `yWeightRatio`（保留 8 參數相容建構子）與 `withScaledStroke(double)`。
- **`FontShape`** **`[★ 改良]`**：`(upem, weight, stem, minStroke, weightRatio, yWeightRatio)`。
- **`EditorSnapshot`** **`[★ 改良]`**：新增 `weightAnchorMode`、`manualWeight`、`outputFileName`、`figures`、`figureInfo`、`exportingStatics`、`exportProgress`、`corners`。
- **輸出檔名推演規則** **`[★ 改良]`**：
  - `deriveOutputFileName(sourceFileName)`：移除副檔名 → 迴圈移除分隔符或 CamelCase 結尾之字重／斜體／`Variable`/`VF` 字眼 → 清理殘留分隔符 → 加 `"-VF"`（若全被刪空則保留原檔名主幹 + `"-VF"`）。
  - `suggestedFileName()` = `<sanitizedOutputFileStem>.ttf`
  - `suggestedStaticZipName()` = `<sanitizedOutputFileStem>-static.zip`
  - ZIP 內各檔名 = `<sanitizedOutputFileStem>-<psStyle>.ttf`
- **非同步排程**：`BuildScheduler` 維持 `260ms` debounce + `AtomicLong` ticket 合作式取消；`exportStaticsZip` 先複製穩定暫存副本，於獨立虛擬執行緒串流執行，不受後續預覽重建影響。

---

## 5. 字型處理管線與演算法規格

### 5.1 串流管線總覽 **`[★ 改良]`**

```text
磁碟輸入 (TTF/OTF/TTC/OTC/WOFF1/WOFF2)
  │  FontContainerReader (零複製 FileSlice / WOFF1-2 串流暫存)
  ▼
SourceFace (GlyphReader: GlyfGlyphReader / CffGlyphReader + 256 LRU)
  │  StemMeasurer.measureProfile (抽樣 <= 300-500 字，自動分類 CJK/Latin)
  ▼
FamilyAssembler (僅常駐 cmap + int[] glyphMap + 剝除舊變體表偏移)
  │
  ▼
FontBuilder (gid = 0..origNumGlyphs-1 逐字元串流，O(1) Heap)
  ├─ 1. 讀取 default + drawn masters (CompactGlyph)
  ├─ 2. CurveAligner.assembleGlyph (對齊/升階/聯合二次化)
  ├─ 3. 寫入 glyf.bin + hmtx.bin，更新 hhea/maxp/head 統計
  ├─ 4. 若為數字來源字元 (<=30 個)，暫留至迴圈尾端衍生 .tf/.pf
  ├─ 5. 準備 on-axis drawn -> corner -> synthetic (含混合字型拉丁縮放)
  ├─ 6. CompiledModel.solveGlyph (預計算區域與權重 < 10 KB)
  ├─ 7. GvarBuilder.encodeGlyph (Shared Tuples + 無損 IUP + 4 phantom points)
  └─ 8. 迴圈尾端附加 .tf/.pf + 串流 GSUB Type 7 Extension + 移除點陣表
  │
  ▼
SfntBuilder.writeTo (64 KB 滾動緩衝 + checkSumAdjustment) -> preview_<ticket>.ttf
  ├─ 預覽：VariableFontReader (FileChannel + 512 LRU + applyIup + tnum/pnum 對映)
  └─ 匯出：StaticZipWriter (一次展平一個 instance 串流進 STORED ZIP)
```

### 5.2 關鍵演算法改良細節

1. **`StemMeasurer` 自動分類係數** **`[★ 改良]`**：

   | `StemKind` | 觸發條件 | `regularRatio` | `weightRatio` | `yWeightRatio` | `mismatchThreshold` |
   | --- | --- | ---: | ---: | ---: | ---: |
   | `GENERAL` | 無 `cmap` 或 `cjkRatio < 0.25` | `0.082` | `1.17` | `1.00` | `100` |
   | `CJK_SANS` | `cjkRatio >= 0.25`，兩比值皆 `< 1.35` | `0.050` | `1.13` | `0.85` | `100` |
   | `CJK_HIGH_CONTRAST` | `cjkH / cjkV >= 1.35` | `0.042` | `1.12` | `0.45` | `125` |
   | `CJK_BRUSH` | `cjkAllRun / cjkH >= 1.35` | `0.048` | `1.12` | `0.70` | `125` |

2. **`Deformation.emboldenInto` 三層改良** **`[★ 改良]`**：
   - `MAX_MITER = 1.45`、`MAX_COUNTER_FILL = 0.72`、`MAX_THIN_RATIO = 0.72`。
   - 依 `cArea * outerSign < 0` 偵測內腔，增粗時夾緊內腔、減細時夾緊外輪廓。
   - `on-curve` 非共線角點使用前後偏移邊精確求交；`off-curve` 與極端銳角回退平滑平均法線。
   - 混合 CJK 字型當 `latinStem > transformStem * 1.15` 時，對 `U+0020..U+024F` 套用 `min(2.0, latinStem / transformStem)` 且 `yWeightRatio = 1.0`。

3. **`GvarBuilder` 無損 IUP 稀疏編碼** **`[★ 改良]`**：
   - 維持 **Shared Tuples**（嚴禁 `EMBEDDED_PEAK_TUPLE 0x8000`）。
   - 單一輪廓若所有點平移向量相同，僅編碼 1 個參考點（全零則 0 點）。
   - 否則貪婪移除可由前後保留點經 `iupInterp` 精確重現（`round(ix) == dx && round(iy) == dy`）的點，並省略零值 phantom points。
   - 每個 tuple 自動比較 dense 與 sparse 編碼位元組長度，取較小者。

4. **`FontBuilder.DROPPED` 清單（共 21 張）** **`[★ 改良]`**：
   `fpgm`, `prep`, `cvt `, `hdmx`, `LTSH`, `VDMX`, `DSIG`, **`EBDT`, `EBLC`, `EBSC`, `CBDT`, `CBLC`, `sbix`**, `fvar`, `gvar`, `avar`, `cvar`, `HVAR`, `VVAR`, `MVAR`, `STAT`

5. **其他核心表**：`SfntBuilder`、`CmapParser`、`PostCodec`、`NameCodec`、`FvarStatBuilder`（`fvar` v1.0 + `STAT` v1.2 format 1）、`GsubEditor`（Type 7 Extension + `transferTo`）、`FigurePlanner`、`CompiledModel` 皆完整符合 OpenType 規範與 [SPEC.md](SPEC.md)。

---

## 6. 關鍵實作陷阱與驗證策略

沿用原專案 8 項實戰踩坑守則（`maxp`/`head`/`hhea` 偏移、`head.checkSumAdjustment` 歸零順序、4 phantom points、`gvar` Shared Tuples 禁 `0x8000`、中間區域顯式寫出、自訂軸禁全小寫、`STAT` 必備、HarfBuzz/Chrome A/B 比對），並新增 Java/Windows 實戰守則：

1. **`[★ 改良]` Windows 勿用 `MappedByteBuffer` 讀寫暫存檔**：改用 `FileChannel.read(dst, pos)`，避免 GC 延遲鎖檔無法刪除。
2. **`[★ 改良]` Swing `isOpaque() == true` 元件背景必須 `alpha = 255`**：禁止對 `JTextField` 或分隔線使用半透明 `rgba`，避免局部重繪產生殘影與穿透。
3. **`[★ 改良]` 視窗尺寸須依據 `getMaximumWindowBounds()` 計算**：防止在 Windows DPI 縮放（125%/150%）下視窗大於可用螢幕高度。
4. **`[★ 改良]` 巨大 CJK 字型須檢查 `numGlyphs <= 65,535`**：新增 `.tf`/`.pf` 會溢位時自動略過並發出 warning。

---

## 7. 附錄：原始碼檔案與行數對照表

共 **63 個 Java 原始檔**（核心引擎 34、應用層 4、CLI 1、UI 層 24）：

| 套件 | 檔案（行數） |
| --- | --- |
| 根目錄 | `Main.java` (6) |
| `com.typographust.font.io` | `BinaryReader` (127), `BinaryWriter` (135), `TempStore` (133), `TableSource` (112), `SfntBuilder` (254) |
| `com.typographust.font.container` | `RawFace` (19), `FontContainerReader` (265), `Woff2Decoder` (478) |
| `com.typographust.font.outline` | `CompactGlyph` (114), `FontMetrics` (12), `GlyphReader` (25), `GlyfGlyphReader` (421), `CffGlyphReader` (769), `CurveAligner` (789), `StandardNames` (17) |
| `com.typographust.font.table` | `CmapParser` (169), `PostCodec` (153), `NameCodec` (130), `FvarStatBuilder` (101), `GsubEditor` (565), `GvarBuilder` (459), `VariableFontReader` (474) |
| `com.typographust.font.synthesis` | `StemMeasurer` (347), `Deformation` (339), `AxisModels` (450), `CompiledModel` (337), `FigurePlanner` (281) |
| `com.typographust.font` | `FaceRole` (18), `DrawnFace` (24), `SourceFace` (179), `SourceFont` (75), `FamilyAssembler` (334), `FontBuilder` (1031), `StaticZipWriter` (363) |
| `com.typographust.app` | `EditorSnapshot` (152), `EditorState` (809), `BuildScheduler` (103), `PreviewTextLayout` (23) |
| `com.typographust.cli` | `SmokeCli` (386) |
| `com.typographust.ui` | `Theme` (65), `LogoIcon` (65), `GlyphPathConverter` (98), `MainFrame` (103), `DropzonePanel` (284), `EditorPanel` (205), `HeaderBar` (125), `AxisPanel` (337), `AxisCard` (603), `PreviewPanel` (192), `PreviewCanvas` (377), `AxisSliderBar` (80), `InspectorPanel` (106), `SourceCard` (397), `NumbersCard` (191), `InstanceListCard` (208), `ExportCard` (265) |
| `com.typographust.ui.widgets` | `CardSlider` (500), `DarkScrollBarUI` (69), `FlatButton` (125), `NoteBanner` (73), `ScrubNumberField` (155), `SegmentedToggle` (126) |
