package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;

public interface CeleritasTerrainBuild {
    TerrainSection.Build remixGtnh$build(int x, int y, int z);
    int remixGtnh$meshVersion();
    void remixGtnh$meshUploaded(int version);
}
