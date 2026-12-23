package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.RemixMaterialStore;
import com.nvidia.rtxremix.core.RemixTextureStore;
import com.nvidia.rtxremix.core.SceneCleanup;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.BitSet;
import java.util.function.LongSupplier;

/** Keeps the confirmed stone sprite and its mip chain independent of adjacent atlas sprites. */
@Lwjgl3Aware
final class StoneSpriteTexture implements AutoCloseable {
    private static final int U_OFFSET = 24;
    private static final int V_OFFSET = 28;

    private final Bounds bounds;
    private final RemixTextureStore textures;
    private final long texture;
    private final RemixMaterialStore.Material material;

    private StoneSpriteTexture(Bounds bounds, RemixTextureStore textures, long texture,
            RemixMaterialStore.Material material) {
        this.bounds = bounds;
        this.textures = textures;
        this.texture = texture;
        this.material = material;
    }

    static StoneSpriteTexture create(Bounds bounds, ByteBuffer atlas, int format, float roughness,
            LongSupplier nextHash, RemixTextureStore textures, RemixMaterialStore materials) {
        if (!bounds.valid()) return null;
        var tile = MemoryUtil.memAlloc(bounds.width() * bounds.height() * 4);
        try {
            if (!bounds.copyOpaquePixels(atlas, tile)) return null;
            long texture = textures.createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(nextHash.getAsLong()).size(bounds.width(), bounds.height()).format(format)
                    .purpose(TexturePurpose.COLOR).pixelData(tile).build());
            try {
                var opaque = MaterialInfoOpaqueEXT.builder().albedoConstant(1f, 1f, 1f)
                        .roughnessConstant(roughness).metallicConstant(0f)
                        .useDrawCallAlphaState(false).alphaTestType(7);
                var material = materials.create(MaterialInfo.builder().hash(nextHash.getAsLong())
                        .albedoTexture(texture).filterMode(0)
                        .wrapMode(MaterialInfo.WRAP_MODE_CLAMP, MaterialInfo.WRAP_MODE_CLAMP)
                        .opaqueExt(opaque.build()).build());
                return new StoneSpriteTexture(bounds, textures, texture, material);
            } catch (RuntimeException | LinkageError failure) {
                try { textures.destroy(texture); }
                catch (RuntimeException | LinkageError cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        } finally {
            MemoryUtil.memFree(tile);
        }
    }

    Split split(TerrainSurface surface) {
        return bounds.split(surface);
    }

    RemixMaterialStore.Material write(TerrainSurface surface, ByteBuffer vertices) {
        surface.writeRemixVertices(vertices);
        bounds.remap(vertices, surface.vertexCount());
        return material;
    }

    @Override public void close() {
        SceneCleanup.runAll(material::close, () -> textures.destroy(texture));
    }

    record Split(TerrainSurface atlas, TerrainSurface stone) {}

    record Bounds(int x, int y, int width, int height, int atlasWidth, int atlasHeight) {
        private boolean valid() {
            return width > 0 && height > 0 && x >= 0 && y >= 0 && x <= atlasWidth - width
                    && y <= atlasHeight - height;
        }

        boolean copyOpaquePixels(ByteBuffer atlas, ByteBuffer target) {
            if (!valid()) return false;
            for (int row = 0; row < height; row++) {
                int start = ((y + row) * atlasWidth + x) * 4;
                for (int column = 0; column < width; column++) {
                    if (atlas.get(start + column * 4 + 3) != (byte) 0xff) return false;
                }
                int length = width * 4;
                target.put(target.position(), atlas, start, length).position(target.position() + length);
            }
            target.flip();
            return true;
        }

        Split split(TerrainSurface surface) {
            var data = surface.data();
            int stride = surface.prepared() ? HardcodedVertex.STRIDE : surface.format().stride;
            int quadBytes = stride * 4;
            if (data.length % quadBytes != 0) return new Split(surface, null);
            int quads = data.length / quadBytes;
            var vertices = ByteBuffer.wrap(data).order(surface.prepared() ? ByteOrder.nativeOrder() : ByteOrder.LITTLE_ENDIAN);
            float minU = x / (float) atlasWidth, maxU = (x + width) / (float) atlasWidth;
            float minV = y / (float) atlasHeight, maxV = (y + height) / (float) atlasHeight;
            BitSet stone = null;
            int count = 0;
            for (int quad = 0; quad < quads; quad++) {
                if (!inside(vertices, quad * quadBytes, stride, surface, minU, minV, maxU, maxV)) continue;
                if (stone == null) stone = new BitSet(quads);
                stone.set(quad);
                count++;
            }
            if (count == 0) return new Split(surface, null);
            if (count == quads) return new Split(null, surface);
            var atlasData = new byte[(quads - count) * quadBytes];
            var stoneData = new byte[count * quadBytes];
            for (int quad = 0, atlasOffset = 0, stoneOffset = 0; quad < quads; quad++) {
                if (stone.get(quad)) {
                    System.arraycopy(data, quad * quadBytes, stoneData, stoneOffset, quadBytes);
                    stoneOffset += quadBytes;
                } else {
                    System.arraycopy(data, quad * quadBytes, atlasData, atlasOffset, quadBytes);
                    atlasOffset += quadBytes;
                }
            }
            return new Split(withData(surface, atlasData), withData(surface, stoneData));
        }

        private static TerrainSurface withData(TerrainSurface surface, byte[] data) {
            return new TerrainSurface(surface.format(), surface.layer(), data, surface.prepared(), surface.media(),
                    surface.emission(), surface.synthesized(), surface.subsurface(), surface.meshFlags());
        }

        private static boolean inside(ByteBuffer vertices, int start, int stride, TerrainSurface surface,
                float minU, float minV, float maxU, float maxV) {
            for (int corner = 0; corner < 4; corner++) {
                int offset = start + corner * stride;
                float u = surface.prepared() ? vertices.getFloat(offset + U_OFFSET)
                        : surface.format().readUv(vertices, offset, 0);
                float v = surface.prepared() ? vertices.getFloat(offset + V_OFFSET)
                        : surface.format().readUv(vertices, offset, 1);
                if (!(u >= minU && u <= maxU && v >= minV && v <= maxV)) return false;
            }
            return true;
        }

        void remap(ByteBuffer vertices, int count) {
            for (int vertex = 0; vertex < count; vertex++) {
                int offset = vertex * HardcodedVertex.STRIDE;
                float u = vertices.getFloat(offset + U_OFFSET);
                float v = vertices.getFloat(offset + V_OFFSET);
                vertices.putFloat(offset + U_OFFSET, (u * atlasWidth - x) / width);
                vertices.putFloat(offset + V_OFFSET, (v * atlasHeight - y) / height);
            }
        }
    }
}
