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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** Native Remix draws for the visible DH buffers. Leave unmatched/over-budget surfaces to DH. */
final class DistantScene {
    private static final int MAX_QUADS = 240_000;
    // Beyond this apron the composite has already converged to DH lighting.
    private static final int LAND_APRON = 64;
    private static final int[][] NORMAL = {{0,-1,0},{0,1,0},{0,0,-1},{0,0,1},{-1,0,0},{1,0,0}};
    private final RendererScene scene;
    private final MeshUploader uploader;
    private final Transform placement = new Transform();
    private final IdentityHashMap<byte[], Tile> cache = new IdentityHashMap<>();
    private final List<Tile> visible = new ArrayList<>();
    private Material ground;
    private int frame, resident, logged;
    private boolean failed;

    private static final class Tile {
        final byte[] data;
        final int x,y,z;
        int maxX, maxZ;
        int seen, quads, wet, clipX, clipZ, radius, required;
        Mesh mesh;

        Tile(byte[] data, int x, int y, int z) {
            this.data = data;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    DistantScene(RendererScene scene, MeshUploader uploader) {
        this.scene = scene;
        this.uploader = uploader;
    }

    void begin() {
        frame++;
        visible.clear();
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
        // RendererScene.clearTerrain has already released the mesh store.
        cache.clear();
        visible.clear();
        resident = logged = 0;
        failed = false;
    }

    private void release(Tile tile) {
        if (tile.mesh != null) {
            tile.mesh.retire();
            resident -= tile.quads;
            tile.mesh = null;
        }
        tile.quads = tile.wet = 0;
        tile.radius = 0;
    }

    boolean draw(SceneCamera camera, int chunks, TerrainScene terrain) {
        if (failed || visible.isEmpty()) return false;
        int cx = ((int)Math.floor(camera.eyeX()) >> 4) * 16 + 8;
        int cz = ((int)Math.floor(camera.eyeZ()) >> 4) * 16 + 8;
        int radius = chunks * 16 + 8;
        int uploaded = 0, drawn = 0, wet = 0;
        try {
            for (Tile tile : visible) {
                if (tile.required > 0 && tile.clipX == cx && tile.clipZ == cz && tile.radius == radius
                        && resident + tile.required > MAX_QUADS) continue;
                if (tile.required > 0 || tile.radius != radius || ((tile.clipX != cx || tile.clipZ != cz)
                        && !sameClip(tile, cx, cz))) {
                    release(tile);
                    if (uploaded >= 16000 || !scene.terrain().hasUploadBudget()) continue;
                    build(tile, cx, cz, radius, terrain);
                    uploaded += tile.data.length / 64;
                }
                if (tile.mesh == null || !tile.mesh.available()) continue;
                placement.setTranslation(tile.x - camera.originX(), tile.y, tile.z - camera.originZ());
                tile.mesh.draw(placement, InstanceCategoryBit.IGNORE_BAKED_LIGHTING, terrain.distantBlend());
                drawn += tile.quads;
                wet += tile.wet;
            }
            if (drawn > 0 && (logged == 0 || frame % 600 == 0)) {
                logged++;
                RemixClient.LOG.info("RTX Remix DH native draw: {} quads ({} water), {} visible buffers, far={}",
                        drawn, wet, visible.size(), camera.parameters().farPlane);
            }
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            RemixClient.LOG.warn("RTX Remix DH mesh submission disabled for this world", error);
        }
        return drawn > 0;
    }

    private static boolean exterior(Tile t, int x, int z, int r) {
        return t.x > x+r || t.x+t.maxX < x-r || t.z > z+r || t.z+t.maxZ < z-r;
    }

    private static boolean inside(Tile t, int x, int z, int r) {
        return t.x >= x-r && t.x+t.maxX <= x+r && t.z >= z-r && t.z+t.maxZ <= z+r;
    }

    private static boolean sameClip(Tile t, int x, int z) {
        int r = t.radius, outer = r + LAND_APRON;
        if (!exterior(t,x,z,r) || !exterior(t,t.clipX,t.clipZ,r)) return false;
        return (inside(t,x,z,outer) && inside(t,t.clipX,t.clipZ,outer))
                || (exterior(t,x,z,outer) && exterior(t,t.clipX,t.clipZ,outer));
    }

    record Piece(int base, int x0, int x1, int z0, int z1) {}

    static boolean outsideLand(int x0, int x1, int z0, int z1, int radius) {
        int outer = radius + LAND_APRON;
        return x0 > outer || x1 < -outer || z0 > outer || z1 < -outer;
    }

    // DH merges coplanar faces. Cut out only the part owned by the host chunk square.
    static void clip(List<Piece> out, Piece p, int x, int z, int r) {
        int left = x-r, right = x+r, back = z-r, front = z+r;
        if (p.x1 <= left || p.x0 >= right || p.z1 <= back || p.z0 >= front) {
            out.add(p);
            return;
        }
        if (p.x0 < left) out.add(new Piece(p.base,p.x0,left,p.z0,p.z1));
        if (p.x1 > right) out.add(new Piece(p.base,right,p.x1,p.z0,p.z1));
        int lo = Math.max(left,p.x0), hi = Math.min(right,p.x1);
        if (p.z0 < back) out.add(new Piece(p.base,lo,hi,p.z0,back));
        if (p.z1 > front) out.add(new Piece(p.base,lo,hi,front,p.z1));
    }

    private void build(Tile tile, int cx, int cz, int radius, TerrainScene terrain) {
        var data = ByteBuffer.wrap(tile.data).order(ByteOrder.LITTLE_ENDIAN);
        var land = new ArrayList<Piece>();
        var lake = new ArrayList<Piece>();
        for (int i=0; i<tile.data.length; i+=64) {
            if ((data.get(i+13) & 255) >= NORMAL.length) continue;
            boolean wet = (data.get(i+12) & 255) == 12;
            if (!wet && (data.get(i+11) & 255) != 255) continue;
            int x0=65535, x1=0, z0=65535, z1=0;
            for (int v=i; v<i+64; v+=16) {
                int x = Short.toUnsignedInt(data.getShort(v));
                int z = Short.toUnsignedInt(data.getShort(v+4));
                x0=Math.min(x0,x); x1=Math.max(x1,x);
                z0=Math.min(z0,z); z1=Math.max(z1,z);
            }
            tile.maxX = Math.max(tile.maxX,x1);
            tile.maxZ = Math.max(tile.maxZ,z1);
            // Keep complete intersecting faces so no artificial wall appears at the outer edge.
            if (!wet && outsideLand(tile.x+x0-cx, tile.x+x1-cx, tile.z+z0-cz, tile.z+z1-cz, radius)) continue;
            clip(wet ? lake : land, new Piece(i,x0,x1,z0,z1), cx-tile.x, cz-tile.z, radius);
        }
        int solid = land.size(), liquid = lake.size();
        // Don't repeatedly rebuild the first over-budget buffer and starve smaller
        // tiles (notably water) later in the DH draw order.
        tile.required = resident + solid + liquid > MAX_QUADS ? solid + liquid : 0;
        if (tile.required != 0) {
            tile.clipX = cx;
            tile.clipZ = cz;
            tile.radius = radius;
            return;
        }
        if (solid + liquid > 0) {
            if (ground == null) ground = material(0x44484c4f440001L, 1,1,1,0.90f);
            var surfaces = new ArrayList<MeshUploader.Source>(2);
            if (solid > 0) surfaces.add(surface(data,land,ground,null));
            if (liquid > 0) surfaces.add(surface(data,lake,terrain.distantWater(),tile));
            tile.mesh = uploader.upload(scene.terrain(), surfaces, MeshUploader.DepthWinding.REVERSED, null).mesh();
            tile.wet = liquid;
            tile.quads = solid + liquid;
            resident += tile.quads;
        }
        tile.clipX = cx;
        tile.clipZ = cz;
        tile.radius = radius;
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
                    if (water != null && normal[1] == 1) v.position[1] -= 1f / 9f;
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
