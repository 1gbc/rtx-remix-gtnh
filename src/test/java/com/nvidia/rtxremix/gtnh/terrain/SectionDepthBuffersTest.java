package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SectionDepthBuffersTest {
    @Test
    void onlyReturnsTheBufferWhenTheLastSubrangeIsFreed() {
        var slots = new SectionDepthBuffers.Ranges(42);
        assertEquals(0,slots.reserve(12));
        assertEquals(12,slots.reserve(6));
        assertEquals(18,slots.reserve(24));
        assertEquals(-1,slots.reserve(3));
        assertFalse(slots.release(0,12));
        assertFalse(slots.release(18,24));
        assertEquals(-1,slots.reserve(36));
        assertEquals(0,slots.reserve(6));
        assertFalse(slots.release(12,6));
        assertThrows(IllegalStateException.class, () -> slots.release(12,6));
        assertEquals(6,slots.reserve(36));
        assertFalse(slots.release(0,6));
        assertTrue(slots.release(6,36));
    }
}
