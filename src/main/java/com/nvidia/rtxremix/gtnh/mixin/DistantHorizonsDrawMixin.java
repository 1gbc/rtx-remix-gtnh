package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.DistantMeshSource;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.openGl.terrain.GlDhTerrainShaderProgram", remap = false)
public abstract class DistantHorizonsDrawMixin {
    @Unique private int remixGtnh$x, remixGtnh$y, remixGtnh$z;
    @Unique private boolean remixGtnh$hasX, remixGtnh$hasY, remixGtnh$position;

    @ModifyExpressionValue(method = "render", at = @At(value = "INVOKE",
            target = "Lcom/seibel/distanthorizons/core/pos/blockPos/DhBlockPos;getX()I"), require = 0)
    private int remixGtnh$x(int x) {
        remixGtnh$position = remixGtnh$hasY = false;
        remixGtnh$hasX = true;
        return remixGtnh$x = x;
    }

    @ModifyExpressionValue(method = "render", at = @At(value = "INVOKE",
            target = "Lcom/seibel/distanthorizons/core/pos/blockPos/DhBlockPos;getY()I"), require = 0)
    private int remixGtnh$y(int y) {
        remixGtnh$hasY = remixGtnh$hasX;
        return remixGtnh$y = y;
    }

    @ModifyExpressionValue(method = "render", at = @At(value = "INVOKE",
            target = "Lcom/seibel/distanthorizons/core/pos/blockPos/DhBlockPos;getZ()I"), require = 0)
    private int remixGtnh$z(int z) {
        remixGtnh$position = remixGtnh$hasY;
        remixGtnh$hasX = remixGtnh$hasY = false;
        return remixGtnh$z = z;
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
            target = "Lcom/seibel/distanthorizons/common/render/openGl/glObject/buffer/GLVertexBuffer;bind()V"), require = 0)
    private void remixGtnh$draw(@Coerce Object buffer, Operation<Void> original) {
        original.call(buffer);
        if (remixGtnh$position && buffer instanceof DistantMeshSource source) {
            RemixClient.distantBuffer(source.remixGtnh$lodVertices(), remixGtnh$x, remixGtnh$y, remixGtnh$z);
        } else {
            RemixClient.distantBuffer(null, 0, 0, 0);
        }
    }
}
