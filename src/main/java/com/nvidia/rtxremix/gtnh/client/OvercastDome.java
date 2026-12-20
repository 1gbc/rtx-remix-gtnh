package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoDomeEXT;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.core.RemixTextureStore;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Port of NVIDIA upstream {@code SkyRenderer.updateWeatherDomeLight}: overlays the
 * shipped HDR BC6H overcast dome texture ({@code textures/overcast_thunderstorm_bc6u.dds})
 * via C API 0.19.0 {@link LightInfoDomeEXT#setOpacity(float)} alpha blending during rain/thunder.
 */
final class OvercastDome implements AutoCloseable {
    static final String RELATIVE_PATH = "textures/overcast_thunderstorm_bc6u.dds";
    private static final float UPDATE_DELTA = 1.0e-4f;

    private final RemixTextureStore textures;
    private final Path texturePath;
    private long textureHandle;
    private boolean failed;
    private float lastOpacity = -1.0f;
    private float lastIntensity = -1.0f;
    private boolean active;

    OvercastDome(RemixTextureStore textures, Path gameDirectory) {
        this.textures = textures;
        this.texturePath = gameDirectory.resolve(RELATIVE_PATH);
    }

    boolean isAvailable() {
        return !failed && (textureHandle != 0 || Files.isRegularFile(texturePath));
    }

    boolean active() {
        return active;
    }

    /**
     * Returns an updated {@link LightInfo} when the overcast dome light needs to be created/updated,
     * {@code null} when unchanged or inactive. Sets {@link #active()} accordingly.
     */
    LightInfo prepare(float opacity, float intensity) {
        if (opacity <= 0.0f || !ensureTexture()) {
            active = false;
            lastOpacity = -1.0f;
            lastIntensity = -1.0f;
            return null;
        }
        active = true;
        if (Math.abs(opacity - lastOpacity) <= UPDATE_DELTA
                && Math.abs(intensity - lastIntensity) <= UPDATE_DELTA) {
            return null;
        }
        lastOpacity = opacity;
        lastIntensity = intensity;
        return buildOvercastLight(textureHandle, opacity, intensity);
    }

    static LightInfo buildOvercastLight(long textureHandle, float opacity, float intensity) {
        var domeExt = new LightInfoDomeEXT();
        domeExt.setColorTexture(textureHandle);
        domeExt.setOpacity(opacity);
        domeExt.setBlendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA);
        return LightInfo.builder()
                .radiance(intensity, intensity, intensity)
                .domeExt(domeExt)
                .build();
    }

    void resetLightState() {
        active = false;
        lastOpacity = -1.0f;
        lastIntensity = -1.0f;
    }

    private boolean ensureTexture() {
        if (textureHandle != 0) return true;
        if (failed) return false;
        if (!Files.isRegularFile(texturePath)) {
            failed = true;
            RemixClient.LOG.info("RTX Remix overcast dome texture not present at {}; using clear-sky rain dimming.",
                    texturePath);
            return false;
        }
        try {
            // Retained sky lights validate and retain their dome texture in this same scene.
            textureHandle = textures.createFromFile(texturePath.toAbsolutePath().toString());
            if (textureHandle == 0) {
                throw new IllegalStateException("Remix returned null overcast texture handle");
            }
            RemixClient.LOG.info("RTX Remix loaded upstream HDR overcast weather dome {}.", RELATIVE_PATH);
            return true;
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            RemixClient.LOG.warn("RTX Remix overcast weather dome unavailable; using clear-sky rain dimming.", error);
            return false;
        }
    }

    @Override
    public void close() {
        resetLightState();
        if (textureHandle != 0) {
            textures.destroy(textureHandle);
            textureHandle = 0;
        }
        failed = false;
    }
}
