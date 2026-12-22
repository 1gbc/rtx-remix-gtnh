package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.TerrainSection;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.util.IIcon;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.IBlockAccess;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class TerrainFaceLayersTest {
    @Test
    void cutScreenLightsFollowCapturedHalfHeightFacesAndKeepThePartsDye() {
        var icon = new Sprite(0.5f);
        var icons = new IIcon[6];
        Arrays.fill(icons, icon);
        var fixture = ModLampColors.tintedBlock(5, 0x00ff00);
        var part = new MicroblockLights.Part(1, new MicroblockLights.Point(0, 0, 0),
                new MicroblockLights.Point(4096, 2048, 4096), icons, fixture, true);
        var air = new Block(Material.air) {
            @Override public boolean isOpaqueCube() { return false; }
        };
        var stone = new Block(Material.rock) {};
        var section = new TerrainSection(-16, 64, 16, new Object(), () -> false);
        boolean[] obstructed = {false};
        var world = (IBlockAccess) Proxy.newProxyInstance(IBlockAccess.class.getClassLoader(),
                new Class<?>[]{IBlockAccess.class}, (proxy, method, args) -> obstructed[0] ? stone : air);
        for (var format : TerrainVertexFormat.values()) {
            var face = halfHeightSide(format, 0.52f);
            var unrelated = halfHeightSide(format, 0.72f);
            var input = ByteBuffer.allocate(face.length * 3).put(face).put(face).put(unrelated).array();
            var surface = new TerrainSurface(format, TerrainScene.Layer.CUTOUT, input);
            var lamps = new ArrayList<BlockLights.Source>();
            var lighting = new BlockLights.SectionLighting(lamps, Map.of(), Map.of(0, List.of(part)));
            obstructed[0] = false;
            var surfaces = TerrainFaceLayers.splitDecorativeFaces(List.of(surface), lighting, section, world);
            assertEquals(2, surfaces.size());
            var emissive = surfaces.stream().filter(value -> fixture.equals(value.emission())).findFirst().orElseThrow();
            assertEquals(8, emissive.vertexCount());
            assertEquals(1, lamps.size());
            var rectangle = BlockLights.describe(lamps.get(0), -16, 16).rectExt;
            assertEquals(0.5f, rectangle.position.x);
            assertEquals(64.25f, rectangle.position.y);
            assertEquals(1.008f, rectangle.position.z, 0.0001f);
            assertEquals(0.98f, rectangle.xSize, 0.0001f);
            assertEquals(0.49f, rectangle.ySize, 0.0001f);
            assertEquals(1f, rectangle.direction.z);
            assertTrue(BlockLights.describe(lamps.get(0), -16, 16).radiance.y > 0);
            assertNull(BlockLights.describe(lamps.get(0), -16, 16).sphereExt);

            lamps.clear();
            obstructed[0] = true;
            TerrainFaceLayers.splitDecorativeFaces(List.of(surface), lighting, section, world);
            assertTrue(lamps.isEmpty());
        }
    }

    @Test
    void glowstoneAndOtherLuminousMicroblocksEmitSelfLitFaceMaterials() {
        var glowstone = new Block(Material.glass) {};
        var fixture = MicroblockLights.fixtureFor(glowstone, 0, 15, null);
        assertTrue(fixture != null && fixture.level() == 15);
        assertEquals(BlockLightColor.NEUTRAL, fixture.color());
        assertNull(MicroblockLights.fixtureFor(glowstone, 0, 0, null));

        var icon = new Sprite(0.5f);
        var icons = new IIcon[6];
        Arrays.fill(icons, icon);
        var pillar = new MicroblockLights.Part(1, new MicroblockLights.Point(0, 0, 0),
                new MicroblockLights.Point(4096, 2048, 4096), icons, fixture, true);
        var air = new Block(Material.air) {
            @Override public boolean isOpaqueCube() { return false; }
        };
        var section = new TerrainSection(0, 64, 0, new Object(), () -> false);
        var world = (IBlockAccess) Proxy.newProxyInstance(IBlockAccess.class.getClassLoader(),
                new Class<?>[]{IBlockAccess.class}, (proxy, method, args) -> air);
        var surface = new TerrainSurface(TerrainVertexFormat.COMPACT, TerrainScene.Layer.SOLID,
                halfHeightSide(TerrainVertexFormat.COMPACT, 0.52f));
        var lamps = new ArrayList<BlockLights.Source>();
        var split = TerrainFaceLayers.splitDecorativeFaces(List.of(surface),
                new BlockLights.SectionLighting(lamps, Map.of(), Map.of(0, List.of(pillar))), section, world);
        assertEquals(1, split.size());
        assertEquals(fixture, split.get(0).emission());
        assertEquals(1, lamps.size());
    }

    @Test
    void glowstoneUsesTexturedSurfaceEmissionWithAuthoredEmissionPriority() {
        var id = new ResourceLocation("minecraft:glowstone");
        assertEquals(AtlasMaterials.EmissionMask.GLOWSTONE, AtlasMaterials.emissionMask(id, null));
        var specular = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        specular.setRGB(0, 0, 0xff352500);
        assertEquals(AtlasMaterials.EmissionMask.GLOWSTONE, AtlasMaterials.emissionMask(id, specular));
        specular.setRGB(1, 0, 0x80352500);
        assertEquals(AtlasMaterials.EmissionMask.NONE, AtlasMaterials.emissionMask(id, specular));
        var pixels = ByteBuffer.allocate(8);
        var mask = AtlasMaterials.EmissionMask.GLOWSTONE;
        AtlasMaterials.writeAnimatedIndicator(pixels, 0xffc08030, mask);
        AtlasMaterials.writeAnimatedIndicator(pixels, 0xff946940, mask);
        assertTrue(Byte.toUnsignedInt(pixels.get(0)) > Byte.toUnsignedInt(pixels.get(4)));
        assertTrue(Byte.toUnsignedInt(pixels.get(4)) > 0);
        assertEquals(120, mask.brightness(255, 255, 255, 255));
        var brightest = ByteBuffer.allocate(4);
        AtlasMaterials.writeAnimatedIndicator(brightest, 0xffffffff, mask);
        int encoded = Byte.toUnsignedInt(brightest.get(0));
        int afterTextureDecode = Math.round(255 * BlockLightColor.fromSrgb(encoded << 16).red());
        assertEquals(120f / 254, BlockLightColor.fromSrgb(afterTextureDecode << 16).red(), 0.008f);
        assertEquals(36, mask.brightness(122, 91, 44, 255));
        assertEquals(0, mask.brightness(0, 0, 0, 255));
        assertEquals(0, mask.brightness(255, 255, 255, 0));
    }

    @Test
    void transfersOnlyGrassOverlaysWithMatchingBaseFacesAcrossCaptureBatches() {
        var base = new Sprite(0.25f);
        var overlay = new Sprite(0.5f);
        for (var format : TerrainVertexFormat.values()) {
            var solid = new TerrainSurface(format, TerrainScene.Layer.SOLID, side(format, 2, 0.26f, false));
            var compatible = side(format, 2, 0.51f, false);
            var otherPlane = side(format, 3, 0.51f, false);
            var otherFacing = side(format, 2, 0.51f, true);
            var otherSprite = side(format, 2, 0.70f, false);
            var cutout = ByteBuffer.allocate(compatible.length * 4)
                    .put(compatible).put(otherPlane).put(otherFacing).put(otherSprite).array();
            var routed = TerrainDecals.split(List.of(solid, new TerrainSurface(format, TerrainScene.Layer.CUTOUT,
                    cutout)), base, overlay);
            assertEquals(List.of(TerrainScene.Layer.SOLID, TerrainScene.Layer.CUTOUT, TerrainScene.Layer.DECAL),
                    routed.stream().map(TerrainSurface::layer).toList());
            assertArrayEquals(ByteBuffer.allocate(compatible.length * 3)
                    .put(otherPlane).put(otherFacing).put(otherSprite).array(), routed.get(1).data());
            assertArrayEquals(compatible, routed.get(2).data());
            var decoded = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.LITTLE_ENDIAN);
            routed.get(2).writeRemixVertices(decoded);
            TerrainDecals.writeBounds(decoded, 4, overlay);
            assertEquals(2.0f, decoded.getFloat(8));
            assertEquals(HardcodedVertex.packHalf2x16(0.5f, 0.25f), decoded.getInt(36));
        }
    }

    private static byte[] side(TerrainVertexFormat format, int z, float u, boolean reverse) {
        var bytes = ByteBuffer.allocate(4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        int[] x = {0, 1, 1, 0}, y = {0, 0, 1, 1};
        for (int i = 0; i < 4; i++) {
            int corner = reverse ? 3 - i : i;
            int offset = i * format.stride;
            if (format == TerrainVertexFormat.COMPACT) {
                bytes.putShort(offset, (short) ((x[corner] + 8) << 11));
                bytes.putShort(offset + 2, (short) ((y[corner] + 8) << 11));
                bytes.putShort(offset + 4, (short) ((z + 8) << 11));
                int packedU = Math.round(u * 131072);
                bytes.putShort(offset + 12, (short) (packedU >>> 2));
                bytes.putShort(offset + 14, (short) (0.26f * 32768));
                bytes.putShort(offset + 16, (short) ((packedU & 3) << 4));
            } else {
                int uv = offset + (format == TerrainVertexFormat.FORGE ? 12 : 16);
                bytes.putFloat(offset, x[corner]).putFloat(offset + 4, y[corner]).putFloat(offset + 8, z);
                bytes.putFloat(uv, u).putFloat(uv + 4, 0.26f);
            }
        }
        return bytes.array();
    }

    private static byte[] halfHeightSide(TerrainVertexFormat format, float u) {
        var bytes = ByteBuffer.wrap(side(format, 1, u, false)).order(ByteOrder.LITTLE_ENDIAN);
        for (int corner = 2; corner < 4; corner++) {
            int offset = corner * format.stride;
            if (format == TerrainVertexFormat.COMPACT) bytes.putShort(offset + 2, (short) (8.5f * 2048));
            else bytes.putFloat(offset + 4, 0.5f);
        }
        return bytes.array();
    }

    @Test
    void looksUpEachEligibleQuadOnceEvenWhenAnOverlayPrecedesItsBase() {
        var stone = new AtlasMaterials.DecalSprite(new Sprite(0.25f), 0, 0, 16, 16, false);
        var ore = new AtlasMaterials.DecalSprite(new Sprite(0.50f), 16, 0, 32, 16, true);
        for (var format : TerrainVertexFormat.values()) {
            var matched = side(format, 3, 0.51f, false);
            var reversed = side(format, 3, 0.51f, true);
            var missing = side(format, 3, 0.80f, false);
            var data = ByteBuffer.allocate(3 * matched.length).put(matched).put(reversed).put(missing).array();
            var before = data.clone();
            var machine = new TerrainSurface(format, TerrainScene.Layer.MACHINE, data);
            var base = new TerrainSurface(format, TerrainScene.Layer.SOLID, side(format, 3, 0.26f, false));
            var prepared = machine.prepare();
            var glass = new TerrainSurface(format, TerrainScene.Layer.STAINED_GLASS, matched);
            int[] lookups = {0};
            var split = TerrainDecals.split(List.of(machine, prepared, base, glass), null, null, (u, v) -> {
                lookups[0]++;
                return u < 0.3f ? stone : u < 0.55f ? ore : null;
            });
            assertEquals(4, lookups[0], format.name());
            assertEquals(5, split.size());
            assertArrayEquals(ByteBuffer.allocate(2 * matched.length).put(reversed).put(missing).array(),
                    split.get(0).data());
            assertEquals(TerrainScene.Layer.DECAL, split.get(1).layer());
            assertArrayEquals(matched, split.get(1).data());
            assertSame(prepared, split.get(2));
            assertSame(base, split.get(3));
            assertSame(glass, split.get(4));
            assertArrayEquals(before, data);
        }
    }

    @Test
    void rejectsTruncatedSurfaceBeforeRoutingAnyQuads() {
        for (var format : TerrainVertexFormat.values()) {
            var bytes = Arrays.copyOf(side(format, 1, 0.51f, false), 4 * format.stride + 1);
            var partial = new TerrainSurface(format, TerrainScene.Layer.CUTOUT, bytes);
            assertThrows(IllegalArgumentException.class,
                    () -> TerrainDecals.split(List.of(partial), null, null, (u, v) -> null));
        }
    }

    @Test
    void reusesReadOnlyBytesWhenEveryQuadInASurfaceBecomesADecal() {
        for (var format : TerrainVertexFormat.values()) {
            var base = new TerrainSurface(format, TerrainScene.Layer.GRASS_BLOCK, side(format, 1, 0.26f, false));
            var overlay = new TerrainSurface(format, TerrainScene.Layer.CUTOUT, side(format, 1, 0.51f, false));
            var result = TerrainDecals.split(List.of(base, overlay), new Sprite(0.25f), new Sprite(0.50f));
            assertSame(base, result.get(0));
            assertEquals(TerrainScene.Layer.DECAL, result.get(1).layer());
            assertSame(overlay.data(), result.get(1).data());
        }
    }

    @Test
    void sendsOreInlaysWithOpaqueBasesToTheNativeDecalLayer() {
        var stone = new Sprite(0.25f);
        var inlay = new Sprite(0.5f);
        TerrainDecals.SpriteLookup lookup = (u, v) -> {
            if (u < 0.30f) return new AtlasMaterials.DecalSprite(stone, 0, 0, 16, 16, false);
            if (u > 0.50f && u < 0.55f) return new AtlasMaterials.DecalSprite(inlay, 16, 0, 32, 16, true);
            return null;
        };
        for (var format : TerrainVertexFormat.values()) {
            var base = top(format, 2, 0.26f);
            var matched = top(format, 2, 0.51f);
            var unmatched = top(format, 3, 0.51f);
            var input = ByteBuffer.allocate(matched.length + unmatched.length).put(matched).put(unmatched).array();
            var sources = TerrainDecals.split(List.of(
                    new TerrainSurface(format, TerrainScene.Layer.SOLID, base),
                    new TerrainSurface(format, TerrainScene.Layer.CUTOUT, input)), null, null, lookup);
            assertEquals(List.of(TerrainScene.Layer.SOLID, TerrainScene.Layer.CUTOUT, TerrainScene.Layer.DECAL),
                    sources.stream().map(TerrainSurface::layer).toList());
            assertArrayEquals(base, sources.get(0).data());
            assertArrayEquals(unmatched, sources.get(1).data());
            assertArrayEquals(matched, sources.get(2).data());
            var decoded = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.LITTLE_ENDIAN);
            sources.get(2).writeRemixVertices(decoded);
            TerrainDecals.writeBounds(decoded, 4, null, lookup);
            assertEquals(2f, decoded.getFloat(4));
            assertEquals(HardcodedVertex.packHalf2x16(0.5f, 0.25f), decoded.getInt(36));
        }
    }

    @Test
    void classifiesGregTechHatchOverlaysByActualRgbaPixelsWithoutAffectingOtherMachines() {
        int atlasWidth = 64, atlasHeight = 32;
        var atlas = ByteBuffer.allocate(atlasWidth * atlasHeight * 4);

        // Tile (0,0): opaque hull (MACHINE_LV_SIDE / MACHINE_ULV_SIDE with dark opaque pixels)
        fillTile(atlas, atlasWidth, 0, 0, 140, 140, 140, 255);
        putRgba(atlas, atlasWidth, 14, 14, 7, 7, 7, 255);
        putRgba(atlas, atlasWidth, 15, 15, 0, 0, 0, 255);

        // Tile (16,0): OVERLAY_PIPE_IN / OVERLAY_PIPE_OUT (outer A=0, 1px rim A=128, 6x6 dark opening A=255)
        fillTile(atlas, atlasWidth, 16, 0, 255, 255, 255, 0);
        for (int y = 4; y <= 11; y++) {
            for (int x = 4; x <= 11; x++) {
                boolean rim = x == 4 || x == 11 || y == 4 || y == 11;
                if (rim) {
                    putRgba(atlas, atlasWidth, 16 + x, y, 120, 120, 120, 128);
                } else {
                    int shade = (x == 5 && y == 5) ? 0 : 34 + (x - 5) * 8;
                    putRgba(atlas, atlasWidth, 16 + x, y, shade, shade, shade, 255);
                }
            }
        }

        // Tile (32,0): OVERLAY_PIPE_COLOR_RED (28 rim pixels A=128, 228 transparent pixels A=0)
        fillTile(atlas, atlasWidth, 32, 0, 0, 0, 0, 0);
        for (int y = 4; y <= 11; y++) {
            for (int x = 4; x <= 11; x++) {
                if (x == 4 || x == 11 || y == 4 || y == 11) {
                    putRgba(atlas, atlasWidth, 32 + x, y, 180, 60, 60, 128);
                }
            }
        }

        // Tile (48,0): ITEM_IN_SIGN / ITEM_OUT_SIGN (24 orange pixels A=255 around empty 8x8 center A=0)
        fillTile(atlas, atlasWidth, 48, 0, 0, 0, 0, 0);
        for (int x = 6; x <= 9; x++) putRgba(atlas, atlasWidth, 48 + x, 2, 239, 121, 18, 255);
        for (int y = 6; y <= 9; y++) {
            putRgba(atlas, atlasWidth, 48 + 2, y, 239, 121, 18, 255);
            putRgba(atlas, atlasWidth, 48 + 13, y, 239, 121, 18, 255);
        }

        // Tile (0,16): invisible placeholder (OVERLAY_PIPE_COLOR_NONE in resource packs, all A=0)
        fillTile(atlas, atlasWidth, 0, 16, 0, 0, 0, 0);

        assertEquals(AtlasMaterials.DecalKind.OPAQUE_BASE, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/MACHINE_LV_SIDE", false, atlas, atlasWidth, 0, 0, 16, 16));
        assertEquals(AtlasMaterials.DecalKind.NONE, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/MACHINE_LV_SIDE", true, atlas, atlasWidth, 0, 0, 16, 16));

        // Input/output bus black opening & rim (static and animated packs)
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_PIPE_IN", false, atlas, atlasWidth, 16, 0, 32, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_PIPE_IN", true, atlas, atlasWidth, 16, 0, 32, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_PIPE_OUT", false, atlas, atlasWidth, 16, 0, 32, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_PIPE", false, atlas, atlasWidth, 16, 0, 32, 16));

        // Colored ring, indicator signs, and fully transparent placeholder
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_PIPE_COLOR_RED", false, atlas, atlasWidth, 32, 0, 48, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/ITEM_IN_SIGN", false, atlas, atlasWidth, 48, 0, 64, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/ITEM_OUT_SIGN", false, atlas, atlasWidth, 48, 0, 64, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/FLUID_IN_SIGN", false, atlas, atlasWidth, 48, 0, 64, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_ME_INPUT_HATCH", false, atlas, atlasWidth, 48, 0, 64, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_ME_INPUT_HATCH_ACTIVE", false, atlas, atlasWidth, 48, 0, 64, 16));
        assertEquals(AtlasMaterials.DecalKind.NONE, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_PIPE_COLOR_NONE", false, atlas, atlasWidth, 0, 16, 16, 32));
        // Fully opaque replacement of a hatch overlay is not alpha-blended as a decal.
        assertEquals(AtlasMaterials.DecalKind.NONE, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_PIPE_IN", false, atlas, atlasWidth, 0, 0, 16, 16));

        // Existing ore inlays preserved; heating coils and non-GT paths keep existing alpha semantics,
        // while GT hatch/controller/panel overlays (and their _glow layers) classify as OVERLAY.
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "materialicons/METALLIC/ore", false, atlas, atlasWidth, 16, 0, 32, 16));
        assertEquals(AtlasMaterials.DecalKind.NONE, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/MACHINE_COIL_CUPRONICKEL_FOREGROUND", false, atlas, atlasWidth, 16, 0, 32, 16));
        assertEquals(AtlasMaterials.DecalKind.NONE, AtlasMaterials.classifyDecalSprite(
                "gregtech", "advancedmachines/assembler/OVERLAY_FRONT_GLOW", false, atlas, atlasWidth, 48, 0, 64, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_FRONT", false, atlas, atlasWidth, 16, 0, 32, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_PIPELINE_ITEM_SIDE_LEFT_RIGHT_GLOW", false, atlas, atlasWidth, 48, 0, 64, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_ENERGY_ON_WIRELESS_UV", true, atlas, atlasWidth, 48, 0, 64, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_AUTOMAINTENANCE", true, atlas, atlasWidth, 16, 0, 32, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_AUTOMAINTENANCE_GLOW", true, atlas, atlasWidth, 48, 0, 64, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_MUFFLER", false, atlas, atlasWidth, 16, 0, 32, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/BOILER_FRONT", false, atlas, atlasWidth, 16, 0, 32, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "miscutils", "iconsets/OVERLAY_MUFFLER_ADV", false, atlas, atlasWidth, 16, 0, 32, 16));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "ggfab", "iconsets/OVERLAY_FRONT_ADV_ASSLINE_GLOW", false, atlas, atlasWidth, 48, 0, 64, 16));
        // Animated _glow overlay whose frame 0 is completely blank still routes to OVERLAY.
        assertEquals(AtlasMaterials.DecalKind.OVERLAY, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/OVERLAY_MAGLEV_ACTIVE_GLOW", true, atlas, atlasWidth, 0, 16, 16, 32));
        // Near-opaque PTFE casings (min alpha 250) remain opaque base casings rather than decals.
        fillTile(atlas, atlasWidth, 16, 16, 220, 220, 220, 255);
        putRgba(atlas, atlasWidth, 17, 17, 210, 210, 210, 250);
        assertEquals(AtlasMaterials.DecalKind.OPAQUE_BASE, AtlasMaterials.classifyDecalSprite(
                "gregtech", "iconsets/MACHINE_CASING_CHEMICALLY_INERT", false, atlas, atlasWidth, 16, 16, 32, 32));
    }

    @Test
    void routesWirelessMaintenanceAndMufflerHatchesAndMergesUnmatchedMachineBatches() {
        var casing = new Sprite(0.10f);
        var wireless = new Sprite(0.20f);
        var maint = new Sprite(0.30f);
        var maintGlow = new Sprite(0.40f);
        var muffler = new Sprite(0.50f);
        TerrainDecals.SpriteLookup sprites = (u, v) -> {
            if (u >= 0.10f && u <= 0.15f) return new AtlasMaterials.DecalSprite(casing, 0, 0, 16, 16, false);
            if (u >= 0.20f && u <= 0.25f) return new AtlasMaterials.DecalSprite(wireless, 16, 0, 32, 16, true);
            if (u >= 0.30f && u <= 0.35f) return new AtlasMaterials.DecalSprite(maint, 32, 0, 48, 16, true);
            if (u >= 0.40f && u <= 0.45f) return new AtlasMaterials.DecalSprite(maintGlow, 48, 0, 64, 16, true);
            if (u >= 0.50f && u <= 0.55f) return new AtlasMaterials.DecalSprite(muffler, 64, 0, 80, 16, true);
            return null;
        };

        for (var format : TerrainVertexFormat.values()) {
            // SOLID-origin machine batch holds opaque hatch casings; CUTOUT-origin machine batch holds overlays.
            var topBase = side(format, 2, 0.11f, false);
            var midBase = side(format, 3, 0.11f, false);
            var botBase = side(format, 4, 0.11f, false);
            var customBase = side(format, 5, 0.11f, false);
            var solidMachine = ByteBuffer.allocate(topBase.length * 4)
                    .put(topBase).put(midBase).put(botBase).put(customBase).array();

            var topOverlay = side(format, 2, 0.21f, false);
            var midOverlay = side(format, 3, 0.31f, false);
            var midGlow = side(format, 3, 0.41f, false);
            var botOverlay = side(format, 4, 0.51f, false);
            var unmatchedOverlay = side(format, 5, 0.71f, false);
            var cutoutMachine = ByteBuffer.allocate(topBase.length * 5)
                    .put(topOverlay).put(midOverlay).put(midGlow).put(botOverlay).put(unmatchedOverlay).array();

            var routed = TerrainDecals.split(List.of(
                    new TerrainSurface(format, TerrainScene.Layer.MACHINE, solidMachine),
                    new TerrainSurface(format, TerrainScene.Layer.MACHINE, cutoutMachine)), null, null, sprites);
            var merged = TerrainScene.mergeMachineSurfaces(routed);

            assertEquals(List.of(TerrainScene.Layer.MACHINE, TerrainScene.Layer.DECAL),
                    merged.stream().map(TerrainSurface::layer).toList());
            assertArrayEquals(ByteBuffer.allocate(topBase.length * 4)
                    .put(topOverlay).put(midOverlay).put(midGlow).put(botOverlay).array(), merged.get(1).data());

            // Defense-in-depth: the unmatched overlay in CUTOUT-origin MACHINE merges behind the SOLID-origin base
            // so TerrainFaceLayers.separate pushes it outward instead of colliding coplanarly in Tlas::Opaque.
            var prepared = merged.get(0).prepare();
            var vertices = ByteBuffer.wrap(prepared.data()).order(ByteOrder.nativeOrder());
            TerrainFaceLayers.separate(vertices, prepared.vertexCount());
            int quadBytes = 4 * HardcodedVertex.STRIDE;
            assertEquals(5f, vertices.getFloat(3 * quadBytes + 8), 1e-6f);
            assertEquals(5f + 1f / 2048f, vertices.getFloat(4 * quadBytes + 8), 1e-6f);
        }
    }

    @Test
    void preservesCircuitAssemblerCasingsAndOrderedPanelsAcrossMachineBatches() {
        int atlasWidth = 64;
        var atlas = ByteBuffer.allocate(atlasWidth * 16 * 4);
        fillTile(atlas, atlasWidth, 0, 0, 192, 192, 192, 255);
        putRgba(atlas, atlasWidth, 16, 8, 28, 28, 28, 255);
        putRgba(atlas, atlasWidth, 32, 8, 255, 20, 10, 255);
        putRgba(atlas, atlasWidth, 48, 8, 255, 220, 30, 255);
        var names = List.of("iconsets/MACHINE_UV_SIDE", "basicmachines/circuitassembler/OVERLAY_FRONT",
                "basicmachines/circuitassembler/OVERLAY_FRONT_GLOW", "basicmachines/circuitassembler/OVERLAY_TOP_ACTIVE_GLOW");
        var sprites = new AtlasMaterials.DecalSprite[names.size()];
        for (int i = 0; i < names.size(); i++) {
            int left = i * 16;
            var kind = AtlasMaterials.classifyDecalSprite("gregtech", names.get(i), false,
                    atlas, atlasWidth, left, 0, left + 16, 16);
            if (kind == AtlasMaterials.DecalKind.NONE) continue;
            sprites[i] = new AtlasMaterials.DecalSprite(new Sprite(i * 0.25f), left, 0, left + 16, 16,
                    kind == AtlasMaterials.DecalKind.OVERLAY);
        }
        TerrainDecals.SpriteLookup lookup = (u, v) -> sprites[(int) (u * 4)];

        for (var format : TerrainVertexFormat.values()) {
            var front = side(format, 2, 0.01f, false);
            var roof = top(format, 3, 0.01f);
            var frontPanel = side(format, 2, 0.26f, false);
            var frontGlow = side(format, 2, 0.51f, false);
            var roofGlow = top(format, 3, 0.76f);
            var body = ByteBuffer.allocate(front.length * 2).put(front).put(roof).array();
            var decals = ByteBuffer.allocate(front.length * 3).put(frontPanel).put(frontGlow).put(roofGlow).array();
            var routed = TerrainDecals.split(List.of(
                    new TerrainSurface(format, TerrainScene.Layer.MACHINE, decals),
                    new TerrainSurface(format, TerrainScene.Layer.MACHINE, body)), null, null, lookup);

            assertEquals(List.of(TerrainScene.Layer.DECAL, TerrainScene.Layer.MACHINE),
                    routed.stream().map(TerrainSurface::layer).toList());
            assertArrayEquals(decals, routed.get(0).data());
            assertArrayEquals(body, routed.get(1).data());
        }
    }

    @Test
    void routesInputAndOutputBusOverlaysToOrderedNativeDecalsAcrossFormats() {
        var hull = new Sprite(0.10f);
        var pipeIn = new Sprite(0.20f);
        var pipeColor = new Sprite(0.30f);
        var itemIn = new Sprite(0.40f);
        var pipeOut = new Sprite(0.50f);
        var itemOut = new Sprite(0.60f);
        TerrainDecals.SpriteLookup lookup = (u, v) -> {
            if (u >= 0.10f && u <= 0.15f) return new AtlasMaterials.DecalSprite(hull, 0, 0, 16, 16, false);
            if (u >= 0.20f && u <= 0.25f) return new AtlasMaterials.DecalSprite(pipeIn, 16, 0, 32, 16, true);
            if (u >= 0.30f && u <= 0.35f) return new AtlasMaterials.DecalSprite(pipeColor, 32, 0, 48, 16, true);
            if (u >= 0.40f && u <= 0.45f) return new AtlasMaterials.DecalSprite(itemIn, 48, 0, 64, 16, true);
            if (u >= 0.50f && u <= 0.55f) return new AtlasMaterials.DecalSprite(pipeOut, 64, 0, 80, 16, true);
            if (u >= 0.60f && u <= 0.65f) return new AtlasMaterials.DecalSprite(itemOut, 80, 0, 96, 16, true);
            return null;
        };

        for (var format : TerrainVertexFormat.values()) {
            // Plain (uncolored) input bus + dyed input bus + output bus + unmatched/opposite quads
            var inputBase = side(format, 2, 0.11f, false);
            var coloredBase = side(format, 3, 0.11f, false);
            var outputBase = side(format, 4, 0.11f, false);
            var solidData = ByteBuffer.allocate(inputBase.length * 3)
                    .put(inputBase).put(coloredBase).put(outputBase).array();

            var inPipe = side(format, 2, 0.21f, false);
            var inSign = side(format, 2, 0.41f, false);
            var dyedPipe = side(format, 3, 0.21f, false);
            var dyedColor = side(format, 3, 0.31f, false);
            var dyedSign = side(format, 3, 0.41f, false);
            var outPipe = side(format, 4, 0.51f, false);
            var outSign = side(format, 4, 0.61f, false);
            var unmatchedPlane = side(format, 5, 0.21f, false);
            var oppositeFacing = side(format, 2, 0.21f, true);
            var unrelatedCutout = side(format, 2, 0.71f, false);
            var cutoutData = ByteBuffer.allocate(inPipe.length * 10)
                    .put(inPipe).put(inSign)
                    .put(dyedPipe).put(dyedColor).put(dyedSign)
                    .put(outPipe).put(outSign)
                    .put(unmatchedPlane).put(oppositeFacing).put(unrelatedCutout).array();

            var machineData = side(format, 6, 0.71f, false);

            var routed = TerrainDecals.split(List.of(
                    new TerrainSurface(format, TerrainScene.Layer.SOLID, solidData),
                    new TerrainSurface(format, TerrainScene.Layer.CUTOUT, cutoutData),
                    new TerrainSurface(format, TerrainScene.Layer.MACHINE, machineData)), null, null, lookup);

            assertEquals(List.of(
                    TerrainScene.Layer.SOLID,
                    TerrainScene.Layer.CUTOUT,
                    TerrainScene.Layer.DECAL,
                    TerrainScene.Layer.MACHINE),
                    routed.stream().map(TerrainSurface::layer).toList());
            assertArrayEquals(solidData, routed.get(0).data());
            assertArrayEquals(ByteBuffer.allocate(inPipe.length * 3)
                    .put(unmatchedPlane).put(oppositeFacing).put(unrelatedCutout).array(), routed.get(1).data());
            // Exact emission order preserved so dxvk-remix primitiveIndex composites bottom-to-top.
            var expectedDecals = ByteBuffer.allocate(inPipe.length * 7)
                    .put(inPipe).put(inSign)
                    .put(dyedPipe).put(dyedColor).put(dyedSign)
                    .put(outPipe).put(outSign).array();
            assertArrayEquals(expectedDecals, routed.get(2).data());
            // An unrelated machine surface keeps its original path.
            assertArrayEquals(machineData, routed.get(3).data());

            int vertexCount = 7 * 4;
            var decoded = ByteBuffer.allocate(vertexCount * HardcodedVertex.STRIDE).order(ByteOrder.LITTLE_ENDIAN);
            routed.get(2).writeRemixVertices(decoded);
            TerrainDecals.writeBounds(decoded, vertexCount, null, lookup);
            float[] expectedMinU = {0.20f, 0.40f, 0.20f, 0.30f, 0.40f, 0.50f, 0.60f};
            for (int q = 0; q < expectedMinU.length; q++) {
                int quadOffset = q * 4 * HardcodedVertex.STRIDE;
                assertEquals(HardcodedVertex.packHalf2x16(expectedMinU[q], 0.25f), decoded.getInt(quadOffset + 36));
                assertEquals(HardcodedVertex.packHalf2x16(expectedMinU[q] + 0.05f, 0.30f), decoded.getInt(quadOffset + 40));
            }

            // Render-pass optimization OFF: opaque hull and overlays all arrive in CUTOUT.
            var sameBuffer = ByteBuffer.allocate(inputBase.length * 3)
                    .put(inputBase).put(inPipe).put(inSign).array();
            var singleBatch = TerrainDecals.split(List.of(
                    new TerrainSurface(format, TerrainScene.Layer.CUTOUT, sameBuffer)), null, null, lookup);
            assertEquals(List.of(TerrainScene.Layer.CUTOUT, TerrainScene.Layer.DECAL),
                    singleBatch.stream().map(TerrainSurface::layer).toList());
            assertArrayEquals(inputBase, singleBatch.get(0).data());
            assertArrayEquals(ByteBuffer.allocate(inPipe.length * 2).put(inPipe).put(inSign).array(),
                    singleBatch.get(1).data());
        }

        // Negative-zero boundary plane (-0.0f from Math.nextDown(0.0)) still matches +0.0f base.
        for (var format : List.of(TerrainVertexFormat.VANILLA_LIKE, TerrainVertexFormat.FORGE)) {
            var baseZero = sideAtFloatZ(format, 0.0f, 0.11f);
            var overlayNegZero = sideAtFloatZ(format, -0.0f, 0.21f);
            var routed = TerrainDecals.split(List.of(
                    new TerrainSurface(format, TerrainScene.Layer.SOLID, baseZero),
                    new TerrainSurface(format, TerrainScene.Layer.CUTOUT, overlayNegZero)), null, null, lookup);
            assertEquals(List.of(TerrainScene.Layer.SOLID, TerrainScene.Layer.DECAL),
                    routed.stream().map(TerrainSurface::layer).toList());
            assertArrayEquals(overlayNegZero, routed.get(1).data());
        }
    }

    @Test
    void routesHatchDecalsAfterTerrainCaptureClassifiesTheirBlockAsMachine() {
        var machine = new Block(Material.iron) {};
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, null, null);
        var housing = new Sprite(0.10f);
        var opening = new Sprite(0.20f);
        var sign = new Sprite(0.30f);
        var mePanel = new Sprite(0.40f);
        TerrainDecals.SpriteLookup sprites = (u, v) -> {
            if (u >= 0.10f && u <= 0.15f) return new AtlasMaterials.DecalSprite(housing, 0, 0, 16, 16, false);
            if (u >= 0.20f && u <= 0.25f) return new AtlasMaterials.DecalSprite(opening, 16, 0, 32, 16, true);
            if (u >= 0.30f && u <= 0.35f) return new AtlasMaterials.DecalSprite(sign, 32, 0, 48, 16, true);
            if (u >= 0.40f && u <= 0.45f) return new AtlasMaterials.DecalSprite(mePanel, 48, 0, 64, 16, true);
            return null;
        };
        for (var format : TerrainVertexFormat.values()) {
            var lvBase = side(format, 3, 0.11f, false);
            var lvOpening = side(format, 3, 0.21f, false);
            var lvSign = side(format, 3, 0.31f, false);
            var meBase = side(format, 4, 0.11f, false);
            var meFace = side(format, 4, 0.41f, false);
            var unrelated = side(format, 5, 0.71f, false);
            var mesh = ByteBuffer.allocate(lvBase.length * 6)
                    .put(lvBase).put(lvOpening).put(lvSign).put(meBase).put(meFace).put(unrelated).array();
            List<TerrainSurface> surfaces;
            if (format == TerrainVertexFormat.FORGE) {
                surfaces = List.of(new TerrainSurface(format, TerrainScene.Layer.MACHINE, mesh));
            } else {
                var raw = new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, ByteBuffer.wrap(mesh));
                surfaces = CeleritasTranslucentCapture.captureOpaque(raw, optics, false,
                        (x, y, z) -> machine, machine).stream().map(surface -> {
                            var data = new byte[surface.vertices().remaining()];
                            surface.vertices().duplicate().get(data);
                            return new TerrainSurface(surface.format(), surface.layer(), data);
                        }).toList();
                assertEquals(List.of(TerrainScene.Layer.MACHINE), surfaces.stream().map(TerrainSurface::layer).toList());
            }

            var routed = TerrainDecals.split(surfaces, null, null, sprites);
            assertEquals(List.of(TerrainScene.Layer.MACHINE, TerrainScene.Layer.DECAL),
                    routed.stream().map(TerrainSurface::layer).toList());
            assertArrayEquals(ByteBuffer.allocate(lvBase.length * 3).put(lvBase).put(meBase).put(unrelated).array(),
                    routed.get(0).data());
            assertArrayEquals(ByteBuffer.allocate(lvBase.length * 3).put(lvOpening).put(lvSign).put(meFace).array(),
                    routed.get(1).data());
        }
    }

    private static void fillTile(ByteBuffer atlas, int atlasWidth, int originX, int originY, int r, int g, int b, int a) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                putRgba(atlas, atlasWidth, originX + x, originY + y, r, g, b, a);
            }
        }
    }

    private static void putRgba(ByteBuffer atlas, int atlasWidth, int x, int y, int r, int g, int b, int a) {
        int offset = (y * atlasWidth + x) * 4;
        atlas.put(offset, (byte) r).put(offset + 1, (byte) g).put(offset + 2, (byte) b).put(offset + 3, (byte) a);
    }

    private static byte[] sideAtFloatZ(TerrainVertexFormat format, float z, float u) {
        var bytes = ByteBuffer.allocate(4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        int[] x = {0, 1, 1, 0}, y = {0, 0, 1, 1};
        for (int i = 0; i < 4; i++) {
            int offset = i * format.stride;
            int uv = offset + (format == TerrainVertexFormat.FORGE ? 12 : 16);
            bytes.putFloat(offset, x[i]).putFloat(offset + 4, y[i]).putFloat(offset + 8, z);
            bytes.putFloat(uv, u).putFloat(uv + 4, 0.26f);
        }
        return bytes.array();
    }

    private static byte[] top(TerrainVertexFormat format, int y, float u) {
        var buffer = ByteBuffer.wrap(side(format, y, u, false)).order(ByteOrder.LITTLE_ENDIAN);
        for (int offset = 0; offset < buffer.limit(); offset += format.stride) {
            if (format == TerrainVertexFormat.COMPACT) {
                short z = buffer.getShort(offset + 2);
                buffer.putShort(offset + 2, buffer.getShort(offset + 4)).putShort(offset + 4, z);
            } else {
                float z = buffer.getFloat(offset + 4);
                buffer.putFloat(offset + 4, buffer.getFloat(offset + 8)).putFloat(offset + 8, z);
            }
        }
        return buffer.array();
    }

    private record Sprite(float minU) implements IIcon {
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public float getMinU() { return minU; }
        @Override public float getMaxU() { return minU + 0.05f; }
        @Override public float getInterpolatedU(double position) { return minU + (float) position * 0.05f / 16; }
        @Override public float getMinV() { return 0.25f; }
        @Override public float getMaxV() { return 0.30f; }
        @Override public float getInterpolatedV(double position) { return 0.25f + (float) position * 0.05f / 16; }
        @Override public String getIconName() { return "test"; }
    }

    @Test
    void classifiesOnlyKnownCutoutFoliageSprites() {
        assertEquals(TerrainScene.Layer.TALL_GRASS, AtlasMaterials.foliageLayer("minecraft", "tallgrass"));
        assertEquals(TerrainScene.Layer.TALL_GRASS, AtlasMaterials.foliageLayer("minecraft", "fern"));
        assertEquals(TerrainScene.Layer.LEAVES, AtlasMaterials.foliageLayer("biomesoplenty", "leaves_pinkcherry_fancy"));
        assertEquals(TerrainScene.Layer.LEAVES, AtlasMaterials.foliageLayer("natura", "eucalyptus_leaves_fancy"));
        assertEquals(TerrainScene.Layer.LEAVES, AtlasMaterials.foliageLayer("forestry", "leaves/conifers.fancy"));
        assertNull(AtlasMaterials.foliageLayer("forestry", "leaves/fruits.berries"));
        assertNull(AtlasMaterials.foliageLayer("minecraft", "grass_side_overlay"));
        assertNull(AtlasMaterials.foliageLayer("minecraft", "tallgrass_overlay"));
    }

    @Test
    void movesOnlyLaterLayersThatHaveTheSameFace() {
        int stride = HardcodedVertex.STRIDE;
        var vertices = ByteBuffer.allocate(16 * stride).order(ByteOrder.LITTLE_ENDIAN);
        quad(vertices, 0, 0, 3, 1);
        quad(vertices, 4, 0, 3, 1);
        quad(vertices, 8, 1, 3, 1);
        quad(vertices, 12, 0, 3, -1);

        TerrainFaceLayers.separate(vertices, 16);

        assertEquals(3f, vertices.getFloat(8));
        assertTrue(vertices.getFloat(4 * stride + 8) > 3f);
        assertEquals(3f, vertices.getFloat(8 * stride + 8));
        assertEquals(3f, vertices.getFloat(12 * stride + 8));
    }

    @Test
    void exactDedupKeepsFirstOccurrenceAndComparesEveryByteEvenAfterAGap() {
        int quadBytes = 4 * HardcodedVertex.STRIDE;
        var expected = ByteBuffer.allocate((quadBytes + 1) * quadBytes);
        var input = ByteBuffer.allocate(3 * expected.capacity());
        for (int i = -1; i < quadBytes; i++) {
            var bytes = new byte[quadBytes];
            if (i != -1) bytes[i] = (byte) 0x80;
            input.put(bytes).put(bytes);
            expected.put(bytes);
        }
        for (int i = quadBytes; i >= 0; i--) input.put(expected.array(), i * quadBytes, quadBytes);
        for (var backing : List.of(ByteBuffer.allocateDirect(input.capacity() + 2), ByteBuffer.allocate(input.capacity() + 2))) {
            for (var order : List.of(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
                backing.put(0, (byte) 7).put(backing.capacity() - 1, (byte) 9);
                var vertices = backing.slice(1, input.capacity()).order(order).put(input.array()).flip();
                int count = TerrainFaceLayers.removeIdenticalQuads(vertices, vertices.remaining() / HardcodedVertex.STRIDE);
                assertEquals(expected.capacity() / HardcodedVertex.STRIDE, count);
                assertEquals(0, vertices.position());
                assertEquals(order, vertices.order());
                assertEquals(expected.capacity(), vertices.limit());
                assertEquals(-1, vertices.mismatch(expected.rewind()));
                assertEquals(7, backing.get(0));
                assertEquals(9, backing.get(backing.capacity() - 1));
            }
        }
    }

    @Test
    void keepsBothWindingsOfACutoutAndOnlyDropsTheIdenticalCopy() {
        int stride = HardcodedVertex.STRIDE;
        var data = ByteBuffer.allocateDirect(24 * stride).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 6; i++) quad(data, i * 4, 0, i >= 4 ? 1.5f : 1, (i & 1) == 0 ? 1 : -1);
        data.putFloat(12 * stride + 24, 0.25f);
        var expected = ByteBuffer.allocate(20 * stride)
                .put(data.slice(0, 8 * stride)).put(data.slice(12 * stride, 12 * stride)).flip();
        assertEquals(20, TerrainFaceLayers.removeIdenticalQuads(data, 24));
        assertEquals(-1, data.mismatch(expected));
    }

    @Test
    void dropsExactCopiesBeforeOrderingDifferentPanelLayers() {
        int stride = HardcodedVertex.STRIDE;
        var vertices = ByteBuffer.allocate(16 * stride).order(ByteOrder.LITTLE_ENDIAN);
        for (int first = 0; first < 16; first += 4) quad(vertices, first, 0, 3, 1);
        vertices.putFloat(8 * stride + 24, 0.5f);
        vertices.putInt(12 * stride + 32, 0xff2050ff);

        int count = TerrainFaceLayers.removeIdenticalQuads(vertices, 16);
        TerrainFaceLayers.separate(vertices, count);

        assertEquals(12, count);
        assertEquals(12 * stride, vertices.limit());
        assertEquals(0.5f, vertices.getFloat(4 * stride + 24));
        assertEquals(0xff2050ff, vertices.getInt(8 * stride + 32));
        assertTrue(vertices.getFloat(8 * stride + 8) > vertices.getFloat(4 * stride + 8));
    }

    @Test
    void compactsMirroredGrassFacesButKeepsDifferentTextures() {
        int stride = HardcodedVertex.STRIDE;
        var vertices = ByteBuffer.allocate(16 * stride).order(ByteOrder.LITTLE_ENDIAN);
        for (int face = 0; face < 4; face++) {
            for (int i = 0; i < 4; i++) {
                int corner = (face & 1) == 0 ? i : 3 - i;
                int offset = (face * 4 + i) * stride;
                vertices.putFloat(offset, corner & 1);
                vertices.putFloat(offset + 4, corner >> 1);
                vertices.putFloat(offset + 8, face / 2);
                vertices.putFloat(offset + 24, face == 3 ? 0.5f : i * 0.125f);
            }
        }

        assertEquals(12, TerrainFaceLayers.removeMirroredBackfaces(vertices));
        assertEquals(12 * stride, vertices.limit());
        assertEquals(1f, vertices.getFloat(4 * stride + 8));
        assertEquals(0.5f, vertices.getFloat(8 * stride + 24));
    }

    @Test
    void separatesCoplanarCutoutStacksAndSplitsTintedAe2Emissives() {
        int stride = HardcodedVertex.STRIDE;
        // 3 coplanar cutout quads on the same face (e.g. AE2 smart cable or terminal front):
        // Three AE2 layers and an unrelated overlay on the same plane.
        var vertices = ByteBuffer.allocate(16 * stride).order(ByteOrder.nativeOrder());
        quad(vertices, 0, 2, 3, 1);
        quad(vertices, 4, 2, 3, 1);
        quad(vertices, 8, 2, 3, 1);
        quad(vertices, 12, 2, 3, 1);
        for (int i = 0; i < 4; i++) {
            vertices.putFloat(i * stride + 24, 0.1f).putFloat(i * stride + 28, 0.1f).putInt(i * stride + 32, 0xffffffff);
            vertices.putFloat((4 + i) * stride + 24, 0.5f).putFloat((4 + i) * stride + 28, 0.5f)
                    .putInt((4 + i) * stride + 32, 0xff3090ff);
            vertices.putFloat((8 + i) * stride + 24, 0.5f).putFloat((8 + i) * stride + 28, 0.5f)
                    .putInt((8 + i) * stride + 32, 0xff080808);
            vertices.putFloat((12 + i) * stride + 24, 0.9f).putFloat((12 + i) * stride + 28, 0.9f);
        }
        var surface = new TerrainSurface(TerrainVertexFormat.COMPACT, TerrainScene.Layer.CUTOUT,
                vertices.array(), true, null);

        var base = new AtlasMaterials.Ae2Face(true, 0, false, Ae2FaceLighting.Power.SPRITE);
        var overlay = AtlasMaterials.ae2Face("appliedenergistics2", "PartTerminal_Bright", false);
        var split = TerrainFaceLayers.splitDecorativeFaces(List.of(surface), java.util.Map.of(),
                (u, v) -> u > 0.8f ? null : u > 0.4f ? overlay : base,
                (power, data, first) -> Ae2FaceLighting.State.ON);

        assertEquals(2, split.size());
        var plain = split.stream().filter(s -> s.emission() == null).findFirst().orElseThrow();
        var lit = split.stream().filter(s -> s.emission() != null).findFirst().orElseThrow();
        // Plain keeps quad 0 (z = 3.0) and unpowered quad 2 (z = 3.0 + 2/2048); lit gets quad 1 (z = 3.0 + 1/2048).
        assertEquals(12, plain.vertexCount());
        assertEquals(4, lit.vertexCount());
        var plainBuf = ByteBuffer.wrap(plain.data()).order(ByteOrder.nativeOrder());
        var litBuf = ByteBuffer.wrap(lit.data()).order(ByteOrder.nativeOrder());
        assertEquals(3f, plainBuf.getFloat(8));
        assertTrue(litBuf.getFloat(8) > 3f);
        assertTrue(plainBuf.getFloat(4 * stride + 8) > litBuf.getFloat(8));
        assertEquals(3f, plainBuf.getFloat(8 * stride + 8));
        assertEquals(3f, vertices.getFloat(4 * stride + 8), "published source bytes stay immutable");
        assertEquals(6, lit.emission().level());
        assertTrue(lit.emission().color().blue() > lit.emission().color().red());
    }

    @Test
    void terminalPowerGatesBothDefaultAndAuthoredEmission() {
        int stride = HardcodedVertex.STRIDE;
        var vertices = ByteBuffer.allocate(4 * stride).order(ByteOrder.nativeOrder());
        quad(vertices, 0, 2, 3, 1);
        for (int i = 0; i < 4; i++) vertices.putInt(i * stride + 32, 0xffffffff);
        var surface = new TerrainSurface(TerrainVertexFormat.COMPACT, TerrainScene.Layer.CUTOUT, vertices.array(), true, null);

        var defaultFace = AtlasMaterials.ae2Face("appliedenergistics2", "PartTerminal_Bright", false);
        var base = AtlasMaterials.ae2Face("appliedenergistics2", "ItemPart.Terminal", false);
        assertTrue(base.stack());
        assertEquals(0, base.level());
        assertTrue(AtlasMaterials.ae2Face("appliedenergistics2", "BlockCraftingFitSolid", false).stack());
        var authoredFace = AtlasMaterials.ae2Face("appliedenergistics2", "PartTerminal_Bright", true);
        TerrainFaceLayers.Ae2PowerLookup off = (power, data, first) -> {
            assertEquals(Ae2FaceLighting.Power.DISPLAY, power);
            return Ae2FaceLighting.State.OFF;
        };
        TerrainFaceLayers.Ae2PowerLookup on = (power, data, first) -> Ae2FaceLighting.State.ON;
        var offDefault = TerrainFaceLayers.splitDecorativeFaces(List.of(surface), java.util.Map.of(), (u, v) -> defaultFace, off);
        assertSame(surface, offDefault.get(0));
        var offAuthored = TerrainFaceLayers.splitDecorativeFaces(List.of(surface), java.util.Map.of(), (u, v) -> authoredFace, off);
        assertSame(TerrainFaceLayers.UNLIT_AE2, offAuthored.get(0).emission());
        var onAuthored = TerrainFaceLayers.splitDecorativeFaces(List.of(surface), java.util.Map.of(), (u, v) -> authoredFace, on);
        assertSame(surface, onAuthored.get(0));

        var white = AtlasMaterials.ae2Face("appliedenergistics2", "White", true);
        assertEquals(Ae2FaceLighting.Power.DRIVE, white.power());
        var unrelated = TerrainFaceLayers.splitDecorativeFaces(List.of(surface), java.util.Map.of(), (u, v) -> white,
                (power, data, first) -> Ae2FaceLighting.State.UNRELATED);
        assertSame(surface, unrelated.get(0));
    }

    @Test
    void classifiesAe2EmissiveMasksAndOpaqueBaseDecalOverlays() {
        // Pre-colored AE2 emissives
        assertEquals(AtlasMaterials.EmissionMask.INDICATOR,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("appliedenergistics2", "BlockControllerLights"), false));
        assertEquals(AtlasMaterials.EmissionMask.AE2_SURFACE,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("appliedenergistics2", "BlockMolecularAssemblerLights"), false));
        assertEquals(AtlasMaterials.EmissionMask.AE2_SURFACE,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("appliedenergistics2", "BlockSpatialPylon_red"), false));
        assertEquals(AtlasMaterials.EmissionMask.AE2_SURFACE,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("appliedenergistics2", "BlockEnergyCell7"), false));
        assertEquals(AtlasMaterials.EmissionMask.NONE,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("appliedenergistics2", "BlockEnergyCell0"), false));
        // Smart cable channel masks: 01..04 and 11..14 emit white lit bars, 00 and 10 stay off
        assertEquals(AtlasMaterials.EmissionMask.AE2_CABLE,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("appliedenergistics2", "MECableSmart02"), false));
        assertEquals(AtlasMaterials.EmissionMask.AE2_CABLE,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("appliedenergistics2", "MECableSmart14"), false));
        assertEquals(AtlasMaterials.EmissionMask.NONE,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("appliedenergistics2", "MECableSmart00"), false));
        assertEquals(AtlasMaterials.EmissionMask.NONE,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("appliedenergistics2", "MECableSmart10"), false));
        // Authored LabPBR emission always wins
        assertEquals(AtlasMaterials.EmissionMask.NONE,
                AtlasMaterials.emissionMask(new net.minecraft.util.ResourceLocation("appliedenergistics2", "BlockSpatialPylon_red"), true));
        assertEquals(24, AtlasMaterials.EmissionMask.AE2_CABLE.brightness(255, 255, 255, 255));
        assertEquals(0, AtlasMaterials.EmissionMask.AE2_CABLE.brightness(0, 0, 0, 255));
        assertEquals(0, AtlasMaterials.EmissionMask.AE2_CABLE.brightness(255, 255, 255, 0));
        // Vertex-tinted AE2 screens and status lights
        assertTrue(AtlasMaterials.ae2TintedEmissionLevel("appliedenergistics2", "PartMonitor_Bright") > 0);
        assertTrue(AtlasMaterials.ae2TintedEmissionLevel("appliedenergistics2", "PartTerminal_Bright") > 0);
        assertTrue(AtlasMaterials.ae2TintedEmissionLevel("appliedenergistics2", "PartMonitorSidesStatusLights") > 0);
        assertEquals(0, AtlasMaterials.ae2TintedEmissionLevel("appliedenergistics2", "MESmart_Red"));
        // Opaque-base AE2 overlays (including animated controller lights) classify as DECAL overlays
        var pixels = ByteBuffer.allocate(4 * 4);
        pixels.putInt(0, 0x00000000).putInt(4, 0xffffffff);
        assertEquals(AtlasMaterials.DecalKind.OVERLAY,
                AtlasMaterials.classifyDecalSprite("appliedenergistics2", "BlockControllerLights", true, pixels, 2, 0, 0, 2, 1));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY,
                AtlasMaterials.classifyDecalSprite("appliedenergistics2", "BlockControllerLights_1_Blue", true, pixels, 2, 0, 0, 2, 1));
        assertEquals(AtlasMaterials.DecalKind.NONE,
                AtlasMaterials.classifyDecalSprite("appliedenergistics2", "BlockControllerPowered", false, pixels, 2, 0, 0, 2, 1));
        assertEquals(AtlasMaterials.DecalKind.NONE,
                AtlasMaterials.classifyDecalSprite("appliedenergistics2", "controller/BlockControllerColumnPowered_Blue", false, pixels, 2, 0, 0, 2, 1));
        assertTrue(AtlasMaterials.isMachineIndicator("appliedenergistics2", "BlockControllerLights_1_Blue"));
        assertTrue(AtlasMaterials.isMachineIndicator("appliedenergistics2", "BlockControllerColumnLights_2_Transparent"));
        assertEquals(AtlasMaterials.DecalKind.OVERLAY,
                AtlasMaterials.classifyDecalSprite("appliedenergistics2", "PartMonitorSidesStatusLights", false, pixels, 2, 0, 0, 2, 1));
    }

    @Test
    void separatesBothSmartCableChannelLayersAcrossSolidAndCutout() {
        var off = AtlasMaterials.ae2Face("appliedenergistics2", "MECableSmart00", false);
        var lit = AtlasMaterials.ae2Face("appliedenergistics2", "MECableSmart14", false);
        int quadBytes = 4 * HardcodedVertex.STRIDE;
        var solid = ByteBuffer.allocate(2 * quadBytes).order(ByteOrder.nativeOrder());
        var cutout = ByteBuffer.allocate(quadBytes).order(ByteOrder.nativeOrder());
        quadBounds(solid, 0, 1f, 2f, 0f, 1f, 1f, 1f, 0.1f);
        quadBounds(solid, 4, 1f, 2f, 0f, 1f, 1f, 1f, 0.2f);
        quadBounds(cutout, 0, 1f, 2f, 0f, 1f, 1f, 1f, 0.3f);
        var split = TerrainFaceLayers.splitDecorativeFaces(List.of(
                new TerrainSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.SOLID, solid.array(), true, null),
                new TerrainSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.CUTOUT, cutout.array(), true, null)),
                Map.of(), (u, v) -> u < 0.15f ? null : u < 0.25f ? off : lit,
                (power, data, first) -> Ae2FaceLighting.State.ON);
        var solidFaces = ByteBuffer.wrap(split.get(0).data()).order(ByteOrder.nativeOrder());
        var cutoutFaces = ByteBuffer.wrap(split.get(1).data()).order(ByteOrder.nativeOrder());
        assertEquals(1f, solidFaces.getFloat(8));
        assertEquals(1f + 1f / 2048f, solidFaces.getFloat(quadBytes + 8));
        assertEquals(1f + 2f / 2048f, cutoutFaces.getFloat(8));
    }

    @Test
    void separatesAe2ControllerAndDriveCoplanarOverlappingLayers() {
        var ctrlBase = AtlasMaterials.ae2Face("appliedenergistics2", "controller/BlockControllerPowered_Blue", false);
        var ctrlLight = AtlasMaterials.ae2Face("appliedenergistics2", "BlockControllerLights_1_Blue", false);
        var driveChassis = AtlasMaterials.ae2Face("appliedenergistics2", "BlockDriveFront", false);
        var driveSlot = AtlasMaterials.ae2Face("appliedenergistics2", "MEStorageCellTextures", false);
        var driveLed = AtlasMaterials.ae2Face("appliedenergistics2", "White", false);
        assertEquals(Ae2FaceLighting.Power.CONTROLLER_BASE, ctrlBase.power());
        assertEquals(Ae2FaceLighting.Power.CONTROLLER_OVERLAY, ctrlLight.power());
        assertEquals(Ae2FaceLighting.Power.DRIVE_CHASSIS, driveChassis.power());
        assertEquals(Ae2FaceLighting.Power.DRIVE_SLOT, driveSlot.power());
        assertEquals(Ae2FaceLighting.Power.DRIVE, driveLed.power());

        // Cross-layer controller: base in CUTOUT (u=0.1), light overlay in SOLID (u=0.2)
        var ctrlCutout = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        quadBounds(ctrlCutout, 0, 1f, 2f, 0f, 1f, 1f, 1f, 0.1f);
        var ctrlSolid = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        quadBounds(ctrlSolid, 0, 1f, 2f, 0f, 1f, 1f, 1f, 0.2f);
        TerrainFaceLayers.Ae2FaceLookup ctrlLookup = (u, v) -> u < 0.15f ? ctrlBase : ctrlLight;
        var ctrlSplit = TerrainFaceLayers.splitDecorativeFaces(List.of(
                new TerrainSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.CUTOUT, ctrlCutout.array(), true, null),
                new TerrainSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.SOLID, ctrlSolid.array(), true, null)),
                Map.of(), ctrlLookup, (power, data, first) -> Ae2FaceLighting.State.ON);
        var baseOut = ByteBuffer.wrap(ctrlSplit.get(0).data()).order(ByteOrder.nativeOrder());
        var lightOut = ByteBuffer.wrap(ctrlSplit.get(1).data()).order(ByteOrder.nativeOrder());
        assertEquals(1f, baseOut.getFloat(8), 1e-6f);
        assertEquals(1f + 1f / 2048f, lightOut.getFloat(8), 1e-6f);

        // 3-layer Drive: chassis (u=0.3) in CUTOUT, slot (u=0.4) & LED (u=0.5) + unrelated White (u=0.5, x=3) in SOLID
        var dCutout = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        quadBounds(dCutout, 0, 2f, 3f, 0f, 1f, 1f, 1f, 0.3f);
        var dSolid = ByteBuffer.allocate(3 * 4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        quadBounds(dSolid, 0, 2.125f, 2.4375f, 0.625f, 0.875f, 1f, 1f, 0.4f);
        quadBounds(dSolid, 4, 2.3125f, 2.375f, 0.6875f, 0.75f, 1f, 1f, 0.5f);
        quadBounds(dSolid, 8, 3.1f, 3.9f, 0.1f, 0.9f, 1f, 1f, 0.5f); // non-drive block at x=3
        TerrainFaceLayers.Ae2FaceLookup driveLookup = (u, v) -> u < 0.35f ? driveChassis : (u < 0.45f ? driveSlot : driveLed);
        TerrainFaceLayers.Ae2PowerLookup drivePower = (power, data, first) ->
                data.getFloat(first) >= 3f ? Ae2FaceLighting.State.UNRELATED : Ae2FaceLighting.State.ON;
        var driveSplit = TerrainFaceLayers.splitDecorativeFaces(List.of(
                new TerrainSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.CUTOUT, dCutout.array(), true, null),
                new TerrainSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.SOLID, dSolid.array(), true, null)),
                Map.of(), driveLookup, drivePower);
        var chassisOut = ByteBuffer.wrap(driveSplit.get(0).data()).order(ByteOrder.nativeOrder());
        assertEquals(1f, chassisOut.getFloat(8), 1e-6f);
        // Find slot, LED, and unrelated White across split SOLID surfaces
        float slotZ = -1f, ledZ = -1f, unrelatedZ = -1f;
        for (int s = 1; s < driveSplit.size(); s++) {
            var buf = ByteBuffer.wrap(driveSplit.get(s).data()).order(ByteOrder.nativeOrder());
            for (int off = 0; off < buf.limit(); off += 4 * HardcodedVertex.STRIDE) {
                float u = buf.getFloat(off + 24);
                float x = buf.getFloat(off);
                float z = buf.getFloat(off + 8);
                if (u < 0.45f) slotZ = z;
                else if (x < 3f) ledZ = z;
                else unrelatedZ = z;
            }
        }
        assertEquals(1f + 1f / 2048f, slotZ, 1e-6f);
        assertEquals(1f + 2f / 2048f, ledZ, 1e-6f);
        assertEquals(1f, unrelatedZ, 1e-6f);
    }

    @Test
    void supportsMyCtmLibAe2DriveAndChestVertexTintedLightsAndBlocksPrefixSidecars() {
        assertEquals("textures/blocks/ae2/white_s.png", AtlasMaterials.sidecarPath("blocks/ae2/white", "_s"));
        assertEquals("textures/blocks/ae2/drive/drive_front_n.png",
                AtlasMaterials.sidecarPath("blocks/ae2/drive/drive_front", "_n"));
        assertEquals("textures/items/tool_s.png", AtlasMaterials.sidecarPath("items/tool", "_s"));
        assertEquals("textures/blocks/stone_n.png", AtlasMaterials.sidecarPath("stone", "_n"));
        assertEquals("mcpatcher/ctm/glass/0_n.png", AtlasMaterials.sidecarPath("/mcpatcher/ctm/glass/0", "_n"));

        assertTrue(AtlasMaterials.isVertexTintedAe2Light("myctmlib", "blocks/ae2/white"));
        assertTrue(AtlasMaterials.isVertexTintedAe2Light("myctmlib", "blocks/ae2/chest/lights_on_bright"));
        assertEquals(AtlasMaterials.EmissionMask.AE2_SURFACE,
                AtlasMaterials.emissionMask(new ResourceLocation("myctmlib", "blocks/ae2/molecular_assembler_lights"), false));

        var myCtmLed = AtlasMaterials.ae2Face("myctmlib", "blocks/ae2/white", true);
        assertEquals(Ae2FaceLighting.Power.DRIVE, myCtmLed.power());
        assertEquals(6, myCtmLed.level());
        assertTrue(!myCtmLed.authored());

        var chestBright = AtlasMaterials.ae2Face("myctmlib", "blocks/ae2/chest/lights_on_bright", true);
        assertEquals(Ae2FaceLighting.Power.SPRITE, chestBright.power());
        assertEquals(6, chestBright.level());
        assertTrue(!chestBright.authored());

        int stride = HardcodedVertex.STRIDE;
        var vertices = ByteBuffer.allocate(8 * stride).order(ByteOrder.nativeOrder());
        quad(vertices, 0, 2, 3, 1);
        quad(vertices, 4, 3, 3, 1);
        for (int i = 0; i < 4; i++) {
            vertices.putInt(i * stride + 32, 0xff00ff00);
            vertices.putInt((4 + i) * stride + 32, 0xffffaa00);
        }
        var surface = new TerrainSurface(TerrainVertexFormat.COMPACT, TerrainScene.Layer.SOLID,
                vertices.array(), true, null);
        var split = TerrainFaceLayers.splitDecorativeFaces(List.of(surface), Map.of(),
                (u, v) -> myCtmLed,
                (power, data, first) -> data.getFloat(first) < 3f
                        ? Ae2FaceLighting.State.ON : Ae2FaceLighting.State.OFF);
        assertEquals(2, split.size());
        var lit = split.stream().filter(s -> s.emission() != null).findFirst().orElseThrow();
        var unlit = split.stream().filter(s -> s.emission() == null).findFirst().orElseThrow();
        assertEquals(4, lit.vertexCount());
        assertEquals(4, unlit.vertexCount());
        assertEquals(6, lit.emission().level());
        assertTrue(lit.emission().color().green() > lit.emission().color().red());
    }

    private static void quadBounds(ByteBuffer vertices, int first, float x0, float x1, float y0, float y1,
            float z, float normalZ, float u) {
        for (int i = 0; i < 4; i++) {
            int offset = (first + i) * HardcodedVertex.STRIDE;
            vertices.putFloat(offset, (i & 1) == 0 ? x0 : x1);
            vertices.putFloat(offset + 4, (i >> 1) == 0 ? y0 : y1);
            vertices.putFloat(offset + 8, z);
            vertices.putFloat(offset + 20, normalZ);
            vertices.putFloat(offset + 24, u);
            vertices.putInt(offset + 32, 0xffffffff);
        }
    }

    private static void quad(ByteBuffer vertices, int first, float x, float z, float normalZ) {
        for (int i = 0; i < 4; i++) {
            int offset = (first + i) * HardcodedVertex.STRIDE;
            vertices.putFloat(offset, x + (i & 1));
            vertices.putFloat(offset + 4, i >> 1);
            vertices.putFloat(offset + 8, z);
            vertices.putFloat(offset + 20, normalZ);
        }
    }
}
