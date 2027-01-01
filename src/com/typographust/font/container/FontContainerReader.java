package com.typographust.font.container;

import com.typographust.font.io.BinaryReader;
import com.typographust.font.io.TableSource;
import com.typographust.font.io.TempStore;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Unwraps font files directly from disk into disk-backed {@link RawFace} table maps.
 * Zero full-file {@code byte[]} allocations:
 * <ul>
 *   <li>TTF / OTF / TTC / OTC — zero-copy {@link TableSource.FileSlice} pointers into the original file</li>
 *   <li>WOFF 1 — streaming zlib decompression per table into {@link TempStore}</li>
 *   <li>WOFF 2 — hook reserved for M5 ({@code org.brotli:dec} optional JAR)</li>
 * </ul>
 */
public final class FontContainerReader {
    private static final int SFNT_TRUETYPE = 0x00010000;
    private static final int SFNT_TRUE = 0x74727565; // 'true'
    private static final int SFNT_OTTO = 0x4F54544F; // 'OTTO'
    private static final int TTCF = 0x74746366;      // 'ttcf'
    private static final int WOFF = 0x774F4646;      // 'wOFF'
    private static final int WOFF2 = 0x774F4632;     // 'wOF2'

    private static final int IO_BUFFER_SIZE = 64 * 1024;

    private FontContainerReader() {}

    public static List<RawFace> open(Path fontFile, TempStore tempStore) throws IOException {
        FileChannel ch = tempStore.openRead(fontFile);
        long fileSize = ch.size();
        if (fileSize < 12) {
            throw new IOException("This file is too small to be a font: " + fontFile.getFileName());
        }

        int signature = readHeaderInt(ch, 0);
        return switch (signature) {
            case SFNT_TRUETYPE, SFNT_TRUE, SFNT_OTTO ->
                    List.of(makeFace(readTableDirectory(ch, fileSize, 0), "", 0, 1));
            case TTCF -> readCollection(ch, fileSize);
            case WOFF -> List.of(readWoff1(ch, fileSize, tempStore));
            case WOFF2 -> Woff2Decoder.decode(ch, fileSize, tempStore);
            default -> throw new IOException(
                    "Not a recognised font file. Supported: .ttf, .otf, .woff, .woff2 (with brotli JAR), .ttc, .otc.");
        };
    }

    public static Map<String, TableSource> readTableDirectory(FileChannel ch, long fileSize, long dirOffset)
            throws IOException {
        byte[] head12 = readBytes(ch, fileSize, dirOffset, 12);
        BinaryReader r = new BinaryReader(head12);
        int version = r.i32();
        if (version != SFNT_TRUETYPE && version != SFNT_TRUE && version != SFNT_OTTO) {
            throw new IOException("Not a recognised OpenType font table directory.");
        }
        int numTables = r.u16();
        if (dirOffset + 12L + numTables * 16L > fileSize) {
            throw new IOException("Table directory is truncated — the file looks corrupt.");
        }

        byte[] entries = readBytes(ch, fileSize, dirOffset + 12L, numTables * 16);
        BinaryReader er = new BinaryReader(entries);

        Map<String, TableSource> tables = new LinkedHashMap<>(numTables * 2);
        for (int i = 0; i < numTables; i++) {
            String tag = er.tag();
            er.u32(); // checksum (recomputed on write)
            long tableOffset = er.u32();
            long length = er.u32();
            if (tableOffset + length > fileSize) {
                throw new IOException("Table '" + tag + "' is truncated — the file looks corrupt.");
            }
            tables.put(tag, new TableSource.FileSlice(ch, tableOffset, length));
        }
        return tables;
    }

    private static List<RawFace> readCollection(FileChannel ch, long fileSize) throws IOException {
        byte[] hdr = readBytes(ch, fileSize, 0, 12);
        BinaryReader r = new BinaryReader(hdr);
        r.skip(8); // 'ttcf', major/minor version
        long numFonts = r.u32();
        if (numFonts == 0 || numFonts > 1024) {
            throw new IOException("This collection lists no usable fonts (count=" + numFonts + ").");
        }

        byte[] offsetBytes = readBytes(ch, fileSize, 12, (int) (numFonts * 4));
        BinaryReader or = new BinaryReader(offsetBytes);
        List<RawFace> faces = new ArrayList<>((int) numFonts);
        for (int i = 0; i < numFonts; i++) {
            long offset = or.u32();
            Map<String, TableSource> tables = readTableDirectory(ch, fileSize, offset);
            boolean otc = tables.containsKey("CFF ") || tables.containsKey("CFF2");
            faces.add(makeFace(tables, otc ? "OTC" : "TTC", i, (int) numFonts));
        }
        return faces;
    }

