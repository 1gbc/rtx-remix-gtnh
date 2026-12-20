package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizon.gtnhlib.client.renderer.vertex.VertexFormatElement;
import com.gtnewhorizons.angelica.glsm.ffp.InstancedGlslHelpers;
import com.gtnewhorizons.angelica.glsm.ffp.Instancing;
import com.gtnewhorizons.angelica.glsm.ffp.WeatherInstancedAttribs;
import com.gtnewhorizons.angelica.glsm.ffp.WeatherParams;
import com.gtnewhorizons.angelica.glsm.ffp.WeatherQuadMesh;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import com.nvidia.rtxremix.gtnh.mixin.TessellatorAccessor;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;
import org.joml.Matrix4f;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL45C.*;

/** Replays the host precipitation geometry over the current Remix frame. */
@Lwjgl3Aware
final class RemixWeather implements AutoCloseable {
    private static final ResourceLocation RAIN = new ResourceLocation("textures/environment/rain.png");
    private static final ResourceLocation SNOW = new ResourceLocation("textures/environment/snow.png");
    private static final String VERTEX_HEADER = """
            #version 330 core
            uniform mat4 ModelViewMat;
            uniform mat4 ProjMat;
            out vec2 texCoord;
            out vec4 vertexColor;
            out vec3 viewPosition;
            out vec2 lightmapUv;
            """;
    private static final String TRANSFORM = """
                viewPosition = (ModelViewMat * vertex).xyz;
                gl_Position = ProjMat * vec4(viewPosition, 1.0);
                texCoord = tex0.xy;
                lightmapUv = (tex1.xy + vec2(8.0)) / 256.0;
            }
            """;
    private static final String TESSELLATOR_VERTEX = VERTEX_HEADER + """
            layout(location = 0) in vec3 Position;
            layout(location = 1) in vec2 UV0;
            layout(location = 2) in vec4 Color;
            layout(location = 3) in vec2 UV2;
            void main() {
                vec4 vertex = vec4(Position, 1.0);
                vec4 tex0 = vec4(UV0, 0.0, 1.0);
                vec4 tex1 = vec4(UV2, 0.0, 1.0);
                vertexColor = Color;
            """ + TRANSFORM;

    private final Matrix4f model = new Matrix4f(), projection = new Matrix4f();
    private final float[] matrix = new float[16];
    private final ArrayList<Batch> batches = new ArrayList<>(2);
    private Program tessellatorProgram, instancedProgram;
    private InstancedWeatherLayout instancedLayout;
    private int vao, vertices, indices, quadCapacity;
    private CompositeDepthFrame.Target target;
    private boolean capturing, disabled;
    private boolean loggedDraw;
    private int lightmap;

    void capture(CompositeDepthFrame.Target current, WorldCamera camera, Runnable draw) {
        if (target != null) return; // MCPatcher can call the same standard precipitation pass twice.
        target = current;
        try {
            camera.captureMatrices(model, projection);
            capturing = !disabled;
            draw.run();
        } finally {
            capturing = false;
        }
    }

    int captureTessellator(TessellatorAccessor batch) {
        if (!capturing || batch.remixGtnh$primitive() != GL_QUADS || !batch.remixGtnh$isDrawing()
                || !batch.remixGtnh$hasTexture() || !batch.remixGtnh$hasColor()) return -1;
        int used = batch.remixGtnh$usedInts();
        if (used == 0 || used % 32 != 0) return -1;
        int texture = boundTexture(0);
        var manager = Minecraft.getMinecraft().getTextureManager();
        var rain = manager.getTexture(RAIN);
        var snow = manager.getTexture(SNOW);
        boolean isSnow = snow != null && snow.getGlTextureId() == texture;
        if (!isSnow && (rain == null || rain.getGlTextureId() != texture)) return -1;
        if (!prepare(false)) return -1;
        lightmap = boundTexture(1);
        batches.add(new Batch(texture, isSnow, Arrays.copyOf(batch.remixGtnh$vertices(), used), 0, 0, 0, 0));
        batch.remixGtnh$setDrawing(false);
        batch.remixGtnh$resetDraw();
        return used * Integer.BYTES;
    }

    boolean captureInstanced(ResourceLocation texture, int buffer, int first, int count) {
        if (!capturing || buffer == 0 || (!texture.equals(RAIN) && !texture.equals(SNOW)) || !prepare(true)) return false;
        var manager = Minecraft.getMinecraft().getTextureManager();
        manager.bindTexture(texture);
        lightmap = boundTexture(1);
        batches.add(new Batch(boundTexture(0), texture.equals(SNOW), null, WeatherQuadMesh.vao(), buffer, first, count));
        return true;
    }

