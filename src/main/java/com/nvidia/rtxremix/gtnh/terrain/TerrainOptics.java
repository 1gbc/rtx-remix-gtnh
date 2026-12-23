package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.MaterialClass;
import com.nvidia.rtxremix.core.TranslucentMaterialProfile;
import com.nvidia.rtxremix.core.TranslucentSurface;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import com.nvidia.rtxremix.gtnh.terrain.TranslucentMaterialRegistry.GeometryKind;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.util.MathHelper;
import net.minecraft.world.IBlockAccess;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.BlockFluidClassic;
import net.minecraftforge.fluids.FluidRegistry;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Optical rules shared by capture and the atlas for the lifetime of a terrain build. */
public final class TerrainOptics {
    static final String IC2_REINFORCED_GLASS = "IC2:blockAlloyGlass";
    static final String BW_TIERED_GLASS = "bartworks:BW_TieredGlass";
    static final String BW_EXTRA_GLASS = "bartworks:BW_ExtraGlass";
    static final String GT_GLASS1 = "gregtech:gt.blockglass1";
    static final String GT_TINTED_GLASS = "gregtech:gt.blocktintedglass";
    static final String GG_ANTIMATTER_GLASS = "GoodGenerator:antimatterContainmentCasing";
    static final String BLOOD_STAINED_GLASS = "BloodArsenal:blood_stained_glass";
    static final String BOTANIA_MANA_GLASS = "Botania:manaGlass";
    static final String BOTANIA_ELF_GLASS = "Botania:elfGlass";
    static final String BOTANIA_BIFROST_GLASS = "Botania:bifrostPerm";
    static final String THAUMCRAFT_COSMETIC_OPAQUE = "Thaumcraft:blockCosmeticOpaque";
    static final String TECTECH_QUANTUM_GLASS = "tectech:tile.quantumGlass";
    static final String TECTECH_GODFORGE_GLASS = "tectech:tile.spatiallyTranscendentGravitationalLens";
    static final String ENDERIO_FUSED_QUARTZ = "EnderIO:blockFusedQuartz";
    static final String AE2_QUARTZ_GLASS = "appliedenergistics2:tile.BlockQuartzGlass";
    static final String AE2_QUARTZ_LAMP = "appliedenergistics2:tile.BlockQuartzLamp";
    static final String FUTURE_GLASS = "GalaxySpace:futureglasses";
    static final String ZTONES_GLASS = "Ztones:tile.glaxx";
    static final String TINKERS_STAINED_GLASS = "TConstruct:GlassBlock.StainedClear";
    static final String TINKERS_STAINED_GLASS_PANE = "TConstruct:GlassPaneClearStained";
    static final String GT_MACHINES = "gregtech:gt.blockmachines";

    record ModGlassBlocks(
            Block gtTintedGlass,
            Block ggAntimatterGlass,
            Block bloodStainedGlass,
            Block botaniaManaGlass,
            Block botaniaElfGlass,
            Block botaniaBifrostGlass,
            Block thaumcraftCosmeticOpaque,
            Block tectechQuantumGlass,
            Block tectechGodforgeGlass,
            Block enderioFusedQuartz,
            Block ae2QuartzGlass,
            Block ae2QuartzLamp) {
        static ModGlassBlocks lookup() {
            return new ModGlassBlocks(
                    findBlock(GT_TINTED_GLASS),
                    findBlock(GG_ANTIMATTER_GLASS),
                    findBlock(BLOOD_STAINED_GLASS),
                    findBlock(BOTANIA_MANA_GLASS),
                    findBlock(BOTANIA_ELF_GLASS),
                    findBlock(BOTANIA_BIFROST_GLASS),
                    findBlock(THAUMCRAFT_COSMETIC_OPAQUE),
                    findBlock(TECTECH_QUANTUM_GLASS),
                    findBlock(TECTECH_GODFORGE_GLASS),
                    findBlock(ENDERIO_FUSED_QUARTZ),
                    findBlock(AE2_QUARTZ_GLASS),
                    findBlock(AE2_QUARTZ_LAMP));
        }
    }

