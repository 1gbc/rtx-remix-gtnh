package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MachineEmissionTest {
    @Test
    void limitsFallbackToKnownIndicatorSprites() {
        assertTrue(AtlasMaterials.isMachineIndicator("gregtech", "basicmachines/assembler/OVERLAY_FRONT_GLOW"));
        assertTrue(AtlasMaterials.isMachineIndicator("gregtech", "iconsets/OVERLAY_AUTOMAINTENANCE_GLOW"));
        assertTrue(AtlasMaterials.isMachineIndicator("ggfab", "iconsets/OVERLAY_FRONT_ADV_ASSLINE_GLOW"));
        assertTrue(AtlasMaterials.isMachineIndicator("appliedenergistics2", "BlockControllerLights"));
        assertFalse(AtlasMaterials.isMachineIndicator("gregtech", "iconsets/MACHINE_LV_SIDE"));
        assertFalse(AtlasMaterials.isMachineIndicator("appliedenergistics2", "BlockController"));
    }

    @Test
    void retainsTheLampColorAndClearsNeutralAndTransparentTexels() {
        var frame = ByteBuffer.allocate(16);
        var indicator = AtlasMaterials.EmissionMask.INDICATOR;
        AtlasMaterials.writeAnimatedIndicator(frame, 0xffff0000, indicator);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xff00ff00, indicator);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xffc0c0c0, indicator);
        AtlasMaterials.writeAnimatedIndicator(frame, 0x00ff0000, indicator);

        assertTrue(Byte.toUnsignedInt(frame.get(0)) > 0);
        assertEquals(0, frame.get(1));
        assertEquals(0, frame.get(2));
        assertEquals(0, frame.get(4));
        assertTrue(Byte.toUnsignedInt(frame.get(5)) > 0);
        assertEquals(0, frame.get(6));
        assertEquals(0L, frame.getLong(8));
    }

    @Test
    void heatingCoilOnlyEmitsFromActiveForegroundIncludingConnectedTextures() {
        assertTrue(AtlasMaterials.isLitHeatingCoil("gregtech", "iconsets/MACHINE_COIL_CUPRONICKEL_FOREGROUND"));
        assertTrue(AtlasMaterials.isLitHeatingCoil("gregtech", "mcpatcher/ctm/coils/trinium/10.png"));
        assertTrue(AtlasMaterials.isLitHeatingCoil("gregtech", "/mcpatcher/ctm/coils/infinity/11.png"));
        assertFalse(AtlasMaterials.isLitHeatingCoil("gregtech", "iconsets/MACHINE_COIL_CUPRONICKEL_BACKGROUND"));
        assertFalse(AtlasMaterials.isLitHeatingCoil("gregtech", "iconsets/MACHINE_COIL_CUPRONICKEL"));
        assertFalse(AtlasMaterials.isLitHeatingCoil("gregtech", "mcpatcher/ctm/coils/trinium/1.png"));
        assertFalse(AtlasMaterials.isLitHeatingCoil("othermod", "iconsets/MACHINE_COIL_CUPRONICKEL_FOREGROUND"));

        var frame = ByteBuffer.allocate(16);
        var coil = AtlasMaterials.EmissionMask.HEATING_COIL;
        AtlasMaterials.writeAnimatedIndicator(frame, 0xffc0c0c0, coil);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xff287fff, coil);
        AtlasMaterials.writeAnimatedIndicator(frame, 0x00287fff, coil);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xff000000, coil);
        assertTrue(Byte.toUnsignedInt(frame.get(0)) > 0);
        assertEquals(frame.get(0), frame.get(1));
        assertTrue(Byte.toUnsignedInt(frame.get(6)) > Byte.toUnsignedInt(frame.get(5)));
        assertEquals(0L, frame.getLong(8));
    }

    @Test
    void clipsCoilAreaLightToTheCapturedConnectedTextureQuad() {
        var vertices = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE);
        float[][] uvs = {{0.25f, 0.25f}, {0.25f, 0f}, {0.5f, 0f}, {0.5f, 0.25f}};
        for (int vertex = 0; vertex < uvs.length; vertex++) {
            int offset = vertex * HardcodedVertex.STRIDE;
            vertices.putFloat(offset + 24, uvs[vertex][0]);
            vertices.putFloat(offset + 28, uvs[vertex][1]);
        }
        var full = new AtlasMaterials.IndicatorLamp(0.25f, 0.25f, 0.5f, 0.5f, 2f, 3f, 4f);
        assertEquals(new AtlasMaterials.IndicatorLamp(0.375f, 0.125f, 0.25f, 0.25f, 2f, 3f, 4f),
                TerrainFaceLayers.clipCoilLamp(vertices, 0, full));
        var outside = new AtlasMaterials.IndicatorLamp(0.125f, 0.125f, 0.25f, 0.25f, 2f, 3f, 4f);
        assertNull(TerrainFaceLayers.clipCoilLamp(vertices, 0, outside));
    }

    @Test
    void mapsTheSeparateWhiteDisplayOnlyOnTheAssemblerFront() {
        assertTrue(AtlasMaterials.isAssemblerFront("gregtech", "basicmachines/assembler/OVERLAY_FRONT_ACTIVE_GLOW"));
        assertFalse(AtlasMaterials.isAssemblerFront("gregtech", "basicmachines/assembler/OVERLAY_TOP_ACTIVE_GLOW"));
        assertTrue(AtlasMaterials.isWhiteLamp(192, 192, 192, 255, 11, 6, 16, 16));
        assertFalse(AtlasMaterials.isWhiteLamp(192, 192, 192, 255, 6, 6, 16, 16));
        assertFalse(AtlasMaterials.isWhiteLamp(192, 192, 192, 0, 11, 6, 16, 16));
    }

    @Test
    void acceptsSixteenKBlockAtlasAndDownsamplesCleanlyOnFallback() {
        assertTrue(16384L * 16384L * 4L <= TerrainAtlas.MAX_ATLAS_BYTES);
        var src = ByteBuffer.allocate(4 * 4 * 4);
        // Top-left 2x2: average of (40, 80, 120, 160) = 100
        int[] vals = {40, 80, 120, 160};
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                int off = (y * 4 + x) * 4;
                byte v = (byte) vals[y * 2 + x];
                src.put(off, v).put(off + 1, v).put(off + 2, v).put(off + 3, (byte) 255);
            }
        }
        var dst = ByteBuffer.allocate(2 * 2 * 4);
        TerrainAtlas.downsample2x(src, 4, 4, dst, 2, 2);
        assertEquals(100, Byte.toUnsignedInt(dst.get(0)));
        assertEquals(100, Byte.toUnsignedInt(dst.get(1)));
        assertEquals(100, Byte.toUnsignedInt(dst.get(2)));
        assertEquals(255, Byte.toUnsignedInt(dst.get(3)));
    }

    @Test
    void lightsLanternGlassCoreWhileKeepingIronCageDark() {
        assertEquals(AtlasMaterials.EmissionMask.LANTERN,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("minecraft", "lantern"), false));
        assertEquals(AtlasMaterials.EmissionMask.LANTERN,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("minecraft", "soul_lantern"), false));
        assertEquals(AtlasMaterials.EmissionMask.SEA_LANTERN,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("minecraft", "sea_lantern"), false));
        assertEquals(AtlasMaterials.EmissionMask.NONE,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("minecraft", "lantern"), true));

        // Iron top/bottom (#495065) and brown vertical border (#814023, #8B5230) stay unlit as the frame;
        // surrounding glass ring emits at medium strength; center 2x2 hot core emits at maximum strength.
        assertEquals(8192, AtlasMaterials.emissionAtlasSide(8192));
        assertEquals(8192, AtlasMaterials.emissionAtlasSide(16384));
        assertEquals(0, AtlasMaterials.EmissionMask.LANTERN.brightness(0x49, 0x50, 0x65, 255));
        assertEquals(0, AtlasMaterials.EmissionMask.LANTERN.brightness(0x81, 0x40, 0x23, 255));
        assertEquals(0, AtlasMaterials.EmissionMask.LANTERN.brightness(0x8B, 0x52, 0x30, 255));
        int warmOuterRing = AtlasMaterials.EmissionMask.LANTERN.brightness(0xC3, 0x63, 0x22, 255);
        int warmInnerRing = AtlasMaterials.EmissionMask.LANTERN.brightness(0xF9, 0xC9, 0x66, 255);
        int warmCore = AtlasMaterials.EmissionMask.LANTERN.brightness(0xFF, 0xFF, 0xD5, 255);
        int warmCoreAlt = AtlasMaterials.EmissionMask.LANTERN.brightness(0xFD, 0xFD, 0x8B, 255);
        assertTrue(warmOuterRing >= 14 && warmOuterRing <= warmInnerRing && warmInnerRing <= 36);
        assertEquals(120, warmCore);
        assertEquals(120, warmCoreAlt);
        assertTrue(warmCore >= warmInnerRing * 3);

        int soulOuterRing = AtlasMaterials.EmissionMask.LANTERN.brightness(0x03, 0x96, 0x9A, 255);
        int soulInnerRing = AtlasMaterials.EmissionMask.LANTERN.brightness(0x6D, 0xED, 0xF1, 255);
        int soulCore = AtlasMaterials.EmissionMask.LANTERN.brightness(0xF4, 0xFA, 0xFF, 255);
        int soulCoreAlt = AtlasMaterials.EmissionMask.LANTERN.brightness(0xC4, 0xFD, 0xFF, 255);
        assertTrue(soulOuterRing >= 14 && soulOuterRing <= soulInnerRing && soulInnerRing <= 36);
        assertEquals(120, soulCore);
        assertEquals(120, soulCoreAlt);
        assertTrue(soulCore >= soulInnerRing * 3);

        assertEquals(0, AtlasMaterials.EmissionMask.SEA_LANTERN.brightness(0x4F, 0x82, 0x74, 255));
        assertTrue(AtlasMaterials.EmissionMask.SEA_LANTERN.brightness(0xE0, 0xEA, 0xE4, 255) > 70);
    }

    @Test
    void dilatesWhiteTransparentHolesWithDarkFrameRgbWithoutChangingAlpha() {
        // 4x4 frame: dark border (0x20,0x22,0x26,a=255), pure-white transparent interior (0xFF,0xFF,0xFF,a=0).
        var rgba = ByteBuffer.allocate(4 * 4 * 4);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                int off = (y * 4 + x) * 4;
                boolean border = x == 0 || y == 0 || x == 3 || y == 3;
                if (border) {
                    rgba.put(off, (byte) 0x20).put(off + 1, (byte) 0x22).put(off + 2, (byte) 0x26).put(off + 3, (byte) 255);
                } else {
                    rgba.put(off, (byte) 0xFF).put(off + 1, (byte) 0xFF).put(off + 2, (byte) 0xFF).put(off + 3, (byte) 0);
                }
            }
        }
        assertTrue(TerrainAtlas.dilateTransparentRgb(rgba, 4, 0, 0, 4, 4));
        // Interior pixel (1,1) keeps alpha=0 and receives the dark frame RGB instead of white.
        int hole = (1 * 4 + 1) * 4;
        assertEquals(0x20, Byte.toUnsignedInt(rgba.get(hole)));
        assertEquals(0x22, Byte.toUnsignedInt(rgba.get(hole + 1)));
        assertEquals(0x26, Byte.toUnsignedInt(rgba.get(hole + 2)));
        assertEquals(0, Byte.toUnsignedInt(rgba.get(hole + 3)));
        assertEquals(127, TerrainAtlas.CUTOUT_ALPHA_THRESHOLD);
        assertEquals(26, TerrainAtlas.DECAL_ALPHA_THRESHOLD);
    }

    @Test
    void keepsBothSidesOfSharedCutoutBoundaryAndDropsOnlyExactCopies() {
        int quad = 4 * HardcodedVertex.STRIDE;
        var vertices = ByteBuffer.allocate(4 * quad);
        putHorizontalQuad(vertices, 0, 1.0f, 1.0f, 0.25f, 0.50f);
        putHorizontalQuad(vertices, quad, 1.0f, 1.0f, 0.25f, 0.50f);
        putHorizontalQuad(vertices, 2 * quad, 1.0f, -1.0f, 0.25f, 0.50f);
        putHorizontalQuad(vertices, 3 * quad, 1.0f, -1.0f, 0.50f, 0.75f);

        int remaining = TerrainFaceLayers.removeIdenticalQuads(vertices, 16);
        assertEquals(12, remaining);
        assertEquals(3 * quad, vertices.limit());
        assertEquals(1.0f, vertices.getFloat(16));
        assertEquals(-1.0f, vertices.getFloat(quad + 16));
        assertEquals(0.25f, vertices.getFloat(quad + 24));
        assertEquals(0.50f, vertices.getFloat(2 * quad + 24));
    }

    private static void putHorizontalQuad(ByteBuffer buf, int base, float y, float ny, float u0, float u1) {
        float[][] xz = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        float[][] uv = {{u0, 0}, {u1, 0}, {u1, 0.25f}, {u0, 0.25f}};
        for (int i = 0; i < 4; i++) {
            int corner = ny > 0 ? (4 - i) % 4 : i;
            int off = base + corner * HardcodedVertex.STRIDE;
            buf.putFloat(off, xz[i][0]).putFloat(off + 4, y).putFloat(off + 8, xz[i][1]);
            buf.putFloat(off + 12, 0f).putFloat(off + 16, ny).putFloat(off + 20, 0f);
            buf.putFloat(off + 24, uv[i][0]).putFloat(off + 28, uv[i][1]);
            buf.putInt(off + 32, -1);
        }
    }
}
