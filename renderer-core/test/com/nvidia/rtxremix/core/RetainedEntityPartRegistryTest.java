package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class RetainedEntityPartRegistryTest {
    @Test
    void keepsVisibleSlotsAndRetiresSlotsAbsentFromTheNextFrame() {
        var retired = new ArrayList<String>();
        var registry = new RetainedEntityPartRegistry<Object, String>(retired::add);
        var owner = new Object();

        registry.beginFrame();
        registry.retain(owner, 0, () -> "lid");
        registry.retain(owner, 1, () -> "latch");
        registry.endFrame();

        registry.beginFrame();
        assertEquals("lid", registry.retain(owner, 0, () -> fail("visible part was recreated")));
        registry.endFrame();
        assertEquals(List.of("latch"), retired);

        registry.clear();
        registry.clear();
        assertEquals(List.of("latch", "lid"), retired);
    }

    @Test
    void aReplacementOwnerAtTheSamePositionCannotReuseTheOldNativePart() {
        record Owner(int x) {}
        var retired = new ArrayList<String>();
        var registry = new RetainedEntityPartRegistry<Owner, String>(retired::add);
        var oldOwner = new Owner(1);
        var replacement = new Owner(1);

        registry.beginFrame();
        registry.retain(oldOwner, 0, () -> "old");
        registry.endFrame();

        registry.beginFrame();
        assertEquals("replacement", registry.retain(replacement, 0, () -> "replacement"));
        registry.endFrame();
        assertEquals(List.of("old"), retired);
    }

    @Test
    void aFailedFrameRetirementLeavesOnlyThatPartForWorldCleanup() {
        var retired = new ArrayList<String>();
        var failure = new IllegalStateException("remove failed");
        var failLidOnce = new AtomicBoolean(true);
        var registry = new RetainedEntityPartRegistry<Object, String>(part -> {
            if (part.equals("lid") && failLidOnce.getAndSet(false)) throw failure;
            retired.add(part);
        });
        var owner = new Object();
        registry.beginFrame();
        registry.retain(owner, 0, () -> "lid");
        registry.retain(owner, 1, () -> "latch");
        registry.endFrame();

        registry.beginFrame();
        assertSame(failure, assertThrows(IllegalStateException.class, registry::endFrame));
        assertEquals(List.of("latch"), retired);

        registry.clear();
        registry.clear();
        assertEquals(List.of("latch", "lid"), retired);
    }

    @Test
    void worldCleanupReportsAllFailedRemovalsAndReleasesIndependentParts() {
        var retired = new ArrayList<String>();
        var failures = new ArrayList<Throwable>();
        var registry = new RetainedEntityPartRegistry<Object, String>(part -> {
            if (part.equals("lid")) {
                var error = new UnsatisfiedLinkError("remove lid failed");
                failures.add(error);
                throw error;
            }
            if (part.equals("body")) {
                var error = new IllegalStateException("remove body failed");
                failures.add(error);
                throw error;
            }
            retired.add(part);
        });
        var owner = new Object();
        registry.beginFrame();
        registry.retain(owner, 0, () -> "lid");
        registry.retain(owner, 1, () -> "body");
        registry.retain(owner, 2, () -> "latch");

        var failure = assertThrows(Throwable.class, registry::clear);
        assertEquals(2, failures.size());
        assertSame(failures.get(0), failure);
        assertArrayEquals(new Throwable[]{failures.get(1)}, failure.getSuppressed());
        assertEquals(List.of("latch"), retired);
    }

    @Test
    void handlesSparseAndDenseSlotsTogether() {
        var retired = new ArrayList<String>();
        var registry = new RetainedEntityPartRegistry<Object, String>(retired::add);
        var owner = new Object();

        registry.beginFrame();
        assertEquals("zero", registry.retain(owner, 0, () -> "zero"));
        assertEquals("sparse", registry.retain(owner, 512, () -> "sparse"));
        assertEquals("neg", registry.retain(owner, -3, () -> "neg"));
        registry.endFrame();

        registry.beginFrame();
        assertEquals("sparse", registry.retain(owner, 512, () -> fail("sparse part recreated")));
        registry.endFrame();
        assertEquals(List.of("zero", "neg"), retired);

        registry.clear();
        assertEquals(List.of("zero", "neg", "sparse"), retired);
    }
}
