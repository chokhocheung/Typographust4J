# 巨大字型（CJK）串流與低記憶體架構設計書

> 本文件針對原版 Typographust「全檔讀入記憶體、全字集展開駐留」導致處理數萬字 CJK 字型必定 OOM 的問題，制定從底層 I/O 到即時預覽的**常數級 Heap（$O(1)$）串流處理方案**，作為 [SPEC.md](SPEC.md) 與 [SKELETON_PLAN.md](SKELETON_PLAN.md) 的架構升級基準。

---

## 1. 問題診斷：原版記憶體爆炸分析

以一個典型的中文字型家族估算：**65,000 glyphs**、平均 **100 points / glyph**（約 **650 萬個點**）、4 個已上傳字重／斜體（Regular, Bold, Light, Italic）+ 8 個 synthetic stops（共約 **10–12 個 masters**）：

| 熱點 | 原版做法 | 單份／峰值 Java Heap 估算 | 問題根源 |
| --- | --- | --- | --- |
| **H1. 全檔與全表駐留** | `Map<String, byte[]>` 存整張表與解壓後全串流 | **300–800 MB** | 每個 TTC/WOFF2/OTF 都完整載入；未修改的大表與舊輪廓表也一直保留。 |
| **H2. `Point` 物件圖** | `Glyph` 內存 `Point[]`，每個 `record Point(double, double, boolean)` 在 64-bit JVM 佔 32B + 陣列指標 4–8B ≈ **36–48 B/pt** | **235–310 MB / face**<br>4 faces ≈ **1.0–1.2 GB** | `parseGlyphs` 另外還留一份分解快取 `cache` + 深拷貝結果陣列（**瞬間雙倍**）。 |
| **H3. `FamilyAssembler` 同時展開所有母版** | `baseGlyphs[]` + 所有 `aligned[k][]` + `CffParser` 全量 `CubicOutline` | **1.5–2.5 GB** | 所有字重同時被完全解壓在 RAM 才進入下一階段。 |
| **H4. `designSpace` 多份全字集拷貝** | `drawn` + `synthetic`（每個 stop 都 `basis.map(applyDeformation)`）+ `Master.dx/dy` 全量 `int[]`（6.5M × 2 × 4B = **52 MB / master**） | **3–6+ GB**（必定 OOM） | 同時存活 10+ 份全字集輪廓 + 數百 MB 的 flat delta 陣列。 |
| **H5. `buildGvar` 全量緩衝** | `perGlyph: byte[][]` 全部累積後再寫進倍增成長的 `BinaryWriter` | **300–900 MB** | 編碼結果與最終連續緩衝區同時存在，陣列擴容再多 2× 峰值。 |
| **H6. `buildSfnt` 與 `buildStaticFonts`** | 整個輸出 `.ttf` 與所有 `List<StaticFont>` 同時放 `byte[]` | **500 MB–2+ GB** | 匯出 18 個靜態 CJK `.ttf` 壓縮包時直接在記憶體累加全部檔案。 |
| **H7. Swing 預覽快取 `DesignSpace`** | （原版骨架假設把 `base` + `masters` 常駐 RAM） | **600 MB–1.5 GB** | 預覽畫面上明明只有 20–150 個字元，卻扛著 65,000 字的完整資料。 |

**結論**：問題不是「調大 `-Xmx`」能解決的，而是**資料流架構不應該把整個字型展開在記憶體中**。

---

## 2. 核心突破：Per-Glyph Streaming 管線

檢視原版演算法後，可以確認除極少數**全域純量與數字子集**外，整條字型處理管線**每個字元 `gid` 彼此完全獨立**：

