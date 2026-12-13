package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.MaterialClass;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TranslucentMaterialProfile;
import com.nvidia.rtxremix.core.TranslucentMediaBoundary;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentCapture.SpriteBounds;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.util.IIcon;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end ownership, media-boundary, resource-pack, and fallback tests calling the real
 * {@link TerrainOptics}, {@link CeleritasTranslucentCapture}, {@link ForgeGlassCapture}, and
 * {@link TerrainMediaSnapshot} code across Forge, Celeritas Compact, and Celeritas Vanilla-like.
 */
class IndustrialGlassOwnershipTest {
    private static final int FORGE_QUADS = 7;
    private static final SpriteBounds IC2_STOCK = new SpriteBounds(0.0625f, 0.0625f, 0.125f, 0.125f);
    private static final SpriteBounds IC2_PACK = new SpriteBounds(0.1875f, 0.0625f, 0.25f, 0.125f);
    private static final SpriteBounds UNKNOWN_UV = new SpriteBounds(0.875f, 0.875f, 0.9375f, 0.9375f);
    private static final SpriteBounds WATER_STILL = new SpriteBounds(0.0f, 0.75f, 0.0625f, 0.8125f);
    private static final SpriteBounds ICE_SPRITE = new SpriteBounds(0.0625f, 0.75f, 0.125f, 0.8125f);
    private static final SpriteBounds GT_META6_GRATE = new SpriteBounds(0.50f, 0.75f, 0.5625f, 0.8125f);
    private static final SpriteBounds GT_META10_REINFORCED = new SpriteBounds(0.5625f, 0.75f, 0.625f, 0.8125f);
    private static final SpriteBounds GT_META10_OVERLAY = new SpriteBounds(0.625f, 0.75f, 0.6875f, 0.8125f);

    private static final class StubIcon implements IIcon {
        private final float minU, minV, maxU, maxV;

        StubIcon(SpriteBounds bounds) {
            this.minU = bounds.minU();
            this.minV = bounds.minV();
            this.maxU = bounds.maxU();
            this.maxV = bounds.maxV();
        }

        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public float getMinU() { return minU; }
        @Override public float getMaxU() { return maxU; }
        @Override public float getInterpolatedU(double d) { return minU + (maxU - minU) * (float) (d / 16.0); }
        @Override public float getMinV() { return minV; }
        @Override public float getMaxV() { return maxV; }
        @Override public float getInterpolatedV(double d) { return minV + (maxV - minV) * (float) (d / 16.0); }
        @Override public String getIconName() { return "stub"; }
    }

    private static final class StubGlassBlock extends Block {
        private IIcon[] iconsByMeta;

        StubGlassBlock(SpriteBounds... sprites) {
            super(Material.glass);
            setSprites(sprites);
        }

        void setSprites(SpriteBounds... sprites) {
            iconsByMeta = new IIcon[sprites.length];
            for (int i = 0; i < sprites.length; i++) {
                iconsByMeta[i] = sprites[i] == null ? null : new StubIcon(sprites[i]);
            }
        }

        @Override
        public IIcon getIcon(int side, int meta) {
            if (iconsByMeta == null || iconsByMeta.length == 0) return null;
            return meta >= 0 && meta < iconsByMeta.length ? iconsByMeta[meta] : iconsByMeta[0];
        }
    }

    private static SpriteBounds bwTierSprite(int tier) {
        float u = (tier % 8) * 0.0625f;
        float v = 0.25f + (tier / 8) * 0.0625f;
        return new SpriteBounds(u, v, u + 0.0625f, v + 0.0625f);
    }

    private static SpriteBounds bwExtraSprite(int meta) {
        float u = (meta % 8) * 0.0625f;
        float v = 0.50f;
        return new SpriteBounds(u, v, u + 0.0625f, v + 0.0625f);
    }

    private static SpriteBounds[] bwTierSprites() {
        var sprites = new SpriteBounds[11];
        for (int i = 0; i < sprites.length; i++) sprites[i] = bwTierSprite(i);
        return sprites;
    }

    private static SpriteBounds[] bwExtraSprites() {
        var sprites = new SpriteBounds[6];
        for (int i = 0; i < sprites.length; i++) sprites[i] = bwExtraSprite(i);
        return sprites;
    }

    private static TerrainOptics defaultOptics(Block ic2, Block bwTiered, Block bwExtra) {
        return new TerrainOptics(TranslucentMaterialRegistry.defaults(), ic2, bwTiered, bwExtra);
    }

    @Test
    void ic2ReinforcedGlassPass0RoutesToClearGlassAndPreservesSingleDiffuseBorderContract() {
        var ic2 = new StubGlassBlock(IC2_STOCK);
        var bwTiered = new StubGlassBlock(bwTierSprites());
        var bwExtra = new StubGlassBlock(bwExtraSprites());
        var gtGlass1 = new StubGlassBlock(GT_META6_GRATE);
        var optics = defaultOptics(ic2, bwTiered, bwExtra);

        assertEquals(Layer.IC2_REINFORCED_GLASS, optics.glassLayer(ic2, 0));
        assertTrue(Layer.IC2_REINFORCED_GLASS.isClearGlass());
        assertFalse(Layer.IC2_REINFORCED_GLASS.isGlass());
        assertFalse(Layer.IC2_REINFORCED_GLASS.isTranslucent());
        assertTrue(optics.usesDiffuseLayer(Layer.IC2_REINFORCED_GLASS));

        // Native CLEAR_VOLUME uses diffuse overlay (frame submitted once) and zero atlas transmittance (clear center).
        var profile = optics.volumeProfile(Layer.IC2_REINFORCED_GLASS);
        assertEquals("gtnh:ic2_reinforced_glass", profile.id());
        assertEquals(MaterialClass.PHYSICAL_TRANSLUCENT, profile.materialClass());
        assertEquals(1.54f, profile.surface().refractiveIndex());
        assertEquals(0f, profile.surface().thinWallThickness());
        assertTrue(profile.surface().diffuseLayer());
        assertFalse(profile.sampleAtlasTransmittance());
        var info = profile.toMaterialInfo(42L, 777L, 0L, 0L, 0f);
        assertEquals(777L, info.albedoTexture);
        assertEquals(0L, info.translucentExt.transmittanceTexture);
        assertEquals(1, info.translucentExt.useDiffuseLayer);

        // GregTech meta 6 grate stays excluded; meta 10 reinforced glass is now natively wired when gtGlass1 is bound.
        assertNull(optics.glassLayer(gtGlass1, 6));
        assertNull(optics.glassLayer(gtGlass1, 10));
    }

