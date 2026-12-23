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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntFunction;

import static org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D;
import static org.lwjgl.opengl.GL11C.glGetInteger;

/** Copies the texels submitted by legacy animated sprites into the Remix block atlas. */
@Lwjgl3Aware
final class AtlasAnimations {
    private static final int CELL = 32;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MIN_SCRATCH_BYTES = 16 * 1024;
    private final Consumer<TexturePatchInfo> uploader;
    private final IntFunction<ByteBuffer> allocator;
    private final Consumer<ByteBuffer> freer;
    private final Map<Long, Region> pending = new LinkedHashMap<>();
    private final HashMap<Long, TileFingerprint> lastUploaded = new HashMap<>();
    final AtlasCellUsage usage = new AtlasCellUsage();
    private ByteBuffer pixelScratch;
    private ByteBuffer indicatorScratch;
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
    private long skippedDuplicateUpdates;
    private boolean failed;

    AtlasAnimations(RemixAPI api) {
        this(api::updateTextureFromMemory, MemoryUtil::memAlloc, MemoryUtil::memFree);
    }

    AtlasAnimations(Consumer<TexturePatchInfo> uploader, IntFunction<ByteBuffer> allocator, Consumer<ByteBuffer> freer) {
        this.uploader = uploader;
        this.allocator = allocator;
        this.freer = freer;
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
        emission = materials == null ? 0L : materials.emission();
        indicators = materials == null ? Map.of() : materials.animatedIndicators();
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
        recordValidated(argb, width, height, x, y, (int) pixels);
    }

    void recordChecked(int[] argb, int width, int height, int x, int y) {
        if (texture == 0 || failed || argb == null || width <= 0 || height <= 0
                || x < 0 || y < 0 || x > this.width - width || y > this.height - height) return;
        long pixels = (long) width * height;
        if (pixels > argb.length || pixels > MAX_BYTES / Integer.BYTES || !containsUsedCell(x, y, width, height)) return;
        recordValidated(argb, width, height, x, y, (int) pixels);
    }

    private void recordValidated(int[] argb, int width, int height, int x, int y, int pixels) {
        long key = AtlasMaterials.tileKey(x, y);
        var fingerprint = fingerprint(argb, width, height, pixels);
        Region previous = pending.get(key);
        int previousBytes = previous == null ? 0 : previous.argb().length * Integer.BYTES;
        if (fingerprint.equals(lastUploaded.get(key))) {
            if (previous != null) {
                pending.remove(key);
                pendingBytes -= previousBytes;
            }
            skippedDuplicateUpdates++;
            return;
        }
        if (previous != null && fingerprint.equals(previous.fingerprint())) {
            skippedDuplicateUpdates++;
            return;
        }
        int bytes = pixels * Integer.BYTES;
        if (pendingBytes - previousBytes + bytes > MAX_BYTES) return;
        pending.put(key, new Region(x, y, width, height, Arrays.copyOf(argb, pixels), fingerprint));
        pendingBytes += bytes - previousBytes;
    }

    private static TileFingerprint fingerprint(int[] argb, int width, int height, int pixels) {
        long h1 = 0xcbf29ce484222325L ^ (((long) width << 32) | (height & 0xffffffffL));
        long h2 = 0x9e3779b97f4a7c15L ^ pixels;
        for (int i = 0; i < pixels; i++) {
            long v = argb[i] & 0xffffffffL;
            h1 = (h1 ^ v) * 0x100000001b3L;
            h2 = Long.rotateLeft(h2 ^ (v * 0x9e3779b97f4a7c15L), 27) + 0x94d049bb133111ebL;
        }
        return new TileFingerprint(width, height, h1, h2);
    }

    void collectCells(ByteBuffer vertices, int count, BitSet cells, boolean tiled) {
        int last = -1;
        for (int vertex = 0; vertex < count; vertex++) {
            int offset = vertex * HardcodedVertex.STRIDE;
            // Extended UVs can point into a different sprite. Only static quads were
            // extended, so they never need a patch from the animation uploader.
            if (tiled && (vertex & 3) == 0 && vertices.getInt(offset + 40) != 0) {
                vertex += 3;
                continue;
            }
            float u = vertices.getFloat(offset + 24);
            float v = vertices.getFloat(offset + 28);
            if (u >= 0 && u <= 1 && v >= 0 && v <= 1) {
                int x = Math.min(width - 1, (int) (u * width)) / CELL;
                int y = Math.min(height - 1, (int) (v * height)) / CELL;
                int cell = y * columns + x;
                if (cell != last) cells.set(cell);
                last = cell;
            }
        }
    }

    private boolean containsUsedCell(int x, int y, int width, int height) {
        int lastColumn = (x + width - 1) / CELL;
        int lastRow = (y + height - 1) / CELL;
        for (int row = y / CELL; row <= lastRow; row++) {
            int first = row * columns;
            if (usage.intersects(first + x / CELL, first + lastColumn)) return true;
        }
        return false;
    }