    int captureInstancedBatch(ResourceLocation[] textures, int[] firsts, int layers, int count, int buffer) {
        if (!capturing || buffer == 0 || textures == null || firsts == null || layers <= 0 || count <= 0) return -1;
        int nonEmpty = 0;
        for (int layer = 0; layer < layers; layer++) {
            int first = firsts[layer];
            int layerCount = (layer + 1 < layers ? firsts[layer + 1] : count) - first;
            if (layerCount <= 0) continue;
            var texture = textures[layer];
            if (texture == null || (!texture.equals(RAIN) && !texture.equals(SNOW))) return -1;
            nonEmpty++;
        }
        if (nonEmpty == 0) return 0;
        if (!prepare(true)) return -1;
        var manager = Minecraft.getMinecraft().getTextureManager();
        int vaoId = WeatherQuadMesh.vao();
        lightmap = boundTexture(1);
        int draws = 0;
        for (int layer = 0; layer < layers; layer++) {
            int first = firsts[layer];
            int layerCount = (layer + 1 < layers ? firsts[layer + 1] : count) - first;
            if (layerCount <= 0) continue;
            var texture = textures[layer];
            manager.bindTexture(texture);
            batches.add(new Batch(boundTexture(0), texture.equals(SNOW), null, vaoId, buffer, first, layerCount));
            draws++;
        }
        return draws;
    }

    private boolean prepare(boolean instanced) {
        if (disabled) return false;
        if (instanced ? instancedProgram != null : tessellatorProgram != null) return true;
        try (var source = RemixWeather.class.getResourceAsStream("/assets/rtxremixgtnh/shaders/rain_refraction.fsh")) {
            if (source == null) throw new IOException("Missing rain_refraction.fsh");
            String fragment = new String(source.readAllBytes(), StandardCharsets.UTF_8);
            if (instanced) {
                instancedLayout = InstancedWeatherLayout.resolve(WeatherInstancedAttribs.class, WeatherParams.class);
                instancedProgram = new Program(instancedVertex(), fragment);
            } else {
                tessellatorProgram = new Program(TESSELLATOR_VERTEX, fragment);
                vao = glCreateVertexArrays();
                vertices = glCreateBuffers();
                indices = glCreateBuffers();
                glVertexArrayVertexBuffer(vao, 0, vertices, 0, 32);
                glVertexArrayElementBuffer(vao, indices);
                attribute(0, 3, GL_FLOAT, false, 0);
                attribute(1, 2, GL_FLOAT, false, 12);
                attribute(2, 4, GL_UNSIGNED_BYTE, true, 20);
                attribute(3, 2, GL_UNSIGNED_SHORT, false, 28);
            }
            return true;
        } catch (IOException | RuntimeException | LinkageError error) {
            disabled = true;
            RemixClient.LOG.warn("RTX weather shader unavailable. Keeping host precipitation.", error);
            return false;
        }
    }

    private static String instancedVertex() {
        int corner = VertexFormatElement.Usage.PRIMARY_UV.getAttributeLocation();
        return VERTEX_HEADER + "layout(location = " + corner + ") in vec2 Corner;\n"
                + String.join("\n", InstancedGlslHelpers.attributeDecls("a", Instancing.WEATHER)) + """

                    uniform vec4 WeatherParams0, WeatherParams1, WeatherParams2, WeatherParams3;
                    void main() {
                        vec4 vertex, tex0, tex1;
                    """ + InstancedGlslHelpers.weatherPrologue("", "a", "Corner", "vertex", "vertexColor",
                            "tex0", "tex1", "\n") + TRANSFORM;
    }

    private void attribute(int index, int size, int type, boolean normalized, int offset) {
        glEnableVertexArrayAttrib(vao, index);
        glVertexArrayAttribFormat(vao, index, size, type, normalized, offset);
        glVertexArrayAttribBinding(vao, index, 0);
    }

