package com.nvidia.rtxremix.gtnh.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DistantSceneTest {
    @Test
    void waterMaskUsesClippedTopAndNativeWaterHeight() {
        var data = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 4; i++) {
            data.putShort(16*i, (short)(i == 0 || i == 3 ? 0 : 32));
            data.putShort(16*i+2, (short)64);
            data.putShort(16*i+4, (short)(i < 2 ? 0 : 64));
        }
        var piece = new DistantScene.Piece(0, 8, 16, 12, 24);
        var vertices = java.nio.FloatBuffer.allocate(18);
        DistantScene.writeWaterDepth(data, piece, vertices);
        assertEquals(0, vertices.position());
        data.put(13, (byte)1);
        DistantScene.writeWaterDepth(data, piece, vertices);
        assertEquals(18, vertices.position());
        for (int i = 0; i < 18; i += 3) {
            assertTrue(vertices.get(i) == 8 || vertices.get(i) == 16);
            assertEquals(64f - 1f/9f - 0.02f, vertices.get(i+1), 1e-5f);
            assertTrue(vertices.get(i+2) == 12 || vertices.get(i+2) == 24);
        }
    }

    @Test
    void onlyDrawnSurfaceCellsCoverTheirOwnPartOfTheRim() {
        var rim = new DistantScene.Rim();
        rim.begin(-128, 64, 128);
        long land = DistantScene.cells(java.util.List.of(
                new DistantScene.Piece(0, 0, 16, 0, 8), new DistantScene.Piece(1, 20, 20, 0, 64)), 8);
        assertEquals(3L, land);
        assertEquals(Long.MIN_VALUE, DistantScene.cells(java.util.List.of(
                new DistantScene.Piece(0, 56, 64, 56, 64)), 8));
        rim.include(0, 64, 8, land, 0L);
        rim.include(0, 0, 8, 0L, -1L);
        assertEquals(1L, rim.land);
        assertTrue(rim.water < 0);
        assertEquals(0L, rim.water & rim.land);
        rim.begin(-128, 64, 128);
        assertEquals(0L, rim.water | rim.land);
        rim.begin(-256, 64, 128);
        rim.include(0, 64, 8, -1L, -1L);
        assertEquals(0L, rim.land | rim.water);
    }

    @Test
    void autumnLeavesKeepTheirRedChannelInRemix() {
        var bytes = ByteBuffer.wrap(new byte[]{(byte) 0xd4, 0x68, 0x19, (byte) 0xff});
        assertEquals(0xffd46819, DistantScene.opaqueArgb(bytes.order(ByteOrder.LITTLE_ENDIAN).getInt()));
    }

    @Test
    void distanceSortingPrioritizesCloserTilesAndDetectsSwampWaterTint() {
        assertTrue(DistantScene.tileDistanceSq(64, 64, 64, 64, 0, 0)
                < DistantScene.tileDistanceSq(512, 512, 64, 64, 0, 0));
        // Little-endian ABGR: vanilla blue water (#3F76E4) vs swamp murky green (#617B64).
        int vanillaBlue = ByteBuffer.wrap(new byte[]{0x3f, 0x76, (byte) 0xe4, (byte) 0xff})
                .order(ByteOrder.LITTLE_ENDIAN).getInt();
        int swampGreen = ByteBuffer.wrap(new byte[]{0x61, 0x7b, 0x64, (byte) 0xff})
                .order(ByteOrder.LITTLE_ENDIAN).getInt();
        assertFalse(DistantScene.isSwampWaterColor(vanillaBlue));
        assertTrue(DistantScene.isSwampWaterColor(swampGreen));
    }

    @Test
    void snapshotDoesNotConsumeOrRetainTheUploadBuffer() {
        ByteBuffer upload = ByteBuffer.allocateDirect(72);
        upload.position(8).put(8, (byte) 63);
        var copy = DistantMeshSource.copy(upload, 4);
        assertEquals(8, upload.position());
        upload.put(8, (byte) 99);
        assertEquals(63, copy[0]);
        assertNull(DistantMeshSource.copy(upload, 3));
        assertNull(DistantMeshSource.copy(upload, 8));
        assertNull(DistantMeshSource.copy(upload, Integer.MAX_VALUE));
    }

    @Test
    void circularClipKeepsDiagonalCornersAndExcludesInterior() {
        var pieces = new java.util.ArrayList<DistantScene.Piece>();
        // Square corner at (24..40, 24..40) relative to center (160, 160): distance ~170 > 136 -> kept whole!
        DistantScene.clip(pieces, new DistantScene.Piece(0, 24, 40, 24, 40), 160, 160, 136);
        assertEquals(java.util.List.of(new DistantScene.Piece(0, 24, 40, 24, 40)), pieces);

        // Interior tile strictly inside radius 136 (max corner distance = sqrt(80^2 + 80^2) = 113 < 136) -> clipped out!
        pieces.clear();
        DistantScene.clip(pieces, new DistantScene.Piece(0, 80, 240, 80, 240), 160, 160, 136);
        assertTrue(pieces.isEmpty());

        // Merged lake covering full 320x320 retains area outside circle of radius 136 (~320^2 - pi*136^2 = 44293).
        pieces.clear();
        DistantScene.clip(pieces, new DistantScene.Piece(0, 0, 320, 0, 320), 160, 160, 136);
        int keptArea = pieces.stream().mapToInt(p -> (p.x1() - p.x0()) * (p.z1() - p.z0())).sum();
        int expectedCircleHole = (int) Math.round(320.0 * 320.0 - Math.PI * 136.0 * 136.0);
        assertTrue(Math.abs(keptArea - expectedCircleHole) < 1200,
                "Expected kept area near " + expectedCircleHole + ", got " + keptArea);
    }

    @Test
    void crossingVerticalFaceRetainsItsOrientation() {
        var pieces = new java.util.ArrayList<DistantScene.Piece>();
        // Vertical X-aligned face at x=100 (dx=60 from center 160), z=270..320 (dz=110..160).
        // Circle boundary at dx=60 is dz = sqrt(136^2 - 60^2) = 122.05 -> z = 282.05.
        DistantScene.clip(pieces, new DistantScene.Piece(64, 100, 100, 270, 320), 160, 160, 136);
        assertFalse(pieces.isEmpty());
        for (var piece : pieces) {
            assertEquals(64, piece.base());
            assertEquals(100, piece.x0());
            assertEquals(100, piece.x1());
            assertTrue(piece.z0() >= 278 && piece.z1() <= 320);
        }
        assertEquals(320, pieces.stream().mapToInt(DistantScene.Piece::z1).max().orElse(0));
    }
}
