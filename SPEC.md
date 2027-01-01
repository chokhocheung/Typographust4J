# Typographust（Delarry Typography Editor）技術規格書

> 本文件依據 `delarryguilherme-ctrl/Typographust` 原始碼逐檔分析整理，作為後續以 Java 重寫（`Typographust4J`）的完整功能、介面設計、演算法與資料結構規格基準。
>
> - **來源倉庫**：`https://github.com/delarryguilherme-ctrl/Typographust`
> - **分析基準 Commit**：`f39ab52accd35e119d500018063a5637b13c7103`（2026-12-23）
> - **原專案名稱**：Delarry Typography Editor（`delarry-typography-editor` v0.1.0）
> - **原技術棧**：Next.js 16.3（靜態輸出 `output: "export"`）、React 19.2.8、Zustand 5.0.14、Tailwind CSS v4、Motion 13、esbuild（Web Worker 獨立打包）、`brotli` 2.1.0

---

## 目錄

1. [專案概述與設計限制](#1-專案概述與設計限制)
2. [功能需求總覽](#2-功能需求總覽)
3. [介面設計與互動規格](#3-介面設計與互動規格)
4. [核心資料模型與狀態管理](#4-核心資料模型與狀態管理)
5. [字型處理管線與演算法規格](#5-字型處理管線與演算法規格)
6. [關鍵實作陷阱與驗證策略](#6-關鍵實作陷阱與驗證策略)
7. [Java 重寫架構建議（Typographust4J）](#7-java-重寫架構建議typographust4j)
8. [附錄：原始檔案對照表與測試腳本](#8-附錄原始檔案對照表與測試腳本)

---

## 1. 專案概述與設計限制

### 1.1 核心目的

將單一靜態字型（或同一字型家族的多個字重／斜體檔案）匯入後：
1. 自動解包容器格式並讀取輪廓（TrueType 二次貝茲或 CFF/CFF2 三次貝茲轉二次貝茲）。
2. 量測字型筆畫粗細（stem thickness）並推論真實字重。
3. 將多個已上傳的同家族字型配對成 **drawn masters（真實繪製母版）**，並支援對軸線位置額外建立 **synthetic masters（合成母版）** 或進行區間外推。
4. 可選擇性地自動產生等寬數字（`tnum`）或比例數字（`pnum`）及其 OpenType `GSUB` 特性。
5. 提供多模式即時預覽與參數滑桿。
6. 匯出符合 OpenType 規格的**單一可變字型 `.ttf`**（含 `fvar`、`gvar`、`STAT`、`name`），或將每個 named instance 展平為**靜態 `.ttf` 壓縮包（`.zip`）**。

### 1.2 核心技術約束

**`gvar` delta 嚴格依賴點索引對應（per-point index）**：
- 所有母版（drawn 或 synthetic）必須與 default master 具有**相同的輪廓數量、相同的點數、相同的點順序**。
- 因此：
  - Composite glyphs 必須**分解（decompose）**為純簡單輪廓。
  - 合成變形（`Deformation`）必須保持點數與順序不變。
  - 原始 TrueType Hinting（`fpgm`, `prep`, `cvt `）必須**捨棄**。
  - 已上傳的家族字型之間需進行輪廓對齊、起點旋轉、區段升階（segment degree promotion）與聯合二次化（joint quadratization）。

### 1.3 誠實限制（產品須明確告知使用者）

- 合成字重採用輪廓法線偏移（類似 FreeType `FT_Outline_EmboldenXY`），會圓化銳角、缺乏字型設計師的光學補償，且在極端偏移下會出現字腔填滿或細線斷裂。
- 合成斜體僅對羅馬體進行切變（shear），不會產生真斜體（如單層 `a`、草寫連筆）。
- 僅支援具備向量輪廓的字型；純點陣（Bitmap）或純 SVG 字型將被拒絕。
- CFF2 可變字型僅讀取其預設實例（default instance），捨棄 `blend` deltas。
- 若來源字型本身已是可變字型，會清除舊的變體資料（`fvar`/`gvar`/`avar` 等與 `GDEF`/`GSUB`/`GPOS`/`BASE` 中的 variation store / feature variations），以編輯器定義的新軸線取代。

---

## 2. 功能需求總覽

| 編號 | 功能模組 | 詳細說明 |
| --- | --- | --- |
| F-01 | 多格式字型讀取 | 支援 `.ttf`、`.otf`（CFF / CFF2）、`.woff`、`.woff2`（含 Brotli 與轉換後的 `glyf`/`loca`/`hmtx`）、`.ttc`、`.otc` 與 WOFF2 collection。依檔頭 magic bytes 判斷格式，而非副檔名。 |
| F-02 | 筆畫量測與字重校正 | 無需 `cmap` 即可用水平掃描線量測筆畫厚度中位數（stem）；當推論字重與 `OS/2.usWeightClass` 差距 **> 100** 時，單字型模式採用量測值並顯示警告。 |
| F-03 | 多字型家族組裝 | 自動選出同家族（數量最多者為錨點，相同 `familyName`、`widthClass`、`upem`），排除不相容或重複樣式檔案。預設選最接近 `400` 的直立體作為 default master（若全為斜體則從中選取）。 |
| F-04 | 輪廓點級對齊與回退 | 依序以 `code point` → `glyph name` → `glyph order`（一致率 > 98%）匹配字元；輪廓先嘗試快速點對齊，失敗則走區段級對齊與升階；仍失敗的字元回退為合成變形，但保留真實 advance 與 ink center（`GlyphHint`）。 |
| F-05 | 變體軸管理 | 內建 6 個註冊軸預設配方：`wght`、`wdth`、`slnt`、`ital`、`opsz`、`GRAD`。支援新增自訂 4 字元軸標籤（必須含至少一個大寫字母）、修改名稱/標籤/min/def/max/hidden、移除軸線。 |
| F-06 | 每位置母版（Stops）與 Corner Masters | 每條軸線可設定任意數量的 stops，每個 stop 定義座標與 8 種變形參數。軸預設值（`def`）固定為來源輪廓，不需 stop。斜體且非預設字重的 drawn face 自動成為多軸 `CornerMaster`。 |
| F-07 | 變形過度警告（Strain） | 依據字型自身 `stem` 與閾值（筆畫增減 > `0.6 * stem`、水平縮放 `< 0.85` 或 `> 1.2`、切變 > `±15°`）標記警示。 |
| F-08 | 表格／比例數字生成 | 偵測 0–9 預設為 tabular 或 proportional；若缺乏另一種且 `GSUB` 無對應 feature，自動複製 0–9 與其變體（`zero`/`onum`/`lnum`/`salt`/`ssXX`/`cvXX`），新增 `.tf`/`.pf` 字元並以 Extension Lookup 方式無損擴充 `GSUB`。支援自訂 tabular 寬度。 |
| F-09 | Named Instances 管理 | 預設依 `wght` 與 `ital`/`slnt` 產生標準字重階梯（100–900）；支援 Auto 重建、Capture 擷取目前預覽座標、行內更名、點擊跳轉、刪除。 |
| F-10 | 四模式即時預覽 | 提供 **Text**（可直接編輯）、**Waterfall**（7 階字級）、**Glyphs**（133 字元網格）、**Numbers**（`pnum`/`tnum` 雙欄對照帳表）預覽，並可調整字級、行高、字距、對齊與即時軸滑桿。 |
| F-11 | 匯出可變 `.ttf` | 產出 `<FamilyName>[<tag1>,<tag2>,...].ttf`，內含 `fvar`、`gvar`（使用 shared tuple array）、`STAT` v1.2、`name` 與重建後的 `glyf`/`loca`/`hmtx`/`hhea`/`maxp`/`head`。 |
| F-12 | 匯出靜態 `.zip` | 依 `gvar` 區域權重將每個 named instance 精確展平為獨立靜態 `.ttf`，同時寫入 Typographic（`nameID 16/17`）與 legacy RIBBI（`nameID 1/2`）命名與 `OS/2`/`head` 樣式旗標，打包成 Stored `.zip`。 |
| F-13 | 家族來源管理 | 編輯中可持續 Add 新檔案、Replace（全部重置）、切換 default face、勾選/取消啟用 face、刪除單一 face。只要 default 與 drawn masters 簽章未變，使用者編輯過的軸線與設定皆會保留。 |

---

## 3. 介面設計與互動規格

### 3.1 視覺設計系統（Dark Theme Tokens）

原專案定義於 `app/globals.css`，採用極簡深色工作站風格：

| Token | 色碼 / 值 | 用途 |
| --- | --- | --- |
| `--bg` | `#08080a` | 主畫布背景 |
| `--panel` | `#0e0e11` | 左右側邊欄背景 |
| `--panel-2` | `#131317` | 浮動/微層級控制背景（例如 chip 刪除鈕） |
| `--line` | `rgba(255, 255, 255, 0.07)` | 預設邊框與分隔線（搭配 `white/6`, `white/8`, `white/10` 等） |
| `--line-strong` | `rgba(255, 255, 255, 0.14)` | 強調／懸停邊框 |
| `--text` | `#ededf0` | 主要文字 |
| `--muted` | `#8a8a94` | 次要文字、標籤、數值 |
| `--faint` | `#5c5c66` | 提示文字、區塊標題 |
| `--accent` | `#f5f5f7` | 主操作／強調色（主要按鈕採純白底黑字） |
| `--danger` | `#ff6b5e` | 錯誤、移除危險操作 |
| `--warn` | `#f0b429` | 警告、母版過度變形（`▲`） |
| `--font-sans` | `ui-sans-serif, -apple-system, "Segoe UI", Inter, system-ui, sans-serif` | UI 字型，啟用 `font-feature-settings: "cv01", "ss01"` |
| `--font-mono` | `ui-monospace, "SF Mono", "JetBrains Mono", "Cascadia Code", monospace` | 標籤、數值（一律 `tabular-nums`）、檔名 |

其他視覺細節：
- `.grain` 歡迎頁背景：`radial-gradient(circle at 50% 0%, rgba(255, 255, 255, 0.045), transparent 55%)`。
- `.scroll-thin` 細捲軸：寬/高 `8px`，thumb `rgba(255, 255, 255, 0.12)`，圓角 `8px`。
- 應用標誌 `LogoMark`：單色字母 `d`（SVG `viewBox="4 2 40 44"`），碗部輕盈並加粗至豎幹。

### 3.2 畫面結構

應用程式有兩個互斥的頂層畫面：

#### A. 初始匯入畫面（`Dropzone`）

當 `source == null` 時全螢幕置中顯示（最大寬度 `520px`）：
1. **標題區**：
   - 大標：`Make it variable`（`30px` semibold, tracking `-0.02em`）
   - 說明：`Drop one font, or a whole family. Extra weights and italics become real masters; whatever is missing is synthesised. Export a single variable .ttf.`
2. **拖放／點擊上傳區**（虛線圓角卡片 `rounded-2xl`, `py-14`）：
   - 支援 `dragover` 高亮、多檔 `drop`、`click` 開啟檔案選擇器（accept `.ttf,.otf,.woff,.woff2,.ttc,.otc`）。
   - 中央 `44×44` 圖示框：靜止顯示 `A`，載入中顯示旋轉 spinner。
   - 主文案：`Drop fonts, or click to browse`（載入中：`Reading outlines…`）
   - 副文案：`.ttf · .otf · .woff · .woff2 · .ttc · .otc — several at once for a family`
3. **錯誤提示區**（若有 `loadError`）：`danger` 色調 `Note`，支援多行（`whitespace-pre-line`）。
4. **底部說明**：解釋單母版限制與多字重插值優勢。

#### B. 主編輯畫面（`Editor`）

全視窗固定高度（無頁面級捲動），結構如下：

```text
+---------------------------------------------------------------------------------+
| Header (h=48px): [Logo] Delarry Typography Editor | [Family name input]  (•compiling) |
+------------------+-------------------------------------------+------------------+
| Left Aside       | Main (flex-1, min-w-0)                    | Right Aside      |
| w=320px          |                                           | w=300px          |
| bg=--panel       | +---------------------------------------+ | bg=--panel       |
|                  | | Preview Toolbar (h=44px)              | | (整體可捲動)     |
| Axes Panel       | | [Text|Waterfall|Glyphs|Numbers]       | |                  |
|  - AddAxis drawer| |          size | lh | ls | [Left|Ctr]  | | Sources · N      |
|  - AxisCard list | +---------------------------------------+ | ---------------- |
|    - name/tag    | | (buildError floating banner)          | | Numbers          |
|    - min/def/max | | Preview Stage (scrollable,            | | ---------------- |
|    - Masters     | |   building 時 opacity=0.45)           | | Instances · N    |
|      StopChips   | |                                       | |  (min-h=220px)   |
|      Position    | +---------------------------------------+ | ---------------- |
|      Deformation | | AxisSliders bottom bar                | | Export           |
|      (8 sliders) | |  grid repeat(auto-fit, minmax(230px)) | |                  |
|    - hidden/Rm   | +---------------------------------------+ |                  |
|  - Validation    |                                           |                  |
|    error notes   |                                           |                  |
+------------------+-------------------------------------------+------------------+
```

### 3.3 各面板詳細規格

#### 3.3.1 Header
- 左側：LogoMark 圖示框（`24×24`）+ 標題 `Delarry Typography Editor` + 分隔線 + `FamilyNameField`（寬 `220px`，placeholder `Family name`）。
- 右側：編譯狀態指示 `• compiling`（`building` 為 `true` 時淡入）。

#### 3.3.2 左側 `AxisPanel`（寬 `320px`）
- **標題列**：`AXES` + 右側 `+` 按鈕（展開/收合時旋轉 45°）。
- **`AddAxis` 展開區**：
  - 顯示尚未加入的註冊軸按鈕膠囊（顯示 monospace `tag` + 中文/英文 `name`）；若全部已加入則顯示 `All registered axes added.`。
  - 自訂軸輸入列：`TextInput`（寬 `92px`, monospace, `maxLength=4`, placeholder `TRML`）+ `Add custom axis` 按鈕（提交時不足 4 字元自動右補空白 `padEnd(4, " ")`，空字串或重複 tag 不新增）。
  - 提示文字：說明自訂 tag 必須含至少一個大寫字母。
- **`AxisCard` 手風琴卡片**（一次展開一張，或全部收合）：
  - 標頭：`tag` 徽章 + `name` + `min–max` 範圍 + `›` 箭頭（展開旋轉 90°）。
  - 展開內容：
    1. `Axis name` 輸入框 + `Axis tag` 輸入框（寬 `68px`, monospace, `maxLength=4`）。
    2. 三個 `size="sm"` 的 `Slider`（`clampInput=false`）：`Minimum`、`Default`、`Maximum`，範圍由 `axisRange(axis)` 決定：
       | 軸標籤 | 滑桿 lo | 滑桿 hi | step |
       | --- | --- | --- | --- |
       | `wght` | `1` | `1000` | `1` |
       | `wdth` | `25` | `200` | `0.5` |
       | `slnt` | `-90` | `90` | `0.5` |
       | `ital` | `0` | `1` | `0.01` |
       | `opsz` | `5` | `300` | `0.5` |
       | `GRAD` | `-1000` | `1000` | `1` |
       | 自訂軸 | `min - max(1, max-min)` | `max + max(1, max-min)` | `hi - lo <= 4 ? 0.01 : 1` |
    3. **Masters 區**：
       - 標題 `MASTERS` + `+` 按鈕：在目前預覽座標 `coords[axis.tag] ?? axis.def` 插入一個 stop（若該處已被佔用，改取 `(axis.def + axis.max) / 2` 四捨五入至小數 2 位），新 stop 會拷貝 `deformationAt(axis, at)` 以維持畫面不突變，並自動選取且移動預覽到該位置。
       - **`StopChips`**：依 `at` 升冪排列所有 stops 與 default：
         - `default`：虛線框、不可選取、顯示 `axis.def`。
         - `drawn master`（有 `faceId`）：實線框＋底線裝飾。
         - `strained stop`（`masterStrain != null`）：文字轉 `--warn` 並在右上角顯示 `▲`。
         - 懸停任何 stop chip 時右上角顯示圓形 `×` 刪除按鈕。
         - 點擊 stop chip 會選取它，並將 `coords[axis.tag]` 跳到 `stop.at` 讓預覽立即顯示該母版。
       - 情境文字：
         - 若 `axis.tag == "ital"` 且無任何 drawn stop：提示合成斜體僅為切變，無法重繪草寫字型。
         - 若 `axis.tag == "ital"` 且存在 `corners`：列出 `CornerList`（例如 `Bold Italic (wght 700, ital 1)`）。
         - 若選中的 stop 是 drawn master：顯示 `DrawnNote`（匹配成功字元數／總字元數，以及未匹配字元改採合成的說明，並提醒以下控制項會疊加在真實繪製輪廓之上）。
         - 若選中的 stop 有 `strain`：顯示黃色警告框。
       - 選中 stop 時顯示 `Position` 滑桿 + **`DeformationEditor`**（8 個 `size="sm"`, `clampInput=false` 的滑桿）：

         | 欄位 Key | 標籤 | step | 單位 | 顯示倍率 `scale` | 滑桿下限 `lo` | 滑桿上限 `hi` | 基準為 `upem`? | 雙擊重置 |
         | --- | --- | --- | --- | --- | --- | --- | --- | --- |
         | `weight` | Weight | `0.5` | `u` | `1` | `-0.12` | `+0.12` | 是 | `0` |
         | `grade` | Grade | `0.5` | `u` | `1` | `-0.12` | `+0.12` | 是 | `0` |
         | `slant` | Slant | `0.25` | `°` | `1` | `-30` | `+30` | 否 | `0` |
         | `widthScale` | Width | `0.5` | `%` | `100` | `50` | `160` | 否 | `100` |
         | `heightScale` | Height | `0.5` | `%` | `100` | `50` | `160` | 否 | `100` |
         | `tracking` | Tracking | `1` | `u` | `1` | `-0.15` | `+0.30` | 是 | `0` |
         | `advanceDelta` | Advance | `1` | `u` | `1` | `-0.30` | `+0.30` | 是 | `0` |
         | `yShift` | Y shift | `1` | `u` | `1` | `-0.30` | `+0.30` | 是 | `0` |

         *註：任何 `DeformationEditor` 編輯都會呼叫 `onEdit()` 確保預覽停留在該 `stop.at`。*
    4. 底部列：`Hidden from font pickers` 核取方塊（對應 `fvar` flags `0x0001`）+ `Remove` 危險按鈕。
- **驗證錯誤清單**：`issues.length > 0` 時在卡片列表下方逐條顯示 `danger` `Note`。

#### 3.3.3 中央 `Preview`
- **工具列（`h=44px`）**：
  - 左：4 段式 `Toggle`：`Text` / `Waterfall` / `Glyphs` / `Numbers`。
  - 右：`NumberField` 控制（預設值括號內）：
    - `size`（`96px`，範圍 `8–400`）
    - `lh`（`1.15`，範圍 `0.6–3`，step `0.01`）
    - `ls`（`0em`，範圍 `-0.2–1`，step `0.005`）
    - 對齊 `Toggle`：`Left` / `Center`（預設 `Left`）
- **預覽區**：
  - 浮動錯誤橫幅：當 `buildError != null` 時貼於頂部顯示。
  - 編譯中視覺回饋：`building == true` 時內容透明度降至 `0.45`（過渡 `200ms`）。
  - **Text 模式**：可編輯區塊（`contentEditable`），預設文字：
    ```text
    Handgloves
    Variable typography 0123
    ```
  - **Waterfall 模式**：取 `preview.text` 的第一行（空則用 `Handgloves`），依序渲染 `[14, 18, 24, 32, 44, 60, 84]` px（左側顯示字級標籤，單行截斷）。
  - **Glyphs 模式**：自適應網格（欄最小寬 `72px`，格高 `72px`，字級 `30px`，字距歸零置中），顯示固定字元集（133 字元）：
    `ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789.,;:!?'\"()[]{}@#$%&*+-=/\\<>~^ÀÁÂÃÄÅÇÈÉÊËÌÍÎÏÑÒÓÔÕÖÙÚÛÜàáâãäåçèéêëìíîïñòóôõöùúûüß`
  - **Numbers 模式**：左右雙欄比較 `Proportional (pnum)` 與 `Tabular (tnum)`，字級為 `round(clamp(size * 0.42, 14, 52))`，右對齊顯示固定帳表：
    - `Revenue: 1,111.11`
    - `Costs: 808.47`
    - `Margin: 9,302.64`
    - `Growth: 17.10%`
    - `Accounts: 41,071`
    - `Total: 52,310.32`
    - 若字型既無原生該 tag 也未啟用生成，標題旁顯示橘黃色 `not in this font`。
- **底部 `AxisSliders` 區**：
  - RWD 網格 `repeat(auto-fit, minmax(230px, 1fr))`。
  - 每條軸一個 `size="md"` 的 `Slider`，顯示 `tag`、`name`、目前座標，`step = (max - min <= 4) ? 0.01 : 1`，雙擊重置為 `axis.def`。

#### 3.3.4 右側 `InspectorPanel`（寬 `300px`，整體垂直可捲動）

由四個區塊以細線分隔：

1. **`SourceCard`**（標題 `SOURCES · <faces.length>`）：
   - 動作按鈕：`Add`（可再多選新增檔案，讀取中顯示 `Reading…`）、`Replace`（清空重置回到 Dropzone）。
   - 檔案角色清單（最大高度 `168px` 可捲動），每列包含：
     - 單選圓點：設為 `default`（若家族中存在直立體，則斜體不能被設為 default）。
     - 標籤：`faceLabel(face)`（collection 內顯示 `Subfamily (index+1/count)`）與副標：
       - `default`：`default · <weight>[ italic]`
       - `master`：`<weight>[ italic] · <pct>% drawn`（若匹配率 `< 90%` 顯示警告 `▲` tooltip）
       - `excluded`：刪除線樣式並顯示排除原因
     - 核取方塊：切換是否作為 master（`default` 不顯示；因家族/寬度/upem/重複被排除者禁用，僅 `"Turned off"` 可重新勾選）。
     - 懸停顯示 `×` 刪除該檔案（刪光後等同 `reset`）。
   - 資訊清單（`<dl>`）：`Format`（若為 CFF 轉換則附 ` → TrueType`）、`Glyphs`、`Units per em`、`Measured stem`（`<stem> u`）、`Default weight`。
   - 條件式警告/提示：`loadError`（danger）、`weightMismatch`（warn）、`source.notes`（warn）、`isAlreadyVariable`（warn）、`drawn.length > 0`（muted 說明 kerning/features/names 僅來自 default）。

2. **`NumbersCard`**（標題 `NUMBERS`）：
   - 顯示 `Default figures`（`Tabular` / `Proportional` / `—`）與 `Source has`（`tnum` / `pnum` / `no tnum / pnum`）。
   - 若缺任一數字 0–9，提示無法重排間距。
   - 若 `tnum` 與 `pnum` 皆已存在，提示無須生成。
   - 否則提供核取方塊 `Add tabular figures (tnum)` 或 `Add proportional figures (pnum)`；若啟用且為生成 tabular，展開 `Tabular width` 滑桿（範圍 `[minWidth, max(widest * 1.5, minWidth + 1)]`，step `1`，雙擊重置為 `widest`）。

3. **`InstanceList`**（標題 `INSTANCES · <count>`，`min-h=220px`）：
   - 動作按鈕：`Auto`（以 `defaultInstances` 重建）、`Capture`（將目前預覽座標存為 `Instance N`，`N` 取最小未佔用正整數）。
   - 每列包含：`▸` 跳轉按鈕（套用該 instance 座標）、可編輯名稱輸入框、各軸目前值（四捨五入以空白分隔）、懸停 `×` 刪除按鈕。
   - 高亮條件：所有軸與目前預覽座標差距 `< 0.01`。

4. **`ExportCard`**（標題 `EXPORT`）：
   - 統計列：`Masters`（`built.masterCount + 1`）、`Output size`（KB，小數 1 位）。
   - 顯示 `built.warnings`（warn）。
   - 主按鈕：`Download variable .ttf`（未就緒顯示 `Building…` 或 `Fix axis errors`），下載檔名：`<familyName去空白>[<tag1去空白>,<tag2去空白>].ttf`。
   - 次按鈕：`Statics .zip · <instanceCount> files`（匯出中顯示 `Flattening…`），下載檔名：`<familyName去空白>-static.zip`。

### 3.4 自訂控制元件互動細節

#### `Slider`（全幅卡片式滑桿）
核心常數與動畫參數：
- `HANDLE_INSET = 9px`、`HANDLE_MIN_LEFT = 6px`
- `DRAG_THRESHOLD = 4px`
- `EDIT_HOLD_MS = 800ms`
- `SNAP_ZONE = 0.035`（每個十分位左右各 3.5% 的磁吸區）
- `RUBBER_DEAD_ZONE = 20px`、`RUBBER_MAX = 26px`
- `TICKS = [0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9]`
- Spring 曲線（參考 Framer Motion）：`stiffness=420, damping=34, mass=0.7`

完整互動規則：
1. **連續拖曳**：按下後啟用 Pointer Capture，移動超過 `4px` 進入拖曳狀態，即時量化並回呼 `onChange`。
2. **橡皮筋超拖（Rubber-band）**：指標超出軌道左右邊緣時，超過 `20px` 死區後依公式延伸卡片寬度（左側超拖時同時向左偏移）：
   $$\text{rubber}(d) = \begin{cases} 0 & d \le 20 \\ \min\!\left(26,\; \dfrac{(d - 20) \times 0.5}{1 + (d - 20) / 220}\right) & d > 20 \end{cases}$$
   放開後以 spring 彈回 `0`。
3. **點擊磁吸**：移動未超過 `4px` 即放開，視為點擊；若距離最近的 10% 刻度在 `±0.035` 內則磁吸至該刻度，並以 spring 動畫移動填色條。
4. **長按編輯數值**：在數值文字上按住不放 `800ms`（且未拖曳），切換為行內文字輸入框（自動全選）；`Enter` 或失焦提交，`Escape` 取消。
5. **把手避讓（Dodging）**：當滑桿把手 X 位置靠近標籤右側（`< labelEnd + 6px`）或數值左側（`> valueStart - 6px`）時，把手透明度降至 `0.2`、橫向縮至 `0.5`、縱向縮至 `0.62`，避免遮蔽文字。
6. **鍵盤操作**：
   - `ArrowLeft` / `ArrowDown`：減 `step`（按住 `Shift` 為 `×10`）
   - `ArrowRight` / `ArrowUp`：加 `step`（按住 `Shift` 為 `×10`）
   - `Home` / `End`：跳至 `min` / `max`
   - `Enter`：進入行內編輯模式
   - **重要實作細節**：連續按鍵（key repeat）可能快於 UI 重繪，因此鍵盤步進必須以內部 `latest` ref 紀錄的最新提交值為基準，而非可能過時的 prop。
7. **雙擊重置**：有指定 `resetTo` 時，雙擊卡片直接設為 `resetTo` 並以 spring 動畫過渡。
8. **`clampInput`**：設為 `false` 時，鍵盤與直接輸入允許超出 `[min, max]`，僅軌道視覺填滿停在端點。

#### `NumberField`（Framer 式標籤拖曳數字欄）
- 按住左側 `label` 左右拖曳即可連續增減數值（`start + dx * step`，並 clamp 於 `[min, max]`）。
- 右側可直接鍵入小數，失焦後格式化至最多 3 位小數。

#### 其他基礎元件
- `Button`：4 種變體 `solid`（白底黑字 `h-9`）、`ghost`（微透白邊框 `h-9`）、`quiet`（透明懸停底色 `h-7`）、`danger`（懸停轉紅底紅字 `h-7`）。
- `Toggle`：分段切換按鈕組，選中項背景 `white/10`。
- `Note`：3 種語氣 `muted`、`warn`、`danger`。

---

## 4. 核心資料模型與狀態管理

### 4.1 基礎字型與輪廓模型

```text
Point { x: double, y: double, on: boolean }
  // on=true 為曲線上的點；on=false 為二次（或 CFF 中成對出現的三次）控制點

Glyph {
  endPts: int[]        // 每條輪廓最後一個點在 points 中的索引
  points: Point[]      // 所有輪廓展開的一維陣列
  advance: int         // 水平前進寬度（advance width）
  lsb: int             // 左側留白（left side bearing）
}

FontMetrics { unitsPerEm: int, numGlyphs: int, ascender: int, descender: int }

Outlines = GLYF | CFF | CFF2

RawFace {
  tables: Map<String, byte[]>
  outlines: Outlines
  format: String       // 例如 "WOFF2 · CFF", "TTC · TrueType", "TrueType"
  index: int           // collection 內索引
  count: int           // collection 總字型數（單一字型為 1）
}

SourceFace {
  id: String, fileName: String, fileSize: int, format: String, index: int, count: int,
  tables: Map<String, byte[]>,
  glyphs: Glyph[], cubic: boolean, names: String[]?, cmap: Map<Integer, Integer>,
  upem: int, ascender: int, descender: int,
  familyName: String, subfamilyName: String, version: String,
  declaredWeight: int, stem: double, measuredWeight: int,
  italic: boolean, italicAngle: double,   // post.italicAngle，負值向右傾斜
  widthClass: int, isVariable: boolean
}

GlyphHint { advance: double, center: double }

DrawnFace {
  id: String, label: String, fileName: String,
  weight: double, italic: boolean, italicAngle: double, shape: FontShape,
  glyphs: (Glyph | null)[],     // 與 default 等長；無法對齊的位置為 null
  hints: (GlyphHint | null)[],  // null glyph 的真實寬度與筆墨中心
  drawn: int                    // 成功對齊的字元總數
}

FaceRole =
  | Default(id, weight, italic)
  | Master(id, weight, italic, drawn, total)
  | Excluded(id, weight, italic, reason)

SourceFont {
  tables: Map<String, byte[]>, glyphs: Glyph[], metrics: FontMetrics,
  familyName: String, subfamilyName: String, version: String,
  declaredWeight: int, shape: FontShape, weightMismatch: boolean,
  isAlreadyVariable: boolean, fileName: String, fileSize: int, format: String,
  converted: boolean, glyphNames: String[]?, cmap: Map<Integer, Integer>,
  italic: boolean, italicAngle: double,
  drawn: DrawnFace[], roles: FaceRole[], notes: String[]
}
```

### 4.2 變體軸、變形與輸出模型

```text
Deformation {
  weight: double        // 單邊法線偏移 (font units)，預設 0
  grade: double         // 同 weight 但不改 advance，預設 0
  slant: double         // 切變角度 (度，正值右傾)，預設 0
  widthScale: double    // 水平縮放倍率，預設 1
  heightScale: double   // 垂直縮放倍率，預設 1
  tracking: double      // 均勻字距變化 (font units，居中分配)，預設 0
  advanceDelta: double  // 額外 advance 增量 (font units)，預設 0
  yShift: double        // 垂直位移 (font units)，預設 0
}

AxisStop { id: String, at: double, deformation: Deformation, faceId: String? }
CornerMaster { id: String, faceId: String, coords: Map<String, Double> }
AxisDef { id: String, tag: String, name: String, min: double, def: double, max: double, hidden: boolean, stops: AxisStop[] }
NamedInstance { id: String, name: String, coords: Map<String, Double> }
FontShape { upem: int, weight: double, stem: double }

FigureKind = TABULAR | PROPORTIONAL
FigureInfo { digits: int[]?, advances: int[], tabular: boolean, widest: int, minWidth: int, features: String[], generates: FigureKind? }
FigureOptions { enabled: boolean, tabularWidth: int? }   // 預設 { true, null }
FigurePlan { kind: FigureKind, digits: int[], sources: int[], firstNew: int, width: int, widest: int, names: String[], features: SubstitutionFeature[] }

MasterSpec { location: double[], glyphs: (Glyph | null)[] }
Master {
  peak: double[], start: double[], end: double[],
  dx: int[], dy: int[],      // 所有 glyph 的點展開成單一連續整數陣列，節省記憶體
  dAdvance: int[]            // 每 glyph 的 advance delta
}

BuildOptions { familyName: String, axes: AxisDef[], instances: NamedInstance[], corners: CornerMaster[]?, figures: FigureOptions? }
BuildResult { data: byte[], masterCount: int, warnings: String[] }
StaticFont { fileName: String, styleName: String, data: byte[] }
```

### 4.3 狀態保留與重新組裝規則（`assemble()`）

當使用者新增／移除／切換 default／切換啟用任何 face 時：
1. 計算簽章：`drawnSignature(source) = [defaultFace.id, source.italic, ...sorted(d.id:d.weight:d.italic)]`
2. **保留軸線**：若簽章未變（例如新增了一個被排除的他牌字型），**完全保留**使用者編輯過的 `axes` 與 `corners`。若簽章有變，僅重建 `wght`、`ital`（與含有 `faceId` 的軸）以及 `corners`，其餘使用者新增的軸（如 `wdth`, `opsz`, 自訂軸）完整保留。
3. **保留 Named Instances**：若重建前後的軸 `tag` 集合相同（排序後比對），保留現有 `instances` 並將座標 clamp 到新範圍；否則以 `defaultInstances(axes, source.italic)` 重建。
4. **保留家族名稱與數字設定**：若 `familyName` 與 `unitsPerEm` 皆與先前相同，保留使用者自訂的 `familyName` 與 `figures`；否則 `familyName` 重設為 `"<source.familyName> VF"`（避免覆蓋系統已安裝的靜態同名家族），`figures` 重設為 `DEFAULT_FIGURES`。
5. **軸線更名聯動**：`updateAxis` 修改 `tag` 時，同步將 `coords`、`corners[*].coords` 與 `instances[*].coords` 的舊 key 遷移為新 key。

### 4.4 非同步編譯排程

- 任何影響字型二進位的狀態變更皆呼叫 `rebuild()`：
  1. 清除舊計時器並遞增 `buildTicket`。
  2. 設置 `building = true`，延遲 **`260ms`**（debounce）後觸發。
  3. 執行 `validateAxes(axes)`，若有任何錯誤則中止編譯並顯示錯誤。
  4. **中止舊任務（Supersede）**：新編譯送出時立即取消仍在執行中的舊預覽任務（原專案直接 terminate Web Worker），確保最新編輯不需排隊等待過時建置。
  5. 僅當完成時 `ticket == buildTicket` 才更新預覽字型與 `built` 狀態。
- **Static `.zip` 匯出使用獨立背景執行緒**，避免預覽重建中斷正在進行的匯出作業。
- 資料傳遞最佳化：每次 `source` 變動只傳給背景工作緒一次；後續編輯僅傳遞輕量的 `BuildOptions`。

### 4.5 軸線驗證規則（`validateAxes`）

全部通過才允許編譯與匯出：
1. `axes.length >= 1` 且 `axes.length <= 64`。
2. `tag` 必須符合 `/^[\x20-\x7e]{4}$/`（恰好 4 個可列印 ASCII 字元）。
3. 不可有重複 `tag`。
4. 若 `tag` 不在 `REGISTERED_AXES` 中，**不可全部小寫**（`tag == tag.toLowerCase()` 即判錯，因全小寫標籤保留給 OpenType 註冊軸）。
5. 必須滿足 `min <= def <= max`，且 `min != max`。
6. 每個 `stop`：
   - 不可超出 `[min, max]`。
   - 不可等於 `def`（`def` 固定為來源輪廓）。
   - 同軸不可有兩個 stops 位於相同 `at`。

---

## 5. 字型處理管線與演算法規格

```text
輸入檔案 bytes (TTF/OTF/WOFF/WOFF2/TTC/OTC)
  │
  ▼  1. container.ts — 解包容器為 RawFace[]（TableMap）
  │
  ▼  2. face.ts — 解析輪廓 (glyf 或 CFF/CFF2)、cmap、post、name、OS/2、量測 stem
  │
  ▼  3. family.ts — 分群選 default、對齊輪廓/升階/聯合二次化、生成 GlyphHint
  │
  ▼  4. figures.ts — 分析 0–9，規劃 .tf/.pf 字元與 GSUB single substitution
  │
  ▼  5. build.ts (designSpace) — 兩階段母版建構：
  │       階段 A：drawn masters + corner masters → solveModel()
  │       階段 B：synthetic stops 以「clamp 到 drawn 範圍的插值結果」為基底變形
  │       合併所有 masters → model.ts (VariationModel) → regions & deltas
  │
  ├──► buildVariableFont(): rebuild glyf/loca/hmtx/hhea/maxp/head + GSUB/post/vmtx
  │                         + OS/2 + name + fvar + STAT + gvar(shared tuples) → sfnt
  │
  └──► buildStaticFonts(): 對每個 instance 執行 instantiate() 精確累加 gvar deltas
                           → 寫入雙模型 name + OS/2/head → sfnt → zip.ts (Stored ZIP)
```

### 5.1 `binary.ts` — Big-Endian 讀寫器
- OpenType/SFNT 一律為 **Big-Endian**。
- 需支援：`u8`, `i8`, `u16`, `i16`, `u32`（無號 32-bit）, `i32`, `fixed`（16.16 signed fixed-point，寫入 `round(v * 65536)`）, `f2dot14`（signed 2.14 fixed-point，讀 `i16() / 16384.0`、寫 `round(v * 16384)`）, `tag`（4-byte ASCII，不足補空白）, `bytes`, `pad(align)`, `patchU16`, `patchU32`。

### 5.2 `sfnt.ts` — 表目錄與 Checksum
- `checksum(bytes)`：將位元組以 4-byte unsigned big-endian 累加（mod `2^32`），結尾不足 4 bytes 者視為右補零。
- `buildSfnt(tables)`：
  - Sfnt version 固定寫 `0x00010000`（TrueType）。
  - Table tags **必須依 ASCII 字典序升冪排序**。
  - 目錄搜尋欄位：`entrySelector = floor(log2(numTables))`、`searchRange = (1 << entrySelector) * 16`、`rangeShift = numTables * 16 - searchRange`。
  - 每張表依 4-byte 對齊寫入，回填表目錄之 `checksum`、`offset`、`length`。
  - **關鍵順序**：將 `head` 表偏移 `+8`（`checkSumAdjustment`）歸零 → 計算整個檔案的 `checksum(out)` → 寫回 `(0xB1B0AFBA - sum) >>> 0`。

### 5.3 `container.ts` — 容器解包
依開頭 4-byte signature 派發：
- `0x00010000`、`0x74727565` (`'true'`)、`0x4F54544F` (`'OTTO'`)：一般 SFNT 表目錄。
- `0x74746366` (`'ttcf'`)：TTC/OTC 字型集合，讀取 `numFonts`（限 `1..1024`）及各 offset。
- `0x774F4646` (`'wOFF'`)：WOFF 1，各表若 `compLength < origLength` 以 **zlib-wrapped deflate** 解壓，驗證解壓後長度等於 `origLength`。
- `0x774F4632` (`'wOF2'`)：WOFF 2：
  - 內建規範順序的 **63 個 `WOFF2_KNOWN_TAGS`**（索引 `0..62`，`63` 表示後接 4-byte 明確 tag）。
  - 實作 `uintBase128`（最多 5 bytes，禁前導 `0x80` 與 32-bit 溢位）與 `uint255`（`253 → u16`, `255 → u8 + 253`, `254 → u8 + 506`, 其他直接回傳）。
  - `transformed` 判定：`glyf`/`loca` 在 `version == 0` 時為 transformed；其他表在 `version != 0` 時為 transformed。
  - 若 `flavor == 'ttcf'`，讀取 collection 表共享索引，並對 `glyf` 重建結果快取避免重複解碼。
  - 以 Brotli 解壓單一壓縮串流後，重建 `glyf`/`loca`（**永遠輸出 long `loca`，並把 `head.indexToLocFormat` 偏移 50 設為 `1`**）：
    - 讀取 7 個子串流長度：`nContour`, `nPoints`, `flagStream`, `glyphStream`, `composite`, `bboxStream`, `instructions`。
    - `bboxBitmap` 長度為 `4 * floor((numGlyphs + 31) / 32)` bytes，高位元在左（`0x80 >> (gid & 7)`）。
    - `contours < 0`（composite）：逐字複製 component records，bbox 從 `bboxStream` 讀 4 個 `i16`，略過/保留指令。
    - `contours > 0`（simple）：依 flag（bit 7 為 `0` 表示 on-curve，低 7 位 `0..127`）解碼 `(dx, dy)` triplet：
      - `0..9`: `dx = 0`, `dy = ±(((flag & 14) << 7) + b1)`
      - `10..19`: `dx = ±((((flag - 10) & 14) << 7) + b1)`, `dy = 0`
      - `20..83`: `b0 = flag - 20`, `dx = ±(1 + (b0 & 0x30) + (b1 >> 4))`, `dy = ±(1 + ((b0 & 0x0c) << 2) + (b1 & 0x0f))`（dy 符號看 `flag >> 1`）
      - `84..119`: `b0 = flag - 84`, `dx = ±(1 + (floor(b0/12) << 8) + b1)`, `dy = ±(1 + (((b0%12) >> 2) << 8) + b2)`
      - `120..123`: 12-bit + 12-bit（3 bytes）
      - `124..127`: 16-bit + 16-bit（4 bytes）
      - `withSign(f, v) = (f & 1) ? v : -v`
    - 指令長度讀自 `uint255(glyphStream)`，跳過 `instructions`（編輯器本就會捨棄 hinting）。
  - 重建 `hmtx`：讀取 `flags`（bit 0 為 proportional glyphs 省略 lsb 改用 `xMin`，bit 1 為 monospaced glyphs 省略 lsb 改用 `xMin`）。
- 輪廓表驗證：必須至少含有 `glyf`、`CFF ` 或 `CFF2` 之一，否則拋出點陣/SVG 不支援錯誤。

### 5.4 `glyf.ts` — TrueType 輪廓解析、分解與序列化
- 表格讀取：
  - `head`：`unitsPerEm` @18 (`u16`), `indexToLocFormat` @50 (`i16`, 0=short×2, 1=long)
  - `maxp`：`numGlyphs` @4 (`u16`)
  - `hhea`：`ascender` @4 (`i16`), `descender` @6 (`i16`), `numberOfHMetrics` @34 (`u16`)
- `parseGlyphs`：遞迴讀取並快取所有字元，深度上限 **`8`**。
  - **Simple glyph**：讀取 `endPts`、跳過 `instructions`、解碼 `REPEAT_FLAG (0x08)`、解碼 `x`/`y` delta（`X_SHORT 0x02`, `Y_SHORT 0x04`, `X_SAME_OR_POSITIVE 0x10`, `Y_SAME_OR_POSITIVE 0x20`）。
  - **Composite glyph**：依序處理 `ARG_1_AND_2_ARE_WORDS (0x0001)`、`ARGS_ARE_XY_VALUES (0x0002)`、`WE_HAVE_A_SCALE (0x0008)`、`MORE_COMPONENTS (0x0020)`、`WE_HAVE_AN_X_AND_Y_SCALE (0x0040)`、`WE_HAVE_A_TWO_BY_TWO (0x0080)`、`WE_HAVE_INSTRUCTIONS (0x0100)`、`SCALED_COMPONENT_OFFSET (0x0800)`、`UNSCALED_COMPONENT_OFFSET (0x1000)`。
    - 支援 XY 偏移（依 Apple 慣例在 `SCALED && !UNSCALED` 時對偏移量也套用 2×2 矩陣）與**點對齊錨點**（`points[arg1] - transformed[arg2]`）。
    - 捨棄 composite 指令。
- `writeGlyph`：空字元回傳空陣列；否則寫出 simple glyph（`instructionLength = 0`、重新計算 bbox、座標四捨五入、採用最短編碼並對連續相同 flag 做 RLE 壓縮上限 256 次、尾端 2-byte 對齊）。

### 5.5 `cff.ts` — CFF / CFF2 解析與 Type 2 Charstring 直譯器
- **INDEX**：CFF1 使用 `u16 count`，CFF2 使用 `u32 count`；offsets 為 **1-based**，相對 object data 前一 byte。
- **DICT**：支援 op `0..21`, `23` (CFF2 Private blend 略過), `24`, `12xx` escape ops，及運算元 `28` (i16), `29` (i32), `30` (BCD real nibble), `32..246`, `247..250`, `251..254`。
- **Subroutine bias**：`count < 1240 → 107`；`count < 33900 → 1131`；否則 `32768`。
- **FDSelect**：支援 format `0`, `3`, `4`（CIDFont / CFF2 必要）。
- **Charset**：支援 predefined（`offset <= 2` 採 ISOAdobe 規則）、format `0`, `1`, `2`；OID 查 `CFF_STANDARD_STRINGS`（391 個預定義字串）與 String INDEX。
- **CFF2 `ItemVariationStore`**：讀取各 `ItemVariationData` 的 `regionIndexCount`，供 `blend`（op `16`）彈出 `n * k` 個 deltas 並保留 `n` 個預設值。
- **Type 2 Charstring 直譯器**（子程序遞迴深度上限 `12`）：
  - Hints/Masks：`hstem (1)`, `vstem (3)`, `hstemhm (18)`, `vstemhm (23)`, `hintmask (19)`, `cntrmask (20)`（跳過 `(nStems + 7) >> 3` mask bytes）。
  - 路徑：`rmoveto (21)`, `hmoveto (22)`, `vmoveto (4)`, `rlineto (5)`, `hlineto (6)`, `vlineto (7)`, `rrcurveto (8)`, `rcurveline (24)`, `rlinecurve (25)`, `vvcurveto (26)`, `hhcurveto (27)`, `vhcurveto (30)`, `hvcurveto (31)`。
  - Flex：`flex (12 35)`, `hflex (12 34)`, `hflex1 (12 36)`, `flex1 (12 37)`。
  - 控制：`callsubr (10)`, `callgsubr (29)`, `return (11)`, `endchar (14)`（含已棄用 `seac` 雙字組合，深度上限 `2`，查 `STANDARD_ENCODING`）。
  - CFF2：`vsindex (15)`, `blend (16)`。
  - 算術/堆疊 escape ops：`and (3)`, `or (4)`, `not (5)`, `abs (9)`, `add (10)`, `sub (11)`, `div (12)`, `neg (14)`, `eq (15)`, `drop (18)`, `put (20)`, `get (21)`, `ifelse (22)`, `random (23)`, `mul (24)`, `sqrt (26)`, `dup (27)`, `exch (28)`, `index (29)`, `roll (30)`。
- **繞向轉換**：CFF 外輪廓為逆時針（CCW），讀取後於 `face.ts` 統一呼叫 `reverseContours` 轉為 TrueType 順時針（CW）。

### 5.6 `curves.ts` — 輪廓對齊、區段升階與聯合二次化
1. **`frameOf(glyph, italicAngle)`**：先去除斜體切變 `x' = x + tan(italicAngle) * y`，再建立正規化包圍盒 `[0,1]×[0,1]`，讓直立體與斜體可在同一座標空間比較。
2. **`pairContours(a, b)`**：僅允許相同點數／區段數的輪廓配對；配對代價：
   $$d = \sqrt{(c_{x1}-c_{x2})^2 + (c_{y1}-c_{y2})^2} + 0.5\cdot(|w_1-w_2| + |h_1-h_2|) + \begin{cases}10 & \text{sign 不同}\\0 & \text{相同}\end{cases} + \begin{cases}-10^{-6} & i = j\\0 & i \ne j\end{cases}$$
   依代價升冪貪婪配對（避免 `o` 的外圈與內圈對調）。
3. **`alignPoints`**（純二次家族快速路徑）：
   - 若所有輪廓數量、長度、`on/off` 模式、繞向皆相同且平均正規化漂移 `< 0.08`，直接沿用。
   - 否則配對輪廓、對齊繞向、嘗試所有旋轉偏移 `r`（僅當 `on/off` 模式完全相符），若最佳平均距離 `<= MAX_DRIFT (0.35)` 則成功。
4. **`toContours` / `alignContours` / `harmonize`**（區段級路徑）：
   - 將所有輪廓轉為 `Segment { start, controls[] }`（0=線、1=二次、2=三次）。全 off-curve 的合法 TrueType 圓會先插入隱含起點 `mid(pts[0], pts[1])`。
   - 對齊輪廓並旋轉起點（`MAX_DRIFT = 0.35`）。
   - `harmonize`：對所有母版的同位置區段取最高階數，線升二次插中點、線升三次插 `1/3` 與 `2/3`、二次升三次精確轉換（`2/3` 權重）。
5. **`emitTogether(sets, tolerance)`**（聯合二次化）：
   - 預設 `tolerance = max(0.5, upem / 1000)`。
   - 單一二次貝茲近似三次貝茲的誤差上界：
     $$\text{error} = \frac{\sqrt{3}}{36} \cdot \|p_0 - 3p_1 + 3p_2 - p_3\|$$
   - 單區段切割段數：`n = error <= tolerance ? 1 : min(16, ceil(cbrt(error / tolerance)))`。
   - **所有母版取該區段所需的 `max(n)`**，確保切割後點數完全一致！
   - 每段 `[t0, t1]` 使用 De Casteljau 切分出 `[a, b, c, d]`，再轉二次控制點 `q = (3*(b + c) - (a + d)) / 4`，最後將所有座標四捨五入為整數。

### 5.7 `stem.ts` — 筆畫量測與字重曲線
- **掃描線量測 (`measureStem`)**：
  - 取樣步距 `stride = max(1, floor(glyphs.length / 500))`（兼顧速度與大字集效能）。
  - 跳過點數 `< 4` 或高度 `< 0.15 * upem` 的標點與重音符號。
  - 在 `y = yMin + height / 2` 做半開區間多邊形掃描線求交點並排序，取相鄰交點配對寬度在 `[0.004 * upem, 0.5 * upem]` 內之**最小值**。
  - 所有取樣字元之最小值取**中位數**；無樣本時回退為 `0.082 * upem`。
- **等比字重曲線**：
  - 基準比例：`REGULAR_STEM_RATIO = 0.082`
  - 每 +100 字重筆畫倍率：`WEIGHT_RATIO = 1.17`
  - `stemAt(w, w0, s0) = s0 * 1.17^((w - w0) / 100)`（永不歸零，向下外推安全）。
  - `inferWeight(stem, upem, step=25)`：反推字重並 clamp 在 `[100, 900]`。

### 5.8 `transform.ts` — 輪廓合成變形
- 常數：`ADVANCE_COMPENSATION = 0.8`。
- **`embolden(points, endPts, amount)`**：
  - 加總所有輪廓的有號鞋帶面積（shoelace area），依總面積正負自動決定外法線方向（`total > 0 ? -1 : 1`），兼容 TrueType CW 與 PostScript CCW。
  - 對每點取前後邊的外法線平均並單位化（長度 `< 1e-9` 的尖點/重合點保持不動）。
  - Miter 補償倍率：`min(2, 1 / max(0.35, sqrt((1 + dot) / 2)))`。
  - 新座標：`p' = p + n * amount * winding * miter`。
- **`applyDeformation(source, d)`**（嚴格順序）：
  1. `points = embolden(source.points, source.endPts, d.weight + d.grade)`
  2. `shear = tan(d.slant * PI / 180)`
  3. 逐點轉換：
     ```text
     y' = p.y * d.heightScale + d.yShift
     x' = p.x * d.widthScale + shear * y' + d.weight + d.tracking / 2
     ```
     （注意：`d.weight` 偏移維持左側留白穩定，而 `d.grade` 刻意不偏移。）
  4. 前進寬度（僅當 `source.advance > 0`）：
     ```text
     advance' = max(0, round(advance * d.widthScale + 2 * d.weight * 0.8 + d.tracking + d.advanceDelta))
     ```
  5. `lsb = hasGeometry ? round(min(x')) : source.lsb`。

### 5.9 `axes.ts` — 註冊軸預設與母版警告
- 預設 `REGISTERED_AXES` 配方（`s = upem / 1000`, `weightOffset(t) = (stemAt(t, w, stem) - stem) / 2`）：

| Tag | Name | min | def | max | 初始 Stops 配方 |
| --- | --- | --- | --- | --- | --- |
| `wght` | Weight | `100` | `clamp(shape.weight,100,900)` | `900` | `100..900`（每 100，跳過 `def`），`weight = weightOffset(value)` |
| `wdth` | Width | `75` | `100` | `125` | `75: {widthScale: 0.75}`, `125: {widthScale: 1.25}` |
| `slnt` | Slant | `-12` | `0` | `0` | `-12: {slant: 12}`（注意 `slnt` 負值右傾） |
| `ital` | Italic | `0` | `0` | `1` | `1: {slant: 11, widthScale: 0.97, weight: -stem * 0.04}` |
| `opsz` | Optical Size | `8` | `14` | `144` | `8: {weight: stem * 0.09, tracking: 28*s, widthScale: 1.015}`<br>`144: {weight: -stem * 0.10, tracking: -20*s, widthScale: 0.99}` |
| `GRAD` | Grade | `-200` | `0` | `150` | `-200` 與 `150`: `grade = (stemAt(w + v, w, stem) - stem) / 2` |

- **`makeFamilyAxes`**：
  - `min = min(100, ...all)`, `max = max(900, ...all)`。
  - 直立 uploaded faces 成為 `wght` 上的 drawn stops。
  - 僅在 `[lightest, heaviest]` 範圍**之外**補上 `100..900`（每 100）的 synthetic stops，且各自相對於**最近的極端 drawn master** 計算 `weightOffset`。
  - 若 default 自身即為斜體（`italicDefault`）：僅回傳 `[wght]`，不建立 `ital`。
  - 否則若無 uploaded italic：附上預設合成 `ital` 軸；若有，與 default 同字重的斜體成為 `ital=1` drawn stop（否則依平均 `italicAngle` 合成），其餘字重的斜體全部成為 `CornerMaster { wght, ital: 1 }`。
- **`masterStrain` 警告閾值**：
  - `|2 * (weight + grade)| > stem * 0.6`
  - `widthScale < 0.85 || widthScale > 1.2`
  - `|slant| > 15`
- **`normalize(axis, value)`**：分段線性映射至 `[-1, 1]`，並 clamp。

### 5.10 `face.ts` & `family.ts` — 讀取與家族組裝
- **斜體判斷（任一成立）**：`OS/2.fsSelection & 0x0001`、`fsSelection & 0x0200` (OBLIQUE)、`head.macStyle & 0x0002`、或 `subfamilyName` 符合 `/italic|oblique|slanted/i`。若為斜體且 `post.italicAngle == 0`，預設視為 `-11`。
- **家族成員篩選**：無明確指定 `defaultId` 時，以出現次數最多的 `familyName` 為錨點；排除條件依序為手動停用 (`"Turned off"`)、不同 `familyName`、不同 `widthClass`、不同 `upem`。
- **字重一致性檢查（`placeWeights`）**：分直立/斜體兩組依 `declaredWeight` 排序；若同宣告字重但 stem 差 `> 3%`，或較重者 stem `< 較輕者 * 0.98`，則捨棄所有宣告值，改用 `inferWeight(stem, upem, step=1)`（不取整避免兩個不同字重撞名）。
- **重複樣式去重**：以 `${weight}-${isItalic}` 為鍵，先載入者保留。
- **字元匹配（`matchGlyphs`）**：`.notdef` (gid 0) → `cmap` codepoint → `glyph name` → 若總字元數相同且共同 codepoint 中有 **`> 98%`** 的 gid 完全相同，則其餘未匹配字元直接以相同 gid 配對。
- **清除舊變體資料（`stripVariationData`）**：若來源已有 `fvar`，分別將以下 32-bit offset 歸零（操作在副本上）：`GDEF` @14 (`v1.3+`)、`GSUB` @10 (`v1.1+`)、`GPOS` @10 (`v1.1+`)、`BASE` @8 (`v1.1+`)。
- 若 default 來自 CFF：刪除 `CFF `, `CFF2`, `VORG`，並將 charset 名稱寫入 `post` format 2。

### 5.11 `figures.ts` & `gsub.ts` — 數字特性與無損 GSUB 擴充
- **判定規則**：必須存在完整 U+0030–U+0039；`widest - min(advances) <= 1` 視為 `tabular`。
  - `tabular` 且無 `pnum` → 產生 `proportional`（後綴 `.pf`）。
  - `!tabular` 且無 `tnum` → 產生 `tabular`（後綴 `.tf`）。
- **變體數字探索**：透過 `substitutesOf` 掃描符合 `/^(zero|onum|lnum|salt|ss\d\d|cv\d\d)$/` 的 Type 1 (SingleSubst) lookup，找出所有受影響的數字變體字元，一併複製並加入前後雙向對映（`tnum`/`pnum`）。
- **間距重算**：
  - **Tabular**：每個 master 以該 master 最寬數字的增量等量平移目標寬度 `width = max(1, round(plan.width + (masterWidest - defaultWidest)))`，左右等量補空間 `shift = round((width - advance) / 2)` 以保留光學偏心。
  - **Proportional**：以筆墨最寬數字的平均 sidebearing `refSide` 作為上限，收緊過寬的左右留白（`newL = min(lsb, refSide)`, `newR = min(rsb, refSide)`）。
- **`equalizeDigits`**：確保原本就是 tabular 的預設數字，在合成／回退 master 裡不會因 1 unit 誤差而破壞對齊。
- **`addSubstitutions`（無損擴充 `GSUB`）**：
  - 保留原始 `GSUB` 位元組原封不動接在新表尾端（4-byte 對齊）。
  - 在前方重新建立 Header (v1.0)、`ScriptList`、`FeatureList`（按 tag 排序，保留 `size`/`ssXX`/`cvXX` 的 feature params）與 `LookupList`。
  - 每個原始 lookup 包裝為 **Type 7 Extension Substitution lookup**（32-bit offset 指向尾端原 subtable），**lookup index 完全不變**，因此原本的上下文替換（contextual lookups）不會失效。
  - 新增的 `tnum`/`pnum` 以 Type 1 Format 2（explicit substitutes）附在尾端並註冊至所有 script/langSys（若缺 `DFLT` 則自 `latn` 或首個 script 複製建立）。
  - 若前面索引區超過 16-bit offset 上限（64 KB），拋錯並由上層記錄 warning（不中斷字型匯出）。

### 5.12 `model.ts` — VariationModel 求解器
忠實移植自 `fontTools.varLib.models.VariationModel`：
1. 統計各軸的 on-axis 座標集合 `axisPoints`。
2. 依 `locationKey` 排序所有母版：`rank`（非零軸數）→ `-onPoint` → 軸索引順序 → 符號 → 絕對值。
3. `computeSupports`：
   - 每個正座標軸初始化 `[0, v, maxV]`，負座標軸初始化 `[minV, v, 0]`。
   - 若先前已處理的同軸集合母版位於當前區域盒內，依比例最大原則（cutting back）縮減該軸的 `lower` 或 `upper` 邊界，避免重複計算。
4. `solveModel`：依序計算每個母版於自身位置受先前母版影響的 `supportScalar` 權重，逐點與逐 advance 減去先前貢獻後**每步四捨五入為整數**，存入平坦 `Int32Array`。
5. 若某字元在某母版中為 `null`（未匹配且無 hint），其 delta 留 `0`（直接沿用模型預測值）。

### 5.13 `gvar.ts`、`fvar.ts`、`name.ts` 與 `build.ts`
- **`gvar.ts`**：
  - Master 上限 `0x0FFF`（4095）。
  - **必須使用 Shared Tuple Array**：將所有 `peak` 放入表頭之後的 `sharedTuples`，tuple header 只存索引（**禁止用 `EMBEDDED_PEAK_TUPLE 0x8000`**，詳見第 6 節）。
  - Tuple flag：`index | PRIVATE_POINT_NUMBERS (0x2000) | (intermediate ? INTERMEDIATE_REGION (0x4000) : 0)`。
  - `needsIntermediate`：當任一軸的 `start != min(peak, 0)` 或 `end != max(peak, 0)` 時設為 `true`，並輸出 `start`、`end` 各 `axisCount` 個 `F2Dot14`。
  - **Deltas 與 4 個 Phantom Points**：每個字元包含 `n` 個輪廓點 + 4 個 phantom points，其中 `xs[n] = 0`、`xs[n+1] = dAdvance[gid]`、`ys[n..n+3] = 0`。
  - 若所有 `xs`/`ys` 皆為 0，該字元不寫 tuple。
  - RLE 壓縮 `packDeltas`：每段最長 64，零值 `0x80 | (run-1)`、word（`i16`, `< -128 || > 127`）`0x40 | (run-1)`、byte（`i8`）`run-1`。
  - `flags = 1`（32-bit long offsets），`packed point numbers` 第一位元組寫 `0`（代表套用所有點）。
- **`fvar.ts`**：
  - `fvar` v1.0：`axesArrayOffset = 16`, `axisSize = 20`, `instanceSize = axisCount * 4 + 6`（含 `postScriptNameID`）。`hidden` 設 `0x0001`。
  - `STAT` v1.2：`designAxisSize = 8`, `designAxesOffset = 20`；所有 Axis Value 採 **Format 1（12 bytes）**。僅對有明確公開名稱的軸線位置輸出：`wght`（每 100，400 標 `elidable`）、`wdth`（標準 9 級，100 標 `elidable`）、`ital`（0=`Roman` elidable, 1=`Italic`）、`slnt`（0=`Roman` elidable, `min`=`Slanted`）。
- **`name.ts`**：
  - Format 0，每個 entry 寫入 Windows English (`platform=3, encoding=1, lang=0x0409`, UTF-16BE)；若字串為純 ASCII，同時寫入 Mac Roman (`platform=1, encoding=0, lang=0`)。
  - 紀錄須依 `(platformID, encodingID, languageID, nameID)` 升冪排序。
  - `postScriptSafe`：移除非 `0x21..0x7e` 與 `[]{}()<>/%`，截斷 63 字元，空字串回退 `"Font"`。
  - `NameBuilder`：固定 ID 為 `1, 2, 3, 4, 5, 6, 16, 17`（可變字型額外含 `25` PostScript prefix）；動態名稱從 `256` 起配發並自動去重複。
- **`build.ts` — `DROPPED` 清單（共 15 張）**：
  `fpgm`, `prep`, `cvt `, `hdmx`, `LTSH`, `VDMX`, `DSIG`, `fvar`, `gvar`, `avar`, `cvar`, `HVAR`, `VVAR`, `MVAR`, `STAT`
- **`build.ts` — `designSpace` 兩階段邏輯**：
  1. 先放置所有 on-axis drawn masters（若字元未匹配，先用 `fallbackDeformation`（`weight = (face.stem - source.stem) / 2`, `slant = face.italic && !source.italic ? -face.italicAngle : 0`）變形，再若有 `GlyphHint` 則 `fitToHint` 對齊真實 advance 與 ink center）。若有手動附加 `stop.deformation`，再疊加上去。同時記錄各軸已繪製範圍 `extent[a] = [lo, hi]`。
  2. 先解一次 `onAxis = solveModel(base, drawn)`，再放置多軸 `CornerMaster`（缺字元時改用 `onAxis` 在該角點預測的輪廓套 `fitToHint`）。
  3. 再解 `drawnMasters = solveModel(base, drawn)`。
  4. 放置 synthetic stops：先將自身座標 clamp 進 `extent[a]` 作為 anchor，在 anchor 處取 `basis`（非 0 時呼叫 `instantiate(base, drawnMasters, anchor)`），再套用 `stop.deformation`。
  5. 最終呼叫 `solveModel(base, [...drawn, ...synthetic])`。
- **`build.ts` — `rebuildOutlineTables` 精確偏移**：
  - `glyf`：每字元 4-byte 對齊；`loca`：一律 long 32-bit。
  - `hmtx`：對每個字元寫入完整 `(u16 advance, i16 lsb)`，`hhea.numberOfHMetrics` @34 設為 `numGlyphs`。
  - `hhea`：`advanceWidthMax` @10, `minLsb` @12, `minRsb` @14, `xMaxExtent` @16, `numberOfHMetrics` @34。
  - `maxp`：完整重建為 v1.0（32 bytes），`numGlyphs` @4, `maxPoints` @6, `maxContours` @8, `maxZones = 1` @14，其餘 composite/hinting 欄位全部歸 `0`。
  - `head`：`xMin` @36, `yMin` @38, `xMax` @40, `yMax` @42（涵蓋 default 與每個 master 的點位移極值，clamp 於 `i16`；注意原實作未累加多重同時啟動的 master，Java 版可評估是否維持或改善），`indexToLocFormat = 1` @50。
- **`build.ts` — `buildStaticFonts`**：
  - 呼叫 `instantiate(base, masters, normalised)` 直接累加 `gvar` deltas，確保展平結果與可變字型渲染**完全一致**。
  - 雙軌命名：
    - `nameID 16/17`：完整 `family` 與 `style`。
    - `nameID 1/2`（RIBBI）：僅當 `weightPart` 為 `Regular` 或 `Bold` 時維持原 family；其餘（如 `Light`, `SemiBold`, `Black`）將字重併入 `legacyFamily = "<family> <weightPart>"`，`legacyStyle` 僅保留 `Italic` 或 `Regular`。
  - 檔名碰撞防護：重複的 `psStyle`（不分大小寫）自動遞增附加上 `2`, `3`, ...。
  - 更新 `OS/2.usWeightClass` (@4), `OS/2.usWidthClass` (@6, 1–9 對應 50..200), `OS/2.fsSelection` (@62: `ITALIC=0x0001`, `BOLD=0x0020`, `REGULAR=0x0040`), `head.macStyle` (@44: `BOLD=0x0001`, `ITALIC=0x0002`)。

### 5.14 `zip.ts` — Stored ZIP 打包
- Little-Endian，壓縮方法 `0`（Stored，無壓縮，因字型已高密度且下載速度優先）。
- 寫入標準 Local File Header (`0x04034b50`)、Central Directory Header (`0x02014b50`)、End of Central Directory (`0x06054b50`)、CRC32（多項式 `0xEDB88320`）與 MS-DOS 時間戳。
- Java 可直接改用內建 `java.util.zip.ZipOutputStream`（可設 `STORED` 並填入 CRC/size 或直接使用 `DEFLATED`）。

---

## 6. 關鍵實作陷阱與驗證策略

以下為原專案 `docs/icon-font-system.md` 記錄的實戰踩坑紀錄，Java 重寫時務必嚴格遵守：

1. **表格欄位偏移必須逐一驗證**：例如把 `maxPoints` 誤寫到 `maxp` offset 4 會覆蓋 `numGlyphs`，錯誤會在後續 `gvar` 解析才爆開。每次修改欄位後應立即用獨立解析器重讀驗證。
2. **`head.checkSumAdjustment` 順序不可錯**：必須先歸零 → 算全檔 checksum → 寫回 `0xB1B0AFBA - sum`。
3. **不可省略 4 個 Phantom Points**：若沒有 `HVAR`，`gvar` 的 phantom point `n+1`（x-delta = `dAdvance`）是讓字寬隨軸線變動的唯一機制。
4. **必須寫入 `gvar` Shared Tuples，禁止 Embedded Peak Tuples**：HarfBuzz（及 Chrome）在測試中對 `EMBEDDED_PEAK_TUPLE (0x8000)` 會**靜默忽略 intermediate regions**，直接退化為線性插值，且完全不報錯。改用 Shared Tuple Array 後渲染正確且檔案更小（8.51 MB → 7.76 MB）。
5. **中間區域（Intermediate Region）必須顯式寫出**：任何 `peak != ±1` 且未填寫明確 `[start, end]` 的母版，預設區域 `min(peak,0)..max(peak,0)` 會在其自身座標以外完全歸零。
6. **自訂軸標籤禁止全小寫**：匯出前必須擋掉未註冊的全小寫 4 字元 tag。
7. **只要存在 `fvar` 就必須輸出 `STAT`**：最小合法 `STAT` 也需要 `designAxes` + `elidedFallbackNameID`（`axisValueCount` 可為 0）。
8. **驗證迴圈必須包含「真實渲染引擎 A/B 比對」**：只用 `fontTools` 讀取通過不夠，需同時載入「本程式輸出」與「`fontTools` 重存後的同邏輯字型」，特別量測**兩個母版之間的中間座標**寬度與輪廓是否完全一致。

---

## 7. Java 重寫架構建議（Typographust4J）

### 7.1 執行環境觀察
目前 `C:\Users\chokh\IdeaProjects\Typographust4J\src\Main.java` 使用 `void main()` 與 `IO.println(...)` 語法，代表專案已針對 **Java 25+**（compact source files）設定。重寫時可充分利用 `record`、`sealed interface`、pattern matching、`var` 等現代語法讓程式高度精簡且型別安全。

### 7.2 建議套件分層

完全保持「核心字型引擎零 UI 依賴」的設計（對應原專案 `lib/font/`）：

```text
src/main/java/com/typographust/
├── font/
│   ├── io/
│   │   ├── BinaryReader.java        // 對應 binary.ts (Big-Endian)
│   │   ├── BinaryWriter.java        // 對應 binary.ts (back-patch + pad)
│   │   └── SfntBuilder.java         // 對應 sfnt.ts
│   ├── container/
│   │   ├── FontContainerReader.java // 對應 container.ts (TTF/OTF/TTC/OTC/WOFF/WOFF2)
│   │   ├── Woff2Decoder.java        // uintBase128, uint255, reconstructGlyf/Hmtx
│   │   └── RawFace.java
│   ├── outline/
│   │   ├── Point.java, Glyph.java, FontMetrics.java
│   │   ├── GlyfCodec.java           // 對應 glyf.ts
│   │   ├── CffParser.java           // 對應 cff.ts (CFF1/CFF2 charstrings)
│   │   ├── CurveAligner.java        // 對應 curves.ts (harmonize + joint quadratize)
│   │   └── StandardNames.java       // 對應 stdnames.ts (Mac 258, CFF 391, StandardEncoding)
│   ├── table/
│   │   ├── CmapParser.java          // 對應 cmap.ts
│   │   ├── PostCodec.java           // 對應 post.ts
│   │   ├── NameCodec.java           // 對應 name.ts
│   │   ├── GsubEditor.java          // 對應 gsub.ts
│   │   ├── FvarStatBuilder.java     // 對應 fvar.ts
│   │   └── GvarBuilder.java         // 對應 gvar.ts (Shared Tuples!)
│   ├── synthesis/
│   │   ├── StemMeasurer.java        // 對應 stem.ts
│   │   ├── Deformation.java         // 對應 transform.ts
│   │   ├── AxisModels.java          // 對應 axes.ts
│   │   ├── FigurePlanner.java       // 對應 figures.ts
│   │   └── VariationModel.java      // 對應 model.ts
│   ├── FamilyAssembler.java         // 對應 face.ts + family.ts
│   ├── FontBuilder.java             // 對應 build.ts
│   └── StaticZipWriter.java         // 改用 java.util.zip.ZipOutputStream
├── cli/
│   └── SmokeCli.java                // 對應 scripts/smoke.ts，便於 headless 驗證與 fontTools 比對
├── app/
│   ├── EditorState.java             // 對應 store.ts (observable state / ViewModel)
│   └── BuildScheduler.java          // 對應 buildClient.ts + build.worker.ts (debounce + cancel)
└── ui/                              // 桌面 GUI 層（見 7.4 節）
```

### 7.3 TypeScript → Java 對應與注意事項

| 原 TypeScript 機制 | Java 建議對應 | 注意事項 |
| --- | --- | --- |
| `Uint8Array` / `DataView` | `byte[]` + `BinaryReader`/`BinaryWriter` | Java `byte`/`short`/`int` 皆為有號，務必用 `& 0xFF`、`& 0xFFFF`、`Integer.toUnsignedLong(...)` 避免符號擴展錯誤。 |
| `Int32Array`（`gvar` flat deltas） | `int[]` | 維持平坦連續記憶體配置，避免物件開銷（大字型 CJK 尤為關鍵）。 |
| `DecompressionStream("deflate")` | `java.util.zip.Inflater` | WOFF 1 為 zlib-wrapped deflate（`new Inflater(false)`）。 |
| `brotli/decompress` | `org.brotli:dec`（純 Java） | 僅用於 WOFF2 解壓，體積輕量且無 native 依賴。 |
| `lib/font/zip.ts` | `java.util.zip.ZipOutputStream` | 設 `ZipEntry.STORED`（搭配 `CRC32`）可與原行為完全一致，亦可選用 `DEFLATED`。 |
| `Math.round(x)` | `Math.round(x)` | 兩者對 `.5` 皆朝 `+∞` 進位（`floor(x + 0.5)`），行為一致。 |
| `f2dot14` 寫入 | `(short) Math.round(Math.clamp(v, -2.0, 1.99993896484375) * 16384.0)` | 原 JS 未 clamp `2.0`，Java 顯式 clamp 更安全。 |
| `tags.sort()` | `TreeMap` 或 `Comparator.naturalOrder()` | 皆按 ASCII/UTF-16 code unit 排序，與 OpenType 要求一致。 |
| `String.charCodeAt` / UTF-16BE | `StandardCharsets.UTF_16BE` / `US_ASCII` | `name` 表與 `post` 表編碼明確指定字元集，切勿依賴系統預設編碼。 |
| Web Worker + `terminate()` | `ScheduledExecutorService` (260ms debounce) + `ExecutorService` + `AtomicLong buildTicket` + 中斷旗標 | Java 無法強制安全終止執行緒，應在長迴圈（glyph parsing、`designSpace`、`solveModel`、`buildGvar`）內定期檢查 `Thread.currentThread().isInterrupted()` 或 `ticket != latestTicket` 以提早中止過時編譯。Static `.zip` 匯出使用獨立執行緒。 |
| `new Map<K, V>` | `LinkedHashMap` / `HashMap` | 需保留插入順序之處（例如 `TableMap`、`NameBuilder`）用 `LinkedHashMap`。 |

### 7.4 即時預覽（Live Variable Font Preview）架構選項

在 Java 桌面程式中渲染**真正即時套用 `fvar`/`gvar` 變體軸**是與瀏覽器最大的差異（標準 AWT/Swing `Font` 對任意 `font-variation-settings` 支援受限），建議依目標擇一：

1. **方案 A（最精準、低成本）**：在桌面外殼內嵌 **JCEF / JavaFX WebView** 作為中央 Preview 畫布，透過本機記憶體/自訂 URL handler 提供剛編譯的 `.ttf` 給 CSS `@font-face` 與 `font-variation-settings`（與原瀏覽器渲染完全一致，也能直接驗證 HarfBuzz/Chromium 行為！）。
2. **方案 B（純原生高效能）**：使用 **Skija / HarfBuzz / FreeType** 綁定，真正以 native 引擎進行變體軸排版與抗鋸齒渲染（支援 Glyph/Numbers OpenType `tnum`/`pnum` feature 預覽）。
3. **方案 C（零外部依賴原型）**：直接呼叫 `FontBuilder.instantiate(base, masters, normalisedCoords)` 取得展平後的 `Glyph` 輪廓，以 Java `Graphics2D` / `Path2D.Double`（`quadTo` 處理二次貝茲）即時繪製預覽。優點是開發 Phase 1 即可看圖，缺點是需自行排版換行與處理 `GSUB`（如 `tnum`/`pnum`）。

> 建議路線：先完成純 Java `font` 核心 + `SmokeCli` 通過 `fontTools` 驗證 → UI 原型階段用方案 C 快速驗證 → 正式版視發佈方式切換方案 A 或 B。

### 7.5 建議開發階段（Phase Plan）

1. **Phase 1 — 基礎 I/O 與 CLI 讀取**：實作 `BinaryReader/Writer`、`SfntBuilder`、`CmapParser`、`PostCodec`、`NameCodec`、`GlyfCodec`、`FontContainerReader`（先支援 TTF/TTC，再加 WOFF/WOFF2/CFF）。
2. **Phase 2 — 筆畫量測與單母版變體**：實作 `StemMeasurer`、`Deformation`、`AxisModels`、`GvarBuilder`（shared tuples + 4 phantom points）、`FvarStatBuilder`、`FontBuilder` 與 `SmokeCli`。執行 `fontTools` 結構驗證。
3. **Phase 3 — 多字型家族與 VariationModel**：實作 `CurveAligner`、`FamilyAssembler`、`VariationModel`，支援多字重、斜體與 `CornerMaster`。特別驗證**兩母版間的中間座標**輸出。
4. **Phase 4 — 數字特性與靜態匯出**：實作 `GsubEditor`（Type 7 Extension 無損擴充）、`FigurePlanner`、`instantiate()` 與 `StaticZipWriter`。
5. **Phase 5 — GUI 與互動控制項**：實作 Dropzone、三欄式 Editor、四模式 Preview、非同步 `BuildScheduler`，以及具備磁吸/橡皮筋/長按編輯/避讓特性的 `Slider` 元件。

---

## 8. 附錄：原始檔案對照表與測試腳本

| 原檔案路徑 | 行數 | 職責 |
| --- | --- | --- |
| `lib/font/binary.ts` | 180 | Big-Endian 讀寫、定點數、back-patching |
| `lib/font/sfnt.ts` | 76 | SFNT 目錄建置、checksum、`checkSumAdjustment` |
| `lib/font/container.ts` | 473 | TTF/OTF/TTC/OTC/WOFF1/WOFF2 解包與重建 |
| `lib/font/glyf.ts` | 376 | `glyf`/`loca`/`hmtx` 解析、composite 分解、simple 序列化 |
| `lib/font/cff.ts` | 715 | CFF1/CFF2 與 Type 2 Charstring 直譯器 |
| `lib/font/curves.ts` | 479 | 輪廓對齊、區段升階、聯合三次轉二次 |
| `lib/font/stem.ts` | 95 | 水平掃描線筆畫量測、等比字重曲線 |
| `lib/font/transform.ts` | 186 | 8 種保持點數的輪廓變形與法線增粗 |
| `lib/font/axes.ts` | 402 | 6 種註冊軸配方、家族軸建置、警告、驗證、instance 預設 |
| `lib/font/face.ts` | 136 | 單字型解析與量測（`SourceFace`） |
| `lib/font/family.ts` | 389 | 家族篩選、字重排列、字元匹配、變體剝除 |
| `lib/font/figures.ts` | 194 | `tnum`/`pnum` 分析與字元間距重建 |
| `lib/font/gsub.ts` | 442 | Type 7 Extension 無損擴充 `GSUB`、探索變體數字 |
| `lib/font/model.ts` | 204 | `VariationModel` 區域分割與增量 delta 求解 |
| `lib/font/gvar.ts` | 188 | `gvar` 序列化（shared tuples、RLE、phantom points） |
| `lib/font/fvar.ts` | 99 | `fvar` v1.0 與 `STAT` v1.2 建置 |
| `lib/font/name.ts` | 132 | `name` format 0 讀寫與 PostScript 名稱清理 |
| `lib/font/post.ts` | 93 | `post` format 1/2/3 名稱與 `italicAngle` |
| `lib/font/cmap.ts` | 119 | `cmap` format 0/4/6/12/13 解析 |
| `lib/font/stdnames.ts` | 13 | Mac 258 名稱、CFF 391 字串、StandardEncoding 常數表 |
| `lib/font/build.ts` | 700 | `designSpace`、`instantiate`、可變/靜態字型總裝 |
| `lib/font/zip.ts` | 135 | Stored ZIP 打包器 |
| `lib/store.ts` | 625 | 應用狀態、重新組裝保留邏輯、debounce 重建、`FontFace` 註冊 |
| `lib/build.worker.ts` | 51 | Web Worker 建置入口 |
| `lib/buildClient.ts` | 105 | Supersede 機制與獨立靜態匯出 Worker 管理 |
| `components/Editor.tsx` | 62 | 主視窗三欄骨架與頂部列 |
| `components/Dropzone.tsx` | 99 | 拖放上傳起始頁 |
| `components/AxisPanel.tsx` | 512 | 左欄：軸管理、StopChips、8 項變形編輯 |
| `components/InspectorPanel.tsx` | 428 | 右欄：Sources、Numbers、Instances、Export |
| `components/Preview.tsx` | 220 | 中欄：四模式預覽與底部滑桿列 |
| `components/Slider.tsx` | 399 | 卡片式全幅滑桿（磁吸、橡皮筋、長按編輯、避讓） |
| `components/ui.tsx` | 224 | 基礎元件（Button、Panel、TextInput、NumberField、Toggle、Note） |
| `components/LogoMark.tsx` | 8 | 品牌 SVG 圖示 |
| `app/globals.css` | 83 | 色彩變數、字型、細捲軸樣式 |
| `scripts/smoke.ts` | 103 | 無瀏覽器 CLI 建置測試腳本（供 `fontTools` 驗證） |
| `scripts/ziptest.ts` | 11 | Stored ZIP 來回測試腳本 |
| `docs/icon-font-system.md` | 409 | 踩坑紀錄與驗證方法總結 |
