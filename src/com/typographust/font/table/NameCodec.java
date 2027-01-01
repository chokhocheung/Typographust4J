package com.typographust.font.table;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.BinaryWriter;
import com.typographust.font.io.TableSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Parses and writes OpenType {@code name} tables (format 0).
 */
public final class NameCodec {
    private NameCodec() {}

    public record NameRecord(int platformID, int encodingID, int languageID, int nameID, String value) {}

    public static List<NameRecord> parse(TableSource table) throws IOException {
        if (table == null || table.length() < 6) return List.of();
        byte[] data = table.readAll(4 * 1024 * 1024);
        BinaryReader r = new BinaryReader(data);
        r.u16(); // format
        int count = r.u16();
        int stringOffset = r.u16();

        List<NameRecord> records = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (r.remaining() < 12) break;
            int platformID = r.u16();
            int encodingID = r.u16();
            int languageID = r.u16();
            int nameID = r.u16();
            int length = r.u16();
            int offset = r.u16();
            int start = stringOffset + offset;
            if (start < 0 || start + length > data.length) continue;

            boolean isUtf16 = platformID == 3 || platformID == 0;
            String value = isUtf16
                    ? new String(data, start, length, StandardCharsets.UTF_16BE)
                    : new String(data, start, length, StandardCharsets.ISO_8859_1);
            records.add(new NameRecord(platformID, encodingID, languageID, nameID, value));
        }
        return records;
    }

    /** Picks the most usable string for {@code nameID}, preferring Windows English (3/1/0x0409). */
    public static String getName(List<NameRecord> records, int nameID) {
        for (NameRecord rec : records) {
            if (rec.nameID() == nameID && rec.platformID() == 3 && rec.encodingID() == 1 && rec.languageID() == 0x0409) {
                return rec.value();
            }
        }
        for (NameRecord rec : records) {
            if (rec.nameID() == nameID) return rec.value();
        }
        return null;
    }

    /** Builds a format-0 {@code name} table with Windows UTF-16BE (and Mac Roman when ASCII-only) records. */
    public static byte[] build(Map<Integer, String> entries) {
        record Encoded(int platformID, int encodingID, int languageID, int nameID, byte[] bytes) {}
        List<Encoded> records = new ArrayList<>(entries.size() * 2);

        List<Integer> ids = new ArrayList<>(entries.keySet());
        ids.sort(Integer::compareTo);

        for (int nameID : ids) {
            String value = entries.get(nameID);
            if (isAsciiOnly(value)) {
                records.add(new Encoded(1, 0, 0, nameID, value.getBytes(StandardCharsets.ISO_8859_1)));
            }
            records.add(new Encoded(3, 1, 0x0409, nameID, value.getBytes(StandardCharsets.UTF_16BE)));
        }

        // OpenType requires records sorted by platform, encoding, language, then nameID
        records.sort(Comparator.comparingInt(Encoded::platformID)
                .thenComparingInt(Encoded::encodingID)
                .thenComparingInt(Encoded::languageID)
                .thenComparingInt(Encoded::nameID));

        BinaryWriter storage = new BinaryWriter(1024);
        int[] offsets = new int[records.size()];
        for (int i = 0; i < records.size(); i++) {
            offsets[i] = storage.length();
            storage.bytes(records.get(i).bytes());
        }

        int stringOffset = 6 + records.size() * 12;
        BinaryWriter w = new BinaryWriter(stringOffset + storage.length() + 4);
        w.u16(0); // format
        w.u16(records.size());
        w.u16(stringOffset);
        for (int i = 0; i < records.size(); i++) {
            Encoded rec = records.get(i);
            w.u16(rec.platformID());
            w.u16(rec.encodingID());
            w.u16(rec.languageID());
            w.u16(rec.nameID());
            w.u16(rec.bytes().length);
            w.u16(offsets[i]);
        }
        w.bytes(storage.buffer(), 0, storage.length());
        w.pad(4);
        return w.toBytes();
    }

    /** Strips characters illegal in a PostScript name and caps length at 63 chars. */
    public static String postScriptSafe(String s) {
        StringBuilder sb = new StringBuilder(Math.min(63, s.length()));
        for (int i = 0; i < s.length() && sb.length() < 63; i++) {
            char c = s.charAt(i);
            if (c < 0x21 || c > 0x7E) continue;
            if ("[]{}()<>/%".indexOf(c) >= 0) continue;
            sb.append(c);
        }
        return sb.isEmpty() ? "Font" : sb.toString();
    }

    private static boolean isAsciiOnly(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c > 0x7E) return false;
        }
        return true;
    }
}
