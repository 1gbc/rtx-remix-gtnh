package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OffscreenResizeWindowTest {
    @Test
    void aRefusedResizeIsRetriedAndARevertIsNotLost() {
        var size = new OffscreenResizeWindow.Size(1280, 720);
        assertFalse(size.request(1280, 720, 0));
        assertFalse(size.request(0, 0, 0));
        assertTrue(size.request(1600, 900, 0));
        size.failed(1600, 900, 40);
        assertFalse(size.request(1600, 900, 1_000));
        assertTrue(size.request(1600, 900, 1_000_000_040L));
        // SetWindowSize can succeed while SyncWindow times out. The old size is no longer certain.
        assertTrue(size.request(1280, 720, 1_001));
        size.confirm(1280, 720);
        assertFalse(size.request(1280, 720, 1_002));
        assertTrue(size.request(1600, 900, 1_003));
    }
}
