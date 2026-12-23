package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * Combines coplanar full-block quads from one static, opaque atlas tile. The Remix
 * vertex bounds wrap the UVs once per block. No world, GL or native state is read here.
 */
final class TerrainTileMesher {
    private static final int V = HardcodedVertex.STRIDE;
    private static final int Q = V * 4;
    private static final int PLANE = 16 * 16;
    private static final int SLOTS = 6 * 17 * PLANE;
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    record Tile(int left, int top, int right, int bottom, int min, int max) implements AtlasSpriteIndex.Region {}

    static final class Tiles {
        final int width, height;
        private final AtlasSpriteIndex<Tile> index = new AtlasSpriteIndex<>();
        private final LongAdder saved = new LongAdder();

        Tiles(int width, int height) {
            this.width = width;
            this.height = height;
        }

        void add(int x, int y, int w, int h, ByteBuffer rgba) {
            if (w < 8 || h < 8 || w > 128 || h > 128 || x < 0 || y < 0 || x+w > width || y+h > height) return;
            // Packed half floats have ten explicit fraction bits. Reject lossy tile boundaries.
            if (x * 2048 % width != 0 || y * 2048 % height != 0 || w * 2048 % width != 0 || h * 2048 % height != 0) return;
            for (int row = y; row < y + h; row++) {
                int alpha = (row * width + x) * 4 + 3;
                for (int i = 0; i < w; i++) if (rgba.get(alpha + 4 * i) != (byte) 255) return;
            }
            int min = HardcodedVertex.packHalf2x16((float) x / width, (float) y / height);
            int max = HardcodedVertex.packHalf2x16((float) (x+w) / width, (float) (y+h) / height);
            index.add(new Tile(x, y, x+w, y+h, min, max), width, height);
        }

        long savedQuads() { return saved.sum(); }

        List<TerrainSurface> merge(List<TerrainSurface> surfaces) {
            if (index.isEmpty()) return surfaces;
            // The partitioner returns a new list owned by this build.
            for (int i = 0; i < surfaces.size(); i++) {
                var s = surfaces.get(i);
                if (s.layer() != TerrainScene.Layer.SOLID || s.subsurface() || s.emission() != null
                        || s.format() == TerrainVertexFormat.FORGE || s.synthesized() || s.prepared()
                        || s.media() != null || s.vertexCount() < 8) continue;
                var prepared = s.prepare();
                var compact = SCRATCH.get().merge(prepared, this);
                saved.add((prepared.vertexCount() - compact.vertexCount()) / 4);
                surfaces.set(i, compact);
            }
            return surfaces;
        }

        private Tile tile(ByteBuffer b, int p) {
            float u0 = b.getFloat(p+24) * width, v0 = b.getFloat(p+28) * height;
            float u2 = b.getFloat(p+2*V+24) * width, v2 = b.getFloat(p+2*V+28) * height;
            var tile = index.at((u0 + u2) * 0.5f, (v0 + v2) * 0.5f);
            if (tile == null || !(Math.abs(Math.min(u0,u2)-tile.left) <= 0.125f
                    && Math.abs(Math.max(u0,u2)-tile.right) <= 0.125f
                    && Math.abs(Math.min(v0,v2)-tile.top) <= 0.125f
                    && Math.abs(Math.max(v0,v2)-tile.bottom) <= 0.125f)) return null;
            float u1 = b.getFloat(p+V+24), v1 = b.getFloat(p+V+28);
            float u3 = b.getFloat(p+3*V+24), v3 = b.getFloat(p+3*V+28);
            if (u1 == b.getFloat(p+24) && v1 == b.getFloat(p+2*V+28)
                    && u3 == b.getFloat(p+2*V+24) && v3 == b.getFloat(p+28)) return tile;
            if (u3 == b.getFloat(p+24) && v3 == b.getFloat(p+2*V+28)
                    && u1 == b.getFloat(p+2*V+24) && v1 == b.getFloat(p+28)) return tile;
            return null;
        }
    }

    static final class Scratch {
        private final int[] grid = new int[SLOTS];
        private final int[] layout = new int[SLOTS];
        private final boolean[] planes = new boolean[6*17];
        private boolean[] removed = new boolean[1024];