| 跨字元資料 | 實際記憶體大小（65k 字） | 處理方式 |
| --- | --- | --- |
| `unitsPerEm`, `numGlyphs`, `ascender/descender`, `stem` | 數 bytes | 輕量預掃描（`StemMeasurer` 本來就只抽樣 ≤ 500 字） |
| `loca` / CFF `CharStrings` offset 表 | `65k × 4B` = **256 KB / face** | 常駐 `int[]`（或 `long[]`），按需 seek 磁碟讀取單字元 |
| `cmap` 映射表 & `matchGlyphs` 結果 `int[]` | 約 **1–3 MB** + **256 KB / face** | 常駐基本型別陣列／Map（`glyphMap`） |
| `VariationModel` 區域與權重 (`CompiledModel`) | **< 10 KB** | **只依賴 master 座標！全字型預計算一次即可共用** |
| `FigurePlanner`（`0–9` 及其 `GSUB` 變體） | 僅 **10–30 個字元**（< 100 KB） | 單獨預處理，主迴圈結束後附加寫出這 ~10–30 個新字元 |
| Composite glyph / `seac` 元件依賴 | 極少數元件 | 按需遞迴讀取 + 小型 **LRU Cache**（例如 256 個字元） |
| `loca`、`gvar` offsets、`hmtx`、`head` bbox、`hhea`/`maxp` 統計 | `65k × 4B` = **256 KB / 表** | 順序串流寫入暫存檔，迴圈中即時累計純量極值 |

因此整條管線可徹底重構為 **Disk-Backed Per-Glyph Streaming**：

```mermaid
flowchart LR
    subgraph DiskIn["磁碟輸入（唯讀 FileChannel）"]
        F1["Default 字型檔<br/>(TTF/OTF/WOFF1/WOFF2暫存)"]
        F2["Drawn Master 檔案群"]
    end

    subgraph Mem["有界記憶體工作區 (O(1))"]
        IDX["輕量索引<br/>(loca/CharString offsets,<br/>cmap, glyphMap, CompiledModel)"]
        LOOP["單字元迴圈 (gid = 0..N-1)<br/>1. 讀取單字元 CompactGlyph<br/>2. 對齊/升階/聯合二次化<br/>3. 單字元 drawn→corner→synthetic<br/>4. 單字元 VariationModel 求解<br/>5. RLE 打包 & 丟棄暫存"]
    end

    subgraph DiskTmp["Session 暫存目錄（串流寫入）"]
        T1["glyf.bin"]
        T2["hmtx.bin"]
        T3["gvar_tuples.bin"]
    end

    subgraph Out["最終輸出 / 即時預覽"]
        VF["Streaming SfntAssembler<br/>(transferTo + 64KB checksum)"]
        PV["PreviewCanvas<br/>(直接讀 VF 暫存檔 + LRU 512 字元)"]
        ZIP["StaticZipExporter<br/>(一次展平一個 instance 串流進 ZIP)"]
    end

    DiskIn --> IDX
    DiskIn --> LOOP
    IDX --> LOOP
    LOOP --> DiskTmp
    DiskTmp --> VF
    VF --> PV
    DiskTmp --> ZIP
```

**核心效果**：無論字型有 500 字還是 **65,535 字**，處理管線的 Heap 記憶體維持在 **$O(1)$ 常數級**（實務上 **50–120 MB** 即可穩定處理多字重 CJK 可變字型）。

---

## 3. 七大核心改造設計

### 3.1 `TableSource` 與暫存檔管理（取代 `Map<String, byte[]>`）

- 定義 **`TableSource`** 取代原本的 `byte[]`：
  ```java
  public sealed interface TableSource permits TableSource.FileSlice, TableSource.MemoryBytes {
      long length();
      void readInto(long relativeOffset, ByteBuffer dst) throws IOException;
      void transferTo(long relativeOffset, long count, WritableByteChannel out) throws IOException;
      byte[] readAllIfSmall(int maxBytes) throws IOException; // 僅給 head/hhea/maxp/fvar/STAT 等小表
  }
  ```
- **統一使用 `FileChannel.read(ByteBuffer, long position)` 而非 `MappedByteBuffer`**：
  - 本專案目標環境為 **Windows**。`MappedByteBuffer` 在 Windows 上會被 GC 延遲釋放導致**無法刪除或覆蓋暫存檔**。
  - `FileChannel.read(dst, pos)` 原生執行緒安全、不鎖檔、支援 >2 GB 檔案，且 OS page cache 本身會自動快取熱點區塊。
- **容器解包串流化**：
  - **TTF / TTC / OTF / OTC**：直接建立指向原始檔案的 `FileSlice(path, tableOffset, length)`，**零複製、零解壓記憶體**。
  - **WOFF 1**：以 `InflaterInputStream`（`64 KB` 緩衝）將各表解壓至 session 暫存檔，回傳 `FileSlice`。
  - **WOFF 2**：以 `BrotliInputStream`（`64 KB` 緩衝）**串流解壓**單一壓縮串流至暫存檔；重建 transformed `glyf`/`loca`/`hmtx` 時逐字元從解壓暫存檔讀取並串流寫出 `glyf.bin`/`loca.bin`/`hmtx.bin`，全程不配置整表 `byte[]`。