    // TerrainScene.releaseAtlas drops this generation, including CTM and pane edge UVs.
    final CeleritasTranslucentCapture.GlassSprites sprites = new CeleritasTranslucentCapture.GlassSprites();
    private final TranslucentMaterialRegistry registry;
    private final Block ic2GlassBlock;
    private final Block gtMachineBlock;
    private final Block bwTieredBlock;
    private final Block bwExtraBlock;
    private final Block gtGlass1Block;
    private final Block gtTintedGlassBlock;
    private final Block ggAntimatterGlassBlock;
    private final Block bloodStainedGlassBlock;
    private final Block botaniaManaGlassBlock;
    private final Block botaniaElfGlassBlock;
    private final Block botaniaBifrostGlassBlock;
    private final Block thaumcraftCosmeticOpaqueBlock;
    private final Block tectechQuantumGlassBlock;
    private final Block tectechGodforgeGlassBlock;
    private final Block enderioFusedQuartzBlock;
    private final Block ae2QuartzGlassBlock;
    private final Block ae2QuartzLampBlock;
    private final Block futureGlassBlock;
    private final Block ztonesGlassBlock;
    private final Block tinkersStainedGlassBlock;
    private final Block tinkersStainedPaneBlock;
    private final Map<Block, ChiselVariants> chiselGlass;
    private final Block oilBlock;
    private final Block waterBlock;
    private final Block flowingWaterBlock;
    private final TranslucentMaterialProfile oilProfile;
    private final boolean glass;
    private final boolean pane;
    private final boolean ic2ReinforcedGlass;
    private final boolean ice;
    private final boolean ggAntimatterGlass;
    private final boolean bloodStainedGlass;
    private final boolean botaniaManaGlass;
    private final boolean botaniaElfGlass;
    private final boolean botaniaBifrostGlass;
    private final boolean thaumcraftWardedGlass;
    private final boolean tectechQuantumGlass;
    private final boolean tectechGodforgeGlass;
    private final boolean ae2QuartzGlass;
    private final boolean ae2QuartzLamp;
    private final boolean[] water = new boolean[16];
    private final boolean[] flowingWater = new boolean[16];
    private final boolean[] stainedGlass = new boolean[16];
    private final boolean[] stainedPanes = new boolean[16];
    private final Layer[] bwTieredGlass = new Layer[16];
    private final Layer[] bwExtraGlass = new Layer[16];
    private final Layer[] gtGlass1 = new Layer[16];
    private final Layer[] gtTintedGlass = new Layer[16];
    private final Layer[] enderioFusedQuartz = new Layer[16];
    private final Layer[] futureGlass = new Layer[16];
    private final Layer[] ztonesGlass = new Layer[16];
    private final Layer[] tinkersStainedGlass = new Layer[16];
    private final Layer[] tinkersStainedPanes = new Layer[16];

    TerrainOptics(TranslucentMaterialRegistry registry) {
        this(registry, false);
    }

    TerrainOptics(TranslucentMaterialRegistry registry, boolean modFluids) {
        this(registry, findBlock(IC2_REINFORCED_GLASS), findBlock(BW_TIERED_GLASS), findBlock(BW_EXTRA_GLASS),
                findBlock(GT_GLASS1), modFluids ? findOilBlock() : null, Blocks.water, Blocks.flowing_water);
    }

    TerrainOptics(TranslucentMaterialRegistry registry, Block ic2GlassBlock, Block bwTieredBlock, Block bwExtraBlock) {
        this(registry, ic2GlassBlock, bwTieredBlock, bwExtraBlock, null, null, Blocks.water, Blocks.flowing_water);
    }

    TerrainOptics(TranslucentMaterialRegistry registry, Block ic2GlassBlock, Block bwTieredBlock, Block bwExtraBlock,
            Block oilBlock) {
        this(registry, ic2GlassBlock, bwTieredBlock, bwExtraBlock, null, oilBlock, Blocks.water, Blocks.flowing_water);
    }

    TerrainOptics(TranslucentMaterialRegistry registry, Block ic2GlassBlock, Block bwTieredBlock, Block bwExtraBlock,
            Block oilBlock, Block waterBlock, Block flowingWaterBlock) {
        this(registry, ic2GlassBlock, bwTieredBlock, bwExtraBlock, null, oilBlock, waterBlock, flowingWaterBlock);
    }

