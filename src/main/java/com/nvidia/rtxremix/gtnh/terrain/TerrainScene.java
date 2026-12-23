package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.core.ChunkManager;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RemixMaterialStore;
import com.nvidia.rtxremix.core.RemixMeshStore;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TerrainSectionMeshes;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.block.BlockGrass;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.BiomeDictionary;
import org.apache.logging.log4j.LogManager;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;


import static org.lwjgl.opengl.GL45C.*;

@Lwjgl3Aware
public final class TerrainScene {
    public static final float WATER_NORMAL_TILE_SIZE = WaterMaterial.NORMAL_TILE_SIZE;
    static final int MAX_MESH_BYTES = 4 * 1024 * 1024;

    private final RemixAPI api;
    private final RendererScene rendererScene;
    private final RemixMeshStore terrainMeshes;
    private final MeshUploader meshUploader;
    private final BlockLights lights;
    private final SectionDepthBuffers depthBuffers = new SectionDepthBuffers();
    private final EntityLights entityLights;
    private final WaterMaterial waterMaterial;
    private final Path gameDirectory;
    private final boolean physicalGlassEnabled;
    private final Predicate<TerrainSection> visibleMiss;
    private UnaryOperator<List<TerrainSurface>> partition;
    private final ChunkManager<Minecraft, TerrainSurface, DepthGeometry, SectionData> chunks;
    private final InstanceInfoBlendEXT terrainBlend =
            InstanceInfoBlendEXT.textureTimesVertexColorAlphaTest(TerrainAtlas.CUTOUT_ALPHA_THRESHOLD);
    private final InstanceInfoBlendEXT distantLeafBlend = InstanceInfoBlendEXT.textureTimesVertexColor();
    private final InstanceInfoBlendEXT decalBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(1);
    private final List<DepthGeometry> visibleWater = new ArrayList<>();
    private final List<DepthGeometry> visibleClearGlass = new ArrayList<>();
    private final List<DepthGeometry> visibleMachines = new ArrayList<>();
    private final List<DepthGeometry> distantLeaves = new ArrayList<>();
    public RemixMaterialStore.Material distantWater() {
        return distantWater(Layer.WATER);
    }

    public RemixMaterialStore.Material distantWater(Layer layer) {
        return waterMaterial.get(gameDirectory, layer != null && layer.isWater() ? layer : Layer.WATER);
    }

    public long distantBlend() {
        return terrainBlend.nativePtr;
    }

    private long nextHash = 1024;
    private TerrainAtlas atlas;
    private TerrainOptics optics;
    private final boolean modFluids;
    private boolean waterUploadFailed;
    private boolean glassUploadFailed;
    private boolean clearGlassUploadFailed;
    private long rejectedSections;

    public TerrainScene(RemixAPI api, MeshUploader meshUploader, RendererScene rendererScene, Path gameDirectory,
            boolean physicalGlassEnabled, boolean modFluids, Predicate<TerrainSection> visibleMiss) {
        this.visibleMiss = visibleMiss;
        this.api = api;
        this.meshUploader = meshUploader;
        this.rendererScene = rendererScene;
        this.gameDirectory = gameDirectory;
        this.physicalGlassEnabled = physicalGlassEnabled;
        this.modFluids = modFluids;
        terrainMeshes = rendererScene.terrain();
        lights = new BlockLights(rendererScene.terrainLights());
        entityLights = new EntityLights(rendererScene.terrainLights());
        waterMaterial = new WaterMaterial(rendererScene);
        distantLeafBlend.textureAlphaArg1Source = InstanceInfoBlendEXT.RT_TEXTURE_ARG_VERTEX_COLOR;
        distantLeafBlend.textureAlphaOperation = InstanceInfoBlendEXT.RT_TEX_OP_SELECT_ARG1;
        if (terrainBlend.allocNative(0) == 0 || distantLeafBlend.allocNative(0) == 0 || decalBlend.allocNative(0) == 0) {
            terrainBlend.freeNative();
            distantLeafBlend.freeNative();
            decalBlend.freeNative();
            throw new IllegalStateException("Unable to allocate the terrain blend states");
        }
        chunks = rendererScene.attachTerrain(new CapturedTerrain(),
                RemixClient.booleanProperty("rtxremix.gtnh.asyncTerrain", true),
                TerrainSurface::prepare);
    }

    public TerrainOptics optics() {
        if (optics == null) optics = new TerrainOptics(TranslucentMaterialConfig.load(gameDirectory), modFluids);
        return optics;
    }

    public boolean accepts(TerrainSection section, int buildTime) { return chunks.accepts(section, buildTime); }

    public void accept(TerrainSection section, int buildTime, List<RawSurface> sources, World world, boolean waterEnabled) {

        long bytes = 0;
        long preparedBytes = 0;
        boolean opaqueComplete = section.opaqueComplete();
        boolean translucentComplete = section.translucentComplete();
        boolean captureMedia = false;
        for (RawSurface source : sources) {
            if (source.layer() == Layer.HOST_CUTOUT) {
                opaqueComplete = false;
                continue;
            }
            int length = source.vertices().remaining();
            if (validSurface(source, length)) {
                captureMedia |= source.layer().isWater() || source.layer().usesVolumePass() || source.layer().isClearGlass();
                bytes += length;
                preparedBytes += source.layer() == Layer.TRANSLUCENT_FALLBACK ? length
                        : (long) (length / source.format().stride) * HardcodedVertex.STRIDE;
            } else {
                rejectedSections++;
                if (source.layer().isTranslucent()) translucentComplete = false;
                else opaqueComplete = false;
            }
        }
        if (section.opaqueComplete() != opaqueComplete || section.translucentComplete() != translucentComplete) {
            section = new TerrainSection(section.x(), section.y(), section.z(), section.owner(), section.discarded(),
                    opaqueComplete, translucentComplete);
        }
        final var capturedSection = section;
        boolean snapshotMedia = physicalGlassEnabled && captureMedia;
        long mediaBytes = snapshotMedia ? TerrainMediaSnapshot.BYTE_COUNT : 0;
        chunks.accept(section, buildTime, bytes + mediaBytes, preparedBytes + mediaBytes, () -> {
            var media = snapshotMedia ? TerrainMediaSnapshot.capture(world, capturedSection, optics(), waterEnabled) : null;
            return copySurfaces(sources, media);
        });
    }

