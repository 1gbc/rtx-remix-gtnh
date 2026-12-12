package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.DistantMeshSource;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.openGl.glObject.buffer.GLVertexBuffer", remap = false)
public abstract class DistantHorizonsBufferMixin implements DistantMeshSource {
    @Unique private volatile byte[] remixGtnh$vertices;

    @Inject(method = "uploadBuffer", at = @At("HEAD"), require = 0)
    private void remixGtnh$capture(ByteBuffer data, int count, @Coerce Object method, int capacity, CallbackInfo ci) {
        remixGtnh$vertices = DistantMeshSource.copy(data, count);
    }

    @Override public byte[] remixGtnh$lodVertices() { return remixGtnh$vertices; }
}