    TerrainOptics(TranslucentMaterialRegistry registry, Block ic2GlassBlock, Block bwTieredBlock, Block bwExtraBlock,
            Block gtGlass1Block, Block oilBlock, Block waterBlock, Block flowingWaterBlock) {
        this(registry, ic2GlassBlock, bwTieredBlock, bwExtraBlock, gtGlass1Block, ModGlassBlocks.lookup(),
                oilBlock, waterBlock, flowingWaterBlock);
    }

    TerrainOptics(TranslucentMaterialRegistry registry, Block ic2GlassBlock, Block bwTieredBlock, Block bwExtraBlock,
            Block gtGlass1Block, ModGlassBlocks modGlasses, Block oilBlock, Block waterBlock, Block flowingWaterBlock) {
        this.registry = registry;
        this.ic2GlassBlock = ic2GlassBlock;
        this.gtMachineBlock = findBlock(GT_MACHINES);
        this.bwTieredBlock = bwTieredBlock;
        this.bwExtraBlock = bwExtraBlock;
        this.gtGlass1Block = gtGlass1Block;
        this.gtTintedGlassBlock = modGlasses.gtTintedGlass();
        this.ggAntimatterGlassBlock = modGlasses.ggAntimatterGlass();
        this.bloodStainedGlassBlock = modGlasses.bloodStainedGlass();
        this.botaniaManaGlassBlock = modGlasses.botaniaManaGlass();
        this.botaniaElfGlassBlock = modGlasses.botaniaElfGlass();
        this.botaniaBifrostGlassBlock = modGlasses.botaniaBifrostGlass();
        this.thaumcraftCosmeticOpaqueBlock = modGlasses.thaumcraftCosmeticOpaque();
        this.tectechQuantumGlassBlock = modGlasses.tectechQuantumGlass();
        this.tectechGodforgeGlassBlock = modGlasses.tectechGodforgeGlass();
        this.enderioFusedQuartzBlock = modGlasses.enderioFusedQuartz();
        this.ae2QuartzGlassBlock = modGlasses.ae2QuartzGlass();
        this.ae2QuartzLampBlock = modGlasses.ae2QuartzLamp();
        this.futureGlassBlock = findBlock(FUTURE_GLASS);
        this.ztonesGlassBlock = findBlock(ZTONES_GLASS);
        this.tinkersStainedGlassBlock = findBlock(TINKERS_STAINED_GLASS);
        var tinkersPane = findBlock(TINKERS_STAINED_GLASS_PANE);
        tinkersStainedPaneBlock = TinkersGlassSprites.isPane(tinkersPane) ? tinkersPane : null;
        chiselGlass = loadChiselGlass();
        this.waterBlock = waterBlock;
        this.flowingWaterBlock = flowingWaterBlock;
        oilProfile = registry.resolveFluid("oil");
        this.oilBlock = oilProfile != null && oilProfile.materialClass() == MaterialClass.PHYSICAL_TRANSLUCENT
                ? oilBlock : null;
        glass = supports("minecraft:glass", 0, Layer.CLEAR_GLASS, GeometryKind.FULL_CUBE, 0);
        pane = supports("minecraft:glass_pane", 0, Layer.CLEAR_GLASS_PANE, GeometryKind.CONNECTED_PANE, 0);
        ic2ReinforcedGlass = supports(IC2_REINFORCED_GLASS, 0, Layer.IC2_REINFORCED_GLASS, GeometryKind.FULL_CUBE, 0);
        ice = supports("minecraft:ice", 0, Layer.ICE, GeometryKind.FULL_CUBE, 1);
        ggAntimatterGlass = supports(GG_ANTIMATTER_GLASS, 0, Layer.GG_ANTIMATTER_GLASS, GeometryKind.FULL_CUBE, 1);
        bloodStainedGlass = supports(BLOOD_STAINED_GLASS, 0, Layer.BLOOD_STAINED_GLASS, GeometryKind.FULL_CUBE, 1);
        botaniaManaGlass = supports(BOTANIA_MANA_GLASS, 0, Layer.BOTANIA_MANA_GLASS, GeometryKind.FULL_CUBE, 1);
        botaniaElfGlass = supports(BOTANIA_ELF_GLASS, 0, Layer.BOTANIA_ELF_GLASS, GeometryKind.FULL_CUBE, 1);
        botaniaBifrostGlass = supports(BOTANIA_BIFROST_GLASS, 0, Layer.BOTANIA_BIFROST_GLASS, GeometryKind.FULL_CUBE, 1);
        thaumcraftWardedGlass = supports(THAUMCRAFT_COSMETIC_OPAQUE, 2, Layer.THAUMCRAFT_WARDED_GLASS, GeometryKind.FULL_CUBE, 1);
        tectechQuantumGlass = supports(TECTECH_QUANTUM_GLASS, 0, Layer.TECTECH_QUANTUM_GLASS, GeometryKind.FULL_CUBE, 1);
        tectechGodforgeGlass = supports(TECTECH_GODFORGE_GLASS, 0, Layer.TECTECH_GODFORGE_GLASS, GeometryKind.FULL_CUBE, 1);
        boolean ae2GlassOk = supports(AE2_QUARTZ_GLASS, 0, Layer.AE2_QUARTZ_GLASS, GeometryKind.FULL_CUBE, 0);
        boolean ae2LampOk = supports(AE2_QUARTZ_LAMP, 0, Layer.AE2_QUARTZ_LAMP, GeometryKind.FULL_CUBE, 0);
        // BlockQuartzGlass and BlockQuartzLamp cull shared faces against each other, so enable only as a pair.
        ae2QuartzGlass = ae2GlassOk && ae2LampOk;
        ae2QuartzLamp = ae2GlassOk && ae2LampOk;
        for (int meta = 0; meta < stainedGlass.length; meta++) {
            stainedGlass[meta] = supports("minecraft:stained_glass", meta, Layer.STAINED_GLASS, GeometryKind.FULL_CUBE, 1);
            stainedPanes[meta] = supports("minecraft:stained_glass_pane", meta, Layer.STAINED_GLASS_PANE, GeometryKind.CONNECTED_PANE, 1);
            water[meta] = supports("minecraft:water", meta, Layer.WATER, GeometryKind.FLUID_SURFACE, 1);
            flowingWater[meta] = supports("minecraft:flowing_water", meta, Layer.WATER, GeometryKind.FLUID_SURFACE, 1);
            if (supports(FUTURE_GLASS, meta, Layer.FUTURE_GLASS, GeometryKind.FULL_CUBE, 1)) {
                futureGlass[meta] = Layer.FUTURE_GLASS;
            }
            if (supports(ZTONES_GLASS, meta, Layer.ZTONES_GLASS, GeometryKind.FULL_CUBE, 1)) {
                ztonesGlass[meta] = Layer.ZTONES_GLASS;
            }
            if (supports(TINKERS_STAINED_GLASS, meta, Layer.TINKERS_STAINED_GLASS, GeometryKind.FULL_CUBE, 1)) {
                tinkersStainedGlass[meta] = Layer.TINKERS_STAINED_GLASS;
            }
            if (supports(TINKERS_STAINED_GLASS_PANE, meta, Layer.TINKERS_STAINED_GLASS_PANE, GeometryKind.CONNECTED_PANE, 1)) {
                tinkersStainedPanes[meta] = Layer.TINKERS_STAINED_GLASS_PANE;
            }
            if (supports(BW_TIERED_GLASS, meta, Layer.BW_BOROSILICATE_GLASS, GeometryKind.FULL_CUBE, 1)) {
                bwTieredGlass[meta] = Layer.BW_BOROSILICATE_GLASS;
            } else if (supports(BW_TIERED_GLASS, meta, Layer.BW_HIGH_TIER_BOROSILICATE_GLASS, GeometryKind.FULL_CUBE, 1)) {
                bwTieredGlass[meta] = Layer.BW_HIGH_TIER_BOROSILICATE_GLASS;
            }
            if (supports(BW_EXTRA_GLASS, meta, Layer.BW_EXTRA_BOROSILICATE_GLASS, GeometryKind.FULL_CUBE, 1)) {
                bwExtraGlass[meta] = Layer.BW_EXTRA_BOROSILICATE_GLASS;
            } else if (supports(BW_EXTRA_GLASS, meta, Layer.BW_TRANSPARENT_BOROSILICATE_GLASS, GeometryKind.FULL_CUBE, 1)) {
                bwExtraGlass[meta] = Layer.BW_TRANSPARENT_BOROSILICATE_GLASS;
            }
            if (supports(GT_TINTED_GLASS, meta, Layer.GT_TINTED_INDUSTRIAL_GLASS, GeometryKind.FULL_CUBE, 1)) {
                gtTintedGlass[meta] = Layer.GT_TINTED_INDUSTRIAL_GLASS;
            } else if (supports(GT_TINTED_GLASS, meta, Layer.GT_TINTED_INDUSTRIAL_GLASS_BLACK, GeometryKind.FULL_CUBE, 1)) {
                gtTintedGlass[meta] = Layer.GT_TINTED_INDUSTRIAL_GLASS_BLACK;
            }
            if (meta < 6) {
                if (supports(ENDERIO_FUSED_QUARTZ, meta, Layer.ENDERIO_QUARTZ_GLASS, GeometryKind.FULL_CUBE, 0)) {
                    enderioFusedQuartz[meta] = Layer.ENDERIO_QUARTZ_GLASS;
                } else if (supports(ENDERIO_FUSED_QUARTZ, meta, Layer.ENDERIO_ENLIGHTENED_GLASS, GeometryKind.FULL_CUBE, 0)) {
                    enderioFusedQuartz[meta] = Layer.ENDERIO_ENLIGHTENED_GLASS;
                } else if (supports(ENDERIO_FUSED_QUARTZ, meta, Layer.ENDERIO_DARK_GLASS, GeometryKind.FULL_CUBE, 0)) {
                    enderioFusedQuartz[meta] = Layer.ENDERIO_DARK_GLASS;
                }
            }
        }
        initGtGlass1(0, Layer.GT_CHEMICAL_GLASS);
        initGtGlass1(1, Layer.GT_UV_GLASS);
        initGtGlass1(2, Layer.GT_INFINITY_GLASS);
        initGtGlass1(3, Layer.GT_QUARK_GLASS);
        initGtGlass1(4, Layer.GT_HAWKING_GLASS);
        initGtGlass1(5, Layer.GT_NANITE_SHIELDING_GLASS);
        // Meta 6 is Spinmatron_Chamber_Grate (CUTOUT) and stays null.
        initGtGlass1(7, Layer.GT_EXOFOUNDRY_GLASS);
        initGtGlass1(8, Layer.GT_NANOCHIP_GLASS);
        initGtGlass1(9, Layer.GT_BEC_GLASS);
        initGtGlass1(10, Layer.GT_REINFORCED_GLASS);
        requireCompleteCullFamily(bwTieredGlass, 11);
        requireCompleteCullFamily(bwExtraGlass, 6);
        requireCompleteCullFamily(enderioFusedQuartz, 6);
        requireCompleteCullFamily(futureGlass, 16);
        requireCompleteCullFamily(ztonesGlass, 16);
        requireCompleteCullFamily(tinkersStainedGlass, 16);
        requireCompleteCullFamily(tinkersStainedPanes, 16);
    }

