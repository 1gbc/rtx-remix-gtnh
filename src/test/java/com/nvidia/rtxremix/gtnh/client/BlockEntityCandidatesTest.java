package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.nvidia.rtxremix.gtnh.client.BlockEntityCandidates.Kind.*;
import static com.nvidia.rtxremix.gtnh.client.BlockEntityCandidates.outsideDispatchRange;
import static org.junit.jupiter.api.Assertions.*;

class BlockEntityCandidatesTest {
    private final BlockEntityCandidates<String> tiles = new BlockEntityCandidates<>();

    @Test
    void dispatchUsesStrictSquaredDistanceWithNoFrustumGuess() {
        assertFalse(outsideDispatchRange(Math.nextDown(4096.0), 4096));
        assertTrue(outsideDispatchRange(4096, 4096));
        assertTrue(outsideDispatchRange(4097, 4096));
        assertFalse(outsideDispatchRange(4097, 8192));
        assertFalse(outsideDispatchRange(Double.NaN, 4096));
        assertFalse(outsideDispatchRange(Double.POSITIVE_INFINITY, 4096));
        assertFalse(outsideDispatchRange(4097, Double.POSITIVE_INFINITY));
        assertFalse(outsideDispatchRange(4097, -1));
    }

    @Test
    void machineAndCulledEntriesDoNotConsumeModelCapacity() {
        tiles.collect(Collections.nCopies(300, "machine").iterator(), 1, tile -> TERRAIN_ONLY);
        assertTrue(tiles.complete());
        assertTrue(tiles.machines());
        assertFalse(tiles.needsBackground());
        assertTrue(tiles.models().isEmpty());

        tiles.collect(List.of("culled", "box", "machine").iterator(), 1, tile -> switch (tile) {
            case "culled" -> CULLED;
            case "box" -> MODEL;
            default -> TERRAIN_ONLY;
        });
        assertTrue(tiles.complete());
        assertTrue(tiles.needsBackground());
        assertEquals(List.of("box"), tiles.models());
    }

    @Test
    void unsupportedGlobalTileOrOverflowRejectsTheWholeEarlyDraw() {
        tiles.collect(List.of("machine", "global", "never").iterator(), 1, tile -> switch (tile) {
            case "machine" -> TERRAIN_ONLY;
            case "global" -> UNKNOWN;
            default -> throw new AssertionError("should have stopped");
        });
        assertFalse(tiles.complete());
        assertTrue(tiles.needsBackground());
        tiles.collect(List.of("first", "second").iterator(), 1, tile -> MODEL);
        assertFalse(tiles.complete());
        assertTrue(tiles.needsBackground());
        tiles.collect(Arrays.asList("first", null).iterator(), 1, tile -> TERRAIN_ONLY);
        assertFalse(tiles.complete());
        assertTrue(tiles.needsBackground());
    }

    @Test
    void staleOrFailedWalkCannotAuthorizeNextFrame() {
        tiles.collect(List.of("machine").iterator(), 1, tile -> TERRAIN_ONLY);
        assertFalse(tiles.needsBackground());
        assertThrows(IllegalStateException.class, () -> tiles.collect(List.of("replaced").iterator(), 1,
                tile -> { throw new IllegalStateException(); }));
        assertFalse(tiles.complete());
        assertFalse(tiles.machines());
        assertTrue(tiles.needsBackground());
        tiles.collect(List.of("box").iterator(), 1, tile -> MODEL);
        tiles.reset();
        assertTrue(tiles.models().isEmpty());
        assertTrue(tiles.needsBackground());
        tiles.collect(List.of("far").iterator(), 1, tile -> CULLED);
        assertTrue(tiles.complete());
        assertFalse(tiles.machines());
        assertFalse(tiles.needsBackground());
    }
}