- **Session 暫存目錄**：啟動時建立 `Files.createTempDirectory("typographust4j-")`，由 `TempStore` 統一追蹤並在 `reset()`、`close()` 與 JVM shutdown hook 自動清理。

### 3.2 `CompactGlyph` 與 `GlyphScratch`（消除 `Point` 物件爆量）

捨棄 `record Point(double x, double y, boolean on)` 物件陣列，改採 **Structure-of-Arrays（SoA）** 原始型別陣列：

```java
public final class CompactGlyph {
    public int[] endPts;      // 輪廓終點索引（長度 = contourCount）
    public float[] xs;        // 4 B/pt（或運算用 double[]，儲存用 float[]）
    public float[] ys;        // 4 B/pt
    public byte[] onCurve;    // 1 B/pt（0=off, 1=on）
    public int contourCount;
    public int pointCount;
    public int advance;
    public int lsb;
}
```

- **記憶體對比**：
  - `Point[]`：`~36–48 bytes/point` + 大量 GC 物件。
  - `CompactGlyph`：`~9 bytes/point` + 每字元僅固定 4 個陣列，縮小 **4–5 倍**。
- **單執行緒重用緩衝（`GlyphScratch`）**：在 `gid` 迴圈內重用 `CompactGlyph` 與 RLE `ByteArrayOutputStream` / `int[]` delta 緩衝（遇到特大字元才擴容），**處理 65,000 字幾乎零 GC 停頓**。
- **數值精度說明**：字型座標通常在 `[-32768, 32767]` 且最終四捨五入為整數，`float`（24-bit 尾數 ≈ 1,677 萬精度）用來存放座標非常綽綽有餘；進行法線增粗、切變與 De Casteljau 計算時仍使用 `double` 區域變數以維持最高精度。

### 3.3 按需單字元輪廓讀取器（`GlyphReader` 介面）

```java
public interface GlyphReader extends AutoCloseable {
    int numGlyphs();
    boolean isCubic();
    int advance(int gid);
    int lsb(int gid);
    /** 將指定 gid（含 composite / seac 遞迴分解）寫入 target，重複利用陣列避免配置。 */
    void readGlyph(int gid, CompactGlyph target) throws IOException;
}
```

- **`GlyfGlyphReader`（TrueType）**：
  - 初始化只讀 `loca` 進 `int[]`/`long[]` 與 `hmtx` 進 `int[] advances` + `short[] lsbs`（65k 字合計僅 **~640 KB**）。
  - 呼叫 `readGlyph(gid)` 時透過 `FileChannel.read` 只讀 `loca[gid] .. loca[gid+1]` 的數十到數百 bytes。
  - Composite 遞迴分解搭配小型 **LRU Cache（例如 256 個常用部首／元件）**，大幅減少 CJK 複合字元重複讀盤。
- **`CffGlyphReader`（CFF / CFF2）**：
  - 初始化只掃描 `CharStrings INDEX` 的 offset 表（`long[]` / `int[]`，約 **256–512 KB**）、`Global/Local Subrs` offsets、`FDSelect` 與 `charset`（CFF1 名稱若過大亦可選擇僅於 `matchGlyphs` 時讀取）。
  - 呼叫 `readGlyph(gid)` 時只讀取並直譯該字元的 charstring bytes；`seac` 依賴同樣走小型 LRU Cache。
  - **不再一次把 65,000 個 `CubicOutline` 全部解開並 cache**。

### 3.4 Streaming `FamilyAssembler` 與 `FigurePlanner`

