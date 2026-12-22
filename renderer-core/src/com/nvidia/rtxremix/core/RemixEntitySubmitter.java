package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Instance;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

/** Publishes captured entity parts into the native world scene. */
public final class RemixEntitySubmitter<T> {
    public record SurfaceBinding(Material material, long blend) {}

    public interface DepthHost<T> {
        boolean includeInDepth(T surface);
        Object uploadDepth(FloatBuffer positions);
        void releaseDepth(Object depth);
    }

    public record DepthPart(Object geometry, Matrix4fc pose, int originX, int originZ) {}

    private static final int MAX_PARTS = 2048;
    private static final int MAX_CAPTURE_VERTICES = 256 * 1024;
    private static final int MAX_MESHES = 2048;
    private static final long MAX_MESH_VERTICES = 384 * 1024;
    private final MeshUploader uploader;
    private final RemixMeshStore store;
    private final DepthHost<T> depthHost;
    private final RetainedEntityPartRegistry<Object, Instance> instances = new RetainedEntityPartRegistry<>(Instance::close);
    private final IdentityHashMap<Object, SlotCounter> slots = new IdentityHashMap<>();
    private final List<SlotCounter> slotPool = new ArrayList<>();
    private int slotPoolUsed;
    private final List<Part<T>> captured = new ArrayList<>();
    private int capturedCount;
    private final List<DepthPart> submittedDepth = new ArrayList<>();
    private final List<DepthPart> depthView = Collections.unmodifiableList(submittedDepth);
    private final List<DepthPart> depthPool = new ArrayList<>();
    private final Map<MeshKey<T>, Resident> meshes = new HashMap<>();
    private final MeshKey<T> lookupKey = new MeshKey<>();
    private final Transform nativePose = new Transform();
    private int capturedVertices;
    private int meshVertices;
    private long frame;

    RemixEntitySubmitter(MeshUploader uploader, RemixMeshStore store) {
        this(uploader, store, null);
    }

    RemixEntitySubmitter(MeshUploader uploader, RemixMeshStore store, DepthHost<T> depthHost) {
        this.uploader = uploader;
        this.store = store;
        this.depthHost = depthHost;
    }

    public boolean hasCaptureRoom() { return capturedCount < MAX_PARTS && capturedVertices < MAX_CAPTURE_VERTICES; }

    public boolean hasCaptureRoom(int vertexCount) {
        return hasCaptureRoom() && capturedVertices + vertexCount <= MAX_CAPTURE_VERTICES;
    }

    public boolean hasResidentDepthMesh(T material, CapturedEntityGeometry geometry) {
        lookupKey.set(material, geometry);
        var resident = meshes.get(lookupKey);
        lookupKey.clear();
        return resident != null && resident.depth != null;
    }

    public boolean capture(Object owner, T material, CapturedEntityGeometry geometry, Matrix4fc modelToScene,
            int originX, int originZ) {
        return capture(owner, material, geometry, modelToScene, originX, originZ, null);
    }

    /** The optional acknowledgement runs only after the exact captured part has entered the native scene. */
    public boolean capture(Object owner, T material, CapturedEntityGeometry geometry, Matrix4fc modelToScene,
            int originX, int originZ, Runnable onPublished) {
        return capture(owner, material, geometry, modelToScene, originX, originZ, 0, onPublished);
    }

    public boolean capture(Object owner, T material, CapturedEntityGeometry geometry, Matrix4fc modelToScene,
            int originX, int originZ, int category, Runnable onPublished) {
        if (!hasCaptureRoom() || capturedVertices + geometry.vertexCount() > MAX_CAPTURE_VERTICES) return false;
        var counter = slots.get(owner);
        if (counter == null) {
            counter = slotPoolUsed < slotPool.size() ? slotPool.get(slotPoolUsed++) : allocateSlotCounter();
            counter.next = 0;
            slots.put(owner, counter);
        }
        int slot = counter.next++;
        Part<T> part;
        if (capturedCount < captured.size()) {
            part = captured.get(capturedCount++);
        } else {
            part = new Part<>();
            captured.add(part);
            capturedCount++;
        }
        part.set(owner, slot, material, geometry, modelToScene, originX, originZ, category, onPublished);
        capturedVertices += geometry.vertexCount();
        return true;
    }

    private SlotCounter allocateSlotCounter() {
        var counter = new SlotCounter();
        slotPool.add(counter);
        slotPoolUsed++;
        return counter;
    }

