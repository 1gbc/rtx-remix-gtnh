package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.MaterialClass;
import com.nvidia.rtxremix.core.TranslucentFallbackPolicy;
import com.nvidia.rtxremix.core.TranslucentMaterialProfile;
import com.nvidia.rtxremix.core.TranslucentSurface;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import net.minecraft.block.Block;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Extensible, rule-based catalog mapping vanilla and GTNH 2.9.0 blocks, metadata ranges,
 * and fluids to {@link TranslucentMaterialProfile} optical definitions.
 *
 * <p>All GTNH 2.9.0 registry names, metadata ranges, and render passes in the built-in catalog
 * were verified directly against the GTNH 2.9.0 mod JARs rather than guessed.
 */
public final class TranslucentMaterialRegistry {
    static final float BARTWORKS_GLASS_IOR = 1.42f;

    /** How the block's geometry interacts with the physical translucent pipeline. */
    public enum GeometryKind {
        /** Standard full 1x1x1 cube captured via Forge RenderBlocks or Celeritas quads. */
        FULL_CUBE,
        /** Connected thin-volume pane (1/8-block thickness) requiring horizontal cap deduplication. */
        CONNECTED_PANE,
        /** Fluid surface (still/flowing water or configured mod fluid). */
        FLUID_SURFACE,
        /** Custom ISBRH or CTM block (AE2, Chisel, EnderIO, Railcraft, TecTech) kept in host fallback until ISBRH capture is verified. */
        CUSTOM_CTM_HOST_FALLBACK,
        /** Dynamic fluid tank, crystal chest, or TESR container kept in host fallback to preserve interior contents. */
        TANK_OR_TESR_HOST_FALLBACK,
        /** Explicitly non-translucent block (e.g. cutout grate sharing a glass block ID). */
        EXCLUDED_NON_TRANSLUCENT
    }

    /** Resolution result for a block + metadata query. */
    public record BlockMatch(
            String ruleKey,
            MaterialClass materialClass,
            TranslucentMaterialProfile profile,
            GeometryKind geometryKind,
            int expectedRenderPass,
            TranslucentFallbackPolicy fallbackPolicy,
            boolean allowHostFallbackOnUnmatchedSprite) {

        public boolean isEligibleForNativeCapture() {
            return materialClass.isPhysicalTranslucent()
                    && profile != null
                    && (geometryKind == GeometryKind.FULL_CUBE
                            || geometryKind == GeometryKind.CONNECTED_PANE
                            || geometryKind == GeometryKind.FLUID_SURFACE);
        }

        public boolean requiresHostFallback() {
            return !isEligibleForNativeCapture() && fallbackPolicy == TranslucentFallbackPolicy.HOST_RASTER;
        }
    }

    /** One classification rule targeting a block registry name and optional inclusive metadata range. */
    public record BlockRule(
            String registryName,
            int minMeta,
            int maxMeta,
            MaterialClass materialClass,
            String profileId,
            GeometryKind geometryKind,
            int expectedRenderPass,
            TranslucentFallbackPolicy fallbackPolicy,
            boolean allowHostFallbackOnUnmatchedSprite) {

        public BlockRule {
            registryName = normalizeId(registryName);
            if (minMeta < -1 || maxMeta > 15 || (minMeta != -1 && maxMeta < minMeta)) {
                throw new IllegalArgumentException("Invalid metadata range [" + minMeta + ", " + maxMeta + "]");
            }
            Objects.requireNonNull(materialClass, "materialClass");
            Objects.requireNonNull(geometryKind, "geometryKind");
            Objects.requireNonNull(fallbackPolicy, "fallbackPolicy");
        }

        boolean matchesMeta(int meta) {
            return minMeta == -1 || (meta >= minMeta && meta <= maxMeta);
        }

        int specificity() {
            if (minMeta == -1) return 0;
            return minMeta == maxMeta ? 2 : 1;
        }

        String key() {
            if (minMeta == -1) return registryName;
            return minMeta == maxMeta ? registryName + "@" + minMeta : registryName + "@" + minMeta + "-" + maxMeta;
        }
    }