- **`SourceFace`** 不再持有 `Glyph[] glyphs`！改為持有 `GlyphReader`（輕量索引）與純量中繼資料（`stem`, `measuredWeight`, `declaredWeight`, `italic`, `cmap`, `names`）。
- **`placeWeights`**：只需 `stem` 與 `declaredWeight`（`StemMeasurer` 本來就只抽樣 ≤ 500 個字元）。
- **`matchGlyphs`**：`cmap`（約 1–3 MB）與 `int[] glyphMap`（65k 字僅 **256 KB / face**）。
- **對齊與聯合二次化改為逐字元執行**：在 `build` 的 `gid` 迴圈中，當下同時讀取 `default` 與各 `drawn` face 的 `gid`（或對應 `maps[k][gid]`），當場呼叫 `CurveAligner.assembleGlyph(...)` 得到這個字元的 `base` 與對齊後 `drawn` 輪廓！
- **統計 `drawnCount` 與 `GlyphHint`**：不再預先建立 65k 個 `GlyphHint` 物件；只有在**無法對齊**且需要 fallback 時，於當下單字元直接計算該字元的真實 `advance` 與 `inkCenter` 並立刻套用 `fitToHint`！
- **`FigurePlanner` 隔離處理**：
  - 只需分析 `0–9` 及 `GSUB` single-subst 變體（共約 10–30 個字元），佔總記憶體不到 100 KB。
  - 主迴圈 `gid = 0 .. numGlyphs-1` 結束時，將這 ~10–30 個數字來源字元的對齊／母版資料暫留（< 200 KB），迴圈尾端再依序產生並串流寫出對應的 `.tf` / `.pf` 新字元。
  - 若 `tabularDigits != null`，只在主迴圈遇到那 10 個 `digit gid` 時執行 `equalizeDigits` 置中偏移（用預先算好的 ~10 個數字寬度表）。

### 3.5 預計算拓樸的單字元 `VariationModel`（`CompiledModel`）

把原版 `model.ts` 拆成兩半：

1. **`CompiledModel.compile(double[][] locations)`**（全字型**只算一次**，耗時 < 1 ms，記憶體 < 10 KB）：
   - 執行 `locationKey` 排序、`computeSupports` 區域盒縮減、與每個母版的 `weights[i]` 權重表。
   - 提前決定 `sharedTuples`（peaks）與每個母版的 `needsIntermediate`、`start`/`end` 旗標。
2. **`CompiledModel.solveGlyph(int gid, CompactGlyph base, CompactGlyph[] masterGlyphs, int[][] outDx, int[][] outDy, int[] outDAdvance)`**：
   - 在 `gid` 迴圈內，只處理**當前單一字元**（幾十到幾百個點）：
     1. 計算 `drawn` 與 `corner` masters 的單字元輪廓（缺字元時用 `fallbackDeformation` + `fitToHint` 或 `onAxis` 單字元預測值）。
     2. 求解 `drawn` 子模型 → 對每個 `synthetic` stop，於 `anchor`（`clamp(v, extent.lo, extent.hi)`）只 `instantiate` 這一個字元 → 套用 `stop.deformation`！
     3. 求解完整 `CompiledModel`（**與原版數學結果 bit-for-bit 相同**）。
     4. 立即呼叫 `GvarBuilder.encodeGlyph(...)` 將這個字元的 RLE tuples 寫入 `gvar_tuples.bin`，紀錄 `gvarOffsets[gid]`！
     5. 立即呼叫 `GlyfCodec.writeGlyph(...)` 將 `base` 寫入 `glyf.bin`，紀錄 `locaOffsets[gid]`！
     6. 順手寫入 `hmtx.bin`，並更新 `hhea` / `maxp` / `head` bbox 純量統計！

> **注意**：不再需要全域的 `Master.dx[6,500,000]` 陣列！若 `static` 匯出需要展平，見 3.6 節：直接讀取剛剛建好的 `glyf.bin` + `gvar_tuples.bin`（或重走同一個單字元串流）！

### 3.6 Streaming `SfntBuilder`、`GsubEditor` 與 `StaticZipWriter`

- **`SfntBuilder.writeTo(Map<String, TableSource> tables, Path output)`**：
  - 使用 **`64 KB` 緩衝區**逐表 `transferTo` 至輸出 `FileChannel`，邊複製邊累計該表 checksum，寫完所有表後回填表目錄。
  - 最後零化 `headOffset + 8`，再以 **`64 KB` 緩衝區**掃描一遍輸出檔計算全檔 checksum，回填 `(0xB1B0AFBA - sum) >>> 0`。
  - **全檔 300 MB 的 `.ttf` 寫出過程，JVM Heap 只佔用 64 KB！**
