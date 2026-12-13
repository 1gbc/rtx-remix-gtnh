package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.forge17.RenderHelper", remap = false)
public abstract class DistantHorizonsWaterMixin {
    @Inject(method = "renderFade(Z)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void remixGtnh$preserveTranslucency(boolean transparent, CallbackInfo ci) {
        // The terrain and water programs now supply their own coverage. Applying
        // the vanilla fullscreen fade as well washes out the last host chunks.
        if (RemixClient.separateDistantLayers() || (transparent && RemixClient.preserveDistantTranslucency())) ci.cancel();
    }
}
