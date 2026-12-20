package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.Transform;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Deterministic recording backend for unit-testing retained terrain/DH lifecycles without native Remix. */
public final class FakeRendererScene {
    public final RendererScene scene;
    public final Set<Long> liveMeshes = new LinkedHashSet<>();
    public final Set<Long> liveTextures = new LinkedHashSet<>();
    public final Map<Long, Long> activeInstances = new LinkedHashMap<>(); // instanceHandle -> meshHandle
    public int createMeshCalls;
    public int destroyMeshCalls;
    public int addInstanceCalls;
    public int updateInstanceCalls;
    public int removeInstanceCalls;
    public boolean failNextCreateMesh;
    public boolean failNextAddOrUpdate;
    private long nextMaterial = 1;
    private long nextTexture = 500;
    private long nextMesh = 100;
    private long nextInstance = 1000;

    public FakeRendererScene(boolean retainedTerrain) {
        var textures = new RemixTextureStore(info -> createTexture(), path -> createTexture(), liveTextures::remove);
        var materials = new RemixMaterialStore(info -> nextMaterial++, handle -> {}, textures);
        var backend = new RemixMeshStore.Backend() {
            @Override
            public long create(MeshInfo description) {
                createMeshCalls++;
                if (failNextCreateMesh) {
                    failNextCreateMesh = false;
                    throw new IllegalStateException("Simulated createMesh failure");
                }
                long handle = nextMesh++;
                liveMeshes.add(handle);
                return handle;
            }

            @Override
            public void destroy(long mesh) {
                destroyMeshCalls++;
                liveMeshes.remove(mesh);
            }

            @Override
            public void draw(long mesh, Transform transform, int category, long blend) {}

            @Override
            public long add(long mesh, Transform transform, int category, long blend) {
                addInstanceCalls++;
                if (failNextAddOrUpdate) {
                    failNextAddOrUpdate = false;
                    throw new IllegalStateException("Simulated sceneInstanceAdd failure");
                }
                long handle = nextInstance++;
                activeInstances.put(handle, mesh);
                return handle;
            }

            @Override
            public void update(long instance, long mesh, Transform transform, int category, long blend) {
                updateInstanceCalls++;
                if (failNextAddOrUpdate) {
                    failNextAddOrUpdate = false;
                    throw new IllegalStateException("Simulated sceneInstanceUpdate failure");
                }
                activeInstances.put(instance, mesh);
            }

            @Override
            public void remove(long instance) {
                removeInstanceCalls++;
                activeInstances.remove(instance);
            }
        };
        var terrainLights = new RemixLightStore(materials.textures(), 1L << 59, info -> 1L, handle -> {}, handle -> {});
        var skyLights = new RemixLightStore(materials.textures(), 1L << 60, info -> 1L, handle -> {}, handle -> {});
        this.scene = new RendererScene(materials, backend, retainedTerrain, terrainLights, skyLights, patch -> {});
    }

    private long createTexture() {
        long handle = nextTexture++;
        liveTextures.add(handle);
        return handle;
    }

    public void presentAndRelease() {
        scene.terrain().framePresented();
        scene.terrain().releaseReady();
    }
}
