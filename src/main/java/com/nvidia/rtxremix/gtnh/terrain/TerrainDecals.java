package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import net.minecraft.util.IIcon;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/** Finds legacy coplanar terrain decals before converting host vertex data. */
final class TerrainDecals {
    private TerrainDecals() {}

    static List<TerrainSurface> split(List<TerrainSurface> sources, IIcon base, IIcon overlay) {
        return split(sources, base, overlay, null);
    }

    static List<TerrainSurface> split(List<TerrainSurface> sources, IIcon base, IIcon overlay, SpriteLookup sprites) {
        return splitCaptured(sources, Bounds.of(base), Bounds.of(overlay), sprites);
    }

    record Bounds(float minU, float maxU, float minV, float maxV) {
        static Bounds of(IIcon icon) {
            return icon == null ? null : new Bounds(icon.getMinU(), icon.getMaxU(), icon.getMinV(), icon.getMaxV());
        }
    }

    static List<TerrainSurface> splitCaptured(List<TerrainSurface> sources, Bounds base, Bounds overlay, SpriteLookup sprites) {
        boolean grass = base != null && overlay != null;
        if (!grass && sprites == null) return sources;
        var grassBases = new HashSet<Face>();
        var overlays = new HashMap<Face, Boolean>();
        var corners = new Vector3f[]{new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f()};
        var batches = new Batch[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            var source = sources.get(i);
            if (!canHaveDecals(source)) continue;
            var batch = batches[i] = new Batch(source);
            for (int quad = 0; quad < batch.quads; quad++) {
                int offset = quad * batch.quadBytes;
                if (grass && usesSprite(batch.bytes, batch.format, offset, base)) {
                    var face = face(batch.bytes, batch.format, offset, corners);
                    if (face != null) grassBases.add(face);
                }
                if (sprites == null) continue;
                var sprite = spriteAt(batch.bytes, batch.format, offset, sprites);
                if (sprite == null) continue;
                if (!sprite.overlay()) {
                    if (batch.bases == null) batch.bases = new AtlasMaterials.DecalSprite[batch.quads];
                    batch.bases[quad] = sprite;
                } else if (usesSprite(batch.bytes, batch.format, offset, sprite.bounds())) {
                    var face = face(batch.bytes, batch.format, offset, corners);
                    if (face == null) continue;
                    if (batch.overlays == null) batch.overlays = new Face[batch.quads];
                    batch.overlays[quad] = face;
                    overlays.put(face, false);
                }
            }
        }
        boolean matched = !overlays.isEmpty() && matchBases(batches, overlays, corners);
        if (grassBases.isEmpty() && !matched) return sources;

        var result = new ArrayList<TerrainSurface>(sources.size());
        for (int i = 0; i < sources.size(); i++) {
            var source = sources.get(i);
            var batch = batches[i];
            if (batch == null || (grassBases.isEmpty() && batch.overlays == null)) {
                result.add(source);
                continue;
            }
            var format = batch.format;
            int quadBytes = batch.quadBytes;
            int quads = batch.quads;
            var decals = new BitSet();
            for (int quad = 0; quad < quads; quad++) {
                int offset = quad * quadBytes;
                boolean grassDecal = !grassBases.isEmpty() && usesSprite(batch.bytes, format, offset, overlay)
                        && grassBases.contains(face(batch.bytes, format, offset, corners));
                boolean spriteDecal = matched && batch.overlays != null && batch.overlays[quad] != null
                        && overlays.get(batch.overlays[quad]);
                if (grassDecal || spriteDecal) decals.set(quad);
            }
            int count = decals.cardinality();
            if (count == 0) {
                result.add(source);
                continue;
            }
            if (count == quads) {
                result.add(new TerrainSurface(format, TerrainScene.Layer.DECAL, source.data()));
                continue;
            }
            byte[] retained = new byte[(quads - count) * quadBytes];
            byte[] separated = new byte[count * quadBytes];
            int retainedOffset = 0, decalOffset = 0;
            for (int quad = 0; quad < quads; quad++) {
                if (decals.get(quad)) {
                    System.arraycopy(source.data(), quad * quadBytes, separated, decalOffset, quadBytes);
                    decalOffset += quadBytes;
                } else {
                    System.arraycopy(source.data(), quad * quadBytes, retained, retainedOffset, quadBytes);
                    retainedOffset += quadBytes;
                }
            }
            result.add(new TerrainSurface(format, source.layer(), retained, false, source.media()));
            result.add(new TerrainSurface(format, TerrainScene.Layer.DECAL, separated));
        }
        return result;
    }

    // A base can arrive after its overlay in another capture batch. Stage sprite references only for this split.
    private static final class Batch {
        final ByteBuffer bytes;
        final TerrainVertexFormat format;
        final int quadBytes;
        final int quads;
        AtlasMaterials.DecalSprite[] bases;
        Face[] overlays;

        Batch(TerrainSurface source) {
            bytes = ByteBuffer.wrap(source.data()).order(ByteOrder.LITTLE_ENDIAN);
            format = source.format();
            quadBytes = 4 * format.stride;
            if (bytes.limit() % quadBytes != 0) throw new IllegalArgumentException("Incomplete terrain quad");
            quads = bytes.limit() / quadBytes;
        }
    }

