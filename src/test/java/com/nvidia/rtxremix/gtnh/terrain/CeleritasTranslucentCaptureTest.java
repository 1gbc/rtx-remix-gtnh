package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.util.IIcon;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CeleritasTranslucentCaptureTest {
    private static final CeleritasTranslucentCapture.SpriteBounds STILL =
            new CeleritasTranslucentCapture.SpriteBounds(0.25f, 0.25f, 0.5f, 0.5f);
    private static final CeleritasTranslucentCapture.SpriteBounds FLOWING =
            new CeleritasTranslucentCapture.SpriteBounds(0.5f, 0.5f, 0.75f, 0.75f);

    @Test
    void requiresEveryUvAndTheBlockBelowTheTopFaceToMatch() {
        var format = TerrainVertexFormat.VANILLA_LIKE;
        var vertices = ByteBuffer.allocate((4 * 4 + 1) * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        vertices.position(format.stride);
        quad(vertices, format, 2, 0.25f, 0.25f);
        quad(vertices, format, 3, 0.25f, 0.25f);
        // This quad uses a water sprite on a non-water block.
        quad(vertices, format, 4, 0.25f, 0.25f);
        // Three water UVs and one non-water UV must also be rejected.
        quad(vertices, format, 2, 0.25f, 0.25f);
        vertices.putFloat(vertices.position() - format.stride + 16, 0.80f);
        vertices.flip().position(format.stride);

        var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices), STILL, FLOWING,
                (x, y, z) -> {
                    assertEquals(0, y);
                    assertEquals(4, z);
                    return x == 2 ? TerrainScene.Layer.WATER : x == 3 ? TerrainScene.Layer.WATER_SWAMP : null;
                });

        assertEquals(2, surfaces.size());
        assertEquals(TerrainScene.Layer.WATER, surfaces.get(0).layer());
        assertEquals(TerrainScene.Layer.WATER_SWAMP, surfaces.get(1).layer());
        assertTrue(surfaces.stream().allMatch(surface -> surface.vertices().remaining() == 4 * format.stride));
        assertEquals(format.stride, vertices.position());
    }

    @Test
    void acceptsCompactFlowingWaterWithinOneUvStepAndKeepsItsProfile() {
        var format = TerrainVertexFormat.COMPACT;
        var vertices = ByteBuffer.allocate(4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        quad(vertices, format, 7, 0.5f - 1f / 131072, 0.5f);
        vertices.flip();
        var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices), STILL, FLOWING,
                (x, y, z) -> x == 7 && y == 0 && z == 4 ? TerrainScene.Layer.WATER_COLD : null);

        assertEquals(1, surfaces.size());
        assertEquals(TerrainScene.Layer.WATER_COLD, surfaces.get(0).layer());
        assertEquals(vertices, surfaces.get(0).vertices());
    }

    @Test
    void singleMaterialBorrowsOnlyTheInputWindowUntilTheSectionTakesOwnership() {
        var format = TerrainVertexFormat.VANILLA_LIKE;
        int quadBytes = 4 * format.stride;
        var vertices = ByteBuffer.allocateDirect(quadBytes * 4).order(ByteOrder.LITTLE_ENDIAN);
        vertices.position(quadBytes);
        quad(vertices, format, 2, 0.25f, 0.25f);
        quad(vertices, format, 3, 0.25f, 0.25f);
        vertices.flip().position(quadBytes);
        var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices),
                STILL, FLOWING, (x, y, z) -> TerrainScene.Layer.WATER_COLD, true);

        assertEquals(1, surfaces.size());
        var water = surfaces.get(0);
        assertEquals(TerrainScene.Layer.WATER_COLD, water.layer());
        assertFalse(water.owned());
        assertTrue(water.vertices().isDirect());
        assertEquals(quadBytes, vertices.position());
        assertEquals(vertices, water.vertices());
    }

    @Test
    void deferredWaterKeepsEveryUnclassifiedQuadForHostOcclusion() {
        var format = TerrainVertexFormat.VANILLA_LIKE;
        int quadBytes = 4 * format.stride;
        var vertices = ByteBuffer.allocate(quadBytes * 3).order(ByteOrder.LITTLE_ENDIAN);
        quad(vertices, format, 2, 0.25f, 0.25f);
        quad(vertices, format, 3, 0.25f, 0.25f);
        quad(vertices, format, 4, 0.08f, 0.08f);
        vertices.flip();
        var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices), STILL, FLOWING,
                (x, y, z) -> x == 2 ? TerrainScene.Layer.WATER : null, true);

        assertEquals(2, surfaces.size());
        assertEquals(TerrainScene.Layer.WATER, surfaces.get(0).layer());
        assertEquals(vertices.duplicate().limit(quadBytes), surfaces.get(0).vertices());
        assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, surfaces.get(1).layer());
        assertEquals(vertices.duplicate().position(quadBytes), surfaces.get(1).vertices());
        assertEquals(0, vertices.position());
    }

    @Test
    void bothLayoutsKeepEveryStainedGlassColorAndRejectAnUnmatchedSprite() {
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(18 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            var glassSprites = new CeleritasTranslucentCapture.GlassSprite[16];
            for (int dye = 0; dye < glassSprites.length; dye++) {
                float u = (dye % 4) * 0.25f, v = (dye / 4) * 0.25f;
                glassSprites[dye] = new CeleritasTranslucentCapture.GlassSprite(TerrainScene.Layer.STAINED_GLASS,
                        new CeleritasTranslucentCapture.SpriteBounds(u, v, u + 0.125f, v + 0.125f), null);
                quad(vertices, format, dye, u, v);
            }
            horizontal(vertices, format, 15, 16, 1, 8, 9, 0f, 0f);
            quad(vertices, format, 16, 0.75f, 0.75f);
            vertices.flip();

            var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices),
                    null, null, (x, y, z) -> null, (x, y, z) -> glassSprites[x], true);

            assertEquals(2, surfaces.size());
            assertEquals(TerrainScene.Layer.STAINED_GLASS, surfaces.get(0).layer());
            assertEquals(vertices.duplicate().limit(16 * quadBytes), surfaces.get(0).vertices());
            assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, surfaces.get(1).layer());
            assertEquals(vertices.duplicate().position(16 * quadBytes), surfaces.get(1).vertices());
        }
    }

    @Test
    void keepsPaneSidesAndNarrowEdgeUvsAndFallsBackForTheWholeUnsupportedPane() {
        var side = new CeleritasTranslucentCapture.SpriteBounds(0f, 0f, 0.125f, 0.125f);
        var cap = new CeleritasTranslucentCapture.SpriteBounds(0.25f, 0f, 0.375f, 0.125f);
        var pane = new CeleritasTranslucentCapture.GlassSprite(TerrainScene.Layer.STAINED_GLASS_PANE, side, cap);
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(4 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            verticalPaneFace(vertices, format, 6, 0f);
            horizontal(vertices, format, 6, 7, 0.999f, 4.4375f, 4.5625f, 0.25f, 0f);
            verticalPaneFace(vertices, format, 7, 0f);
            // The second pane also has a connected-texture edge outside the known sprite.
            horizontal(vertices, format, 7, 8, 0.999f, 4.4375f, 4.5625f, 0.5f, 0f);
            vertices.flip();

            var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices),
                    null, null, (x, y, z) -> null, (x, y, z) -> (x == 6 || x == 7) && y == 0 && z == 4 ? pane : null,
                    true);

            assertEquals(2, surfaces.size());
            assertEquals(TerrainScene.Layer.STAINED_GLASS_PANE, surfaces.get(0).layer());
            assertEquals(vertices.duplicate().limit(2 * quadBytes), surfaces.get(0).vertices());
            assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, surfaces.get(1).layer());
            assertEquals(vertices.duplicate().position(2 * quadBytes), surfaces.get(1).vertices());
        }
    }

    @Test
    void separatesClearGlassFromTheCutoutPassWhileRetainingEveryUnmatchedQuad() {
        var glass = new CeleritasTranslucentCapture.GlassSprite(TerrainScene.Layer.CLEAR_GLASS,
                List.of(STILL, FLOWING));
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(3 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            quad(vertices, format, 3, 0.25f, 0.25f);
            quad(vertices, format, 3, 0.50f, 0.50f);
            quad(vertices, format, 4, 0.25f, 0.25f);
            vertices.flip();
            var surfaces = CeleritasTranslucentCapture.classify(new CeleritasTranslucentCapture.Input(format, vertices),
                    null, null, (x, y, z) -> null, (x, y, z) -> x == 3 ? glass : null, TerrainScene.Layer.CUTOUT);

            assertEquals(2, surfaces.size());
            assertEquals(TerrainScene.Layer.CLEAR_GLASS, surfaces.get(0).layer());
            assertEquals(vertices.duplicate().limit(2 * quadBytes), surfaces.get(0).vertices());
            assertEquals(TerrainScene.Layer.CUTOUT, surfaces.get(1).layer());
            assertEquals(vertices.duplicate().position(2 * quadBytes), surfaces.get(1).vertices());
        }
    }

    @Test
    void iceAndWaterKeepSeparateMaterialsAndLeaveUnknownOrDisabledIceInTheHostLayer() {
        var ice = new CeleritasTranslucentCapture.GlassSprite(TerrainScene.Layer.ICE, FLOWING, null);
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(4 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            quad(vertices, format, 2, 0.5f, 0.5f);
            quad(vertices, format, 3, 0.25f, 0.25f);
            quad(vertices, format, 4, 0.5f, 0.5f);
            quad(vertices, format, 5, 0.75f, 0.75f);
            vertices.flip();

            var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices),
                    STILL, null, (x, y, z) -> x == 3 ? TerrainScene.Layer.WATER : null,
                    (x, y, z) -> x == 2 || x == 5 ? ice : null, true);
            assertEquals(List.of(TerrainScene.Layer.WATER, TerrainScene.Layer.ICE, TerrainScene.Layer.TRANSLUCENT_FALLBACK),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList());
            assertEquals(vertices.duplicate().position(quadBytes).limit(2 * quadBytes), surfaces.get(0).vertices());
            assertEquals(vertices.duplicate().limit(quadBytes), surfaces.get(1).vertices());
            assertEquals(vertices.duplicate().position(2 * quadBytes), surfaces.get(2).vertices());
        }
    }

    @Test
    void clearGlassOptOutKeepsEvenAnUnexpectedSpriteOutOfTheNativeCutoutMesh() {
        var host = new CeleritasTranslucentCapture.GlassSprite(TerrainScene.Layer.HOST_CUTOUT, List.of());
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(2 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            quad(vertices, format, 3, 0.75f, 0.75f);
            quad(vertices, format, 4, 0.25f, 0.25f);
            vertices.flip();
            var surfaces = CeleritasTranslucentCapture.classify(new CeleritasTranslucentCapture.Input(format, vertices),
                    null, null, (x, y, z) -> null, (x, y, z) -> x == 3 ? host : null, TerrainScene.Layer.CUTOUT);
            assertEquals(List.of(TerrainScene.Layer.HOST_CUTOUT, TerrainScene.Layer.CUTOUT),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList());
            assertEquals(vertices.duplicate().limit(quadBytes), surfaces.get(0).vertices());
            assertEquals(vertices.duplicate().position(quadBytes), surfaces.get(1).vertices());
        }
    }

    @Test
    void routesOpaqueOverlaysAndKeepsAnUnsupportedGlassBlockEntirelyInTheHost() {
        var glass = new CeleritasTranslucentCapture.GlassSprite(TerrainScene.Layer.CLEAR_GLASS, STILL, null);
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(7 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            quad(vertices, format, 2, 0.25f, 0.25f); // machine casing
            quad(vertices, format, 2, 0.50f, 0.25f); // machine panel
            quad(vertices, format, 3, 0.25f, 0.25f); // grass
            quad(vertices, format, 4, 0.25f, 0.25f); // alloy glass
            quad(vertices, format, 5, 0.25f, 0.25f); // clear glass seen through a resource pack
            quad(vertices, format, 5, 0.75f, 0.75f); // unknown texture on the same glass block
            quad(vertices, format, 6, 0.25f, 0.25f); // ordinary solid
            vertices.flip();

            var surfaces = CeleritasTranslucentCapture.classify(new CeleritasTranslucentCapture.Input(format, vertices),
                    null, null, (x, y, z) -> null, (x, y, z) -> x == 5 ? glass : null, TerrainScene.Layer.SOLID,
                    (x, y, z) -> switch (x) {
                        case 2 -> TerrainScene.Layer.MACHINE;
                        case 3 -> TerrainScene.Layer.GRASS_BLOCK;
                        case 4 -> TerrainScene.Layer.HOST_CUTOUT;
                        default -> null;
                    });

            assertEquals(List.of(TerrainScene.Layer.HOST_CUTOUT, TerrainScene.Layer.MACHINE,
                    TerrainScene.Layer.GRASS_BLOCK, TerrainScene.Layer.SOLID),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList());
            assertEquals(vertices.duplicate().position(3 * quadBytes).limit(6 * quadBytes), surfaces.get(0).vertices());
            assertEquals(vertices.duplicate().limit(2 * quadBytes), surfaces.get(1).vertices());
            assertEquals(7 * quadBytes, surfaces.stream().mapToInt(surface -> surface.vertices().remaining()).sum());
        }
    }

    @Test
    void capturesInwardWaterBackfaceWithoutPoisoningAdjacentGlass() {
        var glass = new CeleritasTranslucentCapture.GlassSprite(TerrainScene.Layer.STAINED_GLASS,
                new CeleritasTranslucentCapture.SpriteBounds(0f, 0f, 0.125f, 0.125f), null);
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(4 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            // Water block at x=5 meets stained glass at x=6 on the x=6 plane.
            verticalXFace(vertices, format, 6f, true, 0.5f, 0.5f);   // water outward (+X)
            verticalXFace(vertices, format, 6f, false, 0.5f, 0.5f);  // water inward backface (-X)
            verticalXFace(vertices, format, 6f, false, 0f, 0f);      // stained glass outward (-X)
            // Water block at section edge x=15 emits inward backface at x=16 (-X, -normal steps outside [0,16)).
            verticalXFace(vertices, format, 16f, false, 0.5f, 0.5f);
            vertices.flip();

            var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices),
                    STILL, FLOWING,
                    (x, y, z) -> (x == 5 || x == 15) && y == 0 && z == 4 ? TerrainScene.Layer.WATER : null,
                    (x, y, z) -> x == 6 && y == 0 && z == 4 ? glass : null,
                    true);

            assertEquals(List.of(TerrainScene.Layer.WATER, TerrainScene.Layer.STAINED_GLASS),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList());
            assertEquals(3 * quadBytes, surfaces.get(0).vertices().remaining());
            assertEquals(quadBytes, surfaces.get(1).vertices().remaining());
        }
    }

    @Test
    void acceptsAdditionalCtmGlassSpritesWhileStillRejectingUnknownSprites() {
        var base = new CeleritasTranslucentCapture.SpriteBounds(0f, 0f, 0.125f, 0.125f);
        var ctm = new CeleritasTranslucentCapture.SpriteBounds(0.25f, 0.25f, 0.375f, 0.375f);
        var ctmGlass = new CeleritasTranslucentCapture.GlassSprite(TerrainScene.Layer.STAINED_GLASS, List.of(base, ctm));
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(4 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            quad(vertices, format, 2, 0f, 0f);        // base sprite on x=2
            quad(vertices, format, 2, 0.25f, 0.25f);  // CTM connected sprite on x=2
            quad(vertices, format, 3, 0.25f, 0.25f);  // CTM sprite on x=3
            quad(vertices, format, 3, 0.75f, 0.75f);  // unknown sprite on x=3 forces atomic host fallback
            vertices.flip();

            var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices),
                    null, null, (x, y, z) -> null, (x, y, z) -> (x == 2 || x == 3) && y == 0 && z == 4 ? ctmGlass : null,
                    true);

            assertEquals(List.of(TerrainScene.Layer.STAINED_GLASS, TerrainScene.Layer.TRANSLUCENT_FALLBACK),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList());
            assertEquals(2 * quadBytes, surfaces.get(0).vertices().remaining());
            assertEquals(2 * quadBytes, surfaces.get(1).vertices().remaining());
        }
    }

    @Test
    void keepsExtraCtmPassesOutOfTheBaseGlassWhitelist() {
        assertTrue(AngelicaCtmSprites.appliesToBasePass(-1, false));
        assertTrue(AngelicaCtmSprites.appliesToBasePass(-1, true));
        for (int cutout = 0; cutout < 3; cutout++) {
            assertTrue(AngelicaCtmSprites.appliesToBasePass(cutout, false));
            assertFalse(AngelicaCtmSprites.appliesToBasePass(cutout, true));
        }
        assertFalse(AngelicaCtmSprites.appliesToBasePass(3, false));
        assertTrue(AngelicaCtmSprites.appliesToBasePass(3, true));
        for (int extra : new int[]{4, 5}) {
            assertFalse(AngelicaCtmSprites.appliesToBasePass(extra, false));
            assertFalse(AngelicaCtmSprites.appliesToBasePass(extra, true));
        }
    }

    @Test
    void upwardWaterSpriteCannotClaimWaterInTheBlockAbove() {
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            var vertices = ByteBuffer.allocate(4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            horizontal(vertices, format, 5, 6, 1, 4, 5, 0.5f, 0.5f);
            vertices.flip();
            var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices),
                    STILL, FLOWING, (x, y, z) -> x == 5 && y == 1 && z == 4 ? TerrainScene.Layer.WATER : null,
                    null, true);
            assertEquals(List.of(TerrainScene.Layer.TRANSLUCENT_FALLBACK),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList());
        }
    }

    @Test
    void provenanceSnapshotIsImmutableAndDowngradesOverridesTornAndContradictoryDraws() {
        var glass = new ProvenanceTestBlock(Material.glass, FLOWING);
        var other = new ProvenanceTestBlock(Material.glass, STILL);
        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        builder.recordPass1Draw(2, 0, 4, glass, 3, false, glass, 3, false);
        builder.recordPass1Draw(3, 0, 4, glass, 0, true, glass, 0, false);
        builder.recordPass1Draw(4, 0, 4, glass, 0, false, glass, 1, false);
        builder.recordPass1Draw(5, 0, 4, glass, 0, false, other, 0, false);
        builder.recordPass1Draw(7, 0, 4, glass, -1, false, glass, -1, false);

        var snapshot10 = builder.build(10);

        // Mutating the builder after build() must not affect the previously built snapshot.
        builder.recordPass1Draw(2, 0, 4, other, 3, false, other, 3, false);
        builder.recordPass1Draw(6, 0, 4, glass, 0, false, glass, 0, false);
        var snapshot11 = builder.build(11);

        assertTrue(snapshot10.matches(10, 2, 0, 4, glass, 3));
        assertFalse(snapshot10.matches(11, 2, 0, 4, glass, 3));
        assertFalse(snapshot10.matches(10, 2, 0, 4, glass, 4));
        assertFalse(snapshot10.matches(10, 2, 0, 4, glass, 19));
        assertFalse(snapshot10.matches(10, 2, 0, 4, other, 3));
        assertNull(snapshot10.at(6, 0, 4));
        assertNull(snapshot10.at(-1, 0, 4));
        assertNull(snapshot10.at(16, 0, 4));

        // Override, torn meta, and torn block identity must downgrade to AMBIGUOUS.
        assertEquals(CeleritasTranslucentProvenance.Entry.AMBIGUOUS, snapshot10.at(3, 0, 4));
        assertEquals(CeleritasTranslucentProvenance.Entry.AMBIGUOUS, snapshot10.at(4, 0, 4));
        assertEquals(CeleritasTranslucentProvenance.Entry.AMBIGUOUS, snapshot10.at(5, 0, 4));
        assertEquals(CeleritasTranslucentProvenance.Entry.AMBIGUOUS, snapshot10.at(7, 0, 4));
        assertFalse(snapshot10.matches(10, 3, 0, 4, glass, 0));
        assertFalse(snapshot10.matches(10, 4, 0, 4, glass, 0));
        assertFalse(snapshot10.matches(10, 5, 0, 4, glass, 0));

        // Contradictory repeated observation at (2, 0, 4) in snapshot11 downgrades to AMBIGUOUS.
        assertEquals(CeleritasTranslucentProvenance.Entry.AMBIGUOUS, snapshot11.at(2, 0, 4));
        assertFalse(snapshot11.matches(11, 2, 0, 4, glass, 3));
        assertFalse(snapshot11.matches(11, 2, 0, 4, other, 3));
        assertTrue(snapshot11.matches(11, 6, 0, 4, glass, 0));
    }

    @Test
    void provenancePreservesStableWaterAndGlassWhileRejectingStaleReplacementAndMetaMismatch() {
        var waterBlock = new ProvenanceTestBlock(Material.water, STILL);
        var glassBlock = new ProvenanceTestBlock(Material.glass, FLOWING);
        var otherBlock = new ProvenanceTestBlock(Material.glass, FLOWING);
        var air = new ProvenanceTestBlock(Material.air, STILL);
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, glassBlock, null);

        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        builder.recordPass1Draw(2, 0, 4, waterBlock, 0, false, waterBlock, 0, false);
        builder.recordPass1Draw(3, 0, 4, glassBlock, 0, false, glassBlock, 0, false);
        builder.recordPass1Draw(7, 0, 4, otherBlock, 0, false, otherBlock, 0, false);
        builder.recordPass1Draw(11, 0, 4, glassBlock, 1, false, glassBlock, 1, false);

        CeleritasTranslucentCapture.BlockAt liveBlockAt = (x, y, z) -> {
            if (y != 0 || z != 4) return air;
            if (x == 2) return waterBlock;
            if (x == 3 || x == 7 || x == 11) return glassBlock;
            return air;
        };
        builder.captureNeighborhood((x, y, z) -> x == 7 && y == 0 && z == 4 ? otherBlock : liveBlockAt.at(x, y, z),
                (x, y, z) -> x == 11 && y == 0 && z == 4 ? 1 : 0);
        var faces = new CeleritasTranslucentFaces.Builder();
        faces.record(0, 0, 2, 0, 4, STILL);
        faces.record(0, 4, 3, 0, 4, FLOWING);
        faces.record(0, 8, 7, 0, 4, FLOWING);
        faces.record(0, 12, 11, 0, 4, FLOWING);
        var snapshot = builder.build(7, faces.build(16));
        CeleritasTranslucentCapture.MetaAt liveMetaAt = (x, y, z) -> 0;
        CeleritasTranslucentCapture.WaterAt liveWaterAt = (x, y, z) ->
                x == 2 && y == 0 && z == 4 ? TerrainScene.Layer.WATER : null;

        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(4 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            quad(vertices, format, 2, 0.25f, 0.25f); // stable water
            quad(vertices, format, 3, 0.50f, 0.50f); // stable glass
            quad(vertices, format, 7, 0.50f, 0.50f); // stale block replacement
            quad(vertices, format, 11, 0.50f, 0.50f); // stale meta replacement
            vertices.flip();

            var input = new CeleritasTranslucentCapture.Input(format, vertices, 7, snapshot, true);
            var surfaces = CeleritasTranslucentCapture.capture(input, true, true, true, optics,
                    STILL, FLOWING, liveBlockAt, liveMetaAt, liveWaterAt);

            assertEquals(List.of(TerrainScene.Layer.WATER, TerrainScene.Layer.BW_BOROSILICATE_GLASS,
                            TerrainScene.Layer.TRANSLUCENT_FALLBACK),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList());
            assertEquals(quadBytes, surfaces.get(0).vertices().remaining());
            assertEquals(quadBytes, surfaces.get(1).vertices().remaining());
            assertEquals(2 * quadBytes, surfaces.get(2).vertices().remaining());

            var noFallback = CeleritasTranslucentCapture.capture(input, true, true, false, optics,
                    STILL, FLOWING, liveBlockAt, liveMetaAt, liveWaterAt);
            assertEquals(List.of(TerrainScene.Layer.WATER, TerrainScene.Layer.BW_BOROSILICATE_GLASS),
                    noFallback.stream().map(TerrainScene.RawSurface::layer).toList());
        }
    }

    @Test
    void repeatedSectionsReuseOnlyTheRequestedGlassVariantUntilTheAtlasChanges() {
        var reads = new int[16];
        var icon = new IIcon[] {new ProvenanceTestIcon(FLOWING)};
        var glass = new Block(Material.glass) {
            @Override public IIcon getIcon(int side, int meta) {
                reads[meta]++;
                return icon[0];
            }
        };
        var format = TerrainVertexFormat.VANILLA_LIKE;
        var vertices = ByteBuffer.allocate(4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        quad(vertices, format, 3, .5f, .5f);
        var input = new CeleritasTranslucentCapture.Input(format, vertices.flip());
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, glass, null);
        for (int i = 0; i < 3; i++) {
            var surfaces = CeleritasTranslucentCapture.capture(input, false, true, true, optics,
                    null, null, (x, y, z) -> glass, (x, y, z) -> 0, (x, y, z) -> null);
            assertEquals(TerrainScene.Layer.BW_BOROSILICATE_GLASS, surfaces.get(0).layer());
        }
        assertEquals(8, reads[0], "six sides once, then only the base icon per capture");
        assertEquals(0, reads[1], "unused variants must not be resolved");
        icon[0] = new ProvenanceTestIcon(STILL);
        var replaced = CeleritasTranslucentCapture.capture(input, false, true, true, optics,
                null, null, (x, y, z) -> glass, (x, y, z) -> 0, (x, y, z) -> null);
        assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, replaced.get(0).layer());
        var restitched = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, glass, null);
        var changed = CeleritasTranslucentCapture.capture(input, false, true, true, restitched,
                null, null, (x, y, z) -> glass, (x, y, z) -> 0, (x, y, z) -> null);
        assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, changed.get(0).layer());
    }

    @Test
    void adjoiningGlassFacesShareLiveNeighbourChecksOnlyWithinOneCapture() {
        var glass = new ProvenanceTestBlock(Material.glass, FLOWING);
        var air = new ProvenanceTestBlock(Material.air, STILL);
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, glass, null);
        CeleritasTranslucentCapture.BlockAt blocks = (x, y, z) ->
                (x == 3 || x == 4) && y == 0 && z == 4 ? glass : air;
        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        var faces = new CeleritasTranslucentFaces.Builder();
        var format = TerrainVertexFormat.COMPACT;
        var vertices = ByteBuffer.allocate(8 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        for (int x = 3; x <= 4; x++) {
            builder.recordPass1Draw(x, 0, 4, glass, 0, false, glass, 0, false);
            faces.record(0, (x - 3) * 4, x, 0, 4, FLOWING);
            quad(vertices, format, x, .5f, .5f);
        }
        builder.captureNeighborhood(blocks, (x, y, z) -> 0);
        var input = new CeleritasTranslucentCapture.Input(format, vertices.flip(), 7,
                builder.build(7, faces.build(8)), true);
        var reads = new int[1];
        var stable = CeleritasTranslucentCapture.capture(input, false, true, true, optics,
                null, null, blocks, (x, y, z) -> { reads[0]++; return 0; }, (x, y, z) -> null);
        assertEquals(TerrainScene.Layer.BW_BOROSILICATE_GLASS, stable.get(0).layer());
        assertEquals(4 * 3 * 3 + 2, reads[0], "overlapping neighbours plus both emitter checks");
        var changed = CeleritasTranslucentCapture.capture(input, false, true, true, optics,
                null, null, blocks, (x, y, z) -> x == 3 && y == -1 && z == 4 ? 1 : 0, (x, y, z) -> null);
        assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, changed.get(0).layer());
    }

    @Test
    void provenanceKeepsBorosilicateGlassBesideAnUnchangedExtendedMetadataFrame() {
        var glass = new ProvenanceTestBlock(Material.glass, FLOWING);
        var frame = new ProvenanceTestBlock(Material.iron, STILL);
        var air = new ProvenanceTestBlock(Material.air, STILL);
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, glass, null);
        // Glass is on a section edge. A GT frame stores the material in the low 12 bits.
        CeleritasTranslucentCapture.BlockAt blocks = (x, y, z) -> {
            if (y != 0 || z != 4) return air;
            if (x == 15) return glass;
            return x == 16 ? frame : air;
        };
        int frameMeta = 0x142;
        CeleritasTranslucentCapture.MetaAt metas = (x, y, z) -> blocks.at(x, y, z) == frame ? frameMeta : 0;
        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        builder.recordPass1Draw(15, 0, 4, glass, 0, false, glass, 0, false);
        builder.captureNeighborhood(blocks, metas);
        var faces = new CeleritasTranslucentFaces.Builder();
        faces.record(0, 0, 15, 0, 4, FLOWING);
        var snapshot = builder.build(12, faces.build(4));

        for (var format : List.of(TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE)) {
            var vertices = ByteBuffer.allocate(4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            quad(vertices, format, 15, 0.50f, 0.50f);
            vertices.flip();
            var input = new CeleritasTranslucentCapture.Input(format, vertices, 12, snapshot, true);
            var stable = CeleritasTranslucentCapture.capture(input, false, true, true, optics,
                    null, null, blocks, metas, (x, y, z) -> null);
            assertEquals(List.of(TerrainScene.Layer.BW_BOROSILICATE_GLASS),
                    stable.stream().map(TerrainScene.RawSurface::layer).toList());

            var changed = CeleritasTranslucentCapture.capture(input, false, true, true, optics,
                    null, null, blocks, (x, y, z) -> blocks.at(x, y, z) == frame ? frameMeta + 0x100 : 0,
                    (x, y, z) -> null);
            assertEquals(List.of(TerrainScene.Layer.TRANSLUCENT_FALLBACK),
                    changed.stream().map(TerrainScene.RawSurface::layer).toList());
        }
    }

    @Test
    void provenanceRejectsChangedNeighborsAcrossSectionEdgesAndAtWaterCorners() {
        var water = new ProvenanceTestBlock(Material.water, STILL);
        var glass = new ProvenanceTestBlock(Material.glass, FLOWING);
        var air = new ProvenanceTestBlock(Material.air, STILL);
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, glass, null);
        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        builder.recordPass1Draw(7, 0, 4, water, 0, false, water, 0, false);
        builder.recordPass1Draw(15, 0, 4, glass, 0, false, glass, 0, false);
        var faces = new CeleritasTranslucentFaces.Builder();
        faces.record(0, 0, 7, 0, 4, STILL);
        faces.record(0, 4, 15, 0, 4, FLOWING);
        var withoutNeighborhood = builder.build(12, faces.build(8));

        CeleritasTranslucentCapture.BlockAt blocks = (x, y, z) -> {
            if (y == 0 && z == 4 && (x == 15 || x == 16)) return glass;
            if ((x == 7 && y == 0 && z == 4) || (x == 8 && y == 1 && z == 5)) return water;
            return air;
        };
        CeleritasTranslucentCapture.WaterAt waterAt = (x, y, z) ->
                x == 7 && y == 0 && z == 4 ? TerrainScene.Layer.WATER : null;
        builder.captureNeighborhood(blocks, (x, y, z) -> 0);
        var snapshot = builder.build(12, faces.build(8));

        for (var format : List.of(TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE)) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(2 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            quad(vertices, format, 7, 0.25f, 0.25f);
            quad(vertices, format, 15, 0.50f, 0.50f);
            vertices.flip();
            var input = new CeleritasTranslucentCapture.Input(format, vertices, 12, snapshot, true);
            var stable = CeleritasTranslucentCapture.capture(input, true, true, true, optics,
                    STILL, FLOWING, blocks, (x, y, z) -> 0, waterAt);
            assertEquals(List.of(TerrainScene.Layer.WATER, TerrainScene.Layer.BW_BOROSILICATE_GLASS),
                    stable.stream().map(TerrainScene.RawSurface::layer).toList());

            var changed = CeleritasTranslucentCapture.capture(input, true, true, true, optics,
                    STILL, FLOWING, blocks,
                    (x, y, z) -> (x == 16 && y == 0 && z == 4) || (x == 8 && y == 1 && z == 5) ? 1 : 0, waterAt);
            assertEquals(1, changed.size());
            assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, changed.get(0).layer());
            assertEquals(vertices, changed.get(0).vertices());

            var incomplete = new CeleritasTranslucentCapture.Input(format, vertices, 12, withoutNeighborhood, true);
            var fallback = CeleritasTranslucentCapture.capture(incomplete, true, true, true, optics,
                    STILL, FLOWING, blocks, (x, y, z) -> 0, waterAt);
            assertEquals(1, fallback.size());
            assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, fallback.get(0).layer());
            assertEquals(vertices, fallback.get(0).vertices());
        }
    }

    @Test
    void buildFaceUsesItsEmittingBlockAndRejectsAnUnrecognizedSelectedSprite() {
        var glass = new ProvenanceTestBlock(Material.glass, FLOWING);
        var air = new ProvenanceTestBlock(Material.air, STILL);
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, glass, null);
        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        builder.recordPass1Draw(2, 0, 4, glass, 0, false, glass, 0, false);
        builder.recordPass1Draw(3, 0, 4, glass, 0, false, glass, 0, false);
        CeleritasTranslucentCapture.BlockAt blocks = (x, y, z) ->
                y == 0 && z == 4 && (x == 2 || x == 3) ? glass : air;
        builder.captureNeighborhood(blocks, (x, y, z) -> 0);
        var faces = new CeleritasTranslucentFaces.Builder();
        // An unsorted pass publishes buckets by direction, independently of the emission order.
        faces.record(2, 0, 3, 0, 4, FLOWING);
        faces.record(0, 0, 2, 0, 4, FLOWING);
        var truncated = builder.build(21, faces.build(4, 0, 4));
        assertNull(faces.build(4, 0, 8));
        faces.record(2, 4, 3, 0, 4, STILL);
        var snapshot = builder.build(21, faces.build(4, 0, 8));
        faces.reset();
        faces.record(0, 4, 3, 0, 4, FLOWING);
        assertNull(faces.build(4));

        for (var format : List.of(TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE)) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(3 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            // All three mesh quads appear to belong to cell 3 and their packed UVs fit FLOWING.
            quad(vertices, format, 3, 0.5f, 0.5f);
            quad(vertices, format, 3, 0.5f, 0.5f);
            quad(vertices, format, 3, 0.5f, 0.5f);
            vertices.flip();

            var input = new CeleritasTranslucentCapture.Input(format, vertices, 21, snapshot, true);
            var surfaces = CeleritasTranslucentCapture.capture(input, false, true, true, optics,
                    null, null, blocks, (x, y, z) -> 0, (x, y, z) -> null);
            assertEquals(List.of(TerrainScene.Layer.BW_BOROSILICATE_GLASS, TerrainScene.Layer.TRANSLUCENT_FALLBACK),
                    surfaces.stream().map(TerrainScene.RawSurface::layer).toList());
            assertEquals(quadBytes, surfaces.get(0).vertices().remaining());
            assertEquals(2 * quadBytes, surfaces.get(1).vertices().remaining());

            var missingFace = new CeleritasTranslucentCapture.Input(format, vertices, 21, truncated, true);
            var fallback = CeleritasTranslucentCapture.capture(missingFace, false, true, true, optics,
                    null, null, blocks, (x, y, z) -> 0, (x, y, z) -> null);
            assertEquals(List.of(TerrainScene.Layer.TRANSLUCENT_FALLBACK),
                    fallback.stream().map(TerrainScene.RawSurface::layer).toList());
            assertEquals(3 * quadBytes, fallback.get(0).vertices().remaining());
        }
    }

    @Test
    void provenanceMissingOrWrongVersionFailsClosedAndPreservesFallbackWhenRequested() {
        var waterBlock = new ProvenanceTestBlock(Material.water, STILL);
        var glassBlock = new ProvenanceTestBlock(Material.glass, FLOWING);
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, glassBlock, null);

        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        builder.recordPass1Draw(2, 0, 4, waterBlock, 0, false, waterBlock, 0, false);
        builder.recordPass1Draw(3, 0, 4, glassBlock, 0, false, glassBlock, 0, false);
        var faces = new CeleritasTranslucentFaces.Builder();
        faces.record(0, 0, 2, 0, 4, STILL);
        faces.record(0, 4, 3, 0, 4, FLOWING);
        var wrongVersion = builder.build(8, faces.build(8));

        CeleritasTranslucentCapture.BlockAt liveBlockAt = (x, y, z) ->
                y == 0 && z == 4 ? (x == 2 ? waterBlock : x == 3 ? glassBlock : null) : null;
        CeleritasTranslucentCapture.MetaAt liveMetaAt = (x, y, z) -> 0;
        CeleritasTranslucentCapture.WaterAt liveWaterAt = (x, y, z) ->
                x == 2 && y == 0 && z == 4 ? TerrainScene.Layer.WATER : null;

        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(2 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            quad(vertices, format, 2, 0.25f, 0.25f);
            quad(vertices, format, 3, 0.50f, 0.50f);
            vertices.flip();

            for (var snapshot : new CeleritasTranslucentProvenance.SectionSnapshot[]{null, wrongVersion}) {
                var input = new CeleritasTranslucentCapture.Input(format, vertices, 7, snapshot, true);
                var withFallback = CeleritasTranslucentCapture.capture(input, true, true, true, optics,
                        STILL, FLOWING, liveBlockAt, liveMetaAt, liveWaterAt);
                assertEquals(List.of(TerrainScene.Layer.TRANSLUCENT_FALLBACK),
                        withFallback.stream().map(TerrainScene.RawSurface::layer).toList());
                assertEquals(2 * quadBytes, withFallback.get(0).vertices().remaining());

                var withoutFallback = CeleritasTranslucentCapture.capture(input, true, true, false, optics,
                        STILL, FLOWING, liveBlockAt, liveMetaAt, liveWaterAt);
                assertTrue(withoutFallback.isEmpty());
            }
        }
    }

    @Test
    void capturesOilWithBothSpritesOnlyWhileTheBuildAndNeighborLevelsMatch() {
        var still = new ProvenanceTestIcon(STILL);
        var flowing = new ProvenanceTestIcon(FLOWING);
        var oil = new Block(Material.water) {
            @Override public IIcon getIcon(int side, int meta) { return side < 2 ? still : flowing; }
        };
        var air = new ProvenanceTestBlock(Material.air, STILL);
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, null, null, oil);
        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        builder.recordPass1Draw(15, 0, 4, oil, 2, false, oil, 2, false);
        CeleritasTranslucentCapture.BlockAt blocks =
                (x, y, z) -> y == 0 && z == 4 && (x == 15 || x == 16) ? oil : air;
        CeleritasTranslucentCapture.MetaAt levels = (x, y, z) -> blocks.at(x, y, z) == oil ? 2 : 0;
        builder.captureNeighborhood(blocks, levels);
        var faces = new CeleritasTranslucentFaces.Builder();
        faces.record(0, 0, 15, 0, 4, STILL);
        faces.record(0, 4, 15, 0, 4, FLOWING);
        var snapshot = builder.build(7, faces.build(8));

        for (var format : List.of(TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE)) {
            var vertices = ByteBuffer.allocate(8 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            horizontal(vertices, format, 15, 16, 0.65f, 4, 5, 0.25f, 0.25f);
            verticalXFace(vertices, format, 15.999f, true, 0.5f, 0.5f);
            vertices.flip();
            var input = new CeleritasTranslucentCapture.Input(format, vertices, 7, snapshot, true);
            var accepted = CeleritasTranslucentCapture.capture(input, false, true, true, optics,
                    null, null, blocks, levels, (x, y, z) -> null);
            assertEquals(TerrainScene.Layer.BUILDCRAFT_OIL, accepted.get(0).layer());
            assertEquals(vertices, accepted.get(0).vertices());

            var neighborChanged = CeleritasTranslucentCapture.capture(input, false, true, true, optics,
                    null, null, blocks, (x, y, z) -> x == 16 ? 3 : levels.at(x, y, z), (x, y, z) -> null);
            assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, neighborChanged.get(0).layer());
            assertEquals(vertices, neighborChanged.get(0).vertices());

            var noProvenance = new CeleritasTranslucentCapture.Input(format, vertices);
            var fallback = CeleritasTranslucentCapture.capture(noProvenance, false, true, true, optics,
                    null, null, blocks, levels, (x, y, z) -> null);
            assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, fallback.get(0).layer());

            faces.reset();
            faces.record(0, 0, 15, 0, 4, STILL);
            faces.record(0, 4, 15, 0, 4, (CeleritasTranslucentCapture.SpriteBounds) null);
            var unknownFace = new CeleritasTranslucentCapture.Input(format, vertices, 7,
                    builder.build(7, faces.build(8)), true);
            var unknown = CeleritasTranslucentCapture.capture(unknownFace, false, true, true, optics,
                    null, null, blocks, levels, (x, y, z) -> null);
            assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, unknown.get(0).layer());
            assertEquals(vertices, unknown.get(0).vertices());
            faces.reset();
        }
    }

    @Test
    void fluidVolumeKeepsOutwardFlowAndBottomInEachVertexFormat() {
        for (var format : TerrainVertexFormat.values()) {
            var raw = ByteBuffer.allocate(20 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            float[][] flow = {{15, 0.8f, 4}, {15, 0.6f, 5}, {16, 0.5f, 5}, {16, 0.7f, 4}};
            float[][] bottom = {{15, 0.001f, 5}, {15, 0.001f, 4}, {16, 0.001f, 4}, {16, 0.001f, 5}};
            for (int corner : new int[]{0, 3, 2, 1, 0, 1, 2, 3}) {
                var v = flow[corner];
                vertex(raw, format, v[0], v[1], v[2], 0.5f, 0.5f);
            }
            for (var v : bottom) vertex(raw, format, v[0], v[1], v[2], 0.25f, 0.25f);
            verticalXFace(raw, format, 15.999f, false, 0.5f, 0.5f);
            verticalXFace(raw, format, 15.999f, true, 0.5f, 0.5f);
            var remix = ByteBuffer.allocate(20 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
            format.transcode(raw.flip(), remix);
            int retained = TerrainFaceLayers.retainOutwardFluidFaces(remix, 20);
            assertEquals(12, retained);
            assertEquals(0, remix.position());
            assertEquals(retained * HardcodedVertex.STRIDE, remix.remaining());
            assertTrue(remix.getFloat(16) > 0);
            assertTrue(remix.getFloat(4 * HardcodedVertex.STRIDE + 16) < 0);
            assertTrue(remix.getFloat(8 * HardcodedVertex.STRIDE + 12) > 0);
            assertEquals(0.5f, remix.getFloat(24));
        }
    }

    private static final class ProvenanceTestIcon implements IIcon {
        private final CeleritasTranslucentCapture.SpriteBounds bounds;

        ProvenanceTestIcon(CeleritasTranslucentCapture.SpriteBounds bounds) {
            this.bounds = bounds;
        }

        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public float getMinU() { return bounds.minU(); }
        @Override public float getMaxU() { return bounds.maxU(); }
        @Override public float getInterpolatedU(double d) { return bounds.minU() + (bounds.maxU() - bounds.minU()) * (float) (d / 16.0); }
        @Override public float getMinV() { return bounds.minV(); }
        @Override public float getMaxV() { return bounds.maxV(); }
        @Override public float getInterpolatedV(double d) { return bounds.minV() + (bounds.maxV() - bounds.minV()) * (float) (d / 16.0); }
        @Override public String getIconName() { return "provenance_test"; }
    }

    private static final class ProvenanceTestBlock extends Block {
        private final IIcon icon;

        ProvenanceTestBlock(Material material, CeleritasTranslucentCapture.SpriteBounds bounds) {
            super(material);
            this.icon = new ProvenanceTestIcon(bounds);
        }

        @Override
        public IIcon getIcon(int side, int meta) {
            return icon;
        }
    }

    private static void verticalXFace(ByteBuffer output, TerrainVertexFormat format, float x, boolean positiveX,
            float u, float v) {
        if (positiveX) {
            vertex(output, format, x, 0f, 4f, u, v + 0.125f);
            vertex(output, format, x, 1f, 4f, u, v);
            vertex(output, format, x, 1f, 5f, u + 0.125f, v);
            vertex(output, format, x, 0f, 5f, u + 0.125f, v + 0.125f);
        } else {
            vertex(output, format, x, 0f, 5f, u, v + 0.125f);
            vertex(output, format, x, 1f, 5f, u, v);
            vertex(output, format, x, 1f, 4f, u + 0.125f, v);
            vertex(output, format, x, 0f, 4f, u + 0.125f, v + 0.125f);
        }
    }

    private static void quad(ByteBuffer output, TerrainVertexFormat format, float x, float u, float v) {
        horizontal(output, format, x, x + 1, 1, 4, 5, u, v);
    }

    @Test
    void copySurfacesReusesOwnedHeapBuffersWithoutCopyingBorrowedBuffers() {
        int quadBytes = 4 * TerrainVertexFormat.COMPACT.stride;
        var ownedBuffer = ByteBuffer.allocate(quadBytes);
        ownedBuffer.put(0, (byte) 42);
        var borrowedBuffer = ByteBuffer.allocate(quadBytes);
        borrowedBuffer.put(0, (byte) 77);

        var copied = TerrainScene.copySurfaces(List.of(
                TerrainScene.RawSurface.owned(TerrainVertexFormat.COMPACT, TerrainScene.Layer.WATER, ownedBuffer),
                new TerrainScene.RawSurface(TerrainVertexFormat.COMPACT, TerrainScene.Layer.SOLID, borrowedBuffer)),
                null);

        assertEquals(2, copied.size());
        assertSame(ownedBuffer.array(), copied.get(0).data(),
                "owned heap RawSurface must hand off its backing array with zero copy");
        assertNotSame(borrowedBuffer.array(), copied.get(1).data(),
                "borrowed RawSurface must still copy defensively");
        assertEquals((byte) 77, copied.get(1).data()[0]);
    }

    private static void horizontal(ByteBuffer output, TerrainVertexFormat format, float x0, float x1, float y,
            float z0, float z1, float u, float v) {
        vertex(output, format, x0, y, z0, u, v);
        vertex(output, format, x0, y, z1, u, v + 0.125f);
        vertex(output, format, x1, y, z1, u + 0.125f, v + 0.125f);
        vertex(output, format, x1, y, z0, u + 0.125f, v);
    }

    private static void verticalPaneFace(ByteBuffer output, TerrainVertexFormat format, float x, float u) {
        float z = 4.4375f;
        vertex(output, format, x, 0.001f, z, u, 0.125f);
        vertex(output, format, x, 0.999f, z, u, 0f);
        vertex(output, format, x + 1, 0.999f, z, u + 0.125f, 0f);
        vertex(output, format, x + 1, 0.001f, z, u + 0.125f, 0.125f);
    }

    private static void vertex(ByteBuffer output, TerrainVertexFormat format, float x, float y, float z, float u, float v) {
        if (format == TerrainVertexFormat.FORGE) {
            output.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v).putInt(-1).putLong(0);
            return;
        }
        if (format == TerrainVertexFormat.VANILLA_LIKE) {
            output.putFloat(x).putFloat(y).putFloat(z).putInt(-1).putFloat(u).putFloat(v).putLong(0);
            return;
        }
        int px = (int) ((x + 8) * 65536), py = (int) ((y + 8) * 65536), pz = (int) ((z + 8) * 65536);
        output.putShort((short) (px >>> 5)).putShort((short) (py >>> 5)).putShort((short) (pz >>> 5));
        output.putShort((short) ((px & 31) | (py & 31) << 5 | (pz & 31) << 10));
        output.putInt(-1);
        int tu = Math.round(u * 131072), tv = Math.round(v * 131072);
        output.putShort((short) (tu >>> 2)).putShort((short) (tv >>> 2));
        output.putInt((tu & 3) << 4 | (tv & 3) << 6).putInt(0);
    }
}
