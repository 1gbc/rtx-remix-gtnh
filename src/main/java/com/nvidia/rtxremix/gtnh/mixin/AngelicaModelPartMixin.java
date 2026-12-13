package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizons.angelica.api.tesr.ModelPartMeshBuilder;
import com.gtnewhorizons.angelica.api.tesr.TesrMaterial;
import com.gtnewhorizons.angelica.rendering.tesr.TemplateBuffer;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.tesr.ModelPartBatcher", remap = false)
public abstract class AngelicaModelPartMixin {
    @Shadow private static ResourceLocation lastBoundLocation;

    // Keep verified animals out of shared atlas pages. A whole atlas layer can include unrelated models.
    @Inject(method = "atlasSlotFor(Lcom/gtnewhorizons/angelica/api/tesr/TesrMaterial;)Lcom/gtnewhorizons/angelica/rendering/tesr/EntityTextureAtlas$Slot;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void remixGtnh$separateAnimal(TesrMaterial material, CallbackInfoReturnable<Object> callback) {
        if (RemixClient.separateAnimalTexture()) callback.setReturnValue(null);
    }

    @WrapMethod(method = "partDraw", require = 0)
    private static boolean remixGtnh$capturePart(ModelRenderer model, float scale, ModelPartMeshBuilder builder,
            Operation<Boolean> original) {
        if (builder != null) return original.call(model, scale, builder);
        return RemixClient.renderWorldModelPart(model, scale, () -> original.call(model, scale, null));
    }

    // The two public queue methods submit cached item geometry. Vanilla ModelRenderer uses the private overload.
    @WrapMethod(method = "queueTemplate(Lcom/gtnewhorizons/angelica/rendering/tesr/TemplateBuffer;Lcom/gtnewhorizons/angelica/api/tesr/TesrMaterial;)Z",
            require = 0)
    private boolean remixGtnh$captureTemplate(TemplateBuffer template, TesrMaterial material,
            Operation<Boolean> original) {
        var effective = (TesrMaterial) RemixClient.prepareInstancedTemplateMaterial(template, lastBoundLocation,
                material);
        boolean queued = original.call(template, effective != null ? effective : material);
        if (queued) {
            RemixClient.captureInstancedTemplate(template, lastBoundLocation, material, effective != material);
        }
        return queued;
    }

    @WrapMethod(method = "queueTemplate(Lcom/gtnewhorizons/angelica/rendering/tesr/TemplateBuffer;Lcom/gtnewhorizons/angelica/api/tesr/TesrMaterial;Z)Z",
            require = 0)
    private boolean remixGtnh$captureTemplateWithOrdering(TemplateBuffer template, TesrMaterial material,
            boolean flushBefore, Operation<Boolean> original) {
        var effective = (TesrMaterial) RemixClient.prepareInstancedTemplateMaterial(template, lastBoundLocation,
                material);
        boolean queued = original.call(template, effective != null ? effective : material, flushBefore);
        if (queued) {
            RemixClient.captureInstancedTemplate(template, lastBoundLocation, material, effective != material);
        }
        return queued;
    }
}