        /** Input is the private output of transcode, never a shared capture buffer. */
        TerrainSurface merge(TerrainSurface source, Tiles tiles) {
            var data = source.data();
            var b = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder());
            int quads = data.length / Q;
            if (removed.length < quads) removed = new boolean[quads];
            else Arrays.fill(removed, 0, quads, false);
            Arrays.fill(grid, 0);
            Arrays.fill(planes, false);
            for (int p = 0; p < data.length; p += Q) register(b, p);
            int saved = 0;
            for (int plane = 0; plane < planes.length; plane++) {
                if (!planes[plane]) continue;
                int start = plane * PLANE;
                int axis = plane / 34;
                int a = ((axis+1) % 3) * 4, d = ((axis+2) % 3) * 4;
                for (int s = start; s < start + PLANE; s++) {
                    if (grid[s] <= 0) continue;
                    int p = grid[s]-1, x = s & 15, y = (s >> 4) & 15;
                    int w = 1, h = 1;
                    while (x+w < 16 && compatible(b, s, s+w)) w++;
                    rows: while (y+h < 16) {
                        for (int i = 0; i < w; i++) if (!compatible(b, s, s+16*h+i)) break rows;
                        h++;
                    }
                    if (w*h == 1) continue;
                    Tile tile = tiles.tile(b,p);
                    if (tile == null) continue;
                    extend(b, p, a, d, x, y, w, h, tile, tiles);
                    for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) {
                        int cell = s + j*16 + i;
                        if (cell != s) removed[(grid[cell]-1) / Q] = true;
                        grid[cell] = 0;
                    }
                    saved += w*h-1;
                }
            }
            if (saved == 0) return source;
            byte[] compact = new byte[(quads-saved)*Q];
            int out = 0;
            for (int q = 0; q < quads; q++) if (!removed[q]) {
                System.arraycopy(data, q*Q, compact, out, Q);
                out += Q;
            }
            // The C API ignores vertex bounds without this per-surface flag. Unmerged
            // quads in the same buffer keep the documented zero/zero opt-out.
            return new TerrainSurface(source.format(), source.layer(), compact, true, source.media(),
                    source.emission(), source.synthesized(), source.subsurface(),
                    source.meshFlags() | MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS);
        }

        private void register(ByteBuffer b, int p) {
            if (b.getLong(p+36) != 0) return;
            int axis = Math.abs(b.getFloat(p+12)) == 1f ? 0 : Math.abs(b.getFloat(p+16)) == 1f ? 1
                    : Math.abs(b.getFloat(p+20)) == 1f ? 2 : -1;
            if (axis < 0) return;
            int n = axis*4, a = ((axis+1)%3)*4, d = ((axis+2)%3)*4;
            float plane = b.getFloat(p+n);
            float x0 = b.getFloat(p+a), y0 = b.getFloat(p+d);
            float x2 = b.getFloat(p+2*V+a), y2 = b.getFloat(p+2*V+d);
            if (plane < 0 || plane > 16 || plane != (int)plane || Math.abs(x0-x2) != 1 || Math.abs(y0-y2) != 1) return;
            float x = Math.min(x0,x2), y = Math.min(y0,y2);
            if (x < 0 || x >= 16 || x != (int)x || y < 0 || y >= 16 || y != (int)y) return;
            int color = b.getInt(p+32);
            int code = 0;
            for (int i = 0; i < 4; i++) {
                int pos = p+i*V;
                if (b.getFloat(pos+n) != plane || b.getInt(pos+32) != color) return;
                float u = b.getFloat(pos+a)-x, v = b.getFloat(pos+d)-y;
                if ((u != 0 && u != 1) || (v != 0 && v != 1)) return;
                code |= ((int)u | ((int)v << 1)) << (i*2);
            }
            if (((code ^ (code >> 4)) & 15) != 15 || ((code ^ (code >> 2)) & 3) % 3 == 0) return;
            int group = (axis*2 + (b.getFloat(p+12+n) < 0 ? 1 : 0))*17 + (int)plane;
            int cell = group * PLANE + (int)y*16 + (int)x;
            // Overlapping or double-rendered layers are not a solid tiling.
            grid[cell] = grid[cell] == 0 ? p+1 : -1;
            layout[cell] = code;
            planes[group] = true;
        }

        private boolean compatible(ByteBuffer b, int origin, int next) {
            if (grid[next] <= 0 || layout[origin] != layout[next]) return false;
            int p = grid[origin]-1, q = grid[next]-1;
            if (b.getInt(p+32) != b.getInt(q+32)) return false;
            for (int i = 0; i < 4; i++) if (b.getLong(p+i*V+24) != b.getLong(q+i*V+24)) return false;
            return true;
        }

        private static void extend(ByteBuffer b, int p, int a, int d, int x, int y, int w, int h, Tile tile, Tiles tiles) {
            boolean alongX = b.getFloat(p+a) != b.getFloat(p+V+a);
            boolean alongU = b.getFloat(p+24) != b.getFloat(p+V+24);
            int repeatU = alongX == alongU ? w : h;
            int repeatV = alongX == alongU ? h : w;
            float du = (float)((repeatU-1)*(tile.right-tile.left)) / tiles.width;
            float dv = (float)((repeatV-1)*(tile.bottom-tile.top)) / tiles.height;
            float maxU = Math.max(b.getFloat(p+24), b.getFloat(p+2*V+24));
            float maxV = Math.max(b.getFloat(p+28), b.getFloat(p+2*V+28));
            for (int i = 0; i < 4; i++) {
                int pos = p+i*V;
                if (b.getFloat(pos+a) != x) b.putFloat(pos+a, x+w);
                if (b.getFloat(pos+d) != y) b.putFloat(pos+d, y+h);
                if (b.getFloat(pos+24) == maxU) b.putFloat(pos+24, maxU+du);
                if (b.getFloat(pos+28) == maxV) b.putFloat(pos+28, maxV+dv);
                b.putInt(pos+36, tile.min).putInt(pos+40, tile.max);
            }
        }
    }
}