    static List<TerrainSurface> copySurfaces(List<RawSurface> sources, TerrainMediaSnapshot media) {
        var surfaces = new ArrayList<TerrainSurface>(sources.size());
        for (RawSurface source : sources) {
            int length = source.vertices().remaining();
            if (source.layer() == Layer.HOST_CUTOUT || !validSurface(source, length)) continue;
            byte[] data;
            var vertices = source.vertices();
            if (source.owned() && vertices.hasArray() && vertices.arrayOffset() == 0
                    && vertices.position() == 0 && vertices.limit() == vertices.array().length) {
                data = vertices.array();
            } else {
                data = new byte[length];
                vertices.duplicate().get(data);
            }
            surfaces.add(new TerrainSurface(source.format(), source.layer(), data, false, media, source.synthesized()));
        }
        return surfaces;
    }

    private static boolean validSurface(RawSurface source, int length) {
        return length > 0 && length <= MAX_MESH_BYTES && length % (source.format().stride * 4) == 0;
    }

    public void beginFrame() { chunks.beginFrame(); }

    public boolean prepare(Minecraft game, double x, double y, double z) {
        return chunks.update(game, x, y, z);
    }

    public void drawEntityLights(Minecraft game, SceneCamera camera, float partialTicks) {
        entityLights.draw(game, camera, partialTicks, atlas == null ? null : atlas.pbr);
    }

    public void setMaxBlockLights(int maxLights) { lights.setMaxLights(maxLights); }
    public int maxBlockLights() { return lights.maxLights(); }

    public long waterCameraMedium() { return waterMaterial.cameraMedium(); }

    public void recordExplosion(World world, double x, double y, double z, float strength) {
        entityLights.explosion(world, x, y, z, strength);
    }

    public ChunkManager.OpaqueStatus opaqueStatus(int x, int y, int z, Object owner, int buildTime) {
        return chunks.opaqueStatus(x, y, z, owner, buildTime);
    }

    public boolean coversOpaque(int x, int y, int z, Object owner, int buildTime) {
        return chunks.coversOpaque(x, y, z, owner, buildTime);
    }

    public boolean coversOpaqueWithoutOptics(int x, int y, int z, Object owner, int buildTime) {
        return chunks.coversOpaqueWithoutOptics(x, y, z, owner, buildTime);
    }

    public boolean hasLiveOpaque(int x, int y, int z, Object owner, int buildTime) {
        return chunks.hasLiveOpaque(x, y, z, owner, buildTime);
    }

    public String diagnoseOpaque(int x, int y, int z, Object owner, int buildTime) {
        return chunks.diagnoseOpaque(x, y, z, owner, buildTime);
    }

    public ChunkManager.TranslucentCoverage translucentCoverage(List<TerrainSection.Build> builds, boolean water, boolean glass) {
        return chunks.translucentCoverage(builds, water && !waterUploadFailed, glass && !glassUploadFailed);
    }

    public ChunkManager.CaptureStatus captureStatus() { return chunks.captureStatus(); }

    public boolean ownsTranslucentSection(int x, int y, int z, Object owner, int buildTime, boolean water, boolean glass) {
        return chunks.ownsTranslucentSection(x, y, z, owner, buildTime, water && !waterUploadFailed,
                glass && !glassUploadFailed);
    }

    public long blockAtlasAlbedo(int hostTexture) {
        return atlas == null ? 0 : atlas.albedoFor(hostTexture);
    }

    public RemixMaterialStore.Material createBlockAtlasEntityMaterial(RemixMaterialStore store) {
        return atlas == null ? null : atlas.createEntityCutoutMaterial(store);
    }

    public boolean collectTranslucentGeometry(List<TerrainSection.Build> builds, List<DepthGeometry> water,
            List<DepthGeometry> glass, List<DepthGeometry> fallback, List<TerrainSection.Build> unresolved) {
        return chunks.collectTranslucentGeometry(builds, waterUploadFailed ? fallback::add : water::add,
                glassUploadFailed ? fallback::add : glass::add, fallback::add, unresolved::add);
    }

    public int drawPrepared(double cameraX, double cameraY, double cameraZ, int originX, int originZ,
            boolean drawWater, boolean drawGlass, boolean drawClearGlass, boolean solidDistantLeaves,
            Predicate<TerrainSection> withinRange, Predicate<TerrainSection> clearGlassReady) {
        visibleWater.clear();
        visibleClearGlass.clear();
        visibleMachines.clear();
        distantLeaves.clear();
        if (atlas != null) atlas.animations.usage.beginFrame();
        boolean gatherLights = lights.beginFrame(cameraX, cameraY, cameraZ, originX, originZ);
        int drawn = chunks.draw(new ChunkManager.DrawState(cameraX, cameraY, cameraZ, originX, originZ,
                drawWater && !waterUploadFailed, drawGlass && !glassUploadFailed,
                drawClearGlass && !clearGlassUploadFailed, solidDistantLeaves,
                terrainBlend.nativePtr, distantLeafBlend.nativePtr, decalBlend.nativePtr), withinRange, clearGlassReady,
                (data, usesAtlas, machines, solidLeaves, water) -> {
                    if (usesAtlas) atlas.animations.usage.use(data.atlasCells());
                    if (machines != null) visibleMachines.add(machines);
                    if (solidLeaves != null) distantLeaves.add(solidLeaves);
                    if (water != null) visibleWater.add(water);
                    if (gatherLights) lights.gather(data.lightSources());
                }, visibleClearGlass::add);
        lights.draw();
        if (atlas != null) atlas.animations.flush();
        return drawn;
    }

    public List<DepthGeometry> visibleWater() { return visibleWater; }
    public List<DepthGeometry> visibleClearGlass() { return visibleClearGlass; }
    public List<DepthGeometry> visibleMachines() { return visibleMachines; }
    public List<DepthGeometry> distantLeaves() { return distantLeaves; }

    private final class CapturedTerrain implements ChunkManager.Host<Minecraft, TerrainSurface, DepthGeometry, SectionData> {
        @Override public Predicate<TerrainSection> streamingPriority() { return visibleMiss; }

        @Override
        public boolean prepareMaterials(Minecraft game) {
            if (atlas == null) atlas = TerrainAtlas.acquire(game, api, rendererScene, () -> nextHash++, optics());
            if (atlas == null) return false;
            if (partition == null) {
                var base = TerrainDecals.Bounds.of(Blocks.grass.getIcon(2, 0));
                var overlay = TerrainDecals.Bounds.of(BlockGrass.getIconSideOverlay());
                var index = atlas.pbr.partitionIndex();
                var tiles = canTileStaticFaces() ? atlas.pbr.staticTiles() : null;
                partition = sources -> {
                    var split = partitionSurfaces(sources, index, base, overlay);
                    return tiles == null ? split : tiles.merge(split);
                };
            }
            return true;
        }

        @Override public List<TerrainSurface> splitSurfaces(List<TerrainSurface> surfaces) {
            return partition.apply(surfaces);
        }

        @Override public UnaryOperator<List<TerrainSurface>> workerSplit() { return partition; }

