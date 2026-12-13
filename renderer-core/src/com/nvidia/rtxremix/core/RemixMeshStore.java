package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Owns native meshes and their placement on the render thread. */
public final class RemixMeshStore {
    // The offscreen runtime can outlive a renderer session.
    private static final AtomicLong NEXT_HASH = new AtomicLong(1L << 56);

    interface Backend {
        long create(MeshInfo description);
        void destroy(long mesh);
        void draw(long mesh, Transform transform, int category, long blend);
        long add(long mesh, Transform transform, int category, long blend);
        void update(long instance, long mesh, Transform transform, int category, long blend);
        void remove(long instance);
    }

    record NativeBackend(RemixAPI api) implements Backend {
        @Override public long create(MeshInfo description) { return api.createMesh(description); }
        @Override public void destroy(long mesh) { api.destroyMesh(mesh); }
        @Override public void draw(long mesh, Transform transform, int category, long blend) {
            api.drawInstance(mesh, transform.matrix, category, 0, blend);
        }
        @Override public long add(long mesh, Transform transform, int category, long blend) {
            return api.sceneInstanceAdd(mesh, transform.matrix, category, 0, blend);
        }
        @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {
            api.sceneInstanceUpdate(instance, mesh, transform.matrix, category, 0, blend);
        }
        @Override public void remove(long instance) { api.sceneInstanceRemove(instance); }
    }

    private final Backend backend;
    private final RemixMaterialStore materials;
    private final Set<Mesh> live = new LinkedHashSet<>();
    private final TerrainAssetRetirementQueue<Mesh> retirement;

    RemixMeshStore(Backend backend, RemixMaterialStore materials, boolean retained) {
        this.backend = backend;
        this.materials = materials;
        retirement = retained ? new TerrainAssetRetirementQueue<>(Mesh::destroy) : null;
    }

    public Mesh create(MeshInfo description, List<Material> surfaceMaterials, long bytes) {
        if (description.surfaces.length != surfaceMaterials.size()) {
            throw new IllegalArgumentException("Every mesh surface requires a material");
        }
        var references = new ArrayList<Material>(surfaceMaterials.size());
        for (int i = 0; i < surfaceMaterials.size(); i++) {
            var material = surfaceMaterials.get(i);
            description.surfaces[i].material = materials.handleOf(material);
            if (!references.contains(material)) references.add(material);
        }
        description.hash = NEXT_HASH.getAndIncrement();
        long handle = backend.create(description);
        var mesh = new Mesh(handle, references, bytes);
        references.forEach(Material::retain);
        live.add(mesh);
        return mesh;
    }

    void clear() {
        var releases = new ArrayList<Runnable>(live.size() + 1);
        for (var mesh : live) {
            if (!mesh.retiring) releases.add(mesh::destroy);
        }
        if (retirement != null) releases.add(retirement::releaseAll);
        SceneCleanup.runAll(releases.toArray(Runnable[]::new));
    }

    public boolean retained() { return retirement != null; }
    public boolean hasUploadBudget() { return retirement == null || retirement.hasUploadBudget(); }
    public boolean needsRetirementFrame() { return retirement != null && retirement.needsFrame(); }
    public int retirementCount() { return retirement == null ? 0 : retirement.size(); }

    public void framePresented() {
        if (retirement != null) retirement.framePresented();
    }

    public void releaseReady() {
        if (retirement != null) retirement.releaseReady();
    }

    public Instance newInstance() { return new Instance(); }

    /** An independently posed placement of a mesh that can be shared by many entities. */
    public final class Instance implements AutoCloseable {
        private final float[] pose = new float[12];
        private Mesh mesh;
        private long handle;
        private int category;
        private long blend;

        private Instance() {}

        public void show(Mesh nextMesh, Transform transform, int category, long blend) {
            if (nextMesh == null || nextMesh.ownerStore() != RemixMeshStore.this) {
                throw new IllegalArgumentException("Mesh is outside this store");
            }
            if (!nextMesh.available()) throw new IllegalStateException("Mesh is no longer available for drawing");
            if (mesh != nextMesh) close();
            if (handle == 0) {
                handle = backend.add(nextMesh.handle, transform, category, blend);
                mesh = nextMesh;
                mesh.placements++;
            } else if (this.category != category || this.blend != blend || !Arrays.equals(pose, transform.matrix)) {
                backend.update(handle, mesh.handle, transform, category, blend);
            } else {
                return;
            }
            nextMesh.submitted = true;
            this.category = category;
            this.blend = blend;
            System.arraycopy(transform.matrix, 0, pose, 0, pose.length);
        }

        @Override
        public void close() {
            if (handle == 0) return;
            backend.remove(handle);
            handle = 0;
            mesh.placements--;
            mesh = null;
        }
    }

    public final class Mesh {
        private final long handle;
        private final List<Material> references;
        private final long bytes;
        private boolean retiring;
        private boolean destroyed;
        private boolean submitted;
        private int placements;
        private long instance;
        private int originX;
        private int originZ;
        private int category;
        private long blend;

        private Mesh(long handle, List<Material> references, long bytes) {
            this.handle = handle;
            this.references = references;
            this.bytes = bytes;
        }

        private RemixMeshStore ownerStore() { return RemixMeshStore.this; }

        public boolean available() { return !retiring && !destroyed; }

        public void draw(Transform transform, int category, long blend) {
            if (!available()) throw new IllegalStateException("Mesh is no longer available for drawing");
            backend.draw(handle, transform, category, blend);
            submitted = true;
        }

        public void show(Transform transform, int category, long blend, int originX, int originZ) {
            if (retirement == null) {
                draw(transform, category, blend);
                return;
            }
            if (!available()) throw new IllegalStateException("Mesh is no longer available for drawing");
            if (instance == 0) {
                instance = backend.add(handle, transform, category, blend);
            } else {
                if (this.originX == originX && this.originZ == originZ
                        && this.category == category && this.blend == blend) return;
                backend.update(instance, handle, transform, category, blend);
            }
            this.originX = originX;
            this.originZ = originZ;
            this.category = category;
            this.blend = blend;
            submitted = true;
        }

        public void hide() {
            if (instance == 0) return;
            backend.remove(instance);
            instance = 0;
        }

        public void retire() {
            if (!available()) return;
            checkNoPlacements();
            if (retirement == null) {
                destroy();
            } else {
                hide();
                retirement.retire(this, bytes);
                retiring = true;
            }
        }

        /** Discards an upload that failed before it could be shown. */
        public void discard() {
            if (submitted || retiring) throw new IllegalStateException("Retire published meshes");
            destroy();
        }

        private void destroy() {
            if (destroyed) return;
            checkNoPlacements();
            hide();
            backend.destroy(handle);
            destroyed = true;
            live.remove(this);
            references.forEach(Material::release);
        }

        private void checkNoPlacements() {
            if (placements != 0) throw new IllegalStateException("Mesh is still referenced by scene instances");
        }
    }
}