    /**
     * Calibrated linear RGB reference transmittance values for all 16 Minecraft 1.7.10
     * stained glass dyes (metadata 0=white through 15=black), used for physics validation
     * and optional constant-tint fallback when atlas transmittance is disabled.
     */
    private static final float[][] VANILLA_DYE_LINEAR_RGB = {
            {0.95f, 0.95f, 0.95f}, // 0  White
            {0.82f, 0.42f, 0.14f}, // 1  Orange
            {0.68f, 0.24f, 0.72f}, // 2  Magenta
            {0.40f, 0.62f, 0.88f}, // 3  Light Blue
            {0.88f, 0.84f, 0.20f}, // 4  Yellow
            {0.44f, 0.78f, 0.18f}, // 5  Lime
            {0.88f, 0.48f, 0.62f}, // 6  Pink
            {0.34f, 0.34f, 0.36f}, // 7  Gray
            {0.62f, 0.64f, 0.64f}, // 8  Light Gray
            {0.22f, 0.56f, 0.64f}, // 9  Cyan
            {0.46f, 0.20f, 0.72f}, // 10 Purple
            {0.18f, 0.28f, 0.78f}, // 11 Blue
            {0.42f, 0.28f, 0.18f}, // 12 Brown
            {0.28f, 0.46f, 0.18f}, // 13 Green
            {0.72f, 0.16f, 0.16f}, // 14 Red
            {0.14f, 0.14f, 0.16f}, // 15 Black
    };

    private static final TranslucentMaterialRegistry DEFAULTS = builder().build();

    private final Map<String, TranslucentMaterialProfile> profiles;
    private final Map<String, List<BlockRule>> rulesByBlock;
    private final Map<String, String> fluidRules;
    private final boolean respectResourcePack;
    private final boolean thinWallGlassPanes;
    private final boolean industrialGlassEnabled;

