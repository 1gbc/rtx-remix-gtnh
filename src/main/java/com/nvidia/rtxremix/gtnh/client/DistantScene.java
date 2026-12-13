package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCamera;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.world.World;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** Native Remix draws for the visible DH buffers. Leave unmatched/over-budget surfaces to DH. */
@Lwjgl3Aware
final class DistantScene {
    static final int DEFAULT_MAX_QUADS = 2_000_000;
    private static final int MAX_QUADS = Math.max(64_000, Math.min(4_000_000,
            Integer.getInteger("rtxremix.gtnh.dhMaxQuads", DEFAULT_MAX_QUADS)));
    private static final int UPLOAD_BUDGET_PER_FRAME = 64_000;
    private static final int CIRCLE_CLIP_STEP = 8;
    private static final double[] WATER_PROBE_SCALES = {1.0, 0.75, 0.5};
    private static final int[][] NORMAL = {{0,-1,0},{0,1,0},{0,0,-1},{0,0,1},{-1,0,0},{1,0,0}};
    interface WaterHost {
        Material waterMaterial(TerrainScene.Layer layer);
        long distantBlend();
        java.nio.FloatBuffer allocWaterPositions(int floats);
        void freeWaterPositions(java.nio.FloatBuffer positions);
        TerrainScene.DepthGeometry createWaterMask(int x, int y, int z, java.nio.FloatBuffer positions);
        void freeWaterMask(TerrainScene.DepthGeometry mask);
    }

    private final RendererScene scene;
    private final MeshUploader uploader;
    private final WaterHost defaultWaterHost;
    private final int maxQuads;
    private final int uploadBudget;
    private final Transform placement = new Transform();
    private final IdentityHashMap<byte[], Tile> cache = new IdentityHashMap<>();
    private final List<Tile> visible = new ArrayList<>();
    private Material ground;
    private int frame, resident, logged;
    private int builds, releases;
    private final List<Tile> shown = new ArrayList<>();
    private final List<TerrainScene.DepthGeometry> waterMasks = new ArrayList<>();
    private static final float WATER_OFFSET = 1f / 9f + 0.02f;
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
    List<TerrainScene.DepthGeometry> waterMasks() { return waterMasks; }
    private final Rim rim = new Rim();
    private boolean failed;

    private static final class Tile {
        final byte[] data;
        final int x,y,z;
        int maxX, maxZ;
        int seen, quads, wet, clipX, clipZ, radius, required;
        int cell;
        long landCells, waterCells;
        boolean emptySource;
        Mesh mesh;
        TerrainScene.DepthGeometry waterMask;