    private void initGtGlass1(int meta, Layer layer) {
        if (supports(GT_GLASS1, meta, layer, GeometryKind.FULL_CUBE, 1)) {
            gtGlass1[meta] = layer;
        }
    }

    private Map<Block, ChiselVariants> loadChiselGlass() {
        var result = new HashMap<Block, ChiselVariants>();
        for (int family = 0; family < ChiselGlass.BLOCKS.size(); family++) {
            String id = ChiselGlass.BLOCKS.get(family);
            var block = findBlock(id);
            if (block == null || !block.getClass().getName().equals(ChiselGlass.BLOCK_CLASS)) continue;
            var variants = new Layer[16];
            for (int meta = 0; meta < variants.length; meta++) {
                var layer = ChiselGlass.layer(family, meta);
                if (supports(id, meta, layer, GeometryKind.FULL_CUBE, 1)) variants[meta] = layer;
            }
            result.put(block, new ChiselVariants(family, false, variants));
        }
        for (int family = 0; family < ChiselGlass.PANE_BLOCKS.size(); family++) {
            String id = ChiselGlass.PANE_BLOCKS.get(family);
            var block = findBlock(id);
            if (block == null || !block.getClass().getName().equals(ChiselGlass.PANE_CLASS)) continue;
            var variants = new Layer[16];
            for (int meta = 0; meta < variants.length; meta++) {
                if (!ChiselGlass.isValidPaneMeta(meta)) continue;
                if (supports(id, meta, Layer.CHISEL_STAINED_GLASS_PANE, GeometryKind.CONNECTED_PANE, 1)) {
                    variants[meta] = Layer.CHISEL_STAINED_GLASS_PANE;
                }
            }
            result.put(block, new ChiselVariants(family, true, variants));
        }
        return Map.copyOf(result);
    }

