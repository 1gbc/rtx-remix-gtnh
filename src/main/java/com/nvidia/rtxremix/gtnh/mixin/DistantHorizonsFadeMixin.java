package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.openGl.postProcessing.fade.GlDhVanillaFadeShader", remap = false)
public abstract class DistantHorizonsFadeMixin {
    @Unique private float remixGtnh$start;
    @Unique private float remixGtnh$end;

    // Observe the actual block distances sent to vanilla_fade.frag, including DH's near-clip override.
    @ModifyArg(method = "onApplyUniforms", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lcom/seibel/distanthorizons/common/render/openGl/glObject/shader/GlShaderProgram;setUniform(IF)V"),
            index = 1, require = 0)
    private float remixGtnh$startFade(float distance) {
        return remixGtnh$start = distance;
    }

    @ModifyArg(method = "onApplyUniforms", at = @At(value = "INVOKE", ordinal = 1,
            target = "Lcom/seibel/distanthorizons/common/render/openGl/glObject/shader/GlShaderProgram;setUniform(IF)V"),
            index = 1, require = 0)
    private float remixGtnh$endFade(float distance) {
        return remixGtnh$end = distance;
    }

    @Inject(method = "onRender", at = @At("TAIL"), require = 0)
    private void remixGtnh$fade(CallbackInfo ci) {
        RemixClient.distantTerrainFaded(remixGtnh$start, remixGtnh$end);
    }
}
