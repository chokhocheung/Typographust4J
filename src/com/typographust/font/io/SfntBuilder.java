package com.typographust.font.io;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Streaming SFNT writer that copies tables via a fixed 64 KB buffer, computes every table
 * checksum on the fly, and patches {@code head.checkSumAdjustment} in the exact required order.
 */
public final class SfntBuilder {
    private static final int IO_BUFFER_SIZE = 64 * 1024;
    private static final int SFNT_TRUETYPE = 0x00010000;
    private static final int CHECKSUM_ADJUST_MAGIC = 0xB1B0AFBA;

    private SfntBuilder() {}

    /**
     * Writes an SFNT file (version 0x00010000) to {@code output} with constant heap overhead.
     */
    public static long writeTo(Map<String, TableSource> tables, Path output) throws IOException {
        return writeTo(tables, SFNT_TRUETYPE, output);
    }

    public static long writeTo(Map<String, TableSource> tables, int sfntVersion, Path output) throws IOException {
        if (tables.isEmpty()) {
            throw new IllegalArgumentException("Cannot build SFNT with zero tables.");
        }

        List<String> tags = new ArrayList<>(tables.keySet());
        Collections.sort(tags); // OpenType requires ascending ASCII tag order
        int numTables = tags.size();

        int entrySelector = 31 - Integer.numberOfLeadingZeros(numTables);
        int searchRange = (1 << entrySelector) * 16;
        int rangeShift = numTables * 16 - searchRange;

        BinaryWriter header = new BinaryWriter(12 + numTables * 16);
        header.u32(Integer.toUnsignedLong(sfntVersion));
        header.u16(numTables);
        header.u16(searchRange);
        header.u16(entrySelector);
        header.u16(rangeShift);

        Map<String, Integer> dirEntryAt = new LinkedHashMap<>();
        for (String tag : tags) {
            dirEntryAt.put(tag, header.length());
            header.tag(tag).u32(0).u32(0).u32(0);
        }

        byte[] copyBuf = new byte[IO_BUFFER_SIZE];
        ByteBuffer ioBuf = ByteBuffer.wrap(copyBuf);
        ByteBuffer padBuf = ByteBuffer.allocate(4);

        long headOffset = -1;

        try (FileChannel out = FileChannel.open(
                output,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE)) {

            writeAll(out, ByteBuffer.wrap(header.buffer(), 0, header.length()));
            long filePos = header.length();

            for (String tag : tags) {
                // Align table start to 4 bytes
                int pad = (int) ((4 - (filePos & 3)) & 3);
                if (pad > 0) {
                    padBuf.position(0).limit(pad);
                    writeAll(out, padBuf);
                    filePos += pad;
                }

                long tableOffset = filePos;
                TableSource src = tables.get(tag);
                long tableLen = src.length();
                boolean isHead = "head".equals(tag);
                if (isHead) headOffset = tableOffset;

                int sum = streamCopyAndChecksum(src, tableLen, out, copyBuf, ioBuf, isHead);
                filePos += tableLen;

                // Patch directory entry: checksum, offset, length
                int entry = dirEntryAt.get(tag);
                header.patchU32(entry + 4, Integer.toUnsignedLong(sum));
                header.patchU32(entry + 8, tableOffset);
                header.patchU32(entry + 12, tableLen);
            }

            // Final 4-byte file padding
            int endPad = (int) ((4 - (filePos & 3)) & 3);
            if (endPad > 0) {
                padBuf.position(0).limit(endPad);
                writeAll(out, padBuf);
                filePos += endPad;
            }

            // Write patched table directory back at offset 0
            out.position(0);
            writeAll(out, ByteBuffer.wrap(header.buffer(), 0, header.length()));

            // head.checkSumAdjustment order: field already zeroed during copy -> checksum entire file -> write (0xB1B0AFBA - sum)
            if (headOffset >= 0) {
                int wholeSum = checksumChannel(out, filePos, copyBuf, ioBuf);
                int adjustment = CHECKSUM_ADJUST_MAGIC - wholeSum;

                ByteBuffer adj = ByteBuffer.allocate(4);
                adj.putInt(adjustment).flip();
                out.position(headOffset + 8);
                writeAll(out, adj);
            }
            return filePos;
        }
    }