    @Test
    void ic2ReinforcedGlassCapturesAcrossCeleritasCompactAndVanillaLikeAndFallsBackOnUnknownUvOrDisabled() throws IOException {
        var ic2 = new StubGlassBlock(IC2_STOCK);
        var stone = new StubGlassBlock(UNKNOWN_UV);
        var optics = defaultOptics(ic2, null, null);

        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            // Block (2,1,4): valid IC2 6-face cube; Block (4,1,4): ordinary cutout block.
            var raw = ByteBuffer.allocate(7 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            putFullCube(raw, format, 2, 1, 4, IC2_STOCK);
            putYQuad(raw, format, 4f, 5f, 2f, 4f, 5f, true, UNKNOWN_UV);
            raw.flip();

            var surfaces = CeleritasTranslucentCapture.captureOpaque(
                    new TerrainScene.RawSurface(format, Layer.CUTOUT, raw), optics, true,
                    (x, y, z) -> (x == 2 && y == 1 && z == 4) ? ic2 : (x == 4 && y == 1 && z == 4) ? stone : null,
                    null);

            assertEquals(List.of(Layer.IC2_REINFORCED_GLASS, Layer.CUTOUT),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList(), "format=" + format);
            assertEquals(6 * quadBytes, surfaces.get(0).vertices().remaining(), "IC2 cube captured once");
            assertEquals(quadBytes, surfaces.get(1).vertices().remaining(), "Ordinary block stays in CUTOUT");

            // Resource pack replacement: icon dynamically moves to IC2_PACK -> real capture follows new atlas bounds.
            ic2.setSprites(IC2_PACK);
            var packRaw = ByteBuffer.allocate(6 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            putFullCube(packRaw, format, 2, 1, 4, IC2_PACK);
            packRaw.flip();
            var packSurfaces = CeleritasTranslucentCapture.captureOpaque(
                    new TerrainScene.RawSurface(format, Layer.CUTOUT, packRaw), optics, true,
                    (x, y, z) -> (x == 2 && y == 1 && z == 4) ? ic2 : null, null);
            assertEquals(List.of(Layer.IC2_REINFORCED_GLASS),
                    packSurfaces.stream().map(TerrainScene.RawSurface::layer).toList(), "format=" + format);
            assertEquals(6 * quadBytes, packSurfaces.get(0).vertices().remaining());

            // Unknown UV on 1 of 6 faces -> whole IC2 block atomically routes to HOST_CUTOUT (zero partial capture).
            var mixedUv = ByteBuffer.allocate(6 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            putYQuad(mixedUv, format, 2f, 3f, 1f, 4f, 5f, false, IC2_PACK);
            putYQuad(mixedUv, format, 2f, 3f, 2f, 4f, 5f, true, IC2_PACK);
            putZQuad(mixedUv, format, 2f, 3f, 1f, 2f, 4f, false, IC2_PACK);
            putZQuad(mixedUv, format, 2f, 3f, 1f, 2f, 5f, true, IC2_PACK);
            putXQuad(mixedUv, format, 2f, 1f, 2f, 4f, 5f, false, IC2_PACK);
            putXQuad(mixedUv, format, 3f, 1f, 2f, 4f, 5f, true, UNKNOWN_UV);
            mixedUv.flip();
            var unknownSurfaces = CeleritasTranslucentCapture.captureOpaque(
                    new TerrainScene.RawSurface(format, Layer.CUTOUT, mixedUv), optics, true,
                    (x, y, z) -> (x == 2 && y == 1 && z == 4) ? ic2 : null, null);
            assertEquals(List.of(Layer.HOST_CUTOUT),
                    unknownSurfaces.stream().map(TerrainScene.RawSurface::layer).toList(), "format=" + format);
            assertEquals(6 * quadBytes, unknownSurfaces.get(0).vertices().remaining());

            // clearGlass=false (physicalGlass disabled or capture failed) -> HOST_CUTOUT preserves host drawing.
            var disabledClear = CeleritasTranslucentCapture.captureOpaque(
                    new TerrainScene.RawSurface(format, Layer.CUTOUT, packRaw), optics, false,
                    (x, y, z) -> (x == 2 && y == 1 && z == 4) ? ic2 : null, null);
            assertEquals(List.of(Layer.HOST_CUTOUT),
                    disabledClear.stream().map(TerrainScene.RawSurface::layer).toList(), "format=" + format);

            // Config opt-out (rule.IC2:blockAlloyGlass=host_raster) -> HOST_CUTOUT.
            var optedOutOptics = new TerrainOptics(
                    TranslucentMaterialConfig.parse(new StringReader("rule.IC2:blockAlloyGlass=host_raster\n")),
                    ic2, null, null);
            var optedOut = CeleritasTranslucentCapture.captureOpaque(
                    new TerrainScene.RawSurface(format, Layer.CUTOUT, packRaw), optedOutOptics, true,
                    (x, y, z) -> (x == 2 && y == 1 && z == 4) ? ic2 : null, null);
            assertEquals(List.of(Layer.HOST_CUTOUT),
                    optedOut.stream().map(TerrainScene.RawSurface::layer).toList(), "format=" + format);

            // Reset sprite for next format iteration.
            ic2.setSprites(IC2_STOCK);
        }
    }

    @Test
    void ic2ReinforcedGlassForgePass0CaptureValidatesResourcePackUnknownUvAndIncompleteCapture() throws IOException {
        var ic2 = new StubGlassBlock(IC2_STOCK);
        var optics = defaultOptics(ic2, null, null);

        // Standard capture restores albedo (strips Forge directional shading/AO for diffuse overlay border).
        int[] stockInts = forgeFullCubeInts(2, 1, 4, IC2_STOCK);
        var captured = ForgeGlassCapture.classifyPass0(optics, true, false, ic2, 0,
                stockInts, 0, stockInts.length, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.CAPTURED, captured.status());
        assertEquals(Layer.IC2_REINFORCED_GLASS, captured.layer());
        assertTrue(captured.restoreAlbedo());

        // Resource pack swap -> captures cleanly with new icon bounds.
        ic2.setSprites(IC2_PACK);
        int[] packInts = forgeFullCubeInts(2, 1, 4, IC2_PACK);
        var packCaptured = ForgeGlassCapture.classifyPass0(optics, true, false, ic2, 0,
                packInts, 0, packInts.length, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.CAPTURED, packCaptured.status());
        assertEquals(Layer.IC2_REINFORCED_GLASS, packCaptured.layer());
        assertTrue(packCaptured.restoreAlbedo());

        // Old/unknown UV against replaced sprite -> HOST_FALLBACK (HOST_CUTOUT).
        var unknownUv = ForgeGlassCapture.classifyPass0(optics, true, false, ic2, 0,
                stockInts, 0, stockInts.length, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.HOST_FALLBACK, unknownUv.status());
        assertEquals(Layer.HOST_CUTOUT, unknownUv.layer());

        // Mining crack texture override -> HOST_FALLBACK.
        var override = ForgeGlassCapture.classifyPass0(optics, true, true, ic2, 0,
                packInts, 0, packInts.length, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.HOST_FALLBACK, override.status());
        assertEquals(Layer.HOST_CUTOUT, override.layer());

        // Enclosed block (0 faces emitted) -> EMPTY, does not falsely degrade section coverage.
        var empty = ForgeGlassCapture.classifyPass0(optics, true, false, ic2, 0,
                packInts, 0, 0, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.EMPTY, empty.status());

        // Misaligned/incomplete capture or missing texture state -> INCOMPLETE_CAPTURE.
        var truncated = ForgeGlassCapture.classifyPass0(optics, true, false, ic2, 0,
                packInts, 0, 24, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.INCOMPLETE_CAPTURE, truncated.status());
        var noTexture = ForgeGlassCapture.classifyPass0(optics, true, false, ic2, 0,
                packInts, 0, packInts.length, FORGE_QUADS, false);
        assertEquals(ForgeGlassCapture.Status.INCOMPLETE_CAPTURE, noTexture.status());

        // enableIndustrialGlass=false -> HOST_FALLBACK.
        var disabledOptics = new TerrainOptics(
                TranslucentMaterialConfig.parse(new StringReader("enableIndustrialGlass=false\n")),
                ic2, null, null);
        var disabled = ForgeGlassCapture.classifyPass0(disabledOptics, true, false, ic2, 0,
                packInts, 0, packInts.length, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.HOST_FALLBACK, disabled.status());
        assertEquals(Layer.HOST_CUTOUT, disabled.layer());
    }

    @Test
    void bartWorksPass1CapturesAllValidTiersAndKeepsGtMeta6AndMeta10AsHostFallbackControls() throws IOException {
        var bwTiered = new StubGlassBlock(bwTierSprites());
        var bwExtra = new StubGlassBlock(bwExtraSprites());
        var gtGlass1 = new StubGlassBlock(
                GT_META10_REINFORCED, GT_META10_REINFORCED, GT_META10_REINFORCED, GT_META10_REINFORCED,
                GT_META10_REINFORCED, GT_META10_REINFORCED, GT_META6_GRATE, GT_META10_REINFORCED,
                GT_META10_REINFORCED, GT_META10_REINFORCED, GT_META10_REINFORCED);
        var water = new StubGlassBlock(WATER_STILL);
        var ice = new StubGlassBlock(ICE_SPRITE);
        var optics = defaultOptics(null, bwTiered, bwExtra);

        // Verify exact tier-to-layer & profile bindings across all BW metas.
        for (int meta = 0; meta <= 5; meta++) {
            assertEquals(Layer.BW_BOROSILICATE_GLASS, optics.glassLayer(bwTiered, meta));
            assertEquals(TranslucentMaterialRegistry.BARTWORKS_GLASS_IOR,
                    optics.volumeProfile(Layer.BW_BOROSILICATE_GLASS).surface().refractiveIndex());
            assertTrue(optics.usesDiffuseLayer(Layer.BW_BOROSILICATE_GLASS));
        }
        for (int meta = 6; meta <= 10; meta++) {
            assertEquals(Layer.BW_HIGH_TIER_BOROSILICATE_GLASS, optics.glassLayer(bwTiered, meta));
            assertEquals(TranslucentMaterialRegistry.BARTWORKS_GLASS_IOR,
                    optics.volumeProfile(Layer.BW_HIGH_TIER_BOROSILICATE_GLASS).surface().refractiveIndex());
            assertTrue(optics.volumeProfile(Layer.BW_HIGH_TIER_BOROSILICATE_GLASS).sampleAtlasEmission());
        }
        for (int meta = 11; meta <= 15; meta++) assertNull(optics.glassLayer(bwTiered, meta));

        assertEquals(Layer.BW_EXTRA_BOROSILICATE_GLASS, optics.glassLayer(bwExtra, 0));
        assertTrue(optics.usesDiffuseLayer(Layer.BW_EXTRA_BOROSILICATE_GLASS));
        for (int meta = 1; meta <= 5; meta++) {
            assertEquals(Layer.BW_TRANSPARENT_BOROSILICATE_GLASS, optics.glassLayer(bwExtra, meta));
            assertTrue(optics.usesDiffuseLayer(Layer.BW_TRANSPARENT_BOROSILICATE_GLASS));
            var info = optics.volumeProfile(Layer.BW_TRANSPARENT_BOROSILICATE_GLASS)
                    .toMaterialInfo(100L + meta, 777L, 0L, 888L, 100f);
            assertEquals(0L, info.translucentExt.transmittanceTexture);
            assertEquals(1, info.translucentExt.useDiffuseLayer);
        }
        for (int meta = 6; meta <= 15; meta++) assertNull(optics.glassLayer(bwExtra, meta));

        // Celeritas Compact & Vanilla-like mixed Pass 1 chunk:
        // x=1: BW_TieredGlass@0 (HV), x=2: BW_TieredGlass@6 (UHV), x=3: BW_ExtraGlass@0,
        // x=4: BW_ExtraGlass@2 (Transparent), x=5: Water, x=6: BW_TieredGlass@1 with unknown UV,
        // x=7: GT meta 6 grate (control), x=8: GT meta 10 + dynamic RenderOverlay (control).
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var raw = ByteBuffer.allocate(8 * 6 * quadBytes + quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            putFullCube(raw, format, 1, 1, 4, bwTierSprite(0));
            putFullCube(raw, format, 2, 1, 4, bwTierSprite(6));
            putFullCube(raw, format, 3, 1, 4, bwExtraSprite(0));
            putFullCube(raw, format, 4, 1, 4, bwExtraSprite(2));
            putFullCube(raw, format, 5, 1, 4, WATER_STILL);
            // x=6: 5 valid faces + 1 unknown UV face -> whole block must fall back to host.
            putYQuad(raw, format, 6f, 7f, 1f, 4f, 5f, false, bwTierSprite(1));
            putYQuad(raw, format, 6f, 7f, 2f, 4f, 5f, true, bwTierSprite(1));
            putZQuad(raw, format, 6f, 7f, 1f, 2f, 4f, false, bwTierSprite(1));
            putZQuad(raw, format, 6f, 7f, 1f, 2f, 5f, true, bwTierSprite(1));
            putXQuad(raw, format, 6f, 1f, 2f, 4f, 5f, false, bwTierSprite(1));
            putXQuad(raw, format, 7f, 1f, 2f, 4f, 5f, true, UNKNOWN_UV);
            // x=7: GT meta 6 grate; x=8: GT meta 10 + dynamic overlay quad.
            putFullCube(raw, format, 7, 1, 4, GT_META6_GRATE);
            putFullCube(raw, format, 8, 1, 4, GT_META10_REINFORCED);
            putZQuad(raw, format, 8f, 9f, 1f, 2f, 5f, true, GT_META10_OVERLAY);
            raw.flip();

            var surfaces = CeleritasTranslucentCapture.capture(
                    new CeleritasTranslucentCapture.Input(format, raw), true, true, true, optics,
                    WATER_STILL, null,
                    (x, y, z) -> (y != 1 || z != 4) ? null : switch (x) {
                        case 1, 2, 6 -> bwTiered;
                        case 3, 4 -> bwExtra;
                        case 5 -> water;
                        case 7, 8 -> gtGlass1;
                        default -> null;
                    },
                    (x, y, z) -> switch (x) {
                        case 1 -> 0;
                        case 2 -> 6;
                        case 3 -> 0;
                        case 4 -> 2;
                        case 6 -> 1;
                        case 7 -> 6;
                        case 8 -> 10;
                        default -> 0;
                    },
                    (x, y, z) -> (x == 5 && y == 1 && z == 4) ? Layer.WATER : null);

            assertEquals(List.of(Layer.WATER, Layer.BW_BOROSILICATE_GLASS, Layer.BW_HIGH_TIER_BOROSILICATE_GLASS,
                            Layer.BW_EXTRA_BOROSILICATE_GLASS, Layer.BW_TRANSPARENT_BOROSILICATE_GLASS,
                            Layer.TRANSLUCENT_FALLBACK),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList(), "format=" + format);
            assertEquals(6 * quadBytes, surfaceFor(surfaces, Layer.WATER).vertices().remaining());
            assertEquals(6 * quadBytes, surfaceFor(surfaces, Layer.BW_BOROSILICATE_GLASS).vertices().remaining());
            assertEquals(6 * quadBytes, surfaceFor(surfaces, Layer.BW_HIGH_TIER_BOROSILICATE_GLASS).vertices().remaining());
            assertEquals(6 * quadBytes, surfaceFor(surfaces, Layer.BW_EXTRA_BOROSILICATE_GLASS).vertices().remaining());
            assertEquals(6 * quadBytes, surfaceFor(surfaces, Layer.BW_TRANSPARENT_BOROSILICATE_GLASS).vertices().remaining());
            // Fallback must contain ALL quads of x=6 (6) + GT meta 6 (6) + GT meta 10 + overlay (7) = 19 quads.
            assertEquals(19 * quadBytes, surfaceFor(surfaces, Layer.TRANSLUCENT_FALLBACK).vertices().remaining());
            assertEquals(raw.remaining(), surfaces.stream().mapToInt(s -> s.vertices().remaining()).sum());
        }

        // Forge Pass 1 classification across BW tiers, resource pack swap, unknown UV, incomplete capture, and GT controls.
        int[] hvInts = forgeFullCubeInts(1, 1, 4, bwTierSprite(0));
        var forgeHv = ForgeGlassCapture.classifyPass1(optics, true, false, bwTiered, 0,
                hvInts, 0, hvInts.length, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.CAPTURED, forgeHv.status());
        assertEquals(Layer.BW_BOROSILICATE_GLASS, forgeHv.layer());
        assertTrue(forgeHv.restoreAlbedo());

        int[] transInts = forgeFullCubeInts(4, 1, 4, bwExtraSprite(2));
        var forgeTrans = ForgeGlassCapture.classifyPass1(optics, true, false, bwExtra, 2,
                transInts, 0, transInts.length, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.CAPTURED, forgeTrans.status());
        assertEquals(Layer.BW_TRANSPARENT_BOROSILICATE_GLASS, forgeTrans.layer());
        assertTrue(forgeTrans.restoreAlbedo());

        // Unknown UV on BW_TieredGlass@0 -> HOST_FALLBACK (kept in TRANSLUCENT_FALLBACK).
        var forgeUnknownUv = ForgeGlassCapture.classifyPass1(optics, true, false, bwTiered, 0,
                transInts, 0, transInts.length, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.HOST_FALLBACK, forgeUnknownUv.status());
        assertNull(forgeUnknownUv.layer());

        // Incomplete capture -> INCOMPLETE_CAPTURE.
        var forgeIncomplete = ForgeGlassCapture.classifyPass1(optics, true, false, bwTiered, 0,
                hvInts, 0, 16, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.INCOMPLETE_CAPTURE, forgeIncomplete.status());

        // GregTech meta 6 and meta 10 controls -> HOST_FALLBACK; meta 7 (Exo-Foundry Containment Glass) -> CAPTURED.
        int[] gt6Ints = forgeFullCubeInts(7, 1, 4, GT_META6_GRATE);
        int[] gt10Ints = forgeFullCubeInts(8, 1, 4, GT_META10_REINFORCED);
        assertEquals(ForgeGlassCapture.Status.HOST_FALLBACK, ForgeGlassCapture.classifyPass1(
                optics, true, false, gtGlass1, 6, gt6Ints, 0, gt6Ints.length, FORGE_QUADS, true).status());
        assertEquals(ForgeGlassCapture.Status.HOST_FALLBACK, ForgeGlassCapture.classifyPass1(
                optics, true, false, gtGlass1, 10, gt10Ints, 0, gt10Ints.length, FORGE_QUADS, true).status());

        var exoOptics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, bwTiered, bwExtra,
                gtGlass1, null, null, null);
        assertEquals(Layer.GT_EXOFOUNDRY_GLASS, exoOptics.glassLayer(gtGlass1, 7));
        assertTrue(exoOptics.usesDiffuseLayer(Layer.GT_EXOFOUNDRY_GLASS));
        assertNull(exoOptics.glassLayer(gtGlass1, 6));
        assertEquals(Layer.GT_REINFORCED_GLASS, exoOptics.glassLayer(gtGlass1, 10));
        int[] gt7Ints = forgeFullCubeInts(7, 2, 4, GT_META10_REINFORCED);
        var gt7Sprites = new SpriteBounds[16];
        gt7Sprites[6] = GT_META6_GRATE;
        gt7Sprites[7] = GT_META10_REINFORCED;
        gt7Sprites[10] = GT_META10_REINFORCED;
        gtGlass1.setSprites(gt7Sprites);
        var forgeExo = ForgeGlassCapture.classifyPass1(exoOptics, true, false, gtGlass1, 7,
                gt7Ints, 0, gt7Ints.length, FORGE_QUADS, true);
        assertEquals(ForgeGlassCapture.Status.CAPTURED, forgeExo.status());
        assertEquals(Layer.GT_EXOFOUNDRY_GLASS, forgeExo.layer());
        assertTrue(forgeExo.restoreAlbedo());
        assertEquals(202, TerrainMediaSnapshot.mediumFor(gtGlass1, 7, exoOptics, true));
        // Dynamic RenderOverlay quad on gt.blockglass1@10 still atomically falls back to host.
        int[] gt10OverlayInts = new int[gt10Ints.length + 32];
        System.arraycopy(gt10Ints, 0, gt10OverlayInts, 0, gt10Ints.length);
        var overlayBuf = ByteBuffer.allocate(4 * TerrainVertexFormat.FORGE.stride).order(ByteOrder.LITTLE_ENDIAN);
        putZQuad(overlayBuf, TerrainVertexFormat.FORGE, 8f, 9f, 1f, 2f, 5f, true, GT_META10_OVERLAY);
        overlayBuf.flip();
        overlayBuf.asIntBuffer().get(gt10OverlayInts, gt10Ints.length, 32);
        assertEquals(ForgeGlassCapture.Status.HOST_FALLBACK, ForgeGlassCapture.classifyPass1(
                exoOptics, true, false, gtGlass1, 10, gt10OverlayInts, 0, gt10OverlayInts.length, FORGE_QUADS, true).status());

        // Every tier in a family culls its shared face, so opting out one tier keeps that family in the host.
        var optOutHv = new TerrainOptics(
                TranslucentMaterialConfig.parse(new StringReader("rule.bartworks:BW_TieredGlass@0=host_raster\n")),
                null, bwTiered, bwExtra);
        assertNull(optOutHv.glassLayer(bwTiered, 0));
        assertNull(optOutHv.glassLayer(bwTiered, 1));
        assertEquals(TranslucentMediaBoundary.NO_MEDIUM, TerrainMediaSnapshot.mediumFor(bwTiered, 10, optOutHv, true));
        assertEquals(Layer.BW_EXTRA_BOROSILICATE_GLASS, optOutHv.glassLayer(bwExtra, 0));
        assertEquals(ForgeGlassCapture.Status.HOST_FALLBACK, ForgeGlassCapture.classifyPass1(
                optOutHv, true, false, bwTiered, 0, hvInts, 0, hvInts.length, FORGE_QUADS, true).status());

        // Resource pack replacement on BartWorks tier 0.
        var packedSprites = bwTierSprites();
        packedSprites[0] = IC2_PACK;
        bwTiered.setSprites(packedSprites);
        int[] packedHv = forgeFullCubeInts(1, 1, 4, IC2_PACK);
        assertEquals(ForgeGlassCapture.Status.CAPTURED, ForgeGlassCapture.classifyPass1(
                optics, true, false, bwTiered, 0, packedHv, 0, packedHv.length, FORGE_QUADS, true).status());
        assertNotNull(ice);
    }

    @Test
    void bartWorksMediaBoundariesStayWatertightAcrossAdjacentTiersAndSeparateAcrossChunksWaterIceAndExtraGlass() {
        var ic2 = new StubGlassBlock(IC2_STOCK);
        var bwTiered = new StubGlassBlock(bwTierSprites());
        var bwExtra = new StubGlassBlock(bwExtraSprites());
        var gtGlass1 = new StubGlassBlock(GT_META6_GRATE);
        var optics = defaultOptics(ic2, bwTiered, bwExtra);

        // 1. Different BW_TieredGlass tiers adjacent (meta 0 at x=-1, meta 6 at x=0 across chunk boundary x=0):
        // BWBlocksGlass culls their shared face and shares IOR 1.47, so perpendicular faces MUST stay flush (no crack!).
        TranslucentMediaBoundary.MediumAt adjacentTiers = (x, y, z) -> {
            if (y != 0 || z != 0) return TranslucentMediaBoundary.NO_MEDIUM;
            if (x == -1) return TerrainMediaSnapshot.mediumFor(bwTiered, 0, optics, true);
            if (x == 0) return TerrainMediaSnapshot.mediumFor(bwTiered, 6, optics, true);
            return TranslucentMediaBoundary.NO_MEDIUM;
        };
        var westTiers = TerrainMediaSnapshot.capture(section(-16), adjacentTiers);
        var eastTiers = TerrainMediaSnapshot.capture(section(0), adjacentTiers);

        for (var format : TerrainVertexFormat.values()) {
            // Top (+Y) faces of meta 0 (local x=15..16) and meta 6 (local x=0..1) meeting at world x=0.
            var westTop = transcodeSingleQuad(format, buf -> putYQuad(buf, format, 15f, 16f, 1f, 0f, 1f, true, bwTierSprite(0)));
            var eastTop = transcodeSingleQuad(format, buf -> putYQuad(buf, format, 0f, 1f, 1f, 0f, 1f, true, bwTierSprite(6)));
            westTiers.separate(westTop, 4);
            eastTiers.separate(eastTop, 4);
            assertEquals(16f, maxX(westTop, 4), 1e-5f, "Adjacent BW_TieredGlass tiers must not tear open a seam crack: " + format);
            assertEquals(0f, minX(eastTop, 4), 1e-5f, "Adjacent BW_TieredGlass tiers must stay watertight across chunks: " + format);
        }

        // 2. Cross-chunk dissimilar media interfaces at world x=0:
        //    (a) BW_TieredGlass@0 vs BW_ExtraGlass@0 (same profile id, different Block classes -> both emit opposing faces!)
        //    (b) BW_TieredGlass@8 vs Water
        //    (c) BW_ExtraGlass@2 vs Ice
        //    (d) IC2:blockAlloyGlass vs BW_TieredGlass@0
        int bwTier0 = TerrainMediaSnapshot.mediumFor(bwTiered, 0, optics, true);
        int bwTier8 = TerrainMediaSnapshot.mediumFor(bwTiered, 8, optics, true);
        int bwExtra0 = TerrainMediaSnapshot.mediumFor(bwExtra, 0, optics, true);
        int bwExtra2 = TerrainMediaSnapshot.mediumFor(bwExtra, 2, optics, true);
        int ic2Med = TerrainMediaSnapshot.mediumFor(ic2, 0, optics, true);
        int waterMed = TerrainMediaSnapshot.mediumId(Layer.WATER, 0);
        int iceMed = TerrainMediaSnapshot.mediumId(Layer.ICE, 0);
        int gt6Med = TerrainMediaSnapshot.mediumFor(gtGlass1, 6, optics, true);
        int gt10Med = TerrainMediaSnapshot.mediumFor(gtGlass1, 10, optics, true);

        assertEquals(bwTier0, bwTier8, "All BW_TieredGlass tiers share one watertight medium ID");
        assertEquals(bwExtra0, bwExtra2, "All BW_ExtraGlass variants share one watertight medium ID");
        assertNotEquals(bwTier0, bwExtra0, "BW_TieredGlass and BW_ExtraGlass do not cull each other and MUST separate");
        assertNotEquals(bwTier0, ic2Med);
        assertNotEquals(bwTier0, waterMed);
        assertNotEquals(bwExtra2, iceMed);
        assertEquals(TranslucentMediaBoundary.NO_MEDIUM, gt6Med);
        assertEquals(TranslucentMediaBoundary.NO_MEDIUM, gt10Med);

        int[][] dissimilarPairs = {
                {bwTier0, bwExtra0},
                {bwTier8, waterMed},
                {bwExtra2, iceMed},
                {ic2Med, bwTier0},
        };
        for (int[] pair : dissimilarPairs) {
            TranslucentMediaBoundary.MediumAt border = (x, y, z) ->
                    y == 0 && z == 0 ? (x == -1 ? pair[0] : x == 0 ? pair[1] : 0) : 0;
            var westSnap = TerrainMediaSnapshot.capture(section(-16), border);
            var eastSnap = TerrainMediaSnapshot.capture(section(0), border);
            for (var format : TerrainVertexFormat.values()) {
                var westFace = transcodeSingleQuad(format, buf -> putXQuad(buf, format, 16f, 0f, 1f, 0f, 1f, true, bwTierSprite(0)));
                var eastFace = transcodeSingleQuad(format, buf -> putXQuad(buf, format, 0f, 0f, 1f, 0f, 1f, false, bwExtraSprite(0)));
                westSnap.separate(westFace, 4);
                eastSnap.separate(eastFace, 4);
                assertEquals(16f - TranslucentMediaBoundary.MEDIA_GAP, westFace.getFloat(0), 1e-5f,
                        "West face must inset by MEDIA_GAP for " + format);
                assertEquals(TranslucentMediaBoundary.MEDIA_GAP, eastFace.getFloat(0), 1e-5f,
                        "East face must inset by MEDIA_GAP for " + format);
            }
        }

        // 3. Adjacent to GregTech meta 6 host fallback -> NO_MEDIUM -> BartWorks exterior face stays flush!
        TranslucentMediaBoundary.MediumAt nextToGtFallback = (x, y, z) ->
                y == 0 && z == 0 ? (x == -1 ? bwTier0 : x == 0 ? gt10Med : 0) : 0;
        var westFallbackSnap = TerrainMediaSnapshot.capture(section(-16), nextToGtFallback);
        for (var format : TerrainVertexFormat.values()) {
            var westFace = transcodeSingleQuad(format, buf -> putXQuad(buf, format, 16f, 0f, 1f, 0f, 1f, true, bwTierSprite(0)));
            westFallbackSnap.separate(westFace, 4);
            assertEquals(16f, westFace.getFloat(0), 1e-5f, "Exterior face bordering GT fallback must stay flush: " + format);
        }
    }

    @Test
    void capturesAllSixtyGlassChannelFamiliesWithMediaBoundariesAndGeometrySanitizers() throws IOException {
        var gtGlass1Sprites = new SpriteBounds[11];
        for (int i = 0; i < gtGlass1Sprites.length; i++) gtGlass1Sprites[i] = bwTierSprite(i);
        var gtTintedSprites = new SpriteBounds[16];
        for (int i = 0; i < 16; i++) gtTintedSprites[i] = new SpriteBounds(i * 0.0625f, 0.125f, (i + 1) * 0.0625f, 0.1875f);
        var eioSprites = new SpriteBounds[6];
        for (int i = 0; i < 6; i++) eioSprites[i] = new SpriteBounds(i * 0.0625f, 0.625f, (i + 1) * 0.0625f, 0.6875f);

        var gtGlass1 = new StubGlassBlock(gtGlass1Sprites);
        var gtTinted = new StubGlassBlock(gtTintedSprites);
        var ggAntimatter = new StubGlassBlock(bwExtraSprite(0));
        var bloodGlass = new StubGlassBlock(bwExtraSprite(1));
        var manaGlass = new StubGlassBlock(bwExtraSprite(2));
        var elfGlass = new StubGlassBlock(bwExtraSprite(3));
        var bifrostGlass = new StubGlassBlock(bwExtraSprite(4));
        var tcCosmetic = new StubGlassBlock(UNKNOWN_UV, UNKNOWN_UV, bwExtraSprite(5));
        var quantumGlass = new StubGlassBlock(IC2_STOCK);
        var godforgeGlass = new StubGlassBlock(IC2_PACK);
        var eioGlass = new StubGlassBlock(eioSprites);
        var ae2Glass = new StubGlassBlock(GT_META10_REINFORCED);
        var ae2Lamp = new StubGlassBlock(GT_META10_OVERLAY);

        var modBlocks = new TerrainOptics.ModGlassBlocks(
                gtTinted, ggAntimatter, bloodGlass, manaGlass, elfGlass, bifrostGlass,
                tcCosmetic, quantumGlass, godforgeGlass, eioGlass, ae2Glass, ae2Lamp);
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, null, null,
                gtGlass1, modBlocks, null, null, null);

        // Verify all 10 gt.blockglass1 glass metas + meta 6 exclusion
        assertEquals(Layer.GT_CHEMICAL_GLASS, optics.glassLayer(gtGlass1, 0));
        assertEquals(Layer.GT_UV_GLASS, optics.glassLayer(gtGlass1, 1));
        assertEquals(Layer.GT_INFINITY_GLASS, optics.glassLayer(gtGlass1, 2));
        assertEquals(Layer.GT_QUARK_GLASS, optics.glassLayer(gtGlass1, 3));
        assertEquals(Layer.GT_HAWKING_GLASS, optics.glassLayer(gtGlass1, 4));
        assertEquals(Layer.GT_NANITE_SHIELDING_GLASS, optics.glassLayer(gtGlass1, 5));
        assertNull(optics.glassLayer(gtGlass1, 6));
        assertEquals(Layer.GT_EXOFOUNDRY_GLASS, optics.glassLayer(gtGlass1, 7));
        assertEquals(Layer.GT_NANOCHIP_GLASS, optics.glassLayer(gtGlass1, 8));
        assertEquals(Layer.GT_BEC_GLASS, optics.glassLayer(gtGlass1, 9));
        assertEquals(Layer.GT_REINFORCED_GLASS, optics.glassLayer(gtGlass1, 10));

        // Verify all 16 gt.blocktintedglass metas (meta 3 Black smoked, rest dyed with distinct medium IDs)
        for (int dye = 0; dye < 16; dye++) {
            assertEquals(dye == 3 ? Layer.GT_TINTED_INDUSTRIAL_GLASS_BLACK : Layer.GT_TINTED_INDUSTRIAL_GLASS,
                    optics.glassLayer(gtTinted, dye));
            int med = TerrainMediaSnapshot.mediumFor(gtTinted, dye, optics, true);
            assertTrue(med >= 212 && med <= 239);
        }
        assertNotEquals(TerrainMediaSnapshot.mediumFor(gtTinted, 0, optics, true),
                TerrainMediaSnapshot.mediumFor(gtTinted, 5, optics, true));

        // Verify Thaumcraft metas 0/1 (Amber) stay excluded while meta 2 (Warded Glass) is captured
        assertNull(optics.glassLayer(tcCosmetic, 0));
        assertNull(optics.glassLayer(tcCosmetic, 1));
        assertEquals(Layer.THAUMCRAFT_WARDED_GLASS, optics.glassLayer(tcCosmetic, 2));

        // Verify EnderIO cull families: {0,2,4} share quartz medium 236, {1,3,5} share glass medium 237
        assertEquals(Layer.ENDERIO_QUARTZ_GLASS, optics.glassLayer(eioGlass, 0));
        assertEquals(Layer.ENDERIO_QUARTZ_GLASS, optics.glassLayer(eioGlass, 1));
        assertEquals(Layer.ENDERIO_ENLIGHTENED_GLASS, optics.glassLayer(eioGlass, 2));
        assertEquals(Layer.ENDERIO_ENLIGHTENED_GLASS, optics.glassLayer(eioGlass, 3));
        assertEquals(Layer.ENDERIO_DARK_GLASS, optics.glassLayer(eioGlass, 4));
        assertEquals(Layer.ENDERIO_DARK_GLASS, optics.glassLayer(eioGlass, 5));
        assertEquals(TerrainMediaSnapshot.mediumFor(eioGlass, 0, optics, true),
                TerrainMediaSnapshot.mediumFor(eioGlass, 4, optics, true));
        assertEquals(TerrainMediaSnapshot.mediumFor(eioGlass, 1, optics, true),
                TerrainMediaSnapshot.mediumFor(eioGlass, 5, optics, true));
        assertNotEquals(TerrainMediaSnapshot.mediumFor(eioGlass, 0, optics, true),
                TerrainMediaSnapshot.mediumFor(eioGlass, 1, optics, true));

        // Verify AE2 Quartz Glass & Vibrant Quartz Glass share one watertight medium ID (238) and couple opt-out
        assertEquals(Layer.AE2_QUARTZ_GLASS, optics.glassLayer(ae2Glass, 0));
        assertEquals(Layer.AE2_QUARTZ_LAMP, optics.glassLayer(ae2Lamp, 0));
        assertEquals(TerrainMediaSnapshot.mediumFor(ae2Glass, 0, optics, true),
                TerrainMediaSnapshot.mediumFor(ae2Lamp, 0, optics, true));
        var ae2HalfDisabled = new TerrainOptics(
                TranslucentMaterialConfig.parse(new StringReader("rule.appliedenergistics2:tile.BlockQuartzLamp=host_raster\n")),
                null, null, null, gtGlass1, modBlocks, null, null, null);
        assertEquals(Layer.HOST_CUTOUT, ae2HalfDisabled.glassLayer(ae2Glass, 0));
        assertEquals(Layer.HOST_CUTOUT, ae2HalfDisabled.glassLayer(ae2Lamp, 0));

        // Verify EnderIO Pass-0 Celeritas capture (meta 0 clear, meta 4 dark, meta 2 painted -> HOST_CUTOUT)
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var raw = ByteBuffer.allocate(3 * 6 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            putFullCube(raw, format, 1, 1, 1, eioSprites[0]);
            putFullCube(raw, format, 2, 1, 1, eioSprites[4]);
            // Painted EnderIO block at x=3 has an unknown painted frame quad -> whole block routes to HOST_CUTOUT.
            putYQuad(raw, format, 3f, 4f, 1f, 1f, 2f, false, eioSprites[2]);
            putYQuad(raw, format, 3f, 4f, 2f, 1f, 2f, true, eioSprites[2]);
            putZQuad(raw, format, 3f, 4f, 1f, 2f, 1f, false, eioSprites[2]);
            putZQuad(raw, format, 3f, 4f, 1f, 2f, 2f, true, eioSprites[2]);
            putXQuad(raw, format, 3f, 1f, 2f, 1f, 2f, false, eioSprites[2]);
            putXQuad(raw, format, 4f, 1f, 2f, 1f, 2f, true, UNKNOWN_UV);
            raw.flip();

            var surfaces = CeleritasTranslucentCapture.captureOpaque(
                    new TerrainScene.RawSurface(format, Layer.CUTOUT, raw), optics, true,
                    (x, y, z) -> (y == 1 && z == 1 && x >= 1 && x <= 3) ? eioGlass : null,
                    (x, y, z) -> x == 1 ? 0 : x == 2 ? 4 : x == 3 ? 2 : 0, null);
            assertEquals(List.of(Layer.ENDERIO_QUARTZ_GLASS, Layer.ENDERIO_DARK_GLASS, Layer.HOST_CUTOUT),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList(), "format=" + format);
            assertEquals(6 * quadBytes, surfaces.get(0).vertices().remaining());
            assertEquals(6 * quadBytes, surfaces.get(1).vertices().remaining());
            assertEquals(6 * quadBytes, surfaces.get(2).vertices().remaining());
        }

        // Verify TecTech RenderDoubleSidedGlass: 6 outer faces + 6 inset 0.001/0.999 reversed inner faces ->
        // captured cleanly and TerrainFaceLayers.retainOutwardCubeFaces strips all 6 inner faces!
        int qBytes = 4 * TerrainVertexFormat.VANILLA_LIKE.stride;
        var doubleSided = ByteBuffer.allocate(12 * qBytes).order(ByteOrder.LITTLE_ENDIAN);
        putFullCube(doubleSided, TerrainVertexFormat.VANILLA_LIKE, 4, 2, 3, IC2_STOCK);
        // 6 reversed inset inner faces at +0.001 / +0.999
        putYQuad(doubleSided, TerrainVertexFormat.VANILLA_LIKE, 4f, 5f, 2.001f, 3f, 4f, true, IC2_STOCK);
        putYQuad(doubleSided, TerrainVertexFormat.VANILLA_LIKE, 4f, 5f, 2.999f, 3f, 4f, false, IC2_STOCK);
        putZQuad(doubleSided, TerrainVertexFormat.VANILLA_LIKE, 4f, 5f, 2f, 3f, 3.001f, true, IC2_STOCK);
        putZQuad(doubleSided, TerrainVertexFormat.VANILLA_LIKE, 4f, 5f, 2f, 3f, 3.999f, false, IC2_STOCK);
        putXQuad(doubleSided, TerrainVertexFormat.VANILLA_LIKE, 4.001f, 2f, 3f, 3f, 4f, true, IC2_STOCK);
        putXQuad(doubleSided, TerrainVertexFormat.VANILLA_LIKE, 4.999f, 2f, 3f, 3f, 4f, false, IC2_STOCK);
        doubleSided.flip();

        var ttCaptured = CeleritasTranslucentCapture.capture(
                new CeleritasTranslucentCapture.Input(TerrainVertexFormat.VANILLA_LIKE, doubleSided),
                false, true, true, optics, null, null,
                (x, y, z) -> (x == 4 && y == 2 && z == 3) ? quantumGlass : null,
                (x, y, z) -> 0, (x, y, z) -> null);
        assertEquals(List.of(Layer.TECTECH_QUANTUM_GLASS), ttCaptured.stream().map(TerrainScene.RawSurface::layer).toList());
        assertEquals(12 * qBytes, ttCaptured.get(0).vertices().remaining());

        var remixBuf = ByteBuffer.allocate(48 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        TerrainVertexFormat.VANILLA_LIKE.transcode(ttCaptured.get(0).vertices(), remixBuf);
        int retained = TerrainFaceLayers.retainOutwardCubeFaces(remixBuf, 48);
        assertEquals(24, retained, "Must strip all 6 inset inner faces and keep exact 6 outer faces (24 verts)");

        // Verify AE2 flush face inset nudges integer exterior faces inward by MEDIA_GAP without double-insetting
        var ae2Cube = ByteBuffer.allocate(8 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        var ae2Raw = ByteBuffer.allocate(2 * qBytes).order(ByteOrder.LITTLE_ENDIAN);
        putXQuad(ae2Raw, TerrainVertexFormat.VANILLA_LIKE, 2f, 1f, 2f, 3f, 4f, false, GT_META10_REINFORCED);
        putXQuad(ae2Raw, TerrainVertexFormat.VANILLA_LIKE, 3f - TranslucentMediaBoundary.MEDIA_GAP, 1f, 2f, 3f, 4f, true, GT_META10_REINFORCED);
        ae2Raw.flip();
        TerrainVertexFormat.VANILLA_LIKE.transcode(ae2Raw, ae2Cube);
        TerrainFaceLayers.insetFlushCubeFaces(ae2Cube, 8, TranslucentMediaBoundary.MEDIA_GAP);
        assertEquals(2f + TranslucentMediaBoundary.MEDIA_GAP, ae2Cube.getFloat(0), 1e-6f);
        assertEquals(3f - TranslucentMediaBoundary.MEDIA_GAP, ae2Cube.getFloat(4 * HardcodedVertex.STRIDE), 1e-6f);
    }

    private static TerrainSection section(int x) {
        return new TerrainSection(x, 0, 0, new Object(), () -> false, true);
    }

    private static TerrainScene.RawSurface surfaceFor(List<TerrainScene.RawSurface> surfaces, Layer layer) {
        return surfaces.stream().filter(s -> s.layer() == layer).findFirst()
                .orElseThrow(() -> new AssertionError("Missing layer " + layer));
    }

    private static ByteBuffer transcodeSingleQuad(TerrainVertexFormat format, java.util.function.Consumer<ByteBuffer> emit) {
        var raw = ByteBuffer.allocate(4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        emit.accept(raw);
        raw.flip();
        var remix = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        format.transcode(raw, remix);
        return remix;
    }

    private static float minX(ByteBuffer remix, int count) {
        float min = Float.POSITIVE_INFINITY;
        for (int i = 0; i < count; i++) min = Math.min(min, remix.getFloat(i * HardcodedVertex.STRIDE));
        return min;
    }

    private static float maxX(ByteBuffer remix, int count) {
        float max = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < count; i++) max = Math.max(max, remix.getFloat(i * HardcodedVertex.STRIDE));
        return max;
    }

    private static int[] forgeFullCubeInts(int x, int y, int z, SpriteBounds sprite) {
        var buf = ByteBuffer.allocate(6 * 4 * TerrainVertexFormat.FORGE.stride).order(ByteOrder.LITTLE_ENDIAN);
        putFullCube(buf, TerrainVertexFormat.FORGE, x, y, z, sprite);
        buf.flip();
        int[] ints = new int[buf.remaining() / Integer.BYTES];
        buf.asIntBuffer().get(ints);
        return ints;
    }

    private static void putFullCube(ByteBuffer out, TerrainVertexFormat format, int x, int y, int z, SpriteBounds s) {
        putYQuad(out, format, x, x + 1f, y, z, z + 1f, false, s);
        putYQuad(out, format, x, x + 1f, y + 1f, z, z + 1f, true, s);
        putZQuad(out, format, x, x + 1f, y, y + 1f, z, false, s);
        putZQuad(out, format, x, x + 1f, y, y + 1f, z + 1f, true, s);
        putXQuad(out, format, x, y, y + 1f, z, z + 1f, false, s);
        putXQuad(out, format, x + 1f, y, y + 1f, z, z + 1f, true, s);
    }

    private static void putYQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y, float z0, float z1, boolean up, SpriteBounds s) {
        if (up) {
            putVertex(out, format, x0, y, z0, s.minU(), s.minV());
            putVertex(out, format, x0, y, z1, s.minU(), s.maxV());
            putVertex(out, format, x1, y, z1, s.maxU(), s.maxV());
            putVertex(out, format, x1, y, z0, s.maxU(), s.minV());
        } else {
            putVertex(out, format, x0, y, z0, s.minU(), s.minV());
            putVertex(out, format, x1, y, z0, s.maxU(), s.minV());
            putVertex(out, format, x1, y, z1, s.maxU(), s.maxV());
            putVertex(out, format, x0, y, z1, s.minU(), s.maxV());
        }
    }

    private static void putZQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y0, float y1, float z, boolean positiveZ, SpriteBounds s) {
        if (positiveZ) {
            putVertex(out, format, x0, y0, z, s.minU(), s.maxV());
            putVertex(out, format, x1, y0, z, s.maxU(), s.maxV());
            putVertex(out, format, x1, y1, z, s.maxU(), s.minV());
            putVertex(out, format, x0, y1, z, s.minU(), s.minV());
        } else {
            putVertex(out, format, x0, y0, z, s.minU(), s.maxV());
            putVertex(out, format, x0, y1, z, s.minU(), s.minV());
            putVertex(out, format, x1, y1, z, s.maxU(), s.minV());
            putVertex(out, format, x1, y0, z, s.maxU(), s.maxV());
        }
    }

