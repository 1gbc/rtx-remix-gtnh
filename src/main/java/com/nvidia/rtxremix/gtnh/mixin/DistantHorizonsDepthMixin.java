package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.openGl.GlDhMetaRenderer", remap = false)
public abstract class DistantHorizonsDepthMixin {
    @Shadow public abstract int getActiveDepthTextureId();
    @Shadow public abstract int getActiveColorTextureId();

    @Inject(method = "copyToMcTexture", at = @At("TAIL"), require = 0)
    private void remixGtnh$depth(@Coerce Object param, CallbackInfo ci) {
        RemixClient.distantDepth(getActiveDepthTextureId(), getActiveColorTextureId(), param);
    }
}