    /** Computes the OpenType 32-bit unsigned table checksum with zero-padded tail bytes. */
    public static int checksum(byte[] bytes) {
        int sum = 0;
        int full = (bytes.length / 4) * 4;
        for (int i = 0; i < full; i += 4) {
            sum += ((bytes[i] & 0xFF) << 24)
                    | ((bytes[i + 1] & 0xFF) << 16)
                    | ((bytes[i + 2] & 0xFF) << 8)
                    | (bytes[i + 3] & 0xFF);
        }
        if (full < bytes.length) {
            int tail = 0;
            for (int i = 0; i < 4; i++) {
                tail = (tail << 8) | (full + i < bytes.length ? (bytes[full + i] & 0xFF) : 0);
            }
            sum += tail;
        }
        return sum;
    }

    private static int streamCopyAndChecksum(
            TableSource src, long length, FileChannel out, byte[] copyBuf, ByteBuffer ioBuf, boolean zeroHeadAdj)
            throws IOException {
        int sum = 0;
        int carry = 0;
        int carryCount = 0;
        long pos = 0;

        while (pos < length) {
            int chunk = (int) Math.min(copyBuf.length, length - pos);
            ioBuf.clear().limit(chunk);
            src.readFully(pos, ioBuf);

            // OpenType spec: head.checkSumAdjustment (bytes 8..11) is zeroed for both head checksum and whole-file checksum
            if (zeroHeadAdj && pos < 12 && pos + chunk > 8) {
                int zStart = (int) Math.max(0, 8 - pos);
                int zEnd = (int) Math.min(chunk, 12 - pos);
                for (int z = zStart; z < zEnd; z++) {
                    copyBuf[z] = 0;
                }
            }

            // Accumulate checksum across chunk boundaries cleanly
            int i = 0;
            if (carryCount > 0) {
                while (carryCount < 4 && i < chunk) {
                    carry = (carry << 8) | (copyBuf[i++] & 0xFF);
                    carryCount++;
                }
                if (carryCount == 4) {
                    sum += carry;
                    carry = 0;
                    carryCount = 0;
                }
            }
            int fullEnd = i + ((chunk - i) / 4) * 4;
            for (; i < fullEnd; i += 4) {
                sum += ((copyBuf[i] & 0xFF) << 24)
                        | ((copyBuf[i + 1] & 0xFF) << 16)
                        | ((copyBuf[i + 2] & 0xFF) << 8)
                        | (copyBuf[i + 3] & 0xFF);
            }
            while (i < chunk) {
                carry = (carry << 8) | (copyBuf[i++] & 0xFF);
                carryCount++;
            }

            ioBuf.flip();
            writeAll(out, ioBuf);
            pos += chunk;
        }

        if (carryCount > 0) {
            sum += carry << ((4 - carryCount) * 8);
        }
        return sum;
    }

    private static int checksumChannel(FileChannel ch, long length, byte[] copyBuf, ByteBuffer ioBuf) throws IOException {
        int sum = 0;
        int carry = 0;
        int carryCount = 0;
        long pos = 0;

        while (pos < length) {
            int chunk = (int) Math.min(copyBuf.length, length - pos);
            ioBuf.clear().limit(chunk);
            while (ioBuf.hasRemaining()) {
                int read = ch.read(ioBuf, pos);
                if (read < 0) throw new EOFException("Unexpected EOF during whole-file checksum at " + pos);
                pos += read;
            }
            int got = ioBuf.position();
            int i = 0;
            if (carryCount > 0) {
                while (carryCount < 4 && i < got) {
                    carry = (carry << 8) | (copyBuf[i++] & 0xFF);
                    carryCount++;
                }
                if (carryCount == 4) {
                    sum += carry;
                    carry = 0;
                    carryCount = 0;
                }
            }
            int fullEnd = i + ((got - i) / 4) * 4;
            for (; i < fullEnd; i += 4) {
                sum += ((copyBuf[i] & 0xFF) << 24)
                        | ((copyBuf[i + 1] & 0xFF) << 16)
                        | ((copyBuf[i + 2] & 0xFF) << 8)
                        | (copyBuf[i + 3] & 0xFF);
            }
            while (i < got) {
                carry = (carry << 8) | (copyBuf[i++] & 0xFF);
                carryCount++;
            }
        }
        if (carryCount > 0) {
            sum += carry << ((4 - carryCount) * 8);
        }
        return sum;
    }

    private static void writeAll(FileChannel out, ByteBuffer buf) throws IOException {
        while (buf.hasRemaining()) {
            out.write(buf);
        }
    }
}
