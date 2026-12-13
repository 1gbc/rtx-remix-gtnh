package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.HardcodedVertex;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;
import net.minecraft.util.MathHelper;
import net.minecraft.world.IBlockAccess;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Preserves ordered overlays on Forge block faces and extracts machine panel lights. */
final class TerrainFaceLayers {
    private static final float LAYER_STEP = 1f / 2048;
    private static final int STRIDE = HardcodedVertex.STRIDE;
    private static final int QUAD_BYTES = STRIDE * 4;

    private TerrainFaceLayers() {}

    static final ModLampColors.Fixture UNLIT_AE2 = new ModLampColors.Fixture(BlockLightColor.fromSrgb(0), 0, -1, 0);

    static List<TerrainSurface> splitDecorativeFaces(List<TerrainSurface> sources,
            Map<Integer, ModLampColors.Fixture> decorative, Ae2FaceLookup ae2Faces, Ae2PowerLookup ae2Power) {
        var lighting = new BlockLights.SectionLighting(List.of(), decorative, Map.of());
        return splitDecorativeFaces(sources, lighting, null, null, ae2Faces, ae2Power);
    }

    static List<TerrainSurface> splitDecorativeFaces(List<TerrainSurface> sources,
            BlockLights.SectionLighting lighting, TerrainSection section, IBlockAccess world) {
        return splitDecorativeFaces(sources, lighting, section, world, null, null);
    }

