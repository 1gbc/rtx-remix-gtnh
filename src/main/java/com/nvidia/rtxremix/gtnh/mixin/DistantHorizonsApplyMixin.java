package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.openGl.postProcessing.copy.GlDhCopyShader", remap = false)
public abstract class DistantHorizonsApplyMixin {
    // TAIL excludes the early returns on missing targets and unavailable LOD textures.
    @Inject(method = {"renderToFrameBuffer", "renderToMcTexture"}, at = @At("TAIL"), require = 0)
    private void remixGtnh$applied(CallbackInfo ci) {
        RemixClient.distantTerrainApplied();
    }
}
