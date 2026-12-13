package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoRectEXT;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.core.RemixLightStore;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import net.minecraft.block.Block;
import net.minecraft.block.BlockTorch;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class BlockLights {
    private static final int LOCAL_RADIUS = 48;
    private static final int LOCAL_LIGHTS = 192;
    static final int MAX_LIGHTS = Math.max(256, Math.min(2048, Integer.getInteger("rtxremix.gtnh.maxBlockLights", 768)));
    private static final int MAX_INDICATORS = 20;
    private static final int MAX_LAMP_FACES = 256;
    private static final int INDICATOR_RANGE = 20;
    private static final int LAMP_FACE_RANGE = 64;
    private static final int LIGHTS_PER_CELL = 8;
    private static final float GENERIC_LIGHT_RADIUS = 0.18f;
    private static final float GENERIC_RADIANCE_PER_LEVEL = 25f;
    private static final float GLOWSTONE_FACE_SIZE = 0.98f;
    private static final float LANTERN_FACE_WIDTH = 4.5f / 16f;
    private static final float LANTERN_FACE_HEIGHT = 5.0f / 16f;
    private static final double LANTERN_HALF_WIDTH = 3.0 / 16.0;
    private static final ForgeDirection[] HORIZONTAL_SIDES = {
            ForgeDirection.NORTH, ForgeDirection.SOUTH, ForgeDirection.WEST, ForgeDirection.EAST
    };
    // Match the former sphere's total emitted power when all six faces are exposed.
    private static final float GLOWSTONE_RADIANCE_PER_LEVEL = GENERIC_RADIANCE_PER_LEVEL
            * (float) (4 * Math.PI * GENERIC_LIGHT_RADIUS * GENERIC_LIGHT_RADIUS)
            / (6 * GLOWSTONE_FACE_SIZE * GLOWSTONE_FACE_SIZE);
    private static final float LANTERN_RADIANCE_PER_LEVEL = GENERIC_RADIANCE_PER_LEVEL
            * (float) (4 * Math.PI * GENERIC_LIGHT_RADIUS * GENERIC_LIGHT_RADIUS)
            / (4 * LANTERN_FACE_WIDTH * LANTERN_FACE_HEIGHT);
    private static final Comparator<Candidate> BY_DISTANCE = Comparator.comparingDouble(Candidate::distance)
            .thenComparingInt(candidate -> candidate.source().x())
            .thenComparingInt(candidate -> candidate.source().y())
            .thenComparingInt(candidate -> candidate.source().z());
    private static final int FLAG_LANTERN = 1;
    private static final int FLAG_FULL_AREA_LAMP = 2;
    private static final ConcurrentHashMap<Block, Byte> BLOCK_FLAGS = new ConcurrentHashMap<>();
    private final RetainedLightRegistry<EmitterKey, Placement> active;
    private final HashSet<Source> selected = new HashSet<>();
    private final HashSet<Source> previousSelected = new HashSet<>();
    private final HashMap<EmitterKey, Placement> placements = new HashMap<>();
    private final List<Candidate> candidates = new ArrayList<>();
    private final CellCounts cellCounts = new CellCounts();
    private double cameraX, cameraY, cameraZ;
    private int originX, originZ;
    private int reconciledOriginX, reconciledOriginZ;
    private boolean reconciled;
    private boolean dirty = true;
    private boolean selectionDependsOnCamera = true;
    private boolean hasRangedAccents;
    private int gatheredBudgetLights;
    private int indicatorCount;
    private int reconcileCount;

    BlockLights(RemixLightStore lights) {
        active = lights == null ? null
                : lights.registry(placement -> describe(placement.source(), placement.originX(), placement.originZ()));
    }

    static SectionLighting read(World world, TerrainSection section, AtlasMaterials atlas) {
        int cx = section.x() >> 4;
        int cy = section.y() >> 4;
        int cz = section.z() >> 4;
        var provider = world.getChunkProvider();
        if (cy < 0 || !provider.chunkExists(cx, cz)) return SectionLighting.EMPTY;
        var storage = provider.provideChunk(cx, cz).getBlockStorageArray();
        if (cy >= storage.length || storage[cy] == null) return SectionLighting.EMPTY;

        ArrayList<Source> lights = null;
        HashMap<Integer, ModLampColors.Fixture> decorative = null;
        HashMap<Integer, List<MicroblockLights.Part>> microblocks = null;
        var sectionStorage = storage[cy];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    var block = sectionStorage.getBlockByExtId(x, y, z);
                    if (block == Blocks.air) continue;
                    var lampKind = ModLampColors.kind(block);
                    if (lampKind == ModLampColors.Kind.OTHER && block != Blocks.glowstone
                            && sectionStorage.getExtBlocklightValue(x, y, z) == 0) continue;
                    int wx = section.x() + x, wy = section.y() + y, wz = section.z() + z;
                    if (lampKind == ModLampColors.Kind.ANTI_BLOCK) {
                        int meta = sectionStorage.getExtBlockMetadata(x, y, z);
                        var fixture = ModLampColors.antiBlockPanel(meta, meta == 0 ? null : atlas.lightColor(block, world, wx, wy, wz));
                        if (fixture != null) {
                            if (lights == null) lights = new ArrayList<>();
                            addLampFaces(lights, world, block, wx, wy, wz, fixture);
                        }
                        continue;
                    }
                    if (lampKind.isDecorative()) {
                        var fixture = ModLampColors.decorative(lampKind, block, world, wx, wy, wz,
                                sectionStorage.getExtBlockMetadata(x, y, z));
                        if (fixture != null) {
                            if (decorative == null) decorative = new HashMap<>();
                            if (lights == null) lights = new ArrayList<>();
                            decorative.put(x | y << 4 | z << 8, fixture);
                            addBlockFaces(lights, world, block, wx, wy, wz, Emitter.DECORATIVE_FACE,
                                    fixture.level(), fixture.color(), fixture.level() * GLOWSTONE_RADIANCE_PER_LEVEL,
                                    GLOWSTONE_FACE_SIZE);
                        }
                        continue;
                    }
                    if (lampKind != ModLampColors.Kind.OTHER) {
                        TileEntity tile = world.getTileEntity(wx, wy, wz);
                        List<?> parts = lampKind == ModLampColors.Kind.MULTIPART ? ModLampColors.parts(tile) : null;
                        var emitters = parts == null ? List.<MicroblockLights.Part>of() : MicroblockLights.read(parts, atlas);
                        if (!emitters.isEmpty()) {
                            if (microblocks == null) microblocks = new HashMap<>();
                            microblocks.put(x | y << 4 | z << 8, emitters);
                        }
                        var fixtures = lampKind == ModLampColors.Kind.MULTIPART ? ModLampColors.multipart(parts, emitters)
                                : ModLampColors.read(lampKind, tile, sectionStorage.getExtBlockMetadata(x, y, z));
                        if (fixtures != null) {
                            boolean lampFaces = !fixtures.isEmpty() && lampKind == ModLampColors.Kind.PROJECT_RED
                                    && atlas.hasProjectRedEmission(block, world, wx, wy, wz);
                            if (!fixtures.isEmpty() && lights == null) lights = new ArrayList<>();
                            for (var fixture : fixtures) {
                                if (lampFaces) addLampFaces(lights, world, block, wx, wy, wz, fixture);
                                else lights.add(fromFixture(wx, wy, wz, block.isOpaqueCube(), fixture));
                            }
                            continue;
                        }
                    }
                    int level = Math.min(15, block.getLightValue(world, wx, wy, wz));
                    if (level <= 0) continue;
                    if (lights == null) lights = new ArrayList<>();
                    if (isLanternBlock(block)) {
                        int meta = sectionStorage.getExtBlockMetadata(x, y, z);
                        addLanternFaces(lights, wx, wy, wz, meta, level, atlas.lightColor(block, world, wx, wy, wz));
                        continue;
                    }
                    if (isFullBlockAreaLamp(block)) {
                        addGlowstoneFaces(lights, world, block, wx, wy, wz, level, atlas.lightColor(block, world, wx, wy, wz));
                        continue;
                    }
                    var type = block instanceof BlockTorch ? Emitter.TORCH
                            : block.getMaterial() == Material.lava ? Emitter.LAVA : Emitter.GENERIC;
                    if (type == Emitter.LAVA && world.getBlock(wx, wy + 1, wz).getMaterial() == Material.lava) continue;
                    int orientation = type == Emitter.TORCH ? world.getBlockMetadata(wx, wy, wz) : 0;
                    var color = block == Blocks.redstone_torch ? BlockLightColor.REDSTONE
                            : block == Blocks.torch || type == Emitter.LAVA ? null : atlas.lightColor(block, world, wx, wy, wz);
                    lights.add(new Source(wx, wy, wz, level, type, orientation, block.isOpaqueCube(), null, color, 0));
                }
            }
        }
        return sectionLighting(lights, decorative, microblocks);
    }

    static SectionLighting sectionLighting(List<Source> lights, Map<Integer, ModLampColors.Fixture> decorative,
            Map<Integer, List<MicroblockLights.Part>> microblocks) {
        if ((lights == null || lights.isEmpty()) && (decorative == null || decorative.isEmpty())
                && (microblocks == null || microblocks.isEmpty())) {
            return SectionLighting.EMPTY;
        }
        // TerrainFaceLayers.splitDecorativeFaces appends microblock face emitters to lighting.lamps().
        List<Source> mutableLamps = lights != null ? lights
                : (microblocks != null && !microblocks.isEmpty() ? new ArrayList<>() : List.of());
        return new SectionLighting(mutableLamps,
                decorative == null ? Map.of() : decorative,
                microblocks == null ? Map.of() : microblocks);
    }

    record SectionLighting(List<Source> lamps, Map<Integer, ModLampColors.Fixture> decorative,
                           Map<Integer, List<MicroblockLights.Part>> microblocks) {
        private static final SectionLighting EMPTY = new SectionLighting(List.of(), Map.of(), Map.of());
    }

    private static void addLampFaces(List<Source> lights, World world, Block block,
            int x, int y, int z, ModLampColors.Fixture fixture) {
        addBlockFaces(lights, world, block, x, y, z, Emitter.LAMP_FACE,
                fixture.level(), fixture.color(), fixture.level() * 3f, 0.875f);
    }

    static void addGlowstoneFaces(List<Source> lights, IBlockAccess world, Block block,
            int x, int y, int z, int level, BlockLightColor color) {
        addBlockFaces(lights, world, block, x, y, z, Emitter.GLOWSTONE_FACE,
                level, color == null ? BlockLightColor.NEUTRAL : color,
                level * GLOWSTONE_RADIANCE_PER_LEVEL, GLOWSTONE_FACE_SIZE);
    }

    static boolean isLanternBlock(Block block) {
        return (blockFlags(block) & FLAG_LANTERN) != 0;
    }

    static boolean isFullBlockAreaLamp(Block block) {
        if (block == Blocks.glowstone || block == Blocks.lit_redstone_lamp) return true;
        return (blockFlags(block) & FLAG_FULL_AREA_LAMP) != 0;
    }

    private static byte blockFlags(Block block) {
        Byte cached = BLOCK_FLAGS.get(block);
        if (cached != null) return cached;
        int flags = 0;
        for (Class<?> type = block.getClass(); type != null; type = type.getSuperclass()) {
            String name = type.getName();
            if ("ganymedes01.etfuturum.blocks.BlockLantern".equals(name)) flags |= FLAG_LANTERN;
            else if ("ganymedes01.etfuturum.blocks.BlockSeaLantern".equals(name)) flags |= FLAG_FULL_AREA_LAMP;
        }
        if (flags == 0) {
            String id = Block.blockRegistry.getNameForObject(block);
            if ("etfuturum:lantern".equalsIgnoreCase(id) || "etfuturum:soul_lantern".equalsIgnoreCase(id)) {
                flags |= FLAG_LANTERN;
            } else if ("etfuturum:sea_lantern".equalsIgnoreCase(id)) {
                flags |= FLAG_FULL_AREA_LAMP;
            }
        }
        byte result = (byte) flags;
        BLOCK_FLAGS.putIfAbsent(block, result);
        return result;
    }

    static void addLanternFaces(List<Source> lights, int x, int y, int z, int meta, int level, BlockLightColor color) {
        double offsetY = (meta & 1) != 0 ? 0.0625 : 0.0;
        double centerY = y + offsetY + 3.5 / 16.0;
        var resolved = color == null ? BlockLightColor.WARM : color;
        float radiance = level * LANTERN_RADIANCE_PER_LEVEL;
        for (var side : HORIZONTAL_SIDES) {
            float sizeA = side.offsetX != 0 ? LANTERN_FACE_HEIGHT : LANTERN_FACE_WIDTH;
            float sizeB = side.offsetX != 0 ? LANTERN_FACE_WIDTH : LANTERN_FACE_HEIGHT;
            lights.add(rectangle(x, y, z, level, Emitter.DECORATIVE_FACE, side, side.ordinal(),
                    x + 0.5 + LANTERN_HALF_WIDTH * side.offsetX, centerY,
                    z + 0.5 + LANTERN_HALF_WIDTH * side.offsetZ, sizeA, sizeB, resolved, radiance));
        }
    }

    private static void addBlockFaces(List<Source> lights, IBlockAccess world, Block block,
            int x, int y, int z, Emitter type, int level, BlockLightColor color, float radiance, float size) {
        for (var side : ForgeDirection.VALID_DIRECTIONS) {
            int nx = x + side.offsetX, ny = y + side.offsetY, nz = z + side.offsetZ;
            var neighbor = world.getBlock(nx, ny, nz);
            if (neighbor == block || neighbor.isNormalCube(world, nx, ny, nz)
                    || !block.shouldSideBeRendered(world, nx, ny, nz, side.ordinal())) continue;
            lights.add(rectangle(x, y, z, level, type, side, side.ordinal(),
                    x + 0.5 + 0.5 * side.offsetX, y + 0.5 + 0.5 * side.offsetY,
                    z + 0.5 + 0.5 * side.offsetZ, size, size, color, radiance));
        }
    }

    static Source microblockFace(int x, int y, int z, TerrainFaceLayers.Face face, int slot,
            ModLampColors.Fixture fixture, TerrainSection section) {
        int axis = Math.abs(face.direction()) - 1;
        var side = MicroblockLights.direction(face.direction());
        double plane = face.plane() / 4096.0;
        double a = (face.minimumA() + face.maximumA()) / 8192.0;
        double b = (face.minimumB() + face.maximumB()) / 8192.0;
        float sizeA = (face.maximumA() - face.minimumA()) * (0.98f / 4096);
        float sizeB = (face.maximumB() - face.minimumB()) * (0.98f / 4096);
        return rectangle(x, y, z, fixture.level(), Emitter.MICROBLOCK_FACE, side, slot,
                section.x() + (axis == 0 ? plane : axis == 1 ? b : a),
                section.y() + (axis == 0 ? a : axis == 1 ? plane : b),
                section.z() + (axis == 0 ? b : axis == 1 ? a : plane),
                sizeA, sizeB, fixture.color(), fixture.level() * GLOWSTONE_RADIANCE_PER_LEVEL);
    }

    private static Source rectangle(int x, int y, int z, int level, Emitter type, ForgeDirection side, int slot,
            double centerX, double centerY, double centerZ, float sizeA, float sizeB, BlockLightColor color,
            float radiance) {
        var normal = new Vector3f(side.offsetX, side.offsetY, side.offsetZ);
        // Cyclic tangents match the face dimensions provided by the captured mesh.
        var u = side.offsetX != 0 ? new Vector3f(0, 1, 0)
                : side.offsetY != 0 ? new Vector3f(0, 0, 1) : new Vector3f(1, 0, 0);
        var v = normal.cross(u, new Vector3f());
        // Keep the one-sided emitter just outside the rendered surface.
        var lamp = new Lamp(centerX + 0.008 * side.offsetX, centerY + 0.008 * side.offsetY,
                centerZ + 0.008 * side.offsetZ, sizeA, sizeB, u, v, normal,
                color.red() * radiance, color.green() * radiance, color.blue() * radiance);
        return new Source(x, y, z, level, type, side.ordinal(), true, lamp, null, slot);
    }

    private static Source fromFixture(int x, int y, int z, boolean opaque, ModLampColors.Fixture fixture) {
        var type = fixture.slot() == 0 ? Emitter.GENERIC : Emitter.MULTIPART;
        return new Source(x, y, z, fixture.level(), type, fixture.side(), opaque, null, fixture.color(), fixture.slot());
    }

    void invalidate() { dirty = true; }

    boolean beginFrame(double x, double y, double z, int sceneOriginX, int sceneOriginZ) {
        if (originX != sceneOriginX || originZ != sceneOriginZ) {
            originX = sceneOriginX;
            originZ = sceneOriginZ;
            invalidate();
        }
        if (!dirty && selectionDependsOnCamera) {
            double dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ;
            double thresholdSq = hasRangedAccents ? 4.0 : 16.0;
            dirty = dx * dx + dy * dy + dz * dz >= thresholdSq;
        }
        if (dirty) {
            cameraX = x;
            cameraY = y;
            cameraZ = z;
            candidates.clear();
            gatheredBudgetLights = 0;
            hasRangedAccents = false;
        }
        return dirty;
    }

    void gather(List<Source> sources) {
        for (var light : sources) {
            if (light.usesBlockLightBudget()) gatheredBudgetLights++;
            else hasRangedAccents = true;
            var lamp = light.lamp();
            double dx = (lamp == null ? light.x() + 0.5 : lamp.x()) - cameraX;
            double dy = (lamp == null ? light.y() + 0.5 : lamp.y()) - cameraY;
            double dz = (lamp == null ? light.z() + 0.5 : lamp.z()) - cameraZ;
            candidates.add(new Candidate(light, dx * dx + dy * dy + dz * dz));
        }
    }

    void draw() {
        if (dirty) {
            chooseLights(candidates, selected, cellCounts);
            candidates.clear();
            selectionDependsOnCamera = gatheredBudgetLights > MAX_LIGHTS || hasRangedAccents;
            boolean sameOrigin = reconciled && originX == reconciledOriginX && originZ == reconciledOriginZ;
            if (!sameOrigin || !selected.equals(previousSelected)) {
                previousSelected.clear();
                previousSelected.addAll(selected);
                placements.clear();
                int indicators = 0;
                for (var source : selected) {
                    placements.put(source.key(), new Placement(source, originX, originZ));
                    if (source.lamp() != null && !source.type().isBlockFace()) indicators++;
                }
                if (active != null) active.reconcile(placements);
                reconcileCount++;
                indicatorCount = indicators;
                reconciledOriginX = originX;
                reconciledOriginZ = originZ;
                reconciled = true;
            }
            dirty = false;
        }
        if (active != null) active.drawAll();
    }

    static void chooseLights(List<Candidate> candidates, HashSet<Source> selected) {
        chooseLights(candidates, selected, new CellCounts());
    }

    private static void chooseLights(List<Candidate> candidates, HashSet<Source> selected, CellCounts counts) {
        selected.clear();
        if (candidates.isEmpty()) return;
        int budgetCount = 0;
        boolean hasAccents = false;
        for (int i = 0, n = candidates.size(); i < n; i++) {
            if (candidates.get(i).source().usesBlockLightBudget()) budgetCount++;
            else hasAccents = true;
        }
        if (budgetCount <= MAX_LIGHTS && !hasAccents) {
            for (int i = 0, n = candidates.size(); i < n; i++) selected.add(candidates.get(i).source());
            return;
        }
        candidates.sort(BY_DISTANCE);
        if (budgetCount <= MAX_LIGHTS) {
            for (int i = 0, n = candidates.size(); i < n; i++) {
                var source = candidates.get(i).source();
                if (source.usesBlockLightBudget()) selected.add(source);
            }
        } else {
            for (var candidate : candidates) {
                if (selected.size() >= LOCAL_LIGHTS || candidate.distance() >= LOCAL_RADIUS * LOCAL_RADIUS) break;
                if (!candidate.source().usesBlockLightBudget()) continue;
                selected.add(candidate.source());
            }
            counts.clear();
            // Give separate areas a light before filling the remaining slots with nearby clusters.
            for (int quota = 1; quota <= LIGHTS_PER_CELL && selected.size() < MAX_LIGHTS; quota *= 2) {
                for (var candidate : candidates) {
                    if (selected.size() >= MAX_LIGHTS) break;
                    var source = candidate.source();
                    if (!source.usesBlockLightBudget() || selected.contains(source)) continue;
                    long cell = packCell(source.x() >> 5, source.y() >> 5, source.z() >> 5);
                    if (counts.incrementIfBelow(cell, quota)) {
                        selected.add(source);
                    }
                }
            }
            // Fill any remaining unused budget nearest-first so dense corridors do not cut off early.
            if (selected.size() < MAX_LIGHTS) {
                for (var candidate : candidates) {
                    if (selected.size() >= MAX_LIGHTS) break;
                    var source = candidate.source();
                    if (!source.usesBlockLightBudget()) continue;
                    selected.add(source);
                }
            }
        }
        if (!hasAccents) return;
        int indicators = 0;
        int lampFaces = 0;
        double indicatorLimit = INDICATOR_RANGE * INDICATOR_RANGE;
        double lampFaceLimit = LAMP_FACE_RANGE * LAMP_FACE_RANGE;
        for (var candidate : candidates) {
            if (candidate.distance() >= lampFaceLimit) break;
            if (indicators >= MAX_INDICATORS && lampFaces >= MAX_LAMP_FACES) break;
            var source = candidate.source();
            if (source.usesBlockLightBudget()) continue;
            if (source.type() == Emitter.LAMP_FACE) {
                if (lampFaces < MAX_LAMP_FACES && selected.add(source)) lampFaces++;
            } else if (candidate.distance() < indicatorLimit && indicators < MAX_INDICATORS && selected.add(source)) {
                indicators++;
            }
        }
    }

    private static long packCell(int cx, int cy, int cz) {
        return ((long) cx & 0x3FFFFFL) | (((long) cy & 0xFFFFFL) << 22) | (((long) cz & 0x3FFFFFL) << 42);
    }

    static LightInfo describe(Source source, int originX, int originZ) {
        var lamp = source.lamp();
        if (lamp != null) {
            var u = lamp.directionU();
            var v = lamp.directionV();
            var outward = lamp.outward();
            var panel = LightInfoRectEXT.builder()
                    .position((float) (lamp.x() - originX), (float) lamp.y(), (float) (lamp.z() - originZ))
                    .xAxis(u.x, u.y, u.z).xSize(lamp.width())
                    .yAxis(v.x, v.y, v.z).ySize(lamp.height())
                    .direction(outward.x, outward.y, outward.z).volumetricRadianceScale(0f).build();
            return LightInfo.builder().radiance(lamp.red(), lamp.green(), lamp.blue()).rectExt(panel).build();
        }
        // A Minecraft torch is a small, high-radiance source. Use the upstream authored
        // radiance and radius and place it at the 1.7.10 flame particle's origin.
        boolean torch = source.type() == Emitter.TORCH;
        boolean wallTorch = torch && source.orientation() >= 1 && source.orientation() <= 4;
        float x = source.x() - originX + 0.5f;
        float y = source.y() + (source.opaque() ? 1.06f : 0.7f);
        float z = source.z() - originZ + 0.5f;
        if (wallTorch) {
            y += 0.22f;
            switch (source.orientation()) {
                case 1 -> x -= 0.27f;
                case 2 -> x += 0.27f;
                case 3 -> z -= 0.27f;
                case 4 -> z += 0.27f;
            }
        }
        if (source.type() == Emitter.MULTIPART) {
            y = source.y() + 0.5f;
            switch (source.orientation()) {
                case 0 -> y -= 0.20f;
                case 1 -> y += 0.20f;
                case 2 -> z -= 0.20f;
                case 3 -> z += 0.20f;
                case 4 -> x -= 0.20f;
                case 5 -> x += 0.20f;
            }
        }
        float intensity = source.level() * (torch ? 5f * 7.5f * 3f : GENERIC_RADIANCE_PER_LEVEL);
        var color = source.color() != null ? source.color()
                : torch || source.type() == Emitter.LAVA ? BlockLightColor.WARM : BlockLightColor.NEUTRAL;
        var shape = LightInfoSphereEXT.builder()
                .position(x, y, z)
                .radius(torch ? 0.08f : source.type() == Emitter.MULTIPART ? 0.11f : GENERIC_LIGHT_RADIUS)
                .build();
        return LightInfo.builder()
                .radiance(intensity * color.red(), intensity * color.green(), intensity * color.blue())
                .sphereExt(shape).build();
    }

    int activeCount() { return active == null ? placements.size() : active.size(); }
    int indicatorCount() { return indicatorCount; }
    int reconcileCount() { return reconcileCount; }

    void reset() {
        selected.clear();
        previousSelected.clear();
        placements.clear();
        candidates.clear();
        cellCounts.clear();
        reconciled = false;
        selectionDependsOnCamera = true;
        hasRangedAccents = false;
        gatheredBudgetLights = 0;
        indicatorCount = 0;
        invalidate();
    }

    enum Emitter {
        TORCH, LAVA, GENERIC, MULTIPART, LAMP_FACE, GLOWSTONE_FACE, DECORATIVE_FACE, MICROBLOCK_FACE;

        boolean isBlockFace() {
            return this == LAMP_FACE || this == GLOWSTONE_FACE || this == DECORATIVE_FACE || this == MICROBLOCK_FACE;
        }
    }
    record Source(int x, int y, int z, int level, Emitter type, int orientation, boolean opaque, Lamp lamp,
                  BlockLightColor color, int slot) {
        Source(int x, int y, int z, int level, Emitter type, int orientation, boolean opaque) {
            this(x, y, z, level, type, orientation, opaque, null, null, 0);
        }

        boolean usesBlockLightBudget() { return lamp == null || type.isBlockFace() && type != Emitter.LAMP_FACE; }

        EmitterKey key() { return new EmitterKey(x, y, z, type, type.isBlockFace() ? null : lamp, slot); }
    }
    record Lamp(double x, double y, double z, float width, float height, Vector3f directionU, Vector3f directionV,
                Vector3f outward, float red, float green, float blue) {
        Source source() {
            return new Source((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z),
                    0, Emitter.GENERIC, 0, false, this, null, 0);
        }
    }
    record Candidate(Source source, double distance) {}
    record EmitterKey(int x, int y, int z, Emitter type, Lamp lamp, int slot) {}
    private record Placement(Source source, int originX, int originZ) {}

    /** Reusable open-addressing long -> int table avoiding boxed Cell/Integer churn during light selection. */
    private static final class CellCounts {
        private long[] keys = new long[64];
        private int[] values = new int[64];
        private int size;

        void clear() {
            if (size != 0) {
                Arrays.fill(values, 0);
                size = 0;
            }
        }

        boolean incrementIfBelow(long key, int quota) {
            if (size * 2 >= keys.length) rehash();
            int mask = keys.length - 1;
            int slot = mix(key) & mask;
            while (values[slot] != 0) {
                if (keys[slot] == key) {
                    if (values[slot] >= quota) return false;
                    values[slot]++;
                    return true;
                }
                slot = (slot + 1) & mask;
            }
            if (quota <= 0) return false;
            keys[slot] = key;
            values[slot] = 1;
            size++;
            return true;
        }

        private void rehash() {
            long[] oldKeys = keys;
            int[] oldValues = values;
            int newLen = oldKeys.length << 1;
            keys = new long[newLen];
            values = new int[newLen];
            int mask = newLen - 1;
            for (int i = 0; i < oldKeys.length; i++) {
                int v = oldValues[i];
                if (v == 0) continue;
                long k = oldKeys[i];
                int slot = mix(k) & mask;
                while (values[slot] != 0) slot = (slot + 1) & mask;
                keys[slot] = k;
                values[slot] = v;
            }
        }

        private static int mix(long key) {
            long h = key ^ (key >>> 33);
            h *= 0xff51afd7ed558ccdL;
            h ^= h >>> 33;
            return (int) h;
        }
    }
}
