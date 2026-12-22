package com.nvidia.rtxremix.gtnh.client;

import java.util.Arrays;

/** One RG32UI cell per column. R holds ownership and G holds two short-lived transition masks. */
final class SectionColorCoverage {
    static final int SIZE = 128;
    // Low 16 bits are ready, high 16 bits are visible sections still owned by the host.
    private int[] columns = new int[2 * SIZE * SIZE];
    private int[] previous = new int[columns.length];
    private int firstX, firstZ, priorX, priorZ;
    private boolean active;
    private boolean streaming;
    private boolean history;
    private boolean needsPreview;

    void reset(double eyeX, double eyeZ) {
        reset(eyeX, eyeZ, false);
    }

    void reset(double eyeX, double eyeZ, boolean streaming) {
        history = active && needsPreview;
        needsPreview = false;
        this.streaming = streaming;
        active = true;
        priorX = firstX;
        priorZ = firstZ;
        firstX = (int) Math.floor(eyeX / 16) - SIZE / 2;
        firstZ = (int) Math.floor(eyeZ / 16) - SIZE / 2;
        var spare = previous;
        previous = columns;
        columns = spare;
        Arrays.fill(columns, 0);
    }

    void clear() {
        if (!active) return;
        active = streaming = history = needsPreview = false;
        Arrays.fill(columns, 0);
    }

    private static int cell(int x, int z) {
        return x < 0 || x >= SIZE || z < 0 || z >= SIZE ? -1 : (z * SIZE + x) * 2;
    }

    void mark(int blockX, int blockY, int blockZ, boolean ready) {
        int x = blockX >> 4, y = blockY >> 4, z = blockZ >> 4;
        int index = cell(x - firstX, z - firstZ);
        if (index < 0 || y < 0 || y >= 16) return;
        columns[index] |= 1 << (ready ? y : y + 16);
        if (!ready) {
            needsPreview |= streaming;
            return;
        }
        if (!history) return;
        // Look up the same world cell, even when the player crossed a section boundary.
        int old = cell(x - priorX, z - priorZ);
        if (old < 0) return;
        int bit = 1 << y;
        if (((previous[old] >>> 16) & bit) != 0) {
            columns[index + 1] |= bit;
            needsPreview = true;
        } else if ((previous[old + 1] & bit) != 0) {
            columns[index + 1] |= bit << 16;
        }
    }

    boolean waiting(int blockX, int blockY, int blockZ) {
        int i = cell((blockX >> 4) - firstX, (blockZ >> 4) - firstZ), y = blockY >> 4;
        return active && i >= 0 && y >= 0 && y < 16 && (columns[i] & (1 << (y + 16))) != 0;
    }

    boolean ready(int blockX, int blockY, int blockZ) {
        int i = cell((blockX >> 4) - firstX, (blockZ >> 4) - firstZ), y = blockY >> 4;
        if (i < 0 || y < 0 || y >= 16) return false;
        int mask = (1 << y) | (1 << (y + 16));
        return (columns[i] & mask) == (1 << y);
    }

    // Unlisted residents still contribute to secondary rays. A visible pending build must never
    // take ownership of glass, even if another pass marked the same section as ready.
    boolean keepResidentGlass(int x, int y, int z) {
        return active && !waiting(x, y, z);
    }

    boolean needsPreview() { return needsPreview; }
    boolean transitioning() { return streaming || history; }
    int[] columns() { return columns; }
    int firstX() { return firstX; }
    int firstZ() { return firstZ; }
}
