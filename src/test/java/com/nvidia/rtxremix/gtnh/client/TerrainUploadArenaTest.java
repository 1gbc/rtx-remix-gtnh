package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class TerrainUploadArenaTest {
    @Test void capacityAndLifetimeStayIndependentAcrossSurfaceAndDepthWriters() {
        var allocated = new ArrayList<ByteBuffer>();
        var freed = new ArrayList<ByteBuffer>();
        try (var arena = new TerrainUploadArena(64, n -> {
            var buffer = ByteBuffer.allocateDirect(n);
            allocated.add(buffer);
            return buffer;
        }, freed::add)) {
            var first = arena.reserve(15);
            var second = arena.reserve(48);
            assertEquals(15, first.capacity());
            first.put(0, (byte) 1);
            second.put(0, (byte) 2);
            arena.release(first);
            var spare = arena.reserve(1);
            spare.put(0, (byte) 3);
            assertEquals(2, second.get(0));
            arena.release(second);
            var next = arena.reserve(64);
            assertEquals(2, allocated.size());
            assertEquals(3, spare.get(0));
            arena.release(spare);
            arena.release(next);
            assertSame(spare, freed.get(0));
        }
        assertEquals(2, freed.size());
        assertSame(allocated.get(0), freed.get(1));
    }
}
