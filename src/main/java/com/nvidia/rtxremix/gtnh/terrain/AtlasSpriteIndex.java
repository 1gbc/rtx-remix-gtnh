package com.nvidia.rtxremix.gtnh.terrain;

import java.util.ArrayList;
import java.util.List;

/** Pixel-space lookup for a stitched atlas. Only rows with matching sprites need cell storage. */
final class AtlasSpriteIndex<T extends AtlasSpriteIndex.Region> {
    interface Region {
        int left();
        int top();
        int right();
        int bottom();
    }

    private static final int CELL = 32;
    private List<T>[][] rows;

    @SuppressWarnings("unchecked")
    void add(T sprite, int width, int height) {
        int left = Math.max(0, sprite.left()), top = Math.max(0, sprite.top());
        int right = Math.min(width, sprite.right()), bottom = Math.min(height, sprite.bottom());
        if (left >= right || top >= bottom) return;
        if (rows == null) rows = (List<T>[][]) new List<?>[1 + (height - 1) / CELL][];
        for (int y = top / CELL; y <= (bottom - 1) / CELL; y++) {
            var row = rows[y];
            if (row == null) rows[y] = row = (List<T>[]) new List<?>[1 + (width - 1) / CELL];
            for (int x = left / CELL; x <= (right - 1) / CELL; x++) {
                if (row[x] == null) row[x] = new ArrayList<>(1);
                row[x].add(sprite);
            }
        }
    }

    T at(float x, float y) {
        if (rows == null) return null;
        int rowIndex = (int) (y / CELL);
        if (rowIndex < 0 || rowIndex >= rows.length) return null;
        var row = rows[rowIndex];
        int column = (int) (x / CELL);
        if (row == null || column < 0 || column >= row.length) return null;
        var cell = row[column];
        if (cell == null) return null;
        for (int i = 0; i < cell.size(); i++) {
            T sprite = cell.get(i);
            if (x >= sprite.left() && x < sprite.right() && y >= sprite.top() && y < sprite.bottom()) return sprite;
        }
        return null;
    }

    /** Called only after atlas indexing has finished. clear() detaches the old rows on reload. */
    AtlasSpriteIndex<T> snapshot() {
        var snapshot = new AtlasSpriteIndex<T>();
        snapshot.rows = rows;
        return snapshot;
    }

    boolean isEmpty() { return rows == null; }
    void clear() { rows = null; }
}
