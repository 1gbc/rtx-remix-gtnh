package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SectionTransitionTest {
    @Test
    void lastUploadFadesWithoutEvictingOffscreenGlass() {
        var grid = new SectionColorCoverage();
        grid.reset(0, 0, true);
        grid.mark(0, 32, 16, false);
        assertTrue(grid.needsPreview());
        assertFalse(grid.keepResidentGlass(0, 32, 16));
        assertTrue(grid.keepResidentGlass(-16, 32, 16));
        for (int frame = 0; frame < 3; frame++) {
            grid.reset(0, 0, false);
            grid.mark(0, 32, 16, true);
            assertTrue(grid.keepResidentGlass(0, 32, 16));
            assertEquals(frame == 0, grid.needsPreview());
            assertEquals(frame < 2, grid.transitioning());
        }
        grid.clear();
        assertFalse(grid.keepResidentGlass(-16, 32, 16));
    }

    @Test
    void crossingTheOriginKeepsTheCorrectWorldCellAndThenExpires() {
        var grid = new SectionColorCoverage();
        grid.reset(-1, 17, true);
        grid.mark(-16,240,16,false);
        assertTrue(grid.waiting(-16,240,16));
        for (int mask : new int[]{0x8000, 0x80000000, 0}) {
            grid.reset(1, -1, true);
            grid.mark(-16,240,16,true);
            int slot = (1-grid.firstZ())*SectionColorCoverage.SIZE-1-grid.firstX();
            assertEquals(mask,grid.columns()[slot*2+1]);
            assertTrue(grid.ready(-16,240,16));
            assertFalse(grid.waiting(-16,240,16));
        }
        grid.clear();
        assertFalse(grid.ready(-16,240,16));
    }
}
