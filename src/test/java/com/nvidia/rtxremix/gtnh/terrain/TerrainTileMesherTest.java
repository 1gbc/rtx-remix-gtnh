package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainTileMesherTest {
    private static final int V = HardcodedVertex.STRIDE;

    @Test
    void tilesAPermutedRectangleAndKeepsTheOriginalTexelScale() {
        for (boolean rotate : new boolean[]{false,true}) {
            var input = wall(rotate);
            var joined = new TerrainTileMesher.Scratch().merge(input, tiles());
            assertEquals(4, joined.vertexCount());
            assertEquals(MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS, joined.meshFlags());
            var data = ByteBuffer.wrap(joined.data()).order(ByteOrder.nativeOrder());
            assertEquals(3f, data.getFloat(2*V));
            assertEquals(2f, data.getFloat(2*V+4));
            assertEquals(7f, data.getFloat(2*V+8));
            assertEquals(0.25f + (rotate ? 2f : 3f) * 0.25f, data.getFloat(2*V+24));
            assertEquals(0.50f + (rotate ? 3f : 2f) * 0.25f, data.getFloat(2*V+28));
            assertEquals(HardcodedVertex.packHalf2x16(0.25f,0.5f), data.getInt(36));
            assertEquals(HardcodedVertex.packHalf2x16(0.5f,0.75f), data.getInt(40));
        }
    }

    @Test
    void protectsTintEdgesCroppedTilesAndTransparentSprites() {
        var scratch = new TerrainTileMesher.Scratch();
        var input = wall(false);
        var data = ByteBuffer.wrap(input.data()).order(ByteOrder.nativeOrder());
        data.putInt(32,0xff002244);
        var joined = scratch.merge(input,tiles());
        assertTrue(joined.vertexCount() >= 12);
        assertEquals(MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS, joined.meshFlags());
        assertEquals(0L, ByteBuffer.wrap(joined.data()).getLong(36), "Untiled first quad keeps zero bounds");
        assertEquals(0xff002244, ByteBuffer.wrap(joined.data()).order(ByteOrder.nativeOrder()).getInt(32));
        var cropped = wall(false);
        data = ByteBuffer.wrap(cropped.data()).order(ByteOrder.nativeOrder());
        for (int i=0; i<cropped.vertexCount(); i++) data.putFloat(i*V+24,data.getFloat(i*V+24)+0.02f);
        assertSame(cropped, scratch.merge(cropped,tiles()));
        assertEquals(0, cropped.meshFlags());
        var clear = new TerrainTileMesher.Tiles(64,64);
        clear.add(16,32,16,16,ByteBuffer.allocate(64*64*4));
        var untouched = wall(false);
        assertSame(untouched,scratch.merge(untouched,clear));
    }

    private static TerrainTileMesher.Tiles tiles() {
        var tiles = new TerrainTileMesher.Tiles(64,64);
        var pixels = ByteBuffer.allocate(64*64*4);
        java.util.Arrays.fill(pixels.array(),(byte)255);
        tiles.add(16,32,16,16,pixels);
        return tiles;
    }

    private static TerrainSurface wall(boolean rotate) {
        var bytes = ByteBuffer.allocate(6*4*V).order(ByteOrder.nativeOrder());
        for (int cell : new int[]{5,2,0,3,1,4}) {
            for (int i=0; i<4; i++) {
                int x = (i == 1 || i == 2) ? 1 : 0, y = i < 2 ? 0 : 1;
                int start = bytes.position();
                bytes.putFloat(cell%3+x).putFloat(cell/3+y).putFloat(7f);
                bytes.putFloat(0).putFloat(0).putFloat(1);
                bytes.putFloat(0.25f+0.25f*(rotate ? y : x)).putFloat(0.50f+0.25f*(rotate ? x : y));
                bytes.putInt(-1).position(start+V);
            }
        }
        return new TerrainSurface(TerrainVertexFormat.COMPACT, TerrainScene.Layer.SOLID, bytes.array(),true,null);
    }
}
