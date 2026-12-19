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

    // --- Task A: Deterministic lifecycle, budget, chunk-crossing, empty-frame & failure tests ---

    private static byte[] makeTileData(int landQuads, int waterQuads, int x0, int x1, int z0, int z1) {
        int total = landQuads + waterQuads;
        var buf = ByteBuffer.allocate(total * 64).order(ByteOrder.LITTLE_ENDIAN);
        for (int q = 0; q < total; q++) {
            int base = q * 64;
            boolean wet = q >= landQuads;
            for (int v = 0; v < 4; v++) {
                int off = base + v * 16;
                short vx = (short) (v == 1 || v == 2 ? x1 : x0);
                short vz = (short) (v >= 2 ? z1 : z0);
                buf.putShort(off, vx);
                buf.putShort(off + 2, (short) 64);
                buf.putShort(off + 4, vz);
                buf.putInt(off + 8, wet ? 0xffe4763f : 0xff809070);
                buf.put(off + 12, (byte) (wet ? 12 : 1));
                buf.put(off + 13, (byte) 1); // UP normal
            }
        }
        return buf.array();
    }

    private static com.nvidia.rtxremix.core.SceneCamera cameraAt(double x, double y, double z) {
        var cam = new com.nvidia.rtxremix.core.SceneCamera();
        var id = new org.joml.Matrix4f();
        var proj = new org.joml.Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 256f);
        cam.update(id, proj, x, y, z);
        return cam;
    }

    private static final class RecordingWaterHost implements DistantScene.WaterHost {
        final com.nvidia.rtxremix.core.RemixMaterialStore.Material waterMat;
        final java.util.Set<Integer> liveMasks = new java.util.LinkedHashSet<>();
        int nextBuffer = 1;
        int createdMasks;
        int freedMasks;
        int posAllocs;
        int posFrees;
        boolean failNextMask;

        RecordingWaterHost(com.nvidia.rtxremix.core.RendererScene scene) {
            this.waterMat = scene.materials().create(new com.nvidia.rtxremix.MaterialInfo());
        }

        @Override
        public com.nvidia.rtxremix.core.RemixMaterialStore.Material waterMaterial(
                com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer layer) {
            return waterMat;
        }

        @Override public long distantBlend() { return 0L; }

        @Override public java.nio.FloatBuffer allocWaterPositions(int floats) {
            posAllocs++;
            return java.nio.FloatBuffer.allocate(floats);
        }

        @Override public void freeWaterPositions(java.nio.FloatBuffer positions) {
            posFrees++;
        }

        @Override
        public com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry createWaterMask(
                int x, int y, int z, java.nio.FloatBuffer positions) {
            createdMasks++;
            if (failNextMask) {
                failNextMask = false;
                throw new IllegalStateException("Simulated GL water mask OOM");
            }
            int id = nextBuffer++;
            liveMasks.add(id);
            return new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(id, positions.remaining() / 3, x, y, z);
        }

        @Override
        public void freeWaterMask(com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry mask) {
            freedMasks++;
            assertTrue(liveMasks.remove(mask.buffer()), "Double-free of water mask " + mask.buffer());
        }
    }

    @Test
    void incompleteCaptureCannotProveTheWholeDistantLayer() {
        var fake = new com.nvidia.rtxremix.core.FakeRendererScene(true);
        try (var indices = new com.nvidia.rtxremix.core.QuadIndexBuffer(ByteBuffer::allocateDirect, b -> {})) {
            var uploader = new com.nvidia.rtxremix.core.MeshUploader(indices, ByteBuffer::allocateDirect, b -> {});
            var ds = new DistantScene(fake.scene, uploader, new RecordingWaterHost(fake.scene), 100, 100);
            var cam = cameraAt(0.5, 100, 0.5);
            byte[] tile = makeTileData(4, 0, 0, 32, 0, 32);
            for (int frame = 0; frame < 4; frame++) {
                ds.begin();
                ds.capture(tile, 0, 0, 256);
                if (frame == 1) ds.capture(null, 0, 0, 0);
                if (frame == 2) ds.capture(tile, 16, 0, 256);
                assertTrue(ds.draw(cam, 8, null));
                assertEquals(frame == 0 || frame == 3, ds.submittedAll());
                assertEquals(1, ds.shownTileCount());
            }
            ds.hideAll();
            assertFalse(ds.submittedAll());
        }
    }

    @Test
    void fixedOriginTurningAndEmptyFramesKeepInstancesAndWaterMasksConsistent() {
        var fake = new com.nvidia.rtxremix.core.FakeRendererScene(true);
        try (var indices = new com.nvidia.rtxremix.core.QuadIndexBuffer(ByteBuffer::allocateDirect, b -> {})) {
            var uploader = new com.nvidia.rtxremix.core.MeshUploader(indices, ByteBuffer::allocateDirect, b -> {});
            var waterHost = new RecordingWaterHost(fake.scene);
            var ds = new DistantScene(fake.scene, uploader, waterHost, 10_000, 10_000);
            var cam = cameraAt(0.5, 100, 0.5);
            byte[] north = makeTileData(4, 2, 0, 32, 0, 32);
            byte[] south = makeTileData(3, 1, 0, 32, 0, 32);

            // Frame 1: looking north -> only north tile visible.
            ds.begin();
            ds.capture(north, 0, 0, -256);
            assertTrue(ds.draw(cam, 8, null));
            assertTrue(ds.submittedAll());
            assertEquals(1, fake.activeInstances.size());
            assertEquals(1, ds.waterMasks().size());
            assertEquals(1, ds.buildCount());
            assertEquals(6, ds.residentQuads());

            // Frame 2: turn to look south -> north hidden, south built & shown.
            ds.begin();
            ds.capture(south, 0, 0, 256);
            assertTrue(ds.draw(cam, 8, null));
            assertEquals(1, fake.activeInstances.size());
            assertEquals(1, ds.waterMasks().size());
            assertEquals(2, ds.buildCount());
            assertEquals(10, ds.residentQuads());

            // Frame 3: turn back north -> reused with 0 rebuilds, south hidden.
            ds.begin();
            ds.capture(north, 0, 0, -256);
            assertTrue(ds.draw(cam, 8, null));
            assertEquals(1, fake.activeInstances.size());
            assertEquals(1, ds.waterMasks().size());
            assertEquals(2, ds.buildCount());

            // Frame 4: empty visible frame (looking straight up at sky) -> 0 active instances, 0 water masks.
            ds.begin();
            assertFalse(ds.submittedAll());
            assertFalse(ds.draw(cam, 8, null));
            assertFalse(ds.submittedAll());
            assertEquals(0, fake.activeInstances.size());
            assertEquals(0, ds.waterMasks().size());
            assertEquals(0, ds.shownTileCount());
        }
    }

    @Test
    void crossingChunkBoundaryWhenBudgetExhaustedHidesStaleTileWithoutEagerlyRetiringIt() {
        var fake = new com.nvidia.rtxremix.core.FakeRendererScene(true);
        try (var indices = new com.nvidia.rtxremix.core.QuadIndexBuffer(ByteBuffer::allocateDirect, b -> {})) {
            var uploader = new com.nvidia.rtxremix.core.MeshUploader(indices, ByteBuffer::allocateDirect, b -> {});
            var waterHost = new RecordingWaterHost(fake.scene);
            // Budget allows 10 source quads per frame (enough for 1 tile per frame, not 2).
            var ds = new DistantScene(fake.scene, uploader, waterHost, 10_000, 10);
            // Two boundary-straddling tiles: one east (+X), one west (-X), each 10 quads (8 land + 2 water).
            byte[] east = makeTileData(8, 2, 0, 64, 0, 64);
            byte[] west = makeTileData(8, 2, 0, 64, 0, 64);

            // Frame 1 at positive chunk (x=8, z=8, radius=128): east at x=112 straddles radius=128, west at x=-176 straddles radius=128.
            var camPos = cameraAt(8.0, 100, 8.0);
            ds.begin();
            ds.capture(east, 112, 0, 0);
            ds.capture(west, -176, 0, 0);
            assertTrue(ds.draw(camPos, 8, null));
            assertEquals(1, ds.shownTileCount(), "Only 1 tile fits in 10-quad upload budget on frame 1");
            assertFalse(ds.submittedAll());

            // Frame 2 at same chunk: second tile uploads too.
            ds.begin();
            ds.capture(east, 112, 0, 0);
            ds.capture(west, -176, 0, 0);
            assertTrue(ds.draw(camPos, 8, null));
            assertTrue(ds.submittedAll());
            assertEquals(2, ds.shownTileCount());
            assertEquals(2, fake.activeInstances.size());
            assertEquals(2, ds.waterMasks().size());
            int releasesBeforeCross = ds.releaseCount();
            int masksFreedBeforeCross = waterHost.freedMasks;

            // Frame 3: cross into negative chunk (x=-8 -> cx=-8): BOTH tiles need rebuild, budget only allows 1!
            var camNeg = cameraAt(-8.0, 100, 8.0);
            ds.begin();
            ds.capture(east, 112, 0, 0);
            ds.capture(west, -176, 0, 0);
            assertTrue(ds.draw(camNeg, 8, null));

            // Critical consistency invariants:
            // 1. Stale un-rebuilt tile MUST be hidden immediately (only the 1 rebuilt tile is active & in waterMasks).
            assertEquals(1, ds.shownTileCount());
            assertEquals(1, fake.activeInstances.size(), "Stale tile must be hidden when budget prevents rebuild");
            assertEquals(1, ds.waterMasks().size(), "Stale water mask must not remain active");
            // 2. The un-rebuilt tile must NOT be eagerly retired/freed before we even have upload budget to replace it!
            assertEquals(releasesBeforeCross + 1, ds.releaseCount(),
                    "Only the tile actually replaced should be retired; budget-skipped tile must stay cached (hidden)");
            assertEquals(masksFreedBeforeCross + 1, waterHost.freedMasks,
                    "Budget-skipped tile's water mask VBO must not be destroyed prematurely");

            // Frame 4: step back to camPos before the second tile is rebuilt -> its cached mesh & mask are reused with 0 extra build!
            int buildsBeforeReturn = ds.buildCount();
            ds.begin();
            ds.capture(east, 112, 0, 0);
            ds.capture(west, -176, 0, 0);
            assertTrue(ds.draw(camPos, 8, null));
            assertEquals(2, fake.activeInstances.size());
            assertEquals(2, ds.waterMasks().size());
            assertEquals(buildsBeforeReturn + 1, ds.buildCount(),
                    "Returning to previous chunk should reuse the hidden tile without rebuilding it");
        }
    }

    @Test
    void interiorEmptyClippedTileDoesNotRebuildOrBurnBudgetOnChunkCrossing() {
        var fake = new com.nvidia.rtxremix.core.FakeRendererScene(true);
        try (var indices = new com.nvidia.rtxremix.core.QuadIndexBuffer(ByteBuffer::allocateDirect, b -> {})) {
            var uploader = new com.nvidia.rtxremix.core.MeshUploader(indices, ByteBuffer::allocateDirect, b -> {});
            var waterHost = new RecordingWaterHost(fake.scene);
            // Budget 10 quads per frame.
            var ds = new DistantScene(fake.scene, uploader, waterHost, 10_000, 10);
            // Interior tile at (0..32, 0..32) with 10 quads: strictly inside radius=128 at both x=8 and x=-8!
            byte[] interior = makeTileData(10, 0, 0, 32, 0, 32);
            // Exterior tile at (200..232, 0..32) with 6 quads.
            byte[] exterior = makeTileData(6, 0, 0, 32, 0, 32);

            // Frame 1 at x=8: interior tile clips to 0 quads.
            ds.begin();
            ds.capture(interior, 0, 0, 0);
            assertFalse(ds.draw(cameraAt(8, 100, 8), 8, null));
            assertEquals(1, ds.buildCount());

            // Frame 2: cross into negative chunk x=-8, with interior tile + new exterior tile.
            // Interior tile is STILL strictly inside radius=128 -> must NOT rebuild or burn upload budget!
            ds.begin();
            ds.capture(interior, 0, 0, 0);
            ds.capture(exterior, 200, 0, 0);
            assertTrue(ds.draw(cameraAt(-8, 100, 8), 8, null),
                    "Exterior tile must not be starved by already-empty interior tile");
            assertEquals(2, ds.buildCount(), "Interior tile must not rebuild when still strictly inside clip radius");
            assertEquals(1, fake.activeInstances.size());
        }
    }

    @Test
    void waterRepairBacksOffAndKeepsValidLandWhenUploadBudgetIsBusy() {
        var fake = new com.nvidia.rtxremix.core.FakeRendererScene(true);
        try (var indices = new com.nvidia.rtxremix.core.QuadIndexBuffer(ByteBuffer::allocateDirect, b -> {})) {
            var uploader = new com.nvidia.rtxremix.core.MeshUploader(indices, ByteBuffer::allocateDirect, b -> {});
            var host = new RecordingWaterHost(fake.scene);
            var ds = new DistantScene(fake.scene, uploader, host, 100, 4);
            var cam = cameraAt(8, 100, 8);
            byte[] mixed = makeTileData(3, 1, 0, 32, 0, 32);
            byte[] land = makeTileData(4, 0, 0, 32, 0, 32);
            for (int i = 0; i <= 91; i++) {
                if (i == 0 || i == 31) host.failNextMask = true;
                ds.begin();
                ds.capture(mixed, 256, 0, 0);
                if (i >= 30) ds.capture(land, 320, 0, 0);
                assertTrue(ds.draw(cam, 8, null));
                assertEquals(i < 30 ? 1 : 2, fake.activeInstances.size());
                assertEquals(i < 31 ? 1 : i < 91 ? 2 : 3, host.createdMasks);
                assertEquals(i < 91 ? 0 : 1, ds.waterMasks().size());
                assertEquals(i >= 91, ds.submittedAll());
                assertEquals(i < 91 ? 0 : 1, ds.releaseCount());
                fake.presentAndRelease();
            }
            ds.reset();
            assertTrue(host.liveMasks.isEmpty());
            assertEquals(host.posAllocs, host.posFrees);
        }
    }

    @Test
    void waterMaskFailureDoesNotLeakMeshOrDisableLandAndUploadFailureCleansUpForRetry() {
        var fake = new com.nvidia.rtxremix.core.FakeRendererScene(true);
        try (var indices = new com.nvidia.rtxremix.core.QuadIndexBuffer(ByteBuffer::allocateDirect, b -> {})) {
            var uploader = new com.nvidia.rtxremix.core.MeshUploader(indices, ByteBuffer::allocateDirect, b -> {});
            var waterHost = new RecordingWaterHost(fake.scene);
            var ds = new DistantScene(fake.scene, uploader, waterHost, 10_000, 10_000);
            var cam = cameraAt(8, 100, 8);
            byte[] mixed = makeTileData(4, 2, 0, 32, 0, 32);
            byte[] landOnly = makeTileData(5, 0, 0, 32, 0, 32);

            // Case 1: water mask creation throws on mixed tile -> must NOT leak mesh, must NOT corrupt resident,
            // and must NOT disable landOnly tile!
            waterHost.failNextMask = true;
            ds.begin();
            ds.capture(mixed, 256, 0, 0);
            ds.capture(landOnly, 320, 0, 0);
            assertTrue(ds.draw(cam, 8, null), "Water mask failure on one tile must not kill all DH land");
            assertFalse(ds.isFailed(), "Localized water mask failure should not permanently disable DistantScene");
            assertEquals(0, ds.waterMasks().size());
            assertTrue(waterHost.liveMasks.isEmpty());
            // Verify resident quads matches actually live meshes (no leaked quads!).
            assertTrue(ds.residentQuads() <= 9 && ds.residentQuads() >= 5,
                    "Resident quads must stay accurate after water mask failure: " + ds.residentQuads());

            // Recover at a fixed camera without a tile eviction or world reset.
            for (int i = 1; i <= 120; i++) {
                ds.begin();
                ds.capture(mixed, 256, 0, 0);
                ds.capture(landOnly, 320, 0, 0);
                assertTrue(ds.draw(cam, 8, null));
                assertEquals(i < 30 ? 0 : 1, ds.waterMasks().size());
                fake.presentAndRelease();
            }
            assertEquals(2, waterHost.createdMasks);
            assertEquals(1, waterHost.posAllocs);

            // Case 2: mesh upload failure on a new tile -> must clean up any staged water mask, keep resident accurate,
            // and allow recovery on retry without leaking handles!
            byte[] failing = makeTileData(3, 2, 0, 32, 0, 32);
            int liveMeshesBefore = fake.liveMeshes.size();
            int liveMasksBefore = waterHost.liveMasks.size();
            int residentBefore = ds.residentQuads();
            fake.failNextCreateMesh = true;
            ds.begin();
            ds.capture(failing, -320, 0, 0);
            ds.draw(cam, 8, null);
            assertEquals(liveMeshesBefore, fake.liveMeshes.size(), "Failed upload must not leak native mesh");
            assertEquals(liveMasksBefore, waterHost.liveMasks.size(), "Failed upload must not leak water mask VBO");
            assertEquals(residentBefore, ds.residentQuads(), "Failed upload must not corrupt resident quad count");

            // Retry after failure (or reset): must succeed cleanly.
            ds.reset();
            fake.scene.terrain().releaseReady();
            assertEquals(0, ds.residentQuads());
            assertTrue(waterHost.liveMasks.isEmpty());
            ds.begin();
            ds.capture(failing, -320, 0, 0);
            assertTrue(ds.draw(cam, 8, null));
            assertEquals(1, fake.activeInstances.size());
            assertEquals(1, ds.waterMasks().size());
            assertEquals(5, ds.residentQuads());
        }
    }

    @Test
    void residentCapAllowsSelfReplacementAndReleasesOverBudgetStaleTile() {
        var fake = new com.nvidia.rtxremix.core.FakeRendererScene(true);
        try (var indices = new com.nvidia.rtxremix.core.QuadIndexBuffer(ByteBuffer::allocateDirect, b -> {})) {
            var uploader = new com.nvidia.rtxremix.core.MeshUploader(indices, ByteBuffer::allocateDirect, b -> {});
            var waterHost = new RecordingWaterHost(fake.scene);
            // Cap total resident quads at 10.
            var ds = new DistantScene(fake.scene, uploader, waterHost, 10, 10_000);
            // Straddling tile at x=112 with 8 quads (radius 128 -> keeps part of the 64x64 tile).
            byte[] primary = makeTileData(6, 2, 0, 64, 0, 64);
            byte[] secondary = makeTileData(4, 0, 0, 32, 0, 32);

            // Frame 1 at x=8: primary uploads (8 quads, split pieces <= 10), secondary at x=300 (4 quads -> 8+4 > 10) waits.
            var cam1 = cameraAt(8, 100, 8);
            ds.begin();
            ds.capture(primary, 200, 0, 0);
            ds.capture(secondary, 300, 0, 0);
            assertTrue(ds.draw(cam1, 8, null));
            assertEquals(8, ds.residentQuads());
            assertEquals(1, fake.activeInstances.size());

            // Frame 2 at same chunk: secondary does NOT repeatedly rebuild while over cap.
            int buildsAtCap = ds.buildCount();
            ds.begin();
            ds.capture(primary, 200, 0, 0);
            ds.capture(secondary, 300, 0, 0);
            assertTrue(ds.draw(cam1, 8, null));
            assertEquals(buildsAtCap, ds.buildCount(), "Over-cap tile must not rebuild repeatedly at same chunk");
            assertFalse(ds.submittedAll());

            // Frame 3: change radius (chunks 8 -> 12) so primary (at x=200) must rebuild itself (still 8 quads):
            // effectiveResident = 8 - 8 = 0, 0 + 8 <= 10 -> MUST succeed replacing itself!
            ds.begin();
            ds.capture(primary, 200, 0, 0);
            assertTrue(ds.draw(cam1, 12, null));
            assertTrue(ds.submittedAll());
            assertEquals(8, ds.residentQuads());
            assertEquals(1, fake.activeInstances.size());

            // Frame 4: primary becomes invisible for >12 frames -> evicted, freeing resident budget so secondary uploads!
            for (int f = 0; f < 16; f++) {
                ds.begin();
                ds.capture(secondary, 300, 0, 0);
                ds.draw(cam1, 8, null);
            }
            assertEquals(4, ds.residentQuads());
            assertEquals(1, fake.activeInstances.size());
        }
    }

    @Test
    void highSpeedFlightBackAndForthAndResetReleasesAllHandlesAndTracksCost() {
        var fake = new com.nvidia.rtxremix.core.FakeRendererScene(true);
        try (var indices = new com.nvidia.rtxremix.core.QuadIndexBuffer(ByteBuffer::allocateDirect, b -> {})) {
            var uploader = new com.nvidia.rtxremix.core.MeshUploader(indices, ByteBuffer::allocateDirect, b -> {});
            var waterHost = new RecordingWaterHost(fake.scene);
            var ds = new DistantScene(fake.scene, uploader, waterHost, 2_000_000, 64_000);
            // Build 120 realistic DH tiles (10x12 grid, 64x64 blocks each, 200 land + 40 water quads = 240 quads/tile).
            int cols = 10, rows = 12;
            byte[][] tiles = new byte[cols * rows][];
            int[] tx = new int[cols * rows];
            int[] tz = new int[cols * rows];
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    int idx = r * cols + c;
                    tx[idx] = (c - 5) * 64;
                    tz[idx] = (r - 6) * 64;
                    tiles[idx] = makeTileData(200, 40, 0, 64, 0, 64);
                }
            }

            var noopHost = new com.nvidia.rtxremix.core.RendererScene.HostResources() {
                @Override public void finishPendingFrame() {}
                @Override public void clearSpecialEntityPlacements() {}
                @Override public void releaseEntityTextures() {}
                @Override public void resetTerrainState() { ds.reset(); }
                @Override public void releaseBlockAtlas() {}
                @Override public void releaseWaterMaterials() {}
                @Override public void closeTerrainHostResources() {}
                @Override public void clearCloudShadows() {}
                @Override public void closeCloudShadows() {}
                @Override public void resetSkyLightState() {}
                @Override public void resetWorldState() {}
                @Override public void resetWorldCoverage() {}
                @Override public void closeHostResources() {}
            };

            // Warmup 10 frames so JIT compiles hot methods before measuring.
            for (int f = 0; f < 10; f++) {
                ds.begin();
                for (int i = 0; i < tiles.length; i++) ds.capture(tiles[i], tx[i], 0, tz[i]);
                ds.draw(cameraAt(f * 16.0, 120, 0), 8, null);
                fake.presentAndRelease();
            }
            fake.scene.clearWorld(noopHost, false);
            assertEquals(0, fake.activeInstances.size());

            var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long tid = Thread.currentThread().getId();
            int allocationsBefore = waterHost.posAllocs;
            long allocBefore = bean.getThreadAllocatedBytes(tid);
            long t0 = System.nanoTime();

            // 80 flight frames: 40 chunks east, then 40 chunks west.
            for (int f = 0; f < 80; f++) {
                double ex = (f < 40 ? f : 79 - f) * 16.0 + 4.0;
                var cam = cameraAt(ex, 120, 4.0);
                ds.begin();
                for (int i = 0; i < tiles.length; i++) ds.capture(tiles[i], tx[i], 0, tz[i]);
                ds.draw(cam, 8, null);
                assertEquals(ds.shownTileCount(), fake.activeInstances.size(),
                        "Shown tiles must equal active native instances on frame " + f);
                assertTrue(waterHost.liveMasks.size() >= ds.waterMasks().size());
                fake.presentAndRelease();
            }
            long elapsedUs = (System.nanoTime() - t0) / 1000L;
            // 40 water faces split into at most 8x8 pieces, 18 floats each. From 4096 to
            // 65536 floats there are at most five allocations, independent of the number of frames.
            int flightAllocs = waterHost.posAllocs - allocationsBefore;
            assertTrue(flightAllocs > 0 && flightAllocs <= 5, "Flight allocations: " + flightAllocs);
            long allocatedKiB = (bean.getThreadAllocatedBytes(tid) - allocBefore) / 1024L;
            System.out.println("DH_FLIGHT_METRIC elapsedUs=" + elapsedUs
                    + " allocatedKiB=" + allocatedKiB
                    + " builds=" + ds.buildCount()
                    + " waterMaskAllocs=" + waterHost.createdMasks
                    + " measuredWaterPosAllocs=" + flightAllocs
                    + " waterPosAllocs=" + waterHost.posAllocs);

            // Simulate dimension switch / reload cleanup -> all native & GL handles return to 0.
            fake.scene.clearWorld(noopHost, false);
            assertEquals(0, ds.residentQuads());
            assertEquals(0, ds.cachedTileCount());
            assertTrue(waterHost.liveMasks.isEmpty(), "All water mask VBOs must be freed on reset");
            assertEquals(waterHost.posAllocs, waterHost.posFrees, "Reusable water position buffer must be freed on reset");
            assertTrue(fake.activeInstances.isEmpty(), "All native instances must be removed on reset");
            assertTrue(fake.liveMeshes.isEmpty(), "All native meshes must be destroyed on clearWorld");
        }
    }

    @Test
    void rebuildQueuePrioritizesNearestWithDeterministicTieBreakAndNoSmallWaterStarvation() {
        var fake = new com.nvidia.rtxremix.core.FakeRendererScene(true);
        try (var indices = new com.nvidia.rtxremix.core.QuadIndexBuffer(ByteBuffer::allocateDirect, b -> {})) {
            var uploader = new com.nvidia.rtxremix.core.MeshUploader(indices, ByteBuffer::allocateDirect, b -> {});
            var waterHost = new RecordingWaterHost(fake.scene);
            // Budget allows 6 quads per frame: Frame 1 builds nearWater (4) + equalDistA (4 -> 8 >= 6),
            // leaving equalDistB (4) and farLand (10) for Frame 2.
            var ds = new DistantScene(fake.scene, uploader, waterHost, 10_000, 6);
            var cam = cameraAt(8, 100, 8);
            byte[] farLand = makeTileData(10, 0, 0, 32, 0, 32);
            byte[] nearWater = makeTileData(0, 4, 0, 32, 0, 32);
            byte[] equalDistA = makeTileData(4, 0, 0, 32, 0, 32);
            byte[] equalDistB = makeTileData(0, 4, 0, 32, 0, 32);

            // Capture far land BEFORE near water -> nearest-first must still build nearWater first!
            // Both equalDistA (x=-304, center -272 -> dist 280) and equalDistB (x=256, center 288 -> dist 280) are equidistant.
            ds.begin();
            ds.capture(farLand, 512, 0, 0);
            ds.capture(equalDistB, 256, 0, 0);
            ds.capture(equalDistA, -304, 0, 0);
            ds.capture(nearWater, 160, 0, 0);
            assertTrue(ds.draw(cam, 8, null));
            assertEquals(1, ds.waterMasks().size(), "Nearest small water tile must build before farther land");
            assertEquals(2, ds.shownTileCount(), "Frame 1 builds nearWater + deterministic first equal-distance tile");

            // Next frame completes second equal-distance water tile without starving small water.
            ds.begin();
            ds.capture(farLand, 512, 0, 0);
            ds.capture(equalDistB, 256, 0, 0);
            ds.capture(equalDistA, -304, 0, 0);
            ds.capture(nearWater, 160, 0, 0);
            assertTrue(ds.draw(cam, 8, null));
            assertEquals(2, ds.waterMasks().size(), "Equal-distance small water tile must not starve");
        }
    }
}