        @Override public TerrainSectionMeshes<DepthGeometry, SectionData> buildSection(Minecraft game,
                TerrainSection section, List<TerrainSurface> surfaces) {
            var lighting = BlockLights.read(game.theWorld, section, atlas.pbr);
            var ae2 = atlas.pbr.hasAe2Sprites() ? new Ae2FaceLighting(game.theWorld, section) : null;
            return upload(game, section, TerrainFaceLayers.splitDecorativeFaces(surfaces, lighting, section, game.theWorld,
                    ae2 == null ? null : atlas.pbr::ae2FaceAt, ae2 == null ? null : ae2::state),
                    lighting.lamps());
        }

        @Override public void requestRebuild(Minecraft game, TerrainSection section) {
            game.renderGlobal.markBlocksForUpdate(section.x(), section.y(), section.z(),
                    section.x() + 15, section.y() + 15, section.z() + 15);
        }

        @Override public void releaseDepth(DepthGeometry geometry) { freeDepthGeometry(geometry); }

        @Override
        public void sectionChanged(SectionData previous, SectionData replacement) {
            var previousLights = previous == null ? List.of() : previous.lightSources();
            var newLights = replacement == null ? List.of() : replacement.lightSources();
            if (!newLights.equals(previousLights)) lights.invalidate();
        }
    }

    private TerrainSectionMeshes<DepthGeometry, SectionData> upload(Minecraft game, TerrainSection section,
            List<TerrainSurface> surfaces,
            List<BlockLights.Source> sources) {
        int groupMask = 0;
        boolean hasHostWater = false;
        for (int i = 0, n = surfaces.size(); i < n; i++) {
            var surface = surfaces.get(i);
            var layer = surface.layer();
            groupMask |= 1 << layer.group().ordinal();
            if (layer.isClearGlass()) groupMask |= 1 << DrawGroup.CLEAR_CUTOUT.ordinal();
            if (layer.isWater() && !surface.synthesized()) hasHostWater = true;
        }
        var usage = atlas.animations.usage;
        var atlasCells = usage.beginSection();
        var meshLights = new ArrayList<>(sources);
        var opaque = (groupMask & (1 << DrawGroup.OPAQUE.ordinal())) != 0
                ? uploadLayer(section, surfaces, DrawGroup.OPAQUE, game, atlasCells, meshLights, false) : null;
        TerrainSectionMeshes.Layer<DepthGeometry> leaves = null;
        if ((groupMask & (1 << DrawGroup.LEAVES.ordinal())) != 0) {
            try {
                leaves = uploadLayer(section, surfaces, DrawGroup.LEAVES, game, atlasCells, meshLights, false);
            } catch (RuntimeException | LinkageError error) {
                if (opaque != null) discardAfterFailure(error, () -> opaque.discard(TerrainScene::freeDepthGeometry));
                throw error;
            }
        }
        TerrainSectionMeshes.Layer<DepthGeometry> water = null;
        if (!waterUploadFailed && (groupMask & (1 << DrawGroup.WATER.ordinal())) != 0) {
            try {
                water = uploadLayer(section, surfaces, DrawGroup.WATER, game, atlasCells, meshLights, hasHostWater);
            } catch (RuntimeException | LinkageError error) {
                waterUploadFailed = true;
                LogManager.getLogger("RTXRemixGTNH").warn("RTX Remix water mesh upload failed. Keeping rasterized water.", error);
            }
        }
        TerrainSectionMeshes.Layer<DepthGeometry> glass = null;
        if (!glassUploadFailed && (groupMask & (1 << DrawGroup.GLASS.ordinal())) != 0) {
            try {
                glass = uploadLayer(section, surfaces, DrawGroup.GLASS, game, atlasCells, meshLights, false);
            } catch (RuntimeException | LinkageError error) {
                glassUploadFailed = true;
                LogManager.getLogger("RTXRemixGTNH").warn("RTX Remix glass mesh upload failed. Keeping rasterized transparency.", error);
            }
        }
        TerrainSectionMeshes.Layer<DepthGeometry> clearCutout = null;
        TerrainSectionMeshes.Layer<DepthGeometry> clearNative = null;
        TerrainSectionMeshes.Layer<DepthGeometry> decal = null;
        try {
            if ((groupMask & (1 << DrawGroup.DECAL.ordinal())) != 0) {
                decal = uploadLayer(section, surfaces, DrawGroup.DECAL, game, atlasCells, meshLights, false);
            }
            if ((groupMask & (1 << DrawGroup.CLEAR_CUTOUT.ordinal())) != 0) {
                clearCutout = uploadLayer(section, surfaces, DrawGroup.CLEAR_CUTOUT, game, atlasCells, meshLights, false);
                if (clearCutout != null && !clearGlassUploadFailed) {
                    try {
                        clearNative = uploadLayer(section, surfaces, DrawGroup.CLEAR_VOLUME, game, atlasCells, meshLights, false);
                    } catch (RuntimeException | LinkageError error) {
                        clearGlassUploadFailed = true;
                        LogManager.getLogger("RTXRemixGTNH").warn("RTX Remix clear glass upload failed. Keeping its cutout mesh.", error);
                    }
                }
            }
            var clearGlass = clearCutout == null ? null : new TerrainSectionMeshes.ClearGlass<>(clearCutout, clearNative);
            boolean needFallback = (groupMask & (1 << DrawGroup.FALLBACK.ordinal())) != 0
                    || (water == null && (groupMask & (1 << DrawGroup.WATER.ordinal())) != 0)
                    || (glass == null && (groupMask & (1 << DrawGroup.GLASS.ordinal())) != 0);
            DepthGeometry fallbackDepth = needFallback
                    ? uploadTranslucentFallback(section, surfaces, water == null, glass == null) : null;
            return new TerrainSectionMeshes<>(opaque, decal, leaves, water, glass, clearGlass,
                    fallbackDepth,
                    new SectionData(BlockLights.uniqueSources(meshLights), usage.finishSection(atlasCells)));
        } catch (RuntimeException | LinkageError error) {
            if (decal != null) discardLayerAfterFailure(error, decal);
            if (clearNative != null) discardLayerAfterFailure(error, clearNative);
            if (clearCutout != null) discardLayerAfterFailure(error, clearCutout);
            if (glass != null) discardLayerAfterFailure(error, glass);
            if (water != null) discardLayerAfterFailure(error, water);
            if (leaves != null) discardLayerAfterFailure(error, leaves);
            if (opaque != null) discardLayerAfterFailure(error, opaque);
            throw error;
        }
    }

    private static void discardLayerAfterFailure(Throwable error, TerrainSectionMeshes.Layer<DepthGeometry> layer) {
        discardAfterFailure(error, () -> layer.discard(TerrainScene::freeDepthGeometry));
    }

