package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.MaterialInfoOpaqueSubsurfaceEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.RemixMaterialStore;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixTextureStore;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.mixin.TextureMapAccessor;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.init.Blocks;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

import static org.lwjgl.opengl.GL45C.*;

/** Owns the textures and animation state of one atlas and leases its scene materials. */
@Lwjgl3Aware
final class TerrainAtlas implements AutoCloseable {
    // Match upstream BlockTextureManager (alpha > 127, i.e. >= 128) on cutout terrain so mipmapped
    // thin frame holes do not solidify and shimmer at distance; decals keep a low cutoff for soft edges.
    static final int CUTOUT_ALPHA_THRESHOLD = 127;
    static final int DECAL_ALPHA_THRESHOLD = 26;
    static final long MAX_ATLAS_BYTES = 1024L * 1024 * 1024;
    private static final int FALLBACK_MAX_SIDE = 8192;
    private final TerrainOptics optics;
    private final RemixTextureStore textures;
    private final RemixMaterialStore materials;
    private final LongSupplier nextHash;
    private final int sourceTexture;
    final AtlasMaterials pbr;
    final AtlasAnimations animations;
    private long texture;
    StoneSpriteTexture stone;
    private Material solid;
    private Material solidSss;
    private Material cutout;
    private Material cutoutSss;
    private Material decal;
    private Material foliage;
    private Material foliageSss;
    private final Map<GlassMaterial, Material> glassMaterials = new HashMap<>();
    private final StainedGlassVolumes.Tint[][] glassTints = new StainedGlassVolumes.Tint[7][16];
    private final Map<DecorativeMaterial, Material> decorativeMaterials = new HashMap<>();

    private TerrainAtlas(RemixAPI api, RendererScene scene, LongSupplier nextHash, int sourceTexture,
            TerrainOptics optics) {
        textures = scene.textures();
        materials = scene.materials();
        this.nextHash = nextHash;
        this.sourceTexture = sourceTexture;
        this.optics = optics;
        pbr = new AtlasMaterials(textures);
        animations = new AtlasAnimations(api);
    }

