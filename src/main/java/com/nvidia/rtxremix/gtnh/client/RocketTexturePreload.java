package com.nvidia.rtxremix.gtnh.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/** Decode one loaded Galacticraft or GalaxySpace rocket at a time. The worker never touches the game or GL. */
final class RocketTexturePreload {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private int attempted;
    private int cooldown;
    private CompletableFuture<Pixels> pending;
    private ResourceLocation location;

    record Pixels(int width, int height, int[] argb) {}

    static int tier(String name) {
        return switch (name) {
            case "micdoodle8.mods.galacticraft.planets.asteroids.entities.EntityTier3Rocket" -> 3;
            case "galaxyspace.core.entity.rocket.EntityTier4Rocket" -> 4;
            case "galaxyspace.core.entity.rocket.EntityTier5Rocket" -> 5;
            case "galaxyspace.core.entity.rocket.EntityTier6Rocket" -> 6;
            case "galaxyspace.core.entity.rocket.EntityTier7Rocket" -> 7;
            case "galaxyspace.core.entity.rocket.EntityTier8Rocket" -> 8;
            default -> 0;
        };
    }

    static Pixels decode(byte[] bytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width > 2048 || height > 2048) return null;
                var image = reader.read(0);
                return new Pixels(width, height, image.getRGB(0, 0, width, height, null, 0, width));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    void tick(Minecraft game) {
        if (game.theWorld == null || attempted == -1) return;
        try {
            prepare(game);
        } catch (RuntimeException | LinkageError error) {
            // Optional preloading must never disable the renderer or replace a host fallback.
            reset();
            attempted = -1;
            RemixClient.LOG.debug("Skipping rocket preloading for this world", error);
        }
    }

    private void prepare(Minecraft game) {
        if (pending == null && cooldown-- > 0) return;
        var textures = game.getTextureManager();
        if (pending != null) {
            if (!pending.isDone()) return;
            var job = pending;
            pending = null;
            if (!job.isCompletedExceptionally() && textures.getTexture(location) == null) {
                var pixels = job.getNow(null);
                if (pixels != null) publish(textures, pixels);
            }
            return;
        }
        cooldown = 30;
        for (var entity : game.theWorld.loadedEntityList) {
            int tier = tier(entity.getClass().getName());
            if (tier == 0 || (attempted & (1 << tier)) != 0) continue;
            attempted |= 1 << tier;
            location = new ResourceLocation(tier == 3 ? "galacticraftasteroids" : "galaxyspace",
                    "textures/model/tier" + tier + "rocket.png");
            if (textures.getTexture(location) != null) continue;
            try {
                var resource = game.getResourceManager().getResource(location);
                try (var stream = resource.getInputStream()) {
                    if (resource.hasMetadata()) {
                        // Close the metadata stream and let SimpleTexture apply custom pack settings.
                        resource.getMetadata("texture");
                        continue;
                    }
                    byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
                    if (bytes.length <= MAX_BYTES) pending = CompletableFuture.supplyAsync(() -> decode(bytes));
                }
            } catch (IOException | RuntimeException ignored) {
                // The normal host lookup remains available on first draw.
            }
            break;
        }
    }

    private void publish(TextureManager textures, Pixels pixels) {
        int old = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        var texture = new ReadyTexture(location, pixels);
        try {
            if (textures.loadTexture(location, texture)) {
                RemixClient.LOG.debug("Prepared rocket texture {} before first draw", location);
            }
        } catch (RuntimeException | LinkageError error) {
            if (textures.getTexture(location) != texture) texture.deleteGlTexture();
            throw error;
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, old);
        }
    }

    void reset() {
        if (pending != null) pending.cancel(false);
        pending = null;
        location = null;
        attempted = cooldown = 0;
    }

    /** The texture manager owns the texture and uses the standard resource path for all reloads. */
    private static final class ReadyTexture extends SimpleTexture {
        private Pixels first;

        ReadyTexture(ResourceLocation location, Pixels first) {
            super(location);
            this.first = first;
        }

        @Override public void loadTexture(IResourceManager resources) throws IOException {
            if (first == null) {
                super.loadTexture(resources);
                return;
            }
            var pixels = first;
            first = null;
            int handle = getGlTextureId();
            TextureUtil.allocateTexture(handle, pixels.width(), pixels.height());
            TextureUtil.uploadTexture(handle, pixels.argb(), pixels.width(), pixels.height());
        }
    }
}
