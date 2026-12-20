package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.minecraft.community.clouds.CloudNoise;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.function.IntSupplier;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL11.GL_FOG;
import static org.lwjgl.opengl.GL11.GL_FOG_COLOR;
import static org.lwjgl.opengl.GL11.GL_FOG_END;
import static org.lwjgl.opengl.GL11.GL_FOG_MODE;
import static org.lwjgl.opengl.GL11.GL_FOG_START;
import static org.lwjgl.opengl.GL11.glFogf;
import static org.lwjgl.opengl.GL11.glFogfv;
import static org.lwjgl.opengl.GL45C.*;

@Lwjgl3Aware
final class SkyAtmosphere implements AutoCloseable {
    static final int WIDTH = 512;
    static final int HEIGHT = 256;
    static final int BYTES_PER_PIXEL = 8;
    private static final int DOME_BYTES = WIDTH * HEIGHT * BYTES_PER_PIXEL;
    private static final int HORIZON_BYTES = WIDTH * 4 * Float.BYTES;
    private static final int STATS_BYTES = 3 * 4 * Float.BYTES;
    static final float SUN_RADIUS = (float) Math.toRadians(0.265);
    private static final String SHADER = "/assets/rtxremixgtnh/shaders/sky_atmosphere.comp";
    private static final int[] DRAW_STATE = {GL_DEPTH_TEST, GL_CULL_FACE, GL_ALPHA_TEST};
    private static final String BACKGROUND = """
            #version 330 core
            uniform sampler2D atmosphere;
            uniform vec3 forward;
            uniform vec3 right;
            uniform vec3 up;
            uniform vec3 sun;
            uniform vec2 spread;
            uniform float opacity;
            uniform float moonPhase;
            uniform float toneScale;
            in vec2 uv;
            out vec4 color;
            const float PI = 3.14159265358979323846;
            float rand(vec3 cell) {
                return fract(sin(dot(cell, vec3(127.1, 311.7, 74.7))) * 43758.5453);
            }
            void main() {
                vec2 plane = (uv * 2.0 - 1.0) * spread;
                vec3 dir = normalize(forward + plane.x * right + plane.y * up);
                vec3 skyDir = vec3(-dir.x, dir.y, dir.z);
                vec2 coord = vec2((atan(skyDir.z, skyDir.x) + PI * 0.5) / (2.0 * PI),
                                  acos(clamp(skyDir.y, -1.0, 1.0)) / PI);
                float height = float(textureSize(atmosphere, 0).y);
                vec4 dome = texture(atmosphere, coord * vec2(1.0, (height - 1.0) / height));
                vec3 radiance = dome.rgb * toneScale;
                float sunDot = dot(dir, sun);
                float disc = smoothstep(0.999975, 0.999993, sunDot);
                radiance += vec3(15.0, 12.0, 8.0) * disc * dome.a;
                float night = 1.0 - smoothstep(-0.18, -0.04, sun.y);
                if (night > 0.0) {
                    vec3 grid = dir * 185.0;
                    vec3 cell = floor(grid);
                    float seed = rand(cell);
                    vec3 center = 0.26 + 0.48 * vec3(seed, rand(cell.yzx + 17.0), rand(cell.zxy + 51.0));
                    float starSize = mix(0.12, 0.25, seed);
                    float star = step(0.82, seed) * (1.0 - smoothstep(0.03, starSize, length(fract(grid) - center)));
                    float moon = smoothstep(0.999940, 0.999965, -sunDot);
                    vec3 moonEast = normalize(vec3(sun.y, -sun.x, 0.0));
                    float lunarX = dot(dir, moonEast) * 95.0;
                    float lunarY = dot(dir, cross(moonEast, sun)) * 95.0;
                    float lunarZ = sqrt(max(0.0, 1.0 - lunarX * lunarX - lunarY * lunarY));
                    float phase = moonPhase * 2.0 * PI;
                    float lit = smoothstep(-0.05, 0.05, lunarZ * cos(phase) + lunarX * sin(phase));
                    radiance += night * (vec3(0.001, 0.002, 0.004) + star * vec3(0.46, 0.52, 0.64)
                            + moon * (0.008 + 0.8 * lit) * vec3(0.72, 0.80, 0.94)) * dome.a;
                }
                vec3 mapped = radiance / (1.083 + radiance);
                vec3 srgb = pow(mapped, vec3(1.0 / 2.2));
                // The lower hemisphere also contains atmospheric horizon radiance.
                // Keep the empty pixels between distant leaves in the same atmosphere.
                color = vec4(srgb, opacity);
            }
            """;
    private final int[] images = new int[5];
    private final int[][] imageState = new int[images.length][6];
    private final boolean[] drawState = new boolean[DRAW_STATE.length];
    private final float[] horizon = new float[WIDTH * 3];
    private final float[] upperMean = new float[3];
    private float sunDiscTransmittance = 1f;
    private float moonDiscTransmittance = 1f;
    private boolean pendingCloudStats;
    private float pendingToneScale = 1f;
    private int computeProgram;
    private int backgroundProgram;
    private int vao;
    private int pass;
    private int domeGain;
    private int sunDirectionAndRadius;
    private int moonDirectionAndRadius;
    private int sunRadianceAndAtmosphereScale;
    private int moonRadianceValue;
    private int forward;
    private int right;
    private int up;
    private int sun;
    private int spread;
    private int opacity;
    private int moonPhase;
    private int toneScale;
    private int packBuffer;
    private long readbackFence;
    private ByteBuffer readback;
    private boolean horizonReady;
    private boolean upperMeanReady;
    private boolean lutReady;
    private SkyCloudDome cloudDome;
    private boolean cloudFailed;
    private int environmentTexture;
    private int cloudTexture;
    private int lightingTexture;

