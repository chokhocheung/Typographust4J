# Typographust4J

**繁體中文** | [English](README.en.md)

**Typographust4J** 是一款以純 Java（OpenJDK 27 + Swing）重寫的桌面版**可變字型（Variable Font）製作與編輯工具**。你可以匯入單一靜態字型（或同一字型家族的多個字重／斜體檔），為它合成或整合 `wght`、`wdth`、`slnt`、`ital`、`opsz`、`GRAD` 及自訂軸，即時預覽每個軸座標下的字形變化，最後匯出為標準 OpenType **可變字型 `.ttf`** 或展平的**靜態字型 `.zip` 壓縮包**。

> **致謝與來源**：本專案源自 [Guilherme Delarry](https://github.com/delarryguilherme-ctrl/Typographust/) 的開源專案 [**delarryguilherme-ctrl/Typographust**](https://github.com/delarryguilherme-ctrl/Typographust/)。核心功能設計、介面理念、變體模型與演算法概念皆致敬並移植自原作，特此向原作者致謝。

---

## 什麼是可變字型（Variable Font）？

**可變字型（OpenType Variable Font）** 是一種將多個字重、字寬、斜度或其他設計變化整合在**單一字型檔案**中的技術。

傳統靜態字型家族中，Thin、Light、Regular、Bold、Black、Italic 各自需要一個獨立的 `.ttf`／`.otf` 檔案；而可變字型透過在字型內記錄一組基準輪廓（`glyf`）以及沿著各設計軸（如 `wght` 字重、`wdth` 字寬、`slnt` 傾斜）的頂點偏移量（`gvar` deltas），讓作業系統、瀏覽器或設計軟體可以在軸線範圍內**連續無段地插值出任意字型樣式**，同時保有具名實例（Named Instances，例如 `Regular`、`SemiBold`、`Bold`）供一般選單直接使用。

---

## 功能總覽

### 與原作共同的核心功能
- **多格式字型匯入**：支援 `.ttf`、`.otf`（CFF / CFF2）、`.woff`、`.woff2`（可選 `org.brotli:dec`）、`.ttc`、`.otc` 字型集。
- **單字型合成與多字型家族母版**：
  - 單一靜態字型即可合成字重、字寬、斜度、光學尺寸與等級等軸線。
  - 可一次匯入同一家族的多個字重或斜體檔案，自動配對為 **drawn masters** 與 **corner masters**（例如 Bold Italic），並在缺少的區段自動回退為合成變形。
- **變體軸與每位置母版編輯**：
  - 內建 6 個 OpenType 註冊軸預設：`wght`（Weight）、`wdth`（Width）、`slnt`（Slant）、`ital`（Italic）、`opsz`（Optical Size）、`GRAD`（Grade）。
  - 支援新增符合 OpenType 規範的自訂 4 字元軸標籤。
  - 可在軸上任意位置新增／移除 stop（master），並微調 8 種輪廓變形參數與變形過度警示（Strain warning）。
- **等寬／比例數字產生（`tnum` / `pnum`）**：偵測數字與常見變體，自動產生 `.tf`／`.pf` 字形並以 `GSUB` Type 7 Extension 寫入對應 OpenType 特性。
- **Named Instances 管理**：自動依軸線建立標準具名實例，支援 `Capture` 目前座標、行內更名、快速跳轉與刪除。
- **四模式即時預覽**：
  - **Text**：大字預覽、自訂文字、字級／行高／字距與對齊。
  - **Waterfall**：多字級瀑布流檢視。
  - **Glyphs**：全字集網格檢視。
  - **Numbers**：切換 `tnum`／`pnum` 預覽數字排版差異。
- **雙向匯出**：
  - 匯出單一 OpenType **可變字型 `.ttf`**（含 `fvar`、`gvar`、`STAT`、`OS/2` 等表）。
  - 匯出將所有 Named Instances 展平為獨立靜態 `.ttf` 的 **`.zip` 壓縮包**。

### Typographust4J 新增／加強功能
- **自動化字型分類與字重校正（`Auto` / `Declared` / `Manual`）**：自動辨識拉丁、CJK 黑體、高對比明體／宋體與楷體／筆刷字型，並提供手動覆寫字重錨點與 **`Reset`** 還原。
- **`Manual weight` 雙模式覆寫**：
  - **`Bake glyf`（預設）**：保留字型宣稱的預設字重（`fvar.wght.def` 與 `OS/2.usWeightClass`），將手動調整的筆劃偏移直接烘焙進基礎 `glyf` 輪廓，讓任何程式（含不支援 VF 的應用程式）預設開啟時都能立刻看到加粗／減幼效果；同時維持精簡的 `100, 700, 900` stops，**不增加 master 數量**。
  - **`Re-anchor`**：保留原始基礎輪廓不變，僅移動 `wght.def` 與 `OS/2.usWeightClass`。
- **`Prune` 一鍵精簡母版**：移除多餘的中間合成 stops，大幅縮小 `gvar` 表格與輸出檔體積。
- **字型名稱與檔案名稱分離**：Header 的 `Family` 寫入 OpenType `name` 表，Export 區可獨立設定 `File name`（預設自來源檔名去除 weight／italic／VF 等字眼並加上 `-VF` 後綴，不含 `[wght,ital]`）；匯出靜態 `.zip` 時內部各檔亦以此名稱為前綴。
- **匯出完成通知**：`.ttf` 與 `.zip` 寫出完成或失敗後跳出對話方塊提示路徑與大小。

---

## 與原作 `Typographust` 的主要分別

| 面向 | 原作 `Typographust`（Web / TypeScript） | 本專案 `Typographust4J`（Desktop / Java） |
| --- | --- | --- |
| **執行環境與依賴** | 瀏覽器 Web 應用 | 原生桌面應用（OpenJDK 27 + Swing + Graphics2D，**零外部 UI 框架依賴**，無須 Gradle/Maven） |
| **大字型記憶體架構** | 整檔與全字集輪廓、母版 deltas 全數駐留記憶體；處理數萬字 CJK 字型容易 OOM | **Per-Glyph Streaming**（逐字型串流）+ 磁碟暫存 `TempStore` + `FileChannel.read` 按需讀取 + SoA `CompactGlyph`（~9 B/pt），實測可在 **`-Xmx32m`** 下穩定處理 **49,370 字**的 `mingliub.ttc` |
| **即時預覽機制** | 將整個輸出 `.ttf` Blob 載入瀏覽器 `@font-face` | **`VariableFontReader`** 直接從磁碟讀取 `preview.ttf` 與 `gvar`（含 **IUP 解碼**與 **512-entry LRU**），拖動滑桿僅計算畫面可見字元 |
| **CJK 字重判斷** | 固定單一 `REGULAR_STEM_RATIO = 0.082`，中文字型普遍誤判為 `100` | 純幾何自動分類 `GENERAL` / `CJK_SANS` / `CJK_HIGH_CONTRAST` / `CJK_BRUSH`，並分離量測 `anchorStem`、`transformStem`、`minStroke`、`latinStem` |
| **CJK Bold 與輪廓品質** | 全字型統一 `WEIGHT_RATIO = 1.17`、等向性偏移、`MAX_MITER = 2.0`，無內腔與細線保護 | 經 **`Noto Sans TC` / `Noto Serif TC`** 等 23 套真實字型校準之非對稱 `bold/light` 比率與 `yWeightRatio`（明體橫筆幾乎恆定 `0.08`）、`MAX_MITER = 1.45`、`ADVANCE_COMPENSATION = 0.55`、全形 CJK 固定字寬置中、內腔防填滿與細線防反轉保護、`on-curve` 精確直線求交 Offset、混合字型拉丁／CJK 分區筆畫縮放 |
| **手動字重覆寫** | 無 | 提供 `Auto` / `Declared` / `Manual` 切換與 **`Bake glyf`**／**`Re-anchor`** 雙模式覆寫 |
| **輸出檔案體積優化** | 預設 `wght` 建 8 個 stops；`gvar` 強制寫入所有點；保留舊點陣快取表 | 預設精簡為 **`100, 700, 900`** + `Prune` 按鈕；無損 **`gvar` IUP 稀疏點編碼**；自動移除 `EBDT`/`EBLC`/`EBSC`/`CBDT`/`CBLC`/`sbix` 等過時內嵌點陣快取表 |
| **靜態 `.zip` 匯出** | 所有靜態 `.ttf` 與整個 `.zip` 同時駐留記憶體 | **`StaticZipWriter`** 單實例串流展平寫入 `STORED` ZIP，獨立背景執行緒運作並以穩定副本隔離預覽重建 |
| **檔名規則與桌面體驗** | 單一 `familyName`，檔名含 `[wght,ital]`；固定版面寬度 | 分離 `Family` 與 `File name`（無 `[wght,ital]`）；可拖曳並記憶寬度的三欄 `JSplitPane`；工具列自動換行；雙向捲軸；`ExportCard` 常駐底部；自適應視窗大小與實色輸入框消除殘影 |

---

## 快速開始

### 環境需求
- **OpenJDK 27**（或相容之 JDK，需包含 `javac` 與 `jar`）
- *可選*：`org.brotli:dec` JAR（僅在需要解碼 `.woff2` 字型時置於 classpath）

### 建置可執行 JAR

**Windows（PowerShell）：**
```powershell
.\build-jar.ps1
```

**macOS / Linux：**
```bash
chmod +x build-jar.sh
./build-jar.sh
```

建置完成後會產生 `dist/Typographust4J.jar`。

### 執行
```bash
java -jar dist/Typographust4J.jar
```

若需要為極大型 CJK 字型預留更多快取空間，或測試低記憶體串流，也可自行指定 heap（例如 `-Xmx256m`）。

---

## 限制說明

- 合成字重屬於原地頂點偏移近似（雖已加入內腔防填滿、細線防反轉、精確直線求交與各向異性補償，仍無法完全取代字型設計師繪製的真實字重）。
- 合成斜體僅進行幾何切變（shear），不會產生真斜體字形結構（如單層 `a` 或連筆）。
- 不支援純點陣字型或純 SVG 字型。
- 若來源是 CFF2 可變字型，僅讀取其預設實例。
- WOFF2 需額外提供 `org.brotli:dec` JAR。

---

## 相關設計文件

- [SPEC_NEW.md](SPEC_NEW.md) — 現行實作完整技術規格書（含所有 `[★ 改良]` 標記）
- [SKELETON_PLAN_NEW.md](SKELETON_PLAN_NEW.md) — 現行架構與里程碑對照
- [LARGE_FONT_ARCHITECTURE.md](LARGE_FONT_ARCHITECTURE.md) — 超大 CJK 字型低記憶體串流架構
- [STEM_WEIGHT_DESIGN.md](STEM_WEIGHT_DESIGN.md) — 自動化 CJK／拉丁筆畫分類與字重校正
- [CJK_BOLD_TUNING_DESIGN.md](CJK_BOLD_TUNING_DESIGN.md) — CJK Bold (700) 光學調校設計
- [DEFORMATION_IMPROVEMENTS.md](DEFORMATION_IMPROVEMENTS.md) — 合成輪廓品質強化細節
- 原始參照文件：[SPEC.md](SPEC.md) · [SKELETON_PLAN.md](SKELETON_PLAN.md)
