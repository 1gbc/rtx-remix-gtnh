package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeometryDepthMaskTest {
    @Test
    void aSmallWindowBehindTheCameraDoesNotFillAnEntireSectionMask() {
        var frustum = forwardFrustum();
        var box = DepthBounds.read(FloatBuffer.wrap(new float[]{0, 0, 10, 1, 1, 11}));
        var window = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(1, 6, 0, 0, 0, 0, null, box);
        assertTrue(GeometryDepthMask.sectionInFrustum(frustum, 0, 0, -4));
        assertFalse(GeometryDepthMask.meshInFrustum(frustum, window, 0, 0, -4));
        assertTrue(GeometryDepthMask.meshInFrustum(frustum, window, 0, 0, -16));
    }

    private static Matrix4f forwardViewProjection() {
        var projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 256f);
        var view = new Matrix4f().lookAt(0f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f);
        return projection.mul(view);
    }

    private static FrustumIntersection forwardFrustum() {
        return new FrustumIntersection(forwardViewProjection());
    }

    @Test
    void sectionInFrustumKeepsVisibleAndPaddedEdgeSectionsAndRejectsBehindCamera() {
        var frustum = forwardFrustum();
        assertTrue(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, -32f),
                "section directly in front of camera must stay visible");
        assertTrue(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, -17f),
                "section within 2-block BOUNDS_PADDING of near plane must stay visible");
        assertFalse(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, 16f),
                "section completely behind camera must be frustum-culled");
        assertFalse(GeometryDepthMask.sectionInFrustum(frustum, 128f, -8f, -32f),
                "section far outside the right frustum plane must be culled");
        assertFalse(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, -320f),
                "section beyond the far plane must be culled");
    }

    @Test
    void boxInClipFrustumTracksLocalBoundsAndRejectsOffscreenParts() {
        var vp = forwardViewProjection();
        var bounds = DepthBounds.read(FloatBuffer.wrap(new float[] {
                0f, 0f, 0f,
                1f, 0f, 0f,
                0f, 1f, 1f
        }));
        assertTrue(bounds.valid());
        assertEquals(0f, bounds.minX());
        assertEquals(1f, bounds.maxZ());

        var inFront = new Matrix4f(vp).translate(-0.5f, -0.5f, -10f);
        assertTrue(GeometryDepthMask.boxInClipFrustum(inFront, bounds),
                "unit chest directly ahead of camera must be visible");

        var straddlingNear = new Matrix4f(vp).translate(-0.5f, -0.5f, -0.5f);
        assertTrue(GeometryDepthMask.boxInClipFrustum(straddlingNear, bounds),
                "part straddling the near plane must stay visible");

        var rotated = new Matrix4f(vp).translate(0f, 0f, -8f).rotateY((float) Math.toRadians(45.0));
        assertTrue(GeometryDepthMask.boxInClipFrustum(rotated, bounds),
                "rotated part in view must stay visible");

        var behind = new Matrix4f(vp).translate(-0.5f, -0.5f, 4f);
        assertFalse(GeometryDepthMask.boxInClipFrustum(behind, bounds),
                "part completely behind camera must be culled");

        var offRight = new Matrix4f(vp).translate(40f, 0f, -10f);
        assertFalse(GeometryDepthMask.boxInClipFrustum(offRight, bounds),
                "part outside right clip plane must be culled");

        var pastFar = new Matrix4f(vp).translate(-0.5f, -0.5f, -300f);
        assertFalse(GeometryDepthMask.boxInClipFrustum(pastFar, bounds),
                "part beyond far plane must be culled");

        assertTrue(GeometryDepthMask.boxInClipFrustum(behind, DepthBounds.UNBOUNDED),
                "unbounded fallback must never cull");
        assertFalse(DepthBounds.read(FloatBuffer.wrap(new float[] { Float.NaN, 0f, 0f })).valid(),
                "non-finite vertices must degrade to unbounded");
    }
}