    private static int boundTexture(int unit) {
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0 + unit);
        int texture = glGetInteger(GL_TEXTURE_BINDING_2D);
        glActiveTexture(active);
        return texture;
    }

    void draw(CompositeDepthFrame.Target current, int color, int depth, int hostDepth, int hostColor) {
        draw(current, color, depth, hostDepth, hostColor, false, false);
    }

    void draw(CompositeDepthFrame.Target current, int color, int depth, int hostDepth, int hostColor,
            boolean checkRemixAlpha, boolean hostColorIsComposite) {
        if (batches.isEmpty() || !target.equals(current)) return;
        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int previousBuffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        int depthFunc = glGetInteger(GL_DEPTH_FUNC);
        boolean depthMask = glGetBoolean(GL_DEPTH_WRITEMASK);
        boolean depthTest = glIsEnabled(GL_DEPTH_TEST), blend = glIsEnabled(GL_BLEND), cull = glIsEnabled(GL_CULL_FACE);
        boolean compatibility = (glGetInteger(GL_CONTEXT_PROFILE_MASK) & GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) != 0;
        boolean alphaTest = compatibility && glIsEnabled(GL_ALPHA_TEST);
        int srcRgb = glGetInteger(GL_BLEND_SRC_RGB), dstRgb = glGetInteger(GL_BLEND_DST_RGB);
        int srcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA), dstAlpha = glGetInteger(GL_BLEND_DST_ALPHA);
        int eqRgb = glGetInteger(GL_BLEND_EQUATION_RGB), eqAlpha = glGetInteger(GL_BLEND_EQUATION_ALPHA);
        int[] textures = {0, color, depth, lightmap, hostDepth, hostColor};
        int[] previousTextures = new int[textures.length], previousSamplers = new int[textures.length];
        for (int i = 0; i < textures.length; i++) {
            previousTextures[i] = boundTexture(i);
            previousSamplers[i] = glGetIntegeri(GL_SAMPLER_BINDING, i);
            glBindTextureUnit(i, textures[i]);
            glBindSampler(i, 0);
        }
        try {
            glEnable(GL_DEPTH_TEST);
            glDepthFunc(GL_LEQUAL);
            glDepthMask(false);
            glEnable(GL_BLEND);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO);
            glBlendEquation(GL_FUNC_ADD);
            glDisable(GL_CULL_FACE);
            if (alphaTest) glDisable(GL_ALPHA_TEST);
            for (var batch : batches) {
                var program = batch.data() == null ? instancedProgram : tessellatorProgram;
                int id = program.id;
                glUseProgram(id);
                glProgramUniformMatrix4fv(id, program.model, false, model.get(matrix));
                glProgramUniformMatrix4fv(id, program.projection, false, projection.get(matrix));
                glProgramUniform2f(id, program.framebufferSize, current.width(), current.height());
                glProgramUniform1i(id, program.hasRemix, color != 0 && depth != 0 ? 1 : 0);
                glProgramUniform1i(id, program.checkRemixAlpha, checkRemixAlpha ? 1 : 0);
                glProgramUniform1i(id, program.hasHostDepth, hostDepth != 0 ? 1 : 0);
                glProgramUniform1i(id, program.hasLightmap, lightmap != 0 ? 1 : 0);
                glProgramUniform1i(id, program.hasHostColor, hostColor != 0 && hostDepth != 0 ? 1 : 0);
                glProgramUniform1i(id, program.hostColorIsComposite,
                        hostColorIsComposite && hostColor != 0 && hostDepth != 0 ? 1 : 0);
                glProgramUniform1i(id, program.snow, batch.snow() ? 1 : 0);
                glBindTextureUnit(0, batch.texture());
                if (batch.data() == null) drawInstanced(batch, program, instancedLayout);
                else drawQuads(batch.data());
            }
            if (!loggedDraw && color != 0 && depth != 0) {
                RemixClient.LOG.info("RTX Remix composited precipitation ({} batches).", batches.size());
                loggedDraw = true;
            }
        } finally {
            for (int i = 0; i < textures.length; i++) {
                glBindTextureUnit(i, previousTextures[i]);
                glBindSampler(i, previousSamplers[i]);
            }
            glUseProgram(previousProgram);
            glBindVertexArray(previousVao);
            glBindBuffer(GL_ARRAY_BUFFER, previousBuffer);
            glDepthMask(depthMask);
            glDepthFunc(depthFunc);
            glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            glBlendEquationSeparate(eqRgb, eqAlpha);
            if (!depthTest) glDisable(GL_DEPTH_TEST);
            if (!blend) glDisable(GL_BLEND);
            if (cull) glEnable(GL_CULL_FACE);
            if (alphaTest) glEnable(GL_ALPHA_TEST);
            batches.clear();
        }
    }

    private static void drawInstanced(Batch batch, Program program, InstancedWeatherLayout layout) {
        int id = program.id;
        glProgramUniform4f(id, program.weather0, layout.read(layout.translateX), layout.read(layout.translateY),
                layout.read(layout.translateZ), layout.read(layout.invRadius));
        glProgramUniform4f(id, program.weather1, layout.read(layout.cameraFracX), layout.read(layout.cameraFracZ),
                layout.read(layout.partialTicks), layout.read(layout.age));
        glProgramUniform4f(id, program.weather2, layout.read(layout.param2X), layout.read(layout.param2Y),
                layout.read(layout.rainStrength), layout.read(layout.param2W));
        if (program.weather3 != -1) {
            glProgramUniform4f(id, program.weather3, layout.read(layout.param3X), 0f, 0f, 0f);
        }
        glBindVertexArray(batch.vao());
        glBindBuffer(GL_ARRAY_BUFFER, batch.buffer());
        long offset = (long) batch.first() * layout.stride;
        glVertexAttribPointer(layout.locColumnSpan, 4, GL_FLOAT, false, layout.stride, offset + layout.offsetColumnSpan);
        glVertexAttribPointer(layout.locJitter, 4, GL_FLOAT, false, layout.stride, offset + layout.offsetJitter);
        glVertexAttribPointer(layout.locParams, 4, GL_FLOAT, false, layout.stride, offset + layout.offsetParams);
        if (layout.locColor >= 0 && layout.offsetColor >= 0) {
            glVertexAttribPointer(layout.locColor, 4, GL_FLOAT, false, layout.stride, offset + layout.offsetColor);
        }
        if (layout.locLayer >= 0 && layout.offsetLayer >= 0) {
            glVertexAttribPointer(layout.locLayer, 4, GL_FLOAT, false, layout.stride, offset + layout.offsetLayer);
        }
        glDrawArraysInstanced(GL_TRIANGLE_FAN, 0, WeatherQuadMesh.VERTEX_COUNT, batch.count());
    }

    private void drawQuads(int[] data) {
        int quads = data.length / 32;
        if (quads > quadCapacity) {
            quadCapacity = Math.max(quads, 2 * quadCapacity);
            int[] elements = new int[quadCapacity * 6];
            for (int quad = 0; quad < quadCapacity; quad++) {
                int i = quad * 6, v = quad * 4;
                elements[i] = v;
                elements[i + 1] = v + 1;
                elements[i + 2] = v + 2;
                elements[i + 3] = v;
                elements[i + 4] = v + 2;
                elements[i + 5] = v + 3;
            }
            glNamedBufferData(indices, elements, GL_STATIC_DRAW);
        }
        glNamedBufferData(vertices, data, GL_STREAM_DRAW);
        glBindVertexArray(vao);
        glDrawElements(GL_TRIANGLES, quads * 6, GL_UNSIGNED_INT, 0L);
    }

    void reset() {
        capturing = false;
        target = null;
        batches.clear();
    }

    boolean hasPendingDraws() { return !batches.isEmpty(); }

    @Override public void close() {
        reset();
        if (tessellatorProgram != null) glDeleteProgram(tessellatorProgram.id);
        if (instancedProgram != null) glDeleteProgram(instancedProgram.id);
        if (vao != 0) glDeleteVertexArrays(vao);
        if (vertices != 0) glDeleteBuffers(vertices);
        if (indices != 0) glDeleteBuffers(indices);
    }

    private record Batch(int texture, boolean snow, int[] data, int vao, int buffer, int first, int count) {}

    /** Runtime-resolved Angelica WeatherInstancedAttribs & WeatherParams layout (2.2.43 and 2.2.46+). */
    static final class InstancedWeatherLayout {
        final int stride;
        final int locColumnSpan, offsetColumnSpan;
        final int locJitter, offsetJitter;
        final int locParams, offsetParams;
        final int locColor, offsetColor;
        final int locLayer, offsetLayer;
        final Field translateX, translateY, translateZ, invRadius;
        final Field cameraFracX, cameraFracZ, partialTicks, age;
        final Field param2X, param2Y, rainStrength, param2W, param3X;

        private InstancedWeatherLayout(int stride, int locColumnSpan, int offsetColumnSpan, int locJitter,
                int offsetJitter, int locParams, int offsetParams, int locColor, int offsetColor, int locLayer,
                int offsetLayer, Field translateX, Field translateY, Field translateZ, Field invRadius,
                Field cameraFracX, Field cameraFracZ, Field partialTicks, Field age, Field param2X, Field param2Y,
                Field rainStrength, Field param2W, Field param3X) {
            this.stride = stride;
            this.locColumnSpan = locColumnSpan;
            this.offsetColumnSpan = offsetColumnSpan;
            this.locJitter = locJitter;
            this.offsetJitter = offsetJitter;
            this.locParams = locParams;
            this.offsetParams = offsetParams;
            this.locColor = locColor;
            this.offsetColor = offsetColor;
            this.locLayer = locLayer;
            this.offsetLayer = offsetLayer;
            this.translateX = translateX;
            this.translateY = translateY;
            this.translateZ = translateZ;
            this.invRadius = invRadius;
            this.cameraFracX = cameraFracX;
            this.cameraFracZ = cameraFracZ;
            this.partialTicks = partialTicks;
            this.age = age;
            this.param2X = param2X;
            this.param2Y = param2Y;
            this.rainStrength = rainStrength;
            this.param2W = param2W;
            this.param3X = param3X;
        }

        static InstancedWeatherLayout resolve(Class<?> attribs, Class<?> params) {
            try {
                int stride = attribs.getField("STRIDE").getInt(null);
                int locColumnSpan = attribs.getField("LOC_COLUMN_SPAN").getInt(null);
                int offsetColumnSpan = attribs.getField("OFFSET_COLUMN_SPAN").getInt(null);
                int locJitter = attribs.getField("LOC_JITTER").getInt(null);
                int offsetJitter = attribs.getField("OFFSET_JITTER").getInt(null);
                int locParams = attribs.getField("LOC_PARAMS").getInt(null);
                int offsetParams = attribs.getField("OFFSET_PARAMS").getInt(null);
                int locColor = optionalInt(attribs, "LOC_COLOR");
                int offsetColor = optionalInt(attribs, "OFFSET_COLOR");
                int locLayer = optionalInt(attribs, "LOC_LAYER");
                int offsetLayer = optionalInt(attribs, "OFFSET_LAYER");
                Field vanillaTick = optionalField(params, "vanillaTick");
                Field param2X = vanillaTick != null ? vanillaTick : params.getField("rainScroll");
                Field param2Y = vanillaTick != null ? params.getField("providerTick") : params.getField("snowScroll");
                Field param2W = optionalField(params, "providerAge");
                Field param3X = optionalField(params, "providerInvRadius");
                return new InstancedWeatherLayout(stride, locColumnSpan, offsetColumnSpan, locJitter, offsetJitter,
                        locParams, offsetParams, locColor, offsetColor, locLayer, offsetLayer,
                        params.getField("translateX"), params.getField("translateY"), params.getField("translateZ"),
                        params.getField("invRadius"), params.getField("cameraFracX"), params.getField("cameraFracZ"),
                        params.getField("partialTicks"), params.getField("age"),
                        param2X, param2Y, params.getField("rainStrength"), param2W, param3X);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Unsupported Angelica weather instancing layout", error);
            }
        }

        float read(Field field) {
            if (field == null) return 0f;
            try {
                return field.getFloat(null);
            } catch (IllegalAccessException error) {
                throw new IllegalStateException("Unable to read Angelica WeatherParams." + field.getName(), error);
            }
        }

        private static int optionalInt(Class<?> owner, String name) throws IllegalAccessException {
            try {
                return owner.getField(name).getInt(null);
            } catch (NoSuchFieldException ignored) {
                return -1;
            }
        }

        private static Field optionalField(Class<?> owner, String name) {
            try {
                return owner.getField(name);
            } catch (NoSuchFieldException ignored) {
                return null;
            }
        }
    }

    @Lwjgl3Aware
    private static final class Program {
        final int id, model, projection, framebufferSize, hasRemix, hasHostDepth, hasLightmap, snow;
        final int weather0, weather1, weather2, weather3, hasHostColor, hostColorIsComposite, checkRemixAlpha;

        Program(String vertex, String fragment) {
            id = GlProgram.graphics(vertex, fragment);
            model = uniform("ModelViewMat");
            projection = uniform("ProjMat");
            framebufferSize = uniform("FramebufferSize");
            hasRemix = uniform("HasRemixImage");
            checkRemixAlpha = uniform("CheckRemixAlpha");
            hasHostDepth = uniform("HasHostDepth");
            hasLightmap = uniform("HasLightmap");
            hasHostColor = uniform("HasHostColor");
            hostColorIsComposite = uniform("HostColorIsComposite");
            snow = uniform("Snow");
            weather0 = uniform("WeatherParams0");
            weather1 = uniform("WeatherParams1");
            weather2 = uniform("WeatherParams2");
            weather3 = uniform("WeatherParams3");
            glProgramUniform1i(id, uniform("Sampler0"), 0);
            glProgramUniform1i(id, uniform("Sampler1"), 1);
            glProgramUniform1i(id, uniform("RemixDepth"), 2);
            glProgramUniform1i(id, uniform("Lightmap"), 3);
            glProgramUniform1i(id, uniform("HostDepth"), 4);
            glProgramUniform1i(id, uniform("HostColor"), 5);
        }

        private int uniform(String name) { return glGetUniformLocation(id, name); }
    }
}
