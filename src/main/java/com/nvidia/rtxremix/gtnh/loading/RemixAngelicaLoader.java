package com.nvidia.rtxremix.gtnh.loading;

import com.gtnewhorizon.gtnhmixins.ILateMixinLoader;
import com.gtnewhorizon.gtnhmixins.LateMixin;
import cpw.mods.fml.relauncher.FMLLaunchHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@LateMixin
public final class RemixAngelicaLoader implements ILateMixinLoader {
    @Override
    public String getMixinConfig() { return "mixins.rtxremixgtnh.angelica.json"; }

    @Override
    public List<String> getMixins(Set<String> loadedMods) {
        if (!FMLLaunchHandler.side().isClient()) return List.of();
        var mixins = new ArrayList<String>();
        if (hasClass("tectech/thing/block/RenderForgeOfGods.class")) {
            mixins.add("GodforgeRenderMixin");
        }
        if (!loadedMods.contains("angelica")) return mixins;
        String dh = "com/seibel/distanthorizons/common/render/openGl/postProcessing/";
        if (Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.distantHorizons", "true"))
                && hasClass(dh + "copy/GlDhCopyShader.class")) {
            mixins.add("DistantHorizonsApplyMixin");
            if (Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.distantRtx", "true"))
                    && hasClass("com/seibel/distanthorizons/common/render/openGl/terrain/GlDhTerrainShaderProgram.class")
                    && hasClass("com/seibel/distanthorizons/common/render/openGl/glObject/buffer/GLVertexBuffer.class")) {
                mixins.add("DistantHorizonsBufferMixin");
                mixins.add("DistantHorizonsDrawMixin");
                if (hasClass("com/seibel/distanthorizons/common/render/openGl/GlDhMetaRenderer.class")) {
                    mixins.add("DistantHorizonsDepthMixin");
                }
            }
            if (hasClass("com/seibel/distanthorizons/forge17/RenderHelper.class")) mixins.add("DistantHorizonsWaterMixin");
            if (hasClass(dh + "fog/GlDhFogRenderer.class")) mixins.add("DistantHorizonsFogMixin");
            if (hasClass("com/seibel/distanthorizons/common/render/openGl/glObject/shader/GlShaderProgram.class")) {
                mixins.add("DistantHorizonsLightingMixin");
            }
            if (hasClass(dh + "fade/GlDhVanillaFadeShader.class")) mixins.add("DistantHorizonsFadeMixin");
        }
        String weatherMixin = hasWeatherBatchClass() ? "AngelicaWeatherBatchMixin" : "AngelicaWeatherMixin";
        mixins.addAll(List.of("RenderRegionManagerMixin", "CeleritasTerrainDrawMixin",
                "CeleritasSectionVersionMixin", "CeleritasTranslucentSortMixin", "AngelicaChestMeshMixin",
                weatherMixin, "CeleritasTerrainRangeMixin", "CeleritasOcclusionCullerInvoker"));
        if (hasDynamicLightsClass()) {
            mixins.add("AngelicaDynamicLightsMixin");
        }
        if (Boolean.getBoolean("rtxremix.gtnh.captureAe2") && loadedMods.contains("appliedenergistics2")) {
            mixins.addAll(List.of("CeleritasAe2BuildMixin", "CeleritasAe2MeshingMixin", "CeleritasAe2ThreadingMixin"));
        }
        boolean primaryScene = Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.primaryScene", "true"))
                || Boolean.getBoolean("rtxremix.gtnh.primaryTerrain")
                || Boolean.getBoolean("rtxremix.gtnh.sameFrameScene");
        boolean modFluids = primaryScene
                && Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.physicalGlass", "true"))
                && Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.modFluids", "true"));
        if (Boolean.parseBoolean(System.getProperty("rtxremix.gtnh.celeritasTranslucentProvenance", "true")) || modFluids) {
            mixins.addAll(List.of("CeleritasTranslucentBuildMixin", "CeleritasTranslucentMeshingMixin",
                    "CeleritasTranslucentFaceBuffersMixin", "CeleritasTranslucentFaceEncoderMixin"));
        }
        // The scheduling injection depends on Angelica's internal task descriptors.
        // Only auto-enable on the verified host. Preserve both explicit overrides.
        String extra = System.getProperty("rtxremix.gtnh.celeritasOffFrustumTerrain");
        var angelica = cpw.mods.fml.common.Loader.instance().getIndexedModList().get("angelica");
        if (extra != null ? Boolean.parseBoolean(extra)
                : primaryScene && angelica != null && "2.2.53".equals(angelica.getVersion())) {
            mixins.add("CeleritasOffFrustumMixin");
        }
        return mixins;
    }

    private static boolean hasClass(String resource) {
        var loader = RemixAngelicaLoader.class.getClassLoader();
        return loader != null && loader.getResource(resource) != null;
    }

    private static boolean hasWeatherBatchClass() {
        return hasClass("com/gtnewhorizons/angelica/render/WeatherRenderer$WeatherBatch.class");
    }

    private static boolean hasDynamicLightsClass() {
        return hasClass("com/gtnewhorizons/angelica/dynamiclights/DynamicLights.class");
    }
}
