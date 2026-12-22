package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class AtlasSpriteIndexTest {
    private record Sprite(int left, int top, int right, int bottom) implements AtlasSpriteIndex.Region {}

    @Test
    void preservesFirstMatchAndHalfOpenEdgesAcrossRowsAndPartialCells() {
        var index = new AtlasSpriteIndex<Sprite>();
        var a = new Sprite(30, 31, 66, 33);
        var b = new Sprite(32, 32, 67, 35);
        assertTrue(index.isEmpty());
        index.add(a, 67, 35);
        index.add(b, 67, 35);
        assertFalse(index.isEmpty());
        assertSame(a, index.at(30, 31));
        assertSame(a, index.at(32, 32));
        assertSame(a, index.at(65.99f, 32.99f));
        assertSame(b, index.at(66, 32));
        assertSame(b, index.at(32, 33));
        assertSame(b, index.at(66.9f, 34.9f));
        assertNull(index.at(67, 33));
        assertNull(index.at(32, 35));
        assertNull(index.at(29.99f, 32));
    }

    @Test
    void clearsSparseRowsForReloadAndRejectsNonFiniteOrOutOfRangeCoordinates() {
        var index = new AtlasSpriteIndex<Sprite>();
        var far = new Sprite(16368, 8176, 16384, 8192);
        index.add(far, 16384, 8192);
        assertSame(far, index.at(16383, 8191));
        assertNull(index.at(8191, 4096));
        index.clear();
        assertTrue(index.isEmpty());
        assertNull(index.at(16383, 8191));
        var origin = new Sprite(0, 0, 16, 16);
        index.add(origin, 16, 16);
        assertSame(origin, index.at(0, 0));
        for (float bad : new float[] {-0.01f, -32, 16, 32, 16384, Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY}) {
            assertNull(index.at(0, bad));
            assertNull(index.at(bad, 0));
        }
    }

    @Test
    void matchesInsertionOrderScanForOverlappingSpritesAndEmptyCells() {
        var index = new AtlasSpriteIndex<Sprite>();
        var sprites = new ArrayList<Sprite>();
        var random = new Random(1710);
        for (int i = 0; i < 240; i++) {
            int x = random.nextInt(480), y = random.nextInt(175);
            var sprite = new Sprite(x, y, x + random.nextInt(1, 65), y + random.nextInt(1, 65));
            sprites.add(sprite);
            index.add(sprite, 545, 241);
        }
        for (int i = 0; i < 10_000; i++) {
            float x = random.nextInt(550) + 0.5f, y = random.nextInt(246) + 0.5f;
            Sprite expected = null;
            for (var sprite : sprites) {
                if (x >= sprite.left && x < sprite.right && y >= sprite.top && y < sprite.bottom) {
                    expected = sprite;
                    break;
                }
            }
            assertSame(expected, index.at(x, y));
        }
    }
}
