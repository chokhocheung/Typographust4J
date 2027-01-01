# 自動化筆畫量測與字重校正改良方案

> 針對原版 `StemMeasurer` 僅採用單一拉丁常數 `REGULAR_STEM_RATIO = 0.082`，導致幾乎所有中文黑體、明體／宋體、楷體的預設字重都被誤判為 `100` 並觸發 `MISMATCH` 的問題，本文件提出基於實測數據的**零使用者介入自動化方案**。
>
> （目前僅制定設計方案，尚未修改既有 Java 程式碼。）

---

## 1. 實測數據：16 套真實字型分析

在本機 `C:\Windows\Fonts\` 以 M1/M2 的 `GlyfGlyphReader` 實測拉丁與中文字型，同時比較：
- `glob`：原版全域水平掃描（每字取最窄筆畫中位數）
- `latStr`：拉丁直幹子集 `HIEFLTNMnmhlbpqd1` 水平掃描
- `cjkH`：漢字（`U+4E00..9FFF`、`U+20000..2A6DF`）水平掃描（量測豎筆粗細）
- `cjkV`：漢字垂直掃描（量測橫筆粗細）
- `cjkAllRun`：漢字水平掃描改取「**全部筆畫寬度中位數**」（抗楷體起收筆鋒干擾）
- `cjk%`：`cmap` 中漢字佔比

| 字型 | `upem` | `decl` | `glob/upem` | `latStr/upem` | `cjkH/upem` | `cjkV/upem` | `cjkAllRun/upem` | `cjkH/cjkV` | `cjk%` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `arial.ttf` | 2048 | 400 | `0.0879` | `0.0879` | — | — | — | — | 0% |
| `arialbd.ttf` | 2048 | 700 | `0.1372` | `0.1391` | — | — | — | — | 0% |
| `calibril.ttf` | 2048 | 300 | `0.0586` | `0.0596` | — | — | — | — | 0% |
| `calibri.ttf` | 2048 | 400 | `0.0811` | `0.0840` | — | — | — | — | 0% |
| `calibrib.ttf` | 2048 | 700 | `0.1226` | `0.1289` | — | — | — | — | 0% |
| `consola.ttf` | 2048 | 400 | `0.0860` | `0.0879` | — | — | — | — | 0% |
| `consolab.ttf` | 2048 | 700 | `0.1201` | `0.1221` | — | — | — | — | 0% |
| `seguisb.ttf` | 2048 | 600 | `0.1133` | `0.1162` | — | — | — | — | 0% |
| **`msjhl.ttc`** | 2048 | **290** | `0.0396` | `0.0532` | **`0.0396`** | `0.0365` | `0.0400` | 1.08 | 70% |
| **`msjh.ttc`** | 2048 | **400** | `0.0498` | **`0.0830`** | **`0.0498`** | `0.0475` | `0.0518` | 1.05 | 71% |
| **`msjhbd.ttc`** | 2048 | **700** | `0.0830` | `0.1172` | **`0.0820`** | `0.0752` | `0.0852` | 1.09 | 71% |
| **`mingliu.ttc`** | 1024 | **400** | `0.0425` | `0.0537` | **`0.0420`** | `0.0264` | `0.0469` | **1.59** | 72% |
| **`mingliub.ttc`** | 1024 | **400** | `0.0400` | `0.0537` | **`0.0391`** | `0.0264` | `0.0469` | **1.48** | 90% |
| **`simsun.ttc`** | 256 | **400** | `0.0430` | `0.0547` | **`0.0410`** | `0.0234` | `0.0508` | **1.75** | 73% |
| **`simsunb.ttf`** | 256 | **400** | `0.0447` | `0.0547` | **`0.0434`** | `0.0273` | `0.0508` | **1.59** | 71% |
| **`kaiu.ttf`** | 1024 | **400** | `0.0316` | `0.0703` | `0.0297` | `0.0255` | **`0.0476`** | 1.16 | 94% |

---

## 2. 根本原因拆解

1. **R1 — 單一全球基準比例 (`0.082`)**：拉丁 Regular 主幹約佔 `upem` 的 `0.082`；但中文漢字因筆畫密度高，黑體 Regular 僅約 **`0.050`**、明體／宋體豎筆約 **`0.042`**。套用同一把尺必然把正常 400 的中文字型全判為 100。
2. **R2 — 等比曲線其實是對的**：驗證 `msjh` 家族三種字重：
   - `msjhl` (`290`)：`102 × 1.17^((290-400)/100) = 85.8u`（實測 **`81.0u`**，差 5.6%）
   - `msjh` (`400`)：實測 **`102.0u`**
   - `msjhbd` (`700`)：`102 × 1.17^((700-400)/100) = 163.4u`（實測 **`170.0u`**，差 3.9%）
   **錯誤不在 `WEIGHT_RATIO = 1.17`，而在參考比例基準與量測策略。**
3. **R3 — 「字重錨定」與「合成變形筆畫」必須分離**：
   - 若直接只看拉丁直幹（如 `msjh.ttc` 的 `170u`）算出 `400`，卻把 `170u` 拿去算 `stemAt()` 偏移量，往 `Thin 100` 推時 `offset = (106 - 170)/2 = -32u`，會把佔 71% 的漢字（`102u`）**削成 `38u` 近乎斷裂**！
4. **R4 — 純幾何即可識別黑體 vs 明體／宋體 vs 楷體**：
   - 黑體（`msjh*`）：`cjkH / cjkV ≈ 1.05–1.09`
   - 明體／宋體（`mingliu*`, `simsun*`）：**`cjkH / cjkV ≈ 1.48–1.75`**（橫筆極細）
   - 楷體（`kaiu`）：**`cjkAllRun / cjkH = 1.60`**（因起收筆鋒細尖，`narrowest` 抓到筆鋒，`cjkAllRun` 才是真實筆身）

---

## 3. 自動化改良方案（無需使用者介入）

將原本單一的 `double measure(...)` 升級為 **`StemProfile measureProfile(GlyphReader, Map<Integer,Integer> cmap, int upem)`**，採四步純幾何自動化流程：

### 步驟 1：文字系統分類（Script Profiling）
從 `cmap` 統計漢字比例 `cjkRatio = cjkCount / cmap.size()`（漢字範圍 `U+4E00..9FFF`、`U+3400..4DBF`、`U+20000..2A6DF`、`U+2A700..2CEAF`）：
- **無 `cmap` 或 `cjkRatio < 0.25`**：走 `LATIN_OR_GENERAL` 路徑（若 `latStr` 有 ≥ 5 個字元則用 `latStr`，否則回退全域掃描 `glob`）。
- **`cjkRatio >= 0.25`**：走 `CJK` 路徑，僅抽樣最多 300 個漢字（耗時 `< 5 ms`）分別量測：
  - `cjkH`（水平掃描，每字最窄段中位數）
  - `cjkV`（垂直掃描，每字最窄段中位數）
  - `cjkAllRun`（水平掃描，**全部**線段寬度中位數）
  - （選用）`latStr`（若字型同時含拉丁直幹，供步驟 4 使用）

### 步驟 2：純幾何風格分類與對應參考比例

```text
if cjkRatio < 0.25:
    kind = GENERAL
    anchorStem = (latStr 可用 ? latStr : glob)
    transformStem = anchorStem
    minStroke = anchorStem
    regularRatio = 0.082

