package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.block.Block;
import net.minecraft.block.BlockGlowstone;
import net.minecraft.block.material.Material;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockLightsTest {
    @Test
    void usesTheLampColorInNativeRadianceAndKeepsItsIdentityAcrossColorChanges() {
        var red = new BlockLights.Source(12, 65, 13, 15, BlockLights.Emitter.MULTIPART, 2, false,
                null, BlockLightColor.fromRgb555(31 << 10), 1);
        var blue = new BlockLights.Source(12, 65, 13, 15, BlockLights.Emitter.MULTIPART, 2, false,
                null, BlockLightColor.fromRgb555(31), 1);
        var sameCellDifferentPart = new BlockLights.Source(12, 65, 13, 15, BlockLights.Emitter.MULTIPART, 4, false,
                null, blue.color(), 2);
        assertEquals(red.key(), blue.key());
        assertNotEquals(red, blue);
        assertNotEquals(blue.key(), sameCellDifferentPart.key());
        var nativeLight = BlockLights.describe(blue, 12, 13);
        assertEquals(0f, nativeLight.radiance.x);
        assertEquals(0f, nativeLight.radiance.y);
        assertEquals(375f, nativeLight.radiance.z);
        assertEquals(0.3f, nativeLight.sphereExt.position.z);
    }

    @Test
    void usesTheAttestedLampColorsAndDistinguishesOffFromAnUnavailableProvider() {
        var lamp = new ProgrammableLamp();
        assertTrue(ModLampColors.read(ModLampColors.Kind.COMPUTRONICS, lamp, 0).isEmpty());
        lamp.color = 31 << 5;
        var green = ModLampColors.read(ModLampColors.Kind.COMPUTRONICS, lamp, 0).get(0);
        assertEquals(new BlockLightColor(0f, 1f, 0f), green.color());
        assertEquals(15, green.level());
        lamp.invalidate();
        assertNull(ModLampColors.read(ModLampColors.Kind.COMPUTRONICS, lamp, 0));
        assertTrue(ModLampColors.projectRed(14).red() > ModLampColors.projectRed(14).blue());
        assertTrue(ModLampColors.projectRed(11).blue() > ModLampColors.projectRed(11).red());
        assertTrue(ModLampColors.projectRed(15).red() < ModLampColors.projectRed(0).red());
        var thaumicBlue = ModLampColors.read(ModLampColors.Kind.THAUMIC_HORIZONS, null, 4).get(0);
        assertTrue(thaumicBlue.color().blue() > thaumicBlue.color().red());
    }

    @Test
    void selectsOnlyTheRequestedDecorativeBlocksAndUsesTheLampLightLevel() {
        assertEquals(ModLampColors.Kind.GREEN_SCREEN, ModLampColors.decorativeKind("ExtraUtilities:greenscreen"));
        assertEquals(ModLampColors.Kind.COLORED_REDSTONE, ModLampColors.decorativeKind("extrautilities:color_redstoneLight"));
        assertEquals(ModLampColors.Kind.ANTI_BLOCK, ModLampColors.decorativeKind("chisel:antiBlock"));
        assertEquals(ModLampColors.Kind.OTHER, ModLampColors.decorativeKind("ExtraUtilities:color_wood"));

        var screen = ModLampColors.tintedBlock(5, 0xff0000);
        assertEquals(5, screen.level());
        assertEquals(BlockLightColor.fromSrgb(0xff0000), screen.color());
        var orangeLamp = ModLampColors.tintedBlock(15, 0xff7f00);
        assertEquals(15, orangeLamp.level());
        assertEquals(BlockLightColor.fromSrgb(0xff7f00), orangeLamp.color());
        assertNull(ModLampColors.tintedBlock(0, 0xff0000));
        assertNull(ModLampColors.tintedBlock(15, 0x000000));

        assertNull(ModLampColors.antiBlockPanel(0, BlockLightColor.NEUTRAL));
        for (int meta = 1; meta < 16; meta++) assertEquals(4, ModLampColors.antiBlockPanel(meta, null).level());
        var red = ModLampColors.antiBlockPanel(1, null).color();
        assertTrue(red.red() > red.green() && red.red() > red.blue());
        var replacement = BlockLightColor.fromSrgb(0x6677ff);
        assertEquals(replacement, ModLampColors.antiBlockPanel(1, replacement).color());
    }

    @Test
    void encodesDarkScreenColorsForMaterialEmissionWithoutChangingAnalyticColors() {
        var gray = ModLampColors.tintedBlock(7, 0x7f7f7f).color();
        assertEquals(0.212f, gray.red(), 0.001f);
        assertEquals(127f / 255, BlockLightColor.encodeSrgb(gray.red()), 0.00001f);
        var green = ModLampColors.tintedBlock(3, 0x009900).color();
        assertEquals(0.319f, green.green(), 0.001f);
        assertEquals(0.6f, BlockLightColor.encodeSrgb(green.green()), 0.00001f);
        assertEquals(0f, BlockLightColor.encodeSrgb(green.red()));
        assertNull(ModLampColors.tintedBlock(0, 0));
    }

    @Test
    void samplesTheBrightLampFaceWithoutTintingItWithTheDarkFrameOrTransparentPixels() {
        var pixels = ByteBuffer.allocate(4 * 5);
        pixels.putInt(0x292929ff).putInt(0x2060ffff).putInt(0x2560ffff).putInt(0xffff0000).putInt(0xff0000ff);
        var sample = BlockLightColor.sample(pixels, 5, 1, 0, 0, 4, 1);
        assertEquals(1f, sample.color().blue());
        assertTrue(sample.color().green() < 0.15f);
        assertTrue(sample.color().red() < sample.color().green());
        assertNull(BlockLightColor.sample(pixels, 5, 1, 3, 0, 1, 1));
        assertEquals(BlockLightColor.fromSrgb(0x11ff33), BlockLightColor.fromSrgb(0xffffff).tinted(0x11ff33));
    }

    public static final class ProgrammableLamp extends TileEntity {
        private int color;

        public int getLampColor() { return color; }
    }

    @Test
    void emitterIdentityIsIndependentOfLightLevelAndTorchOrientation() {
        var wallTorch = new BlockLights.Source(16, 65, 0, 14, BlockLights.Emitter.TORCH, 1, false);
        var floorTorch = new BlockLights.Source(16, 65, 0, 11, BlockLights.Emitter.TORCH, 5, false);
        var lava = new BlockLights.Source(16, 65, 0, 15, BlockLights.Emitter.LAVA, 0, false);
        assertEquals(wallTorch.key(), floorTorch.key());
        assertNotEquals(wallTorch.key(), lava.key());
    }

    @Test
    void usesOutwardRectanglesOnExposedGlowstoneFacesInTheBlockLightBudget() {
        var glowstone = new BlockGlowstone(Material.glass);
        var stone = new Block(Material.rock) {};
        var air = new Block(Material.air) {
            @Override public boolean isOpaqueCube() { return false; }
        };
        var neighbors = new EnumMap<ForgeDirection, Block>(ForgeDirection.class);
        var world = (IBlockAccess) Proxy.newProxyInstance(IBlockAccess.class.getClassLoader(),
                new Class<?>[]{IBlockAccess.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("getBlock")) throw new AssertionError(method);
                    for (var side : ForgeDirection.VALID_DIRECTIONS) {
                        if ((int) args[0] == 15 + side.offsetX && (int) args[1] == 64 + side.offsetY
                                && (int) args[2] == -16 + side.offsetZ) return neighbors.getOrDefault(side, air);
                    }
                    throw new AssertionError("Expected a neighboring block coordinate");
                });
        var sources = new ArrayList<BlockLights.Source>();
        var color = new BlockLightColor(1f, 0.6f, 0.25f);
        BlockLights.addGlowstoneFaces(sources, world, glowstone, 15, 64, -16, 15, color);
        assertEquals(6, sources.size());
        assertEquals(6, sources.stream().map(BlockLights.Source::key).distinct().count());
        double power = 0;
        for (var source : sources) {
            var info = BlockLights.describe(source, 0, -16);
            assertNull(info.sphereExt);
            assertNotNull(info.rectExt);
            power += info.radiance.x * info.rectExt.xSize * info.rectExt.ySize;
        }
        assertEquals(375 * 4 * Math.PI * 0.18 * 0.18, power, 0.001);

        neighbors.put(ForgeDirection.EAST, glowstone);
        neighbors.put(ForgeDirection.DOWN, stone);
        sources.clear();
        BlockLights.addGlowstoneFaces(sources, world, glowstone, 15, 64, -16, 15, color);
        assertEquals(4, sources.size());
        assertFalse(sources.stream().anyMatch(source -> source.orientation() == ForgeDirection.EAST.ordinal()
                || source.orientation() == ForgeDirection.DOWN.ordinal()));

        var top = sources.stream().filter(source -> source.orientation() == ForgeDirection.UP.ordinal()).findFirst().orElseThrow();
        var info = BlockLights.describe(top, 0, -16);
        assertEquals(65.008f, info.rectExt.position.y, 0.0001f);
        assertEquals(0.5f, info.rectExt.position.z);
        assertEquals(1f, info.rectExt.direction.y);
        assertEquals(info.radiance.x * 0.6f, info.radiance.y, 0.001f);

        var candidates = new ArrayList<BlockLights.Candidate>();
        candidates.add(new BlockLights.Candidate(top, 30 * 30));
        var selected = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(candidates, selected);
        assertTrue(selected.contains(top));
    }

    @Test
    void reservesNearbyLightsWithoutCrowdingOutTheDistantScene() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        for (int i = 0; i < 240; i++) candidates.add(light(i % 16, 64, i / 16, i));
        for (int column = 0; column < 80; column++) {
            for (int i = 0; i < 12; i++) candidates.add(light(96 + column * 32 + i, 64, 0, 900 + column * 100 + i));
        }
        var selected = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(candidates, selected);

        assertEquals(BlockLights.MAX_LIGHTS, selected.size());
        for (int i = 0; i < 192; i++) assertTrue(selected.contains(candidates.get(i).source()));
        for (int column = 0; column < 80; column++) {
            assertTrue(selected.contains(light(96 + column * 32, 64, 0, 0).source()));
            assertFalse(selected.contains(light(96 + column * 32 + 11, 64, 0, 0).source()));
        }
    }

    @Test
    void backfillsDenseCorridorLightsAndKeepsDistantLampFacesLit() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        var corridor = new ArrayList<BlockLights.Source>();
        // 300 dense corridor block-face lights in a single 32x32x32 cell must all stay lit when under MAX_LIGHTS.
        for (int i = 0; i < 300; i++) {
            var candidate = light(i % 16, 64 + (i / 16) % 4, i / 64, (i * 0.25) * (i * 0.25));
            candidates.add(candidate);
            corridor.add(candidate.source());
        }
        // Lamp panel faces (e.g. Chisel antiblocks / ProjectRed lamps) stay lit up to 64 blocks away,
        // while tiny machine indicators stay bounded to 20 blocks.
        var farLampFace = new BlockLights.Source(40, 65, 0, 15, BlockLights.Emitter.LAMP_FACE, 2, true,
                new BlockLights.Lamp(40.5, 65.5, 0.0, 0.875f, 0.875f,
                        new org.joml.Vector3f(1, 0, 0), new org.joml.Vector3f(0, 1, 0), new org.joml.Vector3f(0, 0, -1),
                        45f, 45f, 45f), null, 2);
        var farIndicator = new BlockLights.Lamp(30.5, 65.5, 0.0, 0.2f, 0.2f,
                new org.joml.Vector3f(1, 0, 0), new org.joml.Vector3f(0, 1, 0), new org.joml.Vector3f(0, 0, -1),
                10f, 10f, 10f).source();
        candidates.add(new BlockLights.Candidate(farLampFace, 40 * 40));
        candidates.add(new BlockLights.Candidate(farIndicator, 30 * 30));

        var selected = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(candidates, selected);

        for (int i = 0; i < corridor.size(); i++) {
            assertTrue(selected.contains(corridor.get(i)), "Corridor light " + i + " should be selected");
        }
        assertTrue(selected.contains(farLampFace));
        assertFalse(selected.contains(farIndicator));
    }

    @Test
    void clearsUnloadedLightsEvenWhenNoLocalLightsRemain() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        var distant = light(-96, 64, 0, 9_216);
        var selected = new HashSet<BlockLights.Source>();
        candidates.add(distant);
        BlockLights.chooseLights(candidates, selected);
        assertTrue(selected.contains(distant.source()));

        candidates.clear();
        BlockLights.chooseLights(candidates, selected);
        assertTrue(selected.isEmpty());
    }

    @Test
    void emitsFourRectangularSideFacesForStandingAndHangingLanterns() {
        var standing = new ArrayList<BlockLights.Source>();
        BlockLights.addLanternFaces(standing, 10, 64, 20, 0, 15, BlockLightColor.WARM);
        assertEquals(4, standing.size());
        for (var source : standing) {
            assertEquals(BlockLights.Emitter.DECORATIVE_FACE, source.type());
            var info = BlockLights.describe(source, 0, 0);
            assertEquals(null, info.sphereExt);
            assertEquals(64.0 + 3.5 / 16.0, source.lamp().y(), 1e-4);
            assertTrue(info.rectExt.xSize > 0.25f && info.rectExt.ySize > 0.25f);
        }

        var hanging = new ArrayList<BlockLights.Source>();
        BlockLights.addLanternFaces(hanging, 10, 64, 20, 1, 10, BlockLightColor.fromSrgb(0x6DEDF1));
        assertEquals(4, hanging.size());
        for (var source : hanging) {
            assertEquals(64.0 + 4.5 / 16.0, source.lamp().y(), 1e-4);
            assertTrue(source.lamp().blue() > source.lamp().red());
        }
    }

    @Test
    void skipsCameraRegatherWhenAllLightsFitBudgetAndHandlesNegativeCells() {
        var lights = new BlockLights(null);
        var torchA = new BlockLights.Source(-64, 64, -128, 14, BlockLights.Emitter.TORCH, 5, false);
        var torchB = new BlockLights.Source(12, 65, 34, 14, BlockLights.Emitter.TORCH, 5, false);

        assertTrue(lights.beginFrame(0, 64, 0, 0, 0));
        lights.gather(List.of(torchA, torchB));
        lights.draw();
        assertEquals(1, lights.reconcileCount());
        assertEquals(2, lights.activeCount());

        // Under budget with no ranged accents: moving the camera should not trigger re-gather or reconcile.
        assertFalse(lights.beginFrame(50, 64, 50, 0, 0),
                "moving camera when all lights fit budget and no ranged accents exist must stay cached");
        lights.draw();
        assertEquals(1, lights.reconcileCount());

        // Shifting scene origin invalidates placements even when the source set is unchanged.
        assertTrue(lights.beginFrame(50, 64, 50, 1024, 0));
        lights.gather(List.of(torchA, torchB));
        lights.draw();
        assertEquals(2, lights.reconcileCount());

        // Explicit invalidate with identical selection & same origin must skip redundant reconcile.
        lights.invalidate();
        assertTrue(lights.beginFrame(50, 64, 50, 1024, 0));
        lights.gather(List.of(torchA, torchB));
        lights.draw();
        assertEquals(2, lights.reconcileCount(), "identical light selection at same origin should skip reconcile");

        // Adding a ranged indicator restores 2-block camera responsiveness.
        var indicator = new BlockLights.Lamp(52.5, 64.5, 50.5, 0.2f, 0.2f,
                new org.joml.Vector3f(1, 0, 0), new org.joml.Vector3f(0, 1, 0), new org.joml.Vector3f(0, 0, -1),
                10f, 10f, 10f).source();
        lights.invalidate();
        assertTrue(lights.beginFrame(50, 64, 50, 1024, 0));
        lights.gather(List.of(torchA, torchB, indicator));
        lights.draw();
        assertEquals(3, lights.reconcileCount());
        assertEquals(1, lights.indicatorCount());
        assertFalse(lights.beginFrame(51, 64, 50, 1024, 0), "1-block move stays within 2-block indicator threshold");
        assertTrue(lights.beginFrame(52.1, 64, 50, 1024, 0), "2-block move triggers indicator re-selection");
    }

    @Test
    void microblockOnlySectionProvidesMutableLampsListForFaceEmitters() {
        var empty = BlockLights.sectionLighting(null, null, null);
        assertTrue(empty.lamps().isEmpty());
        assertTrue(empty.microblocks().isEmpty());

        var part = new MicroblockLights.Part(1, null, null, null,
                new ModLampColors.Fixture(BlockLightColor.NEUTRAL, 15, -1, 1), false);
        var lighting = BlockLights.sectionLighting(null, null, java.util.Map.of(0, List.of(part)));
        assertTrue(lighting.lamps().isEmpty());
        var added = new BlockLights.Source(0, 64, 0, 15, BlockLights.Emitter.MICROBLOCK_FACE, 1, true);
        lighting.lamps().add(added);
        assertEquals(List.of(added), lighting.lamps());
    }

    private static BlockLights.Candidate light(int x, int y, int z, double distanceSquared) {
        return new BlockLights.Candidate(new BlockLights.Source(x, y, z, 14, BlockLights.Emitter.TORCH, 5, false),
                distanceSquared);
    }
}
