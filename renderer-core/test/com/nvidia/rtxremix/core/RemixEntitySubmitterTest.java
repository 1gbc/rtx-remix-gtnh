package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.Transform;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RemixEntitySubmitterTest {
    @Test
    void failedResolutionLeavesTheNextFrameUsable() {
        var materials = new RemixMaterialStore(info -> 1, handle -> {});
        var meshes = new RemixMeshStore(new RecordingBackend(), materials, false);
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, ignored -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, ignored -> {});
            var submitter = new RemixEntitySubmitter<String>(uploader, meshes);
            var vertices = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            assertTrue(submitter.capture(new Object(), "unavailable", vertices, new Matrix4f(), 0, 0));
            assertThrows(IllegalStateException.class, () -> submitter.publish(owner -> true, surface -> {
                throw new IllegalStateException("unavailable texture");
            }, 0, 0));
            assertTrue(submitter.submittedDepth().isEmpty());
            assertEquals(0, submitter.publish(owner -> true, key -> fail(), 0, 0));
        }
    }

    @Test
    void submitsCapturedTriangleWithRemixWinding() {
        var backend = new RecordingBackend();
        backend.expectedVertices = 3;
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var material = materialStore.create(new MaterialInfo());
        var meshes = new RemixMeshStore(backend, materialStore, false);
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
            var submitter = new RemixEntitySubmitter<String>(uploader, meshes);
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(3 * HardcodedVertex.STRIDE),
                    MeshUploader.Topology.TRIANGLES);
            assertTrue(submitter.capture(new Object(), "opaque", geometry, new Matrix4f(), 0, 0));
            assertEquals(1, submitter.publish(owner -> true, key -> new RemixEntitySubmitter.SurfaceBinding(material, 23), 0, 0));
            assertEquals(List.of("mesh", "add 100 at 0.0"), backend.calls);
            submitter.clearWorld();
            meshes.clear();
            material.close();
        }
    }

    @Test
    void sharesGeometryWhileKeepingOwnerPosesAndRetiringMissingParts() {
        var backend = new RecordingBackend();
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var material = materialStore.create(new MaterialInfo());
        var surface = new RemixEntitySubmitter.SurfaceBinding(material, 23);
        var meshes = new RemixMeshStore(backend, materialStore, false);
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
            var submitter = new RemixEntitySubmitter<String>(uploader, meshes);
            var first = new Object();
            var second = new Object();
            var vertices = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE);
            var geometry = new CapturedEntityGeometry(vertices);
            var pose = new Matrix4f().translation(12, 5, 2);

            submitter.capture(first, "cutout", geometry, pose, 1024, 0);
            submitter.capture(second, "cutout", new CapturedEntityGeometry(vertices), new Matrix4f(), 2048, 0);
            vertices.put(0, (byte) 1);
            pose.translation(100, 0, 0);
            assertEquals(2, submitter.publish(owner -> true, key -> surface, 2048, 0));
            assertEquals(List.of("mesh", "add 100 at -1012.0", "add 101 at 0.0"), backend.calls);

            var published = new ArrayList<Object>();
            assertTrue(submitter.capture(first, "cutout", geometry, pose, 2048, 0, () -> published.add(first)));
            assertTrue(submitter.capture(second, "cutout", geometry, pose, 2048, 0, () -> published.add(second)));
            assertTrue(published.isEmpty());
            assertEquals(1, submitter.publish(owner -> owner == first, key -> surface, 2048, 0));
            assertEquals(List.of(first), published);
            assertEquals(List.of("update 100 at 100.0", "remove 101"), backend.calls.subList(3, 5));

            assertEquals(0, submitter.publish(owner -> true, key -> surface, 2048, 0));
            assertEquals(0, submitter.publish(owner -> true, key -> surface, 2048, 0));
            assertEquals(List.of("remove 100", "destroy"), backend.calls.subList(5, 7));
            material.close();
        }
    }

    @Test
    void submitsViewModelAndWorldInstancesWithTheSameMesh() {
        var backend = new RecordingBackend();
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var meshes = new RemixMeshStore(backend, materialStore, false);
        try (var material = materialStore.create(new MaterialInfo());
                var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
            var surface = new RemixEntitySubmitter.SurfaceBinding(material, 23);
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
            var submitter = new RemixEntitySubmitter<String>(uploader, meshes);
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            var world = new Object();
            var hand = new Object();
            var pose = new Matrix4f();

            assertTrue(submitter.capture(world, "opaque", geometry, pose, 0, 0));
            assertTrue(submitter.capture(hand, "opaque", geometry, pose, 0, 0, InstanceCategoryBit.VIEW_MODEL, null));
            assertEquals(2, submitter.publish(owner -> true, key -> surface, 0, 0));
            assertEquals(List.of("mesh", "add 100 at 0.0", "add 101 at 0.0"), backend.calls);
            assertEquals(List.of(0, InstanceCategoryBit.VIEW_MODEL), backend.categories);

            pose.translation(1, 0, 0);
            assertTrue(submitter.capture(world, "opaque", geometry, pose, 0, 0));
            assertEquals(1, submitter.publish(owner -> true, key -> surface, 0, 0));
            assertEquals(List.of("update 100 at 1.0", "remove 101"), backend.calls.subList(3, 5));
            submitter.clearWorld();
            meshes.clear();
        }
    }

    @Test
    void tracksAndReleasesEntityDepthGeometryForOpaqueWorldPartsOnly() {
        var backend = new RecordingBackend();
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var meshes = new RemixMeshStore(backend, materialStore, false);
        var uploaded = new ArrayList<String>();
        var released = new ArrayList<String>();
        var depthHost = new RemixEntitySubmitter.DepthHost<String>() {
            private int next = 1;

            @Override
            public boolean includeInDepth(String surface) {
                return !"blended".equals(surface);
            }

            @Override
            public Object uploadDepth(FloatBuffer positions) {
                assertEquals(18, positions.remaining());
                String token = "depth-" + next++;
                uploaded.add(token);
                return token;
            }

            @Override
            public void releaseDepth(Object depth) {
                released.add((String) depth);
            }
        };
        try (var material = materialStore.create(new MaterialInfo());
                var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
            var surface = new RemixEntitySubmitter.SurfaceBinding(material, 23);
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
            var submitter = new RemixEntitySubmitter<>(uploader, meshes, depthHost);
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            var world = new Object();
            var hand = new Object();
            var blended = new Object();

            assertFalse(submitter.hasResidentDepthMesh("opaque", geometry));
            assertTrue(submitter.hasCaptureRoom(geometry.vertexCount()));
            assertTrue(submitter.capture(world, "opaque", geometry, new Matrix4f().translation(3, 4, 5), 16, 32));
            assertTrue(submitter.capture(hand, "opaque", geometry, new Matrix4f(), 16, 32,
                    InstanceCategoryBit.VIEW_MODEL, null));
            assertTrue(submitter.capture(blended, "blended", geometry, new Matrix4f(), 16, 32));
            assertEquals(3, submitter.publish(owner -> true, key -> surface, 16, 32));
            assertTrue(submitter.hasResidentDepthMesh("opaque", geometry));
            assertFalse(submitter.hasResidentDepthMesh("blended", geometry));
            assertEquals(List.of("depth-1"), uploaded);
            assertEquals(1, submitter.submittedDepth().size());
            assertEquals("depth-1", submitter.submittedDepth().get(0).geometry());
            assertTrue(released.isEmpty());

            // Retiring unused meshes after 2 frames releases the depth geometry cleanly.
            assertEquals(0, submitter.publish(owner -> true, key -> surface, 16, 32));
            assertTrue(submitter.submittedDepth().isEmpty());
            assertTrue(released.isEmpty());
            assertEquals(0, submitter.publish(owner -> true, key -> surface, 16, 32));
            assertEquals(List.of("depth-1"), released);
            assertFalse(submitter.hasResidentDepthMesh("opaque", geometry));

            // Resource reload (forgetMeshes) also releases active depth geometry.
            assertTrue(submitter.capture(world, "opaque", geometry, new Matrix4f(), 0, 0));
            assertEquals(1, submitter.publish(owner -> true, key -> surface, 0, 0));
            assertTrue(submitter.hasResidentDepthMesh("opaque", geometry));
            assertEquals(List.of("depth-1", "depth-2"), uploaded);
            submitter.clearWorld();
            meshes.clear();
            submitter.forgetMeshes();
            assertFalse(submitter.hasResidentDepthMesh("opaque", geometry));
            assertTrue(submitter.submittedDepth().isEmpty());
            assertEquals(List.of("depth-1", "depth-2"), released);
        }
    }

    private static final class RecordingBackend implements RemixMeshStore.Backend {
        private final List<String> calls = new ArrayList<>();
        private final List<Integer> categories = new ArrayList<>();
        private long nextInstance = 100;
        private int expectedVertices = 4;

        @Override public long create(MeshInfo description) {
            var surface = description.surfaces[0];
            assertEquals(expectedVertices, surface.vertexCount);
            assertEquals(0, surface.vertexBuffer.get(0));
            var indices = surface.indexBuffer.asIntBuffer();
            assertEquals(expectedVertices == 3 ? 3 : 6, surface.indexCount);
            assertEquals(0, indices.get(0));
            assertEquals(2, indices.get(1));
            assertEquals(1, indices.get(2));
            calls.add("mesh");
            return 2;
        }

        @Override public void destroy(long mesh) { calls.add("destroy"); }
        @Override public void draw(long mesh, Transform transform, int category, long blend) { fail("Expected retained part"); }
        @Override public long add(long mesh, Transform transform, int category, long blend) {
            assertEquals(23, blend);
            categories.add(category);
            long instance = nextInstance++;
            calls.add("add " + instance + " at " + transform.matrix[3]);
            return instance;
        }
        @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {
            assertEquals(23, blend);
            calls.add("update " + instance + " at " + transform.matrix[3]);
        }
        @Override public void remove(long instance) { calls.add("remove " + instance); }
    }
}
