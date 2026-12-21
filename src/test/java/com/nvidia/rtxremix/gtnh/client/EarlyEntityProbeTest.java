package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EarlyEntityProbeTest {
    @Test
    void onlyProportionalReducedDepthCanEnterTheExperiment() {
        assertTrue(RemixSession.pass0Resolution(1280, 720, 1280, 720, false));
        assertTrue(RemixSession.pass0Resolution(1280, 720, 853, 480, true));
        assertTrue(RemixSession.pass0Resolution(1280, 720, 640, 360, true));
        assertFalse(RemixSession.pass0Resolution(1280, 720, 853, 480, false));
        assertFalse(RemixSession.pass0Resolution(1280, 720, 1280, 360, true));
        assertFalse(RemixSession.pass0Resolution(1280, 720, 427, 240, true));
        assertFalse(RemixSession.pass0Resolution(1280, 720, 0, 0, true));
    }

    @Test
    void directOutputRequiresEveryPartAndNoUnexpectedParts() {
        // Six-part quadruped, eight-part chicken and one three-part double chest.
        assertTrue(EarlyEntityProbe.completePublication(14, 1, 14, 3));
        assertFalse(EarlyEntityProbe.completePublication(14, 1, 12, 3));
        assertFalse(EarlyEntityProbe.completePublication(14, 1, 14, 6));
        assertTrue(EarlyEntityProbe.completePublication(18, 2, 18, 6));
        assertFalse(EarlyEntityProbe.completePublication(18, 2, 17, 7));
        assertFalse(EarlyEntityProbe.completePublication(18, 2, 18, 3));
        assertTrue(EarlyEntityProbe.completePublication(6, 0, 6, 0));
        assertTrue(EarlyEntityProbe.completePublication(0, 1, 0, 3));
        assertTrue(EarlyEntityProbe.completePublication(6, 1, 6, 3));
        assertFalse(EarlyEntityProbe.completePublication(6, 1, 5, 3));
        assertFalse(EarlyEntityProbe.completePublication(6, 1, 6, 2));
        assertFalse(EarlyEntityProbe.completePublication(6, 0, 6, 1));
        assertFalse(EarlyEntityProbe.completePublication(0, 1, 1, 3));
    }

    @Test
    void excludedCandidatesStillDetectUnexpectedDraws() {
        var samples = new EarlyEntityProbe.Samples();
        samples.record(false, 0, false, false, false);
        samples.record(false, 1, true, true, true);
        assertEquals(2, samples.culled);
        assertEquals(1, samples.unexpected);
        assertEquals(0, samples.visible);
        assertEquals(0, samples.missing);
        assertEquals(0, samples.matched);
    }

    @Test
    void visibleCandidatesRequireCallbacksGeometryAndWarmMaterial() {
        var samples = new EarlyEntityProbe.Samples();
        samples.record(true, 0, false, false, false);
        samples.record(true, 6, false, true, true);
        samples.record(true, 6, true, false, false);
        samples.record(true, 6, true, true, false);
        samples.record(true, 6, true, true, true);
        assertEquals(5, samples.visible);
        assertEquals(1, samples.missing);
        assertEquals(1, samples.mismatch);
        assertEquals(1, samples.cold);
        assertEquals(1, samples.material);
        assertEquals(1, samples.matched);
    }

    @Test
    void followsShortestYawAcrossWrap() {
        assertEquals(180f, EarlyEntityProbe.yaw(179f, -179f, 0.5f));
        assertEquals(-180f, EarlyEntityProbe.yaw(-179f, 179f, 0.5f));
        assertEquals(-90f, EarlyEntityProbe.yaw(0f, 180f, 0.5f));
    }

    @Test
    void interpolatesBeforeApplyingChestEasing() {
        float open = -(float) Math.PI / 2;
        assertEquals(0f, EarlyEntityProbe.lidRotation(0, 1, 0), 1e-6f);
        assertEquals(open, EarlyEntityProbe.lidRotation(0, 1, 1));
        assertEquals(open * 0.875f, EarlyEntityProbe.lidRotation(0, 1, 0.5f), 1e-6f);
        assertEquals(open * 0.875f, EarlyEntityProbe.lidRotation(1, 0, 0.5f), 1e-6f);
    }
}
