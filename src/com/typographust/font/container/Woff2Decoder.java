package com.typographust.font.container;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.BinaryWriter;
import com.typographust.font.io.TableSource;
import com.typographust.font.io.TempStore;
import com.typographust.font.outline.CompactGlyph;
import com.typographust.font.outline.GlyfGlyphReader;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Streaming WOFF2 decoder with zero compile-time dependency on {@code org.brotli:dec}.
 * <p>
 * If {@code org.brotli.dec.BrotliInputStream} is present on the classpath (e.g. dropped into
 * {@code lib/}), decompresses the Brotli stream to a session temp file and reconstructs
 * transformed {@code glyf}/{@code loca}/{@code hmtx} per glyph with constant heap.
 */
public final class Woff2Decoder {
    private static final int IO_BUFFER_SIZE = 64 * 1024;
    private static final int TTCF = 0x74746366;

    private static final int ARG_1_AND_2_ARE_WORDS = 0x0001;
    private static final int WE_HAVE_A_SCALE = 0x0008;
    private static final int MORE_COMPONENTS = 0x0020;
    private static final int WE_HAVE_AN_X_AND_Y_SCALE = 0x0040;
    private static final int WE_HAVE_A_TWO_BY_TWO = 0x0080;
    private static final int WE_HAVE_INSTRUCTIONS = 0x0100;

    /** Normative 63 known WOFF2 tags. */
    public static final String[] KNOWN_TAGS = {
            "cmap", "head", "hhea", "hmtx", "maxp", "name", "OS/2", "post", "cvt ", "fpgm", "glyf", "loca", "prep",
            "CFF ", "VORG", "EBDT", "EBLC", "gasp", "hdmx", "kern", "LTSH", "PCLT", "VDMX", "vhea", "vmtx", "BASE",
            "GDEF", "GPOS", "GSUB", "EBSC", "JSTF", "MATH", "CBDT", "CBLC", "COLR", "CPAL", "SVG ", "sbix", "acnt",
            "avar", "bdat", "bloc", "bsln", "cvar", "fdsc", "feat", "fmtx", "fvar", "gvar", "hsty", "just", "lcar",
            "mort", "morx", "opbd", "prop", "trak", "Zapf", "Silf", "Glat", "Gloc", "Feat", "Sill"
    };

    private record Entry(String tag, boolean transformed, long origLength, long length, long streamOffset) {}

    private record RebuiltGlyf(TableSource glyf, TableSource loca, int[] xMins) {}

    private Woff2Decoder() {}

