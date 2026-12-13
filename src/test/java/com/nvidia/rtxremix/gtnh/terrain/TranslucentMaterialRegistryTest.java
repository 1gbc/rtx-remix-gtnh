package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.MaterialClass;
import com.nvidia.rtxremix.core.TranslucentFallbackPolicy;
import com.nvidia.rtxremix.core.TranslucentMaterialProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class TranslucentMaterialRegistryTest {

    @Test
    void givesAllGlaxxColorsSmoothTexturedTransmission() {
        var registry = TranslucentMaterialRegistry.defaults();
        for (int meta = 0; meta < 16; meta++) {
            var match = registry.resolve("Ztones:tile.glaxx", meta);
            assertNotNull(match);
            assertTrue(match.isEligibleForNativeCapture());
            assertEquals(1, match.expectedRenderPass());
            assertEquals(TranslucentMaterialRegistry.GeometryKind.FULL_CUBE, match.geometryKind());
            assertTrue(match.profile().sampleAtlasTransmittance());
            assertEquals(1.60f, match.profile().surface().measurementDistance());
            var material = match.profile().toMaterialInfo(1L, 2L, 3L, 0L, 0f);
            assertEquals(2L, material.albedoTexture);
            assertEquals(1, material.translucentExt.useDiffuseLayer);
        }
    }

    @Test
    void routesFrostedGlassThroughTheNativeVolumeAndBindsItsOriginalTexture() {
        var registry = TranslucentMaterialRegistry.defaults();
        for (String block : new String[]{TerrainOptics.FUTURE_GLASS, TerrainOptics.TINKERS_STAINED_GLASS}) {
            for (int dye = 0; dye < 16; dye++) {
                var match = registry.resolve(block, dye);
                assertNotNull(match);
                assertTrue(match.isEligibleForNativeCapture());
                assertEquals(1, match.expectedRenderPass());
                var material = match.profile().toMaterialInfo(90L, 123L, 456L, 0L, 0f);
                assertEquals(123L, material.albedoTexture);
                assertEquals(123L, material.translucentExt.transmittanceTexture);
                assertEquals(456L, material.normalTexture);
                assertEquals(1, material.translucentExt.useDiffuseLayer);
            }
        }
    }

    @Test
    void classifiesAllSixVanillaTranslucentMaterialFamilies() {
        var registry = TranslucentMaterialRegistry.defaults();

        // 1. Clear glass: pass 0, IOR 1.50, diffuse overlay without atlas transmittance
        var clearGlass = registry.resolve("minecraft:glass", 0);
        assertNotNull(clearGlass);
        assertTrue(clearGlass.isEligibleForNativeCapture());
        assertEquals(0, clearGlass.expectedRenderPass());
        assertEquals(TranslucentMaterialRegistry.GeometryKind.FULL_CUBE, clearGlass.geometryKind());
        assertEquals(1.50f, clearGlass.profile().surface().refractiveIndex());
        assertTrue(clearGlass.profile().isClearDiffuseOverlay());
        assertEquals(TranslucentFallbackPolicy.CUTOUT, clearGlass.fallbackPolicy());

        // 2. Clear glass pane: pass 0, connected pane
        var clearPane = registry.resolve("minecraft:glass_pane", 0);
        assertNotNull(clearPane);
        assertTrue(clearPane.isEligibleForNativeCapture());
        assertEquals(0, clearPane.expectedRenderPass());
        assertEquals(TranslucentMaterialRegistry.GeometryKind.CONNECTED_PANE, clearPane.geometryKind());
        assertTrue(clearPane.profile().isClearDiffuseOverlay());

        // 3 & 4. All 16 stained glass blocks and stained glass panes
        for (int dye = 0; dye < 16; dye++) {
            var block = registry.resolve("minecraft:stained_glass", dye);
            var pane = registry.resolve("minecraft:stained_glass_pane", dye);
            assertNotNull(block);
            assertNotNull(pane);
            assertTrue(block.isEligibleForNativeCapture());
            assertTrue(pane.isEligibleForNativeCapture());
            assertEquals(1, block.expectedRenderPass());
            assertEquals(1, pane.expectedRenderPass());
            assertEquals(1.50f, block.profile().surface().refractiveIndex());
            assertEquals(1.40f, block.profile().surface().measurementDistance());
            assertEquals(0.35f, pane.profile().surface().measurementDistance());
            assertTrue(block.profile().sampleAtlasTransmittance());
            assertFalse(block.profile().surface().diffuseLayer());
            float[] linearDye = TranslucentMaterialRegistry.vanillaDyeTransmittance(dye);
            assertEquals(3, linearDye.length);
            for (float c : linearDye) assertTrue(c > 0f && c <= 1f);
        }

        // 5. Vanilla ice: IOR 1.31, pass 1
        var ice = registry.resolve("minecraft:ice", 0);
        assertNotNull(ice);
        assertTrue(ice.isEligibleForNativeCapture());
        assertEquals(1, ice.expectedRenderPass());
        assertEquals(1.31f, ice.profile().surface().refractiveIndex());
        assertTrue(ice.profile().sampleAtlasTransmittance());

        // 6. Vanilla water (still, flowing, and all 3 biome profiles aligned with WaterMaterial)
        var stillWater = registry.resolve("minecraft:water", 0);
        var flowingWater = registry.resolve("minecraft:flowing_water", 0);
        assertNotNull(stillWater);
        assertNotNull(flowingWater);
        assertEquals(TranslucentMaterialRegistry.GeometryKind.FLUID_SURFACE, stillWater.geometryKind());
        assertEquals(1.33f, stillWater.profile().surface().refractiveIndex());

        var normalWater = registry.waterProfile(TerrainScene.Layer.WATER);
        var coldWater = registry.waterProfile(TerrainScene.Layer.WATER_COLD);
        var swampWater = registry.waterProfile(TerrainScene.Layer.WATER_SWAMP);
        assertEquals(1f, normalWater.surface().measurementDistance());
        assertEquals(3.2f, coldWater.surface().measurementDistance());
        assertEquals(2.1f, swampWater.surface().measurementDistance());
        assertEquals(1, normalWater.filterMode());
        assertSame(normalWater, registry.resolveFluid("water"));
        var oil = registry.resolveFluid("oil");
        assertNotNull(oil);
        assertEquals("gtnh:buildcraft_oil", oil.id());
        assertEquals(TranslucentMaterialProfile.CRUDE_OIL_IOR, oil.surface().refractiveIndex());
        assertEquals(0.02f, oil.surface().red());
        assertEquals(0.016f, oil.surface().green());
        assertEquals(0.012f, oil.surface().blue());
        assertEquals(0.12f, oil.surface().measurementDistance());
        assertEquals(0f, oil.surface().thinWallThickness());
        assertFalse(oil.surface().diffuseLayer());
        assertFalse(oil.sampleAtlasTransmittance());
        assertFalse(oil.sampleAtlasNormal());
        assertEquals(1, oil.filterMode());
        // Oil absorbs orders of magnitude more strongly than water while keeping positive fp16-safe channels.
        assertTrue(oil.transmittanceOverDistance(0.25f)[0] < 0.001f);
        assertTrue(oil.transmittanceOverDistance(0.875f)[0] < 1e-6f);
        assertTrue(oil.transmittanceOverDistance(0.875f)[0] < normalWater.transmittanceOverDistance(0.875f)[0] * 1e-5f);
        assertNull(registry.resolveFluid("unmapped_fluid"));
    }

    @Test
    void classifiesVerifiedGtnh290IndustrialGlassAndExcludesGratesAndTesrTanks() {
        var registry = TranslucentMaterialRegistry.defaults();

        // gregtech:gt.blockglass1 metas 0..5, 7..10 are glass; meta 6 is Spinmatron_Chamber_Grate (CUTOUT)
        for (int meta = 0; meta <= 10; meta++) {
            var match = registry.resolve("gregtech:gt.blockglass1", meta);
            assertNotNull(match, "Expected rule for gt.blockglass1@" + meta);
            if (meta == 6) {
                assertEquals(MaterialClass.CUTOUT, match.materialClass());
                assertFalse(match.isEligibleForNativeCapture());
                assertEquals(TranslucentMaterialRegistry.GeometryKind.EXCLUDED_NON_TRANSLUCENT, match.geometryKind());
            } else {
                assertTrue(match.isEligibleForNativeCapture(), "Expected native translucent for gt.blockglass1@" + meta);
                assertEquals(1, match.expectedRenderPass());
            }
        }
        assertEquals("gtnh:gt_exofoundry_glass", registry.resolve("gregtech:gt.blockglass1", 7).profile().id());
        assertTrue(registry.resolve("gregtech:gt.blockglass1", 7).profile().surface().diffuseLayer());
        assertFalse(registry.resolve("gregtech:gt.blockglass1", 7).profile().sampleAtlasTransmittance());
        assertEquals("gtnh:gt_reinforced_glass", registry.resolve("gregtech:gt.blockglass1", 10).profile().id());

        // gregtech:gt.blocktintedglass 0..15 (meta 3 Black has RGB=0,0,0 PNG -> calibrated smoked diffuse overlay)
        for (int dye = 0; dye < 16; dye++) {
            var tinted = registry.resolve("gregtech:gt.blocktintedglass", dye);
            assertNotNull(tinted);
            assertTrue(tinted.isEligibleForNativeCapture());
            if (dye == 3) {
                assertEquals("gtnh:gt_tinted_industrial_glass_black", tinted.profile().id());
                assertTrue(tinted.profile().isClearDiffuseOverlay());
            } else {
                assertEquals("gtnh:gt_tinted_industrial_glass", tinted.profile().id());
                assertTrue(tinted.profile().sampleAtlasTransmittance());
            }
        }

        // bartworks:BW_TieredGlass 0..10 (HV..UXV borosilicate glass)
        for (int tier = 0; tier <= 10; tier++) {
            var bw = registry.resolve("bartworks:BW_TieredGlass", tier);
            assertNotNull(bw);
            assertTrue(bw.isEligibleForNativeCapture());
            assertEquals(1, bw.expectedRenderPass());
        }
        assertEquals(TranslucentMaterialRegistry.BARTWORKS_GLASS_IOR,
                registry.resolve("bartworks:BW_TieredGlass", 0).profile().surface().refractiveIndex());

        // bartworks:BW_ExtraGlass 0..5
        assertFalse(registry.resolve("bartworks:BW_ExtraGlass", 0).profile().isClearDiffuseOverlay());
        assertTrue(registry.resolve("bartworks:BW_ExtraGlass", 1).profile().isClearDiffuseOverlay());

        // IC2 reinforced glass is pass 0
        var ic2 = registry.resolve("IC2:blockAlloyGlass", 0);
        assertNotNull(ic2);
        assertTrue(ic2.isEligibleForNativeCapture());
        assertEquals(0, ic2.expectedRenderPass());

        // Remaining unverified CTM / ISBRH / TESR containers stay safely in HOST_RASTER fallback
        for (String fallbackId : new String[]{
                "Railcraft:glass",
                "chisel:glass",
                "ae2fc:certus_quartz_tank",
                "OpenBlocks:tank",
                "BuildCraft|Factory:tankBlock",
                "TConstruct:LavaTank"
        }) {
            var match = registry.resolve(fallbackId, 0);
            assertNotNull(match, "Expected catalog entry for " + fallbackId);
            assertFalse(match.isEligibleForNativeCapture(), "Expected host fallback for " + fallbackId);
            assertTrue(match.requiresHostFallback());
        }

        // IronChest crystal chest is meta 5; other metas (iron/gold/diamond chests) are not translucent
        var crystalChest = registry.resolve("IronChest:BlockIronChest", 5);
        assertNotNull(crystalChest);
        assertTrue(crystalChest.requiresHostFallback());
        assertNull(registry.resolve("IronChest:BlockIronChest", 0));
    }

    @Test
    void classifiesAllSixtyGtnhGlassTierChannelBlocks() {
        var registry = TranslucentMaterialRegistry.defaults();
        int eligibleCount = 0;

        // Tier 3 (HV): BW_TieredGlass@0, minecraft:glass@0, EnderIO:blockFusedQuartz@0..5 (8)
        assertTrue(registry.resolve("minecraft:glass", 0).isEligibleForNativeCapture());
        eligibleCount++;
        for (int meta = 0; meta < 6; meta++) {
            var eio = registry.resolve("EnderIO:blockFusedQuartz", meta);
            assertNotNull(eio, "EnderIO@" + meta);
            assertTrue(eio.isEligibleForNativeCapture());
            assertEquals(0, eio.expectedRenderPass());
            assertEquals(1.52f, eio.profile().surface().refractiveIndex());
            assertTrue(eio.profile().isClearDiffuseOverlay());
            eligibleCount++;
        }

        // BartWorks BW_TieredGlass@0..10 (11) & BW_ExtraGlass@0..5 (6)
        for (int meta = 0; meta <= 10; meta++) {
            assertTrue(registry.resolve("bartworks:BW_TieredGlass", meta).isEligibleForNativeCapture());
            eligibleCount++;
        }
        for (int meta = 0; meta <= 5; meta++) {
            assertTrue(registry.resolve("bartworks:BW_ExtraGlass", meta).isEligibleForNativeCapture());
            eligibleCount++;
        }

        // GregTech gt.blockglass1@0..5, 7..10 (10) + meta 6 grate excluded
        for (int meta = 0; meta <= 10; meta++) {
            var match = registry.resolve("gregtech:gt.blockglass1", meta);
            if (meta == 6) {
                assertFalse(match.isEligibleForNativeCapture());
            } else {
                assertTrue(match.isEligibleForNativeCapture(), "gt.blockglass1@" + meta);
                assertEquals(1, match.expectedRenderPass());
                eligibleCount++;
            }
        }
        // Nanochip glass (meta 8) has rgb=(0,0,0) interior -> must use diffuseLayer without atlas transmittance.
        assertTrue(registry.resolve("gregtech:gt.blockglass1", 8).profile().isClearDiffuseOverlay());

        // GregTech gt.blocktintedglass@0..15 (16)
        for (int meta = 0; meta < 16; meta++) {
            assertTrue(registry.resolve("gregtech:gt.blocktintedglass", meta).isEligibleForNativeCapture());
            eligibleCount++;
        }

        // AE2 Quartz Glass & Vibrant Quartz Glass (2, Pass 0)
        for (String ae2 : new String[]{"appliedenergistics2:tile.BlockQuartzGlass", "appliedenergistics2:tile.BlockQuartzLamp"}) {
            var match = registry.resolve(ae2, 0);
            assertNotNull(match);
            assertTrue(match.isEligibleForNativeCapture());
            assertEquals(0, match.expectedRenderPass());
            assertEquals(TranslucentMaterialProfile.QUARTZ_GLASS_IOR, match.profile().surface().refractiveIndex());
            assertTrue(match.profile().isClearDiffuseOverlay());
            eligibleCount++;
        }

        // GoodGenerator, BloodArsenal, Botania (3), Thaumcraft@2, TecTech (2) -> 8 Pass-1 glasses
        for (String pass1 : new String[]{
                "GoodGenerator:antimatterContainmentCasing",
                "BloodArsenal:blood_stained_glass",
                "Botania:manaGlass",
                "Botania:elfGlass",
                "Botania:bifrostPerm",
                "tectech:tile.quantumGlass",
                "tectech:tile.spatiallyTranscendentGravitationalLens"
        }) {
            var match = registry.resolve(pass1, 0);
            assertNotNull(match, pass1);
            assertTrue(match.isEligibleForNativeCapture(), pass1);
            assertEquals(1, match.expectedRenderPass(), pass1);
            eligibleCount++;
        }
        assertTrue(registry.resolve("GoodGenerator:antimatterContainmentCasing", 0).profile().isClearDiffuseOverlay());
        assertTrue(registry.resolve("Thaumcraft:blockCosmeticOpaque", 2).isEligibleForNativeCapture());
        assertEquals(1, registry.resolve("Thaumcraft:blockCosmeticOpaque", 2).expectedRenderPass());
        assertNull(registry.resolve("Thaumcraft:blockCosmeticOpaque", 0));
        assertNull(registry.resolve("Thaumcraft:blockCosmeticOpaque", 1));
        eligibleCount++;

        assertEquals(60, eligibleCount, "All 60 unique GlassTier blocks (NEI 0~61) must be natively mapped");
    }

    @Test
    void loadsUserConfigOverridesHandlesHexColorsThinWallAndInvalidEntries(@TempDir Path tempDir) throws IOException {
        Path configDir = tempDir.resolve("config");
        Files.createDirectories(configDir);
        Files.writeString(configDir.resolve("rtxremixgtnh-translucent.properties"), """
                respectResourcePack=true
                thinWallGlassPanes=true
                profile.vanilla:ice.ior=1.32
                profile.custom:emerald_glass.ior=1.58
                profile.custom:emerald_glass.transmittanceColor=#40E080
                profile.custom:emerald_glass.measurementDistance=0.50
                profile.custom:emerald_glass.sampleAtlasTransmittance=false
                profile.broken:nan.ior=NaN
                rule.botania:manaGlass=custom:emerald_glass cube pass1
                rule.bartworks:BW_TieredGlass@0=host_raster
                rule.bad:unknown=nonexistent:profile
                fluid.oil=custom:emerald_glass
                """);

        var registry = TranslucentMaterialConfig.load(tempDir);
        assertTrue(registry.respectsResourcePack());
        assertTrue(registry.usesThinWallGlassPanes());

        // Thin-wall toggle converts glass panes to THIN_TRANSLUCENT
        var pane = registry.resolve("minecraft:stained_glass_pane", 14);
        assertEquals(MaterialClass.THIN_TRANSLUCENT, pane.materialClass());
        assertEquals(0.125f, pane.profile().surface().thinWallThickness());

        // Profile override took effect
        assertEquals(1.32f, registry.resolve("minecraft:ice", 0).profile().surface().refractiveIndex());

        // Custom mod glass rule + sRGB hex conversion to linear
        var manaGlass = registry.resolve("botania:manaGlass", 0);
        assertNotNull(manaGlass);
        assertTrue(manaGlass.isEligibleForNativeCapture());
        assertEquals(1.58f, manaGlass.profile().surface().refractiveIndex());
        assertEquals(TranslucentMaterialProfile.srgbToLinear(0x40 / 255f), manaGlass.profile().surface().red(), 1e-4f);
        assertEquals(TranslucentMaterialProfile.srgbToLinear(0xE0 / 255f), manaGlass.profile().surface().green(), 1e-4f);

        // Specific metadata override disables HV borosilicate glass while leaving EV (meta 1) active
        assertFalse(registry.resolve("bartworks:BW_TieredGlass", 0).isEligibleForNativeCapture());
        assertTrue(registry.resolve("bartworks:BW_TieredGlass", 1).isEligibleForNativeCapture());

        // Invalid entries were ignored gracefully
        assertNull(registry.profile("broken:nan"));
        assertNull(registry.resolve("bad:unknown", 0));

        // Custom fluid mapping works
        assertNotNull(registry.resolveFluid("oil"));
        assertEquals("custom:emerald_glass", registry.resolveFluid("oil").id());
    }

    @Test
    void disablingIndustrialGlassPreservesVanillaAndRoutesIndustrialToHostFallback() throws IOException {
        var registry = TranslucentMaterialConfig.parse(new StringReader("enableIndustrialGlass=false\n"));
        assertFalse(registry.isIndustrialGlassEnabled());
        assertTrue(registry.resolve("minecraft:glass", 0).isEligibleForNativeCapture());
        assertTrue(registry.resolve("minecraft:stained_glass", 3).isEligibleForNativeCapture());
        assertFalse(registry.resolve("gregtech:gt.blockglass1", 0).isEligibleForNativeCapture());
        assertFalse(registry.resolve("bartworks:BW_TieredGlass", 2).isEligibleForNativeCapture());
    }

    @Test
    void enforcesVerifiedFirstBatchIndustrialOpticalAndPassContracts() throws IOException {
        var registry = TranslucentMaterialRegistry.defaults();

        // GT Reinforced Glass (meta 10): binary-alpha PNG with a0rgb=(0,0,0) -> must use diffuse overlay without atlas transmittance
        var gtReinforced = registry.resolve("gregtech:gt.blockglass1", 10);
        assertEquals(1, gtReinforced.expectedRenderPass());
        assertEquals(MaterialClass.PHYSICAL_TRANSLUCENT, gtReinforced.materialClass());
        assertTrue(gtReinforced.profile().isClearDiffuseOverlay());
        assertEquals(0L, gtReinforced.profile().toMaterialInfo(1L, 99L, 0L, 0L, 0f).translucentExt.transmittanceTexture);

        // GT pH-Resistant Glass (meta 0): semi-transparent interior (a0=0%, avgA=150) -> atlas transmittance volume
        var gtChemical = registry.resolve("gregtech:gt.blockglass1", 0);
        assertFalse(gtChemical.profile().isClearDiffuseOverlay());
        assertTrue(gtChemical.profile().sampleAtlasTransmittance());
        assertEquals(99L, gtChemical.profile().toMaterialInfo(2L, 99L, 0L, 0L, 0f).translucentExt.transmittanceTexture);

        assertTrue(TranslucentMaterialRegistry.BARTWORKS_GLASS_IOR < TranslucentMaterialProfile.GLASS_IOR);
        // BartWorks BW_TieredGlass culls across all metas (0..10), so every tier shares the same IOR.
        for (int tier = 0; tier <= 10; tier++) {
            var bw = registry.resolve("bartworks:BW_TieredGlass", tier);
            assertEquals(TranslucentMaterialRegistry.BARTWORKS_GLASS_IOR, bw.profile().surface().refractiveIndex(),
                    "Tier " + tier + " must share borosilicate IOR to avoid open-seam IOR mismatch");
            assertTrue(bw.profile().sampleAtlasTransmittance());
            assertTrue(bw.profile().surface().diffuseLayer());
            assertEquals(0f, bw.profile().surface().thinWallThickness());
        }

        // BartWorks BW_ExtraGlass transparent variants (meta 1..5, e.g. Universium a0rgb=0,0,0) must use diffuse overlay
        for (int meta = 0; meta <= 5; meta++) {
            var extra = registry.resolve("bartworks:BW_ExtraGlass", meta);
            assertTrue(extra.isEligibleForNativeCapture());
            assertEquals(meta != 0, extra.profile().isClearDiffuseOverlay());
            assertEquals(TranslucentMaterialRegistry.BARTWORKS_GLASS_IOR, extra.profile().surface().refractiveIndex());
        }

        // IC2 Reinforced Glass: Pass 0 standard cube, binary alpha -> diffuse overlay + CUTOUT fallback
        var ic2 = registry.resolve("IC2:blockAlloyGlass", 0);
        assertEquals(0, ic2.expectedRenderPass());
        assertEquals(TranslucentMaterialRegistry.GeometryKind.FULL_CUBE, ic2.geometryKind());
        assertEquals(TranslucentFallbackPolicy.CUTOUT, ic2.fallbackPolicy());
        assertTrue(ic2.profile().isClearDiffuseOverlay());

        // Per-block host_raster overrides cleanly disable ice, IC2, GT meta 10, or individual BartWorks tiers
        var disabled = TranslucentMaterialConfig.parse(new StringReader("""
                rule.minecraft:ice=host_raster
                rule.IC2:blockAlloyGlass=host_raster
                rule.gregtech:gt.blockglass1@10=host_raster
                """));
        assertTrue(disabled.resolve("minecraft:ice", 0).requiresHostFallback());
        assertTrue(disabled.resolve("IC2:blockAlloyGlass", 0).requiresHostFallback());
        assertTrue(disabled.resolve("gregtech:gt.blockglass1", 10).requiresHostFallback());
        assertTrue(disabled.resolve("gregtech:gt.blockglass1", 0).isEligibleForNativeCapture());
    }
}
