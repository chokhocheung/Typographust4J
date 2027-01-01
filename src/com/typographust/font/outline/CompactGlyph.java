package com.typographust.font.outline;

import java.util.Arrays;

/**
 * Structure-of-Arrays (SoA) glyph outline representation (~9 bytes/point instead of ~40 bytes/point
 * for boxed {@code Point} records). Designed to be cleared and reused inside per-glyph streaming loops.
 */
public final class CompactGlyph {
    public int[] endPts;
    public float[] xs;
    public float[] ys;
    public byte[] onCurve; // 1 = on-curve, 0 = off-curve
    public int contourCount;
    public int pointCount;
    public int advance;
    public int lsb;

    public CompactGlyph() {
        this(8, 64);
    }

    public CompactGlyph(int contourCapacity, int pointCapacity) {
        this.endPts = new int[Math.max(1, contourCapacity)];
        int pc = Math.max(1, pointCapacity);
        this.xs = new float[pc];
        this.ys = new float[pc];
        this.onCurve = new byte[pc];
    }

    public void clear() {
        contourCount = 0;
        pointCount = 0;
        advance = 0;
        lsb = 0;
    }

    public void ensureContours(int required) {
        if (required <= endPts.length) return;
        int next = endPts.length;
        while (next < required) next *= 2;
        endPts = Arrays.copyOf(endPts, next);
    }

    public void ensurePoints(int required) {
        if (required <= xs.length) return;
        int next = xs.length;
        while (next < required) next *= 2;
        xs = Arrays.copyOf(xs, next);
        ys = Arrays.copyOf(ys, next);
        onCurve = Arrays.copyOf(onCurve, next);
    }

    public void addPoint(float x, float y, boolean on) {
        ensurePoints(pointCount + 1);
        xs[pointCount] = x;
        ys[pointCount] = y;
        onCurve[pointCount] = on ? (byte) 1 : (byte) 0;
        pointCount++;
    }

    public void addContourEnd(int endPointIndex) {
        ensureContours(contourCount + 1);
        endPts[contourCount++] = endPointIndex;
    }

    public void copyFrom(CompactGlyph src) {
        ensureContours(src.contourCount);
        ensurePoints(src.pointCount);
        System.arraycopy(src.endPts, 0, endPts, 0, src.contourCount);
        System.arraycopy(src.xs, 0, xs, 0, src.pointCount);
        System.arraycopy(src.ys, 0, ys, 0, src.pointCount);
        System.arraycopy(src.onCurve, 0, onCurve, 0, src.pointCount);
        contourCount = src.contourCount;
        pointCount = src.pointCount;
        advance = src.advance;
        lsb = src.lsb;
    }

    /** Creates an exact-sized detached copy (used by small LRU composite caches). */
    public CompactGlyph detachedCopy() {
        CompactGlyph copy = new CompactGlyph(contourCount, pointCount);
        copy.copyFrom(this);
        return copy;
    }

    /** Returns rounded bounding box as {@code {xMin, yMin, xMax, yMax}} (all zeros when empty). */
    public void bounds(int[] outBox4) {
        if (pointCount == 0) {
            outBox4[0] = outBox4[1] = outBox4[2] = outBox4[3] = 0;
            return;
        }
        float xMin = Float.POSITIVE_INFINITY;
        float yMin = Float.POSITIVE_INFINITY;
        float xMax = Float.NEGATIVE_INFINITY;
        float yMax = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < pointCount; i++) {
            float x = xs[i];
            float y = ys[i];
            if (x < xMin) xMin = x;
            if (x > xMax) xMax = x;
            if (y < yMin) yMin = y;
            if (y > yMax) yMax = y;
        }
        outBox4[0] = Math.round(xMin);
        outBox4[1] = Math.round(yMin);
        outBox4[2] = Math.round(xMax);
        outBox4[3] = Math.round(yMax);
    }

    public boolean isOn(int index) {
        return onCurve[index] != 0;
    }
}
