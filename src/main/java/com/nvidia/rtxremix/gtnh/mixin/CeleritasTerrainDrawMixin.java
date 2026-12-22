package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizons.angelica.rendering.celeritas.AngelicaRenderSectionManager;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainCoverage;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainRange;
import org.embeddedt.embeddium.impl.render.chunk.ChunkRenderMatrices;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.viewport.CameraTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.celeritas.CeleritasWorldRenderer", remap = false)
public abstract class CeleritasTerrainDrawMixin {
    @WrapOperation(method = "drawChunkLayer", at = @At(value = "INVOKE",
            target = "Lcom/gtnewhorizons/angelica/rendering/celeritas/AngelicaRenderSectionManager;renderLayer(Lorg/embeddedt/embeddium/impl/render/chunk/ChunkRenderMatrices;Lorg/embeddedt/embeddium/impl/render/chunk/terrain/TerrainRenderPass;Lorg/embeddedt/embeddium/impl/render/viewport/CameraTransform;Lorg/embeddedt/embeddium/impl/render/viewport/CameraTransform;)V"),
            require = 0)
    private void remixGtnh$drawTerrain(AngelicaRenderSectionManager manager, ChunkRenderMatrices matrices,
            TerrainRenderPass pass, CameraTransform occlusionCamera, CameraTransform camera, Operation<Void> original) {
        if (manager.isInShadowPass()) {
            original.call(manager, matrices, pass, occlusionCamera, camera);
            return;
        }
        if (CeleritasTerrainCoverage.captures(pass)) {
            float distance = manager instanceof CeleritasTerrainRange range
                    ? range.remixGtnh$searchDistance() : Float.POSITIVE_INFINITY;
            RemixClient.renderAngelicaOpaqueTerrain(
                    coverage -> CeleritasTerrainCoverage.covers(manager, coverage, true),
                    coverage -> CeleritasTerrainCoverage.covers(manager, coverage, false),
                    CeleritasTerrainCoverage.residentRange(
                            (x, y, z) -> CeleritasOcclusionCullerInvoker.remixGtnh$isWithinRenderDistance(
                                    occlusionCamera, x, y, z, distance), manager::isSectionVisible),
                    () -> CeleritasTerrainCoverage.hasBlockEntityDraws(manager),
                    visitor -> CeleritasTerrainCoverage.visitBlockEntities(manager, visitor),
                    () -> CeleritasTerrainCoverage.hasEmptyTranslucentDraw(manager),
                    () -> original.call(manager, matrices, pass, occlusionCamera, camera));
            return;
        }
        RemixClient.renderCapturedTranslucent(() -> CeleritasTerrainCoverage.translucentDraw(manager, pass),
                () -> original.call(manager, matrices, pass, occlusionCamera, camera));
    }
}