    SkyAtmosphere() {
        try {
            try (var stream = SkyAtmosphere.class.getResourceAsStream(SHADER)) {
                if (stream == null) throw new IllegalStateException("Missing " + SHADER);
                computeProgram = GlProgram.compute(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
            pass = glGetUniformLocation(computeProgram, "Pass");
            domeGain = glGetUniformLocation(computeProgram, "DomeGain");
            sunDirectionAndRadius = glGetUniformLocation(computeProgram, "SunDirectionAndRadius");
            moonDirectionAndRadius = glGetUniformLocation(computeProgram, "MoonDirectionAndRadius");
            sunRadianceAndAtmosphereScale = glGetUniformLocation(computeProgram, "SunRadianceAndAtmosphereScale");
            moonRadianceValue = glGetUniformLocation(computeProgram, "MoonRadianceValue");
            glProgramUniform4f(computeProgram, glGetUniformLocation(computeProgram, "AtmosphereParameters"),
                    UpstreamSkyLights.DEFAULT_MIE_SCATTERING_ANISOTROPY, 0, 0, 0);
            backgroundProgram = GlProgram.fullscreen(BACKGROUND);
            forward = glGetUniformLocation(backgroundProgram, "forward");
            right = glGetUniformLocation(backgroundProgram, "right");
            up = glGetUniformLocation(backgroundProgram, "up");
            sun = glGetUniformLocation(backgroundProgram, "sun");
            spread = glGetUniformLocation(backgroundProgram, "spread");
            opacity = glGetUniformLocation(backgroundProgram, "opacity");
            moonPhase = glGetUniformLocation(backgroundProgram, "moonPhase");
            toneScale = glGetUniformLocation(backgroundProgram, "toneScale");
            vao = glCreateVertexArrays();
            images[0] = texture(1024, 256, GL_RGBA32F);
            images[1] = texture(WIDTH, HEIGHT / 2, GL_RGBA32F);
            images[2] = texture(WIDTH, HEIGHT / 2, GL_RGBA32F);
            images[3] = texture(WIDTH, HEIGHT + 1, GL_RGBA16F);
            glTextureParameteri(images[3], GL_TEXTURE_WRAP_S, GL_REPEAT);
            images[4] = texture(WIDTH, HEIGHT, GL_RGBA16F);
            packBuffer = glCreateBuffers();
            readback = MemoryUtil.memAlloc(DOME_BYTES + HORIZON_BYTES + STATS_BYTES);
            glNamedBufferData(packBuffer, (long) readback.capacity(), GL_STREAM_READ);
        } catch (IOException | RuntimeException error) {
            close();
            throw new IllegalStateException("Unable to initialize sky scattering", error);
        }
    }

    boolean generate(float sunX, float sunY, float sunZ, float sunlight, float moonlight, SkyCloudDome.Frame clouds,
            boolean refreshClouds, boolean cloudsLightScene, boolean refreshLighting, float lightingGain) {
        if (readbackFence != 0) return false;
        float scatteringScale = UpstreamSkyLights.atmosphereScatteringScale(sunY);
        glProgramUniform4f(computeProgram, sunDirectionAndRadius, -sunX, sunY, sunZ, SUN_RADIUS);
        glProgramUniform4f(computeProgram, moonDirectionAndRadius, sunX, -sunY, -sunZ, SUN_RADIUS);
        glProgramUniform4f(computeProgram, sunRadianceAndAtmosphereScale, sunlight, sunlight, sunlight, scatteringScale);
        glProgramUniform4f(computeProgram, moonRadianceValue, 0.85f * moonlight, 0.90f * moonlight, moonlight, 0);
        int oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int oldTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
        int oldSampler = glGetIntegeri(GL_SAMPLER_BINDING, 0);
        for (int i = 0; i < images.length; i++) saveImageBinding(i);
        try {
            glUseProgram(computeProgram);
            glBindTexture(GL_TEXTURE_2D, images[0]);
            glBindSampler(0, 0);
            for (int i = 0; i < images.length; i++) {
                glBindImageTexture(i, images[i], 0, false, 0, GL_READ_WRITE, i >= 3 ? GL_RGBA16F : GL_RGBA32F);
            }
            if (!lutReady) {
                glProgramUniform1i(computeProgram, pass, 0);
                glDispatchCompute(128, 32, 1);
                glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT);
                lutReady = true;
            }
            glProgramUniform1i(computeProgram, pass, 1);
            glDispatchCompute(WIDTH / 8, HEIGHT / 16, 1);
            glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
            glProgramUniform1i(computeProgram, pass, 2);
            glDispatchCompute(1, 1, 1);
            glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_TEXTURE_UPDATE_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
            if (clouds == null) cloudTexture = 0;
            else if (refreshClouds && !cloudFailed) {
                composeClouds(clouds, sunX, sunY, sunZ, sunlight * scatteringScale, moonlight * scatteringScale);
            }
            environmentTexture = cloudTexture == 0 ? images[3] : cloudTexture;
            lightingTexture = cloudsLightScene ? environmentTexture : images[3];
            if (refreshLighting) {
                // Scale the lighting copy only. The visible sky and aerial perspective
                // continue to sample the unscaled texture.
                // composeClouds binds SkyCloudDome's compute program and image units 0..3.
                glUseProgram(computeProgram);
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_2D, lightingTexture);
                glBindSampler(0, 0);
                glBindImageTexture(4, images[4], 0, false, 0, GL_WRITE_ONLY, GL_RGBA16F);
                glProgramUniform1f(computeProgram, domeGain, lightingGain);
                glProgramUniform1i(computeProgram, pass, 3);
                glDispatchCompute(WIDTH / 8, HEIGHT / 8, 1);
                glMemoryBarrier(GL_TEXTURE_UPDATE_BARRIER_BIT);
                queueReadback(lightingTexture, displayToneScale(sunY));
            }
        } finally {
            for (int i = 0; i < images.length; i++) {
                var state = imageState[i];
                glBindImageTexture(i, state[0], state[1], state[2] != 0, state[3], state[4], state[5]);
            }
            glBindSampler(0, oldSampler);
            glBindTexture(GL_TEXTURE_2D, oldTexture);
            glActiveTexture(activeTexture);
            glUseProgram(oldProgram);
        }
        return true;
    }