    private record ChiselVariants(int family, boolean pane, Layer[] layers) {}

    private static void requireCompleteCullFamily(Layer[] layers, int validVariants) {
        // BartWorks culls shared faces across variants of the same block. A host-only variant would leave
        // its RTX neighbors without a volume boundary, including neighbors in a different section.
        for (int meta = 0; meta < validVariants; meta++) {
            if (layers[meta] != null) continue;
            Arrays.fill(layers, null);
            return;
        }
    }

    private static Block findBlock(String name) {
        return Block.blockRegistry == null ? null : Block.getBlockFromName(name);
    }

    private static Block findOilBlock() {
        var fluid = FluidRegistry.getFluid("oil");
        if (fluid == null) return null;
        var block = fluid.getBlock();
        // Another mod can provide the globally registered "oil" fluid. Only the audited Forge renderer is supported.
        return block instanceof BlockFluidClassic && block.getClass().getName().equals("buildcraft.core.lib.block.BlockBuildCraftFluid")
                && FluidRegistry.renderIdFluid >= 0 && block.getRenderType() == FluidRegistry.renderIdFluid
                && block.getRenderBlockPass() == 1 && fluid.getDensity() > 0 ? block : null;
    }

    Block ic2GlassBlock() { return ic2GlassBlock; }
    Block gtMachineBlock() { return gtMachineBlock; }
    Block bwTieredBlock() { return bwTieredBlock; }
    Block bwExtraBlock() { return bwExtraBlock; }
    Block gtGlass1Block() { return gtGlass1Block; }
    Block gtTintedGlassBlock() { return gtTintedGlassBlock; }
    Block ggAntimatterGlassBlock() { return ggAntimatterGlassBlock; }
    Block bloodStainedGlassBlock() { return bloodStainedGlassBlock; }
    Block botaniaManaGlassBlock() { return botaniaManaGlassBlock; }
    Block botaniaElfGlassBlock() { return botaniaElfGlassBlock; }
    Block botaniaBifrostGlassBlock() { return botaniaBifrostGlassBlock; }
    Block thaumcraftCosmeticOpaqueBlock() { return thaumcraftCosmeticOpaqueBlock; }
    Block tectechQuantumGlassBlock() { return tectechQuantumGlassBlock; }
    Block tectechGodforgeGlassBlock() { return tectechGodforgeGlassBlock; }
    Block enderioFusedQuartzBlock() { return enderioFusedQuartzBlock; }
    Block ae2QuartzGlassBlock() { return ae2QuartzGlassBlock; }
    Block ae2QuartzLampBlock() { return ae2QuartzLampBlock; }
    Block futureGlassBlock() { return futureGlassBlock; }
    Block ztonesGlassBlock() { return ztonesGlassBlock; }
    Block tinkersStainedGlassBlock() { return tinkersStainedGlassBlock; }
    Block tinkersStainedPaneBlock() { return tinkersStainedPaneBlock; }
    boolean isChiselGlass(Block block) { return chiselGlass.containsKey(block); }
    int chiselGlassDye(Block block, int meta) {
        var variants = chiselGlass.get(block);
        return variants.pane() ? ChiselGlass.paneDye(variants.family(), meta) : ChiselGlass.dye(variants.family(), meta);
    }

