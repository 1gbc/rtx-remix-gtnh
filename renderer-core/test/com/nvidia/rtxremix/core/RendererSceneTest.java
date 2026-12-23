package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.Transform;
import org.junit.jupiter.api.Test;
import org.joml.Matrix4f;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class RendererSceneTest {
    @Test
    void onlyTheTiledSurfaceEnablesUvBoundsAtTheNativeMeshBoundary() {
        var fixture = new Fixture(false);
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, ignored -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, ignored -> {});
            var tiled = new MeshUploader.Source(4, false, vertices -> {
                for (int i = 0; i < 4; i++) {
                    vertices.putInt(i * HardcodedVertex.STRIDE + 40, HardcodedVertex.packHalf2x16(.25f, .5f));
                }
                return new MeshUploader.WrittenSurface(4, fixture.material, MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS);
            });
            var plain = new MeshUploader.Source(4, false, vertices -> new MeshUploader.WrittenSurface(4, fixture.material));
            var upload = uploader.upload(fixture.scene.terrain(), List.of(plain, tiled, plain),
                    MeshUploader.DepthWinding.REVERSED, ignored -> fail("No depth geometry requested"));
            assertEquals(List.of(0, MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS, 0), fixture.surfaceFlags);
            upload.mesh().discard();
        }
    }

    @Test
    void sceneClearsEntityPlacementsAndReleasesMeshesBeforeReloadingHostTextures() {
        var fixture = new Fixture(false);
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, memory -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, memory -> {});
            var submitter = fixture.scene.<String>attachEntities(uploader);
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            var owner = new Object();
            var pose = new Matrix4f();
            submitter.capture(owner, "texture", geometry, pose, 0, 0);
            submitter.publish(ignored -> true, key -> new RemixEntitySubmitter.SurfaceBinding(
                    fixture.scene.entityMaterials().create(new MaterialInfo()), 0), 0, 0);

            fixture.scene.clearWorld(fixture, false);
            assertEquals(List.of("create", "add", "finish frame", "remove"), fixture.calls);

            submitter.capture(owner, "texture", geometry, pose, 0, 0);
            submitter.publish(ignored -> true, key -> fail("World clear retains reusable meshes"), 0, 0);
            fixture.scene.reloadResources(fixture);
            assertEquals(List.of("add", "finish frame", "remove", "destroy mesh", "destroy material",
                    "release entity textures"), fixture.calls.subList(4, fixture.calls.size()));

            submitter.capture(owner, "texture", geometry, pose, 0, 0);
            assertEquals(1, submitter.publish(ignored -> true, key -> new RemixEntitySubmitter.SurfaceBinding(
                    fixture.scene.entityMaterials().create(new MaterialInfo()), 0), 0, 0));
            assertEquals(List.of("create", "add"), fixture.calls.subList(10, fixture.calls.size()));
            fixture.scene.close(fixture);
        }
    }

    @Test
    void suspensionReleasesEntityMaterialsBeforeClosingTheirSharedBlockAtlas() {
        var fixture = new Fixture(false);
        fixture.blockAtlas = fixture.scene.textures().createFromFile("block atlas");
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, memory -> {})) {
            var submitter = fixture.scene.<String>attachEntities(new MeshUploader(indices, ByteBuffer::allocateDirect,
                    memory -> {}));
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            submitter.capture(new Object(), "block atlas", geometry, new Matrix4f(), 0, 0);
            assertEquals(1, submitter.publish(ignored -> true, key -> new RemixEntitySubmitter.SurfaceBinding(
                    fixture.scene.entityMaterials().create(MaterialInfo.builder().albedoTexture(fixture.blockAtlas).build()),
                    0), 0, 0));
            assertThrows(IllegalStateException.class, () -> fixture.scene.textures().destroy(fixture.blockAtlas));

            fixture.scene.clearWorld(fixture, true);
            assertEquals(List.of("create", "add", "finish frame", "remove", "destroy mesh", "destroy material",
                    "release entity textures", "destroy texture"), fixture.calls);
        }
    }

    @Test
    void itemAtlasRestitchReleasesItsEntityReferencesAndKeepsTerrainMesh() {
        var fixture = new Fixture(false);
        var terrainMesh = fixture.createMesh();
        fixture.itemAtlas = fixture.scene.textures().createFromFile("item atlas");
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, memory -> {})) {
            var submitter = fixture.scene.<String>attachEntities(new MeshUploader(indices, ByteBuffer::allocateDirect,
                    memory -> {}));
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            submitter.capture(new Object(), "item atlas", geometry, new Matrix4f(), 0, 0);
            assertEquals(1, submitter.publish(ignored -> true, key -> new RemixEntitySubmitter.SurfaceBinding(
                    fixture.scene.entityMaterials().create(MaterialInfo.builder().albedoTexture(fixture.itemAtlas).build()),
                    0), 0, 0));

            fixture.scene.reloadEntityResources(fixture);

            assertEquals(List.of("create", "create", "add", "finish frame", "remove", "destroy mesh", "destroy material",
                    "release entity textures", "destroy texture"), fixture.calls);
            assertTrue(terrainMesh.available());
            assertEquals(0, fixture.itemAtlas);
            fixture.scene.close(fixture);
        }
    }

    @Test
    void chunksDropInFlightUploadAfterSceneReloadAndKeepTheNewCapture() {
        var fixture = new Fixture(false);
        var events = new ArrayList<String>();
        var section = new TerrainSection(0, 0, 0, new Object(), () -> false);
        class TerrainHost implements ChunkManager.Host<String, String, String, String> {
            ChunkManager<String, String, String, String> manager;

            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public TerrainSectionMeshes<String, String> buildSection(String frame, TerrainSection current,
                    List<String> surfaces) {
                if (frame.equals("old atlas")) {
                    fixture.scene.reloadTerrain(() -> events.add("release old atlas"));
                    manager.accept(section, 2, 10, 20, () -> List.of("fresh"));
                }
                var depth = surfaces.get(0);
                return new TerrainSectionMeshes<>(new TerrainSectionMeshes.Layer<>(fixture.createMesh(), depth),
                        null, null, depth);
            }
            @Override public void requestRebuild(String frame, TerrainSection current) { fail("No backpressure"); }
            @Override public void releaseDepth(String depth) { events.add("release " + depth); }
            @Override public void sectionChanged(String previous, String replacement) { events.add("publish " + replacement); }
        }
        var host = new TerrainHost();
        var manager = fixture.scene.attachTerrain(host, false, value -> value);
        host.manager = manager;

        manager.accept(section, 1, 10, 20, () -> List.of("stale"));
        assertFalse(manager.update("old atlas", 0, 0, 0));
        assertEquals(0, manager.residentCount());
        assertEquals(1, manager.captureStatus().pending());

        assertTrue(manager.update("new atlas", 0, 0, 0));
        assertEquals(1, manager.residentCount());
        assertEquals(0, manager.captureStatus().pending());
        fixture.scene.clearTerrain();
        assertEquals(List.of("release old atlas", "release stale", "publish fresh", "release fresh"), events);
        assertEquals(List.of("create", "destroy mesh", "create", "destroy mesh"), fixture.calls);
    }

    @Test
    void chunksDiscardAnUploadSupersededByANewerSnapshotBeforePublication() {
        var fixture = new Fixture(false);
        var events = new ArrayList<String>();
        var section = new TerrainSection(0, 0, 0, new Object(), () -> false, true);
        class TerrainHost implements ChunkManager.Host<String, String, String, String> {
            ChunkManager<String, String, String, String> manager;

            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public TerrainSectionMeshes<String, String> buildSection(String frame, TerrainSection current,
                    List<String> surfaces) {
                var depth = surfaces.get(0);
                var assets = new TerrainSectionMeshes<>(new TerrainSectionMeshes.Layer<>(fixture.createMesh(), depth),
                        null, null, depth);
                if (depth.equals("stale")) {
                    manager.accept(section, 2, 10, 20, () -> List.of("current"));
                }
                return assets;
            }
            @Override public void requestRebuild(String frame, TerrainSection current) { fail("No backpressure"); }
            @Override public void releaseDepth(String depth) { events.add("release " + depth); }
            @Override public void sectionChanged(String previous, String replacement) { events.add("publish " + replacement); }
        }

        var host = new TerrainHost();
        var manager = fixture.scene.attachTerrain(host, false, value -> value);
        host.manager = manager;
        manager.accept(section, 1, 10, 20, () -> List.of("stale"));

        assertTrue(manager.update("world", 0, 0, 0));
        assertEquals(List.of("release stale", "publish current"), events);
        assertEquals(List.of("create", "destroy mesh", "create"), fixture.calls);
        assertFalse(manager.coversOpaque(0, 0, 0, section.owner(), 1));
        assertTrue(manager.coversOpaque(0, 0, 0, section.owner(), 2));
        assertFalse(manager.coversOpaqueWithoutOptics(0, 0, 0, section.owner(), 1));
        assertEquals(ChunkManager.OpaqueStatus.INCOMPLETE, manager.opaqueStatus(0, 0, 0, section.owner(), 1));
        assertEquals(ChunkManager.OpaqueStatus.OPAQUE_ONLY, manager.opaqueStatus(0, 0, 0, section.owner(), 2));
        assertEquals(ChunkManager.OpaqueStatus.INCOMPLETE, manager.opaqueStatus(0, 0, 0, new Object(), 2));
        assertTrue(manager.coversOpaqueWithoutOptics(0, 0, 0, section.owner(), 2));
        assertFalse(manager.coversOpaqueWithoutOptics(0, 0, 0, new Object(), 2));
        assertEquals(0, manager.captureStatus().pending());
        fixture.scene.clearTerrain();
    }


    @Test
    void regionPlacementUsesTheSceneOriginAndRetiresAllLayersBeforeNativeMeshRelease() {
        var fixture = new Fixture(true);
        var disposed = new AtomicBoolean();
        var section = new TerrainSection(160, 64, -48, new Object(), disposed::get, true, true);
        var translucentBuild = new TerrainSection.Build(160, 64, -48, section.owner(), 1);
        var releasedDepth = new ArrayList<String>();
        var manager = fixture.scene.attachTerrain(new ChunkManager.Host<String, String, String, String>() {
            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public TerrainSectionMeshes<String, String> buildSection(String frame, TerrainSection current,
                    List<String> surfaces) {
                return new TerrainSectionMeshes<>(
                        new TerrainSectionMeshes.Layer<>(fixture.createMesh(), "machine depth"),
                        new TerrainSectionMeshes.Layer<>(fixture.createMesh(), "leaf depth"),
                        new TerrainSectionMeshes.Layer<>(fixture.createMesh(), "water depth"), "glass depth", "section data");
            }
            @Override public void requestRebuild(String frame, TerrainSection current) { fail("No backpressure"); }
            @Override public void releaseDepth(String depth) { releasedDepth.add(depth); }
            @Override public void sectionChanged(String previous, String replacement) {}
        }, false, value -> value);
        manager.accept(section, 1, 1, 1, () -> List.of("vertices"));
        assertFalse(manager.coversTranslucent(translucentBuild));
        assertFalse(manager.coversOpaque(160, 64, -48, section.owner(), 1));
        assertTrue(manager.update("world", 32, 72, -40));
        assertTrue(manager.coversOpaque(160, 64, -48, section.owner(), 1));
        assertTrue(manager.coversTranslucent(translucentBuild));
        assertFalse(manager.coversTranslucent(new TerrainSection.Build(160, 64, -48, section.owner(), 2)));
        var translucentGeometry = new ArrayList<String>();
        assertFalse(manager.collectTranslucentGeometry(List.of(translucentBuild,
                new TerrainSection.Build(160, 64, -48, section.owner(), 2)),
                translucentGeometry::add, translucentGeometry::add));
        assertTrue(translucentGeometry.isEmpty());
        assertTrue(manager.collectTranslucentGeometry(List.of(translucentBuild),
                translucentGeometry::add, translucentGeometry::add));
        assertEquals(List.of("water depth", "glass depth"), translucentGeometry);
        translucentGeometry.clear();
        var unresolved = new ArrayList<TerrainSection.Build>();
        var newer = new TerrainSection.Build(160, 64, -48, section.owner(), 2);
        var missing = new TerrainSection.Build(176, 64, -48, new Object(), 1);
        assertTrue(manager.collectTranslucentGeometry(List.of(newer, translucentBuild, missing),
                translucentGeometry::add, translucentGeometry::add, translucentGeometry::add, unresolved::add));
        assertEquals(List.of("water depth", "glass depth"), translucentGeometry);
        assertEquals(List.of(newer, missing), unresolved);
        assertFalse(manager.coversOpaque(160, 64, -48, section.owner(), 2));
        assertFalse(manager.coversOpaque(160, 64, -48, section.owner(), 0));
        assertFalse(manager.coversOpaque(160, 64, -48, new Object(), 1));
        assertFalse(manager.coversOpaque(144, 64, -48, section.owner(), 1));
        var far = new ChunkManager.DrawState(32, 72, -40, 128, -64, true, true, 17, 29);
        assertEquals(3, manager.draw(far, (metadata, usesAtlas, machines, leaves, water) -> {
            assertEquals("section data", metadata);
            assertTrue(usesAtlas);
            assertEquals("machine depth", machines);
            assertEquals("leaf depth", leaves);
            assertEquals("water depth", water);
        }));
        assertEquals(List.of(new Placement(32, 64, 16, 0, 17), new Placement(32, 64, 16, 0, 29),
                new Placement(32, 64, 16, InstanceCategoryBit.ANIMATED_WATER, 0)), fixture.placements);
        assertEquals(136, manager.submittedDistance());

        var near = new ChunkManager.DrawState(110, 72, -40, 256, -64, false, true, 17, 29);
        assertEquals(2, manager.draw(near, (metadata, usesAtlas, machines, leaves, water) -> {
            assertNull(leaves);
            assertNull(water);
        }));
        assertEquals(List.of(new Placement(-96, 64, 16, 0, 17), new Placement(-96, 64, 16, 0, 17)),
                fixture.placements.subList(3, 5));
        assertEquals("remove", fixture.calls.get(fixture.calls.size() - 1));

        disposed.set(true);
        assertFalse(manager.coversOpaque(160, 64, -48, section.owner(), 1));
        assertFalse(manager.coversTranslucent(translucentBuild));
        manager.update("world", 110, 72, -40);
        assertEquals(0, manager.residentCount());
        assertEquals(List.of("machine depth", "water depth", "leaf depth", "glass depth"), releasedDepth);
        assertEquals(3, fixture.scene.terrain().retirementCount());
        assertFalse(fixture.calls.contains("destroy mesh"));
        fixture.scene.terrain().framePresented();
        manager.beginFrame();
        manager.update("world", 110, 72, -40);
        assertEquals(0, fixture.scene.terrain().retirementCount());
        assertEquals(3, fixture.calls.stream().filter("destroy mesh"::equals).count());
    }

    @Test
    void submitsPhysicalGlassBesideWaterWithIndependentCategoriesAndCoverage() {
        var fixture = new Fixture(true);
        var section = new TerrainSection(16, 0, 0, new Object(), () -> false, false, true);
        var build = new TerrainSection.Build(16, 0, 0, section.owner(), 1);
        var releasedDepth = new ArrayList<String>();
        var manager = fixture.scene.attachTerrain(new ChunkManager.Host<String, String, String, String>() {
            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public TerrainSectionMeshes<String, String> buildSection(String frame, TerrainSection current,
                    List<String> surfaces) {
                return new TerrainSectionMeshes<>(null, null,
                        new TerrainSectionMeshes.Layer<>(fixture.createMesh(), "water"),
                        new TerrainSectionMeshes.Layer<>(fixture.createMesh(), "glass"),
                        frame.equals("mixed") ? "host" : null, null);
            }
            @Override public void requestRebuild(String frame, TerrainSection current) { fail("No backpressure"); }
            @Override public void releaseDepth(String depth) { releasedDepth.add(depth); }
            @Override public void sectionChanged(String before, String after) {}
        }, false, value -> value);
        manager.accept(section, 1, 1, 1, () -> List.of("vertices"));
        assertTrue(manager.update("mixed", 0, 0, 0));
        var masks = new ArrayList<String>();
        assertFalse(manager.ownsTranslucentColor(List.of(build), true, true));
        assertEquals(ChunkManager.TranslucentCoverage.HOST_MATERIAL, manager.translucentCoverage(List.of(build), true, true));
        assertTrue(manager.collectTranslucentGeometry(List.of(build), depth -> masks.add("water " + depth),
                depth -> masks.add("glass " + depth), depth -> masks.add("fallback " + depth)));
        assertEquals(List.of("water water", "glass glass", "fallback host"), masks);
        assertEquals(2, manager.draw(new ChunkManager.DrawState(0, 0, 0, 0, 0, true, true, false, 0, 0),
                (metadata, atlas, opaque, leaves, water) -> assertTrue(atlas)));
        assertEquals(List.of(new Placement(16, 0, 0, InstanceCategoryBit.ANIMATED_WATER, 0),
                new Placement(16, 0, 0, 0, 0)), fixture.placements);
        assertEquals(0, manager.draw(new ChunkManager.DrawState(0, 0, 0, 0, 0, false, false, false, 0, 0),
                (metadata, atlas, opaque, leaves, water) -> assertFalse(atlas)));
        assertEquals(List.of("remove", "remove"), fixture.calls.subList(4, 6));
        fixture.scene.clearTerrain();
        assertEquals(List.of("water", "glass", "host"), releasedDepth);

        manager.accept(section, 2, 1, 1, () -> List.of("vertices"));
        assertTrue(manager.update("physical", 0, 0, 0));
        var current = new TerrainSection.Build(16, 0, 0, section.owner(), 2);
        assertTrue(manager.ownsTranslucentColor(List.of(current), true, true));
        assertEquals(ChunkManager.TranslucentCoverage.OWNED, manager.translucentCoverage(List.of(current), true, true));
        assertEquals(ChunkManager.TranslucentCoverage.UNAVAILABLE, manager.translucentCoverage(List.of(build), true, true));
        assertEquals(ChunkManager.TranslucentCoverage.DISABLED, manager.translucentCoverage(List.of(current), true, false));
        assertEquals(ChunkManager.TranslucentCoverage.NO_DRAWS, manager.translucentCoverage(null, true, true));
        assertFalse(manager.ownsTranslucentColor(List.of(), true, true));
        assertFalse(manager.ownsTranslucentColor(List.of(current, build), true, true));
        assertFalse(manager.ownsTranslucentColor(List.of(current), false, true));
        assertFalse(manager.ownsTranslucentColor(List.of(current), true, false));
        assertFalse(manager.ownsTranslucentColor(List.of(new TerrainSection.Build(16, 0, 0, new Object(), 2)), true, true));
    }

    @Test
    void clearGlassUsesItsCutoutForTerrainPreviewAndItsVolumeForTheFinalScene() {
        var fixture = new Fixture(true);
        var section = new TerrainSection(16, 0, 0, new Object(), () -> false, true, false);
        var releasedDepth = new ArrayList<String>();
        var manager = fixture.scene.attachTerrain(new ChunkManager.Host<String, String, String, String>() {
            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public TerrainSectionMeshes<String, String> buildSection(String frame, TerrainSection current,
                    List<String> surfaces) {
                var clear = new TerrainSectionMeshes.ClearGlass<>(new TerrainSectionMeshes.Layer<String>(fixture.createMesh(), null),
                        new TerrainSectionMeshes.Layer<>(fixture.createMesh(), "clear"));
                return new TerrainSectionMeshes<>(null, null, null, null, clear, null, null);
            }
            @Override public void requestRebuild(String frame, TerrainSection current) { fail("No backpressure"); }
            @Override public void releaseDepth(String depth) { releasedDepth.add(depth); }
            @Override public void sectionChanged(String before, String after) {}
        }, false, value -> value);
        manager.accept(section, 1, 1, 1, () -> List.of("vertices"));
        assertTrue(manager.update("world", 0, 0, 0));
        assertTrue(manager.coversOpaque(16, 0, 0, section.owner(), 1));
        assertFalse(manager.coversOpaqueWithoutOptics(16, 0, 0, section.owner(), 1));
        assertEquals(ChunkManager.OpaqueStatus.WITH_OPTICS, manager.opaqueStatus(16, 0, 0, section.owner(), 1));
        assertFalse(manager.coversOpaque(16, 0, 0, section.owner(), 2));
        var preview = new ChunkManager.DrawState(0, 0, 0, 0, 0, false, false, false, false, 23, 0);
        var full = new ChunkManager.DrawState(0, 0, 0, 0, 0, false, false, true, false, 23, 0);
        var depths = new ArrayList<String>();
        ChunkManager.SubmittedSection<String, String> submitted = (data, usesAtlas, opaque, leaf, water) -> assertTrue(usesAtlas);
        assertEquals(1, manager.draw(preview, submitted, depths::add));
        assertTrue(depths.isEmpty());
        assertEquals(1, manager.draw(full, submitted, depths::add));
        assertEquals(List.of("clear"), depths);
        assertEquals(1, manager.draw(preview, submitted, depths::add));
        assertEquals(List.of(new Placement(16, 0, 0, 0, 23), new Placement(16, 0, 0, 0, 0),
                new Placement(16, 0, 0, 0, 23)), fixture.placements);
        assertEquals(List.of("create", "create", "add", "remove", "add", "remove", "add"), fixture.calls);
        fixture.calls.clear();
        assertEquals(0, manager.draw(full, null,
                resident -> manager.coversOpaque(resident.x(), resident.y(), resident.z(), section.owner(), 2),
                (data, atlas, opaque, leaf, water) -> assertFalse(atlas), depth -> fail("Stale glass mask")));
        assertEquals(1, manager.draw(full, null, resident -> resident == section, submitted, depths::add));
        assertEquals(List.of("remove", "add"), fixture.calls);
        assertEquals(List.of("clear", "clear"), depths);
        fixture.scene.clearTerrain();
        assertEquals(List.of("clear"), releasedDepth);
    }

    @Test
    void drawsTerrainDecalWithItsBaseAndRetiresBothOnSectionUnload() {
        var fixture = new Fixture(true);
        var disposed = new java.util.concurrent.atomic.AtomicBoolean();
        var section = new TerrainSection(16, 0, 0, new Object(), disposed::get, true, false);
        var host = new ChunkManager.Host<String, String, String, String>() {
            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public TerrainSectionMeshes<String, String> buildSection(String frame, TerrainSection current,
                    List<String> surfaces) {
                return new TerrainSectionMeshes<>(new TerrainSectionMeshes.Layer<>(fixture.createMesh(), null),
                        new TerrainSectionMeshes.Layer<>(fixture.createMesh(), null), null, null, null, null, null,
                        "section data");
            }
            @Override public void requestRebuild(String frame, TerrainSection current) { fail("No backpressure"); }
            @Override public void releaseDepth(String depth) { fail("Decal uses underlying opaque depth"); }
            @Override public void sectionChanged(String before, String after) {}
        };
        var manager = fixture.scene.attachTerrain(host, false, value -> value);
        manager.accept(section, 1, 1, 1, () -> List.of("vertices"));
        var view = new ChunkManager.DrawState(0, 0, 0, 0, 0, false, false, false, false, 23, 0, 41);
        assertTrue(manager.update("world", 0, 0, 0));
        assertTrue(manager.coversOpaque(16, 0, 0, section.owner(), 1));
        assertEquals(2, manager.draw(view, (data, usesAtlas, opaque, leaves, water) -> assertTrue(usesAtlas)));
        assertEquals(List.of(new Placement(16, 0, 0, 0, 23),
                new Placement(16, 0, 0, InstanceCategoryBit.DECAL_STATIC, 41)), fixture.placements);

        disposed.set(true);
        assertTrue(manager.update("world", 0, 0, 0));
        assertFalse(manager.coversOpaque(16, 0, 0, section.owner(), 1));
        assertEquals(ChunkManager.OpaqueStatus.INCOMPLETE, manager.opaqueStatus(16, 0, 0, section.owner(), 1));
        assertEquals(0, manager.draw(view, (data, usesAtlas, opaque, leaves, water) -> fail("Disposed section")));
        assertEquals(List.of("create", "create", "add", "add", "remove", "remove"), fixture.calls);
    }

    @Test
    void distanceExitHidesAllTerrainInstancesBeforeTheHostDisposesTheSection() {
        var fixture = new Fixture(true);
        var disposed = new java.util.concurrent.atomic.AtomicBoolean();
        var inRange = new java.util.concurrent.atomic.AtomicBoolean(true);
        var section = new TerrainSection(160, 64, -16, new Object(), disposed::get, true, false);
        var releasedDepth = new ArrayList<String>();
        var host = new ChunkManager.Host<String, String, String, String>() {
            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public TerrainSectionMeshes<String, String> buildSection(String frame, TerrainSection current,
                    List<String> surfaces) {
                return new TerrainSectionMeshes<>(layer("opaque"), layer("decal"), layer("leaves"), layer("water"),
                        layer("glass"), new TerrainSectionMeshes.ClearGlass<>(layer("frame"), layer("clear")),
                        null, "section");
            }
            private TerrainSectionMeshes.Layer<String> layer(String depth) {
                return new TerrainSectionMeshes.Layer<>(fixture.createMesh(), depth);
            }
            @Override public void requestRebuild(String frame, TerrainSection current) { fail("Unexpected rebuild"); }
            @Override public void releaseDepth(String depth) { releasedDepth.add(depth); }
            @Override public void sectionChanged(String before, String after) {}
        };
        var manager = fixture.scene.attachTerrain(host, false, value -> value);
        manager.accept(section, 1, 1, 1, () -> List.of("vertices"));
        assertTrue(manager.update("world", 0, 64, 0));
        var view = new ChunkManager.DrawState(0, 64, 0, 0, 0, true, true, true, true, 23, 0, 41);
        var color = new ArrayList<String>();
        ChunkManager.SubmittedSection<String, String> submitted = (data, usesAtlas, opaque, leaves, water) -> {
            assertEquals(inRange.get(), usesAtlas);
            if (opaque != null) color.add(opaque);
            if (leaves != null) color.add(leaves);
            if (water != null) color.add(water);
        };
        assertEquals(6, manager.draw(view, ignored -> inRange.get(), submitted, color::add));
        var initialColor = List.copyOf(color);
        assertEquals(List.of("clear", "opaque", "leaves", "water"), initialColor);

        color.clear();
        fixture.calls.clear();
        inRange.set(false);
        assertEquals(0, manager.draw(view, ignored -> inRange.get(), submitted, color::add));
        assertEquals(0, manager.draw(view, ignored -> inRange.get(), submitted, color::add));
        assertEquals(java.util.Collections.nCopies(6, "remove"), fixture.calls);
        assertTrue(color.isEmpty());
        assertTrue(releasedDepth.isEmpty());
        assertEquals(0, manager.submittedDistance());

        fixture.calls.clear();
        inRange.set(true);
        assertEquals(6, manager.draw(view, ignored -> inRange.get(), submitted, color::add));
        assertEquals(java.util.Collections.nCopies(6, "add"), fixture.calls);
        assertEquals(initialColor, color);

        disposed.set(true);
        assertTrue(manager.update("world", 0, 64, 0));
        assertEquals(0, manager.draw(view, ignored -> inRange.get(), submitted, color::add));
        assertEquals(7, releasedDepth.size());
    }

    @Test
    void retainedMeshKeepsMaterialThroughPresentationAndUpdatesOnlyWhenNeeded() {
        var fixture = new Fixture(true);
        var mesh = fixture.createMesh();
        var transform = new Transform();
        mesh.show(transform, 0, 10, 0, 0);
        mesh.show(transform, 0, 10, 0, 0);
        mesh.show(transform, 0, 10, 256, 0);
        mesh.show(transform, 0, 20, 256, 0);
        mesh.hide();
        mesh.show(transform, 0, 20, 256, 0);
        mesh.retire();
        mesh.retire();

        assertFalse(mesh.available());
        assertTrue(fixture.scene.terrain().needsRetirementFrame());
        fixture.scene.terrain().releaseReady();
        assertThrows(IllegalStateException.class, fixture.material::close);
        assertEquals(List.of("create", "add", "update", "update", "remove", "add", "remove"), fixture.calls);

        fixture.scene.terrain().framePresented();
        fixture.scene.terrain().releaseReady();
        fixture.material.close();
        assertEquals(List.of("create", "add", "update", "update", "remove", "add", "remove", "destroy mesh",
                "destroy material"), fixture.calls);
    }

    @Test
    void worldClearPreservesMaterialsAndAtlasReloadReleasesThemBeforeTextures() {
        var fixture = new Fixture(false);
        var mesh = fixture.createMesh();
        mesh.show(new Transform(), 0, 0, 0, 0);
        mesh.show(new Transform(), 0, 0, 0, 0);
        fixture.scene.clearTerrain();
        fixture.createMesh();
        fixture.scene.reloadTerrain(() -> {
            fixture.material.close();
            fixture.calls.add("destroy atlas");
        });
        assertEquals(List.of("create", "draw", "draw", "destroy mesh", "create", "destroy mesh",
                "destroy material", "destroy atlas"), fixture.calls);
    }

    @Test
    void failedMeshDestructionKeepsMaterialsLiveUntilRetried() {
        var fixture = new Fixture(true);
        fixture.createMesh().retire();
        fixture.failDestroy = true;
        assertThrows(IllegalStateException.class, () -> fixture.scene.reloadTerrain(fixture.material::close));
        assertThrows(IllegalStateException.class, fixture.material::close);
        assertEquals(1, fixture.scene.terrain().retirementCount());

        fixture.failDestroy = false;
        fixture.scene.closeTerrain(() -> fixture.calls.add("destroy atlas"), () -> fixture.calls.add("destroy water"));
        assertEquals(0, fixture.scene.terrain().retirementCount());
        assertEquals(List.of("create", "destroy mesh", "destroy mesh", "destroy material", "destroy atlas",
                "destroy water"), fixture.calls);
    }

    @Test
    void ownsTranslucentSectionOnlyWhenLiveNativeOpticsHaveNoFallback() {
        var fixture = new Fixture(false);
        var owner = new Object();
        var section = new TerrainSection(16, 64, 32, owner, () -> false, true, true);
        var withFallback = new TerrainSection(32, 64, 32, owner, () -> false, true, true);
        var manager = fixture.scene.attachTerrain(new ChunkManager.Host<String, String, String, String>() {
            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public TerrainSectionMeshes<String, String> buildSection(String frame, TerrainSection s,
                    List<String> surfaces) {
                var water = new TerrainSectionMeshes.Layer<>(fixture.createMesh(), "water-depth");
                var fallback = s == withFallback ? "fallback-depth" : null;
                return new TerrainSectionMeshes<>(null, null, null, water, null, null, fallback, "meta");
            }
            @Override public void requestRebuild(String frame, TerrainSection s) {}
            @Override public void releaseDepth(String depth) {}
            @Override public void sectionChanged(String previous, String replacement) {}
        }, false, surface -> surface);

        manager.accept(section, 7, 16, 16, () -> List.of("water"));
        manager.accept(withFallback, 7, 16, 16, () -> List.of("water+fallback"));
        assertTrue(manager.update("frame", 0, 0, 0));

        assertTrue(manager.ownsTranslucentSection(16, 64, 32, owner, 7, true, true));
        assertFalse(manager.ownsTranslucentSection(16, 64, 32, owner, 7, false, true),
                "water disabled must not claim ownership of a water section");
        assertFalse(manager.ownsTranslucentSection(16, 64, 32, owner, 8, true, true),
                "stale build version must not claim ownership");
        assertFalse(manager.ownsTranslucentSection(32, 64, 32, owner, 7, true, true),
                "section with host translucent fallback must keep host sorting");
        fixture.scene.close(fixture);
    }

    @Test
    void unpublishedMeshCanBeDiscardedWithoutWaitingForAFrame() {
        var fixture = new Fixture(true);
        fixture.createMesh().discard();
        assertFalse(fixture.scene.terrain().needsRetirementFrame());
        fixture.material.close();
        assertThrows(IllegalArgumentException.class, fixture::createMesh);
        assertEquals(List.of("create", "destroy mesh", "destroy material"), fixture.calls);
    }

    private static final class Fixture implements RemixMeshStore.Backend, RendererScene.HostResources {
        List<Integer> surfaceFlags;
        final List<String> calls = new ArrayList<>();
        final List<Placement> placements = new ArrayList<>();
        final RendererScene scene;
        final RemixMaterialStore.Material material;
        boolean failDestroy;
        long blockAtlas;
        long itemAtlas;

        Fixture(boolean retained) {
            var textures = new RemixTextureStore(info -> 20, path -> 20, handle -> calls.add("destroy texture"));
            var materials = new RemixMaterialStore(info -> 1, handle -> calls.add("destroy material"), textures);
            var terrainLights = new RemixLightStore(null, 1, info -> 1, handle -> {}, handle -> {});
            var skyLights = new RemixLightStore(null, 2, info -> 2, handle -> {}, handle -> {});
            scene = new RendererScene(materials, this, retained, terrainLights, skyLights, patch -> {});
            material = materials.create(new MaterialInfo());
        }

        RemixMeshStore.Mesh createMesh() {
            var mesh = new MeshInfo(2);
            mesh.surfaces = new MeshInfoSurfaceTriangles[]{new MeshInfoSurfaceTriangles(), new MeshInfoSurfaceTriangles()};
            return scene.terrain().create(mesh, List.of(material, material), 256);
        }

        @Override
        public long create(MeshInfo description) {
            surfaceFlags = java.util.Arrays.stream(description.surfaces).map(s -> s.flags).toList();
            for (var surface : description.surfaces) assertEquals(1, surface.material);
            calls.add("create");
            return 2;
        }

        @Override public void destroy(long mesh) {
            calls.add("destroy mesh");
            if (failDestroy) throw new IllegalStateException("Mesh destruction failed");
        }
        @Override public void draw(long mesh, Transform transform, int category, long blend) { calls.add("draw"); }
        @Override public long add(long mesh, Transform transform, int category, long blend) {
            placements.add(new Placement(transform.matrix[3], transform.matrix[7], transform.matrix[11], category, blend));
            calls.add("add");
            return 3;
        }
        @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {
            placements.add(new Placement(transform.matrix[3], transform.matrix[7], transform.matrix[11], category, blend));
            calls.add("update");
        }
        @Override public void remove(long instance) { calls.add("remove"); }

        @Override public void finishPendingFrame() { calls.add("finish frame"); }
        @Override public void clearSpecialEntityPlacements() {}
        @Override public void releaseEntityTextures() {
            calls.add("release entity textures");
            if (itemAtlas == 0) return;
            scene.textures().destroy(itemAtlas);
            itemAtlas = 0;
        }
        @Override public void resetTerrainState() {}
        @Override public void releaseBlockAtlas() {
            if (blockAtlas == 0) return;
            scene.textures().destroy(blockAtlas);
            blockAtlas = 0;
        }
        @Override public void releaseWaterMaterials() {}
        @Override public void closeTerrainHostResources() {}
        @Override public void clearCloudShadows() {}
        @Override public void closeCloudShadows() {}
        @Override public void resetSkyLightState() {}
        @Override public void resetWorldState() {}
        @Override public void resetWorldCoverage() {}
        @Override public void closeHostResources() {}
    }

    private record Placement(float x, float y, float z, int category, long blend) {}
}
