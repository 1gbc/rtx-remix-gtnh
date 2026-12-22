package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasOffFrustumScheduler.SectionInspector;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasOffFrustumScheduler.UpdateKind;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CeleritasOffFrustumSchedulerTest {
    private enum TestUpdate {
        REBUILD,
        INITIAL_BUILD,
        SORT,
        IMPORTANT_SORT,
        IMPORTANT_REBUILD
    }

    private static final class FakeSection {
        final int x, y, z;
        final boolean visible;
        boolean disposed;
        boolean inFlight;
        TestUpdate pending;
        int lastSubmittedId = -1;

        FakeSection(int x, int y, int z, TestUpdate pending, boolean visible) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.pending = pending;
            this.visible = visible;
        }
    }

    private static final SectionInspector<FakeSection> INSPECTOR = new SectionInspector<>() {
        @Override
        public boolean isDisposed(FakeSection s) { return s.disposed; }

        @Override
        public boolean isBuildInFlight(FakeSection s) { return s.inFlight; }

        @Override
        public UpdateKind pendingBuildKind(FakeSection s) {
            if (s.pending == TestUpdate.REBUILD) return UpdateKind.REBUILD;
            if (s.pending == TestUpdate.INITIAL_BUILD) return UpdateKind.INITIAL_BUILD;
            return null;
        }

        @Override
        public long squaredDistanceFromBlockCenter(FakeSection s, int camX, int camY, int camZ) {
            long dx = ((long) s.x << 4) + 8 - camX;
            long dy = ((long) s.y << 4) + 8 - camY;
            long dz = ((long) s.z << 4) + 8 - camZ;
            return dx * dx + dy * dy + dz * dz;
        }

        @Override
        public long positionKey(FakeSection s) {
            return (((long) s.x & 0x3FFFFFL) << 42) | (((long) s.z & 0x3FFFFFL) << 20) | ((long) s.y & 0xFFFFFL);
        }
    };

    private static final class Harness {
        final Map<Long, FakeSection> loaded = new HashMap<>();
        final EnumMap<UpdateKind, ArrayDeque<FakeSection>> stockQueues = new EnumMap<>(UpdateKind.class);
        final List<FakeSection> submitted = new ArrayList<>();
        final List<UpdateKind> submittedKinds = new ArrayList<>();
        int nextBuildId;
        int remainingBudget;

        Harness(int budget) {
            this.remainingBudget = budget;
            for (var kind : UpdateKind.values()) {
                stockQueues.put(kind, new ArrayDeque<>());
            }
        }

        FakeSection put(int x, int y, int z, TestUpdate pending, boolean visible) {
            var section = new FakeSection(x, y, z, pending, visible);
            loaded.put(INSPECTOR.positionKey(section), section);
            return section;
        }

        FakeSection findOffFrustum(int x, int y, int z) {
            long key = (((long) x & 0x3FFFFFL) << 42) | (((long) z & 0x3FFFFFL) << 20) | ((long) y & 0xFFFFFL);
            var section = loaded.get(key);
            return section == null || section.visible ? null : section;
        }

        boolean canOffer() { return remainingBudget > 0; }

        void dispatch(UpdateKind kind, List<FakeSection> candidates) {
            var queue = stockQueues.get(kind);
            if (!queue.isEmpty()) return;
            try {
                for (var s : candidates) {
                    if (!s.disposed && !s.inFlight && INSPECTOR.pendingBuildKind(s) == kind) {
                        queue.add(s);
                    }
                }
                if (queue.isEmpty()) return;
                int buildId = ++nextBuildId;
                while (!queue.isEmpty() && canOffer()) {
                    var s = queue.remove();
                    if (s.disposed || INSPECTOR.pendingBuildKind(s) != kind) continue;
                    remainingBudget--;
                    s.inFlight = true;
                    s.lastSubmittedId = buildId;
                    s.pending = null;
                    submitted.add(s);
                    submittedKinds.add(kind);
                }
            } finally {
                queue.clear();
            }
        }
    }

    @Test
    void workerQueueKeepsNormalJobsAheadOfCloserSupplementalJobs() {
        long distantVisiblePriority = 1_048_576L;
        long closeSupplementalPriority = CeleritasOffFrustumScheduler.supplementalPriority(16);
        assertTrue(distantVisiblePriority < closeSupplementalPriority);
        assertTrue(closeSupplementalPriority < CeleritasOffFrustumScheduler.supplementalPriority(1024));
        assertEquals(Long.MAX_VALUE, CeleritasOffFrustumScheduler.supplementalPriority(Long.MAX_VALUE));
    }

    @Test
    void sharesMaxQueuePerFrameAcrossRebuildAndInitialBuildAndRespectsCollectorBudget() {
        var scheduler = new CeleritasOffFrustumScheduler<FakeSection>(2, 1, 64, 3);
        var harness = new Harness(5);
        var r1 = harness.put(0, 4, 0, TestUpdate.REBUILD, false);
        var i1 = harness.put(1, 4, 0, TestUpdate.INITIAL_BUILD, false);
        var r2 = harness.put(-1, 4, 0, TestUpdate.REBUILD, false);
        var i2 = harness.put(0, 4, 1, TestUpdate.INITIAL_BUILD, false);

        scheduler.beginFrame(false);
        // Simulate visible tasks consuming 2 of 5 collector slots before off-frustum runs.
        harness.remainingBudget -= 2;
        scheduler.afterVisibleInitialBuild(false, true, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR, harness::canOffer, harness::dispatch);
        scheduler.endFrame();

        assertEquals(3, harness.submitted.size());
        assertEquals(List.of(UpdateKind.REBUILD, UpdateKind.REBUILD, UpdateKind.INITIAL_BUILD), harness.submittedKinds);
        assertTrue(harness.submitted.contains(r1));
        assertTrue(harness.submitted.contains(r2));
        assertTrue(harness.submitted.contains(i1) || harness.submitted.contains(i2));
        assertEquals(0, harness.remainingBudget);
    }

    @Test
    void emptyVisibleQueuesStageAndDispatchThroughStockOrder() {
        var scheduler = new CeleritasOffFrustumScheduler<FakeSection>(2, 1, 64, 4);
        var harness = new Harness(4);
        var nearInitial = harness.put(0, 4, 1, TestUpdate.INITIAL_BUILD, false);
        var nearRebuild = harness.put(1, 4, 0, TestUpdate.REBUILD, false);

        scheduler.beginFrame(false);
        assertTrue(scheduler.prepareWhenVisibleQueuesEmpty(false, true, 4, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR));
        scheduler.afterVisibleInitialBuild(false, true, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR, harness::canOffer, harness::dispatch);
        scheduler.endFrame();

        assertEquals(List.of(nearRebuild, nearInitial), harness.submitted);
        assertEquals(List.of(UpdateKind.REBUILD, UpdateKind.INITIAL_BUILD), harness.submittedKinds);
        assertTrue(harness.stockQueues.get(UpdateKind.REBUILD).isEmpty());
        assertTrue(harness.stockQueues.get(UpdateKind.INITIAL_BUILD).isEmpty());
    }

    @Test
    void skipsShadowPassUpdateImmediatelyAndResetsCursorWhenCapturePaused() {
        var scheduler = new CeleritasOffFrustumScheduler<FakeSection>(4, 2, 32, 2);
        var harness = new Harness(4);
        harness.put(0, 4, 0, TestUpdate.REBUILD, false);

        scheduler.beginFrame(false);
        scheduler.afterVisibleInitialBuild(false, true, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR, harness::canOffer, harness::dispatch);
        scheduler.endFrame();
        int cursorAfterWork = scheduler.scanCursorForTest();
        assertTrue(cursorAfterWork > 0);

        // Shadow pass must not submit or disturb main cursor.
        harness.put(1, 4, 0, TestUpdate.REBUILD, false);
        scheduler.beginFrame(false);
        assertFalse(scheduler.prepareWhenVisibleQueuesEmpty(true, true, 4, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR));
        scheduler.endFrame();
        assertEquals(cursorAfterWork, scheduler.scanCursorForTest());

        // updateImmediately must skip.
        scheduler.beginFrame(true);
        assertFalse(scheduler.prepareWhenVisibleQueuesEmpty(false, true, 4, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR));
        scheduler.endFrame();

        // Reload pending / RTX off (captureActive=false) must skip and reset cursor to 0.
        scheduler.beginFrame(false);
        assertFalse(scheduler.prepareWhenVisibleQueuesEmpty(false, false, 4, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR));
        scheduler.endFrame();
        assertEquals(0, scheduler.scanCursorForTest());
        assertEquals(1, harness.submitted.size());
    }

    @Test
    void skipsUnloadedDisposedInFlightVisibleAndNonBuildUpdates() {
        var scheduler = new CeleritasOffFrustumScheduler<FakeSection>(2, 1, 64, 8);
        var harness = new Harness(8);
        var disposed = harness.put(0, 4, 0, TestUpdate.REBUILD, false);
        disposed.disposed = true;
        var inFlight = harness.put(1, 4, 0, TestUpdate.REBUILD, false);
        inFlight.inFlight = true;
        var visible = harness.put(-1, 4, 0, TestUpdate.REBUILD, true);
        var sort = harness.put(0, 4, 1, TestUpdate.SORT, false);
        var impSort = harness.put(0, 4, -1, TestUpdate.IMPORTANT_SORT, false);
        var impRebuild = harness.put(1, 4, 1, TestUpdate.IMPORTANT_REBUILD, false);
        var eligible = harness.put(-1, 4, -1, TestUpdate.INITIAL_BUILD, false);

        scheduler.beginFrame(false);
        scheduler.afterVisibleInitialBuild(false, true, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR, harness::canOffer, harness::dispatch);
        scheduler.endFrame();

        assertEquals(List.of(eligible), harness.submitted);
        assertEquals(TestUpdate.REBUILD, visible.pending);
        assertEquals(TestUpdate.SORT, sort.pending);
        assertEquals(TestUpdate.IMPORTANT_SORT, impSort.pending);
        assertEquals(TestUpdate.IMPORTANT_REBUILD, impRebuild.pending);
        assertEquals(-1, inFlight.lastSubmittedId);
    }

    @Test
    void exhaustedCollectorLeavesUnconsumedCandidatesUntouchedAndClearsQueue() {
        var scheduler = new CeleritasOffFrustumScheduler<FakeSection>(2, 1, 64, 4);
        var harness = new Harness(1);
        var first = harness.put(0, 4, 0, TestUpdate.REBUILD, false);
        var second = harness.put(1, 4, 0, TestUpdate.REBUILD, false);

        scheduler.beginFrame(false);
        scheduler.afterVisibleInitialBuild(false, true, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR, harness::canOffer, harness::dispatch);
        scheduler.endFrame();

        assertEquals(List.of(first), harness.submitted);
        assertEquals(TestUpdate.REBUILD, second.pending);
        assertFalse(second.inFlight);
        assertTrue(harness.stockQueues.get(UpdateKind.REBUILD).isEmpty());

        // Collector with 0 remaining budget must not dispatch at all.
        scheduler.beginFrame(false);
        scheduler.afterVisibleInitialBuild(false, true, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR, harness::canOffer, harness::dispatch);
        scheduler.endFrame();
        assertEquals(1, harness.submitted.size());
        assertEquals(TestUpdate.REBUILD, second.pending);
    }

    @Test
    void rotatingCursorAdvancesWithoutStarvingInitialBuildAndResetsOnCameraWindowMove() {
        var scheduler = new CeleritasOffFrustumScheduler<FakeSection>(2, 1, 64, 2);
        var harness = new Harness(10);
        harness.put(0, 4, 0, TestUpdate.REBUILD, false);
        harness.put(1, 4, 0, TestUpdate.REBUILD, false);
        var farInitial = harness.put(2, 4, 0, TestUpdate.INITIAL_BUILD, false);
        var outOfRange = harness.put(4, 4, 0, TestUpdate.INITIAL_BUILD, false);

        // Frame 1 hits maxQueuePerFrame=2 on the two nearest rebuilds and advances cursor.
        scheduler.beginFrame(false);
        scheduler.afterVisibleInitialBuild(false, true, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR, harness::canOffer, harness::dispatch);
        scheduler.endFrame();
        assertEquals(2, harness.submitted.size());

        // Frame 2 continues from rotating cursor and picks up farInitial; outOfRange stays untouched.
        scheduler.beginFrame(false);
        scheduler.afterVisibleInitialBuild(false, true, true, 8, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR, harness::canOffer, harness::dispatch);
        scheduler.endFrame();
        assertTrue(harness.submitted.contains(farInitial));
        assertFalse(harness.submitted.contains(outOfRange));

        // Camera moves so outOfRange enters window; cursor resets to nearest-first and picks it up.
        scheduler.beginFrame(false);
        scheduler.afterVisibleInitialBuild(false, true, true, 64, 72, 8, 8, 0, 16,
                harness::findOffFrustum, INSPECTOR, harness::canOffer, harness::dispatch);
        scheduler.endFrame();
        assertTrue(harness.submitted.contains(outOfRange));
    }

    @Test
    void aTurnNeverDropsTheInRangeHorizonAndHostDrawsStillWinOutsideIt() {
        var inRange = new TerrainSection(-240, 80, 16, new Object(), () -> false);
        var outside = new TerrainSection(-272, 80, 16, new Object(), () -> false);
        for (boolean visible : List.of(true, false)) {
            var range = CeleritasTerrainCoverage.residentRange(
                    (x, y, z) -> x >= -16 && y == 5 && z == 1,
                    (x, y, z) -> {
                        assertEquals(-17, x, "in-range sections never query the visibility graph");
                        return visible;
                    });
            assertTrue(range.test(inRange));
            assertEquals(visible, range.test(outside));
        }
    }
}
