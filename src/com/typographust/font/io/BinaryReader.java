package com.typographust.font.io;

import java.nio.charset.StandardCharsets;

/**
 * Big-endian binary reader over a byte slice (used for small parsed tables and glyph records).
 */
public final class BinaryReader {
    private final byte[] data;
    private final int baseOffset;
    private final int limit;
    private int pos;

    public BinaryReader(byte[] data) {
        this(data, 0, data.length, 0);
    }

    public BinaryReader(byte[] data, int startOffset) {
        this(data, 0, data.length, startOffset);
    }

    public BinaryReader(byte[] data, int baseOffset, int length, int initialPos) {
        this.data = data;
        this.baseOffset = baseOffset;
        this.limit = baseOffset + length;
        this.pos = baseOffset + initialPos;
    }

    public int pos() {
        return pos - baseOffset;
    }

    public int length() {
        return limit - baseOffset;
    }

    public int remaining() {
        return limit - pos;
    }

    public BinaryReader seek(int relativePos) {
        this.pos = baseOffset + relativePos;
        return this;
    }

    public BinaryReader skip(int n) {
        this.pos += n;
        return this;
    }

    public int u8() {
        checkRemaining(1);
        return data[pos++] & 0xFF;
    }

    public int i8() {
        checkRemaining(1);
        return data[pos++];
    }

    public int u16() {
        checkRemaining(2);
        int b0 = data[pos++] & 0xFF;
        int b1 = data[pos++] & 0xFF;
        return (b0 << 8) | b1;
    }

    public int i16() {
        return (short) u16();
    }

    public long u32() {
        return Integer.toUnsignedLong(i32());
    }

    public int i32() {
        checkRemaining(4);
        int b0 = data[pos++] & 0xFF;
        int b1 = data[pos++] & 0xFF;
        int b2 = data[pos++] & 0xFF;
        int b3 = data[pos++] & 0xFF;
        return (b0 << 24) | (b1 << 16) | (b2 << 8) | b3;
    }

    /** Signed 2.14 fixed-point number (used by variation tuples and composite scales). */
    public double f2dot14() {
        return i16() / 16384.0;
    }

    /** Signed 16.16 fixed-point number. */
    public double fixed() {
        return i32() / 65536.0;
    }

    public String tag() {
        checkRemaining(4);
        String s = new String(data, pos, 4, StandardCharsets.ISO_8859_1);
        pos += 4;
        return s;
    }

    public byte[] bytes(int n) {
        checkRemaining(n);
        byte[] out = new byte[n];
        System.arraycopy(data, pos, out, 0, n);
        pos += n;
        return out;
    }

    /** Returns a copy of bytes at an absolute relative offset without moving current position. */
    public byte[] sliceCopy(int relativeOffset, int n) {
        int start = baseOffset + relativeOffset;
        if (start < baseOffset || start + n > limit) {
            throw new IllegalArgumentException("Slice out of bounds: offset=" + relativeOffset + ", len=" + n);
        }
        byte[] out = new byte[n];
        System.arraycopy(data, start, out, 0, n);
        return out;
    }

    private void checkRemaining(int n) {
        if (pos + n > limit || n < 0) {
            throw new IndexOutOfBoundsException(
                    "Unexpected EOF reading " + n + " bytes at pos=" + pos() + ", len=" + length());
        }
    }
}
