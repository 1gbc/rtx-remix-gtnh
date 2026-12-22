package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.TreeMap;

import static org.lwjgl.opengl.GL45C.*;

/** Packs small section masks into shared position buffers. All access is on the GL thread. */
@Lwjgl3Aware
final class SectionDepthBuffers {
    private static final int VERTEX_BYTES = 3 * Float.BYTES;
    private static final int PAGE_VERTICES = 256 * 1024;
    private final ArrayList<Page> pages = new ArrayList<>();

    TerrainScene.DepthGeometry add(TerrainSection section, FloatBuffer positions) {
        int vertices = positions.remaining() / 3;
        if (vertices <= 0 || vertices > PAGE_VERTICES / 2) {
            return TerrainScene.createDepthGeometry(section.x(), section.y(), section.z(), positions);
        }
        for (int i = 0; i < pages.size(); i++) {
            var page = pages.get(i);
            int first = page.ranges.reserve(vertices);
            if (first >= 0) return page.write(section, positions, first, vertices);
        }
        var page = new Page();
        pages.add(page);
        return page.write(section, positions, page.ranges.reserve(vertices), vertices);
    }

    @Lwjgl3Aware // lwjgl3ify transforms nested classes independently.
    private final class Page implements TerrainScene.DepthStorage {
        final Ranges ranges = new Ranges(PAGE_VERTICES);
        final int buffer = glCreateBuffers();

        Page() {
            if (buffer == 0) throw new IllegalStateException("No section depth buffer");
            try {
                glNamedBufferStorage(buffer, (long) PAGE_VERTICES * VERTEX_BYTES, GL_DYNAMIC_STORAGE_BIT);
            } catch (RuntimeException | LinkageError failure) {
                glDeleteBuffers(buffer);
                throw failure;
            }
        }

        TerrainScene.DepthGeometry write(TerrainSection section, FloatBuffer positions, int start, int count) {
            try {
                glNamedBufferSubData(buffer, (long) start * VERTEX_BYTES, positions);
                return new TerrainScene.DepthGeometry(buffer, count, section.x(), section.y(), section.z(),
                        start, this, DepthBounds.read(positions));
            } catch (RuntimeException | LinkageError failure) {
                release(start, count);
                throw failure;
            }
        }

        @Override public void release(int start, int count) {
            if (ranges.release(start, count)) {
                pages.remove(this);
                glDeleteBuffers(buffer);
            }
        }
    }

    /** Free spans are in vertices, matching glMultiDrawArrays' first/count arrays. */
    static final class Ranges {
        private final TreeMap<Integer, Integer> holes = new TreeMap<>();
        private int available;
        private final int capacity;

        Ranges(int capacity) {
            this.capacity = available = capacity;
            holes.put(0, capacity);
        }

        int reserve(int count) {
            if (count > available || count <= 0) return -1;
            for (var it = holes.entrySet().iterator(); it.hasNext();) {
                var e = it.next();
                int start = e.getKey(), left = e.getValue() - count;
                if (left < 0) continue;
                it.remove();
                if (left > 0) holes.put(start + count, left);
                available -= count;
                return start;
            }
            return -1;
        }

        boolean release(int start, int count) {
            int end = start + count;
            var prev = holes.lowerEntry(start);
            var next = holes.ceilingEntry(start);
            if (count <= 0 || start < 0 || end > capacity
                    || (prev != null && prev.getKey() + prev.getValue() > start)
                    || (next != null && next.getKey() < end)) {
                throw new IllegalStateException("Invalid section depth range");
            }
            if (prev != null && prev.getKey() + prev.getValue() == start) {
                start = prev.getKey();
                holes.remove(start);
            }
            if (next != null && next.getKey() == end) {
                holes.remove(end);
                end += next.getValue();
            }
            holes.put(start, end-start);
            available += count;
            return available == capacity;
        }
    }
}
