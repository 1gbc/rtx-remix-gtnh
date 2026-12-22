package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static com.nvidia.rtxremix.gtnh.client.GraphicsSettings.useRayQueryRayGen;
import static org.junit.jupiter.api.Assertions.*;

class RayQueryModeTest {
    private static final String GPU = "NVIDIA GeForce RTX 5070/PCIe/SSE2";

    @Test void defaultsOnlyOnMeasuredRenderer() {
        assertTrue(useRayQueryRayGen(GPU, null, "1", "0"));
        assertFalse(useRayQueryRayGen(null, null, "1", "0"));
        assertFalse(useRayQueryRayGen("NVIDIA GeForce RTX 5070 Ti/PCIe/SSE2", null, "1", "0"));
        assertFalse(useRayQueryRayGen("NVIDIA GeForce RTX 5070 Laptop GPU/PCIe/SSE2", null, "1", "0"));
        assertFalse(useRayQueryRayGen(GPU, "false", "1", "0"));
    }

    @Test void explicitExperimentStillHonorsCustomOrUnknownRuntimeModes() {
        assertTrue(useRayQueryRayGen("other", "true", "1", "0"));
        assertFalse(useRayQueryRayGen(GPU, "true", "0", "0"));
        assertFalse(useRayQueryRayGen(GPU, "true", "1", "2"));
        assertFalse(useRayQueryRayGen(GPU, "true", null, null));
    }
}