    private static RawFace readWoff1(FileChannel ch, long fileSize, TempStore tempStore) throws IOException {
        byte[] hdr = readBytes(ch, fileSize, 0, 44);
        BinaryReader r = new BinaryReader(hdr);
        r.skip(12); // signature, flavor, length
        int numTables = r.u16();
        if (44L + numTables * 20L > fileSize) {
            throw new IOException("WOFF directory is truncated.");
        }

        byte[] dir = readBytes(ch, fileSize, 44, numTables * 20);
        BinaryReader dr = new BinaryReader(dir);

        Map<String, TableSource> tables = new LinkedHashMap<>(numTables * 2);
        byte[] copyBuf = new byte[IO_BUFFER_SIZE];

        for (int i = 0; i < numTables; i++) {
            String tag = dr.tag();
            long offset = dr.u32();
            long compLength = dr.u32();
            long origLength = dr.u32();
            dr.u32(); // origChecksum

            if (offset + compLength > fileSize) {
                throw new IOException("WOFF table '" + tag + "' is truncated.");
            }

            if (compLength == origLength) {
                // Stored uncompressed — zero-copy slice into source file
                tables.put(tag, new TableSource.FileSlice(ch, offset, origLength));
            } else {
                // Streaming zlib-wrapped deflate into a temp file
                Path outPath = tempStore.newTempFile("woff-" + sanitizeTag(tag), ".tbl");
                long written = inflateSliceToFile(ch, offset, compLength, outPath, copyBuf);
                if (written != origLength) {
                    tempStore.deleteTemp(outPath);
                    throw new IOException("WOFF table '" + tag + "' decompressed to " + written
                            + " bytes (expected " + origLength + ").");
                }
                FileChannel tblCh = tempStore.openRead(outPath);
                tables.put(tag, new TableSource.FileSlice(tblCh, 0, origLength));
            }
        }
        return makeFace(tables, "WOFF", 0, 1);
    }

    private static long inflateSliceToFile(
            FileChannel src, long offset, long compLength, Path outPath, byte[] copyBuf) throws IOException {
        InputStream bounded = new ChannelSliceInputStream(src, offset, compLength);
        Inflater inflater = new Inflater(false); // WOFF uses zlib-wrapped deflate
        long total = 0;
        try (InflaterInputStream in = new InflaterInputStream(bounded, inflater, IO_BUFFER_SIZE);
             OutputStream out = Files.newOutputStream(
                     outPath, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            int n;
            while ((n = in.read(copyBuf)) != -1) {
                out.write(copyBuf, 0, n);
                total += n;
            }
        } finally {
            inflater.end();
        }
        return total;
    }

    private static RawFace makeFace(Map<String, TableSource> tables, String container, int index, int count)
            throws IOException {
        RawFace.Outlines outlines;
        if (tables.containsKey("glyf")) {
            outlines = RawFace.Outlines.GLYF;
        } else if (tables.containsKey("CFF2")) {
            outlines = RawFace.Outlines.CFF2;
        } else if (tables.containsKey("CFF ")) {
            outlines = RawFace.Outlines.CFF;
        } else {
            throw new IOException(
                    "This font has no outlines — it is bitmap- or SVG-only, so there is nothing to make variable.");
        }
        String kind = outlines == RawFace.Outlines.GLYF ? "TrueType" : outlines.name();
        String format = container.isEmpty() ? kind : container + " · " + kind;
        return new RawFace(tables, outlines, format, index, count);
    }

    private static int readHeaderInt(FileChannel ch, long pos) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(4);
        while (buf.hasRemaining()) {
            int n = ch.read(buf, pos);
            if (n < 0) throw new EOFException("Unexpected EOF reading header at " + pos);
            pos += n;
        }
        return buf.flip().getInt();
    }

    private static byte[] readBytes(FileChannel ch, long fileSize, long pos, int len) throws IOException {
        if (pos < 0 || pos + len > fileSize) {
            throw new EOFException("Read out of bounds: pos=" + pos + ", len=" + len + ", fileSize=" + fileSize);
        }
        byte[] out = new byte[len];
        ByteBuffer buf = ByteBuffer.wrap(out);
        while (buf.hasRemaining()) {
            int n = ch.read(buf, pos);
            if (n < 0) throw new EOFException("Unexpected EOF at " + pos);
            pos += n;
        }
        return out;
    }

    private static String sanitizeTag(String tag) {
        StringBuilder sb = new StringBuilder(4);
        for (int i = 0; i < tag.length(); i++) {
            char c = tag.charAt(i);
            sb.append(Character.isLetterOrDigit(c) ? c : '_');
        }
        return sb.toString();
    }

    /** Bounded {@link InputStream} reading a slice of a {@link FileChannel} via thread-safe pread. */
    private static final class ChannelSliceInputStream extends InputStream {
        private final FileChannel ch;
        private long pos;
        private long remaining;

        ChannelSliceInputStream(FileChannel ch, long offset, long length) {
            this.ch = ch;
            this.pos = offset;
            this.remaining = length;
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
            int toRead = (int) Math.min(len, remaining);
            ByteBuffer buf = ByteBuffer.wrap(b, off, toRead);
            int n = ch.read(buf, pos);
            if (n <= 0) return -1;
            pos += n;
            remaining -= n;
            return n;
        }
    }
}