    public static List<RawFace> decode(FileChannel ch, long fileSize, TempStore tempStore) throws IOException {
        if (!isBrotliAvailable()) {
            throw new UnsupportedOperationException(
                    "WOFF2 decoding requires org.brotli:dec JAR on the classpath (place it in lib/ and add to Module Dependencies).");
        }

        byte[] hdr = readBytes(ch, 0, 48);
        BinaryReader hr = new BinaryReader(hdr);
        hr.skip(4); // 'wOF2'
        long flavor = hr.u32();
        hr.u32(); // length
        int numTables = hr.u16();
        hr.u16(); // reserved
        hr.u32(); // totalSfntSize
        long totalCompressedSize = hr.u32();

        long pos = 48;
        List<Entry> entries = new ArrayList<>(numTables);
        long streamOffset = 0;
        for (int i = 0; i < numTables; i++) {
            int flags = readU8(ch, pos++);
            int tagIndex = flags & 0x3F;
            String tag;
            if (tagIndex == 63) {
                tag = new String(readBytes(ch, pos, 4), java.nio.charset.StandardCharsets.ISO_8859_1);
                pos += 4;
            } else {
                if (tagIndex >= KNOWN_TAGS.length) throw new IOException("WOFF2: unknown table index " + tagIndex);
                tag = KNOWN_TAGS[tagIndex];
            }
            int version = (flags >> 6) & 3;
            long[] pRef = {pos};
            long origLength = readBase128(ch, pRef);
            boolean transformed = ("glyf".equals(tag) || "loca".equals(tag)) ? (version == 0) : (version != 0);
            long length = transformed ? readBase128(ch, pRef) : origLength;
            pos = pRef[0];
            entries.add(new Entry(tag, transformed, origLength, length, streamOffset));
            streamOffset += length;
        }

        List<int[]> fonts = new ArrayList<>();
        if (flavor == Integer.toUnsignedLong(TTCF)) {
            pos += 4; // collection version
            long[] pRef = {pos};
            int numFonts = readUInt255(ch, pRef);
            for (int f = 0; f < numFonts; f++) {
                int count = readUInt255(ch, pRef);
                pRef[0] += 4; // flavor
                int[] indices = new int[count];
                for (int i = 0; i < count; i++) indices[i] = readUInt255(ch, pRef);
                fonts.add(indices);
            }
            pos = pRef[0];
        } else {
            int[] all = new int[entries.size()];
            for (int i = 0; i < all.length; i++) all[i] = i;
            fonts.add(all);
        }

        if (pos + totalCompressedSize > fileSize) {
            throw new IOException("WOFF2: compressed stream is truncated.");
        }

        // Stream Brotli decompress into a temp file
        Path streamTmp = tempStore.newTempFile("woff2-stream", ".bin");
        decompressBrotliToFile(ch, pos, totalCompressedSize, streamTmp);
        FileChannel streamCh = tempStore.openRead(streamTmp);
        long decodedSize = streamCh.size();
        if (decodedSize != streamOffset) {
            tempStore.deleteTemp(streamTmp);
            throw new IOException("WOFF2: Brotli stream decoded to " + decodedSize + " bytes (expected " + streamOffset + ").");
        }

        Map<Integer, RebuiltGlyf> glyfCache = new LinkedHashMap<>();
        List<RawFace> faces = new ArrayList<>(fonts.size());
        String container = (flavor == Integer.toUnsignedLong(TTCF)) ? "WOFF2 collection" : "WOFF2";

        for (int fi = 0; fi < fonts.size(); fi++) {
            int[] indices = fonts.get(fi);
            Map<String, TableSource> tables = new LinkedHashMap<>();
            Map<String, Entry> byTag = new LinkedHashMap<>();
            for (int idx : indices) {
                Entry e = entries.get(idx);
                byTag.put(e.tag(), e);
                if (!e.transformed()) {
                    tables.put(e.tag(), new TableSource.FileSlice(streamCh, e.streamOffset(), e.length()));
                }
            }

            Entry glyf = byTag.get("glyf");
            if (glyf != null && glyf.transformed()) {
                int gIdx = entries.indexOf(glyf);
                RebuiltGlyf rebuilt = glyfCache.get(gIdx);
                if (rebuilt == null) {
                    rebuilt = reconstructGlyf(streamCh, glyf.streamOffset(), tempStore);
                    glyfCache.put(gIdx, rebuilt);
                }
                tables.put("glyf", rebuilt.glyf());
                tables.put("loca", rebuilt.loca());

                TableSource headSrc = tables.get("head");
                if (headSrc != null && headSrc.length() >= 54) {
                    byte[] head = headSrc.readSlice(0, 54);
                    head[50] = 0;
                    head[51] = 1; // long loca
                    tables.put("head", new TableSource.MemoryBytes(head));
                }

                Entry hmtx = byTag.get("hmtx");
                if (hmtx != null && hmtx.transformed()) {
                    tables.put("hmtx", reconstructHmtx(streamCh, hmtx.streamOffset(), hmtx.length(), tables, rebuilt.xMins()));
                }
            } else {
                Entry hmtx = byTag.get("hmtx");
                if (hmtx != null && hmtx.transformed()) {
                    throw new IOException("WOFF2: hmtx is transformed but glyf is not.");
                }
            }

            RawFace.Outlines outlines = tables.containsKey("glyf") ? RawFace.Outlines.GLYF
                    : tables.containsKey("CFF2") ? RawFace.Outlines.CFF2
                    : tables.containsKey("CFF ") ? RawFace.Outlines.CFF
                    : null;
            if (outlines == null) {
                throw new IOException("WOFF2 font has no outlines (bitmap- or SVG-only).");
            }
            String kind = outlines == RawFace.Outlines.GLYF ? "TrueType" : outlines.name();
            faces.add(new RawFace(tables, outlines, container + " · " + kind, fi, fonts.size()));
        }
        return faces;
    }