    public boolean usesDiffuseLayer(Layer layer) {
        return layer != null && layer.profileId() != null && volumeProfile(layer).surface().diffuseLayer();
    }

    boolean supports(String block, int meta, Layer layer, GeometryKind geometry, int pass) {
        var match = registry.resolve(block, meta);
        if (match == null || !match.isEligibleForNativeCapture() || match.expectedRenderPass() != pass
                || match.geometryKind() != geometry) return false;
        String id = layer.profileId();
        return id.equals(match.profile().id()) || (geometry == GeometryKind.CONNECTED_PANE
                && registry.usesThinWallGlassPanes() && (id + ":thin").equals(match.profile().id()));
    }

    TranslucentMaterialProfile volumeProfile(Layer layer) {
        if (layer == Layer.BUILDCRAFT_OIL) return oilProfile;
        var profile = registry.profile(layer.profileId());
        if (profile.materialClass() == MaterialClass.PHYSICAL_TRANSLUCENT) return profile;
        // The captured topology has separate entry and exit surfaces, including the connected panes.
        var surface = profile.surface();
        var volume = new TranslucentSurface(surface.refractiveIndex(), surface.red(), surface.green(), surface.blue(),
                surface.measurementDistance(), 0f, surface.diffuseLayer());
        return new TranslucentMaterialProfile(profile.id(), MaterialClass.PHYSICAL_TRANSLUCENT, volume,
                profile.sampleAtlasTransmittance(), profile.sampleAtlasNormal(), profile.sampleAtlasEmission(),
                profile.requestedRoughness(), profile.filterMode(), profile.fallbackPolicy());
    }