    private TranslucentMaterialRegistry(Builder builder) {
        this.profiles = Collections.unmodifiableMap(new LinkedHashMap<>(builder.profiles));
        var grouped = new LinkedHashMap<String, List<BlockRule>>();
        for (var entry : builder.rulesByBlock.entrySet()) {
            grouped.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        this.rulesByBlock = Collections.unmodifiableMap(grouped);
        this.fluidRules = Collections.unmodifiableMap(new LinkedHashMap<>(builder.fluidRules));
        this.respectResourcePack = builder.respectResourcePack;
        this.thinWallGlassPanes = builder.thinWallGlassPanes;
        this.industrialGlassEnabled = builder.industrialGlassEnabled;
    }

    public static TranslucentMaterialRegistry defaults() {
        return DEFAULTS;
    }

    public static Builder builder() {
        return new Builder().registerBuiltIns();
    }

    public BlockMatch resolve(Block block, int meta) {
        if (block == null) return null;
        String name = Block.blockRegistry.getNameForObject(block);
        return name == null ? null : resolve(name, meta);
    }

    public BlockMatch resolve(String registryName, int meta) {
        if (registryName == null || registryName.isBlank()) return null;
        String key = normalizeId(registryName);
        var candidates = rulesByBlock.get(key);
        if (candidates == null || candidates.isEmpty()) return null;

        BlockRule best = null;
        for (var rule : candidates) {
            if (!rule.matchesMeta(meta)) continue;
            // Later rules of equal or greater specificity override built-ins (user config priority).
            if (best == null || rule.specificity() >= best.specificity()) {
                best = rule;
            }
        }
        if (best == null) return null;

        if (!industrialGlassEnabled && isIndustrialRule(key)) {
            return new BlockMatch(best.key(), MaterialClass.ALPHA_BLEND, null,
                    best.geometryKind(), best.expectedRenderPass(), TranslucentFallbackPolicy.HOST_RASTER, true);
        }

        TranslucentMaterialProfile profile = best.profileId() == null ? null : profiles.get(best.profileId());
        if (profile != null && thinWallGlassPanes && best.geometryKind() == GeometryKind.CONNECTED_PANE
                && profile.materialClass() == MaterialClass.PHYSICAL_TRANSLUCENT) {
            profile = profile.asThinWall(profile.id() + ":thin", 0.125f);
        }
        MaterialClass resolvedClass = profile != null ? profile.materialClass() : best.materialClass();
        return new BlockMatch(best.key(), resolvedClass, profile, best.geometryKind(),
                best.expectedRenderPass(), best.fallbackPolicy(), best.allowHostFallbackOnUnmatchedSprite());
    }

    public TranslucentMaterialProfile profile(String profileId) {
        return profileId == null ? null : profiles.get(profileId.toLowerCase(Locale.ROOT));
    }

    public Map<String, TranslucentMaterialProfile> profiles() {
        return profiles;
    }

    public TranslucentMaterialProfile waterProfile(TerrainScene.Layer layer) {
        return switch (layer) {
            case WATER -> profile("vanilla:water");
            case WATER_COLD -> profile("vanilla:water_cold");
            case WATER_SWAMP -> profile("vanilla:water_swamp");
            default -> throw new IllegalArgumentException("Not a water layer: " + layer);
        };
    }

    /**
     * Resolves a Forge fluid name (e.g. {@code "water"}, {@code "oil"}, {@code "xpjuice"}).
     * Vanilla water maps to {@code vanilla:water}; unknown mod fluids return {@code null}
     * (host raster fallback) unless explicitly configured in {@code config/rtxremixgtnh-translucent.properties}.
     */
    public TranslucentMaterialProfile resolveFluid(String fluidName) {
        if (fluidName == null || fluidName.isBlank()) return null;
        String profileId = fluidRules.get(fluidName.trim().toLowerCase(Locale.ROOT));
        return profileId == null ? null : profiles.get(profileId);
    }

    /** Returns calibrated linear RGB transmittance for vanilla stained glass dye metadata {@code 0..15}. */
    public static float[] vanillaDyeTransmittance(int dyeMeta) {
        if (dyeMeta < 0 || dyeMeta >= VANILLA_DYE_LINEAR_RGB.length) {
            throw new IllegalArgumentException("Invalid Minecraft dye metadata: " + dyeMeta);
        }
        return VANILLA_DYE_LINEAR_RGB[dyeMeta].clone();
    }

    public boolean respectsResourcePack() { return respectResourcePack; }
    public boolean usesThinWallGlassPanes() { return thinWallGlassPanes; }
    public boolean isIndustrialGlassEnabled() { return industrialGlassEnabled; }

    private static boolean isIndustrialRule(String normalizedName) {
        return !normalizedName.startsWith("minecraft:");
    }

    static String normalizeId(String id) {
        String trimmed = id.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    public static final class Builder {
        private final Map<String, TranslucentMaterialProfile> profiles = new LinkedHashMap<>();
        private final Map<String, List<BlockRule>> rulesByBlock = new LinkedHashMap<>();
        private final Map<String, String> fluidRules = new LinkedHashMap<>();
        private boolean respectResourcePack = true;
        private boolean thinWallGlassPanes = false;
        private boolean industrialGlassEnabled = true;

        Builder registerBuiltIns() {
            // 1. Vanilla translucent profiles
            // Clear glass: NVIDIA upstream L_GLASS pattern (constant near-clear volume + diffuse frame overlay)
            putProfile(new TranslucentMaterialProfile(
                    "vanilla:clear_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(TranslucentMaterialProfile.GLASS_IOR, 0.97f, 0.97f, 0.97f, 0.35f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.CUTOUT));

            putProfile(new TranslucentMaterialProfile(
                    "vanilla:clear_glass_pane",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(TranslucentMaterialProfile.GLASS_IOR, 0.97f, 0.97f, 0.97f, 0.35f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.CUTOUT));

            // Stained glass and panes sample the same dye textures. A full block needs
            // a longer absorption distance because light travels farther through it.
            putProfile(new TranslucentMaterialProfile(
                    "vanilla:stained_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(TranslucentMaterialProfile.GLASS_IOR, 0.97f, 0.97f, 0.97f, 1.40f, 0f, false),
                    true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            putProfile(new TranslucentMaterialProfile(
                    "vanilla:stained_glass_pane",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(TranslucentMaterialProfile.GLASS_IOR, 0.97f, 0.97f, 0.97f, 0.35f, 0f, false),
                    true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // The original albedo and alpha form the diffuse layer, over a tinted glass volume.
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:future_glass", MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.50f, 0.99f, 0.99f, 0.99f, 1.3f, 0f, true),
                    true, true, false, 0.20f, 0, TranslucentFallbackPolicy.HOST_RASTER));
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:ztones_glass", MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(TranslucentMaterialProfile.GLASS_IOR, 0.99f, 0.99f, 0.99f, 1.60f, 0f, true),
                    true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:tinkers_stained_glass", MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.50f, 0.99f, 0.99f, 0.99f, 1.3f, 0f, true),
                    true, true, false, 0.17f, 0, TranslucentFallbackPolicy.HOST_RASTER));
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:tinkers_stained_glass_pane", MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.50f, 0.99f, 0.99f, 0.99f, 1.3f, 0f, true),
                    true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));
            // Same dye constants and IOR for all styles. Only absorption length varies here.
            for (var layer : ChiselGlass.STYLES) {
                float distance = switch (layer) {
                    case CHISEL_PANEL_GLASS -> 0.70f;
                    case CHISEL_FANCY_GLASS -> 1.10f;
                    default -> 1.60f;
                };
                putProfile(new TranslucentMaterialProfile(
                        layer.profileId(), MaterialClass.PHYSICAL_TRANSLUCENT,
                        new TranslucentSurface(1.50f, 0.99f, 0.99f, 0.99f, distance, 0f, true),
                        true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));
            }
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:chisel_stained_glass_pane", MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.50f, 0.99f, 0.99f, 0.99f, 0.85f, 0f, true),
                    true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // Ice: physical water-ice IOR 1.31 with slight blue-cyan absorption and atlas transmittance
            putProfile(new TranslucentMaterialProfile(
                    "vanilla:ice",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(TranslucentMaterialProfile.ICE_IOR, 0.86f, 0.94f, 1.00f, 0.85f, 0f, false),
                    true, true, false, 0.12f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // Water profiles: unified with existing WaterMaterial.java optics (IOR 1.33)
            putProfile(new TranslucentMaterialProfile(
                    "vanilla:water",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    WaterMaterial.surface(Layer.WATER),
                    false, false, false, 0f, 1, TranslucentFallbackPolicy.HOST_RASTER));

            putProfile(new TranslucentMaterialProfile(
                    "vanilla:water_cold",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    WaterMaterial.surface(Layer.WATER_COLD),
                    false, false, false, 0f, 1, TranslucentFallbackPolicy.HOST_RASTER));

            putProfile(new TranslucentMaterialProfile(
                    "vanilla:water_swamp",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    WaterMaterial.surface(Layer.WATER_SWAMP),
                    false, false, false, 0f, 1, TranslucentFallbackPolicy.HOST_RASTER));

            // BuildCraft crude oil: near-black volumetric liquid with heavy-crude IOR (1.55) for strong
            // clean Fresnel reflections (especially at grazing angles) and flat geometric normals.
            // Channels stay well above fp16 subnormals to avoid log(0) attenuation edge cases.
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:buildcraft_oil",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(TranslucentMaterialProfile.CRUDE_OIL_IOR, 0.02f, 0.016f, 0.012f, 0.12f, 0f, false),
                    false, false, false, 0f, 1, TranslucentFallbackPolicy.HOST_RASTER));

            // 2. GTNH 2.9.0 Industrial Glass profiles (verified from mod JAR bytecode + PNG RGBA histograms)
            // GLASS_PH_RESISTANT.png (meta 0): a0=0%, amid=75% (rgb=156,166,168, a=150), a255=25% -> slate-cyan lab glass
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_chemical_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.52f, 0.94f, 0.98f, 0.98f, 0.85f, 0f, true),
                    true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // NEUTRONIUM_COATED_UV_RESISTANT_GLASS.png (meta 1): a0=0%, amid=75% (amber-gold 255,192,0, a=128), a255=25%
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_uv_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.54f, 0.98f, 0.90f, 0.55f, 0.95f, 0f, true),
                    true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // REINFORCED_GLASS.png (meta 10): a0=50% (rgba=0,0,0,0), a255=50% (olive-steel frame) -> clear volume + diffuse overlay
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_reinforced_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.52f, 0.94f, 0.96f, 0.95f, 0.45f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // gtnhlanth:casing.shielded_accelerator_glass: a0=0%, amid=75% (cyan-steel 127,172,183, a=148), a255=25%
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_shielding_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.58f, 0.92f, 0.95f, 0.98f, 0.95f, 0f, true),
                    true, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // NANITE_SHIELDING_FRAME.png (meta 5): a0=0%, amid=100% (electric sapphire 0,95,255, a=153), a255=0%
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_nanite_shielding_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.60f, 0.72f, 0.88f, 1.00f, 1.25f, 0f, false),
                    true, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // EXOFOUNDRY_GLASS.png & CTM 0..4.png (gt.blockglass1@7): opaque gold/black checkered frame (a=255)
            // + uniform dark smoked interior (rgb=(46,44,44), a=72). Keep diffuseLayer=true for the crisp frame
            // and use a calibrated smoked volume tint so full cubes stay clear and reflective rather than black.
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_exofoundry_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.56f, 0.76f, 0.77f, 0.80f, 1.40f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // NANOCHIP_GLASS.png (meta 8): a255=44% silver-gray frame + amid=56% pure black rgb=(0,0,0) a=150 ->
            // diffuseLayer=true + calibrated dark smoked volume so interior stays translucent rather than pitch-black.
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_nanochip_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.58f, 0.48f, 0.50f, 0.54f, 1.20f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // BEC_GLASS.png (meta 9): a0=0%, amid=100% (pale crystal-silver 230,230,230, a=87), a255=0%
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_bec_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.62f, 0.96f, 0.98f, 1.00f, 1.35f, 0f, false),
                    true, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // OMNI_PURPOSE_INFINITY_FUSED_GLASS.png (meta 2, 16x144 anim): amid=75% orchid-violet (229,148,234, a=89)
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_exotic_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.65f, 0.97f, 0.86f, 0.99f, 1.15f, 0f, true),
                    true, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // GLASS_QUARK_CONTAINMENT.png (meta 3, 16x320 anim): amid=54% electric cyan-blue (0,118,230, a=113), a255=46%
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_quark_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.66f, 0.70f, 0.92f, 1.00f, 1.25f, 0f, true),
                    true, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // HAWKING_GLASS.png (meta 4): amid=77% deep violet (127,0,179, a=89), a255=23% royal purple frame
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_hawking_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.70f, 0.90f, 0.78f, 1.00f, 1.35f, 0f, true),
                    true, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // GLASS_TINTED_INDUSTRIAL_*.png (metas 0..2, 4..15): amid=100% pure dyed industrial glass (a=149)
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_tinted_industrial_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.52f, 0.96f, 0.96f, 0.96f, 1.25f, 0f, false),
                    true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // GLASS_TINTED_INDUSTRIAL_BLACK.png (meta 3): amid=100% rgb=(0,0,0) a=149 -> calibrated dark smoked volume
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gt_tinted_industrial_glass_black",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.52f, 0.22f, 0.22f, 0.24f, 1.00f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // GoodGenerator:antimatterContainmentCasing.png: a0=56% (a0rgb=0,0,0), a255=44% steel frame -> diffuse overlay
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:gg_antimatter_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.62f, 0.92f, 0.96f, 0.99f, 1.20f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // BloodArsenal:blood_stained_glass.png: a0=0%, amid=100% crimson (195,27,18, a=101)
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:blood_stained_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.52f, 0.92f, 0.45f, 0.40f, 1.35f, 0f, false),
                    true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // Botania:manaGlass.png: a0=0%, amid=100% luminous azure (177,189,255, a=51), light=15
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:botania_mana_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.52f, 0.84f, 0.89f, 1.00f, 1.55f, 0f, false),
                    true, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // Botania:elfGlass0..3.png: a0=0%, amid=100% luminous aquamarine (177,253,255, a=54), light=15
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:botania_elf_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.53f, 0.80f, 0.99f, 1.00f, 1.55f, 0f, false),
                    true, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // Botania:bifrost.png (16x288 anim): a0=0%, amid=100% animated rainbow prism (a=45), light=15
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:botania_bifrost_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.58f, 0.97f, 0.97f, 0.99f, 1.65f, 0f, false),
                    true, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // Thaumcraft:warded_glass_1..47.png (32x32 CTM): bronze frame (a255) + arcane steel-blue pane (a=53..65)
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:thaumcraft_warded_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.56f, 0.76f, 0.86f, 0.96f, 1.35f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // TecTech:blockQuantumGlass.png: deep navy frame (a255=23%) + sapphire pane (0,73,131, a=66); inner backfaces stripped
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:tectech_quantum_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.65f, 0.36f, 0.68f, 0.96f, 1.35f, 0f, true),
                    false, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // TecTech:blockSpatiallyTranscendentGravitationalLens.png: royal violet frame (44%) + magenta-violet lens (152,42,152, a=95)
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:tectech_godforge_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.74f, 0.80f, 0.44f, 0.86f, 1.30f, 0f, true),
                    false, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // EnderIO:blockFusedQuartz (Pass 0, ConnectedTextureRenderer): all 6 metas share IOR 1.52 across connected groups
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:enderio_fused_quartz",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.52f, 0.95f, 0.97f, 0.98f, 0.55f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.CUTOUT));

            putProfile(new TranslucentMaterialProfile(
                    "gtnh:enderio_enlightened_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.52f, 0.99f, 0.97f, 0.91f, 0.65f, 0f, true),
                    false, true, true, 0f, 0, TranslucentFallbackPolicy.CUTOUT));

            putProfile(new TranslucentMaterialProfile(
                    "gtnh:enderio_dark_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.52f, 0.26f, 0.28f, 0.32f, 0.95f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.CUTOUT));

            // BWBlocksGlass.shouldSideBeRendered culls against ANY BWBlocksGlass regardless of tier metadata,
            // Keep one lower IOR across the tiers, including where a shared face is culled.
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:bw_borosilicate_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(BARTWORKS_GLASS_IOR, 0.95f, 0.97f, 0.97f, 1.25f, 0f, true),
                    true, true, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            putProfile(new TranslucentMaterialProfile(
                    "gtnh:bw_high_tier_borosilicate_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(BARTWORKS_GLASS_IOR, 0.94f, 0.96f, 0.98f, 1.25f, 0f, true),
                    true, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // BW_ExtraGlass metas 1..5 (*Transparent.png): a0=77% (Universium has a0rgb=0,0,0), a255=23% -> diffuse overlay
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:bw_transparent_borosilicate_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(BARTWORKS_GLASS_IOR, 0.96f, 0.97f, 0.98f, 1.50f, 0f, true),
                    false, true, true, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));

            // IC2:blockAlloyGlass (blockAlloyGlass.png): Pass 0, a0=59%, a255=41% -> clear volume + diffuse frame overlay
            putProfile(new TranslucentMaterialProfile(
                    "gtnh:ic2_reinforced_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(1.54f, 0.94f, 0.96f, 0.95f, 0.45f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.CUTOUT));

            putProfile(new TranslucentMaterialProfile(
                    "gtnh:ae2_quartz_glass",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(TranslucentMaterialProfile.QUARTZ_GLASS_IOR, 0.95f, 0.98f, 0.99f, 0.50f, 0f, true),
                    false, true, false, 0f, 0, TranslucentFallbackPolicy.CUTOUT));

            putProfile(new TranslucentMaterialProfile(
                    "gtnh:ae2_quartz_lamp",
                    MaterialClass.PHYSICAL_TRANSLUCENT,
                    new TranslucentSurface(TranslucentMaterialProfile.QUARTZ_GLASS_IOR, 0.99f, 0.98f, 0.93f, 0.55f, 0f, true),
                    false, true, true, 0f, 0, TranslucentFallbackPolicy.CUTOUT));

            // 3. Vanilla block rules
            addRule(new BlockRule("minecraft:glass", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "vanilla:clear_glass", GeometryKind.FULL_CUBE, 0, TranslucentFallbackPolicy.CUTOUT, true));
            addRule(new BlockRule("minecraft:glass_pane", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "vanilla:clear_glass_pane", GeometryKind.CONNECTED_PANE, 0, TranslucentFallbackPolicy.CUTOUT, true));
            addRule(new BlockRule("minecraft:stained_glass", 0, 15, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "vanilla:stained_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("minecraft:stained_glass_pane", 0, 15, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "vanilla:stained_glass_pane", GeometryKind.CONNECTED_PANE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule(TerrainOptics.FUTURE_GLASS, 0, 15, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:future_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule(TerrainOptics.ZTONES_GLASS, 0, 15, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:ztones_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule(TerrainOptics.TINKERS_STAINED_GLASS, 0, 15, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:tinkers_stained_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule(TerrainOptics.TINKERS_STAINED_GLASS_PANE, 0, 15, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:tinkers_stained_glass_pane", GeometryKind.CONNECTED_PANE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            for (int family = 0; family < ChiselGlass.BLOCKS.size(); family++) {
                String id = ChiselGlass.BLOCKS.get(family);
                int stride = family == ChiselGlass.FORESTRY ? 16 : 1;
                for (int meta = 0; meta < 16; meta += stride) {
                    addRule(new BlockRule(id, meta, meta + stride - 1, MaterialClass.PHYSICAL_TRANSLUCENT,
                            ChiselGlass.layer(family, meta).profileId(), GeometryKind.FULL_CUBE, 1,
                            TranslucentFallbackPolicy.HOST_RASTER, true));
                }
            }
            for (String id : ChiselGlass.PANE_BLOCKS) {
                addRule(new BlockRule(id, 0, ChiselGlass.PANE_STYLES - 1, MaterialClass.PHYSICAL_TRANSLUCENT,
                        "gtnh:chisel_stained_glass_pane", GeometryKind.CONNECTED_PANE, 1,
                        TranslucentFallbackPolicy.HOST_RASTER, true));
                addRule(new BlockRule(id, 8, 8 + ChiselGlass.PANE_STYLES - 1, MaterialClass.PHYSICAL_TRANSLUCENT,
                        "gtnh:chisel_stained_glass_pane", GeometryKind.CONNECTED_PANE, 1,
                        TranslucentFallbackPolicy.HOST_RASTER, true));
            }
            addRule(new BlockRule("minecraft:ice", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "vanilla:ice", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("minecraft:water", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "vanilla:water", GeometryKind.FLUID_SURFACE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("minecraft:flowing_water", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "vanilla:water", GeometryKind.FLUID_SURFACE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // 4. Verified GTNH 2.9.0 GlassTier (0~61) + IC2 / Lanthanides industrial glass rules
            // gregtech:gt.blockglass1 (BlockGlass1.java, getRenderBlockPass() == 1, GTRendererCasing)
            addRule(new BlockRule("gregtech:gt.blockglass1", 0, 0, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_chemical_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("gregtech:gt.blockglass1", 1, 1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_uv_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("gregtech:gt.blockglass1", 2, 2, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_exotic_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("gregtech:gt.blockglass1", 3, 3, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_quark_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("gregtech:gt.blockglass1", 4, 4, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_hawking_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("gregtech:gt.blockglass1", 5, 5, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_nanite_shielding_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            // Meta 6 is Spinmatron_Chamber_Grate — NOT glass! Keep as cutout.
            addRule(new BlockRule("gregtech:gt.blockglass1", 6, 6, MaterialClass.CUTOUT,
                    null, GeometryKind.EXCLUDED_NON_TRANSLUCENT, 1, TranslucentFallbackPolicy.CUTOUT, true));
            addRule(new BlockRule("gregtech:gt.blockglass1", 7, 7, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_exofoundry_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("gregtech:gt.blockglass1", 8, 8, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_nanochip_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("gregtech:gt.blockglass1", 9, 9, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_bec_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("gregtech:gt.blockglass1", 10, 10, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_reinforced_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // gregtech:gt.blocktintedglass (BlockTintedIndustrialGlass.java, meta 0..15, pass 1, GTRendererCasing)
            addRule(new BlockRule("gregtech:gt.blocktintedglass", 0, 15, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_tinted_industrial_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("gregtech:gt.blocktintedglass", 3, 3, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_tinted_industrial_glass_black", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // bartworks:BW_TieredGlass (BWBlocksGlass.java, meta 0..10 HV..UXV, pass 1, standard cube)
            addRule(new BlockRule("bartworks:BW_TieredGlass", 0, 5, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:bw_borosilicate_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("bartworks:BW_TieredGlass", 6, 10, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:bw_high_tier_borosilicate_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // bartworks:BW_ExtraGlass (BWBlocksGlass2.java, meta 0=ThoriumYttrium, meta 1..5=Transparent Reinforced, pass 1)
            addRule(new BlockRule("bartworks:BW_ExtraGlass", 0, 0, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:bw_borosilicate_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("bartworks:BW_ExtraGlass", 1, 5, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:bw_transparent_borosilicate_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // GoodGenerator:antimatterContainmentCasing (BlockFrame.java, pass 1, standard cube, binary alpha)
            addRule(new BlockRule("GoodGenerator:antimatterContainmentCasing", 0, 0, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gg_antimatter_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // BloodArsenal:blood_stained_glass (BlockBloodStainedGlass.java, pass 1, standard cube)
            addRule(new BlockRule("BloodArsenal:blood_stained_glass", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:blood_stained_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // Botania:manaGlass / elfGlass / bifrostPerm (pass 1, standard cube, light 15)
            addRule(new BlockRule("Botania:manaGlass", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:botania_mana_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("Botania:elfGlass", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:botania_elf_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("Botania:bifrostPerm", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:botania_bifrost_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // Thaumcraft:blockCosmeticOpaque@2 (Warded Glass, pass 1, 47-icon CTM ISBRH; metas 0/1 are Amber)
            addRule(new BlockRule("Thaumcraft:blockCosmeticOpaque", 2, 2, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:thaumcraft_warded_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // TecTech Quantum Glass & Gravitational Lens (pass 1, RenderDoubleSidedGlass with inner backfaces stripped)
            addRule(new BlockRule("tectech:tile.quantumGlass", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:tectech_quantum_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("tectech:tile.spatiallyTranscendentGravitationalLens", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:tectech_godforge_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // EnderIO:blockFusedQuartz (meta 0..5, pass 0, ConnectedTextureRenderer; painted blocks auto-fallback)
            addRule(new BlockRule("EnderIO:blockFusedQuartz", 0, 1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:enderio_fused_quartz", GeometryKind.FULL_CUBE, 0, TranslucentFallbackPolicy.CUTOUT, true));
            addRule(new BlockRule("EnderIO:blockFusedQuartz", 2, 3, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:enderio_enlightened_glass", GeometryKind.FULL_CUBE, 0, TranslucentFallbackPolicy.CUTOUT, true));
            addRule(new BlockRule("EnderIO:blockFusedQuartz", 4, 5, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:enderio_dark_glass", GeometryKind.FULL_CUBE, 0, TranslucentFallbackPolicy.CUTOUT, true));

            // AE2 Quartz Glass & Vibrant Quartz Glass (pass 0, RenderQuartzGlass; GlassFrame stays in CUTOUT)
            addRule(new BlockRule("appliedenergistics2:tile.BlockQuartzGlass", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:ae2_quartz_glass", GeometryKind.FULL_CUBE, 0, TranslucentFallbackPolicy.CUTOUT, true));
            addRule(new BlockRule("appliedenergistics2:tile.BlockQuartzLamp", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:ae2_quartz_lamp", GeometryKind.FULL_CUBE, 0, TranslucentFallbackPolicy.CUTOUT, true));

            // gtnhlanth:casing.shielded_accelerator_glass (BlockShieldedAccGlass.java, pass 1, standard cube)
            addRule(new BlockRule("gtnhlanth:casing.shielded_accelerator_glass", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:gt_shielding_glass", GeometryKind.FULL_CUBE, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // IC2:blockAlloyGlass (BlockTexGlass.java, pass 0, standard cube)
            addRule(new BlockRule("IC2:blockAlloyGlass", -1, -1, MaterialClass.PHYSICAL_TRANSLUCENT,
                    "gtnh:ic2_reinforced_glass", GeometryKind.FULL_CUBE, 0, TranslucentFallbackPolicy.CUTOUT, true));

            // 5. Remaining custom ISBRH / CTM glass blocks kept in safe HOST_RASTER fallback
            addRule(new BlockRule("Railcraft:glass", -1, -1, MaterialClass.ALPHA_BLEND,
                    "gtnh:gt_tinted_industrial_glass", GeometryKind.CUSTOM_CTM_HOST_FALLBACK, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("chisel:glass", -1, -1, MaterialClass.ALPHA_BLEND,
                    "vanilla:clear_glass", GeometryKind.CUSTOM_CTM_HOST_FALLBACK, 0, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("chisel:glass2", -1, -1, MaterialClass.ALPHA_BLEND,
                    "vanilla:clear_glass", GeometryKind.CUSTOM_CTM_HOST_FALLBACK, 0, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("chisel:glass_pane", -1, -1, MaterialClass.ALPHA_BLEND,
                    "vanilla:clear_glass_pane", GeometryKind.CUSTOM_CTM_HOST_FALLBACK, 0, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("chisel:ice", -1, -1, MaterialClass.ALPHA_BLEND,
                    "vanilla:ice", GeometryKind.CUSTOM_CTM_HOST_FALLBACK, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // 6. Dynamic TESR containers, tanks, crystal chests, and transparent multipart pipes -> HOST_RASTER fallback
            addRule(new BlockRule("ae2fc:certus_quartz_tank", -1, -1, MaterialClass.ALPHA_BLEND,
                    null, GeometryKind.TANK_OR_TESR_HOST_FALLBACK, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("OpenBlocks:tank", -1, -1, MaterialClass.ALPHA_BLEND,
                    null, GeometryKind.TANK_OR_TESR_HOST_FALLBACK, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("BuildCraft|Factory:tankBlock", -1, -1, MaterialClass.ALPHA_BLEND,
                    null, GeometryKind.TANK_OR_TESR_HOST_FALLBACK, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("TConstruct:LavaTank", -1, -1, MaterialClass.ALPHA_BLEND,
                    null, GeometryKind.TANK_OR_TESR_HOST_FALLBACK, 1, TranslucentFallbackPolicy.HOST_RASTER, true));
            addRule(new BlockRule("IronChest:BlockIronChest", 5, 5, MaterialClass.ALPHA_BLEND,
                    null, GeometryKind.TANK_OR_TESR_HOST_FALLBACK, 1, TranslucentFallbackPolicy.HOST_RASTER, true));

            // 7. Built-in fluid mappings. Capture still checks the actual world block and renderer.
            fluidRules.put("water", "vanilla:water");
            fluidRules.put("oil", "gtnh:buildcraft_oil");
            return this;
        }

        public Builder putProfile(TranslucentMaterialProfile profile) {
            Objects.requireNonNull(profile, "profile");
            profiles.put(profile.id().toLowerCase(Locale.ROOT), profile);
            return this;
        }

        public Builder addRule(BlockRule rule) {
            Objects.requireNonNull(rule, "rule");
            rulesByBlock.computeIfAbsent(rule.registryName(), ignored -> new ArrayList<>()).add(rule);
            return this;
        }

        public Builder putFluidRule(String fluidName, String profileId) {
            String key = fluidName.trim().toLowerCase(Locale.ROOT);
            if (profileId == null || profileId.isBlank() || "host_raster".equalsIgnoreCase(profileId)) {
                fluidRules.remove(key);
            } else {
                fluidRules.put(key, profileId.trim().toLowerCase(Locale.ROOT));
            }
            return this;
        }

        public Builder respectResourcePack(boolean respect) {
            this.respectResourcePack = respect;
            return this;
        }

        public Builder thinWallGlassPanes(boolean thinWall) {
            this.thinWallGlassPanes = thinWall;
            return this;
        }

        public Builder industrialGlassEnabled(boolean enabled) {
            this.industrialGlassEnabled = enabled;
            return this;
        }

        public TranslucentMaterialRegistry build() {
            return new TranslucentMaterialRegistry(this);
        }
    }
}
