package com.typographust.font.io;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.WritableByteChannel;

/**
 * Abstraction over a font table's bytes so large tables remain disk-backed
 * instead of being held as {@code byte[]} arrays in the JVM heap.
 */
public sealed interface TableSource permits TableSource.FileSlice, TableSource.MemoryBytes {

    long length();

    /** Reads bytes starting at {@code relativeOffset} until {@code dst} is full (throws on EOF). */
    void readFully(long relativeOffset, ByteBuffer dst) throws IOException;

    /** Streams {@code count} bytes starting at {@code relativeOffset} into {@code out}. */
    void transferTo(long relativeOffset, long count, WritableByteChannel out) throws IOException;

    default byte[] readSlice(long relativeOffset, int count) throws IOException {
        if (count < 0 || relativeOffset < 0 || relativeOffset + count > length()) {
            throw new IllegalArgumentException(
                    "Read out of bounds: offset=" + relativeOffset + ", count=" + count + ", length=" + length());
        }
        byte[] out = new byte[count];
        readFully(relativeOffset, ByteBuffer.wrap(out));
        return out;
    }

    /** Reads the entire table if its length is within {@code maxBytes}; throws otherwise. */
    default byte[] readAll(int maxBytes) throws IOException {
        long len = length();
        if (len > maxBytes) {
            throw new IllegalStateException("Table exceeds in-memory guard (" + len + " > " + maxBytes + " bytes).");
        }
        return readSlice(0, (int) len);
    }

    /** Disk-backed slice pointing directly into an open {@link FileChannel} (thread-safe pread). */
    record FileSlice(FileChannel channel, long offset, long length) implements TableSource {
        public FileSlice {
            if (offset < 0 || length < 0) {
                throw new IllegalArgumentException("Negative slice bounds: offset=" + offset + ", length=" + length);
            }
        }

        @Override
        public void readFully(long relativeOffset, ByteBuffer dst) throws IOException {
            if (relativeOffset < 0 || relativeOffset + dst.remaining() > length) {
                throw new EOFException("FileSlice read out of bounds: rel=" + relativeOffset
                        + ", want=" + dst.remaining() + ", length=" + length);
            }
            long pos = offset + relativeOffset;
            while (dst.hasRemaining()) {
                int read = channel.read(dst, pos);
                if (read < 0) throw new EOFException("Unexpected EOF on FileSlice at position " + pos);
                pos += read;
            }
        }

        @Override
        public void transferTo(long relativeOffset, long count, WritableByteChannel out) throws IOException {
            if (relativeOffset < 0 || count < 0 || relativeOffset + count > length) {
                throw new EOFException("FileSlice transfer out of bounds: rel=" + relativeOffset
                        + ", count=" + count + ", length=" + length);
            }
            long pos = offset + relativeOffset;
            long remaining = count;
            while (remaining > 0) {
                long sent = channel.transferTo(pos, remaining, out);
                if (sent <= 0) {
                    throw new EOFException("Zero-byte transfer from FileSlice at position " + pos);
                }
                pos += sent;
                remaining -= sent;
            }
        }
    }

    /** Small in-memory table (e.g. rebuilt head, hhea, maxp, fvar, STAT, name). */
    record MemoryBytes(byte[] data) implements TableSource {
        @Override
        public long length() {
            return data.length;
        }

        @Override
        public void readFully(long relativeOffset, ByteBuffer dst) throws IOException {
            int need = dst.remaining();
            if (relativeOffset < 0 || relativeOffset + need > data.length) {
                throw new EOFException("MemoryBytes read out of bounds: rel=" + relativeOffset
                        + ", want=" + need + ", length=" + data.length);
            }
            dst.put(data, (int) relativeOffset, need);
        }

        @Override
        public void transferTo(long relativeOffset, long count, WritableByteChannel out) throws IOException {
            if (relativeOffset < 0 || count < 0 || relativeOffset + count > data.length) {
                throw new EOFException("MemoryBytes transfer out of bounds: rel=" + relativeOffset
                        + ", count=" + count + ", length=" + data.length);
            }
            ByteBuffer buf = ByteBuffer.wrap(data, (int) relativeOffset, (int) count);
            while (buf.hasRemaining()) {
                out.write(buf);
            }
        }
    }
}