    public static boolean isBrotliAvailable() {
        try {
            Class.forName("org.brotli.dec.BrotliInputStream");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static void decompressBrotliToFile(FileChannel src, long offset, long compLen, Path outPath)
            throws IOException {
        try {
            Class<?> cls = Class.forName("org.brotli.dec.BrotliInputStream");
            Constructor<?> ctor = cls.getConstructor(InputStream.class);
            InputStream bounded = new BoundedChannelInputStream(src, offset, compLen);
            try (InputStream brotliIn = (InputStream) ctor.newInstance(bounded);
                 OutputStream out = new BufferedOutputStream(
                         Files.newOutputStream(outPath, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING),
                         IO_BUFFER_SIZE)) {
                byte[] buf = new byte[IO_BUFFER_SIZE];
                int n;
                while ((n = brotliIn.read(buf)) != -1) out.write(buf, 0, n);
            }
        } catch (ReflectiveOperationException e) {
            throw new IOException("Failed to invoke org.brotli.dec.BrotliInputStream: " + e.getMessage(), e);
        }
    }

    private static RebuiltGlyf reconstructGlyf(FileChannel ch, long baseOffset, TempStore tempStore) throws IOException {
        BinaryReader hdr = new BinaryReader(readBytes(ch, baseOffset, 36));
        hdr.u16(); // reserved
        hdr.u16(); // optionFlags
        int numGlyphs = hdr.u16();
        hdr.u16(); // indexFormat
        long[] sizes = new long[7];
        for (int i = 0; i < 7; i++) sizes[i] = hdr.u32();

        long at = baseOffset + 36;
        long[] nContourPos = {at}; at += sizes[0];
        long[] nPointsPos = {at}; at += sizes[1];
        long flagPos = at; at += sizes[2];
        long[] glyphPos = {at}; at += sizes[3];
        long compPos = at; at += sizes[4];
        long bboxStart = at; at += sizes[5];
        long instrPos = at;

        int bitmapLen = 4 * ((numGlyphs + 31) / 32);
        byte[] bboxBitmap = readBytes(ch, bboxStart, bitmapLen);
        long bboxPos = bboxStart + bitmapLen;

        Path glyfPath = tempStore.newTempFile("woff2-glyf", ".bin");
        long[] offsets = new long[numGlyphs + 1];
        int[] xMins = new int[numGlyphs];
        CompactGlyph g = new CompactGlyph();
        BinaryWriter gw = new BinaryWriter(2048);
        long running = 0;

        try (OutputStream out = new BufferedOutputStream(
                Files.newOutputStream(glyfPath, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING),
                IO_BUFFER_SIZE)) {
            for (int gid = 0; gid < numGlyphs; gid++) {
                offsets[gid] = running;
                int contours = readI16(ch, nContourPos[0]);
                nContourPos[0] += 2;
                boolean hasBbox = (bboxBitmap[gid >> 3] & (0x80 >> (gid & 7))) != 0;

                if (contours == 0) {
                    xMins[gid] = 0;
                    continue;
                }
                if (contours < 0) {
                    long recStart = compPos;
                    int flags = MORE_COMPONENTS;
                    boolean hasInstr = false;
                    while ((flags & MORE_COMPONENTS) != 0) {
                        flags = readU16(ch, compPos);
                        compPos += 4; // flags + glyphIndex
                        compPos += (flags & ARG_1_AND_2_ARE_WORDS) != 0 ? 4 : 2;
                        if ((flags & WE_HAVE_A_SCALE) != 0) compPos += 2;
                        else if ((flags & WE_HAVE_AN_X_AND_Y_SCALE) != 0) compPos += 4;
                        else if ((flags & WE_HAVE_A_TWO_BY_TWO) != 0) compPos += 8;
                        if ((flags & WE_HAVE_INSTRUCTIONS) != 0) hasInstr = true;
                    }
                    byte[] records = readBytes(ch, recStart, (int) (compPos - recStart));
                    if (!hasBbox) throw new IOException("WOFF2: composite glyph missing bbox at gid=" + gid);
                    byte[] boxBytes = readBytes(ch, bboxPos, 8);
                    bboxPos += 8;

                    gw.reset();
                    gw.i16(-1).bytes(boxBytes).bytes(records);
                    if (hasInstr) {
                        int iLen = readUInt255(ch, glyphPos);
                        gw.u16(iLen).bytes(readBytes(ch, instrPos, iLen));
                        instrPos += iLen;
                    }
                    gw.pad(4);
                    out.write(gw.buffer(), 0, gw.length());
                    running += gw.length();
                    xMins[gid] = new BinaryReader(boxBytes).i16();
                    continue;
                }

                g.clear();
                int total = 0;
                for (int c = 0; c < contours; c++) {
                    total += readUInt255(ch, nPointsPos);
                    g.addContourEnd(total - 1);
                }
                int x = 0;
                int y = 0;
                for (int i = 0; i < total; i++) {
                    int raw = readU8(ch, flagPos++);
                    boolean on = (raw & 0x80) == 0;
                    int flag = raw & 0x7F;
                    int dx;
                    int dy;
                    if (flag < 10) {
                        dx = 0;
                        dy = withSign(flag, ((flag & 14) << 7) + readU8(ch, glyphPos[0]++));
                    } else if (flag < 20) {
                        dx = withSign(flag, (((flag - 10) & 14) << 7) + readU8(ch, glyphPos[0]++));
                        dy = 0;
                    } else if (flag < 84) {
                        int b0 = flag - 20;
                        int b1 = readU8(ch, glyphPos[0]++);
                        dx = withSign(flag, 1 + (b0 & 0x30) + (b1 >> 4));
                        dy = withSign(flag >> 1, 1 + ((b0 & 0x0C) << 2) + (b1 & 0x0F));
                    } else if (flag < 120) {
                        int b0 = flag - 84;
                        int b1 = readU8(ch, glyphPos[0]++);
                        int b2 = readU8(ch, glyphPos[0]++);
                        dx = withSign(flag, 1 + ((b0 / 12) << 8) + b1);
                        dy = withSign(flag >> 1, 1 + (((b0 % 12) >> 2) << 8) + b2);
                    } else if (flag < 124) {
                        int b1 = readU8(ch, glyphPos[0]++);
                        int b2 = readU8(ch, glyphPos[0]++);
                        int b3 = readU8(ch, glyphPos[0]++);
                        dx = withSign(flag, (b1 << 4) + (b2 >> 4));
                        dy = withSign(flag >> 1, ((b2 & 0x0F) << 8) + b3);
                    } else {
                        int b1 = readU8(ch, glyphPos[0]++);
                        int b2 = readU8(ch, glyphPos[0]++);
                        int b3 = readU8(ch, glyphPos[0]++);
                        int b4 = readU8(ch, glyphPos[0]++);
                        dx = withSign(flag, (b1 << 8) + b2);
                        dy = withSign(flag >> 1, (b3 << 8) + b4);
                    }
                    x += dx;
                    y += dy;
                    g.addPoint(x, y, on);
                }
                int instrLen = readUInt255(ch, glyphPos);
                instrPos += instrLen;
                if (hasBbox) bboxPos += 8;

                gw.reset();
                GlyfGlyphReader.writeGlyph(g, gw);
                if (gw.length() > 0) {
                    gw.pad(4);
                    out.write(gw.buffer(), 0, gw.length());
                    running += gw.length();
                }
                int[] box = new int[4];
                g.bounds(box);
                xMins[gid] = box[0];
            }
            offsets[numGlyphs] = running;
        }

        BinaryWriter loca = new BinaryWriter(offsets.length * 4);
        for (long off : offsets) loca.u32(off);
        FileChannel glyfCh = tempStore.openRead(glyfPath);
        return new RebuiltGlyf(new TableSource.FileSlice(glyfCh, 0, running), new TableSource.MemoryBytes(loca.toBytes()), xMins);
    }

    private static TableSource reconstructHmtx(
            FileChannel ch, long offset, long length, Map<String, TableSource> tables, int[] xMins) throws IOException {
        int numHMetrics = new BinaryReader(tables.get("hhea").readSlice(34, 2)).u16();
        int numGlyphs = new BinaryReader(tables.get("maxp").readSlice(4, 2)).u16();
        BinaryReader r = new BinaryReader(readBytes(ch, offset, (int) length));
        int flags = r.u8();

        int[] advances = new int[numHMetrics];
        for (int i = 0; i < numHMetrics; i++) advances[i] = r.u16();
        int[] lsbs = new int[numGlyphs];
        for (int i = 0; i < numHMetrics; i++) lsbs[i] = (flags & 1) != 0 ? xMins[i] : r.i16();
        for (int i = numHMetrics; i < numGlyphs; i++) lsbs[i] = (flags & 2) != 0 ? xMins[i] : r.i16();

        BinaryWriter w = new BinaryWriter(numGlyphs * 4);
        for (int i = 0; i < numGlyphs; i++) {
            if (i < numHMetrics) w.u16(advances[i]);
            w.i16(lsbs[i]);
        }
        return new TableSource.MemoryBytes(w.toBytes());
    }

    private static int withSign(int flag, int value) {
        return (flag & 1) != 0 ? value : -value;
    }

    private static long readBase128(FileChannel ch, long[] pos) throws IOException {
        long val = 0;
        for (int i = 0; i < 5; i++) {
            int b = readU8(ch, pos[0]++);
            if (i == 0 && b == 0x80) throw new IOException("WOFF2: leading zero in UIntBase128.");
            if ((val & 0xFE000000L) != 0) throw new IOException("WOFF2: UIntBase128 overflow.");
            val = (val << 7) | (b & 0x7F);
            if ((b & 0x80) == 0) return val;
        }
        throw new IOException("WOFF2: UIntBase128 longer than 5 bytes.");
    }

    private static int readUInt255(FileChannel ch, long[] pos) throws IOException {
        int code = readU8(ch, pos[0]++);
        if (code == 253) {
            int v = readU16(ch, pos[0]);
            pos[0] += 2;
            return v;
        }
        if (code == 255) return readU8(ch, pos[0]++) + 253;
        if (code == 254) return readU8(ch, pos[0]++) + 506;
        return code;
    }

    private static int readU8(FileChannel ch, long pos) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(1);
        while (b.hasRemaining()) {
            int n = ch.read(b, pos);
            if (n < 0) throw new EOFException("WOFF2: unexpected EOF at " + pos);
            pos += n;
        }
        return b.get(0) & 0xFF;
    }

    private static int readU16(FileChannel ch, long pos) throws IOException {
        byte[] b = readBytes(ch, pos, 2);
        return ((b[0] & 0xFF) << 8) | (b[1] & 0xFF);
    }

    private static int readI16(FileChannel ch, long pos) throws IOException {
        return (short) readU16(ch, pos);
    }

    private static byte[] readBytes(FileChannel ch, long pos, int len) throws IOException {
        byte[] out = new byte[len];
        ByteBuffer buf = ByteBuffer.wrap(out);
        while (buf.hasRemaining()) {
            int n = ch.read(buf, pos);
            if (n < 0) throw new EOFException("WOFF2: unexpected EOF at " + pos);
            pos += n;
        }
        return out;
    }

    private static final class BoundedChannelInputStream extends InputStream {
        private final FileChannel ch;
        private long pos;
        private long remaining;

        BoundedChannelInputStream(FileChannel ch, long offset, long len) {
            this.ch = ch;
            this.pos = offset;
            this.remaining = len;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            ByteBuffer one = ByteBuffer.allocate(1);
            int n = ch.read(one, pos);
            if (n <= 0) return -1;
            pos += n;
            remaining -= n;
            return one.get(0) & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (remaining <= 0) return -1;
            int want = (int) Math.min(len, remaining);
            int n = ch.read(ByteBuffer.wrap(b, off, want), pos);
            if (n <= 0) return -1;
            pos += n;
            remaining -= n;
            return n;
        }
    }
}
