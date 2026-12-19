package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TranslucentRuntimeCapabilitiesTest {

    @Test
    void accuratelyReportsPinnedCapi0190SupportWithoutFabricatedFeatures() {
        var caps = TranslucentRuntimeCapabilities.current();
        assertEquals("0.19.0", caps.apiVersionString());
        assertEquals(TranslucentRuntimeCapabilities.PINNED_0_19_0, caps);
        assertTrue(caps.refractiveIndex());
        assertTrue(caps.transmittanceColor());
        assertTrue(caps.transmittanceMeasurementDistance());
        assertTrue(caps.transmittanceTexture());
        assertTrue(caps.thinWalledMode());
        assertTrue(caps.diffuseOverlayLayer());
        assertTrue(caps.surfaceNormalMap());
        assertTrue(caps.emissiveOverlay());
        // Verified absent from pinned C API 0.19.0 remix_c.h remixapi_MaterialInfoTranslucentEXT
        assertFalse(caps.roughTransmission());
        assertEquals("0.16.1", TranslucentRuntimeCapabilities.PINNED_0_16_1.apiVersionString());
        assertFalse(TranslucentRuntimeCapabilities.PINNED_0_16_1.roughTransmission());
    }
}
