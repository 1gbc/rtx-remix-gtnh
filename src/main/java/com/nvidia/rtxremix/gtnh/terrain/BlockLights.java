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
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class BlockLights {
    private static final int LOCAL_RADIUS = 48;
    private static final int LOCAL_LIGHTS = 192;
    static final int MAX_LIGHTS = Math.max(128, Math.min(2048, Integer.getInteger("rtxremix.gtnh.maxBlockLights", 384)));
    private static final int MAX_INDICATORS = 20;
    private static final int MAX_LAMP_FACES = 128;
    private static final boolean MERGE_COPLANAR_FACES = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.mergeBlockLights", "true"));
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
    private static final Comparator<Candidate> BY_DISTANCE = (a, b) -> {
        int order = Double.compare(a.distance(), b.distance());
        if (order == 0) order = Integer.compare(a.source().x(), b.source().x());
        if (order == 0) order = Integer.compare(a.source().y(), b.source().y());
        if (order == 0) order = Integer.compare(a.source().z(), b.source().z());
        return order;
    };
    private static final int FLAG_LANTERN = 1;
    private static final int FLAG_FULL_AREA_LAMP = 2;
    private static final ConcurrentHashMap<Block, Byte> BLOCK_FLAGS = new ConcurrentHashMap<>();
    private final RetainedLightRegistry<EmitterKey, Placement> active;
    private HashSet<Source> selected = new HashSet<>();
    private HashSet<Source> previousSelected = new HashSet<>();
    private final HashMap<EmitterKey, Placement> placements = new HashMap<>();
    private IdentityHashMap<Source, Placement> retained = new IdentityHashMap<>();
    private IdentityHashMap<Source, Placement> nextRetained = new IdentityHashMap<>();
    private final Selection selection = new Selection();
    private double cameraX, cameraY, cameraZ;
    private int originX, originZ;
    private int reconciledOriginX, reconciledOriginZ;
    private boolean reconciled;
    private boolean dirty = true;
    private boolean selectionDependsOnCamera = true;
    private boolean hasRangedAccents;
    private int indicatorCount;
    private int reconcileCount;
    private int maxLights = MAX_LIGHTS;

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
        Block previous = null;
        ModLampColors.Kind lampKind = ModLampColors.Kind.OTHER;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    var block = sectionStorage.getBlockByExtId(x, y, z);
                    if (block == Blocks.air) continue;
                    if (previous != block) {
                        previous = block;
                        lampKind = ModLampColors.kind(block);
                    }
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
        if (MERGE_COPLANAR_FACES && lights != null && lights.size() > 1) {
            lights = mergeCoplanarFaces(lights);
        }
        return sectionLighting(lights, decorative, microblocks);
    }

    static ArrayList<Source> mergeCoplanarFaces(List<Source> lights) {
        if (lights == null || lights.isEmpty()) return new ArrayList<>();
        if (lights.size() == 1) return new ArrayList<>(lights);
        var result = new ArrayList<Source>(lights.size());
        Map<PlaneGroup, ArrayList<Source>> groups = null;
        for (int i = 0, n = lights.size(); i < n; i++) {
            var source = lights.get(i);
            var lamp = source.lamp();
            if (!isMergeableBlockFace(source, lamp)) {
                result.add(source);
                continue;
            }
            var side = ForgeDirection.VALID_DIRECTIONS[source.orientation()];
            int plane = side.offsetX != 0 ? source.x() : side.offsetY != 0 ? source.y() : source.z();
            var groupKey = new PlaneGroup(source.type(), source.orientation(), plane, source.level(),
                    Float.floatToIntBits(lamp.width()), Float.floatToIntBits(lamp.red()),
                    Float.floatToIntBits(lamp.green()), Float.floatToIntBits(lamp.blue()));
            if (groups == null) groups = new HashMap<>();
            groups.computeIfAbsent(groupKey, ignored -> new ArrayList<>()).add(source);
        }
        if (groups == null) return result;
        for (var entry : groups.entrySet()) {
            var group = entry.getValue();
            if (group.size() == 1) {
                result.add(group.get(0));
                continue;
            }
            mergePlaneGroup(entry.getKey(), group, result);
        }
        return result;
    }

    private static boolean isMergeableBlockFace(Source source, Lamp lamp) {
        if (lamp == null) return false;
        var type = source.type();
        if (type != Emitter.GLOWSTONE_FACE && type != Emitter.DECORATIVE_FACE && type != Emitter.LAMP_FACE) return false;
        int orientation = source.orientation();
        return orientation >= 0 && orientation < ForgeDirection.VALID_DIRECTIONS.length
                && source.slot() == orientation
                && lamp.width() == lamp.height() && lamp.width() >= 0.875f;
    }

    private static void mergePlaneGroup(PlaneGroup key, ArrayList<Source> group, ArrayList<Source> out) {
        var side = ForgeDirection.VALID_DIRECTIONS[key.orientation()];
        int minU = Integer.MAX_VALUE, maxU = Integer.MIN_VALUE;
        int minV = Integer.MAX_VALUE, maxV = Integer.MIN_VALUE;
        for (int i = 0, n = group.size(); i < n; i++) {
            var s = group.get(i);
            int u = axisU(side, s);
            int v = axisV(side, s);
            if (u < minU) minU = u;
            if (u > maxU) maxU = u;
            if (v < minV) minV = v;
            if (v > maxV) maxV = v;
        }
        long spanULong = (long) maxU - minU + 1;
        long spanVLong = (long) maxV - minV + 1;
        if (spanULong <= 0 || spanVLong <= 0 || spanULong * spanVLong > 4096) {
            out.addAll(group);
            return;
        }
        int spanU = (int) spanULong;
        int spanV = (int) spanVLong;
        var grid = new Source[spanU * spanV];
        for (int i = 0, n = group.size(); i < n; i++) {
            var s = group.get(i);
            int idx = (axisV(side, s) - minV) * spanU + (axisU(side, s) - minU);
            if (grid[idx] != null) {
                // Unexpected duplicate block face at the same coordinates; preserve safely.
                out.add(s);
            } else {
                grid[idx] = s;
            }
        }
        for (int v = 0; v < spanV; v++) {
            int row = v * spanU;
            for (int u = 0; u < spanU; u++) {
                var origin = grid[row + u];
                if (origin == null) continue;
                int du = 1;
                while (u + du < spanU && grid[row + u + du] != null) du++;
                int dv = 1;
                outer:
                while (v + dv < spanV) {
                    int nextRow = (v + dv) * spanU;
                    for (int k = 0; k < du; k++) {
                        if (grid[nextRow + u + k] == null) break outer;
                    }
                    dv++;
                }
                for (int y = 0; y < dv; y++) {
                    int clearRow = (v + y) * spanU;
                    for (int x = 0; x < du; x++) grid[clearRow + u + x] = null;
                }
                if (du == 1 && dv == 1) {
                    out.add(origin);
                    continue;
                }
                var baseLamp = origin.lamp();
                float tile = baseLamp.width();
                float mergedWidth = (du - 1) + tile;
                float mergedHeight = (dv - 1) + tile;
                // Preserve exact total luminous flux across the merged rectangular emitter.
                float fluxScale = (float) (((double) du * dv * tile * tile) / ((double) mergedWidth * mergedHeight));
                double centerU = minU + u + du * 0.5;
                double centerV = minV + v + dv * 0.5;
                double cx, cy, cz;
                if (side.offsetX != 0) {
                    cx = baseLamp.x();
                    cy = centerU;
                    cz = centerV;
                } else if (side.offsetY != 0) {
                    cx = centerV;
                    cy = baseLamp.y();
                    cz = centerU;
                } else {
                    cx = centerU;
                    cy = centerV;
                    cz = baseLamp.z();
                }
                var mergedLamp = new Lamp(cx, cy, cz, mergedWidth, mergedHeight,
                        baseLamp.directionU(), baseLamp.directionV(), baseLamp.outward(),
                        baseLamp.red() * fluxScale, baseLamp.green() * fluxScale, baseLamp.blue() * fluxScale);
                out.add(new Source(origin.x(), origin.y(), origin.z(), origin.level(), origin.type(),
                        origin.orientation(), true, mergedLamp, null, origin.slot()));
            }
        }
    }

    private static int axisU(ForgeDirection side, Source source) {
        return side.offsetX != 0 ? source.y() : side.offsetY != 0 ? source.z() : source.x();
    }

    private static int axisV(ForgeDirection side, Source source) {
        return side.offsetX != 0 ? source.z() : side.offsetY != 0 ? source.x() : source.y();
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

    // Capture can report one panel more than once (multiple host batches). Resolve the
    // emitter slot before applying quotas, once per new section, not in each camera sort.
    static List<Source> uniqueSources(List<Source> captured) {
        if (captured.isEmpty()) return List.of();
        if (captured.size() == 1) return List.of(captured.get(0));
        var slots = new LinkedHashMap<EmitterKey, Source>();
        for (var light : captured) slots.merge(light.key(), light, BlockLights::preferState);
        return List.copyOf(slots.values());
    }

    // Only compare states of the same stable emitter. An updated section replaces the
    // entire earlier list; a dimmer or unpowered block cannot inherit its old brightness.
    static Source preferState(Source a, Source b) {
        if (a.equals(b)) return a;
        int order = Integer.compare(a.level(), b.level());
        if (order == 0) order = Integer.compare(a.orientation(), b.orientation());
        if (order == 0) order = Boolean.compare(a.opaque(), b.opaque());
        if (order == 0) order = Boolean.compare(a.color() != null, b.color() != null);
        if (order == 0 && a.color() != null) {
            order = Float.compare(a.color().red(), b.color().red());
            if (order == 0) order = Float.compare(a.color().green(), b.color().green());
            if (order == 0) order = Float.compare(a.color().blue(), b.color().blue());
        }
        if (order == 0) order = Boolean.compare(a.lamp() != null, b.lamp() != null);
        if (order == 0 && a.lamp() != null) {
            var first = a.lamp();
            var second = b.lamp();
            // The orientation defines the basis for a block rectangle. Indicator keys
            // already include the full lamp, so overlapping distinct LEDs stay separate.
            order = Float.compare(first.width(), second.width());
            if (order == 0) order = Float.compare(first.height(), second.height());
            if (order == 0) order = Double.compare(first.x(), second.x());
            if (order == 0) order = Double.compare(first.y(), second.y());
            if (order == 0) order = Double.compare(first.z(), second.z());
            if (order == 0) order = Float.compare(first.red(), second.red());
            if (order == 0) order = Float.compare(first.green(), second.green());
            if (order == 0) order = Float.compare(first.blue(), second.blue());
        }
        return order >= 0 ? a : b;
    }

    void invalidate() { dirty = true; }

    int maxLights() { return maxLights; }

    void setMaxLights(int limit) {
        int clamped = Math.max(128, Math.min(2048, limit));
        if (maxLights != clamped) {
            maxLights = clamped;
            invalidate();
        }
    }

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
            selection.clear();
            hasRangedAccents = false;
        }
        return dirty;
    }

    void gather(List<Source> sources) {
        for (int i = 0; i < sources.size(); i++) {
            var light = sources.get(i);
            var lamp = light.lamp();
            double dx = (lamp == null ? light.x() + 0.5 : lamp.x()) - cameraX;
            double dy = (lamp == null ? light.y() + 0.5 : lamp.y()) - cameraY;
            double dz = (lamp == null ? light.z() + 0.5 : lamp.z()) - cameraZ;
            if (lamp != null && (lamp.width() > 1f || lamp.height() > 1f)) {
                var u = lamp.directionU();
                var v = lamp.directionV();
                double halfU = lamp.width() * 0.5;
                double halfV = lamp.height() * 0.5;
                double projU = -(dx * u.x + dy * u.y + dz * u.z);
                double projV = -(dx * v.x + dy * v.y + dz * v.z);
                double clampU = Math.max(-halfU, Math.min(halfU, projU));
                double clampV = Math.max(-halfV, Math.min(halfV, projV));
                dx += clampU * u.x + clampV * v.x;
                dy += clampU * u.y + clampV * v.y;
                dz += clampU * u.z + clampV * v.z;
            }
            double distance = dx * dx + dy * dy + dz * dz;
            if (!light.usesBlockLightBudget()) {
                // A camera move can bring even the last culled accent back into range.
                hasRangedAccents = true;
                int range = light.type() == Emitter.LAMP_FACE ? LAMP_FACE_RANGE : INDICATOR_RANGE;
                if (distance >= range * range) continue;
            } else if (distance > LOCAL_RADIUS * LOCAL_RADIUS && retained.containsKey(light)) {
                // Keep the local quota and all accent gates exact. At the budget frontier a small
                // distance hysteresis avoids replacing lights every time the camera moves a block.
                distance = LOCAL_RADIUS * LOCAL_RADIUS + (distance - LOCAL_RADIUS * LOCAL_RADIUS) * 0.925;
            }
            selection.gather(light, distance);
        }
    }

    void draw() {
        if (dirty) {
            selection.choose(selected, maxLights);
            selectionDependsOnCamera = selection.ordinary.size() > maxLights || hasRangedAccents;
            selection.clear();
            boolean sameOrigin = reconciled && originX == reconciledOriginX && originZ == reconciledOriginZ;
            if (!sameOrigin || !selected.equals(previousSelected)) {
                placements.clear();
                int indicators = 0;
                for (var source : selected) {
                    var next = sameOrigin ? retained.get(source) : null;
                    if (next == null) next = new Placement(source, originX, originZ, source.key());
                    var key = next.key();
                    nextRetained.put(source, next);
                    var prior = placements.putIfAbsent(key, next);
                    if (prior != null) {
                        if (preferState(prior.source(), source) == source) placements.put(key, next);
                    } else if (source.lamp() != null && !source.type().isBlockFace()) indicators++;
                }
                if (active != null) active.reconcile(placements);
                var old = retained;
                retained = nextRetained;
                nextRetained = old;
                nextRetained.clear();
                var spare = previousSelected;
                previousSelected = selected;
                selected = spare;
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
        chooseLights(candidates, selected, MAX_LIGHTS);
    }

    static void chooseLights(List<Candidate> candidates, HashSet<Source> selected, int maxLights) {
        var selection = new Selection();
        for (var candidate : candidates) selection.gather(candidate.source(), candidate.distance());
        selection.choose(selected, maxLights);
    }

    /** Ordinary and accent lights use independent quotas and never compete for the same slots. */
    private static final class Selection {
        private final ArrayList<Candidate> ordinary = new ArrayList<>();
        private final ArrayList<Candidate> accents = new ArrayList<>();
        private final CellCounts counts = new CellCounts();
        private final ArrayList<Candidate> scratch = new ArrayList<>();
        private long[] distanceKeys = new long[0];
        private Candidate[] ordered = new Candidate[0];

        // One slot per currently gathered source. Only Source escapes into the selected set.
        void gather(Source source, double distance) {
            int i = ordinary.size() + accents.size();
            if (i == scratch.size()) scratch.add(new Candidate(source, distance));
            var candidate = scratch.get(i);
            candidate.source = source;
            candidate.distance = distance;
            (source.usesBlockLightBudget() ? ordinary : accents).add(candidate);
        }

        void clear() {
            for (int i = 0, n = ordinary.size() + accents.size(); i < n; i++) scratch.get(i).source = null;
            ordinary.clear();
            accents.clear();
        }

        void choose(HashSet<Source> selected, int budgetLimit) {
            selected.clear();
            int limit = Math.max(1, budgetLimit);
            if (ordinary.size() <= limit) {
                for (int i = 0; i < ordinary.size(); i++) selected.add(ordinary.get(i).source());
            } else {
                chooseOrdinary(selected, limit);
            }
            if (accents.isEmpty()) return;
            int lampFaceBudget = Math.min(MAX_LAMP_FACES, Math.max(32, limit / 3));
            int indicators = 0, lampFaces = 0;
            accents.sort(BY_DISTANCE);
            for (var candidate : accents) {
                if (candidate.distance() >= LAMP_FACE_RANGE * LAMP_FACE_RANGE) break;
                if (indicators >= MAX_INDICATORS && lampFaces >= lampFaceBudget) break;
                var source = candidate.source();
                if (source.type() == Emitter.LAMP_FACE) {
                    if (lampFaces < lampFaceBudget && selected.add(source)) lampFaces++;
                } else if (candidate.distance() < INDICATOR_RANGE * INDICATOR_RANGE
                        && indicators < MAX_INDICATORS && selected.add(source)) indicators++;
            }
        }

        private void chooseOrdinary(HashSet<Source> selected, int limit) {
            sortOrdinary();
            int localQuota = Math.min(LOCAL_LIGHTS, Math.max(1, limit / 2));
            int first = 0;
            while (first < ordinary.size() && selected.size() < localQuota) {
                var candidate = ordinary.get(first);
                if (candidate.distance() >= LOCAL_RADIUS * LOCAL_RADIUS) break;
                selected.add(candidate.source());
                first++;
            }
            counts.clear();
            // Locals do not consume area slots. Skip their prefix on every subsequent pass.
            for (int quota = 1; quota <= LIGHTS_PER_CELL && selected.size() < limit; quota *= 2) {
                for (int i = first; i < ordinary.size() && selected.size() < limit; i++) {
                    counts.admit(ordinary.get(i), quota, selected);
                }
            }
            // Backfill dense corridors in the original nearest-first order.
            for (int i = first; i < ordinary.size() && selected.size() < limit; i++) {
                var candidate = ordinary.get(i);
                if (candidate.cell != 0) selected.add(candidate.source());
            }
        }

        private void sortOrdinary() {
            int n = ordinary.size();
            if (n < 1024) {
                ordinary.sort(BY_DISTANCE);
                return;
            }
            if (distanceKeys.length < n) {
                int capacity = n + (n >> 1);
                distanceKeys = new long[capacity];
                ordered = new Candidate[capacity];
            }
            // Squared distances are nonnegative. The rounded key is monotone, never final:
            // refine collisions using the original double, XYZ and stable enumeration order.
            for (int i = 0; i < n; i++) {
                int coarse = Float.floatToIntBits((float) ordinary.get(i).distance());
                distanceKeys[i] = ((long) coarse << 32) | i;
            }
            Arrays.sort(distanceKeys, 0, n);
            int first = 0;
            for (int i = 0; i < n; i++) {
                ordered[i] = ordinary.get((int) distanceKeys[i]);
                if (i + 1 == n || (distanceKeys[i] >>> 32) != (distanceKeys[i + 1] >>> 32)) {
                    if (i > first) Arrays.sort(ordered, first, i + 1, BY_DISTANCE);
                    first = i + 1;
                }
            }
            for (int i = 0; i < n; i++) ordinary.set(i, ordered[i]);
            Arrays.fill(ordered, 0, n, null);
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
        retained.clear();
        nextRetained.clear();
        placements.clear();
        selection.clear();
        reconciled = false;
        selectionDependsOnCamera = true;
        hasRangedAccents = false;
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
    static final class Candidate {
        private Source source;
        private double distance;
        private int cell;

        Candidate(Source source, double distance) {
            this.source = source;
            this.distance = distance;
        }

        Source source() { return source; }
        double distance() { return distance; }
    }
    record EmitterKey(int x, int y, int z, Emitter type, Lamp lamp, int slot) {}
    private record Placement(Source source, int originX, int originZ, EmitterKey key) {}
    private record PlaneGroup(Emitter type, int orientation, int plane, int level, int sizeBits,
                              int redBits, int greenBits, int blueBits) {}

    /** Stable indices let later quota passes reuse the first cell lookup, even after rehashing. */
    private static final class CellCounts {
        private long[] keys = new long[64];
        private int[] values = new int[64];
        private byte[] admitted = new byte[64];
        private int size;

        void clear() {
            if (size != 0) {
                Arrays.fill(values, 0);
                size = 0;
            }
        }

        void admit(Candidate candidate, int quota, HashSet<Source> selected) {
            if (quota == 1) {
                var source = candidate.source();
                candidate.cell = index(packCell(source.x() >> 5, source.y() >> 5, source.z() >> 5));
            }
            int cell = candidate.cell;
            if (cell == 0 || admitted[cell] >= quota) return;
            if (selected.add(candidate.source())) admitted[cell]++;
            // Already counted or a duplicate. Neither needs to be hashed again.
            candidate.cell = 0;
        }

        private int index(long key) {
            if (size * 2 >= keys.length) rehash();
            int mask = keys.length - 1;
            int slot = mix(key) & mask;
            while (values[slot] != 0) {
                if (keys[slot] == key) return values[slot];
                slot = (slot + 1) & mask;
            }
            keys[slot] = key;
            values[slot] = ++size;
            admitted[size] = 0;
            return size;
        }

        private void rehash() {
            long[] oldKeys = keys;
            int[] oldValues = values;
            int newLen = oldKeys.length << 1;
            keys = new long[newLen];
            values = new int[newLen];
            admitted = Arrays.copyOf(admitted, newLen);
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