    public int publish(Predicate<Object> isPresent, Function<T, SurfaceBinding> resolveSurface, int originX, int originZ) {
        frame++;
        submittedDepth.clear();
        int depthPoseUsed = 0;
        instances.beginFrame();
        int submitted = 0;
        try {
            for (int i = 0; i < capturedCount; i++) {
                var part = captured.get(i);
                if (!isPresent.test(part.owner)) continue;
                var resident = mesh(part.material, part.geometry, resolveSurface);
                if (resident == null) continue;
                writePose(part, originX, originZ, nativePose.matrix);
                instances.retain(part.owner, part.slot, store::newInstance)
                        .show(resident.mesh, nativePose, part.category, resident.blend);
                if (part.category == 0 && resident.depth != null) {
                    DepthPart depth = depthPoseUsed < depthPool.size() ? depthPool.get(depthPoseUsed) : null;
                    if (depth == null || depth.geometry() != resident.depth
                            || depth.originX() != part.originX || depth.originZ() != part.originZ) {
                        depth = new DepthPart(resident.depth, new Matrix4f(), part.originX, part.originZ);
                        if (depthPoseUsed < depthPool.size()) depthPool.set(depthPoseUsed, depth);
                        else depthPool.add(depth);
                    }
                    ((Matrix4f) depth.pose()).set(part.pose);
                    submittedDepth.add(depth);
                    depthPoseUsed++;
                }
                if (part.onPublished != null) part.onPublished.run();
                resident.frame = frame;
                submitted++;
            }
            instances.endFrame();
            while (depthPool.size() > depthPoseUsed) depthPool.remove(depthPool.size() - 1);
            releaseUnusedMeshes();
            return submitted;
        } catch (RuntimeException | LinkageError failure) {
            // A failed owner or material must not leave stale depth or an open frame behind.
            submittedDepth.clear();
            depthPool.clear();
            try {
                instances.clear();
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            throw failure;
        } finally {
            discardCapture();
        }
    }

    public List<DepthPart> submittedDepth() { return depthView; }

    private Resident mesh(T material, CapturedEntityGeometry geometry, Function<T, SurfaceBinding> resolveSurface) {
        lookupKey.set(material, geometry);
        var existing = meshes.get(lookupKey);
        lookupKey.clear();
        if (existing != null) return existing;
        int vertices = geometry.vertexCount();
        if (meshes.size() >= MAX_MESHES || meshVertices + vertices > MAX_MESH_VERTICES) return null;
        var surface = resolveSurface.apply(material);
        if (surface == null) return null;
        boolean includeDepth = depthHost != null && depthHost.includeInDepth(material);
        var source = new MeshUploader.Source(vertices, includeDepth, geometry.topology(), output -> {
            geometry.write(output);
            return new MeshUploader.WrittenSurface(vertices, surface.material());
        });
        var upload = uploader.upload(store, List.of(source), MeshUploader.DepthWinding.REMIX,
                includeDepth ? depthHost::uploadDepth : null);
        var resident = new Resident(upload.mesh(), surface.blend(), upload.depthGeometry(), frame);
        meshes.put(new MeshKey<>(material, geometry), resident);
        meshVertices += vertices;
        return resident;
    }

    private void releaseUnusedMeshes() {
        var iterator = meshes.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (frame - entry.getValue().frame < 2) continue;
            var resident = entry.getValue();
            meshVertices -= entry.getKey().geometry.vertexCount();
            iterator.remove();
            SceneCleanup.runAll(resident.mesh::retire, () -> releaseDepth(resident.depth));
        }
    }

    private void releaseDepth(Object depth) {
        if (depth != null && depthHost != null) depthHost.releaseDepth(depth);
    }

    private static void writePose(Part<?> part, int originX, int originZ, float[] matrix) {
        var pose = part.pose;
        matrix[0] = pose.m00();
        matrix[1] = pose.m10();
        matrix[2] = pose.m20();
        matrix[3] = pose.m30() + (part.originX - originX);
        matrix[4] = pose.m01();
        matrix[5] = pose.m11();
        matrix[6] = pose.m21();
        matrix[7] = pose.m31();
        matrix[8] = pose.m02();
        matrix[9] = pose.m12();
        matrix[10] = pose.m22();
        matrix[11] = pose.m32() + (part.originZ - originZ);
    }

    public void discardCapture() {
        slots.clear();
        slotPoolUsed = 0;
        for (int i = 0; i < capturedCount; i++) captured.get(i).clear();
        capturedCount = 0;
        capturedVertices = 0;
    }

    public void clearWorld() {
        discardCapture();
        submittedDepth.clear();
        depthPool.clear();
        instances.clear();
    }

    /** Called after the shared mesh store has released its assets during a resource reload. */
    void forgetMeshes() {
        submittedDepth.clear();
        depthPool.clear();
        var depths = meshes.values().stream()
                .map(resident -> resident.depth)
                .filter(depth -> depth != null)
                .toList();
        meshes.clear();
        meshVertices = 0;
        if (!depths.isEmpty() && depthHost != null) {
            SceneCleanup.runAll(depths.stream().map(depth -> (Runnable) () -> depthHost.releaseDepth(depth))
                    .toArray(Runnable[]::new));
        }
    }

    private static final class SlotCounter {
        int next;
    }

    private static final class MeshKey<T> {
        T material;
        CapturedEntityGeometry geometry;
        int hash;

        MeshKey() {}

        MeshKey(T material, CapturedEntityGeometry geometry) {
            set(material, geometry);
        }

        void set(T material, CapturedEntityGeometry geometry) {
            this.material = material;
            this.geometry = geometry;
            this.hash = 31 * Objects.hashCode(material) + Objects.hashCode(geometry);
        }

        void clear() {
            material = null;
            geometry = null;
            hash = 0;
        }

        @Override
        public int hashCode() { return hash; }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof MeshKey<?> other)) return false;
            return hash == other.hash && Objects.equals(material, other.material)
                    && Objects.equals(geometry, other.geometry);
        }
    }

    private static final class Part<T> {
        Object owner;
        int slot;
        T material;
        CapturedEntityGeometry geometry;
        final Matrix4f pose = new Matrix4f();
        int originX;
        int originZ;
        int category;
        Runnable onPublished;

        void set(Object owner, int slot, T material, CapturedEntityGeometry geometry, Matrix4fc modelToScene,
                int originX, int originZ, int category, Runnable onPublished) {
            this.owner = owner;
            this.slot = slot;
            this.material = material;
            this.geometry = geometry;
            this.pose.set(modelToScene);
            this.originX = originX;
            this.originZ = originZ;
            this.category = category;
            this.onPublished = onPublished;
        }

        void clear() {
            owner = null;
            material = null;
            geometry = null;
            onPublished = null;
        }
    }

    private static final class Resident {
        final Mesh mesh;
        final long blend;
        final Object depth;
        long frame;

        Resident(Mesh mesh, long blend, Object depth, long frame) {
            this.mesh = mesh;
            this.blend = blend;
            this.depth = depth;
            this.frame = frame;
        }
    }
}
