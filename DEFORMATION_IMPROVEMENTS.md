# 合成輪廓變形改良設計細節（Deformation Improvements）

> 本文件記錄 `Typographust4J` 在原版 `lib/font/transform.ts`（單一等向性頂點法線偏移）基礎上所實作的三項合成輪廓品質改良。所有改良皆嚴格遵守 OpenType `gvar` 的核心約束：**不增減、不重排任何輪廓數與點索引**。
>
> 相關文件：[SPEC.md](SPEC.md) · [LARGE_FONT_ARCHITECTURE.md](LARGE_FONT_ARCHITECTURE.md) · [STEM_WEIGHT_DESIGN.md](STEM_WEIGHT_DESIGN.md) · [CJK_BOLD_TUNING_DESIGN.md](CJK_BOLD_TUNING_DESIGN.md)

---

## 1. 背景與核心限制

原版 `embolden` 演算法對字元內每一個點施加相同強度、沿平均頂點法線方向的位移，在實務上容易出現三類瑕疵：
1. **極端增粗時內腔填滿／反轉**：`e`、`o`、`口`、`目`、`國` 等小內洞被過度內縮，造成兩側邊界對穿、字腔閉合甚至翻轉破圖。
2. **極端減細時細線反轉／斷裂**：外輪廓內縮量超過自身寬高一半，導致細筆或筆鋒翻轉成負面積。
3. **銳角圓化與轉折失真**：單純平均法線對直線角點近似誤差大，銳角處容易圓化或產生過長 miter 尖刺。
4. **中英混排字重失衡**：在混合字型（例如 `msjh.ttc`：漢字豎幹 `102.9u`、內嵌拉丁直幹 `170.0u`）中，若共用單一 `transformStem = 102.9u`，拉丁字元的變粗／變細幅度會明顯弱於漢字。

---

## 2. 改良一：內腔（Counter）防填滿與細線防反轉夾緊

**實作位置**：[Deformation.java](src/com/typographust/font/synthesis/Deformation.java)（`emboldenInto`）

### 設計規則
1. **自動判定內腔／外輪廓**：
   - 先計算整顆字元所有輪廓的有號鞋帶面積總和 `totalArea`。
   - 依總面積正負決定該字型的外輪廓方向 `outerSign`（TrueType CW 為 `-1`，PostScript CCW 為 `+1`）與法線符號 `winding`。
   - 若單一輪廓的有號面積 `cArea * outerSign < 0`，即判定為**內腔（counter）**。
2. **按輪廓自身邊界盒獨立夾緊**：
   - 量測該輪廓的 `(cw, ch)`（寬度與高度）。
   - 常數設定：
     - `MAX_COUNTER_FILL = 0.72`（單邊上限 `0.36 × cw / ch`，至少保留 **28%** 內腔空間）
     - `MAX_THIN_RATIO = 0.72`（單邊上限 `0.36 × cw / ch`，避免外輪廓內縮超過一半而反轉）
   - 方向分流：
     - **增粗（`amount > 0`）且為內腔**：`amtX = min(amtX, cw * 0.36)`、`amtY = min(amtY, ch * 0.36)`
     - **減細（`amount < 0`）且為外輪廓**：`amtX = max(amtX, -cw * 0.36)`、`amtY = max(amtY, -ch * 0.36)`
   - 若夾緊後 `amtX == 0 && amtY == 0`，直接原樣保留該輪廓座標。

### 驗證結果
- **極端增粗測試**（`200×200` 外框 + `40×40` 內洞，施加 `+50u`／邊）：
  - 外框正常放大至 `300.0 × 300.0`
  - 內洞安全保留 **`11.2 × 11.2`**（未填滿、未反轉）
- **極端減細測試**（`200×200` 外框，施加 `-120u`／邊）：
  - 外框安全夾緊至 **`56.0 × 56.0`**（未反轉）

---

## 3. 改良二：精確直線求交 Offset 與曲線控制點平滑

**實作位置**：[Deformation.java](src/com/typographust/font/synthesis/Deformation.java)（`emboldenInto`）

### 設計規則
搭配既有之各向異性比例 `yWeightRatio`（`GENERAL = 1.0`、`CJK_SANS = 0.85`、`CJK_HIGH_CONTRAST = 0.45`、`CJK_BRUSH = 0.70`）與收緊後的 `MAX_MITER = 1.45`：

1. **`on-curve` 角點 — 精確相鄰邊求交（Line-Line Offset Intersection）**：
   - 分別計算前邊與後邊的單位方向向量 `(ux1, uy1)`、`(ux2, uy2)` 與單位外法線 `(inNx, inNy)`、`(outNx, outNy)`。
   - 將前邊沿 `(inNx * amtX, inNy * amtY)` 平移至 `p1`，後邊沿 `(outNx * amtX, outNy * amtY)` 平移至 `p2`。
   - 當外積 `|denom| = |ux1 * uy2 - uy1 * ux2| > 1e-4`（非共線）時，求兩條偏移直線的交點參數：
     ```text
     rx = p2x - p1x,  ry = p2y - p1y
     t  = (rx * uy2 - ry * ux2) / denom
     offX = (p1x + t * ux1) - cx
     offY = (p1y + t * uy1) - cy
     ```
   - 安全檢查：若位移長度 `hypot(offX, offY) <= hypot(|amtX| * MAX_MITER, |amtY| * MAX_MITER)` 且數值有限，採用此精確交點，讓直角與斜角維持銳利不圓化。