    static TerrainAtlas acquire(Minecraft game, RemixAPI api, RendererScene scene, LongSupplier nextHash,
            TerrainOptics optics) {
        int atlas = game.getTextureMapBlocks().getGlTextureId();
        if (!glIsTexture(atlas)) return null;
        int width = glGetTextureLevelParameteri(atlas, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(atlas, 0, GL_TEXTURE_HEIGHT);
        if (width == 0 || height == 0) return null;
        int mipLevel = 0;
        int readWidth = width;
        int readHeight = height;
        while ((long) readWidth * readHeight * 4 > MAX_ATLAS_BYTES) {
            int nextWidth = glGetTextureLevelParameteri(atlas, mipLevel + 1, GL_TEXTURE_WIDTH);
            int nextHeight = glGetTextureLevelParameteri(atlas, mipLevel + 1, GL_TEXTURE_HEIGHT);
            if (nextWidth <= 0 || nextHeight <= 0 || nextWidth >= readWidth && nextHeight >= readHeight) break;
            mipLevel++;
            readWidth = nextWidth;
            readHeight = nextHeight;
        }
        long size = (long) readWidth * readHeight * 4;
        if (readWidth <= 0 || readHeight <= 0 || size > MAX_ATLAS_BYTES) {
            throw new IllegalStateException("Unsupported terrain atlas size " + width + "x" + height);
        }

        var resource = new TerrainAtlas(api, scene, nextHash, atlas, optics);
        var pixels = MemoryUtil.memAlloc((int) size);
        try {
            readPixels(atlas, mipLevel, pixels);
            boolean angelica = RemixClient.angelicaLoaded();
            // Match upstream's color-atlas upload for Angelica's stitched texture bytes.
            int albedoFormat = angelica ? TextureFormat.RGBA8_UNORM : TextureFormat.RGBA8_SRGB;
            if (mipLevel == 0) {
                var stoneSprite = RemixClient.booleanProperty("rtxremix.gtnh.isolateStoneMipmaps", false)
                        && Blocks.stone.getIcon(1, 0) instanceof TextureAtlasSprite sprite ? sprite : null;
                resource.pbr.load(game, readWidth, readHeight, nextHash, pixels, !angelica, stoneSprite);
                if (resource.pbr.hasPlainStaticStone()) {
                    resource.createStoneTexture(stoneSprite, pixels, width, height, albedoFormat);
                }
                resource.loadGlassTints(pixels, readWidth, readHeight);
                int dilatedSprites = dilateAtlasTransparentRgb(game, pixels, readWidth, readHeight);
                if (dilatedSprites > 0) {
                    LogManager.getLogger("RTXRemixGTNH").info(
                            "RTX Remix dilated transparent RGB on {} cutout sprites to prevent mip edge halos.",
                            dilatedSprites);
                }
            } else {
                LogManager.getLogger("RTXRemixGTNH").info(
                        "RTX Remix sampled terrain atlas {}x{} from mip level {} ({}x{}).",
                        width, height, mipLevel, readWidth, readHeight);
            }
            int uploadWidth = readWidth;
            int uploadHeight = readHeight;
            try {
                resource.texture = resource.textures.createFromMemory(TextureFromMemoryInfo.builder()
                        .hash(nextHash.getAsLong()).size(uploadWidth, uploadHeight).format(albedoFormat)
                        .purpose(TexturePurpose.COLOR).pixelData(pixels).build());
            } catch (RuntimeException | LinkageError uploadError) {
                if (uploadWidth <= FALLBACK_MAX_SIDE && uploadHeight <= FALLBACK_MAX_SIDE) throw uploadError;
                int scaledWidth = Math.max(1, uploadWidth / 2);
                int scaledHeight = Math.max(1, uploadHeight / 2);
                var downsampled = MemoryUtil.memAlloc(scaledWidth * scaledHeight * 4);
                try {
                    downsample2x(pixels, uploadWidth, uploadHeight, downsampled, scaledWidth, scaledHeight);
                    resource.texture = resource.textures.createFromMemory(TextureFromMemoryInfo.builder()
                            .hash(nextHash.getAsLong()).size(scaledWidth, scaledHeight).format(albedoFormat)
                            .purpose(TexturePurpose.COLOR).pixelData(downsampled).build());
                    uploadWidth = scaledWidth;
                    uploadHeight = scaledHeight;
                    LogManager.getLogger("RTXRemixGTNH").warn(
                            "RTX Remix downsampled {}x{} terrain atlas to {}x{} after full-size upload failed.",
                            readWidth, readHeight, uploadWidth, uploadHeight, uploadError);
                } finally {
                    MemoryUtil.memFree(downsampled);
                }
            }
            resource.solid = resource.createMaterial(false, false);
            resource.cutout = resource.createMaterial(true, false);
            resource.animations.bind(atlas, resource.texture, width, height, uploadWidth, uploadHeight,
                    albedoFormat, resource.pbr);
            return resource;
        } catch (RuntimeException | LinkageError error) {
            try {
                resource.close();
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    private void createStoneTexture(TextureAtlasSprite sprite, ByteBuffer pixels, int width, int height, int format) {
        if (sprite.getIconWidth() != sprite.getIconHeight()) return;
        var bounds = new StoneSpriteTexture.Bounds(sprite.getOriginX(), sprite.getOriginY(),
                sprite.getIconWidth(), sprite.getIconHeight(), width, height);
        float roughness = pbr.roughness() != 0 ? 230f / 255f : 0.9f;
        try {
            stone = StoneSpriteTexture.create(bounds, pixels, format, roughness, nextHash, textures, materials);
            if (stone != null) {
                LogManager.getLogger("RTXRemixGTNH").info("RTX Remix isolated the {}x{} stone sprite mip chain ({}).",
                        bounds.width(), bounds.height(), sprite.getIconName());
            }
        } catch (RuntimeException | LinkageError failure) {
            LogManager.getLogger("RTXRemixGTNH").warn("Unable to isolate stone mipmaps. Using the terrain atlas.", failure);
        }
    }

    long albedoFor(int hostTexture) { return hostTexture == sourceTexture ? texture : 0; }

    private static void readPixels(int atlas, int level, ByteBuffer pixels) {
        try (var stack = MemoryStack.stackPush()) {
            int pbo = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
            var packState = stack.ints(GL_PACK_ALIGNMENT, GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS, GL_PACK_SKIP_PIXELS);
            var values = stack.mallocInt(packState.capacity());
            for (int i = 0; i < packState.capacity(); i++) values.put(i, glGetInteger(packState.get(i)));
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            try {
                glPixelStorei(GL_PACK_ALIGNMENT, 1);
                for (int i = 1; i < packState.capacity(); i++) glPixelStorei(packState.get(i), 0);
                glGetTextureImage(atlas, level, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            } finally {
                for (int i = 0; i < packState.capacity(); i++) glPixelStorei(packState.get(i), values.get(i));
                glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
            }
        }
    }

    static void downsample2x(ByteBuffer src, int srcWidth, int srcHeight,
            ByteBuffer dst, int dstWidth, int dstHeight) {
        for (int y = 0; y < dstHeight; y++) {
            int sy0 = Math.min(srcHeight - 1, y * 2);
            int sy1 = Math.min(srcHeight - 1, sy0 + 1);
            int row0 = sy0 * srcWidth;
            int row1 = sy1 * srcWidth;
            for (int x = 0; x < dstWidth; x++) {
                int sx0 = Math.min(srcWidth - 1, x * 2);
                int sx1 = Math.min(srcWidth - 1, sx0 + 1);
                int o00 = (row0 + sx0) * 4;
                int o10 = (row0 + sx1) * 4;
                int o01 = (row1 + sx0) * 4;
                int o11 = (row1 + sx1) * 4;
                int out = (y * dstWidth + x) * 4;
                for (int c = 0; c < 4; c++) {
                    int sum = (src.get(o00 + c) & 255) + (src.get(o10 + c) & 255)
                            + (src.get(o01 + c) & 255) + (src.get(o11 + c) & 255);
                    dst.put(out + c, (byte) ((sum + 2) >>> 2));
                }
            }
        }
    }

    private void loadGlassTints(ByteBuffer pixels, int width, int height) {
        for (int dye = 0; dye < 16; dye++) {
            glassTints[0][dye] = StainedGlassVolumes.sample(pixels, width, height, Blocks.stained_glass.getIcon(2, dye));
            glassTints[1][dye] = StainedGlassVolumes.sample(pixels, width, height, Blocks.stained_glass_pane.getIcon(2, dye));
            if (glassTints[0][dye] != null) glassTints[4][dye] = GlassFinish.volumeTint(glassTints[0][dye], 0.32f);
        }
        loadTexturedGlassTints(pixels, width, height, optics.futureGlassBlock(), 0.36f, glassTints[2]);
        loadTexturedGlassTints(pixels, width, height, optics.ztonesGlassBlock(), 0.32f, glassTints[5]);
        var tinkers = optics.tinkersStainedGlassBlock();
        loadTexturedGlassTints(pixels, width, height, tinkers == null ? optics.tinkersStainedPaneBlock() : tinkers,
                0.30f, glassTints[3]);
        var gtTinted = optics.gtTintedGlassBlock();
        if (gtTinted != null) {
            for (int dye = 0; dye < 16; dye++) {
                glassTints[6][dye] = StainedGlassVolumes.sample(pixels, width, height, gtTinted.getIcon(2, dye));
            }
        }
    }

    private static void loadTexturedGlassTints(ByteBuffer pixels, int width, int height, net.minecraft.block.Block block,
            float tintStrength, StainedGlassVolumes.Tint[] tints) {
        if (block == null) return;
        for (int dye = 0; dye < tints.length; dye++) {
            // The printed frame belongs to the diffuse layer. Estimate bulk tint from translucent texels.
            var tint = StainedGlassVolumes.sample(pixels, width, height, block.getIcon(2, dye), 224);
            if (tint != null) tints[dye] = GlassFinish.volumeTint(tint, tintStrength);
        }
    }

    boolean usesGlassDyes(TerrainScene.Layer layer) {
        if (layer != TerrainScene.Layer.STAINED_GLASS && layer != TerrainScene.Layer.STAINED_GLASS_PANE
                && layer != TerrainScene.Layer.GT_TINTED_INDUSTRIAL_GLASS
                && !layer.isTexturedStainedGlass()) return false;
        var profile = optics.volumeProfile(layer);
        return profile.sampleAtlasTransmittance() && profile.surface().thinWallThickness() == 0f
                && profile.surface().diffuseLayer() == layer.isTexturedStainedGlass();
    }

    Material material(TerrainScene.Layer layer, ModLampColors.Fixture emission, int dye) {
        return material(layer, emission, dye, false);
    }

    Material material(TerrainScene.Layer layer, ModLampColors.Fixture emission, int dye, boolean subsurface) {
        if (emission != null) {
            var key = new DecorativeMaterial(layer != TerrainScene.Layer.SOLID, layer == TerrainScene.Layer.DECAL, emission);
            return decorativeMaterials.computeIfAbsent(key,
                    material -> createMaterial(material.alphaTest(), material.useDrawAlpha(), material.emission()));
        }
        boolean useSss = subsurface && pbr.hasSss();
        return switch (layer) {
            case SOLID -> useSss ? solidSssMaterial() : solid;
            case CUTOUT, MACHINE, GRASS_BLOCK -> useSss ? cutoutSssMaterial() : cutout;
            case DECAL -> decal == null ? (decal = createMaterial(true, true, DECAL_ALPHA_THRESHOLD, null, false, true)) : decal;
            case FOLIAGE, TALL_GRASS, LEAVES -> useSss && pbr.sssAlbedo() != 0 ? foliageSssMaterial() : foliageMaterial();
            // Both models have distinct entry and exit surfaces, so the native volume measures their actual thickness.
            case WATER, WATER_COLD, WATER_SWAMP -> throw new IllegalArgumentException("Water has its own materials");
            case TRANSLUCENT_FALLBACK, HOST_CUTOUT -> throw new IllegalArgumentException("Host-only terrain has no RTX material");
            default -> glassMaterials.computeIfAbsent(new GlassMaterial(layer.profileId(), dye),
                    ignored -> createGlassMaterial(layer, dye));
        };
    }

    private Material createGlassMaterial(TerrainScene.Layer layer, int dye) {
        var profile = optics.volumeProfile(layer);
        var info = profile.toMaterialInfo(nextHash.getAsLong(), texture, pbr.normal(), pbr.emission(), 100f);
        if (dye >= 0) {
            int shape = switch (layer) {
                case STAINED_GLASS_PANE -> 1;
                case FUTURE_GLASS -> 2;
                case ZTONES_GLASS -> 5;
                case TINKERS_STAINED_GLASS, TINKERS_STAINED_GLASS_PANE -> 3;
                case CHISEL_BUBBLE_GLASS, CHISEL_PANEL_GLASS, CHISEL_FANCY_GLASS, CHISEL_BORDERLESS_GLASS,
                        CHISEL_FORESTRY_GLASS, CHISEL_STAINED_GLASS_PANE -> 4;
                case GT_TINTED_INDUSTRIAL_GLASS -> 6;
                default -> 0;
            };
            var tint = glassTints[shape][dye];
            if (tint != null) tint.apply(info.translucentExt);
        }
        return materials.create(info);
    }

    private Material solidSssMaterial() {
        if (solidSss == null) solidSss = createMaterial(false, false, 0, null, true, false);
        return solidSss;
    }

    private Material cutoutSssMaterial() {
        if (cutoutSss == null) cutoutSss = createMaterial(true, false, CUTOUT_ALPHA_THRESHOLD, null, true, false);
        return cutoutSss;
    }

    private Material foliageMaterial() {
        if (foliage != null) return foliage;
        // Match upstream BlockTextureManager: without authored LabPBR SSS maps, keep cutout foliage on
        // the opaque alpha-tested material so grayscale vertex-tinted grass and leaves do not transmit
        // untinted grey subsurface light when backlit. Keep useDrawCallAlphaState=true for distant leaves.
        foliage = createMaterial(true, true);
        return foliage;
    }

    private Material foliageSssMaterial() {
        if (foliageSss == null) foliageSss = createMaterial(true, true, CUTOUT_ALPHA_THRESHOLD, null, true, false);
        return foliageSss;
    }

    Material createEntityCutoutMaterial(RemixMaterialStore store) {
        var description = MaterialInfo.builder().hash(nextHash.getAsLong()).albedoTexture(texture)
                .normalTexture(pbr.normal()).filterMode(0)
                .emissiveTexture(pbr.emission()).emissiveIntensity(pbr.emission() == 0 ? 0f : 100f);
        var opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(1f, 1f, 1f)
                .roughnessConstant(pbr.roughness() != 0 ? 1f : 0.9f)
                .metallicConstant(pbr.metallic() != 0 ? 1f : 0f)
                .roughnessTexture(pbr.roughness())
                .metallicTexture(pbr.metallic())
                .useDrawCallAlphaState(false)
                .alphaTestType(4)
                .alphaReferenceValue(DECAL_ALPHA_THRESHOLD);
        return store.create(description.opaqueExt(opaque.build()).build());
    }

    private Material createMaterial(boolean alphaTest, boolean useDrawAlpha) {
        return createMaterial(alphaTest, useDrawAlpha, alphaTest ? CUTOUT_ALPHA_THRESHOLD : 0, null, false, false);
    }

    private Material createMaterial(boolean alphaTest, boolean useDrawAlpha, ModLampColors.Fixture emission) {
        boolean decal = alphaTest && useDrawAlpha;
        return createMaterial(alphaTest, useDrawAlpha,
                !alphaTest ? 0 : decal ? DECAL_ALPHA_THRESHOLD : CUTOUT_ALPHA_THRESHOLD, emission, false, decal);
    }

    private Material createMaterial(boolean alphaTest, boolean useDrawAlpha, int alphaReference,
            ModLampColors.Fixture emission, boolean subsurface, boolean decal) {
        var description = MaterialInfo.builder().hash(nextHash.getAsLong()).albedoTexture(texture)
                .normalTexture(pbr.normal()).filterMode(0);
        if (emission == null) {
            description.emissiveTexture(pbr.emission()).emissiveIntensity(pbr.emission() == 0 ? 0f : 100f);
        } else {
            var color = emission.color();
            // Remix decodes material emission colors in the shader. Analytic lights still use linear RGB.
            description.emissiveColorConstant(BlockLightColor.encodeSrgb(color.red()),
                    BlockLightColor.encodeSrgb(color.green()), BlockLightColor.encodeSrgb(color.blue()))
                    .emissiveIntensity(emission.level());
        }
        var opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(1f, 1f, 1f)
                .roughnessConstant(pbr.roughness() != 0 ? 1f : 0.9f)
                .metallicConstant(pbr.metallic() != 0 ? 1f : 0f)
                .roughnessTexture(pbr.roughness())
                .metallicTexture(pbr.metallic())
                .useDrawCallAlphaState(useDrawAlpha)
                .alphaTestType(alphaTest ? 4 : 7)
                .alphaReferenceValue(alphaTest ? alphaReference : 0);
        // Only apply POM to solid blocks, scaled from block depth into stitched-atlas UV units.
        // Cutout/foliage cards and coplanar decals stay flat so silhouettes and overlays never clip.
        float atlasDisplaceIn = pbr.atlasPomDisplaceIn();
        if (!alphaTest && !decal && pbr.height() != 0 && atlasDisplaceIn > 0f) {
            opaque.heightTexture(pbr.height()).displaceIn(atlasDisplaceIn);
        }
        if (subsurface && pbr.hasSss()) {
            opaque.subsurfaceExt(buildSubsurface(!alphaTest, texture, pbr.sssThickness(), pbr.sssAlbedo()));
        }
        return materials.create(description.opaqueExt(opaque.build()).build());
    }

    static MaterialInfoOpaqueSubsurfaceEXT buildSubsurface(boolean solid, long albedoTexture,
            long sssThicknessTexture, long sssAlbedoTexture) {
        var builder = MaterialInfoOpaqueSubsurfaceEXT.builder()
                .transmittanceTexture(albedoTexture);
        if (solid) {
            return builder.diffusionProfile(true)
                    .radiusTexture(sssThicknessTexture)
                    .radiusScale(AtlasMaterials.DIFFUSION_SSS_RADIUS_SCALE)
                    .maxSampleRadius(AtlasMaterials.DIFFUSION_SSS_MAX_SAMPLE_RADIUS)
                    .build();
        }
        long scatterAlbedo = sssAlbedoTexture != 0 ? sssAlbedoTexture : albedoTexture;
        return builder.diffusionProfile(false)
                .thicknessTexture(sssThicknessTexture)
                .singleScatteringAlbedo(0.5f, 0.5f, 0.5f)
                .singleScatteringAlbedoTexture(scatterAlbedo)
                .measurementDistance(AtlasMaterials.THIN_SSS_MEASUREMENT_DISTANCE)
                .volumetricAnisotropy(0.0f)
                .build();
    }

    private static int dilateAtlasTransparentRgb(Minecraft game, ByteBuffer pixels, int atlasWidth, int atlasHeight) {
        var accessor = (TextureMapAccessor) game.getTextureMapBlocks();
        int dilated = 0;
        for (TextureAtlasSprite sprite : accessor.remixGtnh$sprites().values()) {
            int ox = sprite.getOriginX();
            int oy = sprite.getOriginY();
            int w = sprite.getIconWidth();
            int h = sprite.getIconHeight();
            if (ox < 0 || oy < 0 || w <= 0 || h <= 0 || ox + w > atlasWidth || oy + h > atlasHeight) continue;
            if ((long) w * h > 262_144L) continue;
            if (dilateTransparentRgb(pixels, atlasWidth, ox, oy, w, h)) dilated++;
        }
        return dilated;
    }

    /**
     * Copies adjacent opaque RGB into fully transparent ({@code alpha == 0}) texels within one sprite,
     * matching upstream {@code LabPBRConverter#dilateTransparentRgb}. Alpha stays zero so full-res cutouts
     * are unchanged while GPU-generated mips never bleed white/black hole colors onto frame edges.
     */
    static boolean dilateTransparentRgb(ByteBuffer rgba, int atlasWidth, int ox, int oy, int w, int h) {
        int n = w * h;
        boolean[] coloured = new boolean[n];
        int opaqueCount = 0;
        for (int y = 0; y < h; y++) {
            int rowBase = ((oy + y) * atlasWidth + ox) * 4;
            for (int x = 0; x < w; x++) {
                if (rgba.get(rowBase + x * 4 + 3) != 0) {
                    coloured[y * w + x] = true;
                    opaqueCount++;
                }
            }
        }
        if (opaqueCount == 0 || opaqueCount == n) return false;

        boolean[] queued = coloured.clone();
        int[] wave = new int[n];
        int[] nextWave = new int[n];
        int[] colours = new int[n];
        int waveSize = 0;
        for (int i = 0; i < n; i++) {
            if (!coloured[i] && hasColouredNeighbour(coloured, w, h, i)) {
                wave[waveSize++] = i;
                queued[i] = true;
            }
        }
        while (waveSize > 0) {
            for (int k = 0; k < waveSize; k++) {
                int i = wave[k];
                int x = i % w, y = i / w;
                int r = 0, g = 0, b = 0, count = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = y + dy;
                    if (ny < 0 || ny >= h) continue;
                    int rowBase = ((oy + ny) * atlasWidth + ox) * 4;
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx;
                        if (nx < 0 || nx >= w || !coloured[ny * w + nx]) continue;
                        int idx = rowBase + nx * 4;
                        r += Byte.toUnsignedInt(rgba.get(idx));
                        g += Byte.toUnsignedInt(rgba.get(idx + 1));
                        b += Byte.toUnsignedInt(rgba.get(idx + 2));
                        count++;
                    }
                }
                colours[k] = (((r + count / 2) / count) << 16)
                        | (((g + count / 2) / count) << 8)
                        | ((b + count / 2) / count);
            }
            int nextSize = 0;
            for (int k = 0; k < waveSize; k++) {
                int i = wave[k];
                int idx = ((oy + i / w) * atlasWidth + (ox + i % w)) * 4;
                rgba.put(idx, (byte) (colours[k] >>> 16));
                rgba.put(idx + 1, (byte) (colours[k] >>> 8));
                rgba.put(idx + 2, (byte) colours[k]);
                coloured[i] = true;
            }
            for (int k = 0; k < waveSize; k++) {
                int i = wave[k];
                int x = i % w, y = i / w;
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = y + dy;
                    if (ny < 0 || ny >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx;
                        if (nx < 0 || nx >= w) continue;
                        int neighbour = ny * w + nx;
                        if (!queued[neighbour]) {
                            queued[neighbour] = true;
                            nextWave[nextSize++] = neighbour;
                        }
                    }
                }
            }
            int[] swap = wave;
            wave = nextWave;
            nextWave = swap;
            waveSize = nextSize;
        }
        return true;
    }

    private static boolean hasColouredNeighbour(boolean[] coloured, int w, int h, int index) {
        int x = index % w, y = index / w;
        for (int dy = -1; dy <= 1; dy++) {
            int ny = y + dy;
            if (ny < 0 || ny >= h) continue;
            for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx;
                if (nx >= 0 && nx < w && coloured[ny * w + nx]) return true;
            }
        }
        return false;
    }

    private record GlassMaterial(String profileId, int dye) {}

    private record DecorativeMaterial(boolean alphaTest, boolean useDrawAlpha, ModLampColors.Fixture emission) {}

    @Override
    public void close() {
        animations.invalidate();
        SceneCleanup.runAll(
                () -> { if (stone != null) { stone.close(); stone = null; } },
                () -> { if (solid != null) { solid.close(); solid = null; } },
                () -> { if (solidSss != null) { solidSss.close(); solidSss = null; } },
                () -> { if (cutout != null) { cutout.close(); cutout = null; } },
                () -> { if (cutoutSss != null) { cutoutSss.close(); cutoutSss = null; } },
                () -> { if (decal != null) { decal.close(); decal = null; } },
                () -> { if (foliage != null) { foliage.close(); foliage = null; } },
                () -> { if (foliageSss != null) { foliageSss.close(); foliageSss = null; } },
                () -> {
                    SceneCleanup.runAll(glassMaterials.values().stream()
                            .map(material -> (Runnable) material::close).toArray(Runnable[]::new));
                    glassMaterials.clear();
                },
                () -> {
                    SceneCleanup.runAll(decorativeMaterials.values().stream()
                            .map(material -> (Runnable) material::close).toArray(Runnable[]::new));
                    decorativeMaterials.clear();
                });
        SceneCleanup.runAll(pbr::close,
                () -> { if (texture != 0) { textures.destroy(texture); texture = 0; } });
    }
}
