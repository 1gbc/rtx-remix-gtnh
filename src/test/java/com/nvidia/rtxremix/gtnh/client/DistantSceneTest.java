package com.nvidia.rtxremix.gtnh.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DistantSceneTest {
    @Test
    void autumnLeavesKeepTheirRedChannelInRemix() {
        var bytes = ByteBuffer.wrap(new byte[]{(byte) 0xd4, 0x68, 0x19, (byte) 0xff});
        assertEquals(0xffd46819, DistantScene.opaqueArgb(bytes.order(ByteOrder.LITTLE_ENDIAN).getInt()));
    }

    @Test
    void landBudgetKeepsCrossingFacesAndSquareCorners() {
        assertFalse(DistantScene.outsideLand(184, 184, -184, -172, 120));
        assertFalse(DistantScene.outsideLand(-300, -180, 170, 190, 120));
        assertTrue(DistantScene.outsideLand(-300, -185, 0, 19, 120));
        assertTrue(DistantScene.outsideLand(-1, 1, 185, 192, 120));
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
    void mergedLakeKeepsEveryStripOutsideHostChunks() {
        var pieces = new java.util.ArrayList<DistantScene.Piece>();
        DistantScene.clip(pieces, new DistantScene.Piece(0,0,320,0,320),160,160,136);
        assertEquals(4,pieces.size());
        assertEquals(320*320 - 272*272,
                pieces.stream().mapToInt(p -> (p.x1()-p.x0())*(p.z1()-p.z0())).sum());
        pieces.clear();
        DistantScene.clip(pieces, new DistantScene.Piece(0,24,296,24,296),160,160,136);
        assertTrue(pieces.isEmpty());
    }

    @Test
    void crossingVerticalFaceRetainsItsOrientation() {
        var pieces = new java.util.ArrayList<DistantScene.Piece>();
        DistantScene.clip(pieces, new DistantScene.Piece(64,100,100,290,320),160,160,136);
        assertEquals(java.util.List.of(new DistantScene.Piece(64,100,100,296,320)),pieces);
    }
}