        Tile(byte[] data, int x, int y, int z) {
            this.data = data;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    DistantScene(RendererScene scene, MeshUploader uploader) {
        this(scene, uploader, null, MAX_QUADS, UPLOAD_BUDGET_PER_FRAME);
    }

    DistantScene(RendererScene scene, MeshUploader uploader, WaterHost waterHost, int maxQuads, int uploadBudget) {
        this.scene = scene;
        this.uploader = uploader;
        this.defaultWaterHost = waterHost;
        this.maxQuads = maxQuads;
        this.uploadBudget = uploadBudget;
    }

    int residentQuads() { return resident; }
    int cachedTileCount() { return cache.size(); }
    int shownTileCount() { return shown.size(); }
    int buildCount() { return builds; }
    int releaseCount() { return releases; }
    boolean isFailed() { return failed; }

    void begin() {
        waterMasks.clear();
        frame++;
        visible.clear();
        if ((frame & 3) != 0) return;
        var iterator = cache.values().iterator();
        while (iterator.hasNext()) {
            Tile tile = iterator.next();
            if (frame - tile.seen > 12) {
                release(tile);
                iterator.remove();
            }
        }
    }

    void capture(byte[] packed, int x, int y, int z) {
        if (failed || packed == null || visible.size() >= 2048) return;
        Tile tile = cache.get(packed);
        if (tile == null) {
            tile = new Tile(packed, x,y,z);
            cache.put(packed,tile);
        }
        if (tile.seen == frame || tile.x != x || tile.y != y || tile.z != z) return;
        tile.seen = frame;
        visible.add(tile);
    }

    void reset() {
        for (Tile tile : cache.values()) releaseWater(tile);
        waterMasks.clear();
        // RendererScene.clearTerrain has already released the mesh store.
        cache.clear();
        visible.clear();
        resident = logged = 0;
        shown.clear();
        failed = false;
    }

    void hideAll() {
        waterMasks.clear();
        hidePrevious(true);
    }

    private void hidePrevious(boolean all) {
        // Retained Remix instances outlive DH's draw list, even at a fixed origin.
        for (int i = 0; i < shown.size(); i++) {
            Tile tile = shown.get(i);
            if ((all || tile.seen != frame) && tile.mesh != null && tile.mesh.available()) tile.mesh.hide();
        }
        shown.clear();
    }

    private void freeWaterMask(TerrainScene.DepthGeometry mask) {
        if (mask == null) return;
        if (defaultWaterHost != null) defaultWaterHost.freeWaterMask(mask);
        else TerrainScene.freeDepthGeometry(mask);
    }

    private void releaseWater(Tile tile) {
        freeWaterMask(tile.waterMask);
        tile.waterMask = null;
    }

    private void release(Tile tile) {
        if (tile.mesh != null || tile.waterMask != null) releases++;
        releaseWater(tile);
        if (tile.mesh != null) {
            tile.mesh.retire();
            resident -= tile.quads;
            tile.mesh = null;
        }
        tile.quads = tile.wet = 0;
        tile.landCells = tile.waterCells = 0;
        tile.radius = 0;
    }

    static long tileDistanceSq(int tileX, int tileZ, int maxX, int maxZ, int cx, int cz) {
        long dx = (tileX + (maxX > 0 ? maxX / 2L : 32L)) - cx;
        long dz = (tileZ + (maxZ > 0 ? maxZ / 2L : 32L)) - cz;
        return dx * dx + dz * dz;
    }

    private static boolean needsRebuild(Tile tile, int cx, int cz, int radius) {
        if (tile.emptySource) return false;
        return tile.required > 0 || tile.radius != radius
                || ((tile.clipX != cx || tile.clipZ != cz) && !sameClip(tile, cx, cz));
    }

    boolean draw(SceneCamera camera, int chunks, TerrainScene terrain, World world) {
        WaterHost host = defaultWaterHost != null ? defaultWaterHost : new WaterHost() {
            @Override public Material waterMaterial(TerrainScene.Layer layer) { return terrain.distantWater(layer); }
            @Override public long distantBlend() { return terrain.distantBlend(); }
            @Override public java.nio.FloatBuffer allocWaterPositions(int floats) {
                return org.lwjgl.system.MemoryUtil.memAllocFloat(floats);
            }
            @Override public void freeWaterPositions(java.nio.FloatBuffer positions) {
                org.lwjgl.system.MemoryUtil.memFree(positions);
            }
            @Override public TerrainScene.DepthGeometry createWaterMask(int x, int y, int z, java.nio.FloatBuffer positions) {
                return TerrainScene.createDepthGeometry(x, y, z, positions);
            }
            @Override public void freeWaterMask(TerrainScene.DepthGeometry mask) { TerrainScene.freeDepthGeometry(mask); }
        };
        return draw(camera, chunks, host, world);
    }

    boolean draw(SceneCamera camera, int chunks, WaterHost waterHost, World world) {
        waterMasks.clear();
        hidePrevious(failed);
        if (failed || visible.isEmpty()) return false;
        int cx = ((int)Math.floor(camera.eyeX()) >> 4) * 16 + 8;
        int cz = ((int)Math.floor(camera.eyeZ()) >> 4) * 16 + 8;
        int radius = Math.max(16, chunks * 16);
        boolean anyRebuild = false;
        for (int i = 0, n = visible.size(); i < n; i++) {
            Tile tile = visible.get(i);
            if (needsRebuild(tile, cx, cz, radius)
                    && !(tile.required > 0 && tile.clipX == cx && tile.clipZ == cz && tile.radius == radius
                            && (resident - tile.quads) + tile.required > maxQuads)) {
                anyRebuild = true;
                break;
            }
        }
        if (anyRebuild) {
            visible.sort((a, b) -> Long.compare(
                    tileDistanceSq(a.x, a.z, a.maxX, a.maxZ, cx, cz),
                    tileDistanceSq(b.x, b.z, b.maxX, b.maxZ, cx, cz)));
        }
        int originX = camera.originX(), originZ = camera.originZ();
        rim.begin(cx, cz, radius);
        int uploaded = 0, drawn = 0, wet = 0;
        try {
            for (int i = 0, n = visible.size(); i < n; i++) {
                Tile tile = visible.get(i);
                if (tile.required > 0 && tile.clipX == cx && tile.clipZ == cz && tile.radius == radius
                        && (resident - tile.quads) + tile.required > maxQuads) {
                    if (tile.mesh != null && tile.mesh.available()) tile.mesh.hide();
                    continue;
                }
                if (needsRebuild(tile, cx, cz, radius)) {
                    if (uploaded >= uploadBudget || !scene.terrain().hasUploadBudget()) {
                        // Hide stale instances immediately so this area falls back cleanly to DH,
                        // without retiring cached meshes onto an exhausted budget/retirement queue.
                        if (tile.mesh != null && tile.mesh.available()) tile.mesh.hide();
                        continue;
                    }
                    uploaded += build(tile, cx, cz, radius, waterHost, world);
                }
                if (tile.mesh == null || !tile.mesh.available()) continue;
                placement.setTranslation(tile.x - originX, tile.y, tile.z - originZ);
                tile.mesh.show(placement, InstanceCategoryBit.IGNORE_BAKED_LIGHTING, waterHost.distantBlend(),
                        originX, originZ);
                shown.add(tile);
                if (tile.waterMask != null) waterMasks.add(tile.waterMask);
                rim.include(tile.x, tile.z, tile.cell, tile.landCells, tile.waterCells);
                drawn += tile.quads;
                wet += tile.wet;
            }
            if (drawn > 0 && (logged == 0 || frame % 600 == 0)) {
                logged++;
                RemixClient.LOG.info("RTX Remix DH native draw: {} quads ({} water), {} visible buffers",
                        drawn, wet, visible.size());
            }
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            for (Tile tile : visible) {
                if (tile.mesh != null && tile.mesh.available()) tile.mesh.hide();
            }
            hideAll();
            RemixClient.LOG.warn("RTX Remix DH mesh submission disabled for this world", error);
            return false;
        }
        return drawn > 0;
    }

    private static boolean exterior(Tile t, int x, int z, int r) {
        long nearDx = x < t.x ? t.x - x : (x > t.x + t.maxX ? x - (t.x + t.maxX) : 0);
        long nearDz = z < t.z ? t.z - z : (z > t.z + t.maxZ ? z - (t.z + t.maxZ) : 0);
        return nearDx * nearDx + nearDz * nearDz >= (long) r * r;
    }

    private static boolean interior(Tile t, int x, int z, int r) {
        long farDx = Math.max(Math.abs((long) t.x - x), Math.abs((long) t.x + t.maxX - x));
        long farDz = Math.max(Math.abs((long) t.z - z), Math.abs((long) t.z + t.maxZ - z));
        return farDx * farDx + farDz * farDz <= (long) r * r;
    }

    private static boolean sameClip(Tile t, int x, int z) {
        if (t.emptySource) return true;
        return (exterior(t, x, z, t.radius) && exterior(t, t.clipX, t.clipZ, t.radius))
                || (interior(t, x, z, t.radius) && interior(t, t.clipX, t.clipZ, t.radius));
    }

    record Piece(int base, int x0, int x1, int z0, int z1) {}

    // Eight by eight cells per cached mesh, after clipping. Only used for deciding
    // whether to feather the near side. The far pixel still needs a real depth match.
    static long cells(List<Piece> faces, int cell) {
        long bits = 0;
        for (int i = 0; i < faces.size(); i++) {
            Piece p = faces.get(i);
            if (p.x0 >= p.x1 || p.z0 >= p.z1) continue;
            int first = p.x0 / cell, end = (p.x1 - 1) / cell + 1;
            long row = (1L << end) - (1L << first);
            for (int z = p.z0 / cell; z <= (p.z1 - 1) / cell; z++) bits |= row << (8 * z);
        }
        return bits;
    }

    Rim rim() { return rim; }

    static final class Rim {
        private final int[] x = new int[64], z = new int[64];
        private int radius;
        int cx, cz;
        long land, water;

        void begin(int centerX, int centerZ, int r) {
            land = water = 0;
            if (cx == centerX && cz == centerZ && radius == r) return;
            cx = centerX;
            cz = centerZ;
            radius = r;
            for (int i = 0; i < 64; i++) {
                double angle = (i + 0.5) * (Math.PI / 32);
                x[i] = cx + (int)Math.floor(Math.cos(angle) * (r + CIRCLE_CLIP_STEP));
                z[i] = cz + (int)Math.floor(Math.sin(angle) * (r + CIRCLE_CLIP_STEP));
            }
        }

        void include(int tx, int tz, int cell, long solid, long wet) {
            int reach = radius + CIRCLE_CLIP_STEP;
            if (tx > cx + reach || tz > cz + reach || tx + cell*8 <= cx - reach || tz + cell*8 <= cz - reach) return;
            for (int i = 0; i < 64; i++) {
                int dx = x[i] - tx, dz = z[i] - tz;
                if (dx < 0 || dz < 0 || dx >= cell*8 || dz >= cell*8) continue;
                long bit = 1L << (dx / cell + 8 * (dz / cell));
                if ((solid & bit) != 0) land |= 1L << i;
                if ((wet & bit) != 0) water |= 1L << i;
            }
        }
    }

    // DH merges coplanar faces. Cut out only the cylindrical hole owned by host chunks
    // so diagonal corners outside Angelica's circular render distance stay ray-traced.
    static void clip(List<Piece> out, Piece p, int x, int z, int r) {
        clipCircle(out, p.base, p.x0, p.x1, p.z0, p.z1, x, z, (long) r * r);
    }

    private static void clipCircle(List<Piece> out, int base, int x0, int x1, int z0, int z1, int cx, int cz, long rSq) {
        long nearDx = cx < x0 ? x0 - cx : (cx > x1 ? cx - x1 : 0);
        long nearDz = cz < z0 ? z0 - cz : (cz > z1 ? cz - z1 : 0);
        if (nearDx * nearDx + nearDz * nearDz >= rSq) {
            out.add(new Piece(base, x0, x1, z0, z1));
            return;
        }
        long farDx = Math.max(Math.abs((long) x0 - cx), Math.abs((long) x1 - cx));
        long farDz = Math.max(Math.abs((long) z0 - cz), Math.abs((long) z1 - cz));
        if (farDx * farDx + farDz * farDz <= rSq) return;
        int dx = x1 - x0, dz = z1 - z0;
        if (dx <= CIRCLE_CLIP_STEP && dz <= CIRCLE_CLIP_STEP) {
            long mx = (long) x0 + x1 - 2L * cx;
            long mz = (long) z0 + z1 - 2L * cz;
            if (mx * mx + mz * mz >= 4L * rSq) out.add(new Piece(base, x0, x1, z0, z1));
            return;
        }
        if (dx >= dz) {
            int mid = (x0 + x1) >>> 1;
            clipCircle(out, base, x0, mid, z0, z1, cx, cz, rSq);
            clipCircle(out, base, mid, x1, z0, z1, cx, cz, rSq);
        } else {
            int mid = (z0 + z1) >>> 1;
            clipCircle(out, base, x0, x1, z0, mid, cx, cz, rSq);
            clipCircle(out, base, x0, x1, mid, z1, cx, cz, rSq);
        }
    }

    static boolean isSwampWaterColor(int abgr) {
        int r = abgr & 255;
        int g = (abgr >>> 8) & 255;
        int b = (abgr >>> 16) & 255;
        return g >= b + 6 && r * 3 >= b * 2;
    }

    private static boolean chunkLoaded(World world, int wx, int wz) {
        var provider = world.getChunkProvider();
        return provider != null && provider.chunkExists(wx >> 4, wz >> 4);
    }

    private static TerrainScene.Layer waterLayer(int abgr, World world, int wx, int wz, int cx, int cz, int radius) {
        if (world != null && chunkLoaded(world, wx, wz)) {
            return TerrainScene.waterLayer(world.getBiomeGenForCoords(wx, wz));
        }
        if (isSwampWaterColor(abgr)) return TerrainScene.Layer.WATER_SWAMP;
        if (world != null) {
            double dx = wx - cx;
            double dz = wz - cz;
            double dist = Math.hypot(dx, dz);
            if (dist > 1.0) {
                double nx = dx / dist, nz = dz / dist;
                for (double scale : WATER_PROBE_SCALES) {
                    double probe = radius * scale;
                    if (probe >= dist) continue;
                    int sx = cx + (int) Math.round(nx * probe);
                    int sz = cz + (int) Math.round(nz * probe);
                    if (chunkLoaded(world, sx, sz)) {
                        return TerrainScene.waterLayer(world.getBiomeGenForCoords(sx, sz));
                    }
                }
            }
            if (chunkLoaded(world, cx, cz)) {
                return TerrainScene.waterLayer(world.getBiomeGenForCoords(cx, cz));
            }
        }
        return TerrainScene.Layer.WATER;
    }

    private int build(Tile tile, int cx, int cz, int radius, WaterHost waterHost, World world) {
        builds++;
        var data = ByteBuffer.wrap(tile.data).order(ByteOrder.LITTLE_ENDIAN);
        var land = new ArrayList<Piece>();
        var lake = new ArrayList<Piece>();
        var coldLake = new ArrayList<Piece>();
        var swampLake = new ArrayList<Piece>();
        int validSourceQuads = 0;
        int lastWaterChunkX = Integer.MIN_VALUE, lastWaterChunkZ = Integer.MIN_VALUE;
        TerrainScene.Layer lastWaterLayer = TerrainScene.Layer.WATER;
        for (int i=0; i<tile.data.length; i+=64) {
            if ((data.get(i+13) & 255) >= NORMAL.length) continue;
            boolean wet = (data.get(i+12) & 255) == 12;
            if (!wet && (data.get(i+11) & 255) != 255) continue;
            validSourceQuads++;
            int x0=65535, x1=0, z0=65535, z1=0;
            for (int v=i; v<i+64; v+=16) {
                int x = Short.toUnsignedInt(data.getShort(v));
                int z = Short.toUnsignedInt(data.getShort(v+4));
                x0=Math.min(x0,x); x1=Math.max(x1,x);
                z0=Math.min(z0,z); z1=Math.max(z1,z);
            }
            tile.maxX = Math.max(tile.maxX,x1);
            tile.maxZ = Math.max(tile.maxZ,z1);
            List<Piece> target = land;
            if (wet) {
                int wx = tile.x + ((x0 + x1) >>> 1);
                int wz = tile.z + ((z0 + z1) >>> 1);
                int abgr = data.getInt(i + 8);
                TerrainScene.Layer layer;
                if (isSwampWaterColor(abgr)) {
                    layer = TerrainScene.Layer.WATER_SWAMP;
                } else {
                    int wcx = wx >> 4, wcz = wz >> 4;
                    if (wcx == lastWaterChunkX && wcz == lastWaterChunkZ) {
                        layer = lastWaterLayer;
                    } else {
                        layer = waterLayer(abgr, world, wx, wz, cx, cz, radius);
                        lastWaterChunkX = wcx;
                        lastWaterChunkZ = wcz;
                        lastWaterLayer = layer;
                    }
                }
                target = layer == TerrainScene.Layer.WATER_COLD ? coldLake
                        : layer == TerrainScene.Layer.WATER_SWAMP ? swampLake : lake;
            }
            clip(target, new Piece(i,x0,x1,z0,z1), cx-tile.x, cz-tile.z, radius);
        }
        if (validSourceQuads == 0) {
            release(tile);
            tile.emptySource = true;
            tile.required = 0;
            tile.clipX = cx;
            tile.clipZ = cz;
            tile.radius = radius;
            return 0;
        }
        int solid = land.size(), liquid = lake.size() + coldLake.size() + swampLake.size();
        // Account for this tile's own quads being replaced so a tile does not reject its own update.
        int effectiveResident = resident - tile.quads;
        // Don't repeatedly rebuild the first over-budget buffer and starve smaller
        // tiles (notably water) later in the DH draw order.
        if (effectiveResident + solid + liquid > maxQuads) {
            release(tile);
            tile.required = solid + liquid;
            tile.clipX = cx;
            tile.clipZ = cz;
            tile.radius = radius;
            return 0;
        }
        if (solid + liquid == 0) {
            release(tile);
            tile.required = 0;
            tile.clipX = cx;
            tile.clipZ = cz;
            tile.radius = radius;
            return 0;
        }
        // Stage candidate water mask before mesh upload so localized mask failure degrades water
        // without leaking meshes or disabling DH land.
        TerrainScene.DepthGeometry candidateWaterMask = null;
        boolean includeWater = liquid > 0;
        if (includeWater) {
            var positions = waterHost.allocWaterPositions(liquid * 18);
            try {
                for (var faces : List.of(lake, coldLake, swampLake)) {
                    for (Piece piece : faces) writeWaterDepth(data, piece, positions);
                }
                if (positions.position() > 0) {
                    candidateWaterMask = waterHost.createWaterMask(tile.x, tile.y, tile.z, positions.flip());
                }
            } catch (RuntimeException | LinkageError maskError) {
                includeWater = false;
                candidateWaterMask = null;
                RemixClient.LOG.warn("RTX Remix DH water mask unavailable for tile ({},{},{}), retaining land only",
                        tile.x, tile.y, tile.z, maskError);
            } finally {
                waterHost.freeWaterPositions(positions);
            }
        }
        int publishedLiquid = includeWater ? liquid : 0;
        int publishedQuads = solid + publishedLiquid;
        if (publishedQuads == 0) {
            release(tile);
            tile.required = 0;
            tile.clipX = cx;
            tile.clipZ = cz;
            tile.radius = radius;
            return 0;
        }
        Mesh candidateMesh;
        try {
            if (ground == null) ground = material(0x44484c4f440001L, 1,1,1,0.90f);
            var surfaces = new ArrayList<MeshUploader.Source>(4);
            if (solid > 0) surfaces.add(surface(data,land,ground,null));
            if (includeWater) {
                if (!lake.isEmpty()) surfaces.add(surface(data,lake,waterHost.waterMaterial(TerrainScene.Layer.WATER),tile));
                if (!coldLake.isEmpty()) surfaces.add(surface(data,coldLake,waterHost.waterMaterial(TerrainScene.Layer.WATER_COLD),tile));
                if (!swampLake.isEmpty()) surfaces.add(surface(data,swampLake,waterHost.waterMaterial(TerrainScene.Layer.WATER_SWAMP),tile));
            }
            candidateMesh = uploader.upload(scene.terrain(), surfaces, MeshUploader.DepthWinding.REVERSED, null).mesh();
        } catch (RuntimeException | LinkageError uploadError) {
            freeWaterMask(candidateWaterMask);
            throw uploadError;
        }
        // Atomic swap: release old resources only once the replacement mesh and mask are ready.
        release(tile);
        tile.cell = Math.max(CIRCLE_CLIP_STEP, (Math.max(tile.maxX, tile.maxZ) + 7) / 8);
        tile.landCells = cells(land, tile.cell);
        tile.waterCells = includeWater
                ? (cells(lake, tile.cell) | cells(coldLake, tile.cell) | cells(swampLake, tile.cell)) : 0L;
        tile.mesh = candidateMesh;
        tile.waterMask = candidateWaterMask;
        tile.wet = publishedLiquid;
        tile.quads = publishedQuads;
        tile.required = 0;
        tile.clipX = cx;
        tile.clipZ = cz;
        tile.radius = radius;
        resident += tile.quads;
        return tile.data.length / 64;
    }

    private Material material(long hash, float r,float g,float b,float roughness) {
        var opaque = MaterialInfoOpaqueEXT.builder().albedoConstant(r,g,b).roughnessConstant(roughness)
                .alphaTestType(7).build();
        return scene.materials().create(MaterialInfo.builder().hash(hash).opaqueExt(opaque).build());
    }

    // DH supplies RGBA bytes. The little-endian int is ABGR, while Remix expects ARGB.
    static int opaqueArgb(int abgr) {
        return 0xff000000 | ((abgr & 255) << 16) | (abgr & 0xff00) | ((abgr >>> 16) & 255);
    }

    static void writeWaterDepth(ByteBuffer data, Piece p, java.nio.FloatBuffer positions) {
        if (data.get(p.base + 13) != 1) return;
        for (int vertex : TRIANGLES) {
            int i = p.base + vertex * 16;
            positions.put(Math.max(p.x0, Math.min(p.x1, Short.toUnsignedInt(data.getShort(i)))))
                    .put(Short.toUnsignedInt(data.getShort(i + 2)) - WATER_OFFSET)
                    .put(Math.max(p.z0, Math.min(p.z1, Short.toUnsignedInt(data.getShort(i + 4)))));
        }
    }

    private static MeshUploader.Source surface(ByteBuffer data, List<Piece> pieces,
            Material material, Tile water) {
        int count = pieces.size();
        return new MeshUploader.Source(count*4, false, out -> {
            var v = new HardcodedVertex();
            for (Piece p : pieces) {
                int base = p.base;
                int[] normal = NORMAL[data.get(base+13)];
                for (int i=base; i<base+64; i+=16) {
                    for (int a=0; a<3; a++) {
                        v.position[a] = Short.toUnsignedInt(data.getShort(i+2*a));
                        v.normal[a] = normal[a];
                    }
                    v.position[0] = Math.max(p.x0, Math.min(p.x1, v.position[0]));
                    v.position[2] = Math.max(p.z0, Math.min(p.z1, v.position[2]));
                    if (water != null && normal[1] == 1) v.position[1] -= WATER_OFFSET;
                    v.color = water != null ? -1 : opaqueArgb(data.getInt(i+8));
                    v.writeTo(out);
                }
            }
            out.flip();
            if (water != null) TerrainScene.applyWaterTexcoords(out, count*4, water.x, water.y, water.z);
            return new MeshUploader.WrittenSurface(count*4, material);
        });
    }
}
