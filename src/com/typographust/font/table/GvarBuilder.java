package com.typographust.font.table;

import com.typographust.font.io.BinaryWriter;
import com.typographust.font.io.TableSource;
import com.typographust.font.io.TempStore;
import com.typographust.font.outline.CompactGlyph;
import com.typographust.font.synthesis.CompiledModel;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Streaming OpenType {@code gvar} table builder with exact (lossless) IUP sparse-point optimization.
 * <p>
 * <b>CRITICAL:</b> Always references peaks via the table-level {@code sharedTuples} array instead of
 * embedding peaks per glyph ({@code EMBEDDED_PEAK_TUPLE 0x8000}), because HarfBuzz / Chrome silently
 * ignore intermediate regions on embedded peaks and fall back to linear interpolation.
 */
public final class GvarBuilder {
    public static final int INTERMEDIATE_REGION = 0x4000;
    public static final int PRIVATE_POINT_NUMBERS = 0x2000;
    private static final int DELTAS_ARE_ZERO = 0x80;
    private static final int DELTAS_ARE_WORDS = 0x40;

    private GvarBuilder() {}

    /** Reusable per-thread scratch state for zero-GC glyph encoding. */
    public static final class Scratch {
        final BinaryWriter[] tupleBodies;
        final BinaryWriter candidate;
        final int[] tupleIndices;
        int[] xs;
        int[] ys;
        boolean[] required;
        int[] refIndices;
        int[] sparsePts;
        int[] sparseDx;
        int[] sparseDy;

        public Scratch(int masterCount) {
            this.tupleBodies = new BinaryWriter[masterCount];
            for (int i = 0; i < masterCount; i++) {
                this.tupleBodies[i] = new BinaryWriter(256);
            }
            this.candidate = new BinaryWriter(256);
            this.tupleIndices = new int[masterCount];
            this.xs = new int[128];
            this.ys = new int[128];
            this.required = new boolean[128];
            this.refIndices = new int[128];
            this.sparsePts = new int[128];
            this.sparseDx = new int[128];
            this.sparseDy = new int[128];
        }

        void ensurePoints(int totalWithPhantoms) {
            if (xs.length >= totalWithPhantoms) return;
            int next = xs.length;
            while (next < totalWithPhantoms) next *= 2;
            xs = new int[next];
            ys = new int[next];
            required = new boolean[next];
            refIndices = new int[next];
            sparsePts = new int[next];
            sparseDx = new int[next];
            sparseDy = new int[next];
        }
    }

    /** Backwards-compatible overload without base outline (encodes dense point list). */
    public static void encodeGlyph(
            int pointCount,
            CompiledModel model,
            int[][] dx,
            int[][] dy,
            int[] dAdvance,
            Scratch scratch,
            BinaryWriter out) {
        encodeGlyph(null, pointCount, model, dx, dy, dAdvance, scratch, out);
    }

