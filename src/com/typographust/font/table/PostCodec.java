package com.typographust.font.table;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.BinaryWriter;
import com.typographust.font.io.TableSource;
import com.typographust.font.outline.StandardNames;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads and writes glyph names in {@code post} format 1/2/3 and {@code post.italicAngle}.
 */
public final class PostCodec {
    private static final Map<String, Integer> MAC_INDEX = buildMacIndex();

    private PostCodec() {}

    private static Map<String, Integer> buildMacIndex() {
        Map<String, Integer> map = new HashMap<>(StandardNames.MAC_GLYPH_NAMES.length * 2);
        for (int i = 0; i < StandardNames.MAC_GLYPH_NAMES.length; i++) {
            map.put(StandardNames.MAC_GLYPH_NAMES[i], i);
        }
        return map;
    }

    /** Returns glyph names from {@code post}, or {@code null} when absent (e.g. format 3). */
    public static String[] parseNames(TableSource post, int numGlyphs) throws IOException {
        if (post == null || post.length() < 32) return null;

        byte[] header = post.readSlice(0, 32);
        int version = new BinaryReader(header).i32();

        if (version == 0x00010000) {
            return numGlyphs <= StandardNames.MAC_GLYPH_NAMES.length
                    ? Arrays.copyOf(StandardNames.MAC_GLYPH_NAMES, numGlyphs)
                    : null;
        }
        if (version != 0x00020000) return null;

        // Guard against absurdly huge tables; normal format 2 post for 65k glyphs is ~1-2 MB
        byte[] all = post.readAll(16 * 1024 * 1024);
        BinaryReader r = new BinaryReader(all, 32);
        int count = r.u16();
        int[] indices = new int[count];
        for (int i = 0; i < count; i++) {
            indices[i] = r.u16();
        }

        List<String> custom = new ArrayList<>();
        while (r.remaining() > 0) {
            int length = r.u8();
            if (r.remaining() < length) break;
            byte[] strBytes = r.bytes(length);
            custom.add(new String(strBytes, StandardCharsets.ISO_8859_1));
        }

        String[] names = new String[numGlyphs];
        for (int gid = 0; gid < numGlyphs; gid++) {
            if (gid >= count) {
                names[gid] = "glyph" + gid;
            } else {
                int idx = indices[gid];
                if (idx < 258) {
                    names[gid] = StandardNames.MAC_GLYPH_NAMES[idx];
                } else {
                    int ci = idx - 258;
                    names[gid] = (ci < custom.size()) ? custom.get(ci) : "glyph" + gid;
                }
            }
        }
        return names;
    }

    /** {@code post.italicAngle} in degrees (negative leans right). */
    public static double italicAngle(TableSource post) throws IOException {
        if (post == null || post.length() < 8) return 0.0;
        byte[] bytes = post.readSlice(4, 4);
        return new BinaryReader(bytes).i32() / 65536.0;
    }

    /** Writes a {@code post} format 2 table carrying {@code names}, keeping the 32-byte header of {@code source}. */
    public static byte[] buildPostWithNames(TableSource source, List<String> names) throws IOException {
        BinaryWriter w = new BinaryWriter(64 + names.size() * 12);
        byte[] header = new byte[32];
        if (source != null && source.length() >= 32) {
            System.arraycopy(source.readSlice(0, 32), 0, header, 0, 32);
        }
        header[0] = 0x00;
        header[1] = 0x02;
        header[2] = 0x00;
        header[3] = 0x00;
        w.bytes(header);

        w.u16(names.size());
        List<String> custom = new ArrayList<>();
        Map<String, Integer> customIndex = new HashMap<>();

        for (String name : names) {
            Integer mac = MAC_INDEX.get(name);
            if (mac != null) {
                w.u16(mac);
                continue;
            }
            Integer idx = customIndex.get(name);
            if (idx == null) {
                idx = custom.size();
                custom.add(name);
                customIndex.put(name, idx);
            }
            w.u16(258 + idx);
        }

        for (String name : custom) {
            String ascii = sanitizePostName(name);
            byte[] bytes = ascii.getBytes(StandardCharsets.ISO_8859_1);
            w.u8(bytes.length).bytes(bytes);
        }
        return w.toBytes();
    }

    public static List<String> uniqueNames(String[] existing, List<String> wanted) {
        Set<String> taken = new HashSet<>();
        if (existing != null) {
            taken.addAll(Arrays.asList(existing));
        }
        List<String> out = new ArrayList<>(wanted.size());
        for (String name : wanted) {
            String candidate = name;
            for (int n = 1; taken.contains(candidate); n++) {
                candidate = name + "." + n;
            }
            taken.add(candidate);
            out.add(candidate);
        }
        return out;
    }

    private static String sanitizePostName(String raw) {
        StringBuilder sb = new StringBuilder(Math.min(63, raw.length()));
        for (int i = 0; i < raw.length() && sb.length() < 63; i++) {
            char c = raw.charAt(i);
            if (c >= 0x21 && c <= 0x7E) sb.append(c);
        }
        return sb.isEmpty() ? "glyph" : sb.toString();
    }
}