    public boolean isVanillaWater(Block block) {
        return block != null && (block == waterBlock || block == flowingWaterBlock);
    }

    public boolean isWaterAtCamera(IBlockAccess world, double eyeX, double eyeY, double eyeZ) {
        return isWaterAtCamera(world::getBlock, world::getBlockMetadata, eyeX, eyeY, eyeZ);
    }

    boolean isWaterAtCamera(CeleritasTranslucentCapture.BlockAt blocks, CeleritasTranslucentCapture.MetaAt metas,
            double eyeX, double eyeY, double eyeZ) {
        int x = MathHelper.floor_double(eyeX), y = MathHelper.floor_double(eyeY), z = MathHelper.floor_double(eyeZ);
        var block = blocks.at(x, y, z);
        if (!isVanillaWater(block) || !waterEnabled(block, metas.at(x, y, z))) return false;
        if (isVanillaWater(blocks.at(x, y + 1, z))) return true;

        // Use the host liquid quad's corner heights and its (0, 0) to (1, 1) diagonal.
        double u = eyeX - x, v = eyeZ - z;
        float northwest = WaterOilContactFaces.vanillaCornerHeight(blocks, metas, x, y, z);
        float southeast = WaterOilContactFaces.vanillaCornerHeight(blocks, metas, x + 1, y, z + 1);
        double surface;
        if (u <= v) {
            float southwest = WaterOilContactFaces.vanillaCornerHeight(blocks, metas, x, y, z + 1);
            surface = northwest * (1.0 - v) + southwest * (v - u) + southeast * u;
        } else {
            float northeast = WaterOilContactFaces.vanillaCornerHeight(blocks, metas, x + 1, y, z);
            surface = northwest * (1.0 - u) + northeast * (u - v) + southeast * v;
        }
        return eyeY < y + surface - WaterOilContactFaces.FLUID_INSET;
    }

    public boolean waterEnabled(Block block, int meta) {
        if (block == null) return false;
        int m = meta & 15;
        return block == waterBlock ? water[m] : block == flowingWaterBlock && flowingWater[m];
    }

    Layer modFluidLayer(Block block) {
        return block != null && block == oilBlock ? Layer.BUILDCRAFT_OIL : null;
    }

    public Layer modFluidLayer(Block block, IBlockAccess access, int x, int y, int z) {
        return modFluidLayer(block, access, x, y, z, true);
    }

    public Layer modFluidLayer(Block block, IBlockAccess access, int x, int y, int z, boolean waterEnabled) {
        var layer = modFluidLayer(block);
        return layer != null && !touchesUnsupportedVanillaWater(access::getBlock, access::getBlockMetadata, waterEnabled, x, y, z)
                ? layer : null;
    }

