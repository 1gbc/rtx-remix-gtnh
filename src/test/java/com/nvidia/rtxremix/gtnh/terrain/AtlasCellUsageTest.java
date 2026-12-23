package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import java.util.BitSet;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class AtlasCellUsageTest {
    @Test
    void unchangedSubmissionsReuseTheUnionAndDroppingOrReplacingAnySectionInvalidatesIt() {
        var usage = new AtlasCellUsage();
        int[] visits = {0};
        AtlasCellUsage.Section first = target -> { visits[0]++; target.set(12345); };
        AtlasCellUsage.Section other = target -> target.set(700);
        for (int i = 0; i < 2; i++) {
            usage.beginFrame();
            usage.use(first);
            usage.use(other);
            assertTrue(usage.intersects(12345, 12345));
            assertTrue(usage.intersects(700, 700));
        }
        assertEquals(1, visits[0]);
        usage.beginFrame();
        usage.use(first);
        assertFalse(usage.intersects(700, 700));
        usage.use(other);
        assertTrue(usage.intersects(700, 700));
        usage.beginFrame();
        usage.use(other);
        usage.use(other);
        assertFalse(usage.intersects(12345, 12345));
        usage.beginFrame(); // No draw or animation requests this frame.
        usage.beginFrame();
        usage.use(first);
        assertFalse(usage.intersects(700, 700));
    }

    @Test
    void combinesOnlyTheSectionsSubmittedSinceTheLastFrameBoundary() {
        var usage = new AtlasCellUsage();
        var scratch = usage.beginSection();
        scratch.set(63);
        scratch.set(262143); // Bottom-right cell of a 16K atlas.
        var sparse = usage.finishSection(scratch);
        scratch = usage.beginSection();
        scratch.set(64, 256);
        var dense = usage.finishSection(scratch);
        usage.use(usage.finishSection(usage.beginSection()));
        assertFalse(usage.intersects(0, 262143));

        usage.use(sparse);
        usage.use(dense);
        assertTrue(usage.intersects(0, 63));
        assertTrue(usage.intersects(64, 64));
        assertTrue(usage.intersects(255, 256));
        assertFalse(usage.intersects(256, 262142));
        assertTrue(usage.intersects(262143, 262143));

        usage.beginFrame();
        usage.use(sparse);
        assertFalse(usage.intersects(64, 255));
        assertTrue(usage.intersects(63, 63));
        usage.use(dense);
        assertTrue(usage.intersects(64, 64));
        usage.beginFrame();
        assertFalse(usage.intersects(0, 262143));
    }

    @Test
    void nestedBuildsAndCancelledBuildsDoNotPolluteLaterSections() {
        var usage = new AtlasCellUsage();
        var outer = usage.beginSection();
        outer.set(17);
        var nested = usage.beginSection();
        nested.set(3000);
        usage.use(usage.finishSection(nested));
        assertTrue(usage.intersects(3000, 3000));
        assertFalse(usage.intersects(17, 17));
        usage.beginFrame();
        usage.use(usage.finishSection(outer));
        usage.beginSection().set(4000); // Abandoned before publication.
        assertTrue(usage.intersects(17, 17));
        assertFalse(usage.intersects(3000, 4000));
        assertTrue(usage.beginSection().isEmpty());
    }

    @Test
    void framesWithoutUploadsDoNotMergeAndRepeatedQueriesShareTheUnion() {
        var usage = new AtlasCellUsage();
        usage.use(bits -> fail("No animation queried this frame"));
        usage.beginFrame();
        usage.use(bits -> {
            assertFalse(bits.get(5), "Same section was merged twice");
            bits.set(5);
        });
        assertFalse(usage.intersects(0, 4));
        assertTrue(usage.intersects(5, 5));
    }

    @Test
    void snapshotsPreserveAllBitsIncludingSharedCellsAndSparseHighIndices() {
        var random = new Random(239);
        var usage = new AtlasCellUsage();
        for (int count : new int[] { 0, 1, 24, 512, 4096, 32768 }) {
            var expected = new BitSet();
            var actual = new BitSet();
            for (int section = 0; section < 12; section++) {
                var cells = usage.beginSection();
                for (int i = 0; i < count; i++) cells.set(random.nextInt(262144));
                expected.or(cells);
                var snapshot = usage.finishSection(cells);
                snapshot.addTo(actual);
                assertEquals(expected, actual);
            }
        }
    }
}