    private static boolean matchBases(Batch[] batches, HashMap<Face, Boolean> overlays, Vector3f[] corners) {
        boolean matched = false;
        for (var batch : batches) {
            if (batch == null || batch.bases == null) continue;
            for (int quad = 0; quad < batch.quads; quad++) {
                var sprite = batch.bases[quad];
                int offset = quad * batch.quadBytes;
                if (sprite == null || !usesSprite(batch.bytes, batch.format, offset, sprite.bounds())) continue;
                var face = face(batch.bytes, batch.format, offset, corners);
                if (face != null && overlays.replace(face, true) != null) matched = true;
            }
        }
        return matched;
    }

    private static AtlasMaterials.DecalSprite spriteAt(ByteBuffer bytes, TerrainVertexFormat format, int first,
            SpriteLookup sprites) {
        int opposite = first + 2 * format.stride;
        return sprites.at((format.readUv(bytes, first, 0) + format.readUv(bytes, opposite, 0)) * 0.5f,
                (format.readUv(bytes, first, 1) + format.readUv(bytes, opposite, 1)) * 0.5f);
    }

    private static boolean canHaveDecals(TerrainSurface source) {
        return !source.prepared() && (source.layer() == TerrainScene.Layer.SOLID
                || source.layer() == TerrainScene.Layer.CUTOUT || source.layer() == TerrainScene.Layer.GRASS_BLOCK
                || source.layer() == TerrainScene.Layer.MACHINE);
    }

    private static boolean usesSprite(ByteBuffer bytes, TerrainVertexFormat format, int offset, Bounds icon) {
        float tolerance = format == TerrainVertexFormat.COMPACT ? 1f / 131072 : 0f;
        for (int i = 0; i < 4; i++) {
            int vertex = offset + i * format.stride;
            float u = format.readUv(bytes, vertex, 0), v = format.readUv(bytes, vertex, 1);
            if (!(u >= icon.minU() - tolerance && u <= icon.maxU() + tolerance
                    && v >= icon.minV() - tolerance && v <= icon.maxV() + tolerance)) return false;
        }
        return true;
    }

    private static Face face(ByteBuffer bytes, TerrainVertexFormat format, int offset, Vector3f[] corners) {
        for (int i = 0; i < corners.length; i++) format.readPosition(bytes, offset + i * format.stride, corners[i]);
        // Grass, GregTech ores, and GregTech hatch overlays use axis-aligned quads with the same bounds as the base.
        for (int axis = 0; axis <= 2; axis++) {
            float plane = corners[0].get(axis);
            if (plane != corners[1].get(axis) || plane != corners[2].get(axis)
                    || plane != corners[3].get(axis)) continue;
            int a = (axis + 1) % 3, b = (axis + 2) % 3;
            float minA = Float.POSITIVE_INFINITY, maxA = Float.NEGATIVE_INFINITY;
            float minB = Float.POSITIVE_INFINITY, maxB = Float.NEGATIVE_INFINITY;
            for (var corner : corners) {
                minA = Math.min(minA, corner.get(a));
                maxA = Math.max(maxA, corner.get(a));
                minB = Math.min(minB, corner.get(b));
                maxB = Math.max(maxB, corner.get(b));
            }
            if (!(maxA > minA && maxB > minB)) return null;
            float area = (corners[1].get(a) - corners[0].get(a)) * (corners[2].get(b) - corners[0].get(b))
                    - (corners[2].get(a) - corners[0].get(a)) * (corners[1].get(b) - corners[0].get(b));
            if (area == 0) return null;
            return new Face(area > 0 ? axis + 1 : -axis - 1,
                    plane + 0.0f, minA + 0.0f, maxA + 0.0f, minB + 0.0f, maxB + 0.0f);
        }
        return null;
    }

    static void writeBounds(ByteBuffer vertices, int count, IIcon icon) {
        writeBounds(vertices, count, icon, (u, v) -> null);
    }

    static void writeBounds(ByteBuffer vertices, int count, IIcon grass, SpriteLookup sprites) {
        int stride = HardcodedVertex.STRIDE;
        for (int first = 0; first < count * stride; first += 4 * stride) {
            int opposite = first + 2 * stride;
            var sprite = sprites.at((vertices.getFloat(first + 24) + vertices.getFloat(opposite + 24)) * 0.5f,
                    (vertices.getFloat(first + 28) + vertices.getFloat(opposite + 28)) * 0.5f);
            IIcon icon = sprite != null && sprite.overlay() ? sprite.icon() : grass;
            if (icon == null) continue;
            int min = HardcodedVertex.packHalf2x16(icon.getMinU(), icon.getMinV());
            int max = HardcodedVertex.packHalf2x16(icon.getMaxU(), icon.getMaxV());
            for (int offset = first; offset < first + 4 * stride; offset += stride) {
                vertices.putInt(offset + 36, min).putInt(offset + 40, max);
            }
        }
    }

    interface SpriteLookup {
        AtlasMaterials.DecalSprite at(float u, float v);
    }

    private record Face(int direction, float plane, float minA, float maxA, float minB, float maxB) {
        @Override
        public int hashCode() {
            // Block-aligned floats share many low zero bits. Spread the coordinates before the map masks them.
            int hash = mix(direction, plane);
            hash = mix(hash, minA);
            hash = mix(hash, maxA);
            hash = mix(hash, minB);
            return mix(hash, maxB);
        }

        private static int mix(int hash, float value) {
            return Integer.rotateLeft(hash, 7) * 31 ^ Float.hashCode(value);
        }
    }
}