    /**
     * Returns true if any adjacent vanilla water block is not eligible for native RTX water capture.
     * When all touching water blocks are RTX-enabled, {@link WaterOilContactFaces} closes the water side
     * so both water and BuildCraft oil form separated, watertight RTX dielectric volumes.
     */
    boolean touchesUnsupportedVanillaWater(CeleritasTranslucentCapture.BlockAt blocks,
            CeleritasTranslucentCapture.MetaAt metas, boolean waterEnabled, int x, int y, int z) {
        for (var direction : ForgeDirection.VALID_DIRECTIONS) {
            int nx = x + direction.offsetX, ny = y + direction.offsetY, nz = z + direction.offsetZ;
            var neighbor = blocks.at(nx, ny, nz);
            if (isVanillaWater(neighbor) && (!waterEnabled || !waterEnabled(neighbor, metas.at(nx, ny, nz)))) {
                return true;
            }
        }
        return false;
    }

    boolean touchesVanillaWater(CeleritasTranslucentCapture.BlockAt blocks, int x, int y, int z) {
        for (var direction : ForgeDirection.VALID_DIRECTIONS) {
            if (isVanillaWater(blocks.at(x + direction.offsetX, y + direction.offsetY, z + direction.offsetZ))) {
                return true;
            }
        }
        return false;
    }

    public Block oilBlock() { return oilBlock; }

    public Layer glassLayer(Block block, int meta) {
        if (block == null) return null;
        int m = meta & 15;
        if (block == Blocks.glass) return glass ? Layer.CLEAR_GLASS : Layer.HOST_CUTOUT;
        if (block == Blocks.glass_pane) return pane ? Layer.CLEAR_GLASS_PANE : Layer.HOST_CUTOUT;
        if (block == ic2GlassBlock) return ic2ReinforcedGlass ? Layer.IC2_REINFORCED_GLASS : Layer.HOST_CUTOUT;
        if (block == Blocks.ice) return ice ? Layer.ICE : null;
        if (block == Blocks.stained_glass) return stainedGlass[m] ? Layer.STAINED_GLASS : null;
        if (block == Blocks.stained_glass_pane) return stainedPanes[m] ? Layer.STAINED_GLASS_PANE : null;
        if (block == bwTieredBlock) return bwTieredGlass[m];
        if (block == bwExtraBlock) return bwExtraGlass[m];
        if (block == gtGlass1Block) return gtGlass1[m];
        if (block == gtTintedGlassBlock) return gtTintedGlass[m];
        if (block == ggAntimatterGlassBlock) return m == 0 && ggAntimatterGlass ? Layer.GG_ANTIMATTER_GLASS : null;
        if (block == bloodStainedGlassBlock) return bloodStainedGlass ? Layer.BLOOD_STAINED_GLASS : null;
        if (block == botaniaManaGlassBlock) return botaniaManaGlass ? Layer.BOTANIA_MANA_GLASS : null;
        if (block == botaniaElfGlassBlock) return botaniaElfGlass ? Layer.BOTANIA_ELF_GLASS : null;
        if (block == botaniaBifrostGlassBlock) return botaniaBifrostGlass ? Layer.BOTANIA_BIFROST_GLASS : null;
        if (block == thaumcraftCosmeticOpaqueBlock) {
            return m == 2 && thaumcraftWardedGlass ? Layer.THAUMCRAFT_WARDED_GLASS : null;
        }
        if (block == tectechQuantumGlassBlock) return tectechQuantumGlass ? Layer.TECTECH_QUANTUM_GLASS : null;
        if (block == tectechGodforgeGlassBlock) return tectechGodforgeGlass ? Layer.TECTECH_GODFORGE_GLASS : null;
        if (block == enderioFusedQuartzBlock) {
            if (m >= 6) return null;
            return enderioFusedQuartz[m] != null ? enderioFusedQuartz[m] : Layer.HOST_CUTOUT;
        }
        if (block == ae2QuartzGlassBlock) return ae2QuartzGlass ? Layer.AE2_QUARTZ_GLASS : Layer.HOST_CUTOUT;
        if (block == ae2QuartzLampBlock) return ae2QuartzLamp ? Layer.AE2_QUARTZ_LAMP : Layer.HOST_CUTOUT;
        if (block == futureGlassBlock) return futureGlass[m];
        if (block == ztonesGlassBlock) return ztonesGlass[m];
        if (block == tinkersStainedGlassBlock) return tinkersStainedGlass[m];
        if (block == tinkersStainedPaneBlock) return tinkersStainedPanes[m];
        var chisel = chiselGlass.get(block);
        return chisel == null ? null : chisel.layers()[m];
    }
}