2. **`off-curve` 貝茲控制點與極端銳角／共線點 — 平滑法線回退**：
   - 取前後法線平均後單位化，再乘上 `miter = min(MAX_MITER, 1 / max(0.35, sqrt((1 + dot) / 2)))`，分別套用 `amtX` 與 `amtY`。
   - 保留曲線順暢度，同時避免銳角鉤折出現 `2×` 尖刺。

### 驗證結果
- **各向異性直角求交**（`amtX = 20, amtY = 10`, `weightShift = 20`）：
  - `(0, 0) → (0.0, -10.0)`
  - `(100, 200) → (140.0, 210.0)`
  - 精確保持直角，零圓化誤差。

---

## 4. 改良三：混合字型拉丁／CJK 分區筆畫縮放

**實作位置**：
- [StemMeasurer.java](src/com/typographust/font/synthesis/StemMeasurer.java)（`StemProfile.latinStem`）
- [Deformation.java](src/com/typographust/font/synthesis/Deformation.java)（`withScaledStroke`）
- [FontBuilder.java](src/com/typographust/font/FontBuilder.java)（per-glyph `latinSynDefs` 分派）

### 設計規則
1. **量測內嵌拉丁主幹（`StemProfile.latinStem`）**：
   - 在 CJK 路徑（`cjkRatio >= 0.25`）中，若字型同時含 `>= 5` 個拉丁直幹樣本字（`HIEFLTNMnmhlbpqd1`），額外量測 `latinStem`（否則回退等於 `anchorStem`）。
2. **觸發門檻與倍率**：
   - 僅當 `kind != GENERAL` 且 `latinStem > transformStem * 1.15` 時啟用。
   - 計算倍率並設安全上限：`latinStrokeScale = min(2.0, latinStem / transformStem)`。
3. **極低記憶體字元分類**：
   - 建立 `boolean[origNumGlyphs]` 的 `isLatinGlyph` 陣列（65k 字僅佔 **64 KB**）。
   - 將 `cmap` 中位於 `U+0020..U+024F`（基本拉丁、標點、數字與拉丁擴充）的 `gid` 標記為 `true`。
4. **預計算並套用**：
   - 為每個 synthetic stop 預先產生一組 `latinSynDefs[s] = d.withScaledStroke(latinStrokeScale).withYWeightRatio(1.0)`（拉丁使用等向性 `yWeightRatio = 1.0`，避免受 CJK 明體／黑體壓縮影響）。
   - 在逐字元串流迴圈內依 `isLatinGlyph[gid]` 直接選用對應 `Deformation`，**零額外點數、零額外記憶體、`gvar` 格式完全不變**。

### 驗證結果（`msjh.ttc`）
- 自動偵測：`kind = CJK_SANS`、`cjkStem = 102.9u`、`latinStem = 170.0u`（倍率 **`1.65×`**）。
- `wght = 700` 下：
  - 拉丁 `'H'` 前進寬度：`1562 → 1622`（**`+60`**）
  - 漢字 `'中'` 前進寬度：`2048 → 2084`（**`+36`**）
- 輸出 `22.68 MB` 並通過 AWT `Font.createFont` 載入驗證。

---

## 5. 已知限制（受限於 `gvar` 規格）

下列問題無法單純透過「原地移動既有頂點」解決，仍需在產品說明中誠實標示：
- **布林聯集（Boolean Union）去除重疊輪廓**：會增減與重排頂點，無法編碼進 `gvar` delta（若未來需要，僅能作為「靜態 `.ttf` 匯出」的後處理選項）。
- **結構級光學設計**：如墨水陷阱（ink traps）、繁體筆畫簡化、或單層 `a`／草寫連筆重繪，仍需設計師繪製的真實字重／斜體母版（可透過本程式的多字型家族 `Drawn Masters` 功能匯入）。

---

## 6. 程式碼異動清單

| 檔案 | 變更內容 |
| --- | --- |
| `src/com/typographust/font/synthesis/Deformation.java` | 內腔／減細防反轉 clamping、`on-curve` 精確直線求交、`off-curve` 平滑回退、`withScaledStroke(double)` |
| `src/com/typographust/font/synthesis/StemMeasurer.java` | `StemProfile` 新增 `latinStem` 並在 CJK 路徑量測內嵌拉丁直幹 |
| `src/com/typographust/font/FontBuilder.java` | 依 `isLatinGlyph` 與 `latinSynDefs` 對混合 CJK 字型內的拉丁字元套用獨立筆畫縮放 |
