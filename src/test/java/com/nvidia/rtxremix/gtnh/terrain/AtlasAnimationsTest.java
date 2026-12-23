package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.TextureFormat;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AtlasAnimationsTest {
    @Test
    void repeatedStaticFacesCannotActivateAnUnrelatedAnimatedCell() {
        var animations = new AtlasAnimations(info -> {}, ByteBuffer::allocate, buffer -> {});
        animations.bind(1, 42L, 128, 128, TextureFormat.RGBA8_UNORM, null);
        var vertices = ByteBuffer.allocate(8 * HardcodedVertex.STRIDE);
        for (int i = 0; i < 8; i++) {
            int p = i * HardcodedVertex.STRIDE;
            if (i >= 4) {
                vertices.putFloat(p + 24, .75f).putFloat(p + 28, .75f);
                vertices.putInt(p + 40, HardcodedVertex.packHalf2x16(.25f, .25f));
            }
        }
        var cells = new BitSet();
        animations.collectCells(vertices, 8, cells, true);
        assertEquals(BitSet.valueOf(new long[]{1}), cells);
    }

    @Test
    void halfSizeFrameUsesTheInitialAtlasFilterIncludingTransparentTexels() {
        var patches = new ArrayList<Integer>();
        var anim = new AtlasAnimations(info -> patches.add(info.entries[0].patches[0]
                .pixelData.duplicate().order(java.nio.ByteOrder.BIG_ENDIAN).getInt()), ByteBuffer::allocate, b -> {});
        anim.bind(1, 42L, 64, 64, 32, 32, TextureFormat.RGBA8_UNORM, null);
        anim.usage.use(cells -> cells.set(0));
        anim.recordChecked(new int[] {0xffff0000, 0x8000ff00, 0x000000ff, 0xff000000}, 2, 2, 0, 0);
        anim.flush();
        // RGBA, rounding exactly like TerrainAtlas.downsample2x.
        assertEquals(java.util.List.of(0x404040a0), patches);
        anim.invalidate();
    }

    @Test
    void skipsDuplicateFramesAndReusesScratchBuffersAcrossFlushes() {
        var batches = new ArrayList<byte[]>();
        int[] allocations = {0};
        int[] frees = {0};
        var animations = new AtlasAnimations(info -> {
            var patch = info.entries[0].patches[0];
            var copy = new byte[patch.pixelData.remaining()];
            patch.pixelData.duplicate().get(copy);
            batches.add(copy);
        }, size -> {
            allocations[0]++;
            return ByteBuffer.allocate(size);
        }, buffer -> frees[0]++);
        animations.bind(1, 42L, 64, 64, TextureFormat.RGBA8_SRGB, null);
        animations.usage.use(cells -> cells.set(0));

        var frameA = new int[16 * 16];
        Arrays.fill(frameA, 0xFF112233);
        var frameB = new int[16 * 16];
        Arrays.fill(frameB, 0x80445566);

        animations.recordChecked(frameA, 16, 16, 0, 0);
        animations.flush();
        assertEquals(1, batches.size());
        assertEquals(1, animations.updatedRegions());
        assertEquals(1, allocations[0]);
        assertEquals(0, frees[0]);
        // Packed ARGB 0xFF112233 -> RGBA bytes (0x11, 0x22, 0x33, 0xFF).
        assertEquals(0x11, Byte.toUnsignedInt(batches.get(0)[0]));
        assertEquals(0x22, Byte.toUnsignedInt(batches.get(0)[1]));
        assertEquals(0x33, Byte.toUnsignedInt(batches.get(0)[2]));
        assertEquals(0xFF, Byte.toUnsignedInt(batches.get(0)[3]));

        // Submitting the exact same frame again must skip queuing and GPU upload.
        animations.recordChecked(frameA, 16, 16, 0, 0);
        animations.flush();
        assertEquals(1, batches.size());
        assertEquals(1, animations.updatedRegions());
        assertEquals(1, animations.skippedDuplicateUpdates());
        assertEquals(1, allocations[0]);

        // Switching to frame B then reverting back to the already-live frame A before flush cancels the pending upload.
        animations.recordChecked(frameB, 16, 16, 0, 0);
        animations.recordChecked(frameA, 16, 16, 0, 0);
        animations.flush();
        assertEquals(1, batches.size());
        assertEquals(2, animations.skippedDuplicateUpdates());

        // Recording a genuinely new frame uploads cleanly reusing the existing scratch buffer.
        animations.recordChecked(frameB, 16, 16, 0, 0);
        animations.flush();
        assertEquals(2, batches.size());
        assertEquals(2, animations.updatedRegions());
        assertEquals(1, allocations[0], "second flush must reuse the existing scratch buffer");
        assertEquals(0, frees[0]);
        assertEquals(0x44, Byte.toUnsignedInt(batches.get(1)[0]));
        assertEquals(0x55, Byte.toUnsignedInt(batches.get(1)[1]));
        assertEquals(0x66, Byte.toUnsignedInt(batches.get(1)[2]));
        assertEquals(0x80, Byte.toUnsignedInt(batches.get(1)[3]));

        // Re-binding clears cached frame hashes and frees scratch buffers so the first frame uploads again.
        animations.bind(1, 43L, 64, 64, TextureFormat.RGBA8_SRGB, null);
        assertEquals(1, frees[0], "re-bind must free previous scratch buffer");
        animations.usage.use(cells -> cells.set(0));
        animations.recordChecked(frameB, 16, 16, 0, 0);
        animations.flush();
        assertEquals(3, batches.size());
        assertEquals(1, animations.updatedRegions());
        assertEquals(2, allocations[0]);

        animations.invalidate();
        assertEquals(2, frees[0], "invalidate must free scratch buffer without leaking");
    }
}
