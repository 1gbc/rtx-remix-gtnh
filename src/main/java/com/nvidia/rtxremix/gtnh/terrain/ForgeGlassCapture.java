package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentCapture.SpriteBounds;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import net.minecraft.block.Block;
import net.minecraft.util.IIcon;

import java.util.ArrayList;
import java.util.List;

/**
 * Validates Forge Tessellator quad ranges for industrial glass blocks so resource-pack
 * replacements capture cleanly while unknown UVs or incomplete captures preserve host drawing.
 */
public final class ForgeGlassCapture {
    private static final int FORGE_QUADS_PRIMITIVE = 7;
    private static final int INTS_PER_VERTEX = 8;
    private static final int INTS_PER_QUAD = 32;

    public enum Status {
        /** Captured into the native RTX glass layer. */
        CAPTURED,
        /** Block emitted no faces (e.g. completely surrounded by identical glass); no fallback needed. */
        EMPTY,
        /** Well-formed quads fell back to host rendering (unknown UV, opt-out, or unsupported control block). */
        HOST_FALLBACK,
        /** Malformed or non-quad capture; caller must mark the section pass incomplete for host fallback. */
        INCOMPLETE_CAPTURE
    }

    public record Decision(Status status, Layer layer, boolean restoreAlbedo) {
        public boolean recordRange() {
            return status == Status.CAPTURED || (status == Status.HOST_FALLBACK && layer == Layer.HOST_CUTOUT);
        }
    }

    private ForgeGlassCapture() {}

    /**
     * Classifies a Forge Pass 0 industrial clear-glass draw ({@code IC2:blockAlloyGlass}).
     */
    public static Decision classifyPass0(TerrainOptics optics, boolean physicalGlass, boolean hasOverrideTexture,
            Block block, int meta, int[] raw, int start, int end, int primitive, boolean hasTexture) {
        if (end < start) return new Decision(Status.INCOMPLETE_CAPTURE, Layer.HOST_CUTOUT, false);
        var layer = physicalGlass && !hasOverrideTexture ? optics.glassLayer(block, meta) : Layer.HOST_CUTOUT;
        if (layer == null || !layer.isClearGlass()) {
            boolean aligned = start % INTS_PER_QUAD == 0 && end % INTS_PER_QUAD == 0;
            return new Decision(aligned ? Status.HOST_FALLBACK : Status.INCOMPLETE_CAPTURE, Layer.HOST_CUTOUT, false);
        }
        if (end == start) return new Decision(Status.EMPTY, layer, false);
        if (!isWellFormedQuadRange(raw, start, end, primitive, hasTexture)) {
            return new Decision(Status.INCOMPLETE_CAPTURE, Layer.HOST_CUTOUT, false);
        }
        if (!matchesBlockSprites(raw, start, end, block, meta, layer.isInsetClearGlass())) {
            return new Decision(Status.HOST_FALLBACK, Layer.HOST_CUTOUT, false);
        }
        return new Decision(Status.CAPTURED, layer, optics.usesDiffuseLayer(layer));
    }

    /**
     * Classifies a Forge Pass 1 industrial translucent-glass draw ({@code bartworks:BW_TieredGlass},
     * {@code bartworks:BW_ExtraGlass}, and fallback controls such as {@code gregtech:gt.blockglass1@6/10}).
     */
    public static Decision classifyPass1(TerrainOptics optics, boolean physicalGlass, boolean hasOverrideTexture,
            Block block, int meta, int[] raw, int start, int end, int primitive, boolean hasTexture) {
        if (end < start) return new Decision(Status.INCOMPLETE_CAPTURE, null, false);
        var layer = physicalGlass && !hasOverrideTexture ? optics.glassLayer(block, meta) : null;
        if (layer == null || !layer.isGlass()) {
            return new Decision(Status.HOST_FALLBACK, null, false);
        }
        if (end == start) return new Decision(Status.EMPTY, layer, false);
        if (!isWellFormedQuadRange(raw, start, end, primitive, hasTexture)) {
            return new Decision(Status.INCOMPLETE_CAPTURE, null, false);
        }
        if (!matchesBlockSprites(raw, start, end, block, meta)) {
            return new Decision(Status.HOST_FALLBACK, null, false);
        }
        return new Decision(Status.CAPTURED, layer, optics.usesDiffuseLayer(layer));
    }

    public static boolean isWellFormedQuadRange(int[] raw, int start, int end, int primitive, boolean hasTexture) {
        return raw != null && primitive == FORGE_QUADS_PRIMITIVE && hasTexture
                && start >= 0 && end > start && end <= raw.length
                && start % INTS_PER_QUAD == 0 && end % INTS_PER_QUAD == 0;
    }

    public static boolean matchesBlockSprites(int[] raw, int start, int end, Block block, int meta) {
        return matchesBlockSprites(raw, start, end, block, meta, false);
    }

    static boolean matchesBlockSprites(int[] raw, int start, int end, Block block, int meta, boolean allowAe2Frame) {
        if (block == null || raw == null || end <= start || end > raw.length
                || start % INTS_PER_QUAD != 0 || end % INTS_PER_QUAD != 0) {
            return false;
        }
        var sprites = blockSprites(block, meta);
        var frame = allowAe2Frame ? SpriteBounds.of(ModGlassSprites.ae2FrameIcon(block)) : null;
        if (sprites.isEmpty()) return false;
        for (int quad = start; quad < end; quad += INTS_PER_QUAD) {
            if (!matchesAny(raw, quad, sprites) && (frame == null || !matchesSprite(raw, quad, frame))) return false;
        }
        return true;
    }

    public static boolean isAe2FrameQuad(int[] raw, int quadStart, Block block) {
        if (block == null || raw == null || quadStart < 0 || quadStart + INTS_PER_QUAD > raw.length) return false;
        var frame = SpriteBounds.of(ModGlassSprites.ae2FrameIcon(block));
        return frame != null && matchesSprite(raw, quadStart, frame);
    }

    private static List<SpriteBounds> blockSprites(Block block, int meta) {
        var icons = new ArrayList<IIcon>(6);
        for (int side = 0; side < 6; side++) {
            var icon = block.getIcon(side, meta);
            if (icon != null) icons.add(icon);
        }
        TinkersGlassSprites.append(block, meta, icons);
        ModGlassSprites.append(block, meta, icons);
        var sprites = new ArrayList<SpriteBounds>(icons.size());
        for (var icon : icons) {
            var bounds = SpriteBounds.of(icon);
            if (bounds != null && !sprites.contains(bounds)) sprites.add(bounds);
        }
        return sprites;
    }

    private static boolean matchesAny(int[] raw, int quadStart, List<SpriteBounds> sprites) {
        for (var sprite : sprites) {
            if (matchesSprite(raw, quadStart, sprite)) return true;
        }
        return false;
    }

    private static boolean matchesSprite(int[] raw, int quadStart, SpriteBounds sprite) {
        for (int v = 0; v < 4; v++) {
            int base = quadStart + v * INTS_PER_VERTEX;
            float u = Float.intBitsToFloat(raw[base + 3]);
            float tv = Float.intBitsToFloat(raw[base + 4]);
            if (!sprite.contains(u, tv)) return false;
        }
        return true;
    }
}
