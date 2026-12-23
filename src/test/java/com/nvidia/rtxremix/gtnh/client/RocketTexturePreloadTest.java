package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class RocketTexturePreloadTest {
    @Test
    void preparesExactArgbIncludingTransparentTexelsAndLeavesUnknownDataToTheHost() throws Exception {
        var source = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        int[] pixels = {0xff020304, 0x00446688, 0x40214161, 0x7fee9933};
        source.setRGB(0, 0, 2, 2, pixels, 0, 2);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(source, "png", bytes);
        var image = RocketTexturePreload.decode(bytes.toByteArray());
        assertNotNull(image);
        assertEquals(2, image.width());
        assertEquals(2, image.height());
        assertArrayEquals(pixels, image.argb());
        assertNull(RocketTexturePreload.decode(new byte[12]));
    }

    @Test
    void onlyPreparesKnownRocketRendererRegistrations() {
        assertEquals(3, RocketTexturePreload.tier(
                "micdoodle8.mods.galacticraft.planets.asteroids.entities.EntityTier3Rocket"));
        assertEquals(6, RocketTexturePreload.tier("galaxyspace.core.entity.rocket.EntityTier6Rocket"));
        assertEquals(0, RocketTexturePreload.tier("other.EntityTier6Rocket"));
        assertEquals(0, RocketTexturePreload.tier("galaxyspace.core.entity.rocket.EntityTier3Rocket"));
        assertEquals(0, RocketTexturePreload.tier("galaxyspace.core.entity.rocket.EntityTier6RocketExtra"));
    }
}
