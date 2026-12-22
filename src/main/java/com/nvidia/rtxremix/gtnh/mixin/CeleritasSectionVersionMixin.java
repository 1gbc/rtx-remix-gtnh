package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainBuild;
import com.nvidia.rtxremix.core.TerrainSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.RenderSection", remap = false)
public abstract class CeleritasSectionVersionMixin implements CeleritasTerrainBuild {
    @Unique private int remixGtnh$geometryBuild = Integer.MIN_VALUE;

    @Unique private TerrainSection.Build remixGtnh$cachedBuild;

    @Override
    public TerrainSection.Build remixGtnh$build(int x, int y, int z) {
        var build = remixGtnh$cachedBuild;
        if (build == null || build.version() != remixGtnh$geometryBuild
                || build.x() != x || build.y() != y || build.z() != z) {
            remixGtnh$cachedBuild = build = new TerrainSection.Build(x, y, z, this, remixGtnh$geometryBuild);
        }
        return build;
    }

    @Override
    public int remixGtnh$meshVersion() { return remixGtnh$geometryBuild; }

    @Override
    public void remixGtnh$meshUploaded(int version) { remixGtnh$geometryBuild = version; }
}