- **`GsubEditor`**：
  - 只用 `FileChannel` 隨機讀取原本的 `ScriptList` / `FeatureList` / `LookupList` 標頭，把新的 Header + Extension(Type 7) 索引寫入暫存檔前方，再以 `transferTo` 直接把**未修改的原始 `GSUB` 位元組串流接在尾端**（原 `GsubEditor` 前置索引超過 64 KB 仍會按規範拋錯回退並記錄 warning）。
- **`StaticZipWriter`**：
  - 改採**一次只展平一個 instance** 的串流迴圈：
    1. 針對該 instance 座標，逐字元從 `preview.ttf` 的 `glyf` + `gvar` 累加 deltas，直接串流寫入暫存 `static_glyf.bin` / `static_hmtx.bin`。
    2. 透過 `SfntBuilder.writeTo(...)` 組裝成單一暫存 `instance.ttf`。
    3. 寫入 `ZipOutputStream`（預設建議改用 `DEFLATED` 或計算單檔 CRC32 後用 `STORED`），隨即刪除/覆寫該暫存 `instance.ttf`。
  - **即使匯出 18 個 100 MB 的 CJK 靜態 `.ttf`，Heap 峰值依然 < 20 MB！**

### 3.7 Disk-Backed Live Preview（`VariableFontReader` + LRU Cache）

這是解決 H7 與實現 60fps 預覽的關鍵：

- 每次背景建置完成時，輸出的是位於暫存目錄的真正可變字型 **`preview_<ticket>.ttf`**。
- `PreviewCanvas` **不持有全字集 `DesignSpace`**，而是透過輕量唯讀的 **`VariableFontReader(Path previewTtf)`**：
  - 只載入 `head`、`hhea`、`maxp`、`cmap`、`fvar`、`loca`（256 KB）、`gvar` offsets（256 KB）與 `sharedTuples`（幾 KB）。
  - 內建一個 **LRU Cache（上限 512 個字元）**，快取已解碼的 `(CompactGlyph base, GvarGlyphTuples tuples)`。
- **拖動底部軸滑桿時**：
  - 只對畫面上**當前可見的 20–150 個字元**呼叫 `lruCache.get(gid)`，在記憶體套用 `gvar` shared-tuple scalars 並轉 `Path2D.Double` 重繪！
  - 單幀計算量 < 0.5 ms → **65,000 字中文字型照樣 60fps 順滑拖曳**！
- **額外好處（Dogfooding）**：預覽畫面讀寫的就是實際匯出的 `glyf` + `gvar` 二進位資料，等於每次操作都在實測我們自己的編碼器與 shared tuples 邏輯！
- 舊的 `preview_<old>.ttf` 在 UI 切換完新 `VariableFontReader` 並關閉舊 `FileChannel` 後立即刪除，不累積磁碟垃圾。

---

## 4. 巨大中文字型專屬邊界檢查與防呆

| 限制項目 | OpenType 規範上限 | 本專案防護措施 |
| --- | --- | --- |
| **`numGlyphs`** | `65,535`（`uint16`） | 若來源已有 65,530+ 字，新增 `.tf`/`.pf` 會超過 65,535 → 自動跳過數字生成並顯示 warning（絕不溢位損壞字型）。 |
| **`loca` 偏移** | Short 僅 128 KB / Long **4 GB** | 一律強制 `indexToLocFormat = 1`（32-bit unsigned long offsets）。 |
| **`gvar` 偏移** | Short 僅 128 KB / Long **4 GB** | 一律強制 `flags = 1`（32-bit unsigned long offsets），寫入與讀取皆用 `Integer.toUnsignedLong`。 |
| **`gvar` tuple 數量** | `4,095`（`0x0FFF`） | `CompiledModel.compile` 預先檢查，超過立即報錯。 |
| **`glyf` 單字元點數** | `65,535` | `maxp.maxPoints` 統計時檢查是否超過 65,535。 |
| **`GSUB` 16-bit 前置偏移** | `65,535` bytes | 若前置索引超過 64 KB，記錄 warning 並保留原 `GSUB` 不中斷匯出。 |
| **CJK `head` bbox** | `int16`（`-32768..32767`） | `clampI16` 保護；於串流迴圈中同步更新 `xMin/yMin/xMax/yMax`。 |
| **暫存磁碟空間** | 視字型大小（約 1–3× 輸出大小） | 啟動時可檢查 `FileStore.getUsableSpace()`，不足時於 UI 友善警告；關閉／重置自動清理暫存目錄。 |
| **預覽 `Text` / `Glyphs` 虛擬化** | 避免一次排版上萬字 | `Glyphs` 模式僅渲染捲動視窗 `clipBounds` 內的可見格子；`Text` 模式正常只顯示使用者輸入的樣本文字。 |

