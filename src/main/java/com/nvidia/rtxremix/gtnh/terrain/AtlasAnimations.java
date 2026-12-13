package com.nvidia.rtxremix.gtnh.terrain;

import com.gtnewhorizons.angelica.glsm.GLSMQueries;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteOrder;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D;
import static org.lwjgl.opengl.GL11C.glGetInteger;

/** Copies the texels submitted by legacy animated sprites into the Remix block atlas. */
@Lwjgl3Aware
final class AtlasAnimations {
    private static final int CELL = 32;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private final RemixAPI api;
    private final Map<Long, Region> pending = new LinkedHashMap<>();
    private final BitSet inUse = new BitSet();
    private long texture;
    private int albedoFormat;
    private long emission;
    private Map<Long, AtlasMaterials.IndicatorTile> indicators = Map.of();
    private int atlas;
    private int width;
    private int height;
    private int targetWidth;
    private int targetHeight;
    private int columns;
    private int pendingBytes;
    private long updates;
    private boolean failed;

    AtlasAnimations(RemixAPI api) {
        this.api = api;
    }

    void bind(int atlas, long texture, int width, int height, int albedoFormat, AtlasMaterials materials) {
        bind(atlas, texture, width, height, width, height, albedoFormat, materials);
    }

    void bind(int atlas, long texture, int width, int height, int targetWidth, int targetHeight,
            int albedoFormat, AtlasMaterials materials) {
        invalidate();
        this.atlas = atlas;
        this.texture = texture;
        this.albedoFormat = albedoFormat;
        emission = materials.emission();
        indicators = materials.animatedIndicators();
        this.width = width;
        this.height = height;
        this.targetWidth = targetWidth;
        this.targetHeight = targetHeight;
        columns = (width + CELL - 1) / CELL;
        failed = false;
    }

    void record(int[] argb, int width, int height, int x, int y) {
        if (texture == 0 || failed || argb == null || width <= 0 || height <= 0
                || x < 0 || y < 0 || x > this.width - width || y > this.height - height) return;
        long pixels = (long) width * height;
        if (pixels > argb.length || pixels > MAX_BYTES / Integer.BYTES || !containsUsedCell(x, y, width, height)) return;
        int bound = RemixClient.angelicaLoaded()
                ? GLSMQueries.glGetInteger(GL_TEXTURE_BINDING_2D)
                : glGetInteger(GL_TEXTURE_BINDING_2D);
        if (bound != atlas) return;
        long key = AtlasMaterials.tileKey(x, y);
        Region previous = pending.get(key);
        int previousBytes = previous == null ? 0 : previous.argb().length * Integer.BYTES;
        int bytes = (int) pixels * Integer.BYTES;
        if (pendingBytes - previousBytes + bytes > MAX_BYTES) return;
        pending.put(key, new Region(x, y, width, height, Arrays.copyOf(argb, (int) pixels)));
        pendingBytes += bytes - previousBytes;
    }

    void collectCells(ByteBuffer vertices, int count, BitSet cells) {
        for (int vertex = 0; vertex < count; vertex++) {
            int offset = vertex * HardcodedVertex.STRIDE;
            float u = vertices.getFloat(offset + 24);
            float v = vertices.getFloat(offset + 28);
            if (u >= 0 && u <= 1 && v >= 0 && v <= 1) {
                int x = Math.min(width - 1, (int) (u * width)) / CELL;
                int y = Math.min(height - 1, (int) (v * height)) / CELL;
                cells.set(y * columns + x);
            }
        }
    }

    private static final int[] EMPTY_CELLS = new int[0];

    static int[] compact(BitSet cells) {
        int count = cells.cardinality();
        if (count == 0) return EMPTY_CELLS;
        int[] compacted = new int[count];
        int i = 0;
        for (int bit = cells.nextSetBit(0); bit >= 0; bit = cells.nextSetBit(bit + 1)) {
            compacted[i++] = bit;
        }
        return compacted;
    }

    void beginFrame() { inUse.clear(); }

    void use(BitSet cells) { inUse.or(cells); }

    void use(int[] cells) {
        for (int cell : cells) inUse.set(cell);
    }

    private boolean containsUsedCell(int x, int y, int width, int height) {
        int lastColumn = (x + width - 1) / CELL;
        int lastRow = (y + height - 1) / CELL;
        for (int row = y / CELL; row <= lastRow; row++) {
            int used = inUse.nextSetBit(row * columns + x / CELL);
            if (used >= 0 && used <= row * columns + lastColumn) return true;
        }
        return false;
    }