    private static void putXQuad(ByteBuffer out, TerrainVertexFormat format,
            float x, float y0, float y1, float z0, float z1, boolean positiveX, SpriteBounds s) {
        if (positiveX) {
            putVertex(out, format, x, y0, z0, s.minU(), s.maxV());
            putVertex(out, format, x, y1, z0, s.minU(), s.minV());
            putVertex(out, format, x, y1, z1, s.maxU(), s.minV());
            putVertex(out, format, x, y0, z1, s.maxU(), s.maxV());
        } else {
            putVertex(out, format, x, y0, z0, s.minU(), s.maxV());
            putVertex(out, format, x, y0, z1, s.maxU(), s.maxV());
            putVertex(out, format, x, y1, z1, s.maxU(), s.minV());
            putVertex(out, format, x, y1, z0, s.minU(), s.minV());
        }
    }

    private static void putVertex(ByteBuffer out, TerrainVertexFormat format, float x, float y, float z, float u, float v) {
        switch (format) {
            case FORGE -> out.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v).putInt(-1).putInt(0).putInt(0);
            case VANILLA_LIKE -> out.putFloat(x).putFloat(y).putFloat(z).putInt(-1).putFloat(u).putFloat(v).putLong(0);
            case COMPACT -> {
                int px = Math.round((x + 8f) * 65536f);
                int py = Math.round((y + 8f) * 65536f);
                int pz = Math.round((z + 8f) * 65536f);
                out.putShort((short) (px >>> 5)).putShort((short) (py >>> 5)).putShort((short) (pz >>> 5));
                out.putShort((short) ((px & 31) | ((py & 31) << 5) | ((pz & 31) << 10)));
                out.putInt(-1);
                int tu = Math.round(u * 131072f);
                int tv = Math.round(v * 131072f);
                out.putShort((short) (tu >>> 2)).putShort((short) (tv >>> 2));
                out.putInt(((tu & 3) << 4) | ((tv & 3) << 6)).putInt(0);
            }
        }
    }
}