    private static final int[] FALLBACK_TRIANGLES = {0, 1, 2, 2, 3, 0};

    private DepthGeometry uploadTranslucentFallback(TerrainSection section, List<TerrainSurface> surfaces,
            boolean waterFallback, boolean glassFallback) {
        int quads = 0;
        for (int i = 0, n = surfaces.size(); i < n; i++) {
            var surface = surfaces.get(i);
            if (!surface.synthesized() && (surface.layer() == Layer.TRANSLUCENT_FALLBACK
                    || (waterFallback && surface.layer().isWater())
                    || (glassFallback && surface.layer().usesVolumePass()))) {
                quads += surface.vertexCount() / 4;
            }
        }
        if (quads == 0) return null;
        var positions = MemoryUtil.memAllocFloat(quads * FALLBACK_TRIANGLES.length * 3);
        try {
            var corner = new Vector3f();
            for (int i = 0, n = surfaces.size(); i < n; i++) {
                var surface = surfaces.get(i);
                if (surface.synthesized() || !(surface.layer() == Layer.TRANSLUCENT_FALLBACK
                        || (waterFallback && surface.layer().isWater())
                        || (glassFallback && surface.layer().usesVolumePass()))) continue;
                int stride = surface.prepared() ? HardcodedVertex.STRIDE : surface.format().stride;
                var vertices = ByteBuffer.wrap(surface.data()).order(surface.prepared()
                        ? ByteOrder.nativeOrder() : ByteOrder.LITTLE_ENDIAN);
                for (int quad = 0; quad < vertices.limit(); quad += stride * 4) {
                    for (int vertex : FALLBACK_TRIANGLES) {
                        int offset = quad + vertex * stride;
                        if (surface.prepared()) {
                            corner.set(vertices.getFloat(offset), vertices.getFloat(offset + 4), vertices.getFloat(offset + 8));
                        } else {
                            surface.format().readPosition(vertices, offset, corner);
                        }
                        positions.put(corner.x).put(corner.y).put(corner.z);
                    }
                }
            }
            return createDepthGeometry(section, positions.flip());
        } finally {
            MemoryUtil.memFree(positions);
        }
    }

