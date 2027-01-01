package com.typographust.font.table;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.TableSource;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the font's Unicode mapping (code point → glyph id) from the highest-priority
 * usable subtable only, avoiding loading unused subtables into memory.
 */
public final class CmapParser {
    private CmapParser() {}

    private record EncodingRecord(int platform, int encoding, long offset, int rank) {}

    public static Map<Integer, Integer> parse(TableSource cmap) throws IOException {
        Map<Integer, Integer> out = new HashMap<>();
        if (cmap == null || cmap.length() < 4) return out;

        long tableLen = cmap.length();
        byte[] hdr4 = cmap.readSlice(0, 4);
        int count = new BinaryReader(hdr4).seek(2).u16();
        if (4L + count * 8L > tableLen) return out;

        byte[] recBytes = cmap.readSlice(4, count * 8);
        BinaryReader r = new BinaryReader(recBytes);

        List<EncodingRecord> usable = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int p = r.u16();
            int e = r.u16();
            long off = r.u32();
            int rank = rank(p, e);
            if (rank < 9 && off + 2 <= tableLen) {
                usable.add(new EncodingRecord(p, e, off, rank));
            }
        }
        usable.sort(Comparator.comparingInt(EncodingRecord::rank));

        for (EncodingRecord rec : usable) {
            try {
                readSubtable(cmap, tableLen, rec.offset(), out);
            } catch (Exception ignored) {
                out.clear();
                continue;
            }
            if (!out.isEmpty()) {
                // Symbol fonts map glyphs into U+F0xx; mirror them at ASCII positions too.
                if (rec.platform() == 3 && rec.encoding() == 0) {
                    List<Map.Entry<Integer, Integer>> snapshot = new ArrayList<>(out.entrySet());
                    for (Map.Entry<Integer, Integer> entry : snapshot) {
                        int cp = entry.getKey();
                        if (cp >= 0xF020 && cp <= 0xF0FF) {
                            out.putIfAbsent(cp - 0xF000, entry.getValue());
                        }
                    }
                }
                return out;
            }
        }
        return out;
    }

    private static int rank(int p, int e) {
        if ((p == 3 && e == 10) || (p == 0 && (e == 4 || e == 6))) return 0;
        if ((p == 3 && e == 1) || (p == 0 && e <= 3)) return 1;
        if (p == 3 && e == 0) return 2;
        if (p == 1 && e == 0) return 3;
        return 9;
    }

    private static void readSubtable(TableSource cmap, long tableLen, long offset, Map<Integer, Integer> out)
            throws IOException {
        byte[] head = cmap.readSlice(offset, (int) Math.min(16, tableLen - offset));
        BinaryReader hr = new BinaryReader(head);
        int format = hr.u16();

        long subLen;
        if (format == 12 || format == 13) {
            if (head.length < 16) return;
            hr.u16(); // reserved
            subLen = hr.u32();
        } else if (format == 4 || format == 6 || format == 0) {
            if (head.length < 6) return;
            subLen = hr.u16();
        } else {
            return;
        }
        if (subLen <= 0 || offset + subLen > tableLen || subLen > Integer.MAX_VALUE) {
            return;
        }

        byte[] data = cmap.readSlice(offset, (int) subLen);
        BinaryReader r = new BinaryReader(data);
        r.u16(); // format

        if (format == 4) {
            r.u16(); // length
            r.u16(); // language
            int segCount = r.u16() / 2;
            r.skip(6); // searchRange, entrySelector, rangeShift
            int[] ends = new int[segCount];
            for (int i = 0; i < segCount; i++) ends[i] = r.u16();
            r.u16(); // reservedPad
            int[] starts = new int[segCount];
            for (int i = 0; i < segCount; i++) starts[i] = r.u16();
            int[] deltas = new int[segCount];
            for (int i = 0; i < segCount; i++) deltas[i] = r.i16();
            int rangeOffsetsAt = r.pos();
            int[] rangeOffsets = new int[segCount];
            for (int i = 0; i < segCount; i++) rangeOffsets[i] = r.u16();

            for (int s = 0; s < segCount; s++) {
                int start = starts[s];
                int end = ends[s];
                int delta = deltas[s];
                int rangeOff = rangeOffsets[s];
                for (int c = start; c <= end && c != 0xFFFF; c++) {
                    int gid;
                    if (rangeOff == 0) {
                        gid = (c + delta) & 0xFFFF;
                    } else {
                        int at = rangeOffsetsAt + s * 2 + rangeOff + (c - start) * 2;
                        if (at + 2 > data.length) continue;
                        gid = ((data[at] & 0xFF) << 8) | (data[at + 1] & 0xFF);
                        if (gid != 0) gid = (gid + delta) & 0xFFFF;
                    }
                    if (gid != 0) out.put(c, gid);
                }
            }
        } else if (format == 12 || format == 13) {
            r.u16(); // reserved
            r.u32(); // length
            r.u32(); // language
            long groups = r.u32();
            for (long g = 0; g < groups; g++) {
                long start = r.u32();
                long end = r.u32();
                long first = r.u32();
                if (end < start || end - start > 0x10FFFFL) continue;
                for (long c = start; c <= end; c++) {
                    int gid = (int) (format == 12 ? first + (c - start) : first);
                    if (gid != 0) out.put((int) c, gid);
                }
            }
        } else if (format == 6) {
            r.u16(); // length
            r.u16(); // language
            int first = r.u16();
            int entries = r.u16();
            for (int i = 0; i < entries; i++) {
                int gid = r.u16();
                if (gid != 0) out.put(first + i, gid);
            }
        } else if (format == 0) {
            r.u16(); // length
            r.u16(); // language
            for (int c = 0; c < 256; c++) {
                int gid = r.u8();
                if (gid != 0) out.put(c, gid);
            }
        }
    }
}
