package com.typographust.font.io;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Reusable big-endian binary writer with back-patching support.
 * Call {@link #reset()} inside per-glyph streaming loops to avoid repeated allocations.
 */
public final class BinaryWriter {
    private static final double F2DOT14_MAX = 32767.0 / 16384.0;

    private byte[] buf;
    private int len;

    public BinaryWriter() {
        this(1024);
    }

    public BinaryWriter(int initialCapacity) {
        this.buf = new byte[Math.max(16, initialCapacity)];
    }

    public void reset() {
        this.len = 0;
    }

    public int length() {
        return len;
    }

    public byte[] buffer() {
        return buf;
    }

    private void ensure(int extra) {
        int needed = len + extra;
        if (needed <= buf.length) return;
        int next = buf.length;
        while (next < needed) {
            next = (next > Integer.MAX_VALUE / 2) ? needed : next * 2;
        }
        buf = Arrays.copyOf(buf, next);
    }

    public BinaryWriter u8(int v) {
        ensure(1);
        buf[len++] = (byte) (v & 0xFF);
        return this;
    }

    public BinaryWriter i8(int v) {
        ensure(1);
        buf[len++] = (byte) v;
        return this;
    }

    public BinaryWriter u16(int v) {
        ensure(2);
        buf[len++] = (byte) ((v >>> 8) & 0xFF);
        buf[len++] = (byte) (v & 0xFF);
        return this;
    }

    public BinaryWriter i16(int v) {
        return u16(v);
    }

    public BinaryWriter u32(long v) {
        return i32((int) v);
    }

    public BinaryWriter i32(int v) {
        ensure(4);
        buf[len++] = (byte) ((v >>> 24) & 0xFF);
        buf[len++] = (byte) ((v >>> 16) & 0xFF);
        buf[len++] = (byte) ((v >>> 8) & 0xFF);
        buf[len++] = (byte) (v & 0xFF);
        return this;
    }

    /** Signed 16.16 fixed-point number. */
    public BinaryWriter fixed(double v) {
        return i32((int) Math.round(v * 65536.0));
    }

    /** Signed 2.14 fixed-point number, clamped safely into [-2.0, 1.99993896484375]. */
    public BinaryWriter f2dot14(double v) {
        double clamped = Math.clamp(v, -2.0, F2DOT14_MAX);
        return i16((int) Math.round(clamped * 16384.0));
    }

    public BinaryWriter tag(String t) {
        byte[] ascii = t.getBytes(StandardCharsets.ISO_8859_1);
        ensure(4);
        for (int i = 0; i < 4; i++) {
            buf[len++] = i < ascii.length ? ascii[i] : (byte) ' ';
        }
        return this;
    }

    public BinaryWriter bytes(byte[] b) {
        return bytes(b, 0, b.length);
    }

    public BinaryWriter bytes(byte[] b, int offset, int count) {
        ensure(count);
        System.arraycopy(b, offset, buf, len, count);
        len += count;
        return this;
    }

    /** Pads with zero bytes until {@link #length()} is a multiple of {@code align}. */
    public BinaryWriter pad(int align) {
        while (len % align != 0) u8(0);
        return this;
    }

    public void patchU16(int at, int v) {
        buf[at] = (byte) ((v >>> 8) & 0xFF);
        buf[at + 1] = (byte) (v & 0xFF);
    }

    public void patchU32(int at, long v) {
        int iv = (int) v;
        buf[at] = (byte) ((iv >>> 24) & 0xFF);
        buf[at + 1] = (byte) ((iv >>> 16) & 0xFF);
        buf[at + 2] = (byte) ((iv >>> 8) & 0xFF);
        buf[at + 3] = (byte) (iv & 0xFF);
    }

    public byte[] toBytes() {
        return Arrays.copyOf(buf, len);
    }
}
