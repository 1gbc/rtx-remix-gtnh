package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.terrain.Ae2ModelCapture;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasAe2Build;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainBuild;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainCoverage;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentBuild;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentCapture;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentProvenance;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import com.nvidia.rtxremix.gtnh.terrain.TerrainVertexFormat;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkBuildOutput;
import org.embeddedt.embeddium.impl.render.chunk.compile.ChunkTaskOutput;
import org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkJobResult;
import org.embeddedt.embeddium.impl.render.chunk.compile.sorting.QuadPrimitiveType;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkMeshFormats;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.region.RenderRegionManager", remap = false)
public abstract class RenderRegionManagerMixin {
    // Angelica 2.2.53 clears the region's section array on renderer replacement without
    // disposing every RenderSection. Keep the lifetime marker, not the old manager, alive.
    @Unique private final AtomicBoolean remixGtnh$released = new AtomicBoolean();

    @Inject(method = "delete", at = @At("HEAD"), require = 0)
    private void remixGtnh$releaseRegionMeshes(CommandList commandList, CallbackInfo ci) {
        remixGtnh$released.set(true);
    }

    @Inject(method = "uploadMeshes", at = @At("HEAD"), require = 0)
    private void remixGtnh$captureMeshes(CommandList commandList,
            Collection<ChunkJobResult.Success<? extends ChunkTaskOutput>> results,
            Runnable graphUpdateTrigger, CallbackInfo ci) {
        RemixClient.markTerrainHook();
        if (!RemixClient.wantsTerrainCapture()) return;
        var released = remixGtnh$released;
        boolean captureAe2 = Ae2ModelCapture.enabled();
        boolean translucentProvenance = CeleritasTranslucentProvenance.enabled();
        for (var result : results) {
            if (result.output() instanceof ChunkBuildOutput build && !build.render.isDisposed()) {
                var buffers = new ArrayList<TerrainScene.RawSurface>(2);
                CeleritasTranslucentCapture.Input translucent = null;
                var ae2Snapshot = captureAe2 && build instanceof CeleritasAe2Build ae2 ? ae2.remixGtnh$ae2Snapshot() : null;
                var translucentSnapshot = translucentProvenance && build instanceof CeleritasTranslucentBuild carrier
                        ? carrier.remixGtnh$translucentProvenance() : null;
                boolean opaqueComplete = !captureAe2 || (ae2Snapshot != null && ae2Snapshot.coversOpaque(build.buildTime));
                for (var entry : build.meshes.entrySet()) {
                    var pass = entry.getKey();
                    boolean transparent = (RemixClient.wantsCeleritasWater() || RemixClient.wantsPhysicalGlass())
                            && pass.name().equals("translucent")
                            && pass.primitiveType() == QuadPrimitiveType.TRIANGULATED;
                    if (!transparent && !CeleritasTerrainCoverage.captures(pass)) continue;
                    var vertices = entry.getValue().vertexBuffer();
                    if (vertices == null) {
                        if (!transparent) opaqueComplete = false;
                        continue;
                    }
                    TerrainVertexFormat format;
                    if (pass.vertexType() == ChunkMeshFormats.COMPACT) format = TerrainVertexFormat.COMPACT;
                    else if (pass.vertexType() == ChunkMeshFormats.VANILLA_LIKE) format = TerrainVertexFormat.VANILLA_LIKE;
                    else {
                        if (!transparent) opaqueComplete = false;
                        continue;
                    }
                    if (transparent) {
                        translucent = translucentProvenance
                                ? new CeleritasTranslucentCapture.Input(format, vertices.getDirectBuffer(),
                                        build.buildTime, translucentSnapshot, true)
                                : new CeleritasTranslucentCapture.Input(format, vertices.getDirectBuffer());
                        continue;
                    }
                    var layer = pass.supportsFragmentDiscard() ? TerrainScene.Layer.CUTOUT : TerrainScene.Layer.SOLID;
                    var surface = new TerrainScene.RawSurface(format, layer, vertices.getDirectBuffer());
                    if (captureAe2 && layer == TerrainScene.Layer.CUTOUT) {
                        buffers.addAll(Ae2ModelCapture.captureCeleritasCutout(surface, build.buildTime, ae2Snapshot));
                    } else if (layer == TerrainScene.Layer.SOLID) {
                        buffers.add(0, surface);
                    } else {
                        buffers.add(surface);
                    }
                }
                if (translucent == null && translucentProvenance && translucentSnapshot != null
                        && translucentSnapshot.hasEnclosedFluid()
                        && RemixClient.wantsCeleritasWater() && RemixClient.wantsModFluids()) {
                    translucent = new CeleritasTranslucentCapture.Input(TerrainVertexFormat.FORGE,
                            ByteBuffer.allocate(0), build.buildTime, translucentSnapshot, true);
                }
                var section = build.render;
                RemixClient.capture(new TerrainSection(section.getOriginX(), section.getOriginY(),
                        section.getOriginZ(), section, () -> released.get() || section.isDisposed(), opaqueComplete), build.buildTime, buffers,
                        translucent);
            }
        }
    }

    @Inject(method = "uploadMeshes", at = @At("RETURN"), require = 0)
    private void remixGtnh$markUploadedMeshes(CommandList commandList,
            Collection<ChunkJobResult.Success<? extends ChunkTaskOutput>> results,
            Runnable graphUpdateTrigger, CallbackInfo ci) {
        // Celeritas also updates lastBuiltFrame for index-only re-sorts. Those leave geometry unchanged.
        for (var result : results) {
            if (result.output() instanceof ChunkBuildOutput build && !build.render.isDisposed()
                    && build.render instanceof CeleritasTerrainBuild version) {
                version.remixGtnh$meshUploaded(build.buildTime);
            }
        }
    }

}
