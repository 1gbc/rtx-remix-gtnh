package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.openGl.postProcessing.fog.GlDhFogRenderer", remap = false)
public abstract class DistantHorizonsFogMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
    private void remixGtnh$skipDistanceFog(CallbackInfo ci) {
        if (RemixClient.shadingDistantTerrain()) ci.cancel();
    }
}