else if (cjkH / cjkV) >= 1.35:
    kind = CJK_HIGH_CONTRAST   // 明體／宋體（橫細豎粗）
    anchorStem = cjkH
    transformStem = cjkH
    minStroke = min(cjkH, cjkV) // 保護極細橫筆！
    regularRatio = 0.042

else if (cjkAllRun / cjkH) >= 1.35:
    kind = CJK_BRUSH           // 楷體／手寫（筆鋒尖細導致 narrowest 偏小）
    anchorStem = cjkAllRun
    transformStem = cjkAllRun
    minStroke = Math.min(cjkH, cjkV)
    regularRatio = 0.048

else:
    kind = CJK_SANS            // 黑體／圓體（橫豎接近等粗）
    anchorStem = cjkH
    transformStem = cjkH
    minStroke = Math.min(cjkH, cjkV)
    regularRatio = 0.050
```

> **基準常數說明**：上述 `0.050` / `0.042` / `0.048` 係依本機 Windows 16 套實測字型校準之初值；後續可加入思源黑體／宋體（Noto Sans/Serif CJK）、PingFang、Hiragino 等進一步驗證與微調。

### 步驟 3：雙軌分離（`anchorWeight` vs `transformStem` vs `minStroke`）

1. **`measuredWeight`** 由 `anchorStem` 與對應的 `regularRatio` 計算：
   $$\text{measuredWeight} = \text{clamp}_{[100,900]}\!\left(\text{round}_{25}\!\left(400 + \frac{100 \cdot \ln(\text{anchorStem} / (\text{regularRatio} \cdot \text{upem}))}{\ln(1.17)}\right)\right)$$
2. **誤標判定（避免無謂 MISMATCH）**：
   - 沿用 `|measuredWeight - declaredWeight| > 100` 閾值（實測 16 套字型全部 **≤ 100**，零誤判！）。
   - 若為 `CJK_HIGH_CONTRAST` 或 `CJK_BRUSH`（筆畫結構變化大）且差異在 `≤ 125` 內，維持信任 `declaredWeight` 更穩健。
3. **變形強度與保護**：
   - `AxisModels.makeAxis` 改用 **`transformStem`** 計算 `stemAt()` 偏移量（確保 `msjh.ttc` 往 Thin/Bold 推時不會因拉丁 `170u` 削斷漢字）。
   - `masterStrain` 的**減細警告**改檢查 **`minStroke`**：當 `2 * (weight + grade) < -0.6 * minStroke` 時立即警示「細橫筆／筆鋒可能消失」（特別保護 `mingliub` `27u` 與 `simsun` `6u/256`！）。

### 步驟 4：（選用進階）多語系分區合成偏移

在混合字型（如 `msjh.ttc`：`latStr = 170u`、`cjkH = 102u`）中，若採單一 `transformStem = cjkH`，漢字表現最佳，但拉丁字元變粗／變細幅度會略小於純拉丁字型。後續可視需求在 `FontBuilder` 提供進階開關：
- 依 `cmap` 建立 `boolean[] isCjkGlyph`（65k 字僅 **64 KB**！）。
- 對拉丁／數字 `gid` 套用 `latStr` 比例計算的 `weightOffset`；對漢字 `gid` 套用 `cjkH` 比例計算的 `weightOffset`（不增加任何點數、`gvar` 結構完全不變）。
- **建議預設關閉**（先維持簡單且一致的全域 `transformStem`），確認實測視覺需求後再開放。

---

## 4. 改良前後預測對照（全部 16 套實測字型）

| 字型 | 判定類型 | `decl` | 改良前推論 | **改良後推論** | 誤差 | 觸發 `MISMATCH`? |
| --- | --- | ---: | ---: | ---: | ---: | --- |
| `arial.ttf` | `GENERAL` | 400 | 450 | **450** | +50 | 否 |
| `arialbd.ttf` | `GENERAL` | 700 | 725 | **725** | +25 | 否 |
| `calibril.ttf` | `GENERAL` | 300 | 200 | **200** | -100 | 否 |
| `calibri.ttf` | `GENERAL` | 400 | 400 | **425** | +25 | 否 |
| `calibrib.ttf` | `GENERAL` | 700 | 650 | **700** | **0** | 否 |
| `consola.ttf` | `GENERAL` | 400 | 425 | **450** | +50 | 否 |
| `consolab.ttf` | `GENERAL` | 700 | 650 | **650** | -50 | 否 |
| `seguisb.ttf` | `GENERAL` | 600 | 600 | **625** | +25 | 否 |
| `msjhl.ttc` | `CJK_SANS` | 290 | ~~100~~ | **250** | -40 | **否（已修正）** |
| `msjh.ttc` | `CJK_SANS` | 400 | ~~100~~ | **400** | **0** | **否（已修正）** |
| `msjhbd.ttc` | `CJK_SANS` | 700 | ~~400~~ | **725** | +25 | **否（已修正）** |
| `mingliu.ttc` | `CJK_HIGH_CONTRAST` | 400 | ~~100~~ | **400** | **0** | **否（已修正）** |
| `mingliub.ttc` | `CJK_HIGH_CONTRAST` | 400 | ~~100~~ | **350** | -50 | **否（已修正）** |
| `simsun.ttc` | `CJK_HIGH_CONTRAST` | 400 | ~~100~~ | **375** | -25 | **否（已修正）** |
| `simsunb.ttf` | `CJK_HIGH_CONTRAST` | 400 | ~~100~~ | **425** | +25 | **否（已修正）** |
| `kaiu.ttf` | `CJK_BRUSH` | 400 | ~~100~~ | **400** | **0** | **否（已修正）** |

**16 / 16 套真實字型全部零誤判**，且 `msjh`、`mingliu`、`kaiu`、`calibrib` 皆精準命中宣告字重！

---

## 5. 與手動覆寫 UI 的協作（M4）

自動化校正完成後，UI 的 `SourceCard`（M4）仍保留輕量的覆寫能力作為最後防線：
- 預設狀態顯示：`Auto (CJK_SANS · stem 102u / min 97u)`（或 `GENERAL` / `CJK_HIGH_CONTRAST` / `CJK_BRUSH`）。
- 進階選項允許切換：`Auto` / `Declared` / `Manual`（手動輸入 100–900 預設字重，立即重算 `wght` stops）。
- 若遇真正的誤標字型（例如某套拉丁 Bold 誤標 `usWeightClass=400`），`Auto` 依然會抓出真實字重並提醒使用者。

---

## 6. 程式碼影響範圍（實作時只需修改 3 個檔）

1. **`StemMeasurer.java`**：新增 `StemKind` enum、`StemProfile` record 與 `measureProfile(GlyphReader, cmap, upem)`（保留原 `measure` 作為無 `cmap` 回退）。
2. **`AxisModels.java`**：`FontShape` 加入可選的 `minStroke`（`masterStrain` 減細警告改用 `minStroke` 檢查）。
3. **`SourceFace.java` / `FamilyAssembler.java`**：改呼叫 `StemMeasurer.measureProfile(...)` 並將 `StemKind` 與 `minStroke` 傳遞給 `SourceFont`。