    /**
     * Encodes a single glyph's {@code glyphVariationData} into {@code out}.
     * When {@code baseGlyph} is provided, tries lossless OpenType IUP (Interpolation of Untouched
     * Points) sparse encoding per tuple and keeps whichever representation (dense vs sparse) is smaller.
     */
    public static void encodeGlyph(
            CompactGlyph baseGlyph,
            int pointCount,
            CompiledModel model,
            int[][] dx,
            int[][] dy,
            int[] dAdvance,
            Scratch scratch,
            BinaryWriter out) {
        out.reset();
        int total = pointCount + 4; // 4 phantom points: LSB, advance, TSB, vertical advance
        scratch.ensurePoints(total);
        int[] xs = scratch.xs;
        int[] ys = scratch.ys;

        int activeCount = 0;
        for (int m = 0; m < model.masterCount; m++) {
            int[] mdx = dx[m];
            int[] mdy = dy[m];
            int dAdv = dAdvance[m];

            boolean allZero = (dAdv == 0);
            for (int i = 0; i < pointCount; i++) {
                int x = mdx[i];
                int y = mdy[i];
                xs[i] = x;
                ys[i] = y;
                if (x != 0 || y != 0) allZero = false;
            }
            if (allZero) continue;

            // Phantom points: p0=LSB, p1=advance, p2=TSB, p3=bottom/vertical advance
            xs[pointCount] = 0;
            xs[pointCount + 1] = dAdv;
            xs[pointCount + 2] = 0;
            xs[pointCount + 3] = 0;
            ys[pointCount] = 0;
            ys[pointCount + 1] = 0;
            ys[pointCount + 2] = 0;
            ys[pointCount + 3] = 0;

            BinaryWriter dense = scratch.tupleBodies[activeCount];
            dense.reset();
            dense.u8(0); // packed point numbers: 0 = all points in the glyph (incl. phantoms)
            packDeltas(xs, total, dense);
            packDeltas(ys, total, dense);

            // Try lossless IUP sparse encoding and swap if strictly smaller
            if (baseGlyph != null && pointCount >= 3) {
                int sparseCount = computeIupRequiredPoints(baseGlyph, pointCount, xs, ys, dAdv, scratch);
                if (sparseCount > 0 && sparseCount < total) {
                    BinaryWriter sparse = scratch.candidate;
                    sparse.reset();
                    packPointNumbers(scratch.sparsePts, sparseCount, sparse);
                    packDeltas(scratch.sparseDx, sparseCount, sparse);
                    packDeltas(scratch.sparseDy, sparseCount, sparse);
                    if (sparse.length() < dense.length()) {
                        dense.reset();
                        dense.bytes(sparse.buffer(), 0, sparse.length());
                    }
                }
            }

            scratch.tupleIndices[activeCount] = m;
            activeCount++;
        }

        if (activeCount == 0) return;

        int axisCount = model.axisCount;
        int headerSize = 4;
        for (int k = 0; k < activeCount; k++) {
            int m = scratch.tupleIndices[k];
            headerSize += 4 + (model.intermediate[m] ? axisCount * 4 : 0);
        }

        out.u16(activeCount); // tupleVariationCount (low 12 bits; no shared point numbers)
        out.u16(headerSize);  // dataOffset relative to start of this glyph's record

        for (int k = 0; k < activeCount; k++) {
            int m = scratch.tupleIndices[k];
            boolean inter = model.intermediate[m];
            int dataLen = scratch.tupleBodies[k].length();
            out.u16(dataLen);
            // Reference sharedTuples by index — NEVER set EMBEDDED_PEAK_TUPLE (0x8000)!
            out.u16(m | PRIVATE_POINT_NUMBERS | (inter ? INTERMEDIATE_REGION : 0));
            if (inter) {
                for (int a = 0; a < axisCount; a++) out.f2dot14(model.starts[m][a]);
                for (int a = 0; a < axisCount; a++) out.f2dot14(model.ends[m][a]);
            }
        }
        for (int k = 0; k < activeCount; k++) {
            BinaryWriter body = scratch.tupleBodies[k];
            out.bytes(body.buffer(), 0, body.length());
        }
        out.pad(2);
    }

    /**
     * Exact (zero-tolerance) IUP point pruning per contour:
     * marks a point as removable when OpenType IUP from its nearest preceding/following kept
     * points reproduces both {@code dx} and {@code dy} identically after rounding.
     * Phantom points are only emitted when non-zero (matching {@code gvar} implicit zero rule).
     */
    private static int computeIupRequiredPoints(
            CompactGlyph base, int pointCount, int[] dx, int[] dy, int dAdv, Scratch scratch) {
        boolean[] req = scratch.required;
        for (int i = 0; i < pointCount + 4; i++) req[i] = true;

        int start = 0;
        for (int c = 0; c < base.contourCount; c++) {
            int end = base.endPts[c];
            int len = end - start + 1;
            if (len >= 3) {
                pruneContour(base, start, len, dx, dy, req, scratch.refIndices);
            }
            start = end + 1;
        }

        // Phantom points: emit ONLY the advance phantom when non-zero (others are always 0)
        req[pointCount] = false;
        req[pointCount + 1] = (dAdv != 0);
        req[pointCount + 2] = false;
        req[pointCount + 3] = false;

        int outCount = 0;
        int total = pointCount + 4;
        for (int i = 0; i < total; i++) {
            if (!req[i]) continue;
            scratch.sparsePts[outCount] = i;
            scratch.sparseDx[outCount] = dx[i];
            scratch.sparseDy[outCount] = dy[i];
            outCount++;
        }
        return outCount;
    }

