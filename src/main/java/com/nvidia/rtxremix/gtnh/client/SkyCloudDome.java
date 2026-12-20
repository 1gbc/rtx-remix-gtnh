package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.minecraft.community.clouds.CloudField;
import com.nvidia.rtxremix.minecraft.community.clouds.CloudNoise;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;

import static org.lwjgl.opengl.GL45C.*;

@Lwjgl3Aware
final class SkyCloudDome implements AutoCloseable {
    private static final String SHADER = "/assets/rtxremixgtnh/shaders/cloud_sky.comp";
    private static final int WIDTH = SkyAtmosphere.WIDTH, HEIGHT = SkyAtmosphere.HEIGHT;
    private static final int PARAMETER_SLOT = 1;
    private static final int FIRST_TEXTURE_UNIT = 8;
    private static final int[] TEXTURE_TARGETS = {GL_TEXTURE_2D, GL_TEXTURE_2D, GL_TEXTURE_3D, GL_TEXTURE_3D, GL_TEXTURE_2D};
    private static final int[] UNPACK = {GL_UNPACK_ALIGNMENT, GL_UNPACK_ROW_LENGTH, GL_UNPACK_IMAGE_HEIGHT,
            GL_UNPACK_SKIP_PIXELS, GL_UNPACK_SKIP_ROWS, GL_UNPACK_SKIP_IMAGES};
    private final int[] images = new int[4];
    private final int[] noiseTextures = new int[3];
    private final int[] oldTextures = new int[TEXTURE_TARGETS.length];
    private final int[] oldSamplers = new int[TEXTURE_TARGETS.length];
    private int program;
    private int pass;
    private int parameters;

    SkyCloudDome(CloudNoise noise) {
        try (var stream = SkyCloudDome.class.getResourceAsStream(SHADER)) {
            if (stream == null) throw new IllegalStateException("Missing " + SHADER);
            String source = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            int defines = source.indexOf('\n', source.indexOf("#version")) + 1;
            program = GlProgram.compute(source.substring(0, defines) + """
                    #define SKY_WIDTH 512
                    #define SKY_HEIGHT 256
                    #define ATMOSPHERE_WIDTH 512
                    #define ATMOSPHERE_HEIGHT 256
                    #define PHYS_PLANET_RADIUS 6371000.0
                    #define PHYS_TOP_RADIUS 6471000.0
                    #define PHYS_RAYLEIGH_SCATTERING vec3(5.5e-6, 13.0e-6, 22.4e-6)
                    #define PHYS_RAYLEIGH_SCALE_HEIGHT 8000.0
                    #define PHYS_MIE_EXTINCTION 21.0e-6
                    #define PHYS_MIE_SCALE_HEIGHT 1200.0
                    """ + source.substring(defines));
            pass = glGetUniformLocation(program, "Pass");
            images[0] = texture2d(WIDTH, HEIGHT, GL_RGBA16F);
            images[1] = texture2d(WIDTH, HEIGHT + 1, GL_RGBA16F);
            glTextureParameteri(images[1], GL_TEXTURE_WRAP_S, GL_REPEAT);
            images[2] = texture2d(WIDTH / 8, HEIGHT / 16, GL_RGBA32F);
            images[3] = texture2d(WIDTH, HEIGHT, GL_R32F);
            parameters = glCreateBuffers();
            glNamedBufferStorage(parameters, 48L * Float.BYTES, GL_DYNAMIC_STORAGE_BIT);
            uploadNoise(noise);
        } catch (IOException | RuntimeException error) {
            close();
            throw new IllegalStateException("Unable to initialize Community Edition volumetric clouds", error);
        }
    }