    void flush() {
        if (pending.isEmpty()) return;
        var pixels = MemoryUtil.memAlloc(pendingBytes);
        ByteBuffer indicatorPixels = null;
        try {
            var patches = new ArrayList<TexturePatch>(pending.size());
            var emissivePatches = new ArrayList<TexturePatch>();
            int offset = 0;
            int emissionOffset = 0;
            for (var item : pending.entrySet()) {
                var region = item.getValue();
                int dstX = (int) ((long) region.x() * targetWidth / width);
                int dstY = (int) ((long) region.y() * targetHeight / height);
                int dstWidth = targetWidth == width ? region.width()
                        : Math.max(1, (int) ((long) (region.x() + region.width()) * targetWidth / width) - dstX);
                int dstHeight = targetHeight == height ? region.height()
                        : Math.max(1, (int) ((long) (region.y() + region.height()) * targetHeight / height) - dstY);
                int bytes = dstWidth * dstHeight * Integer.BYTES;
                var patch = new TexturePatch();
                patch.dstX = dstX;
                patch.dstY = dstY;
                patch.width = dstWidth;
                patch.height = dstHeight;
                patch.format = albedoFormat;
                patch.rowPitch = dstWidth * Integer.BYTES;
                patch.pixelData = pixels.slice(offset, bytes).order(ByteOrder.LITTLE_ENDIAN);
                if (dstWidth == region.width() && dstHeight == region.height()) {
                    for (int argb : region.argb()) {
                        // The atlas was created from RGBA bytes. Vanilla submits packed ARGB pixels.
                        patch.pixelData.putInt(Integer.reverseBytes(Integer.rotateLeft(argb, 8)));
                    }
                } else {
                    for (int y = 0; y < dstHeight; y++) {
                        int srcRow = y * region.height() / dstHeight * region.width();
                        for (int x = 0; x < dstWidth; x++) {
                            int argb = region.argb()[srcRow + x * region.width() / dstWidth];
                            patch.pixelData.putInt(Integer.reverseBytes(Integer.rotateLeft(argb, 8)));
                        }
                    }
                }
                patch.pixelData.flip();
                patches.add(patch);
                offset += bytes;
                var indicator = emission == 0 ? null : indicators.get(item.getKey());
                if (indicator != null && region.width() == indicator.sourceWidth() && region.height() == indicator.sourceHeight()) {
                    if (indicatorPixels == null) indicatorPixels = MemoryUtil.memAlloc(pendingBytes);
                    int emissionBytes = indicator.width() * indicator.height() * Integer.BYTES;
                    var emissivePatch = indicatorPatch(region, indicator, indicatorPixels.slice(emissionOffset, emissionBytes));
                    emissivePatches.add(emissivePatch);
                    emissionOffset += emissionBytes;
                }
            }
            var entry = new TextureBatchEntry();
            entry.handle = texture;
            entry.patches = patches.toArray(TexturePatch[]::new);
            var update = new TexturePatchInfo();
            update.entries = new TextureBatchEntry[]{entry};
            if (!emissivePatches.isEmpty()) {
                var emissiveEntry = new TextureBatchEntry();
                emissiveEntry.handle = emission;
                emissiveEntry.patches = emissivePatches.toArray(TexturePatch[]::new);
                update.entries = new TextureBatchEntry[]{entry, emissiveEntry};
            }
            api.updateTextureFromMemory(update);
            if (updates == 0) LogManager.getLogger("RTXRemixGTNH").info("RTX Remix updated animated block atlas texels.");
            updates += patches.size();
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            LogManager.getLogger("RTXRemixGTNH").warn("RTX Remix block atlas updates are unavailable.", error);
        } finally {
            MemoryUtil.memFree(pixels);
            MemoryUtil.memFree(indicatorPixels);
            pending.clear();
            pendingBytes = 0;
        }
    }

    private static TexturePatch indicatorPatch(Region region, AtlasMaterials.IndicatorTile tile, ByteBuffer pixels) {
        var patch = new TexturePatch();
        patch.dstX = tile.x();
        patch.dstY = tile.y();
        patch.width = tile.width();
        patch.height = tile.height();
        patch.format = TextureFormat.RGBA8_SRGB;
        patch.rowPitch = tile.width() * Integer.BYTES;
        patch.pixelData = pixels;
        for (int y = 0; y < tile.height(); y++) {
            int sourceRow = y * region.height() / tile.height() * region.width();
            for (int x = 0; x < tile.width(); x++) {
                int sourceX = x * region.width() / tile.width();
                AtlasMaterials.writeAnimatedIndicator(pixels, region.argb()[sourceRow + sourceX], tile.mask(),
                        x, y, tile.width(), tile.height());
            }
        }
        pixels.flip();
        return patch;
    }

    void invalidate() {
        texture = 0;
        emission = 0;
        indicators = Map.of();
        pending.clear();
        inUse.clear();
        pendingBytes = 0;
        updates = 0;
    }

    long updatedRegions() { return updates; }

    private record Region(int x, int y, int width, int height, int[] argb) {}
}