    static List<TerrainSurface> splitDecorativeFaces(List<TerrainSurface> sources,
            BlockLights.SectionLighting lighting, TerrainSection section, IBlockAccess world,
            Ae2FaceLookup ae2Faces, Ae2PowerLookup ae2Power) {
        var decorative = lighting.decorative();
        var microblocks = lighting.microblocks();
        if (decorative.isEmpty() && microblocks.isEmpty() && ae2Faces == null) return sources;
        var result = new ArrayList<TerrainSurface>(sources.size());
        var emittedFaces = new HashSet<Face>();
        var nextSlot = new HashMap<Integer, Integer>();
        var precomputedFaces = ae2Faces != null ? new AtlasMaterials.Ae2Face[sources.size()][] : null;
        Map<PlaneKey, List<Face>> controllerBases = null;
        Map<PlaneKey, List<Face>> driveChassis = null;
        Map<PlaneKey, List<Face>> driveSlots = null;
        if (ae2Faces != null) {
            for (int i = 0; i < sources.size(); i++) {
                var source = sources.get(i);
                var layer = source.layer();
                if (!(layer == TerrainScene.Layer.CUTOUT || layer == TerrainScene.Layer.SOLID
                        || layer == TerrainScene.Layer.MACHINE || layer == TerrainScene.Layer.DECAL)) continue;
                var faces = findAe2Faces(source, ae2Faces);
                precomputedFaces[i] = faces;
                if (faces == null) continue;
                ByteBuffer original = null;
                for (int quad = 0; quad < faces.length; quad++) {
                    var ae2 = faces[quad];
                    if (ae2 == null) continue;
                    var power = ae2.power();
                    if (power != Ae2FaceLighting.Power.CONTROLLER_BASE
                            && power != Ae2FaceLighting.Power.DRIVE_CHASSIS
                            && power != Ae2FaceLighting.Power.DRIVE_SLOT) continue;
                    if (original == null) {
                        original = ByteBuffer.wrap(source.prepare().data()).order(ByteOrder.nativeOrder());
                    }
                    int first = quad * QUAD_BYTES;
                    if (power != Ae2FaceLighting.Power.CONTROLLER_BASE
                            && ae2Power.state(power, original, first) == Ae2FaceLighting.State.UNRELATED) continue;
                    var face = face(original, first);
                    int owner = faceOwner(face);
                    if (owner < 0) continue;
                    var key = new PlaneKey(owner, face.direction(), face.plane());
                    if (power == Ae2FaceLighting.Power.CONTROLLER_BASE) {
                        if (controllerBases == null) controllerBases = new HashMap<>();
                        controllerBases.computeIfAbsent(key, ignored -> new ArrayList<>(1)).add(face);
                    } else if (power == Ae2FaceLighting.Power.DRIVE_CHASSIS) {
                        if (driveChassis == null) driveChassis = new HashMap<>();
                        driveChassis.computeIfAbsent(key, ignored -> new ArrayList<>(1)).add(face);
                    } else {
                        if (driveSlots == null) driveSlots = new HashMap<>();
                        driveSlots.computeIfAbsent(key, ignored -> new ArrayList<>(4)).add(face);
                    }
                }
            }
        }
        for (int sourceIndex = 0; sourceIndex < sources.size(); sourceIndex++) {
            var source = sources.get(sourceIndex);
            var layer = source.layer();
            boolean lampLayer = (!decorative.isEmpty() || !microblocks.isEmpty())
                    && (layer == TerrainScene.Layer.CUTOUT || layer == TerrainScene.Layer.SOLID);
            var faces = precomputedFaces != null ? precomputedFaces[sourceIndex] : null;
            if (!lampLayer && faces == null) {
                result.add(source);
                continue;
            }
            var prepared = source.prepare();
            var original = ByteBuffer.wrap(prepared.data()).order(ByteOrder.nativeOrder());
            int quadCount = original.remaining() / QUAD_BYTES;
            var fixtures = new ModLampColors.Fixture[quadCount];
            for (int quad = 0; quad < quadCount; quad++) {
                int first = quad * QUAD_BYTES;
                ModLampColors.Fixture fixture = null;
                if (lampLayer) {
                    var face = face(original, first);
                    int owner = faceOwner(face);
                    if (owner >= 0) {
                        if (face.plane() % 4096 == 0) fixture = decorative.get(owner);
                        var part = matchMicroblock(microblocks.get(owner), face, original, first, owner);
                        if (part != null) {
                            int x = section.x() + (owner & 15);
                            int y = section.y() + (owner >> 4 & 15);
                            int z = section.z() + (owner >> 8 & 15);
                            if (exposed(world, x, y, z, face) && emittedFaces.add(face)) {
                                lighting.lamps().add(BlockLights.microblockFace(x, y, z, face,
                                        nextSlot.merge(owner, 1, Integer::sum), part.fixture(), section));
                            }
                            if (part.screen()) fixture = part.fixture();
                        }
                    }
                }
                if (fixture == null && faces != null && faces[quad] != null) {
                    fixture = ae2Fixture(original, first, faces[quad], ae2Power);
                }
                fixtures[quad] = fixture == null ? source.emission() : fixture;
            }

            var quads = new BitSet(quadCount);
            quads.set(0, quadCount);
            var data = prepared.data();
            if (faces != null) {
                var seen = new HashSet<ByteBuffer>();
                var stacks = new HashMap<Face, Integer>();
                ByteBuffer moved = null;
                for (int quad = 0; quad < quadCount; quad++) {
                    var ae2 = faces[quad];
                    if (ae2 == null) continue;
                    int first = quad * QUAD_BYTES;
                    var power = ae2.power();
                    boolean controllerOverlay = power == Ae2FaceLighting.Power.CONTROLLER_OVERLAY;
                    boolean driveSlot = power == Ae2FaceLighting.Power.DRIVE_SLOT
                            && ae2Power.state(power, original, first) != Ae2FaceLighting.State.UNRELATED;
                    boolean driveLed = power == Ae2FaceLighting.Power.DRIVE
                            && ae2Power.state(power, original, first) != Ae2FaceLighting.State.UNRELATED;
                    if (!controllerOverlay && !driveSlot && !driveLed && ae2.cableLayer() == 0
                            && !(layer == TerrainScene.Layer.CUTOUT && ae2.stack())) continue;
                    if (!seen.add(original.slice(first, QUAD_BYTES))) {
                        quads.clear(quad);
                        continue;
                    }
                    var face = face(original, first);
                    if (face == null) continue;
                    int index;
                    if (ae2.cableLayer() != 0) {
                        // Celeritas can emit a channel strip in the solid pass if its UVs cover only opaque texels.
                        index = ae2.cableLayer();
                    } else if (controllerOverlay) {
                        index = overlapsAny(controllerBases, face) ? 1 : 0;
                    } else if (driveSlot) {
                        index = overlapsAny(driveChassis, face) ? 1 : 0;
                    } else if (driveLed) {
                        if (overlapsAny(driveSlots, face)) index = 2;
                        else if (overlapsAny(driveChassis, face)) index = 1;
                        else index = stacks.merge(face, 1, Integer::sum);
                    } else {
                        index = stacks.merge(face, 1, Integer::sum) - 1;
                    }
                    if (index == 0) continue;
                    if (moved == null) {
                        data = data.clone();
                        moved = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder());
                    }
                    offsetFace(moved, first, face, index);
                }
            }

            var sizes = new LinkedHashMap<ModLampColors.Fixture, Integer>();
            for (int quad = quads.nextSetBit(0); quad >= 0; quad = quads.nextSetBit(quad + 1)) {
                sizes.merge(fixtures[quad], QUAD_BYTES, Integer::sum);
            }
            if (data == prepared.data() && quads.cardinality() == quadCount && sizes.size() == 1
                    && sizes.containsKey(source.emission())) {
                result.add(source);
                continue;
            }
            var grouped = new LinkedHashMap<ModLampColors.Fixture, ByteBuffer>();
            sizes.forEach((fixture, size) -> grouped.put(fixture, ByteBuffer.allocate(size)));
            for (int quad = quads.nextSetBit(0); quad >= 0; quad = quads.nextSetBit(quad + 1)) {
                grouped.get(fixtures[quad]).put(data, quad * QUAD_BYTES, QUAD_BYTES);
            }
            grouped.forEach((fixture, buffer) -> result.add(new TerrainSurface(
                    source.format(), layer, buffer.array(), true, source.media(), fixture, source.synthesized(),
                    fixture == null && source.subsurface())));
        }
        return result;
    }

    private static AtlasMaterials.Ae2Face[] findAe2Faces(TerrainSurface source, Ae2FaceLookup lookup) {
        var format = source.format();
        boolean prepared = source.prepared();
        var bytes = ByteBuffer.wrap(source.data()).order(prepared ? ByteOrder.nativeOrder() : ByteOrder.LITTLE_ENDIAN);
        int stride = prepared ? STRIDE : format.stride;
        int quads = source.vertexCount() / 4;
        AtlasMaterials.Ae2Face[] faces = null;
        for (int quad = 0; quad < quads; quad++) {
            int first = 4 * quad * stride;
            int opposite = first + 2 * stride;
            float u = prepared ? (bytes.getFloat(first + 24) + bytes.getFloat(opposite + 24)) * 0.5f
                    : (format.readUv(bytes, first, 0) + format.readUv(bytes, opposite, 0)) * 0.5f;
            float v = prepared ? (bytes.getFloat(first + 28) + bytes.getFloat(opposite + 28)) * 0.5f
                    : (format.readUv(bytes, first, 1) + format.readUv(bytes, opposite, 1)) * 0.5f;
            var face = lookup.at(u, v);
            if (face == null) continue;
            if (faces == null) faces = new AtlasMaterials.Ae2Face[quads];
            faces[quad] = face;
        }
        return faces;
    }

    private static ModLampColors.Fixture ae2Fixture(ByteBuffer vertices, int first, AtlasMaterials.Ae2Face face,
            Ae2PowerLookup power) {
        if (face.level() <= 0) return null;
        var state = power.state(face.power(), vertices, first);
        if (state == Ae2FaceLighting.State.UNRELATED) return null;
        if (state == Ae2FaceLighting.State.OFF) return face.authored() ? UNLIT_AE2 : null;
        if (face.authored()) return null;
        int rgb = vertices.getInt(first + 32) & 0xffffff;
        if (rgb == 0) return null;
        // AE2 uses a finite color palette. Round off small shading differences before keying native materials.
        int quantized = ((rgb >>> 20) << 16 | (rgb >>> 12 & 15) << 8 | (rgb >>> 4 & 15)) * 17;
        if (quantized == 0) return null;
        return new ModLampColors.Fixture(BlockLightColor.fromSrgb(quantized), face.level(), -1, 0);
    }

    @FunctionalInterface
    interface Ae2FaceLookup { AtlasMaterials.Ae2Face at(float u, float v); }

    @FunctionalInterface
    interface Ae2PowerLookup { Ae2FaceLighting.State state(Ae2FaceLighting.Power power, ByteBuffer vertices, int first); }

    private static int faceOwner(Face face) {
        if (face == null || face.maximumA() <= face.minimumA() || face.maximumB() <= face.minimumB()) return -1;
        int a = Math.floorDiv(face.minimumA(), 4096);
        int b = Math.floorDiv(face.minimumB(), 4096);
        if (face.maximumA() > (a + 1) * 4096 || face.maximumB() > (b + 1) * 4096) return -1;
        // At a block boundary the owner is on the inward side of the captured normal.
        int normal = Math.floorDiv(face.plane() - (face.direction() > 0 ? 1 : 0), 4096);
        if ((normal | a | b) >>> 4 != 0) return -1;
        int axis = Math.abs(face.direction()) - 1;
        return normal << (4 * axis) | a << (4 * ((axis + 1) % 3)) | b << (4 * ((axis + 2) % 3));
    }

    private static MicroblockLights.Part matchMicroblock(List<MicroblockLights.Part> parts, Face face,
            ByteBuffer vertices, int first, int owner) {
        if (parts == null || !rectangle(face, vertices, first)) return null;
        MicroblockLights.Part match = null;
        for (var part : parts) {
            if (!part.matches(face, vertices, first, owner)) continue;
            // Overlapping bounds alone cannot assign a face shared by differently colored pieces.
            if (match != null && (match.screen() != part.screen() || !match.fixture().equals(part.fixture()))) {
                return null;
            }
            match = part;
        }
        return match;
    }

    private static boolean rectangle(Face face, ByteBuffer vertices, int first) {
        int axis = Math.abs(face.direction()) - 1;
        int a = (axis + 1) % 3, b = (axis + 2) % 3;
        int corners = 0;
        for (int vertex = first; vertex < first + QUAD_BYTES; vertex += STRIDE) {
            if (grid(vertices.getFloat(vertex + axis * Float.BYTES)) != face.plane()) return false;
            int u = grid(vertices.getFloat(vertex + a * Float.BYTES));
            int v = grid(vertices.getFloat(vertex + b * Float.BYTES));
            if ((u != face.minimumA() && u != face.maximumA())
                    || (v != face.minimumB() && v != face.maximumB())) return false;
            corners |= 1 << ((u == face.maximumA() ? 1 : 0) | (v == face.maximumB() ? 2 : 0));
        }
        return corners == 15;
    }

    private static boolean exposed(IBlockAccess world, int x, int y, int z, Face face) {
        if (face.plane() % 4096 != 0) return true;
        var side = MicroblockLights.direction(face.direction());
        int nx = x + side.offsetX, ny = y + side.offsetY, nz = z + side.offsetZ;
        return !world.getBlock(nx, ny, nz).isNormalCube(world, nx, ny, nz);
    }

    static boolean usesIcon(ByteBuffer vertices, int first, IIcon icon) {
        if (icon == null) return false;
        float tolerance = 1f / 131072;
        for (int vertex = first; vertex < first + QUAD_BYTES; vertex += STRIDE) {
            float u = vertices.getFloat(vertex + 24), v = vertices.getFloat(vertex + 28);
            if (!(u >= icon.getMinU() - tolerance && u <= icon.getMaxU() + tolerance
                    && v >= icon.getMinV() - tolerance && v <= icon.getMaxV() + tolerance)) return false;
        }
        return true;
    }

    static void restoreGrassTint(ByteBuffer vertices, int count, TerrainSection section, IBlockAccess world) {
        for (int first = 0; first < count * STRIDE; first += QUAD_BYTES) {
            float x = 0, y = 0, z = 0;
            for (int vertex = first; vertex < first + QUAD_BYTES; vertex += STRIDE) {
                x += vertices.getFloat(vertex);
                y += vertices.getFloat(vertex + 4);
                z += vertices.getFloat(vertex + 8);
            }
            int bx = section.x() + MathHelper.floor_float(x * 0.25f);
            int by = section.y() + MathHelper.floor_float(y * 0.25f);
            int bz = section.z() + MathHelper.floor_float(z * 0.25f);
            if (world.getBlock(bx, by, bz) != Blocks.tallgrass) continue;
            int tint = Blocks.tallgrass.colorMultiplier(world, bx, by, bz) | 0xff000000;
            for (int vertex = first; vertex < first + QUAD_BYTES; vertex += STRIDE) {
                vertices.putInt(vertex + 32, tint);
            }
        }
    }

    static int removeMirroredBackfaces(ByteBuffer vertices) {
        var input = vertices.duplicate().order(vertices.order());
        int write = 0;
        for (int first = 0; first < input.limit(); first += QUAD_BYTES) {
            int next = first + QUAD_BYTES;
            boolean duplicate = next < input.limit() && isMirroredBackface(input, first, next);
            if (write != first) vertices.put(write, input, first, QUAD_BYTES);
            write += QUAD_BYTES;
            if (duplicate) first = next;
        }
        vertices.limit(write);
        return write / STRIDE;
    }

    private static boolean isMirroredBackface(ByteBuffer vertices, int front, int back) {
        for (int i = 0; i < 4; i++) {
            int a = front + i * STRIDE;
            int b = back + (3 - i) * STRIDE;
            for (int component = 0; component < 12; component += Float.BYTES) {
                if (vertices.getFloat(a + component) != vertices.getFloat(b + component)) return false;
            }
            int sameTextureCorner = back + i * STRIDE;
            if (vertices.getInt(a + 24) != vertices.getInt(sameTextureCorner + 24)
                    || vertices.getInt(a + 28) != vertices.getInt(sameTextureCorner + 28)
                    || vertices.getInt(a + 32) != vertices.getInt(b + 32)) return false;
        }
        return true;
    }

    /**
     * Drops the opposing coplanar duplicate when two adjacent identical cutout blocks (such as stacked
     * GregTech frame boxes) both emit their shared integer block-boundary face. Remix renders terrain
     * double-sided ({@code rtx.enableCulling = false}), so keeping one face preserves visuals without Z-fighting.
     */
    static int removeOpposingCoplanarCutoutQuads(ByteBuffer vertices, int count) {
        int quads = count / 4;
        if (quads < 2) return count;
        var seen = new HashMap<CoplanarCutoutKey, Integer>(quads);
        int write = 0;
        for (int quad = 0; quad < quads; quad++) {
            int first = quad * QUAD_BYTES;
            var f = face(vertices, first);
            if (f != null && f.plane() % 4096 == 0) {
                int minU = Integer.MAX_VALUE, maxU = Integer.MIN_VALUE;
                int minV = Integer.MAX_VALUE, maxV = Integer.MIN_VALUE;
                for (int v = first; v < first + QUAD_BYTES; v += STRIDE) {
                    int u = Math.round(vertices.getFloat(v + 24) * 65536f);
                    int tv = Math.round(vertices.getFloat(v + 28) * 65536f);
                    minU = Math.min(minU, u);
                    maxU = Math.max(maxU, u);
                    minV = Math.min(minV, tv);
                    maxV = Math.max(maxV, tv);
                }
                var key = new CoplanarCutoutKey(Math.abs(f.direction()), f.plane(),
                        f.minimumA(), f.minimumB(), f.maximumA(), f.maximumB(), minU, minV, maxU, maxV);
                Integer previous = seen.putIfAbsent(key, f.direction());
                if (previous != null && previous == -f.direction()) {
                    continue;
                }
            }
            if (write != first) {
                for (int i = 0; i < QUAD_BYTES; i++) vertices.put(write + i, vertices.get(first + i));
            }
            write += QUAD_BYTES;
        }
        vertices.limit(write);
        return write / STRIDE;
    }

    private record CoplanarCutoutKey(int axis, int plane, int minA, int minB, int maxA, int maxB,
            int minU, int minV, int maxU, int maxV) {}

    /**
     * Forge emits a reversed copy of the top and each side for rasterization. Remix volumes use the original
     * outward winding. The Forge fluid renderer insets the vertical sides and sole bottom by 0.001 blocks.
     */
    static int retainOutwardFluidFaces(ByteBuffer vertices, int count) {
        int write = 0;
        var source = vertices.duplicate();
        for (int first = 0; first < count * STRIDE; first += QUAD_BYTES) {
            if (!outwardFluidFace(vertices, first)) continue;
            if (write != first) vertices.put(write, source, first, QUAD_BYTES);
            write += QUAD_BYTES;
        }
        vertices.limit(write);
        return write / STRIDE;
    }

    private static boolean outwardFluidFace(ByteBuffer vertices, int first) {
        float normalY = vertices.getFloat(first + 16);
        if (normalY > 0) return true;
        if (normalY < 0) return faceCoordinateInBlock(vertices, first, 4) < 1f / 256;
        int axis = vertices.getFloat(first + 12) != 0 ? 0 : 8;
        return (vertices.getFloat(first + 12 + axis) > 0)
                == (faceCoordinateInBlock(vertices, first, axis) > 0.5f);
    }

    private static float faceCoordinateInBlock(ByteBuffer vertices, int first, int axis) {
        float coordinate = 0;
        for (int corner = 0; corner < 4; corner++) coordinate += vertices.getFloat(first + corner * STRIDE + axis);
        coordinate *= 0.25f;
        return coordinate - MathHelper.floor_float(coordinate);
    }

    /**
     * Strips inverted inner-facing quads inset from integer block boundaries (such as TecTech
     * {@code RenderDoubleSidedGlass} backfaces at {@code 0.001}/{@code 0.999}) so volumetric
     * physical glass keeps only its single outward-wound watertight shell.
     */
    static int retainOutwardCubeFaces(ByteBuffer vertices, int count) {
        int write = 0;
        var source = vertices.duplicate();
        for (int first = 0; first < count * STRIDE; first += QUAD_BYTES) {
            if (isInsetDoubleSidedFace(vertices, first)) continue;
            if (write != first) vertices.put(write, source, first, QUAD_BYTES);
            write += QUAD_BYTES;
        }
        vertices.limit(write);
        return write / STRIDE;
    }

    private static boolean isInsetDoubleSidedFace(ByteBuffer vertices, int first) {
        for (int axis = 0; axis < 3; axis++) {
            float normal = vertices.getFloat(first + 12 + axis * Float.BYTES);
            if (Math.abs(normal) < 0.99f) continue;
            float coord = 0f;
            for (int corner = 0; corner < 4; corner++) {
                coord += vertices.getFloat(first + corner * STRIDE + axis * Float.BYTES);
            }
            coord *= 0.25f;
            float frac = coord - MathHelper.floor_float(coord);
            // RenderDoubleSidedGlass places reversed inner faces at frac=0.001 (normal>0) or frac=0.999 (normal<0).
            if (normal > 0f && frac > 0.0004f && frac < 0.01f) return true;
            if (normal < 0f && frac > 0.99f && frac < 0.9996f) return true;
            return false;
        }
        return false;
    }

    /**
     * Insets exterior faces that still lie flush on integer block planes inward by {@code inset}
     * along their normal so coplanar opaque frame strips (such as AE2 {@code GlassFrame}) rendered
     * in {@code CUTOUT} stay cleanly in front of the dielectric surface without z-fighting.
     * Faces already inset by {@link com.nvidia.rtxremix.core.TranslucentMediaBoundary} are left untouched.
     */
    static void insetFlushCubeFaces(ByteBuffer vertices, int count, float inset) {
        for (int first = 0; first < count * STRIDE; first += QUAD_BYTES) {
            for (int axis = 0; axis < 3; axis++) {
                float normal = vertices.getFloat(first + 12 + axis * Float.BYTES);
                if (Math.abs(normal) < 0.99f) continue;
                int byteAxis = axis * Float.BYTES;
                float coord = 0f;
                for (int corner = 0; corner < 4; corner++) {
                    coord += vertices.getFloat(first + corner * STRIDE + byteAxis);
                }
                coord *= 0.25f;
                if (Math.abs(coord - Math.round(coord)) < 1e-4f) {
                    float shift = -Math.copySign(inset, normal);
                    for (int corner = 0; corner < 4; corner++) {
                        int offset = first + corner * STRIDE + byteAxis;
                        vertices.putFloat(offset, vertices.getFloat(offset) + shift);
                    }
                }
                break;
            }
        }
    }

    static int removeIdenticalQuads(ByteBuffer vertices, int count) {
        int quads = count / 4;
        var seen = new HashSet<ByteBuffer>();
        var retained = new BitSet(quads);
        // Inspect the original data before compacting it. Different textures or vertex colors are ordered overlays.
        for (int quad = 0; quad < quads; quad++) {
            if (seen.add(vertices.slice(quad * QUAD_BYTES, QUAD_BYTES))) retained.set(quad);
        }
        if (retained.cardinality() == quads) return count;
        var source = vertices.duplicate();
        int write = 0;
        for (int quad = retained.nextSetBit(0); quad >= 0; quad = retained.nextSetBit(quad + 1)) {
            int first = quad * QUAD_BYTES;
            if (first != write) vertices.put(write, source, first, QUAD_BYTES);
            write += QUAD_BYTES;
        }
        vertices.limit(write);
        return write / STRIDE;
    }

    static void separate(ByteBuffer vertices, int count) {
        var layers = new HashMap<Face, Integer>();
        for (int first = 0; first < count * STRIDE; first += 4 * STRIDE) {
            Face face = face(vertices, first);
            if (face == null) continue;
            int layer = layers.merge(face, 1, Integer::sum) - 1;
            if (layer == 0) continue;
            offsetFace(vertices, first, face, layer);
        }
    }

    private static void offsetFace(ByteBuffer vertices, int first, Face face, int layer) {
        int axis = (Math.abs(face.direction()) - 1) * Float.BYTES;
        float bias = Math.copySign(Math.min(layer, 8) * LAYER_STEP, face.direction());
        for (int vertex = first; vertex < first + QUAD_BYTES; vertex += STRIDE) {
            vertices.putFloat(vertex + axis, vertices.getFloat(vertex + axis) + bias);
        }
    }

    static void collectLamps(ByteBuffer vertices, int count, AtlasMaterials atlas,
            TerrainSection section, List<BlockLights.Source> sources) {
        for (int first = 0; first < count * STRIDE; first += 4 * STRIDE) {
            int opposite = first + 2 * STRIDE;
            var sprite = atlas.lampSpriteAt(0.5f * (vertices.getFloat(first + 24) + vertices.getFloat(opposite + 24)),
                    0.5f * (vertices.getFloat(first + 28) + vertices.getFloat(opposite + 28)));
            if (sprite == null) continue;
            if (sprite.heatingCoil()) offsetCoilForeground(vertices, first);
            if (sprite.lamps().isEmpty()) continue;
            int second = first + STRIDE, fourth = first + 3 * STRIDE;
            float u = vertices.getFloat(first + 24), v = vertices.getFloat(first + 28);
            float du = vertices.getFloat(second + 24) - u, dv = vertices.getFloat(second + 28) - v;
            float eu = vertices.getFloat(fourth + 24) - u, ev = vertices.getFloat(fourth + 28) - v;
            float determinant = du * ev - dv * eu;
            if (Math.abs(determinant) < 1e-12f) continue;
            var origin = position(vertices, first);
            var edgeA = position(vertices, second).sub(origin);
            var edgeB = position(vertices, fourth).sub(origin);
            var directionU = new Vector3f(edgeA).mul(ev).fma(-dv, edgeB).div(determinant);
            var directionV = new Vector3f(edgeB).mul(du).fma(-eu, edgeA).div(determinant);
            var outward = position(vertices, first + 12);
            float metersPerU = directionU.length();
            float metersPerV = directionV.length();
            if (metersPerU < 1e-5f || metersPerV < 1e-5f) continue;
            directionU.normalize();
            // Build an orthonormal basis in the panel plane. The face normal controls which side emits.
            outward.cross(directionU, directionV).normalize();
            for (var measured : sprite.lamps()) {
                var lamp = sprite.heatingCoil() ? clipCoilLamp(vertices, first, measured) : measured;
                if (lamp == null) continue;
                float a = ((lamp.u() - u) * ev - (lamp.v() - v) * eu) / determinant;
                float b = (du * (lamp.v() - v) - dv * (lamp.u() - u)) / determinant;
                if (a < 0 || a > 1 || b < 0 || b > 1) continue;
                var center = new Vector3f(origin).fma(a, edgeA).fma(b, edgeB).fma(0.008f, outward);
                var source = new BlockLights.Lamp(section.x() + (double) center.x, section.y() + (double) center.y,
                        section.z() + (double) center.z,
                        lamp.width() * metersPerU, lamp.height() * metersPerV, directionU, directionV, outward,
                        lamp.red(), lamp.green(), lamp.blue()).source();
                if (!sources.contains(source)) sources.add(source);
            }
        }
    }

    private static void offsetCoilForeground(ByteBuffer vertices, int first) {
        // The foreground may be in a different terrain buffer from its coplanar casing.
        for (int axis = 0; axis < 3 * Float.BYTES; axis += Float.BYTES) {
            float bias = 0.001f * vertices.getFloat(first + 12 + axis);
            for (int vertex = first; vertex < first + 4 * STRIDE; vertex += STRIDE) {
                vertices.putFloat(vertex + axis, vertices.getFloat(vertex + axis) + bias);
            }
        }
    }

    static AtlasMaterials.IndicatorLamp clipCoilLamp(ByteBuffer vertices, int first, AtlasMaterials.IndicatorLamp lamp) {
        float minU = Float.POSITIVE_INFINITY, minV = Float.POSITIVE_INFINITY;
        float maxU = Float.NEGATIVE_INFINITY, maxV = Float.NEGATIVE_INFINITY;
        for (int vertex = first; vertex < first + 4 * STRIDE; vertex += STRIDE) {
            float u = vertices.getFloat(vertex + 24), v = vertices.getFloat(vertex + 28);
            minU = Math.min(minU, u);
            minV = Math.min(minV, v);
            maxU = Math.max(maxU, u);
            maxV = Math.max(maxV, v);
        }
        float left = Math.max(minU, lamp.u() - lamp.width() / 2), right = Math.min(maxU, lamp.u() + lamp.width() / 2);
        float top = Math.max(minV, lamp.v() - lamp.height() / 2), bottom = Math.min(maxV, lamp.v() + lamp.height() / 2);
        if (left >= right || top >= bottom) return null;
        return new AtlasMaterials.IndicatorLamp((left + right) / 2, (top + bottom) / 2, right - left, bottom - top,
                lamp.red(), lamp.green(), lamp.blue());
    }

    private static Vector3f position(ByteBuffer vertices, int offset) {
        return new Vector3f(vertices.getFloat(offset), vertices.getFloat(offset + 4), vertices.getFloat(offset + 8));
    }

    private static Face face(ByteBuffer vertices, int first) {
        for (int axis = 0; axis < 3; axis++) {
            float normal = vertices.getFloat(first + 12 + axis * Float.BYTES);
            if (Math.abs(normal) < 0.9999f) continue;
            int a = ((axis + 1) % 3) * Float.BYTES;
            int b = ((axis + 2) % 3) * Float.BYTES;
            int minimumA = Integer.MAX_VALUE, minimumB = Integer.MAX_VALUE;
            int maximumA = Integer.MIN_VALUE, maximumB = Integer.MIN_VALUE;
            for (int vertex = first; vertex < first + 4 * STRIDE; vertex += STRIDE) {
                int firstCoord = grid(vertices.getFloat(vertex + a));
                int secondCoord = grid(vertices.getFloat(vertex + b));
                minimumA = Math.min(minimumA, firstCoord);
                maximumA = Math.max(maximumA, firstCoord);
                minimumB = Math.min(minimumB, secondCoord);
                maximumB = Math.max(maximumB, secondCoord);
            }
            return new Face(normal > 0 ? axis + 1 : -axis - 1,
                    grid(vertices.getFloat(first + axis * Float.BYTES)), minimumA, minimumB, maximumA, maximumB);
        }
        return null;
    }

    private static int grid(float position) {
        return Math.round(position * 4096);
    }

    private static boolean overlapsAny(Map<PlaneKey, List<Face>> bases, Face candidate) {
        if (bases == null) return false;
        int owner = faceOwner(candidate);
        if (owner < 0) return false;
        var list = bases.get(new PlaneKey(owner, candidate.direction(), candidate.plane()));
        if (list == null) return false;
        for (var base : list) {
            if (candidate.minimumA() < base.maximumA() && base.minimumA() < candidate.maximumA()
                    && candidate.minimumB() < base.maximumB() && base.minimumB() < candidate.maximumB()) {
                return true;
            }
        }
        return false;
    }

    private record PlaneKey(int owner, int direction, int plane) {}

    record Face(int direction, int plane, int minimumA, int minimumB, int maximumA, int maximumB) {}
}