    // SkyAtmosphere owns and restores the image bindings and program around this dispatch.
    int render(int atmosphere, int lut, Frame frame, float sunX, float sunY, float sunZ, float sunlight, float moonlight) {
        int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        int buffer = glGetInteger(GL_UNIFORM_BUFFER_BINDING);
        int boundParameters = glGetIntegeri(GL_UNIFORM_BUFFER_BINDING, PARAMETER_SLOT);
        long boundStart = glGetInteger64i(GL_UNIFORM_BUFFER_START, PARAMETER_SLOT);
        long boundSize = glGetInteger64i(GL_UNIFORM_BUFFER_SIZE, PARAMETER_SLOT);
        for (int i = 0; i < TEXTURE_TARGETS.length; i++) {
            int unit = FIRST_TEXTURE_UNIT + i;
            glActiveTexture(GL_TEXTURE0 + unit);
            oldTextures[i] = glGetInteger(TEXTURE_TARGETS[i] == GL_TEXTURE_3D ? GL_TEXTURE_BINDING_3D : GL_TEXTURE_BINDING_2D);
            oldSamplers[i] = glGetIntegeri(GL_SAMPLER_BINDING, unit);
        }
        try (var stack = MemoryStack.stackPush()) {
            var data = stack.mallocFloat(48);
            fillParameters(data, frame, sunX, sunY, sunZ, sunlight, moonlight);
            glNamedBufferSubData(parameters, 0, data.flip());
            glBindBufferBase(GL_UNIFORM_BUFFER, PARAMETER_SLOT, parameters);
            glBindTextureUnit(8, atmosphere);
            glBindTextureUnit(9, lut);
            for (int i = 0; i < noiseTextures.length; i++) glBindTextureUnit(10 + i, noiseTextures[i]);
            for (int i = 8; i <= 12; i++) glBindSampler(i, 0);
            glBindImageTexture(0, images[0], 0, false, 0, GL_READ_WRITE, GL_RGBA16F);
            glBindImageTexture(1, images[1], 0, false, 0, GL_READ_WRITE, GL_RGBA16F);
            glBindImageTexture(2, images[2], 0, false, 0, GL_READ_WRITE, GL_RGBA32F);
            glBindImageTexture(3, images[3], 0, false, 0, GL_READ_WRITE, GL_R32F);
            glUseProgram(program);
            for (int step = 0; step <= 2; step++) {
                glUniform1i(pass, step);
                glDispatchCompute(step == 2 ? 1 : WIDTH / 8, step == 2 ? 1 : HEIGHT / 8, 1);
                glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
            }
            glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_TEXTURE_UPDATE_BARRIER_BIT);
        } finally {
            if (boundParameters == 0 || boundSize == 0) glBindBufferBase(GL_UNIFORM_BUFFER, PARAMETER_SLOT, boundParameters);
            else glBindBufferRange(GL_UNIFORM_BUFFER, PARAMETER_SLOT, boundParameters, boundStart, boundSize);
            glBindBuffer(GL_UNIFORM_BUFFER, buffer);
            for (int i = 0; i < TEXTURE_TARGETS.length; i++) {
                int unit = FIRST_TEXTURE_UNIT + i;
                glActiveTexture(GL_TEXTURE0 + unit);
                glBindTexture(TEXTURE_TARGETS[i], oldTextures[i]);
                glBindSampler(unit, oldSamplers[i]);
            }
            glActiveTexture(activeTexture);
        }
        return images[1];
    }

    private static void fillParameters(FloatBuffer data, Frame frame, float x, float y, float z, float sun, float moon) {
        var weather = frame.weather(y);
        float sunFade = Math.max(0f, Math.min(1f, (y + 0.08f) / 0.10f));
        float cloudSun = sun * sunFade * sunFade * (3f - 2f * sunFade);
        data.put((float) CloudField.fieldX(frame.x(), frame.ticks())).put((float) frame.y())
                .put((float) CloudField.fieldZ(frame.z(), frame.ticks())).put(0);
        data.put(weather.base()).put(weather.coverageBias()).put(weather.typeBias()).put(weather.rain());
        data.put(-x).put(y).put(z).put(SkyAtmosphere.SUN_RADIUS);
        data.put(x).put(-y).put(-z).put(SkyAtmosphere.SUN_RADIUS);
        data.put(cloudSun).put(cloudSun).put(cloudSun).put(72);
        data.put(moon * 0.85f).put(moon * 0.90f).put(moon).put(4);
        data.put(0).put(0).put(1).put(-1); // All cloud pixels. There are no separate near meshes.
        data.put(0.06f).put(1).put(0.25f).put(1f / 90000);
        data.put(0).put(0).put(0).put(0);
        data.put((float) CloudField.cirrusX(frame.x(), frame.ticks()))
                .put((float) CloudField.cirrusZ(frame.z(), frame.ticks())).put(0).put(0);
        data.put(0).put(0).put(0).put(0);
        data.put(0).put(0).put(0).put(0);
    }

    private void uploadNoise(CloudNoise noise) {
        int previousBuffer = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        int[] previousSetup = new int[UNPACK.length];
        var pixels = MemoryUtil.memAlloc(noise.base().length);
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        for (int i = 0; i < UNPACK.length; i++) {
            previousSetup[i] = glGetInteger(UNPACK[i]);
            glPixelStorei(UNPACK[i], i == 0 ? 1 : 0);
        }
        try {
            for (int i = 0; i < 2; i++) {
                int size = i == 0 ? CloudNoise.BASE_SIZE : CloudNoise.DETAIL_SIZE;
                int texture = glCreateTextures(GL_TEXTURE_3D);
                noiseTextures[i] = texture;
                glTextureStorage3D(texture, 1, GL_RGBA8, size, size, size);
                pixels.clear().put(i == 0 ? noise.base() : noise.detail()).flip();
                glTextureSubImage3D(texture, 0, 0, 0, 0, size, size, size, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
                setFiltering(texture, GL_REPEAT);
                glTextureParameteri(texture, GL_TEXTURE_WRAP_R, GL_REPEAT);
            }
            int size = CloudNoise.WEATHER_SIZE;
            int texture = texture2d(size, size, GL_RGBA8);
            noiseTextures[2] = texture;
            pixels.clear().put(noise.weather()).flip();
            glTextureSubImage2D(texture, 0, 0, 0, size, size, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            setFiltering(texture, GL_REPEAT);
        } finally {
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, previousBuffer);
            for (int i = 0; i < UNPACK.length; i++) glPixelStorei(UNPACK[i], previousSetup[i]);
            MemoryUtil.memFree(pixels);
        }
    }

    private static int texture2d(int width, int height, int format) {
        int texture = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(texture, 1, format, width, height);
        setFiltering(texture, GL_CLAMP_TO_EDGE);
        return texture;
    }

    private static void setFiltering(int texture, int wrap) {
        glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_S, wrap);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_T, wrap);
    }

    @Override public void close() {
        glDeleteTextures(images);
        glDeleteTextures(noiseTextures);
        if (parameters != 0) glDeleteBuffers(parameters);
        if (program != 0) glDeleteProgram(program);
    }

    record Frame(double x, double y, double z, long ticks, float rain, float thunder, float coverage) {
        CloudField.Params weather(float sunHeight) {
            float night = Math.max(0, Math.min(1, -sunHeight * 6));
            return CloudField.Params.of(400f, coverage, rain, thunder, night).quantized();
        }
    }
}
