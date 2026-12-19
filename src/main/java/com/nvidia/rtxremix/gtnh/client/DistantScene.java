package com.nvidia.rtxremix.gtnh.client;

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
    static final int CIRCLE_CLIP_STEP = 8;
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
    private final WaterHost waterHost;
    private final int maxQuads;
    private final int uploadBudget;
    private final Transform placement = new Transform();
    private final IdentityHashMap<byte[], Tile> cache = new IdentityHashMap<>();
    private final List<Tile> visible = new ArrayList<>();
    private final List<Tile> rebuildQueue = new ArrayList<>();
    private final PieceList landPieces = new PieceList();
    private final PieceList lakePieces = new PieceList();
    private final PieceList coldLakePieces = new PieceList();
    private final PieceList swampLakePieces = new PieceList();
    private final List<MeshUploader.Source> scratchSurfaces = new ArrayList<>(4);
    private java.nio.FloatBuffer waterPositionScratch;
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
    private boolean captureComplete, submittedAll;

    boolean submittedAll() { return submittedAll; }

    private static final class Tile {
        final byte[] data;
        final int x,y,z;
        int maxX, maxZ;
        int seen, quads, wet, clipX, clipZ, radius, required;
        int cell;
        long landCells, waterCells;
        long distSq;
        boolean emptySource, retryOnly;
        int retryDelay, maskFailureFrame;
        Mesh mesh;
        TerrainScene.DepthGeometry waterMask;

        Tile(byte[] data, int x, int y, int z) {
            this.data = data;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    DistantScene(RendererScene scene, MeshUploader uploader, TerrainScene terrain) {
        this(scene, uploader, new TerrainWaterHost(terrain), MAX_QUADS, UPLOAD_BUDGET_PER_FRAME);
    }

    DistantScene(RendererScene scene, MeshUploader uploader, WaterHost waterHost, int maxQuads, int uploadBudget) {
        this.scene = scene;
        this.uploader = uploader;
        this.waterHost = waterHost;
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
        captureComplete = true;
        submittedAll = false;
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
        if (failed || packed == null || visible.size() >= 2048) {
            captureComplete = false;
            return;
        }
        Tile tile = cache.get(packed);
        if (tile == null) {
            tile = new Tile(packed, x,y,z);
            cache.put(packed,tile);
        }
        if (tile.x != x || tile.y != y || tile.z != z) {
            captureComplete = false;
            return;
        }
        if (tile.seen == frame) return;
        tile.seen = frame;
        visible.add(tile);
    }

    void reset() {
        submittedAll = captureComplete = false;
        for (Tile tile : cache.values()) releaseWater(tile);
        waterMasks.clear();
        // RendererScene.clearTerrain has already released the mesh store.
        cache.clear();
        visible.clear();
        rebuildQueue.clear();
        landPieces.release();
        lakePieces.release();
        coldLakePieces.release();
        swampLakePieces.release();
        scratchSurfaces.clear();
        releaseWaterPositionScratch();
        resident = logged = 0;
        shown.clear();
        failed = false;
    }

    private java.nio.FloatBuffer borrowWaterPositions(int floats) {
        if (waterPositionScratch != null && waterPositionScratch.capacity() >= floats) {
            waterPositionScratch.clear();
            return waterPositionScratch;
        }
        releaseWaterPositionScratch();
        // Clip changes can increase the largest lake a few vertices at a time.
        int cap = Integer.highestOneBit(Math.max(4096, floats) - 1) << 1;
        waterPositionScratch = waterHost.allocWaterPositions(cap);
        return waterPositionScratch;
    }

    private void releaseWaterPositionScratch() {
        if (waterPositionScratch != null) {
            waterHost.freeWaterPositions(waterPositionScratch);
            waterPositionScratch = null;
        }
    }

    void hideAll() {
        submittedAll = false;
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
        waterHost.freeWaterMask(mask);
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

    // lwjgl3ify checks each class independently, including nested adapters.
    @Lwjgl3Aware
    private record TerrainWaterHost(TerrainScene terrain) implements WaterHost {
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
    }

    boolean draw(SceneCamera camera, int chunks, World world) {
        submittedAll = false;
        waterMasks.clear();
        hidePrevious(failed);
        if (failed || visible.isEmpty()) return false;
        int cx = ((int)Math.floor(camera.eyeX()) >> 4) * 16 + 8;
        int cz = ((int)Math.floor(camera.eyeZ()) >> 4) * 16 + 8;
        int radius = Math.max(16, chunks * 16);
        int originX = camera.originX(), originZ = camera.originZ();
        rim.begin(cx, cz, radius);
        rebuildQueue.clear();
        int uploaded = 0, drawn = 0, wet = 0;
        boolean complete = captureComplete;
        long blend = waterHost.distantBlend();
        try {
            // Single pass: show already-valid tiles immediately and collect only tiles that need rebuilding.
            for (int i = 0, n = visible.size(); i < n; i++) {
                Tile tile = visible.get(i);
                if (tile.required > 0 && tile.clipX == cx && tile.clipZ == cz && tile.radius == radius
                        && (resident - tile.quads) + tile.required > maxQuads) {
                    complete = false;
                    if (tile.mesh != null && tile.mesh.available()) tile.mesh.hide();
                    continue;
                }
                boolean stale = needsRebuild(tile, cx, cz, radius);
                tile.retryOnly = !stale && tile.retryDelay != 0 && frame - tile.maskFailureFrame >= tile.retryDelay;
                if (stale || tile.retryOnly) {
                    tile.distSq = tileDistanceSq(tile.x, tile.z, tile.maxX, tile.maxZ, cx, cz);
                    rebuildQueue.add(tile);
                    continue;
                }
                if (tile.required > 0 || tile.retryDelay != 0) complete = false;
                if (tile.mesh == null) continue;
                if (!tile.mesh.available()) {
                    complete = false;
                    continue;
                }
                placement.setTranslation(tile.x - originX, tile.y, tile.z - originZ);
                tile.mesh.show(placement, InstanceCategoryBit.IGNORE_BAKED_LIGHTING, blend, originX, originZ);
                shown.add(tile);
                if (tile.waterMask != null) waterMasks.add(tile.waterMask);
                rim.include(tile.x, tile.z, tile.cell, tile.landCells, tile.waterCells);
                drawn += tile.quads;
                wet += tile.wet;
            }
            if (!rebuildQueue.isEmpty()) {
                if (rebuildQueue.size() > 1) {
                    rebuildQueue.sort(DistantScene::compareRebuildPriority);
                }
                for (int i = 0, n = rebuildQueue.size(); i < n; i++) {
                    Tile tile = rebuildQueue.get(i);
                    if (uploaded >= uploadBudget || !scene.terrain().hasUploadBudget()) {
                        // Hide stale instances immediately so this area falls back cleanly to DH,
                        // without retiring cached meshes onto an exhausted budget/retirement queue.
                        if (!tile.retryOnly) {
                            complete = false;
                            if (tile.mesh != null && tile.mesh.available()) tile.mesh.hide();
                            continue;
                        }
                    } else {
                        uploaded += build(tile, cx, cz, radius, world);
                    }
                    if (tile.required > 0 || tile.retryDelay != 0) complete = false;
                    if (tile.mesh == null) continue;
                    if (!tile.mesh.available()) {
                        complete = false;
                        continue;
                    }
                    placement.setTranslation(tile.x - originX, tile.y, tile.z - originZ);
                    tile.mesh.show(placement, InstanceCategoryBit.IGNORE_BAKED_LIGHTING, blend, originX, originZ);
                    shown.add(tile);
                    if (tile.waterMask != null) waterMasks.add(tile.waterMask);
                    rim.include(tile.x, tile.z, tile.cell, tile.landCells, tile.waterCells);
                    drawn += tile.quads;
                    wet += tile.wet;
                }
                rebuildQueue.clear();
            }
            submittedAll = drawn > 0 && complete;
            if (drawn > 0 && (logged == 0 || frame % 600 == 0)) {
                logged++;
                RemixClient.LOG.info("RTX Remix DH native draw: {} quads ({} water), {} visible buffers, complete={}",
                        drawn, wet, visible.size(), submittedAll);
            }
        } catch (RuntimeException | LinkageError error) {
            rebuildQueue.clear();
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

    private static int compareRebuildPriority(Tile a, Tile b) {
        // Optional water repairs must not starve newly visible terrain.
        if (a.retryOnly != b.retryOnly) return a.retryOnly ? 1 : -1;
        int cmp = Long.compare(a.distSq, b.distSq);
        if (cmp != 0) return cmp;
        cmp = Integer.compare(a.x, b.x);
        if (cmp != 0) return cmp;
        cmp = Integer.compare(a.z, b.z);
        return cmp != 0 ? cmp : Integer.compare(a.y, b.y);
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

    /** Reusable flat primitive storage (5 ints per clipped quad) avoiding Piece object churn during flight. */
    private static final class PieceList {
        private static final int EMPTY_CAP = 0;
        private static final int[] EMPTY = new int[EMPTY_CAP];
        private int[] data = EMPTY;
        private int count;

        void clear() { count = 0; }

        void release() {
            data = EMPTY;
            count = 0;
        }

        int size() { return count; }
        boolean isEmpty() { return count == 0; }

        void add(int base, int x0, int x1, int z0, int z1) {
            int offset = count * 5;
            if (offset + 5 > data.length) {
                int newLen = Math.max(256 * 5, data.length << 1);
                data = java.util.Arrays.copyOf(data, newLen);
            }
            data[offset] = base;
            data[offset + 1] = x0;
            data[offset + 2] = x1;
            data[offset + 3] = z0;
            data[offset + 4] = z1;
            count++;
        }
    }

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

    private static long cells(PieceList faces, int cell) {
        long bits = 0;
        int[] arr = faces.data;
        for (int i = 0, endIdx = faces.count * 5; i < endIdx; i += 5) {
            int x0 = arr[i + 1], x1 = arr[i + 2], z0 = arr[i + 3], z1 = arr[i + 4];
            if (x0 >= x1 || z0 >= z1) continue;
            int first = x0 / cell, end = (x1 - 1) / cell + 1;
            long row = (1L << end) - (1L << first);
            for (int z = z0 / cell; z <= (z1 - 1) / cell; z++) bits |= row << (8 * z);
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

    private static void clipCircle(PieceList out, int base, int x0, int x1, int z0, int z1, int cx, int cz, long rSq) {
        long nearDx = cx < x0 ? x0 - cx : (cx > x1 ? cx - x1 : 0);
        long nearDz = cz < z0 ? z0 - cz : (cz > z1 ? cz - z1 : 0);
        if (nearDx * nearDx + nearDz * nearDz >= rSq) {
            out.add(base, x0, x1, z0, z1);
            return;
        }
        long farDx = Math.max(Math.abs((long) x0 - cx), Math.abs((long) x1 - cx));
        long farDz = Math.max(Math.abs((long) z0 - cz), Math.abs((long) z1 - cz));
        if (farDx * farDx + farDz * farDz <= rSq) return;
        int dx = x1 - x0, dz = z1 - z0;
        if (dx <= CIRCLE_CLIP_STEP && dz <= CIRCLE_CLIP_STEP) {
            long mx = (long) x0 + x1 - 2L * cx;
            long mz = (long) z0 + z1 - 2L * cz;
            if (mx * mx + mz * mz >= 4L * rSq) out.add(base, x0, x1, z0, z1);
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

    private int build(Tile tile, int cx, int cz, int radius, World world) {
        builds++;
        if (!tile.retryOnly) tile.retryDelay = 0;
        var data = ByteBuffer.wrap(tile.data).order(ByteOrder.LITTLE_ENDIAN);
        landPieces.clear();
        lakePieces.clear();
        coldLakePieces.clear();
        swampLakePieces.clear();
        long rSq = (long) radius * radius;
        int relCx = cx - tile.x, relCz = cz - tile.z;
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
            PieceList target = landPieces;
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
                target = layer == TerrainScene.Layer.WATER_COLD ? coldLakePieces
                        : layer == TerrainScene.Layer.WATER_SWAMP ? swampLakePieces : lakePieces;
            }
            clipCircle(target, i, x0, x1, z0, z1, relCx, relCz, rSq);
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
        int solid = landPieces.size(), liquid = lakePieces.size() + coldLakePieces.size() + swampLakePieces.size();
        // Account for this tile's own quads being replaced so a tile does not reject its own update.
        int effectiveResident = resident - tile.quads;
        // Don't repeatedly rebuild the first over-budget buffer and starve smaller
        // tiles (notably water) later in the DH draw order.
        if (effectiveResident + solid + liquid > maxQuads) {
            if (tile.retryOnly) {
                tile.maskFailureFrame = frame;
                return 0;
            }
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
            try {
                var positions = borrowWaterPositions(liquid * 18);
                writeWaterDepthList(data, lakePieces, positions);
                writeWaterDepthList(data, coldLakePieces, positions);
                writeWaterDepthList(data, swampLakePieces, positions);
                if (positions.position() > 0) {
                    candidateWaterMask = waterHost.createWaterMask(tile.x, tile.y, tile.z, positions.flip());
                }
            } catch (RuntimeException | LinkageError maskError) {
                tile.maskFailureFrame = frame;
                tile.retryDelay = Math.min(480, Math.max(30, tile.retryDelay * 2));
                // The previous land is still valid. Avoid retiring it on every failed repair.
                if (tile.retryOnly) return tile.data.length / 64;
                includeWater = false;
                candidateWaterMask = null;
                RemixClient.LOG.warn("RTX Remix DH water mask unavailable for tile ({},{},{}), retaining land only",
                        tile.x, tile.y, tile.z, maskError);
            }
        }
        if (includeWater) tile.retryDelay = 0;
        int publishedLiquid = includeWater ? liquid : 0;
        int publishedQuads = solid + publishedLiquid;
        if (publishedQuads == 0) {
            release(tile);
            tile.required = 0;
            tile.clipX = cx;
            tile.clipZ = cz;
            tile.radius = radius;
            return tile.data.length / 64;
        }
        Mesh candidateMesh;
        scratchSurfaces.clear();
        try {
            if (ground == null) ground = material(0x44484c4f440001L, 1,1,1,0.90f);
            if (solid > 0) scratchSurfaces.add(surface(data, landPieces, ground, null));
            if (includeWater) {
                if (!lakePieces.isEmpty()) scratchSurfaces.add(surface(data, lakePieces, waterHost.waterMaterial(TerrainScene.Layer.WATER), tile));
                if (!coldLakePieces.isEmpty()) scratchSurfaces.add(surface(data, coldLakePieces, waterHost.waterMaterial(TerrainScene.Layer.WATER_COLD), tile));
                if (!swampLakePieces.isEmpty()) scratchSurfaces.add(surface(data, swampLakePieces, waterHost.waterMaterial(TerrainScene.Layer.WATER_SWAMP), tile));
            }
            candidateMesh = uploader.upload(scene.terrain(), scratchSurfaces, MeshUploader.DepthWinding.REVERSED, null).mesh();
        } catch (RuntimeException | LinkageError uploadError) {
            freeWaterMask(candidateWaterMask);
            throw uploadError;
        } finally {
            scratchSurfaces.clear();
        }
        // Atomic swap: release old resources only once the replacement mesh and mask are ready.
        release(tile);
        tile.cell = Math.max(CIRCLE_CLIP_STEP, (Math.max(tile.maxX, tile.maxZ) + 7) / 8);
        tile.landCells = cells(landPieces, tile.cell);
        tile.waterCells = includeWater
                ? (cells(lakePieces, tile.cell) | cells(coldLakePieces, tile.cell) | cells(swampLakePieces, tile.cell)) : 0L;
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
        writeWaterDepth(data, p.base, p.x0, p.x1, p.z0, p.z1, positions);
    }

    private static void writeWaterDepth(ByteBuffer data, int base, int x0, int x1, int z0, int z1,
            java.nio.FloatBuffer positions) {
        if (data.get(base + 13) != 1) return;
        for (int vertex : TRIANGLES) {
            int i = base + vertex * 16;
            positions.put(Math.max(x0, Math.min(x1, Short.toUnsignedInt(data.getShort(i)))))
                    .put(Short.toUnsignedInt(data.getShort(i + 2)) - WATER_OFFSET)
                    .put(Math.max(z0, Math.min(z1, Short.toUnsignedInt(data.getShort(i + 4)))));
        }
    }

    private static void writeWaterDepthList(ByteBuffer data, PieceList faces, java.nio.FloatBuffer positions) {
        int[] arr = faces.data;
        for (int idx = 0, end = faces.count * 5; idx < end; idx += 5) {
            writeWaterDepth(data, arr[idx], arr[idx + 1], arr[idx + 2], arr[idx + 3], arr[idx + 4], positions);
        }
    }

    private static MeshUploader.Source surface(ByteBuffer data, PieceList pieces,
            Material material, Tile water) {
        int count = pieces.size();
        return new MeshUploader.Source(count * 4, false, out -> {
            int[] arr = pieces.data;
            int ox = water != null ? water.x : 0;
            int oy = water != null ? water.y : 0;
            int oz = water != null ? water.z : 0;
            for (int idx = 0, end = count * 5; idx < end; idx += 5) {
                int base = arr[idx];
                int x0 = arr[idx + 1], x1 = arr[idx + 2], z0 = arr[idx + 3], z1 = arr[idx + 4];
                int[] normal = NORMAL[data.get(base + 13)];
                float nx = normal[0], ny = normal[1], nz = normal[2];
                float yOffset = (water != null && normal[1] == 1) ? WATER_OFFSET : 0f;
                for (int i = base; i < base + 64; i += 16) {
                    float px = Math.max(x0, Math.min(x1, Short.toUnsignedInt(data.getShort(i))));
                    float py = Short.toUnsignedInt(data.getShort(i + 2)) - yOffset;
                    float pz = Math.max(z0, Math.min(z1, Short.toUnsignedInt(data.getShort(i + 4))));
                    float u = 0f, v = 0f;
                    int color;
                    if (water != null) {
                        u = (normal[0] != 0 ? pz + oz : px + ox) / TerrainScene.WATER_NORMAL_TILE_SIZE;
                        v = (normal[1] != 0 ? pz + oz : py + oy) / TerrainScene.WATER_NORMAL_TILE_SIZE;
                        color = -1;
                    } else {
                        color = opaqueArgb(data.getInt(i + 8));
                    }
                    out.putFloat(px).putFloat(py).putFloat(pz)
                            .putFloat(nx).putFloat(ny).putFloat(nz)
                            .putFloat(u).putFloat(v)
                            .putInt(color)
                            .putLong(0L).putLong(0L).putLong(0L).putInt(0);
                }
            }
            out.flip();
            return new MeshUploader.WrittenSurface(count * 4, material);
        });
    }
}
