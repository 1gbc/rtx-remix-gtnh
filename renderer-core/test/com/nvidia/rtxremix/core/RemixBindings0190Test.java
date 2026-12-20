package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.ErrorCode;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.RemixException;
import com.nvidia.rtxremix.StructType;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class RemixBindings0190Test {

    @Test
    void textureFormatValuesMatchVulkanVkFormatAndCapi0190() {
        assertEquals(9, TextureFormat.R8_UNORM);
        assertEquals(16, TextureFormat.RG8_UNORM);
        assertEquals(37, TextureFormat.RGBA8_UNORM);
        assertEquals(43, TextureFormat.RGBA8_SRGB);
        assertEquals(44, TextureFormat.BGRA8_UNORM);
        assertEquals(50, TextureFormat.BGRA8_SRGB);
        assertEquals(97, TextureFormat.RGBA16_SFLOAT);
        assertEquals(100, TextureFormat.R32_SFLOAT);
        assertEquals(109, TextureFormat.RGBA32_SFLOAT);

        // Defaults must also use 0.19.0 VkFormat values, never legacy 0..8
        var fromMem = TextureFromMemoryInfo.builder().build();
        assertEquals(TextureFormat.RGBA8_SRGB, fromMem.format);
        var patch = new TexturePatch();
        assertEquals(TextureFormat.RGBA8_UNORM, patch.format);
    }

    @Test
    void structTypesErrorCodesAndCategoryBitsMatchCapi0190Header() {
        assertEquals(14, ErrorCode.NOT_SUPPORTED);
        assertEquals("NOT_SUPPORTED", ErrorCode.toString(ErrorCode.NOT_SUPPORTED));
        assertEquals(1 << 27, InstanceCategoryBit.SLUDGE);

        assertEquals(28, StructType.INSTANCE_INFO_PARTICLE_OBJECT_PICKING_EXT);
        assertEquals(29, StructType.INSTANCE_INFO_PARTICLE_SPAWN_DISTRIBUTION_EXT);
        assertEquals(30, StructType.WATER_SIM_INFO);
        assertEquals(31, StructType.WATER_DISTURBANCE_INFO);
        assertEquals(32, StructType.INSTANCE_INFO_PARTICLE_SCREEN_SIZE_EXT);
        assertEquals(33, StructType.INSTANCE_INFO_PARTICLE_SPAWN_MASK_EXT);
        assertEquals(34, StructType.TEXTURE_FROM_MEMORY_INFO);
        assertEquals(35, StructType.TEXTURE_PATCH_INFO);
        assertEquals(36, StructType.SUBMIT_INFO);
        assertEquals(37, StructType.CONFIG_VARIABLE_RESOLVED_INFO);
        assertEquals(38, StructType.WORLD_ORIGIN_INFO);
    }

    @Test
    void domeLightPreservesHdrVkFormatAndNonSquareRowPitchAcrossPatchUpdates() {
        var created = new ArrayList<TextureFromMemoryInfo>();
        var patched = new ArrayList<TexturePatchInfo>();
        var textures = new RemixTextureStore(
                info -> {
                    created.add(info);
                    return 42L;
                },
                file -> 43L,
                handle -> {});
        var lights = new RemixLightStore(textures, 100L, info -> 44L, handle -> {}, handle -> {});
        var dome = new RemixDomeLight(patched::add, textures, lights);

        // Non-square HDR sky dome layout with explicit padded rowPitch
        var hdrLayout = new RemixDomeLight.ImageLayout(12, 5, TextureFormat.RGBA16_SFLOAT, 128);
        var pixels = ByteBuffer.allocateDirect(128 * 5);

        assertTrue(dome.upload(hdrLayout, 1.5f, pixels));
        assertEquals(1, created.size());
        assertEquals(TextureFormat.RGBA16_SFLOAT, created.get(0).format);
        assertEquals(12, created.get(0).width);
        assertEquals(5, created.get(0).height);

        assertFalse(dome.upload(hdrLayout, 1.5f, pixels));
        assertEquals(1, patched.size());
        TexturePatch p = patched.get(0).entries[0].patches[0];
        assertEquals(TextureFormat.RGBA16_SFLOAT, p.format);
        assertEquals(12, p.width);
        assertEquals(5, p.height);
        assertEquals(128, p.rowPitch);

        // Format change forces texture recreation rather than mismatched format patch
        var hdr32Layout = new RemixDomeLight.ImageLayout(12, 5, TextureFormat.RGBA32_SFLOAT, 12 * 16);
        assertTrue(dome.upload(hdr32Layout, 1.5f, ByteBuffer.allocateDirect(12 * 16 * 5)));
        assertEquals(2, created.size());
        assertEquals(TextureFormat.RGBA32_SFLOAT, created.get(1).format);
        dome.close();
    }

    @Test
    void resolveBridgeFileRejectsMissingPairedBridgeWithoutPathFallback(@TempDir Path tempDir) throws Exception {
        Path d3d9 = tempDir.resolve("d3d9.dll");
        Files.write(d3d9, new byte[]{'M', 'Z'});

        RemixException missing = assertThrows(
                RemixException.class,
                () -> RemixAPI.resolveBridgeFile(d3d9.toString()));
        assertEquals(ErrorCode.LOAD_LIBRARY_FAILURE, missing.getErrorCode());

        Path bridge = tempDir.resolve("remixbridge.dll");
        Files.write(bridge, new byte[]{'M', 'Z'});
        assertEquals(bridge.toAbsolutePath().toFile(), RemixAPI.resolveBridgeFile(d3d9.toString()));
    }
}