    private boolean canTileStaticFaces() {
        if (atlas.stone != null || !RemixClient.booleanProperty("rtxremix.gtnh.mergeStaticTerrain", true)) return false;
        try {
            String enabled = api.getConfigVariableResolved("rtx.materials.enableUvBoundsLooping");
            return "1".equals(enabled) || Boolean.parseBoolean(enabled);
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    private static List<TerrainSurface> partitionSurfaces(List<TerrainSurface> sources,
            AtlasMaterials.PartitionIndex index, TerrainDecals.Bounds base, TerrainDecals.Bounds overlay) {
        var layers = TerrainDecals.splitCaptured(sources, base, overlay, index.decals() == null ? null : index::decalAt);
        var split = mergeMachineSurfaces(splitCeleritasAtlasLayers(layers, index));
        return index.sss() == null ? split : splitSubsurfaceLayers(split, index::hasSssAt);
    }

    private static List<TerrainSurface> splitCeleritasAtlasLayers(List<TerrainSurface> sources,
            AtlasMaterials.PartitionIndex index) {
        var surfaces = new ArrayList<TerrainSurface>(sources.size());
        for (var source : sources) {
            boolean cutout = source.layer() == Layer.CUTOUT;
            if (source.format() == TerrainVertexFormat.FORGE || (!cutout && source.layer() != Layer.SOLID)) {
                surfaces.add(source);
                continue;
            }
            var format = source.format();
            int quadBytes = format.stride * 4;
            var input = ByteBuffer.wrap(source.data()).order(ByteOrder.LITTLE_ENDIAN);
            var layers = new Layer[]{source.layer(), Layer.TALL_GRASS, Layer.LEAVES, Layer.MACHINE};
            int[] counts = new int[layers.length];
            byte[] groups = new byte[input.limit() / quadBytes];
            for (int quad = 0; quad < groups.length; quad++) {
                int first = quad * quadBytes;
                int opposite = first + 2 * format.stride;
                float u = (format.readUv(input, first, 0) + format.readUv(input, opposite, 0)) * 0.5f;
                float v = (format.readUv(input, first, 1) + format.readUv(input, opposite, 1)) * 0.5f;
                Layer layer = cutout ? index.foliageAt(u, v) : null;
                var lampSprite = index.lampSpriteAt(u, v);
                // Celeritas can bake the coil foreground into the solid pass. Its transparent pixels need alpha testing.
                int group = lampSprite != null && lampSprite.heatingCoil() ? 3
                        : layer == Layer.TALL_GRASS ? 1 : layer == Layer.LEAVES ? 2 : 0;
                groups[quad] = (byte) group;
                counts[group]++;
            }
            if (counts[0] == groups.length) {
                surfaces.add(source);
                continue;
            }
            var data = new byte[layers.length][];
            int[] offsets = new int[layers.length];
            for (int i = 0; i < layers.length; i++) {
                data[i] = new byte[counts[i] * quadBytes];
            }
            for (int quad = 0; quad < groups.length; quad++) {
                int group = groups[quad];
                System.arraycopy(source.data(), quad * quadBytes, data[group], offsets[group], quadBytes);
                offsets[group] += quadBytes;
            }
            for (int i = 0; i < layers.length; i++) {
                if (counts[i] != 0) surfaces.add(new TerrainSurface(format, layers[i], data[i]));
            }
        }
        return surfaces;
    }

    @FunctionalInterface
    interface UvPredicate {
        boolean test(float u, float v);
    }

    static List<TerrainSurface> splitSubsurfaceLayers(List<TerrainSurface> sources, UvPredicate hasSssAt) {
        var surfaces = new ArrayList<TerrainSurface>(sources.size());
        for (var source : sources) {
            var layer = source.layer();
            boolean eligible = source.emission() == null && (layer == Layer.SOLID || layer == Layer.CUTOUT
                    || layer == Layer.FOLIAGE || layer == Layer.TALL_GRASS || layer == Layer.LEAVES);
            if (!eligible || source.data().length == 0) {
                surfaces.add(source);
                continue;
            }
            var format = source.format();
            boolean prepared = source.prepared();
            int stride = prepared ? HardcodedVertex.STRIDE : format.stride;
            int quadBytes = stride * 4;
            int quadCount = source.data().length / quadBytes;
            if (quadCount == 0) {
                surfaces.add(source);
                continue;
            }
            var input = ByteBuffer.wrap(source.data()).order(prepared ? ByteOrder.nativeOrder() : ByteOrder.LITTLE_ENDIAN);
            var flags = new boolean[quadCount];
            int sssCount = 0;
            for (int quad = 0; quad < quadCount; quad++) {
                int first = quad * quadBytes;
                int opposite = first + 2 * stride;
                float u = prepared ? (input.getFloat(first + 24) + input.getFloat(opposite + 24)) * 0.5f
                        : (format.readUv(input, first, 0) + format.readUv(input, opposite, 0)) * 0.5f;
                float v = prepared ? (input.getFloat(first + 28) + input.getFloat(opposite + 28)) * 0.5f
                        : (format.readUv(input, first, 1) + format.readUv(input, opposite, 1)) * 0.5f;
                if (hasSssAt.test(u, v)) {
                    flags[quad] = true;
                    sssCount++;
                }
            }
            if (sssCount == 0) {
                surfaces.add(source);
            } else if (sssCount == quadCount) {
                surfaces.add(source.withSubsurface(true));
            } else {
                byte[] regular = new byte[(quadCount - sssCount) * quadBytes];
                byte[] sss = new byte[sssCount * quadBytes];
                int regularOffset = 0;
                int sssOffset = 0;
                for (int quad = 0; quad < quadCount; quad++) {
                    if (flags[quad]) {
                        System.arraycopy(source.data(), quad * quadBytes, sss, sssOffset, quadBytes);
                        sssOffset += quadBytes;
                    } else {
                        System.arraycopy(source.data(), quad * quadBytes, regular, regularOffset, quadBytes);
                        regularOffset += quadBytes;
                    }
                }
                surfaces.add(new TerrainSurface(format, layer, regular, prepared, source.media(), source.emission(),
                        source.synthesized(), false, source.meshFlags()));
                surfaces.add(new TerrainSurface(format, layer, sss, prepared, source.media(), source.emission(),
                        source.synthesized(), true, source.meshFlags()));
            }
        }
        return surfaces;
    }

    static List<TerrainSurface> mergeMachineSurfaces(List<TerrainSurface> sources) {
        int machineCount = 0;
        for (var source : sources) {
            if (isMergeableMachine(source)) machineCount++;
        }
        if (machineCount <= 1) return sources;
        var consumed = new boolean[sources.size()];
        var result = new ArrayList<TerrainSurface>(sources.size());
        for (int i = 0; i < sources.size(); i++) {
            if (consumed[i]) continue;
            var source = sources.get(i);
            if (!isMergeableMachine(source)) {
                result.add(source);
                continue;
            }
            var format = source.format();
            int total = source.data().length;
            var group = new ArrayList<TerrainSurface>(2);
            group.add(source);
            for (int j = i + 1; j < sources.size(); j++) {
                if (consumed[j]) continue;
                var candidate = sources.get(j);
                if (!isMergeableMachine(candidate) || candidate.format() != format) continue;
                if (total + candidate.data().length > MAX_MESH_BYTES) break;
                total += candidate.data().length;
                group.add(candidate);
                consumed[j] = true;
            }
            if (group.size() == 1) {
                result.add(source);
                continue;
            }
            byte[] combined = new byte[total];
            int offset = 0;
            for (var part : group) {
                System.arraycopy(part.data(), 0, combined, offset, part.data().length);
                offset += part.data().length;
            }
            result.add(new TerrainSurface(format, Layer.MACHINE, combined));
        }
        return result;
    }

    private static boolean isMergeableMachine(TerrainSurface source) {
        return !source.prepared() && source.layer() == Layer.MACHINE
                && source.media() == null && source.emission() == null && !source.synthesized();
    }

    private TerrainSectionMeshes.Layer<DepthGeometry> uploadLayer(TerrainSection section, List<TerrainSurface> sources,
            DrawGroup group, Minecraft game, BitSet atlasCells, List<BlockLights.Source> meshLights, boolean hasHostWater) {
        var surfaces = new ArrayList<MeshUploader.Source>(sources.size());
        for (int i = 0, n = sources.size(); i < n; i++) {
            var source = sources.get(i);
            if (source.layer().group() != group && !(source.layer().isClearGlass() && group == DrawGroup.CLEAR_CUTOUT)) continue;
            var stone = atlas.stone;
            if (stone != null && source.layer() == Layer.SOLID && source.emission() == null && !source.subsurface()) {
                var split = stone.split(source);
                var part = split.stone();
                if (part != null) {
                    surfaces.add(new MeshUploader.Source(part.vertexCount(), false, vertices ->
                            new MeshUploader.WrittenSurface(part.vertexCount(), stone.write(part, vertices))));
                }
                source = split.atlas();
                if (source == null) continue;
            }
            var regular = source;
            boolean includeInDepth = group == DrawGroup.WATER
                    ? (!source.synthesized() || !hasHostWater)
                    : (group != DrawGroup.OPAQUE && group != DrawGroup.CLEAR_CUTOUT && group != DrawGroup.DECAL)
                            || source.layer() == Layer.MACHINE;
            if (atlas.usesGlassDyes(source.layer()) && source.media() != null) {
                for (var batch : StainedGlassVolumes.split(source)) {
                    var part = batch.surface();
                    surfaces.add(new MeshUploader.Source(part.vertexCount(), includeInDepth, vertices ->
                            prepareSurface(vertices, section, part, group, game, atlasCells, meshLights, batch.dye())));
                }
            } else {
                surfaces.add(new MeshUploader.Source(source.vertexCount(), includeInDepth, vertices ->
                        prepareSurface(vertices, section, regular, group, game, atlasCells, meshLights, -1)));
            }
        }
        if (surfaces.isEmpty()) return null;
        // The terrain depth masks use OpenGL winding, inverse of the Remix mesh.
        var upload = meshUploader.upload(terrainMeshes, surfaces, MeshUploader.DepthWinding.REVERSED,
                positions -> createDepthGeometry(section, positions));
        return new TerrainSectionMeshes.Layer<>(upload.mesh(), upload.depthGeometry());
    }

    private MeshUploader.WrittenSurface prepareSurface(ByteBuffer vertices, TerrainSection section,
            TerrainSurface source, DrawGroup group, Minecraft game, BitSet atlasCells, List<BlockLights.Source> meshLights,
            int dye) {
        int count = source.vertexCount();
        source.writeRemixVertices(vertices);
        var layer = source.layer();
        // Work within one material/dye and one submission only. Opposite windings, CTM
        // borders, layer offsets and intentional overlays differ in their vertex bytes.
        if (layer == Layer.DECAL || group == DrawGroup.WATER || group == DrawGroup.GLASS
                || group == DrawGroup.CLEAR_VOLUME || group == DrawGroup.CLEAR_CUTOUT) {
            count = TerrainFaceLayers.removeIdenticalQuads(vertices, count);
        }
        if (layer == Layer.DECAL) {
            TerrainDecals.writeBounds(vertices, count, BlockGrass.getIconSideOverlay(), atlas.pbr::decalSpriteAt);
        }
        if (layer.isWater()) {
            if (source.media() != null) source.media().separate(vertices, count, TerrainMediaSnapshot.mediumId(Layer.WATER, 0));
            applyWaterTexcoords(vertices, count, section.x(), section.y(), section.z());
            return new MeshUploader.WrittenSurface(count, waterMaterial.get(game.mcDataDir.toPath(), layer));
        }
        if (layer == Layer.STAINED_GLASS_PANE || layer == Layer.CHISEL_STAINED_GLASS_PANE
                || (layer == Layer.CLEAR_GLASS_PANE && group == DrawGroup.CLEAR_VOLUME)) {
            count = StainedGlassPaneFaces.removeOverlappingCaps(vertices,
                    layer == Layer.STAINED_GLASS_PANE ? source.media() : null);
        }
        if (layer == Layer.BUILDCRAFT_OIL) count = TerrainFaceLayers.retainOutwardFluidFaces(vertices, count);
        if (layer.isDoubleSidedGlass()) count = TerrainFaceLayers.retainOutwardCubeFaces(vertices, count);
        if ((group == DrawGroup.GLASS || group == DrawGroup.CLEAR_VOLUME) && source.media() != null) {
            if (layer == Layer.STAINED_GLASS) source.media().separateStainedGlass(vertices, count);
            else source.media().separate(vertices, count);
        }
        if (group == DrawGroup.CLEAR_VOLUME && layer.isInsetClearGlass()) {
            TerrainFaceLayers.insetFlushCubeFaces(vertices, count,
                    com.nvidia.rtxremix.core.TranslucentMediaBoundary.MEDIA_GAP);
        }
        if (layer == Layer.MACHINE || layer == Layer.GRASS_BLOCK) {
            count = TerrainFaceLayers.removeIdenticalQuads(vertices, count);
            TerrainFaceLayers.separate(vertices, count);
        }
        if (layer == Layer.CUTOUT) {
            // RemixMeshStore submits single-sided instances. A shared leaf or frame boundary
            // needs both windings, even when the atlas rectangle is identical.
            count = TerrainFaceLayers.removeIdenticalQuads(vertices, count);
        }
        if (layer == Layer.TALL_GRASS && source.format() != TerrainVertexFormat.FORGE) {
            // Keep both opposite-wound quads from 1.7.10 drawCrossedSquares so single-sided terrain
            // instances render front and back with matching UVs and Angelica depth.
            TerrainFaceLayers.restoreGrassTint(vertices, count, section, game.theWorld);
        }
        if (source.emission() == null && (layer == Layer.MACHINE || layer == Layer.CUTOUT || layer == Layer.DECAL)) {
            TerrainFaceLayers.collectLamps(vertices, count, atlas.pbr, section, meshLights);
        }
        atlas.animations.collectCells(vertices, count, atlasCells,
                (source.meshFlags() & MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS) != 0);
        return new MeshUploader.WrittenSurface(count,
                atlas.material(group == DrawGroup.CLEAR_CUTOUT ? Layer.CUTOUT : layer, source.emission(), dye,
                        group != DrawGroup.CLEAR_CUTOUT && source.subsurface()), source.meshFlags());
    }

    private DepthGeometry createDepthGeometry(TerrainSection section, FloatBuffer positions) {
        return depthBuffers.add(section, positions);
    }

    public static DepthGeometry createDepthGeometry(int x, int y, int z, FloatBuffer positions) {
        int buffer = glCreateBuffers();
        if (buffer == 0) throw new IllegalStateException("Unable to allocate terrain depth geometry");
        try {
            glNamedBufferStorage(buffer, positions, 0);
            return new DepthGeometry(buffer, positions.remaining() / 3, x, y, z);
        } catch (RuntimeException | LinkageError error) {
            try {
                glDeleteBuffers(buffer);
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    public static void applyWaterTexcoords(ByteBuffer vertices, int count, int ox, int oy, int oz) {
        for (int index = 0; index < count; index++) {
            int offset = index * HardcodedVertex.STRIDE;
            float x = vertices.getFloat(offset) + ox;
            float y = vertices.getFloat(offset + 4) + oy;
            float z = vertices.getFloat(offset + 8) + oz;
            float nx = Math.abs(vertices.getFloat(offset + 12));
            float ny = Math.abs(vertices.getFloat(offset + 16));
            float nz = Math.abs(vertices.getFloat(offset + 20));
            float u = nx > ny && nx > nz ? z : x;
            float v = ny >= nx && ny >= nz ? z : y;
            vertices.putFloat(offset + 24, u / WaterMaterial.NORMAL_TILE_SIZE)
                    .putFloat(offset + 28, v / WaterMaterial.NORMAL_TILE_SIZE);
            vertices.putInt(offset + 32, -1);
        }
    }

    public void recordAtlasUpload(int[] argb, int width, int height, int x, int y) {
        if (atlas != null) atlas.animations.record(argb, width, height, x, y);
    }

    public void resetHostState() {
        if (atlas != null) atlas.animations.usage.beginFrame();
        visibleWater.clear();
        visibleClearGlass.clear();
        visibleMachines.clear();
        distantLeaves.clear();
        lights.reset();
        entityLights.reset();
    }

    public void closeHostResources() {
        SceneCleanup.runAll(this::resetHostState, terrainBlend::freeNative, distantLeafBlend::freeNative,
                decalBlend::freeNative);
    }

    public String status() {
        var capture = chunks.captureStatus();
        return (terrainMeshes.retained() ? "retained terrain, " : "immediate terrain, ")
                + chunks.residentCount() + " uploaded sections, " + capture.pending() + " queued ("
                + (capture.bytes() >> 20) + " MiB), "
                + (capture.asynchronous() ? capture.preparing() + " async sections, "
                        + capture.deferred() + " deferred captures, " : "")
                + (atlas == null && capture.pending() != 0 ? "waiting for block atlas, " : "")
                + (terrainMeshes.retained() ? terrainMeshes.retirementCount() + " retiring meshes, " : "")
                + chunks.submittedDistance() + " blocks to farthest submitted section, "
                + rejectedSections + " skipped buffers, " + lights.activeCount() + " block lights, "
                + lights.indicatorCount() + " machine lamps, " + entityLights.activeCount() + " dynamic lights, "
                + (atlas == null ? 0 : atlas.animations.updatedRegions()) + " animated atlas updates, "
                + (atlas != null && atlas.pbr.staticTiles() != null
                        ? atlas.pbr.staticTiles().savedQuads() + " static quads merged, " : "")
                + distantLeaves.size() + " solid leaf sections";
    }

    public int indicatorCount() { return lights.indicatorCount(); }

    private static void discardAfterFailure(Throwable failure, Runnable discard) {
        try {
            discard.run();
        } catch (RuntimeException | LinkageError cleanup) {
            if (cleanup != failure) failure.addSuppressed(cleanup);
        }
    }

    public static void freeDepthGeometry(DepthGeometry geometry) {
        if (geometry.storage() != null) geometry.storage().release(geometry.first(), geometry.vertices());
        else glDeleteBuffers(geometry.buffer());
    }

    public void releaseAtlas() {
        partition = null;
        optics = null;
        if (atlas != null) {
            atlas.close();
            atlas = null;
        }
    }

    public void releaseWaterMaterials() { waterMaterial.close(); }

    private record SectionData(List<BlockLights.Source> lightSources, AtlasCellUsage.Section atlasCells) {}

    public static Layer waterLayer(BiomeGenBase biome) {
        if (BiomeDictionary.isBiomeOfType(biome, BiomeDictionary.Type.SWAMP)) return Layer.WATER_SWAMP;
        if (BiomeDictionary.isBiomeOfType(biome, BiomeDictionary.Type.COLD)) return Layer.WATER_COLD;
        return Layer.WATER;
    }

    public enum Layer {
        SOLID, CUTOUT, MACHINE, GRASS_BLOCK, FOLIAGE, TALL_GRASS, LEAVES, WATER("vanilla:water"), WATER_COLD, WATER_SWAMP,
        TRANSLUCENT_FALLBACK, HOST_CUTOUT, STAINED_GLASS("vanilla:stained_glass"), STAINED_GLASS_PANE("vanilla:stained_glass_pane"),
        CLEAR_GLASS("vanilla:clear_glass"), CLEAR_GLASS_PANE("vanilla:clear_glass_pane"), ICE("vanilla:ice"),
        IC2_REINFORCED_GLASS("gtnh:ic2_reinforced_glass"),
        BW_BOROSILICATE_GLASS("gtnh:bw_borosilicate_glass"),
        BW_HIGH_TIER_BOROSILICATE_GLASS("gtnh:bw_high_tier_borosilicate_glass"),
        BW_EXTRA_BOROSILICATE_GLASS("gtnh:bw_borosilicate_glass"),
        BW_TRANSPARENT_BOROSILICATE_GLASS("gtnh:bw_transparent_borosilicate_glass"),
        GT_CHEMICAL_GLASS("gtnh:gt_chemical_glass"),
        GT_UV_GLASS("gtnh:gt_uv_glass"),
        GT_INFINITY_GLASS("gtnh:gt_exotic_glass"),
        GT_QUARK_GLASS("gtnh:gt_quark_glass"),
        GT_HAWKING_GLASS("gtnh:gt_hawking_glass"),
        GT_NANITE_SHIELDING_GLASS("gtnh:gt_nanite_shielding_glass"),
        GT_EXOFOUNDRY_GLASS("gtnh:gt_exofoundry_glass"),
        GT_NANOCHIP_GLASS("gtnh:gt_nanochip_glass"),
        GT_BEC_GLASS("gtnh:gt_bec_glass"),
        GT_REINFORCED_GLASS("gtnh:gt_reinforced_glass"),
        GT_TINTED_INDUSTRIAL_GLASS("gtnh:gt_tinted_industrial_glass"),
        GT_TINTED_INDUSTRIAL_GLASS_BLACK("gtnh:gt_tinted_industrial_glass_black"),
        GG_ANTIMATTER_GLASS("gtnh:gg_antimatter_glass"),
        BLOOD_STAINED_GLASS("gtnh:blood_stained_glass"),
        BOTANIA_MANA_GLASS("gtnh:botania_mana_glass"),
        BOTANIA_ELF_GLASS("gtnh:botania_elf_glass"),
        BOTANIA_BIFROST_GLASS("gtnh:botania_bifrost_glass"),
        THAUMCRAFT_WARDED_GLASS("gtnh:thaumcraft_warded_glass"),
        TECTECH_QUANTUM_GLASS("gtnh:tectech_quantum_glass"),
        TECTECH_GODFORGE_GLASS("gtnh:tectech_godforge_glass"),
        ENDERIO_QUARTZ_GLASS("gtnh:enderio_fused_quartz"),
        ENDERIO_ENLIGHTENED_GLASS("gtnh:enderio_enlightened_glass"),
        ENDERIO_DARK_GLASS("gtnh:enderio_dark_glass"),
        AE2_QUARTZ_GLASS("gtnh:ae2_quartz_glass"),
        AE2_QUARTZ_LAMP("gtnh:ae2_quartz_lamp"),
        FUTURE_GLASS("gtnh:future_glass"), TINKERS_STAINED_GLASS("gtnh:tinkers_stained_glass"),
        ZTONES_GLASS("gtnh:ztones_glass"),
        TINKERS_STAINED_GLASS_PANE("gtnh:tinkers_stained_glass_pane"),
        CHISEL_BUBBLE_GLASS("gtnh:chisel_bubble_glass"), CHISEL_PANEL_GLASS("gtnh:chisel_panel_glass"),
        CHISEL_FANCY_GLASS("gtnh:chisel_fancy_glass"), CHISEL_BORDERLESS_GLASS("gtnh:chisel_borderless_glass"),
        CHISEL_FORESTRY_GLASS("gtnh:chisel_forestry_glass"),
        CHISEL_STAINED_GLASS_PANE("gtnh:chisel_stained_glass_pane"),
        DECAL, BUILDCRAFT_OIL("gtnh:buildcraft_oil");

        private final String profileId;

        Layer() { this(null); }

        Layer(String profileId) { this.profileId = profileId; }

        String profileId() { return profileId; }

        public boolean isWater() { return this == WATER || this == WATER_COLD || this == WATER_SWAMP; }
        public boolean isGlass() {
            return switch (this) {
                case STAINED_GLASS, STAINED_GLASS_PANE, ICE,
                        BW_BOROSILICATE_GLASS, BW_HIGH_TIER_BOROSILICATE_GLASS,
                        BW_EXTRA_BOROSILICATE_GLASS, BW_TRANSPARENT_BOROSILICATE_GLASS,
                        GT_CHEMICAL_GLASS, GT_UV_GLASS, GT_INFINITY_GLASS, GT_QUARK_GLASS,
                        GT_HAWKING_GLASS, GT_NANITE_SHIELDING_GLASS, GT_EXOFOUNDRY_GLASS,
                        GT_NANOCHIP_GLASS, GT_BEC_GLASS, GT_REINFORCED_GLASS,
                        GT_TINTED_INDUSTRIAL_GLASS, GT_TINTED_INDUSTRIAL_GLASS_BLACK,
                        GG_ANTIMATTER_GLASS, BLOOD_STAINED_GLASS,
                        BOTANIA_MANA_GLASS, BOTANIA_ELF_GLASS, BOTANIA_BIFROST_GLASS,
                        THAUMCRAFT_WARDED_GLASS, TECTECH_QUANTUM_GLASS, TECTECH_GODFORGE_GLASS -> true;
                default -> isTexturedStainedGlass();
            };
        }
        public boolean isClearGlass() {
            return switch (this) {
                case CLEAR_GLASS, CLEAR_GLASS_PANE, IC2_REINFORCED_GLASS,
                        ENDERIO_QUARTZ_GLASS, ENDERIO_ENLIGHTENED_GLASS, ENDERIO_DARK_GLASS,
                        AE2_QUARTZ_GLASS, AE2_QUARTZ_LAMP -> true;
                default -> false;
            };
        }
        public boolean isIndustrialGlass() {
            return switch (this) {
                case IC2_REINFORCED_GLASS, BW_BOROSILICATE_GLASS, BW_HIGH_TIER_BOROSILICATE_GLASS,
                        BW_EXTRA_BOROSILICATE_GLASS, BW_TRANSPARENT_BOROSILICATE_GLASS,
                        GT_CHEMICAL_GLASS, GT_UV_GLASS, GT_INFINITY_GLASS, GT_QUARK_GLASS,
                        GT_HAWKING_GLASS, GT_NANITE_SHIELDING_GLASS, GT_EXOFOUNDRY_GLASS,
                        GT_NANOCHIP_GLASS, GT_BEC_GLASS, GT_REINFORCED_GLASS,
                        GT_TINTED_INDUSTRIAL_GLASS, GT_TINTED_INDUSTRIAL_GLASS_BLACK,
                        GG_ANTIMATTER_GLASS, BLOOD_STAINED_GLASS,
                        BOTANIA_MANA_GLASS, BOTANIA_ELF_GLASS, BOTANIA_BIFROST_GLASS,
                        THAUMCRAFT_WARDED_GLASS, TECTECH_QUANTUM_GLASS, TECTECH_GODFORGE_GLASS,
                        ENDERIO_QUARTZ_GLASS, ENDERIO_ENLIGHTENED_GLASS, ENDERIO_DARK_GLASS,
                        AE2_QUARTZ_GLASS, AE2_QUARTZ_LAMP -> true;
                default -> false;
            };
        }
        public boolean isTexturedStainedGlass() {
            return this == FUTURE_GLASS || this == TINKERS_STAINED_GLASS || this == TINKERS_STAINED_GLASS_PANE
                    || this == ZTONES_GLASS || isChiselGlass();
        }
        boolean isChiselGlass() {
            return switch (this) {
                case CHISEL_BUBBLE_GLASS, CHISEL_PANEL_GLASS, CHISEL_FANCY_GLASS, CHISEL_BORDERLESS_GLASS,
                        CHISEL_FORESTRY_GLASS, CHISEL_STAINED_GLASS_PANE -> true;
                default -> false;
            };
        }
        public boolean isCustomPassOneGlass() {
            return switch (this) {
                case TINKERS_STAINED_GLASS_PANE,
                        GT_CHEMICAL_GLASS, GT_UV_GLASS, GT_INFINITY_GLASS, GT_QUARK_GLASS,
                        GT_HAWKING_GLASS, GT_NANITE_SHIELDING_GLASS, GT_EXOFOUNDRY_GLASS,
                        GT_NANOCHIP_GLASS, GT_BEC_GLASS, GT_REINFORCED_GLASS,
                        GT_TINTED_INDUSTRIAL_GLASS, GT_TINTED_INDUSTRIAL_GLASS_BLACK,
                        THAUMCRAFT_WARDED_GLASS, TECTECH_QUANTUM_GLASS, TECTECH_GODFORGE_GLASS -> true;
                default -> isChiselGlass();
            };
        }
        public boolean isCustomPassZeroGlass() {
            return this == ENDERIO_QUARTZ_GLASS || this == ENDERIO_ENLIGHTENED_GLASS
                    || this == ENDERIO_DARK_GLASS || this == AE2_QUARTZ_GLASS || this == AE2_QUARTZ_LAMP;
        }
        public boolean isDoubleSidedGlass() {
            return this == TECTECH_QUANTUM_GLASS || this == TECTECH_GODFORGE_GLASS;
        }
        public boolean isInsetClearGlass() {
            return this == AE2_QUARTZ_GLASS || this == AE2_QUARTZ_LAMP;
        }
        boolean usesVolumePass() { return isGlass() || this == BUILDCRAFT_OIL; }

        public boolean isTranslucent() { return isWater() || usesVolumePass() || this == TRANSLUCENT_FALLBACK; }

        private DrawGroup group() {
            if (this == DECAL) return DrawGroup.DECAL;
            if (this == LEAVES) return DrawGroup.LEAVES;
            if (this == TRANSLUCENT_FALLBACK) return DrawGroup.FALLBACK;
            if (usesVolumePass()) return DrawGroup.GLASS;
            if (isClearGlass()) return DrawGroup.CLEAR_VOLUME;
            return isWater() ? DrawGroup.WATER : DrawGroup.OPAQUE;
        }
    }

    private enum DrawGroup { OPAQUE, DECAL, LEAVES, WATER, GLASS, CLEAR_CUTOUT, CLEAR_VOLUME, FALLBACK }

    public interface DepthStorage {
        void release(int first, int vertices);
    }

    public record DepthGeometry(int buffer, int vertices, int x, int y, int z, int first, DepthStorage storage,
            DepthBounds bounds) {
        public DepthGeometry(int buffer, int vertices, int x, int y, int z, int first, DepthStorage storage) {
            this(buffer, vertices, x, y, z, first, storage, null);
        }

        public DepthGeometry(int buffer, int vertices, int x, int y, int z) {
            this(buffer, vertices, x, y, z, 0, null);
        }
    }

    public record RawSurface(TerrainVertexFormat format, Layer layer, ByteBuffer vertices, boolean synthesized,
                             boolean owned) {
        public RawSurface(TerrainVertexFormat format, Layer layer, ByteBuffer vertices) {
            this(format, layer, vertices, false, false);
        }

        public RawSurface(TerrainVertexFormat format, Layer layer, ByteBuffer vertices, boolean synthesized) {
            this(format, layer, vertices, synthesized, false);
        }

        public static RawSurface owned(TerrainVertexFormat format, Layer layer, ByteBuffer vertices) {
            return new RawSurface(format, layer, vertices, false, true);
        }

        public static RawSurface ownedSynthesized(TerrainVertexFormat format, Layer layer, ByteBuffer vertices) {
            return new RawSurface(format, layer, vertices, true, true);
        }
    }
}