    private void composeClouds(SkyCloudDome.Frame frame, float sunX, float sunY, float sunZ, float sunlight, float moonlight) {
        try {
            if (cloudDome == null) {
                var noise = CloudNoise.sharedIfReady();
                if (noise == null) return;
                cloudDome = new SkyCloudDome(noise);
                RemixClient.LOG.info("RTX Remix enabled Community Edition volumetric clouds for the sky and reflections.");
            }
            cloudTexture = cloudDome.render(images[3], images[0], frame, sunX, sunY, sunZ, sunlight, moonlight);
        } catch (RuntimeException | LinkageError error) {
            cloudFailed = true;
            cloudTexture = 0;
            RemixClient.LOG.warn("RTX Remix volumetric clouds unavailable.", error);
        }
    }

    private void saveImageBinding(int unit) {
        var state = imageState[unit];
        state[0] = glGetIntegeri(GL_IMAGE_BINDING_NAME, unit);
        state[1] = glGetIntegeri(GL_IMAGE_BINDING_LEVEL, unit);
        state[2] = glGetIntegeri(GL_IMAGE_BINDING_LAYERED, unit);
        state[3] = glGetIntegeri(GL_IMAGE_BINDING_LAYER, unit);
        state[4] = glGetIntegeri(GL_IMAGE_BINDING_ACCESS, unit);
        state[5] = glGetIntegeri(GL_IMAGE_BINDING_FORMAT, unit);
    }