    private static void pruneContour(
            CompactGlyph base, int start, int len, int[] dx, int[] dy, boolean[] req, int[] refs) {
        // Quick win: if entire contour has a single uniform shift, only 1 reference point is needed!
        int d0x = dx[start];
        int d0y = dy[start];
        boolean allSame = true;
        for (int i = 1; i < len; i++) {
            if (dx[start + i] != d0x || dy[start + i] != d0y) {
                allSame = false;
                break;
            }
        }
        if (allSame) {
            if (d0x == 0 && d0y == 0) {
                for (int i = 0; i < len; i++) req[start + i] = false;
            } else {
                for (int i = 1; i < len; i++) req[start + i] = false;
            }
            return;
        }

        // Greedy exact IUP removal: drop point k if it stays exact under interpolation between its
        // nearest kept neighbors (and does not break any previously dropped neighbor in its span).
        int keptCount = len;
        for (int i = 0; i < len && keptCount > 2; i++) {
            int p = start + i;
            int prevOffset = -1;
            int nextOffset = -1;
            for (int step = 1; step < len; step++) {
                int cand = (i - step + len) % len;
                if (req[start + cand]) {
                    prevOffset = cand;
                    break;
                }
            }
            for (int step = 1; step < len; step++) {
                int cand = (i + step) % len;
                if (req[start + cand]) {
                    nextOffset = cand;
                    break;
                }
            }
            if (prevOffset < 0 || nextOffset < 0 || prevOffset == nextOffset) continue;

            req[p] = false;
            if (!verifySpanExact(base, start, len, prevOffset, nextOffset, dx, dy)) {
                req[p] = true; // revert: dropping this point changed at least one rounded coordinate
            } else {
                keptCount--;
            }
        }
    }

    /** Verifies every untouched point strictly between {@code prevOff} and {@code nextOff} is exact. */
    private static boolean verifySpanExact(
            CompactGlyph base, int start, int len, int prevOff, int nextOff, int[] dx, int[] dy) {
        int i1 = start + prevOff;
        int i2 = start + nextOff;
        int x1 = Math.round(base.xs[i1]);
        int y1 = Math.round(base.ys[i1]);
        int x2 = Math.round(base.xs[i2]);
        int y2 = Math.round(base.ys[i2]);
        int dx1 = dx[i1], dy1 = dy[i1];
        int dx2 = dx[i2], dy2 = dy[i2];

        int idx = (prevOff + 1) % len;
        while (idx != nextOff) {
            int p = start + idx;
            int bx = Math.round(base.xs[p]);
            int by = Math.round(base.ys[p]);
            int ix = (int) Math.round(iupInterp(bx, x1, x2, dx1, dx2));
            int iy = (int) Math.round(iupInterp(by, y1, y2, dy1, dy2));
            if (ix != dx[p] || iy != dy[p]) return false;
            idx = (idx + 1) % len;
        }
        return true;
    }

    /** Standard OpenType IUP linear interpolation formula along one coordinate axis. */
    public static double iupInterp(int c, int p1, int p2, double d1, double d2) {
        if (p1 == p2) return (d1 == d2) ? d1 : 0.0;
        int lo = Math.min(p1, p2);
        int hi = Math.max(p1, p2);
        if (c <= lo) return (p1 < p2) ? d1 : d2;
        if (c >= hi) return (p1 > p2) ? d1 : d2;
        return d1 + (double) (c - p1) * (d2 - d1) / (p2 - p1);
    }

    /** Encodes sorted glyph point indices using the OpenType packed point numbers format. */
    public static void packPointNumbers(int[] points, int count, BinaryWriter out) {
        if (count == 0) {
            out.u8(0);
            return;
        }
        if (count < 128) {
            out.u8(count);
        } else {
            out.u8(0x80 | ((count >>> 8) & 0x7F));
            out.u8(count & 0xFF);
        }

        int i = 0;
        int prev = 0;
        while (i < count) {
            int firstDelta = points[i] - prev;
            if (firstDelta > 255) {
                int run = 0;
                int p = prev;
                while (i + run < count && run < 128 && (points[i + run] - p) > 255) {
                    p = points[i + run];
                    run++;
                }
                out.u8(0x80 | (run - 1));
                for (int k = 0; k < run; k++) {
                    int delta = points[i + k] - prev;
                    out.u16(delta);
                    prev = points[i + k];
                }
                i += run;
            } else {
                int run = 0;
                int p = prev;
                while (i + run < count && run < 128 && (points[i + run] - p) <= 255) {
                    p = points[i + run];
                    run++;
                }
                out.u8(run - 1);
                for (int k = 0; k < run; k++) {
                    int delta = points[i + k] - prev;
                    out.u8(delta);
                    prev = points[i + k];
                }
                i += run;
            }
        }
    }