---

## 5. 選用進階最佳化：有界記憶體分塊平行處理

因為每個 `gid` 完全獨立，若單執行緒建置 65,000 字 × 10 masters 耗時較長（例如 10–30 秒），後續可輕易加上**有界分塊平行化**：
- 將 `0 .. numGlyphs - 1` 切成 `chunkSize = 256` 個區間。
- 由固定大小執行緒池（`Runtime.getRuntime().availableProcessors()`）平行計算每個 chunk，每個執行緒只持有一組 `GlyphScratch`（並各自寫入記憶體中的 chunk `byte[]` — 256 個字元的壓縮 `glyf`/`gvar` 通常僅數百 KB！）。
- 主協調執行緒**依 chunk 順序**寫入 `glyf.bin` / `gvar_tuples.bin` / `hmtx.bin`，限制 in-flight chunks 數 ≤ `threads * 2`。
- 總記憶體仍嚴格有界（`~10–30 MB`），但 CJK 建置速度可提升 **4–8×**！

*(註：建議先完成單執行緒 streaming 版並通過 `fontTools` 驗證，再視實測速度決定是否開啟平行 chunk。)*

---

## 6. 改造前後記憶體預算對照（65,000 字 CJK，4 drawn + 8 synthetic）

| 指標 | 原版全記憶體架構 | 串流 + SoA + Disk-Backed 架構 |
| --- | --- | --- |
| 輸入檔案讀取 | 400–800 MB Heap | **~1–2 MB Heap**（`FileSlice` + offsets） |
| 輪廓解析與對齊 | 1.5–2.5 GB Heap | **< 2 MB Heap**（單字元 `CompactGlyph` + 256 LRU） |
| `VariationModel` & `designSpace` | 3.0–6.0+ GB Heap | **< 2 MB Heap**（`CompiledModel` + 單字元求解） |
| `glyf` / `gvar` / `sfnt` 寫出 | 500 MB–1.5 GB Heap | **< 1 MB Heap**（`64 KB` 串流緩衝） |
| 18 個 Static `.ttf` `.zip` 匯出 | 1.0–2.5 GB Heap | **< 1 MB Heap**（單一 instance 串流壓縮） |
| 即時預覽（拖動軸滑桿） | 600 MB–1.5 GB Heap | **~3–8 MB Heap**（`VariableFontReader` + 512 LRU） |
| **總峰值 JVM Heap** | **~5–10+ GB（必然 OOM）** | **~30–100 MB（常數級 $O(1)$）** |
| **磁碟暫存空間** | 0 MB | 約 **150–600 MB**（session 結束自動刪除） |

---

## 7. 開發里程碑整合建議

**不要先寫「全記憶體版」再重構！** 應該從 M1 第一行程式碼就直接建立串流基礎介面：

1. **M1**：直接實作 `TempStore`、`TableSource`、`FileChannel` 版 `SfntBuilder`（64 KB checksum + `transferTo`）、`CompactGlyph` / `GlyphScratch`、`GlyfGlyphReader`（含 256 LRU composite cache）。
2. **M2**：直接實作 `CompiledModel`、`GvarBuilder.encodeGlyph` 串流寫出暫存檔，與 `FontBuilder.buildVariableFont` 單字元迴圈（先支援單母版）。
3. **M3**：直接實作 `VariableFontReader`（讀剛產生的 `preview.ttf` + 512 LRU Cache），讓 Swing `PreviewCanvas` 從第一天起就能以極低記憶體即時預覽超大 CJK 字型。
4. **M4–M6**：完整三欄 UI → `CffGlyphReader` / `Woff2Decoder` 串流版 + 多字型家族對齊 → `GsubEditor` 串流版 + `StaticZipWriter` 單實例串流匯出。