    private void queueReadback(int lightingSource, float toneScaleValue) {
        int oldPackBuffer = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        try (var stack = MemoryStack.stackPush()) {
            var state = stack.ints(GL_PACK_ALIGNMENT, GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS, GL_PACK_SKIP_PIXELS, GL_PACK_SWAP_BYTES);
            var previous = stack.mallocInt(state.capacity());
            for (int i = 0; i < state.capacity(); i++) {
                previous.put(i, glGetInteger(state.get(i)));
                glPixelStorei(state.get(i), i == 0 ? 1 : 0);
            }
            glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuffer);
            try {
                pendingCloudStats = lightingSource == cloudTexture && cloudTexture != 0;
                pendingToneScale = toneScaleValue;
                glGetTextureSubImage(images[4], 0, 0, 0, 0, WIDTH, HEIGHT, 1, GL_RGBA, GL_HALF_FLOAT, DOME_BYTES, 0L);
                glGetTextureSubImage(lightingSource, 0, 0, HEIGHT / 2 - 3, 0, WIDTH, 1, 1, GL_RGBA, GL_FLOAT,
                        HORIZON_BYTES, (long) DOME_BYTES);
                glGetTextureSubImage(lightingSource, 0, 0, HEIGHT, 0, 3, 1, 1, GL_RGBA, GL_FLOAT,
                        STATS_BYTES, (long) (DOME_BYTES + HORIZON_BYTES));
                readbackFence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            } finally {
                glBindBuffer(GL_PIXEL_PACK_BUFFER, oldPackBuffer);
                for (int i = 0; i < state.capacity(); i++) glPixelStorei(state.get(i), previous.get(i));
            }
        }
    }

    ByteBuffer pollDome() {
        if (readbackFence == 0) return null;
        int result = glClientWaitSync(readbackFence, GL_SYNC_FLUSH_COMMANDS_BIT, 0);
        if (result == GL_TIMEOUT_EXPIRED) return null;
        glDeleteSync(readbackFence);
        readbackFence = 0;
        if (result == GL_WAIT_FAILED) throw new IllegalStateException("Sky texture readback fence failed");
        glGetNamedBufferSubData(packBuffer, 0, readback.clear());
        for (int x = 0; x < WIDTH; x++) {
            for (int channel = 0; channel < 3; channel++) {
                float radiance = readback.getFloat(DOME_BYTES + (x * 4 + channel) * Float.BYTES) * pendingToneScale;
                horizon[x * 3 + channel] = (float) Math.pow(radiance / (1.083f + radiance), 1f / 2.2f);
            }
        }
        int statsOffset = DOME_BYTES + HORIZON_BYTES;
        for (int channel = 0; channel < 3; channel++) {
            float value = readback.getFloat(statsOffset + channel * Float.BYTES);
            upperMean[channel] = Float.isFinite(value) && value > 0f ? value : 0f;
        }
        if (pendingCloudStats) {
            float sunT = readback.getFloat(statsOffset + 8 * Float.BYTES);
            float moonT = readback.getFloat(statsOffset + 9 * Float.BYTES);
            sunDiscTransmittance = Float.isFinite(sunT) ? UpstreamSkyLights.clamp01(sunT) : 1f;
            moonDiscTransmittance = Float.isFinite(moonT) ? UpstreamSkyLights.clamp01(moonT) : 1f;
        } else {
            sunDiscTransmittance = 1f;
            moonDiscTransmittance = 1f;
        }
        horizonReady = true;
        upperMeanReady = true;
        return readback.limit(DOME_BYTES);
    }

    static float displayToneScale(float sunHeight) {
        float vis = UpstreamSkyLights.celestialVisibility(sunHeight);
        return (1.0f - vis) + vis * (1.0f / UpstreamSkyLights.UPSTREAM_DAY_SCATTERING_SCALE);
    }

    boolean canDraw() { return environmentTexture != 0; }

    boolean hasUpperMean() { return upperMeanReady; }

    float meanRed() { return upperMean[0]; }

    float meanGreen() { return upperMean[1]; }

    float meanBlue() { return upperMean[2]; }

    float sunDiscTransmittance() { return sunDiscTransmittance; }

    float moonDiscTransmittance() { return moonDiscTransmittance; }

    int lightingTexture() { return lightingTexture; }

    boolean showingClouds() { return environmentTexture != 0 && environmentTexture != images[3]; }

    boolean cloudNoiseReadyForFirstDome() {
        return cloudDome == null && !cloudFailed && CloudNoise.sharedIfReady() != null;
    }

    void resetDome() {
        // The same GL stream orders later writes after any outstanding pixel transfer.
        if (readbackFence != 0) glDeleteSync(readbackFence);
        readbackFence = 0;
        horizonReady = false;
        upperMeanReady = false;
        upperMean[0] = upperMean[1] = upperMean[2] = 0f;
        sunDiscTransmittance = 1f;
        moonDiscTransmittance = 1f;
        pendingCloudStats = false;
        pendingToneScale = 1f;
        environmentTexture = 0;
        cloudTexture = 0;
        lightingTexture = 0;
    }

    private static int horizonOffset(CameraInfoParameterizedEXT camera) {
        double u = (Math.atan2(camera.forward.z, -camera.forward.x) + Math.PI * 0.5) / (2 * Math.PI);
        return Math.floorMod((int) Math.floor(u * WIDTH), WIDTH) * 3;
    }

    void uploadHorizon(CameraInfoParameterizedEXT camera, int location) {
        int offset = horizonOffset(camera);
        org.lwjgl.opengl.GL20C.glUniform4f(location, horizon[offset], horizon[offset + 1], horizon[offset + 2],
                horizonReady ? 1f : 0f);
    }

    int withHorizonFog(CameraInfoParameterizedEXT camera, float alpha, IntSupplier draw) {
        if (!horizonReady) {
            return draw.getAsInt();
        }
        int offset = horizonOffset(camera);
        try (var stack = MemoryStack.stackPush()) {
            var original = stack.mallocFloat(4);
            glGetFloatv(GL_FOG_COLOR, original);
            var color = stack.floats(
                    original.get(0) * (1 - alpha) + horizon[offset] * alpha,
                    original.get(1) * (1 - alpha) + horizon[offset + 1] * alpha,
                    original.get(2) * (1 - alpha) + horizon[offset + 2] * alpha,
                    original.get(3));
            // A depth-rejected cutout still uses the host terrain. Keep its fog from
            // completely replacing the material near the last rendered chunk.
            boolean linear = glIsEnabled(GL_FOG) && glGetInteger(GL_FOG_MODE) == GL_LINEAR;
            float end = linear ? glGetFloat(GL_FOG_END) : 0f;
            if (linear) {
                float start = glGetFloat(GL_FOG_START);
                glFogf(GL_FOG_END, end + 1.25f * Math.max(0f, end - start) * alpha);
            }
            glFogfv(GL_FOG_COLOR, color);
            try {
                return draw.getAsInt();
            } finally {
                glFogfv(GL_FOG_COLOR, original);
                if (linear) glFogf(GL_FOG_END, end);
            }
        }
    }

    void draw(CameraInfoParameterizedEXT camera, float sunX, float sunY, float sunZ, float alpha, float phase) {
        int oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int oldTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
        int oldSampler = glGetIntegeri(GL_SAMPLER_BINDING, 0);
        boolean blending = glIsEnabled(GL_BLEND);
        int src = glGetInteger(GL_BLEND_SRC_RGB), dst = glGetInteger(GL_BLEND_DST_RGB);
        int srcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA), dstAlpha = glGetInteger(GL_BLEND_DST_ALPHA);
        int blendRgb = glGetInteger(GL_BLEND_EQUATION_RGB), blendAlpha = glGetInteger(GL_BLEND_EQUATION_ALPHA);
        try {
            for (int i = 0; i < DRAW_STATE.length; i++) {
                drawState[i] = glIsEnabled(DRAW_STATE[i]);
                glDisable(DRAW_STATE[i]);
            }
            glEnable(GL_BLEND);
            glBlendEquation(GL_FUNC_ADD);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ZERO, GL_ONE);
            glUseProgram(backgroundProgram);
            glBindVertexArray(vao);
            glBindSampler(0, 0);
            glBindTexture(GL_TEXTURE_2D, environmentTexture);
            glUniform3f(forward, camera.forward.x, camera.forward.y, camera.forward.z);
            glUniform3f(right, camera.right.x, camera.right.y, camera.right.z);
            glUniform3f(up, camera.up.x, camera.up.y, camera.up.z);
            glUniform3f(sun, sunX, sunY, sunZ);
            float height = (float) Math.tan(Math.toRadians(camera.fovYInDegrees / 2));
            glUniform2f(spread, height * camera.aspect, height);
            glUniform1f(opacity, alpha);
            glUniform1f(moonPhase, phase);
            glUniform1f(toneScale, displayToneScale(sunY));
            glDrawArrays(GL_TRIANGLES, 0, 3);
        } finally {
            glBindSampler(0, oldSampler);
            glBindTexture(GL_TEXTURE_2D, oldTexture);
            glActiveTexture(activeTexture);
            glBindVertexArray(oldVao);
            glUseProgram(oldProgram);
            glBlendEquationSeparate(blendRgb, blendAlpha);
            glBlendFuncSeparate(src, dst, srcAlpha, dstAlpha);
            if (!blending) glDisable(GL_BLEND);
            for (int i = 0; i < DRAW_STATE.length; i++) if (drawState[i]) glEnable(DRAW_STATE[i]);
        }
    }

    private static int texture(int width, int height, int format) {
        int texture = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(texture, 1, format, width, height);
        glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return texture;
    }

    @Override
    public void close() {
        resetDome();
        if (cloudDome != null) cloudDome.close();
        if (packBuffer != 0) glDeleteBuffers(packBuffer);
        MemoryUtil.memFree(readback);
        glDeleteTextures(images);
        if (vao != 0) glDeleteVertexArrays(vao);
        if (backgroundProgram != 0) glDeleteProgram(backgroundProgram);
        if (computeProgram != 0) glDeleteProgram(computeProgram);
    }
}
