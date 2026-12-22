package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TranslucentMediaBoundary;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.nio.ByteBuffer;

/** The captured section and a one-block border, independent of later world edits and worker timing. */
final class TerrainMediaSnapshot {
    private static final int SIDE = 18;
    static final int BYTE_COUNT = SIDE * SIDE * SIDE;
    static final int GREEN_SCREEN_CONTACT = 41;
    private static final int FUTURE_GLASS_START = 42;
    private static final int TINKERS_GLASS_START = 58;
    private static final int TINKERS_PANE_START = 74;
    private static final int CHISEL_GLASS_START = 90;
    private static final int ZTONES_GLASS_START = 170;
    private static final int CHISEL_PANE_START = 186;
    private static final int GT_TINTED_GLASS_START = 212;
    private final TerrainSection section;
    private final byte[] media = new byte[BYTE_COUNT];

    private TerrainMediaSnapshot(TerrainSection section) { this.section = section; }

    static TerrainMediaSnapshot capture(World world, TerrainSection section, TerrainOptics optics, boolean waterEnabled) {
        var provider = world.getChunkProvider();
        var greenScreen = Block.getBlockFromName("ExtraUtilities:greenscreen");
        var chunks = new Chunk[9];
        int chunkX = section.x() >> 4, chunkZ = section.z() >> 4;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (provider.chunkExists(chunkX + dx, chunkZ + dz)) {
                    chunks[dx + 1 + (dz + 1) * 3] = provider.provideChunk(chunkX + dx, chunkZ + dz);
                }
            }
        }
        return capture(section, (x, y, z) -> {
            var chunk = chunks[((x >> 4) - chunkX + 1) + ((z >> 4) - chunkZ + 1) * 3];
            if (chunk == null || y < 0 || y >= 256) return TranslucentMediaBoundary.NO_MEDIUM;
            int localX = x & 15, localZ = z & 15;
            var block = chunk.getBlock(localX, y, localZ);
            if (greenScreen != null && block == greenScreen) return GREEN_SCREEN_CONTACT;
            return mediumFor(block, chunk.getBlockMetadata(localX, y, localZ), optics, waterEnabled);
        });
    }

    static int mediumFor(Block block, int meta, TerrainOptics optics, boolean waterEnabled) {
        if (block == null) return TranslucentMediaBoundary.NO_MEDIUM;
        if (optics.isVanillaWater(block)) {
            return waterEnabled && optics.waterEnabled(block, meta)
                    ? mediumId(Layer.WATER, 0) : TranslucentMediaBoundary.NO_MEDIUM;
        }
        var fluid = optics.modFluidLayer(block);
        if (fluid != null) return mediumId(fluid, meta);
        var glass = optics.glassLayer(block, meta);
        if (glass == null) return TranslucentMediaBoundary.NO_MEDIUM;
        return mediumId(glass, glass.isChiselGlass() ? optics.chiselGlassDye(block, meta) : meta);
    }

    static TerrainMediaSnapshot capture(TerrainSection section, TranslucentMediaBoundary.MediumAt mediumAt) {
        var snapshot = new TerrainMediaSnapshot(section);
        for (int z = -1; z <= 16; z++) {
            for (int y = -1; y <= 16; y++) {
                for (int x = -1; x <= 16; x++) {
                    int medium = mediumAt.mediumId(section.x() + x, section.y() + y, section.z() + z);
                    snapshot.media[index(x, y, z)] = (byte) medium;
                }
            }
        }
        return snapshot;
    }

    static int mediumId(Layer layer, int meta) {
        if (layer == null) return TranslucentMediaBoundary.NO_MEDIUM;
        return switch (layer) {
            case WATER, WATER_COLD, WATER_SWAMP -> 1;
            case ICE -> 2;
            case CLEAR_GLASS -> 3;
            case CLEAR_GLASS_PANE -> 4;
            case STAINED_GLASS -> 5 + (meta & 15);
            case STAINED_GLASS_PANE -> 21 + (meta & 15);
            case IC2_REINFORCED_GLASS -> 37;
            // BWBlocksGlass culls internal faces across all tiers (0..10) and shares borosilicate IOR 1.47,
            // so all BW_TieredGlass tiers share one watertight medium while separating from BW_ExtraGlass and other media.
            case BW_BOROSILICATE_GLASS, BW_HIGH_TIER_BOROSILICATE_GLASS -> 38;
            // BWBlocksGlass2 culls across metas 0..5 (shared IOR 1.47) but does not cull against BWBlocksGlass.
            case BW_EXTRA_BOROSILICATE_GLASS, BW_TRANSPARENT_BOROSILICATE_GLASS -> 39;
            case BUILDCRAFT_OIL -> 40;
            case FUTURE_GLASS -> FUTURE_GLASS_START + (meta & 15);
            case ZTONES_GLASS -> ZTONES_GLASS_START + (meta & 15);
            case TINKERS_STAINED_GLASS -> TINKERS_GLASS_START + (meta & 15);
            case TINKERS_STAINED_GLASS_PANE -> TINKERS_PANE_START + (meta & 15);
            case CHISEL_BUBBLE_GLASS, CHISEL_PANEL_GLASS, CHISEL_FANCY_GLASS, CHISEL_BORDERLESS_GLASS,
                    CHISEL_FORESTRY_GLASS -> CHISEL_GLASS_START + 16 * ChiselGlass.STYLES.indexOf(layer) + (meta & 15);
            case CHISEL_STAINED_GLASS_PANE -> CHISEL_PANE_START + (meta & 15);
            case GT_EXOFOUNDRY_GLASS -> 202;
            case GT_CHEMICAL_GLASS -> 203;
            case GT_UV_GLASS -> 204;
            case GT_INFINITY_GLASS -> 205;
            case GT_QUARK_GLASS -> 206;
            case GT_HAWKING_GLASS -> 207;
            case GT_NANITE_SHIELDING_GLASS -> 208;
            case GT_NANOCHIP_GLASS -> 209;
            case GT_BEC_GLASS -> 210;
            case GT_REINFORCED_GLASS -> 211;
            case GT_TINTED_INDUSTRIAL_GLASS -> GT_TINTED_GLASS_START + (meta & 15);
            case GT_TINTED_INDUSTRIAL_GLASS_BLACK -> 239;
            case GG_ANTIMATTER_GLASS -> 228;
            case BLOOD_STAINED_GLASS -> 229;
            case BOTANIA_MANA_GLASS -> 230;
            case BOTANIA_ELF_GLASS -> 231;
            case BOTANIA_BIFROST_GLASS -> 232;
            case THAUMCRAFT_WARDED_GLASS -> 233;
            case TECTECH_QUANTUM_GLASS -> 234;
            case TECTECH_GODFORGE_GLASS -> 235;
            // EnderIO BlockFusedQuartz culls across {0,2,4} (quartz) and across {1,3,5} (clear glass).
            case ENDERIO_QUARTZ_GLASS, ENDERIO_ENLIGHTENED_GLASS, ENDERIO_DARK_GLASS -> (meta & 1) == 0 ? 236 : 237;
            // AE2 BlockQuartzGlass and BlockQuartzLamp cull shared faces against each other.
            case AE2_QUARTZ_GLASS, AE2_QUARTZ_LAMP -> 238;
            default -> TranslucentMediaBoundary.NO_MEDIUM;
        };
    }

    private static int index(int x, int y, int z) { return x + 1 + SIDE * (y + 1 + SIDE * (z + 1)); }

    /** Matches Angelica's vertical pane join against the captured build, including its one-block halo. */
    boolean joinsStainedPanes(int x, int boundaryY, int z) {
        int wx = section.x() + x, wy = section.y() + boundaryY, wz = section.z() + z;
        int below = mediumAt(wx, wy - 1, wz, false);
        int dye = below - mediumId(Layer.STAINED_GLASS_PANE, 0);
        return dye >= 0 && dye < 16 && mediumAt(wx, wy, wz, false) == below;
    }

    int stainedGlassDye(ByteBuffer vertices, int first, Layer layer) {
        int x = TranslucentMediaBoundary.ownerCoordinate(vertices, first, 0);
        int y = TranslucentMediaBoundary.ownerCoordinate(vertices, first, 4);
        int z = TranslucentMediaBoundary.ownerCoordinate(vertices, first, 8);
        int dye = mediumAt(section.x() + x, section.y() + y, section.z() + z, false) - mediumId(layer, 0);
        return dye >= 0 && dye < 16 ? dye : -1;
    }

    private int mediumAt(int x, int y, int z, boolean separatesFromGreenScreen) {
        int dx = x - section.x(), dy = y - section.y(), dz = z - section.z();
        if (dx < -1 || dx > 16 || dy < -1 || dy > 16 || dz < -1 || dz > 16) return TranslucentMediaBoundary.NO_MEDIUM;
        int medium = Byte.toUnsignedInt(media[index(dx, dy, dz)]);
        return medium == GREEN_SCREEN_CONTACT && !separatesFromGreenScreen ? TranslucentMediaBoundary.NO_MEDIUM : medium;
    }

    void separate(ByteBuffer vertices, int count) {
        separate(vertices, count, TranslucentMediaBoundary.NO_MEDIUM);
    }

    void separate(ByteBuffer vertices, int count, int expectedMedium) {
        TranslucentMediaBoundary.separateMedia(vertices, count, section.x(), section.y(), section.z(),
                (x, y, z) -> sharedGlassMedium(mediumAt(x, y, z, false)), expectedMedium);
    }

    private static int sharedGlassMedium(int medium) {
        // These mod cubes cull their internal faces across dyes.
        if (medium >= FUTURE_GLASS_START && medium < TINKERS_GLASS_START) return FUTURE_GLASS_START;
        if (medium >= TINKERS_GLASS_START && medium < TINKERS_GLASS_START + 16) return TINKERS_GLASS_START;
        if (medium >= ZTONES_GLASS_START && medium < ZTONES_GLASS_START + 16) return ZTONES_GLASS_START;
        return medium;
    }

    void separateStainedGlass(ByteBuffer vertices, int count) {
        // The full-bright cube and the glass can both emit a face on the same plane.
        // Leave room for the transmitted ray's new origin before it reaches the emitter.
        TranslucentMediaBoundary.separateMedia(vertices, count, section.x(), section.y(), section.z(),
                (x, y, z) -> mediumAt(x, y, z, true));
    }
}