    /** Packs integer deltas with gvar RLE (max 64 per run). */
    public static void packDeltas(int[] deltas, int length, BinaryWriter out) {
        int i = 0;
        while (i < length) {
            if (deltas[i] == 0) {
                int run = 0;
                while (i + run < length && deltas[i + run] == 0 && run < 64) run++;
                out.u8(DELTAS_ARE_ZERO | (run - 1));
                i += run;
                continue;
            }
            if (needsWord(deltas[i])) {
                int run = 0;
                while (i + run < length && deltas[i + run] != 0 && needsWord(deltas[i + run]) && run < 64) run++;
                out.u8(DELTAS_ARE_WORDS | (run - 1));
                for (int k = 0; k < run; k++) out.i16(deltas[i + k]);
                i += run;
                continue;
            }
            int run = 0;
            while (i + run < length && deltas[i + run] != 0 && !needsWord(deltas[i + run]) && run < 64) run++;
            out.u8(run - 1);
            for (int k = 0; k < run; k++) out.i8(deltas[i + k]);
            i += run;
        }
    }

    private static boolean needsWord(int v) {
        return v < -128 || v > 127;
    }

    /**
     * Streams the finished {@code gvar} table to {@code outGvarFile} by writing the header,
     * 32-bit long offset array, shared tuples array, and transferring {@code tuplesFile} verbatim.
     */
    public static TableSource assembleTable(
            int glyphCount,
            CompiledModel model,
            Path tuplesFile,
            long[] gvarOffsets,
            Path outGvarFile,
            TempStore tempStore) throws IOException {
        int axisCount = model.axisCount;
        int sharedTupleCount = model.masterCount;
        long sharedTuplesOffset = 20L + (glyphCount + 1L) * 4L;
        long dataArrayOffset = sharedTuplesOffset + (long) sharedTupleCount * axisCount * 2L;

        BinaryWriter header = new BinaryWriter((int) dataArrayOffset);
        header.u16(1); // majorVersion
        header.u16(0); // minorVersion
        header.u16(axisCount);
        header.u16(sharedTupleCount);
        header.u32(sharedTuplesOffset);
        header.u16(glyphCount);
        header.u16(1); // flags: long (32-bit) offsets
        header.u32(dataArrayOffset);

        for (int i = 0; i <= glyphCount; i++) {
            header.u32(gvarOffsets[i]);
        }
        for (int m = 0; m < sharedTupleCount; m++) {
            for (int a = 0; a < axisCount; a++) {
                header.f2dot14(model.peaks[m][a]);
            }
        }

        long totalLen;
        try (FileChannel in = FileChannel.open(tuplesFile, StandardOpenOption.READ);
             FileChannel out = FileChannel.open(
                     outGvarFile,
                     StandardOpenOption.CREATE,
                     StandardOpenOption.TRUNCATE_EXISTING,
                     StandardOpenOption.WRITE)) {
            writeAll(out, ByteBuffer.wrap(header.buffer(), 0, header.length()));
            long dataLen = in.size();
            long pos = 0;
            while (pos < dataLen) {
                long sent = in.transferTo(pos, dataLen - pos, out);
                if (sent <= 0) throw new IOException("Zero-byte transfer assembling gvar table.");
                pos += sent;
            }
            totalLen = header.length() + dataLen;
            int pad = (int) ((4 - (totalLen & 3)) & 3);
            if (pad > 0) {
                writeAll(out, ByteBuffer.allocate(pad));
                totalLen += pad;
            }
        }

        FileChannel readCh = tempStore.openRead(outGvarFile);
        return new TableSource.FileSlice(readCh, 0, totalLen);
    }

    private static void writeAll(FileChannel out, ByteBuffer buf) throws IOException {
        while (buf.hasRemaining()) out.write(buf);
    }
}
