package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.nvidia.rtxremix.gtnh.client.DistantLighting;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.openGl.glObject.shader.GlShaderProgram", remap = false)
public abstract class DistantHorizonsLightingMixin {
    @Shadow @Final public int id;
    @Unique private DistantLighting remixGtnh$lighting;

    @ModifyExpressionValue(method = "<init>(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;)V",
            at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/common/render/openGl/glObject/shader/GlShader;loadFile(Ljava/lang/String;Z)Ljava/lang/String;"),
            require = 0)
    private String remixGtnh$terrainSource(String source, String vertex, String fragment, String[] attributes) {
        if (!DistantLighting.matches(vertex, fragment)) return source;
        if (remixGtnh$lighting == null) remixGtnh$lighting = new DistantLighting();
        return remixGtnh$lighting.patch(source);
    }

    @Inject(method = "bind", at = @At("RETURN"), require = 0)
    private void remixGtnh$lightTerrain(CallbackInfo ci) {
        if (remixGtnh$lighting != null) remixGtnh$lighting.bind(id);
    }

    @Inject(method = "unbind", at = @At("HEAD"), require = 0)
    private void remixGtnh$restoreSky(CallbackInfo ci) {
        if (remixGtnh$lighting != null) remixGtnh$lighting.unbind();
    }
}
