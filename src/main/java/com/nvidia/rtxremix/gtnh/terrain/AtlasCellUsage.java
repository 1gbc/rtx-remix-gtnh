package com.nvidia.rtxremix.gtnh.terrain;

import java.util.ArrayList;
import java.util.BitSet;

/** Animation ticks query the last terrain submission on the render thread. */
final class AtlasCellUsage {
    @FunctionalInterface
    interface Section {
        void addTo(BitSet target);
    }

    private static final Section EMPTY = target -> {};
    // Prefer bulk OR unless each indexed write saves at least a cache line of mask reads.
    private static final int WORDS_PER_INDEX = 8;
    private final ArrayList<Section> sections = new ArrayList<>();
    private final BitSet inUse = new BitSet();
    private int submitted, merged;
    private BitSet scratch;

    BitSet beginSection() {
        // A nested upload must never overwrite a section that is still being built.
        if (scratch == null) return new BitSet();
        var cells = scratch;
        scratch = null;
        cells.clear();
        return cells;
    }

    Section finishSection(BitSet cells) {
        scratch = cells;
        if (cells.isEmpty()) return EMPTY;
        // A single high UV can stretch a 16K atlas mask to 4096 words. Keep dense masks on BitSet.or.
        int words = (cells.length() + Long.SIZE - 1) / Long.SIZE;
        int count = cells.cardinality();
        if (count <= words / WORDS_PER_INDEX) {
            int[] indices = new int[count];
            int index = 0;
            for (int cell = cells.nextSetBit(0); cell >= 0; cell = cells.nextSetBit(cell + 1)) {
                indices[index++] = cell;
            }
            return target -> {
                for (int cell : indices) target.set(cell);
            };
        }
        // BitSet.clone() can trim the source and make the next upload grow our scratch array again.
        var dense = new BitSet(cells.length());
        dense.or(cells);
        return target -> target.or(dense);
    }

    void beginFrame() {
        if (submitted < sections.size()) {
            sections.subList(submitted, sections.size()).clear();
            if (submitted < merged) invalidate();
        }
        submitted = 0;
    }

    void use(Section cells) {
        if (cells == EMPTY) return;
        // Each snapshot is immutable. The same resident sequence can keep its union even
        // as the camera moves. A replaced snapshot invalidates the affected prefix.
        if (submitted == sections.size()) sections.add(cells);
        else if (sections.get(submitted) != cells) {
            if (submitted < merged) invalidate();
            sections.set(submitted, cells);
        }
        submitted++;
    }

    private void invalidate() {
        merged = 0;
        inUse.clear();
    }

    boolean intersects(int first, int last) {
        if (submitted < merged) invalidate();
        while (merged < submitted) {
            sections.get(merged).addTo(inUse);
            merged++;
        }
        if (first == last) return inUse.get(first);
        int used = inUse.nextSetBit(first);
        return used >= 0 && used <= last;
    }
}
