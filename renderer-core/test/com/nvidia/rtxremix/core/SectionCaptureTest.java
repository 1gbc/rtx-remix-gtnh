package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class SectionCaptureTest {
    @Test
    void streamingProtectsTheNearRingThenPrioritizesMissingVisibleGeometry() {
        try (var capture = new SectionCapture<Integer>(true, UnaryOperator.identity(), s -> s.x() == 112)) {
            for (int x : List.of(64, 112, 16, 80, 96, 128, 144)) {
                capture.accept(section(x), 1, 8, 8, () -> List.of(x));
            }
            var split = new ArrayList<Integer>();
            capture.upload(8, 8, 8, () -> true, surfaces -> {
                split.addAll(surfaces);
                return surfaces;
            }, (snapshot, surfaces) -> fail("workers are not polled until the next upload"));
            assertEquals(List.of(16, 112, 64), split.subList(0, 3));
            assertTrue(split.size() > 4);
        }
    }

    @Test
    void streamingFitsANormalBurstWithoutForcingHostRebuilds() {
        try (var capture = new SectionCapture<Integer>(true, UnaryOperator.identity(), s -> false)) {
            for (int i = 0; i < 1200; i++) capture.accept(section(i * 16), 1, 8192, 16384, () -> List.of(1));
            assertEquals(1200, capture.pendingCount());
            assertEquals(0, capture.deferredCount());
        }
    }

    @Test
    void equallyDistantSectionsUseTheSameKeyOrderRegardlessOfArrivalOrder() {
        for (boolean async : List.of(false, true)) {
            for (int first : List.of(0, 16)) {
                try (var capture = new SectionCapture<Integer>(async, UnaryOperator.identity())) {
                    for (int x : List.of(first, 16 - first)) {
                        capture.accept(section(x), 1, 8, 8, () -> List.of(x));
                    }
                    var split = new ArrayList<Integer>();
                    capture.upload(16, 8, 8, () -> true, surfaces -> {
                        split.addAll(surfaces);
                        return surfaces;
                    }, (snapshot, surfaces) -> {});
                    assertEquals(List.of(0, 16), split);
                }
            }
        }
    }

    @Test
    void dropsUnspentCandidatesWhenTheUploadBudgetEndsAndTheCameraMoves() {
        try (var capture = new SectionCapture<Integer>(false, UnaryOperator.identity())) {
            for (int i = 0; i < 768; i++) {
                int value = i;
                capture.accept(section(16 * i), 1, 8, 8, () -> List.of(value));
            }
            var uploaded = new ArrayList<Integer>();
            capture.upload(8, 8, 8, () -> uploaded.size() < 1, UnaryOperator.identity(),
                    (snapshot, surfaces) -> uploaded.addAll(surfaces));
            capture.beginFrame();
            capture.upload(16 * 767 + 8, 8, 8, () -> true, UnaryOperator.identity(),
                    (snapshot, surfaces) -> uploaded.addAll(surfaces));
            assertEquals(List.of(0, 767, 766, 765, 764), uploaded);
            assertEquals(763, capture.pendingCount());
        }
    }

    @Test
    void reprioritizesAfterACallbackReplacesQueuedWorkAndAddsANearerSection() {
        try (var capture = new SectionCapture<Integer>(false, UnaryOperator.identity())) {
            for (int i = 1; i <= 5; i++) {
                int x = i * 16;
                capture.accept(section(x), 1, 8, 8, () -> List.of(x));
            }
            var uploaded = new ArrayList<Integer>();
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(), (snapshot, surfaces) -> {
                uploaded.addAll(surfaces);
                if (uploaded.size() == 1) {
                    capture.accept(section(32), 2, 16, 8, () -> List.of(33));
                    capture.accept(section(0), 1, 8, 8, () -> List.of(0));
                }
            });
            assertEquals(List.of(16, 0, 33, 48), uploaded);
            assertEquals(16, capture.pendingBytes());
        }
    }

    @Test
    void uploadChoosesReadyJobsAtTheNewCameraWithoutWaitingForTheWorker() throws Exception {
        var waiting = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var capture = new SectionCapture<Integer>(true, value -> {
            if (value == 3) {
                waiting.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Worker blocked");
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
            return value;
        })) {
            for (int i = 0; i < 8; i++) {
                int value = i;
                capture.accept(section(16 * i), 1, 8, 8, () -> List.of(value));
            }
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(), (s, v) -> fail());
            assertTrue(waiting.await(3, TimeUnit.SECONDS));
            capture.accept(section(16), 2, 16, 8, () -> List.of(11));
            var uploaded = new ArrayList<Integer>();
            var split = new ArrayList<Integer>();
            capture.beginFrame();
            capture.upload(120, 8, 8, () -> true, v -> {
                split.addAll(v);
                return v;
            }, (s, v) -> uploaded.addAll(v));
            assertEquals(List.of(2, 0), uploaded);
            assertEquals(List.of(7, 6, 5, 4), split);
            assertEquals(5, capture.preparingCount());
            assertEquals(6, capture.pendingCount());
            assertEquals(56, capture.pendingBytes());
        } finally {
            release.countDown();
        }
    }

    @Test
    void reservesBudgetBeforeCopyAndRecapturesOnlyWhenUploadCanProgress() {
        try (var capture = new SectionCapture<Integer>(true, UnaryOperator.identity())) {
            var near = section(0);
            var far = section(16);
            capture.accept(near, 1, 96L << 20, 16, () -> List.of(1));
            capture.accept(far, 5, 16, 16, () -> fail("Overflow must not copy vertex buffers"));
            assertTrue(capture.hasNewerBuild(far, 4));
            assertFalse(capture.hasNewerBuild(section(16), 4));
            assertEquals(1, capture.pendingCount());
            assertEquals(1, capture.deferredCount());

            capture.drainRecaptures(true, value -> fail("Pending capture has not drained"));
            capture.clear();
            assertEquals(0, capture.pendingBytes());
            assertEquals(0, capture.deferredCount());
        }
    }

    @Test
    void uploadsNearestFirstAndRetainsSnapshotWhenPublicationFails() {
        try (var capture = new SectionCapture<Integer>(false, UnaryOperator.identity())) {
            for (int i = 4; i >= 0; i--) {
                int index = i;
                capture.accept(section(i * 16), 1, 16, 16, () -> List.of(index));
            }
            var disposed = new TerrainSection(96, 0, 0, new Object(), () -> true);
            capture.accept(disposed, 1, 16, 16, () -> List.of(6));
            capture.pruneDisposed();
            assertThrows(IllegalStateException.class, () -> capture.upload(8, 8, 8, () -> true,
                    UnaryOperator.identity(), (snapshot, surfaces) -> { throw new IllegalStateException("GPU error"); }));
            assertEquals(5, capture.pendingCount());
            assertEquals(80, capture.pendingBytes());

            var uploaded = new ArrayList<Integer>();
            capture.beginFrame();
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(),
                    (snapshot, surfaces) -> uploaded.addAll(surfaces));
            assertEquals(List.of(0, 1, 2, 3), uploaded);
            assertEquals(1, capture.pendingCount());
            assertEquals(16, capture.pendingBytes());
        }
    }

    @Test
    void coverageAndPublicationShareTheUploadBudget() {
        try (var capture = new SectionCapture<Integer>(false, UnaryOperator.identity())) {
            capture.beginFrame();
            var uploaded = new ArrayList<Integer>();
            for (int i = 0; i < 2; i++) {
                int index = i;
                capture.accept(section(i * 16), 1, 16, 16, () -> List.of(index));
            }
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(), (snapshot, surfaces) -> uploaded.addAll(surfaces));
            assertEquals(List.of(0, 1), uploaded);

            for (int i = 2; i < 7; i++) {
                int index = i;
                capture.accept(section(i * 16), 1, 16, 16, () -> List.of(index));
            }
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(), (snapshot, surfaces) -> uploaded.addAll(surfaces));
            assertEquals(List.of(0, 1, 2, 3), uploaded);
            assertEquals(3, capture.pendingCount());

            capture.beginFrame();
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(), (snapshot, surfaces) -> uploaded.addAll(surfaces));
            assertEquals(List.of(0, 1, 2, 3, 4, 5, 6), uploaded);
            assertEquals(0, capture.pendingCount());
        }
    }

    @Test
    void repeatedPreparationOnlyQueuesFourSectionsInTheSameFrame() {
        try (var capture = new SectionCapture<Integer>(true, UnaryOperator.identity())) {
            for (int i = 0; i < 6; i++) capture.accept(section(i * 16), 1, 16, 16, () -> List.of(1));
            capture.beginFrame();
            capture.upload(8, 8, 8, () -> false, UnaryOperator.identity(), (snapshot, surfaces) -> fail("Upload disabled"));
            capture.upload(8, 8, 8, () -> false, UnaryOperator.identity(), (snapshot, surfaces) -> fail("Upload disabled"));
            assertEquals(4, capture.preparingCount());

            capture.beginFrame();
            capture.upload(8, 8, 8, () -> false, UnaryOperator.identity(), (snapshot, surfaces) -> fail("Upload disabled"));
            assertEquals(6, capture.preparingCount());
        }
    }

    @Test
    void deferredRecapturesShareTheFrameBudget() {
        var pressure = new TerrainCapturePressure();
        for (int i = 0; i < 6; i++) pressure.defer(section(i * 16), 1);
        var rebuilt = new ArrayList<TerrainSection>();
        pressure.beginFrame();
        pressure.drain(0, 0, true, rebuilt::add);
        pressure.drain(0, 0, true, rebuilt::add);
        assertEquals(4, rebuilt.size());
        assertEquals(2, pressure.size());

        pressure.beginFrame();
        pressure.drain(0, 0, true, rebuilt::add);
        assertEquals(6, rebuilt.size());
        assertEquals(0, pressure.size());
    }

    private static TerrainSection section(int x) {
        return new TerrainSection(x, 0, 0, new Object(), () -> false);
    }
}