    private ByteBuffer ensureScratch(ByteBuffer current, int required) {
        if (current != null && current.capacity() >= required) {
            current.clear();
            return current;
        }
        if (current != null) freer.accept(current);
        return allocator.apply(Math.max(required, MIN_SCRATCH_BYTES));
    }

    void flush() {
        if (pending.isEmpty()) return;
        try {
            int totalPixelBytes = 0;
            int totalIndicatorBytes = 0;
            for (var item : pending.entrySet()) {
                var region = item.getValue();
                int dstX = (int) ((long) region.x() * targetWidth / width);
                int dstY = (int) ((long) region.y() * targetHeight / height);
                int dstWidth = targetWidth == width ? region.width()
                        : Math.max(1, (int) ((long) (region.x() + region.width()) * targetWidth / width) - dstX);
                int dstHeight = targetHeight == height ? region.height()
                        : Math.max(1, (int) ((long) (region.y() + region.height()) * targetHeight / height) - dstY);
                totalPixelBytes += dstWidth * dstHeight * Integer.BYTES;
                var indicator = emission == 0 ? null : indicators.get(item.getKey());
                if (indicator != null && region.width() == indicator.sourceWidth() && region.height() == indicator.sourceHeight()) {
                    totalIndicatorBytes += indicator.width() * indicator.height() * Integer.BYTES;
                }
            }
            pixelScratch = ensureScratch(pixelScratch, totalPixelBytes);
            if (totalIndicatorBytes > 0) indicatorScratch = ensureScratch(indicatorScratch, totalIndicatorBytes);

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
                patch.pixelData = pixelScratch.slice(offset, bytes).order(ByteOrder.LITTLE_ENDIAN);
                if (dstWidth == region.width() && dstHeight == region.height()) {
                    for (int argb : region.argb()) {
                        // The atlas was created from RGBA bytes. Vanilla submits packed ARGB pixels.
                        patch.pixelData.putInt(Integer.reverseBytes(Integer.rotateLeft(argb, 8)));
                    }
                } else if (region.width() == dstWidth * 2 && region.height() == dstHeight * 2) {
                    // Match the base atlas on the 2:1 fallback. Picking just the top-left sample
                    // makes thin animated machinery and transparent edges blink after the first tick.
                    int stride = region.width();
                    int[] src = region.argb();
                    for (int y = 0; y < dstHeight; y++) {
                        int row = y * 2 * stride;
                        for (int x = 0; x < dstWidth; x++) {
                            int i = row + 2 * x;
                            int argb = averageQuad(src[i], src[i + 1], src[i + stride], src[i + stride + 1]);
                            patch.pixelData.putInt(Integer.reverseBytes(Integer.rotateLeft(argb, 8)));
                        }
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
                    int emissionBytes = indicator.width() * indicator.height() * Integer.BYTES;
                    var emissivePatch = indicatorPatch(region, indicator,
                            indicatorScratch.slice(emissionOffset, emissionBytes));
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
            uploader.accept(update);
            for (var item : pending.entrySet()) {
                lastUploaded.put(item.getKey(), item.getValue().fingerprint());
            }
            if (updates == 0) LogManager.getLogger("RTXRemixGTNH").info("RTX Remix updated animated block atlas texels.");
            updates += patches.size();
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            LogManager.getLogger("RTXRemixGTNH").warn("RTX Remix block atlas updates are unavailable.", error);
        } finally {
            pending.clear();
            pendingBytes = 0;
        }
    }

    private static int averageQuad(int a, int b, int c, int d) {
        // Each pair has one byte of headroom per channel for the four-way sum.
        int mask = 0x00ff00ff;
        int rb = (a & mask) + (b & mask) + (c & mask) + (d & mask) + 0x00020002;
        int ag = ((a >>> 8) & mask) + ((b >>> 8) & mask) + ((c >>> 8) & mask) + ((d >>> 8) & mask) + 0x00020002;
        return ((rb >>> 2) & mask) | (((ag >>> 2) & mask) << 8);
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
        lastUploaded.clear();
        usage.beginFrame();
        if (pixelScratch != null) {
            freer.accept(pixelScratch);
            pixelScratch = null;
        }
        if (indicatorScratch != null) {
            freer.accept(indicatorScratch);
            indicatorScratch = null;
        }
        pendingBytes = 0;
        updates = 0;
        skippedDuplicateUpdates = 0;
    }

    long updatedRegions() { return updates; }

    long skippedDuplicateUpdates() { return skippedDuplicateUpdates; }

    private record TileFingerprint(int width, int height, long hashA, long hashB) {}

    private record Region(int x, int y, int width, int height, int[] argb, TileFingerprint fingerprint) {}
}
