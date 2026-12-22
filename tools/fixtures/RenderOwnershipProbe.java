package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;

import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.system.MemoryStack.stackPush;

/** Runs the release JAR's real compositor in a hidden OpenGL 4.5 context. */
final class RenderOwnershipProbe {
    private static final int WIDTH = 21;
    private static final float OPAQUE = 0.90f;
    private static final float WATER = 0.70f;
    private static final float GLASS = 0.60f;
    private static final float CLEAR = 0.50f;
    private static final int SHORE = 0xff7627;
    private static final int HOST_BACKGROUND = 0xf4f4f4;
    private static final int HOST_BLEND = 0xe83692;
    private static final int HOST_OVERLAY = 0xffee0c;
    private static final int RTX = 0x17dc64;
    private static final int RTX_SHADOW = 0x14171a;
    private static final String[] CASES = {"unmatched opaque shore", "water over glass at shore", "water over glass",
            "stained glass over water", "clear glass over water", "foreground fallback", "background fallback",
            "uncovered host transparency", "shadowed machine", "late overlay over clear glass", "foreground RTX hit",
            "color-only entity before late checkpoint", "unchanged covered opaque terrain",
            "ic2 clear glass opaque frame", "ic2 clear glass transparent pane", "ic2 clear glass host cutout fallback",
            "ic2 early color-only overlay", "bartworks early color-only overlay",
            "stained glass TIR sky reflection over opaque", "water sky reflection over opaque",
            "untraced physical glass warmup"};

    public static void main(String[] args) throws ReflectiveOperationException {
        var chestTexture = Class.forName("com.nvidia.rtxremix.gtnh.client.ChestScene$ChestTexture", false,
                RenderOwnershipProbe.class.getClassLoader());
        require(chestTexture.isAnnotationPresent(Lwjgl3Aware.class), "chest texture cleanup must use LWJGL 3");
        var stoneTexture = Class.forName("com.nvidia.rtxremix.gtnh.terrain.StoneSpriteTexture", false,
                RenderOwnershipProbe.class.getClassLoader());
        require(stoneTexture.isAnnotationPresent(Lwjgl3Aware.class), "stone sprite upload must use LWJGL 3");
        var waterHost = Class.forName("com.nvidia.rtxremix.gtnh.client.DistantScene$TerrainWaterHost", false,
                RenderOwnershipProbe.class.getClassLoader());
        require(waterHost.isAnnotationPresent(Lwjgl3Aware.class), "DH water allocator must use LWJGL 3");
        require(glfwInit(), "GLFW initialization");
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            long window = glfwCreateWindow(WIDTH, 1, "RTX color ownership", 0, 0);
            require(window != 0, "hidden OpenGL window");
            try {
                glfwMakeContextCurrent(window);
                GL.createCapabilities();
                System.out.println(glGetString(GL_RENDERER) + " / " + glGetString(GL_VERSION));
                verifyDistantShaders();
                var failures = new ArrayList<String>();
                verify(false, false, false, failures);
                verify(true, false, false, failures);
                verify(false, true, false, failures);
                verify(true, true, false, failures);
                verify(false, false, true, failures);
                verify(true, false, true, failures);
                verify(false, true, true, failures);
                verify(true, true, true, failures);
                verify(true, true, false, true, failures);
                verify(true, true, true, true, failures);
                verifyDepthOnlyAdversarialCases(false, false, failures);
                verifyDepthOnlyAdversarialCases(true, false, failures);
                verifyDepthOnlyAdversarialCases(false, true, failures);
                verifyDepthOnlyAdversarialCases(true, true, failures);
                verifyReducedPhysicalEdges(false, false);
                verifyReducedPhysicalEdges(true, false);
                verifyReducedPhysicalEdges(true, true);
                verifyCutoutFrameOverGlass();
                verifyTerrainColorOwnership();
                verifyRemixDepthHandoff();
                verifyDirectFrameOutput();
                verifyEarlyPass0Fallback();
                verifySharedOpaqueDepth(GL_DEPTH_COMPONENT24);
                verifySharedOpaqueDepth(GL_DEPTH_COMPONENT32F);
                verifyTranslucentMaskReuse();
                verifyDistantWaterMaskReuse();
                verifyShapeMaskReuse();
                verifyBatchedShapeDepth();
                verifyReconstructedEdge();
                verifyPartialTerrainColorOwnership();
                verifyClearGlassWithPendingTerrain();
                verifyClearCenterPass1GlassOverGlass(false, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                verifyClearCenterPass1GlassOverGlass(true, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                verifyClearCenterPass1GlassOverGlass(true, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
                verifyReusedRg32fClearGlassLivePreviewDepth();
                verifyDarkNightWaterAlphaDelta();
                verifyEntityOwnershipShading();
                verifyWeatherRefraction();
                verifyUnresolvedSectionBounds();
                verifyChestDepthRelease(chestTexture);
                require(failures.isEmpty(), String.join(System.lineSeparator(), failures));
            } finally {
                glfwDestroyWindow(window);
            }
            verifyCompatibilityProfileAlphaTestIsolation();
        } finally {
            glfwTerminate();
        }
    }

    private static void verifyCompatibilityProfileAlphaTestIsolation() {
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_COMPAT_PROFILE);
        long compatWindow = glfwCreateWindow(64, 32, "RTX compat alpha-test isolation", 0, 0);
        require(compatWindow != 0, "hidden compatibility OpenGL window");
        try {
            glfwMakeContextCurrent(compatWindow);
            GL.createCapabilities();
            verifyBatchedShapeDepth();
            verifyTranslucentMaskReuse();
            verifyDistantWaterMaskReuse();
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
            glEnable(GL_BLEND);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            glColorMask(false, true, false, true);
            glDisablei(GL_BLEND, 1);
            glColorMaski(1, true, false, true, false);
            var camera = new SceneCamera();
            camera.update(new Matrix4f(), new Matrix4f().ortho(-16, 16, -8, 8, 1, 64), 0, 0, 0);
            int waterBuffer = glCreateBuffers();
            int glassBuffer = glCreateBuffers();
            try (var stack = stackPush(); var mask = new GeometryDepthMask()) {
                glNamedBufferStorage(waterBuffer, stack.floats(
                        -12f, -4f, -20f, 0f, -4f, -20f, 0f, 4f, -20f,
                        -12f, -4f, -20f, 0f, 4f, -20f, -12f, 4f, -20f), 0);
                glNamedBufferStorage(glassBuffer, stack.floats(
                        2f, -4f, -12f, 12f, -4f, -12f, 12f, 4f, -12f,
                        2f, -4f, -12f, 12f, 4f, -12f, 2f, 4f, -12f), 0);
                var water = List.of(new TerrainScene.DepthGeometry(waterBuffer, 6, 0, 0, 0));
                var glass = List.of(new TerrainScene.DepthGeometry(glassBuffer, 6, 0, 0, 0));
                int physical = mask.renderPhysicalTranslucency(64, 32, camera, water, glass, List.of(), 0, true);
                var wSample = stack.mallocFloat(4);
                var gSample = stack.mallocFloat(4);
                glGetTextureSubImage(physical, 0, 20, 16, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, wSample);
                glGetTextureSubImage(physical, 0, 46, 16, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, gSample);
                require(wSample.get(0) > 0f && wSample.get(0) < 1f && wSample.get(1) < 0.5f && wSample.get(3) == 1f,
                        "water mask writes all RGBA channels when GL_ALPHA_TEST, GL_BLEND, and color mask are active");
                require(gSample.get(0) > 0f && gSample.get(0) < 1f && gSample.get(1) > 0.5f && gSample.get(1) < 1.5f
                        && gSample.get(3) == 1f,
                        "stained glass mask writes all RGBA channels when GL_ALPHA_TEST, GL_BLEND, and color mask are active");
                require(GL11.glIsEnabled(GL11.GL_ALPHA_TEST), "GL_ALPHA_TEST state is restored after mask draw");
                require(glIsEnabled(GL_BLEND), "GL_BLEND state is restored after mask draw");
                var restoredMask = stack.malloc(4);
                glGetBooleanv(GL_COLOR_WRITEMASK, restoredMask);
                require(restoredMask.get(0) == 0 && restoredMask.get(1) != 0
                        && restoredMask.get(2) == 0 && restoredMask.get(3) != 0,
                        "draw buffer zero's color mask is restored after mask draw");
                glGetBooleani_v(GL_COLOR_WRITEMASK, 1, restoredMask);
                require(restoredMask.get(0) != 0 && restoredMask.get(1) == 0
                        && restoredMask.get(2) != 0 && restoredMask.get(3) == 0,
                        "mask generation keeps the other draw buffer's color mask");
                require(!glIsEnabledi(GL_BLEND, 1), "mask generation keeps the other draw buffer's blend state");

                int fbDepth = mask.renderTranslucentFallback(64, 32, camera, water, List.of(), true);
                var fbSample = stack.mallocFloat(1);
                glGetTextureSubImage(fbDepth, 0, 20, 16, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, fbSample);
                require(fbSample.get(0) > 0f && fbSample.get(0) < 1f,
                        "fallback mask writes depth when GL_ALPHA_TEST is enabled");
                require(GL11.glIsEnabled(GL11.GL_ALPHA_TEST), "GL_ALPHA_TEST state is restored after fallback draw");
                require(glIsEnabled(GL_BLEND), "GL_BLEND state is restored after fallback draw");
                glColorMask(true, true, true, true);
                glDisable(GL_BLEND);
                require(glGetError() == GL_NO_ERROR, "compatibility-profile mask OpenGL error");
                System.out.println("PASS compatibility-profile alpha test and per-draw-buffer state isolation");
            } finally {
                glDeleteBuffers(waterBuffer);
                glDeleteBuffers(glassBuffer);
            }
        } finally {
            glfwDestroyWindow(compatWindow);
        }
    }

    private static void verifyChestDepthRelease(Class<?> chestTexture) throws ReflectiveOperationException {
        var textureConstructor = chestTexture.getDeclaredConstructors()[0];
        textureConstructor.setAccessible(true);
        var texture = textureConstructor.newInstance(null, 0L, 0L, null);
        var chestMesh = Class.forName("com.nvidia.rtxremix.gtnh.client.ChestScene$ChestMesh");
        var meshConstructor = chestMesh.getDeclaredConstructors()[0];
        meshConstructor.setAccessible(true);
        var meshesField = chestTexture.getDeclaredField("meshes");
        meshesField.setAccessible(true);
        @SuppressWarnings("unchecked")
        var meshes = (Map<Object, Object>) meshesField.get(texture);
        var release = chestTexture.getDeclaredMethod("release");
        release.setAccessible(true);
        for (int cycle = 0; cycle < 2; cycle++) {
            int depth = glCreateBuffers();
            try {
                require(glIsBuffer(depth), "chest depth buffer allocated");
                meshes.put(null, meshConstructor.newInstance(null, depth, 0, DepthBounds.UNBOUNDED));
                release.invoke(texture);
                require(meshes.isEmpty() && !glIsBuffer(depth), "chest close releases its depth buffer");
            } finally {
                glDeleteBuffers(depth);
            }
        }
        require(glGetError() == GL_NO_ERROR, "chest cleanup OpenGL error");
        System.out.println("PASS chest depth buffer release repeated without a stale handle");
    }

    private static void verifyUnresolvedSectionBounds() {
        var camera = new SceneCamera();
        camera.update(new Matrix4f(), new Matrix4f().ortho(-64, 64, -32, 32, 1, 128), 0, 0, 0);
        var section = new TerrainSection.Build(0, 0, -32, new Object(), 1);
        require(!GeometryDepthMask.nearSectionBounds(camera, section), "remote section is safe to mask");
        require(GeometryDepthMask.nearSectionBounds(camera, new TerrainSection.Build(-16, -16, -16, new Object(), 1)),
                "unresolved geometry around the camera forces host fallback");
        try (var stack = stackPush(); var mask = new GeometryDepthMask()) {
            int depth = mask.renderTranslucentFallback(64, 32, camera, List.of(), List.of(section), true);
            var inside = stack.mallocFloat(1);
            var outside = stack.mallocFloat(1);
            glGetTextureSubImage(depth, 0, 36, 20, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, inside);
            glGetTextureSubImage(depth, 0, 20, 20, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, outside);
            require(Math.abs(inside.get(0) - 13f / 127f) < 0.0001f, "mask records the unresolved section's front depth");
            require(outside.get(0) == 1f, "unrelated water pixels are available for RTX");
            require(glGetError() == GL_NO_ERROR, "section bounds OpenGL error");
            System.out.println("PASS unresolved section masks its projection without blocking adjacent pixels");
        }
    }

    private static void verifyDistantShaders() {
        var root = "/assets/distanthorizons/shaders/terrain/gl/";
        try (var vertex = RenderOwnershipProbe.class.getResourceAsStream(root + "vert.vert");
                var fragment = RenderOwnershipProbe.class.getResourceAsStream(root + "frag.frag")) {
            if (vertex == null && fragment == null) return;
            require(vertex != null && fragment != null, "incomplete DH terrain shader pair");
            var lighting = new DistantLighting();
            int program = glCreateProgram();
            try {
                for (var input : List.of(vertex, fragment)) {
                    int shader = glCreateShader(input == vertex ? GL_VERTEX_SHADER : GL_FRAGMENT_SHADER);
                    try {
                        glShaderSource(shader, lighting.patch(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
                        glCompileShader(shader);
                        require(glGetShaderi(shader, GL_COMPILE_STATUS) == GL_TRUE, glGetShaderInfoLog(shader));
                        glAttachShader(program, shader);
                    } finally {
                        glDeleteShader(shader);
                    }
                }
                glLinkProgram(program);
                require(glGetProgrami(program, GL_LINK_STATUS) == GL_TRUE, glGetProgramInfoLog(program));
                for (String name : List.of("remixSun", "remixSky", "remixWaves", "remixRange",
                        "remixDome", "remixHasDome", "uLightMap", "uBlockAtlas")) {
                    require(glGetUniformLocation(program, name) >= 0, "missing DH uniform " + name);
                }
                System.out.println("PASS Distant Horizons terrain shader pair with material and sky lighting");
            } finally {
                glDeleteProgram(program);
            }
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    private static void verify(boolean writesDepth, boolean requireTerrainCoverage, boolean depthOnly, List<String> failures) {
        verify(writesDepth, requireTerrainCoverage, depthOnly, false, failures);
    }

    private static void verify(boolean writesDepth, boolean requireTerrainCoverage, boolean depthOnly,
            boolean distant, List<String> failures) {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F);
        int physical = texture(GL_RGBA32F);
        int fallback = texture(GL_R32F);
        int machines = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            float[] before = {0.40f, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE,
                    OPAQUE, OPAQUE, CLEAR, OPAQUE, CLEAR, CLEAR, OPAQUE, OPAQUE, OPAQUE, OPAQUE};
            depths(hostDepth, before);
            int[] opaqueColor = new int[WIDTH];
            Arrays.fill(opaqueColor, HOST_BACKGROUND);
            if (!depthOnly) {
                opaqueColor[0] = SHORE;
                opaqueColor[15] = HOST_OVERLAY;
            }
            colors(hostColor, opaqueColor);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "host framebuffer");
            if (distant) {
                // Initial allocation / resize invalidates all checkpoints. Exercise the next stable frame.
                composite.captureTerrainPreview(target, depthOnly);
                composite.discardTerrainPreview();
                composite.markDistantTerrain(target);
                composite.distantFade(112f, 142f);
            }
            composite.captureTerrainPreview(target, depthOnly);
            // The main host layer wrote no color in depth-only mode. These colors
            // belong to separate host draws and arrive after the terrain checkpoint.
            opaqueColor[0] = SHORE;
            opaqueColor[15] = HOST_OVERLAY;
            opaqueColor[11] = HOST_OVERLAY;
            opaqueColor[16] = HOST_OVERLAY;
            opaqueColor[17] = HOST_OVERLAY;
            colors(hostColor, opaqueColor);
            require(composite.checkpointLateRaster(target), "late raster checkpoint");
            require(composite.canCaptureLateRaster(target), "translucent capture target");
            glEnable(GL_STENCIL_TEST);
            glEnable(GL_DEPTH_TEST);
            glDepthMask(true);
            glStencilFunc(GL_ALWAYS, 0, -1);
            require(composite.canCaptureDeferredRaster(target), "an unrestrictive stencil allows the host snapshot");
            require(composite.supportsPrimaryTerrain(target), "an unrestrictive stencil allows primary terrain");
            glStencilFuncSeparate(GL_BACK, GL_EQUAL, 0, -1);
            require(!composite.canCaptureDeferredRaster(target), "a stencil that clips back faces still uses host fallback");
            require(!composite.supportsPrimaryTerrain(target), "a stencil that clips back faces blocks primary terrain");
            glStencilFunc(GL_ALWAYS, 0, -1);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_STENCIL_TEST);
            composite.captureDeferredTranslucency(target, false, false);

            float[] after = writesDepth
                    ? new float[] {0.40f, WATER, WATER, GLASS, WATER, 0.55f, WATER, 0.75f, OPAQUE, WATER, GLASS, OPAQUE,
                            OPAQUE, CLEAR, OPAQUE, CLEAR, CLEAR, GLASS, GLASS, WATER, GLASS}
                    : before;
            depths(hostDepth, after);
            int[] mixedHost = {SHORE, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND,
                    HOST_BLEND, HOST_BACKGROUND, HOST_BLEND, HOST_BLEND, HOST_OVERLAY, HOST_BACKGROUND,
                    HOST_BACKGROUND, HOST_BACKGROUND, HOST_OVERLAY, HOST_OVERLAY, HOST_BLEND,
                    HOST_BLEND, HOST_BLEND, HOST_BLEND};
            if (writesDepth) mixedHost[3] = HOST_BACKGROUND; // Clear connected-glass texel still wrote depth.
            colors(hostColor, mixedHost);
            composite.captureDeferredTranslucency(target, true, false);
            mixedHost[9] = HOST_OVERLAY;
            colors(hostColor, mixedHost);

            colors(rtxColor, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX_SHADOW, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX,
                    RTX, RTX, RTX);
            depths(rtxDepth, 1, 0.84f, 0.84f, 0.84f, 0.84f, 0.84f, 0.84f, 0.84f, OPAQUE, 0.84f, 0.30f, OPAQUE, OPAQUE,
                    CLEAR, OPAQUE, OPAQUE, CLEAR, 0.84f, 1.0f, 1.0f, 0.0f);
            depths(fallback, 1, 1, 1, 1, 1, 0.55f, 0.80f, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
            depths(machines, 1, 1, 1, 1, 1, 1, 1, 1, OPAQUE, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, stack.floats(
                    1, 0, 1, 1, WATER, 0, 1, 1, WATER, 0, 1, 1, GLASS, 1, 1, 1, CLEAR, 2, OPAQUE, 1,
                    WATER, 0, 1, 1, WATER, 0, 1, 1, 1, 0, 1, 1, 1, 0, 1, 1, CLEAR, 2, OPAQUE, 1, GLASS, 1, 1, 1,
                    1, 0, 1, 1, 1, 0, 1, 1, CLEAR, 2, CLEAR, 1, CLEAR, 2, OPAQUE, 1, 1, 0, 1, 1,
                    CLEAR, 2, CLEAR, 1, GLASS, 1, 1, 1,
                    GLASS, 1, 1, 1, WATER, 0, 1, 1, GLASS, 1, 1, 1));
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, writesDepth, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    machines, 0, null, true, requireTerrainCoverage, state, false), "world composite draw");
            var rgba = stack.malloc(WIDTH * 4);
            var depth = stack.mallocFloat(WIDTH);
            glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            glReadPixels(0, 0, WIDTH, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            int[] expected = {SHORE, RTX, RTX, RTX, RTX, HOST_BLEND, HOST_BLEND, HOST_BLEND,
                    RTX_SHADOW, HOST_OVERLAY, HOST_BLEND, HOST_OVERLAY, RTX, RTX, RTX, HOST_OVERLAY, HOST_OVERLAY, HOST_BLEND,
                    RTX, RTX, HOST_BLEND};
            String mode = writesDepth ? "depth-writing host" : "depth-write-disabled host";
            if (distant) mode += ", DH active";
            if (requireTerrainCoverage) mode += ", verified terrain only";
            if (depthOnly) mode += ", depth-only terrain";
            for (int x = 0; x < WIDTH; x++) {
                int offset = x * 4;
                int rgb = Byte.toUnsignedInt(rgba.get(offset)) << 16
                        | Byte.toUnsignedInt(rgba.get(offset + 1)) << 8 | Byte.toUnsignedInt(rgba.get(offset + 2));
                if (rgb != expected[x] || Math.abs(depth.get(x) - after[x]) > 0.000001f) {
                    failures.add("%s: %s expected %06x at depth %.4f, got %06x at %.4f"
                            .formatted(mode, CASES[x], expected[x], after[x], rgb, depth.get(x)));
                }
            }
            if (distant) {
                if (!depthOnly) {
                    // Move the fade interval in front of this miniature water surface.
                    composite.distantFade(0.06f, 0.12f);
                    colors(hostColor, mixedHost);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            machines, 0, null, true, true, state, false), "DH far water");
                    require(readColor(1) == HOST_BLEND && readColor(9) == HOST_OVERLAY
                            && Math.abs(readDepth(1) - WATER) < 1e-6f, "DH water %06x overlay %06x depth %f".formatted(readColor(1), readColor(9), readDepth(1)));
                }
                int farColor = texture(GL_RGBA8), farDepth = texture(GL_R32F);
                try {
                    int[] tint = new int[WIDTH];
                    Arrays.fill(tint, HOST_BLEND);
                    colors(farColor, tint);
                    float[] lod = new float[WIDTH];
                    lod[1] = 0.5f; // 1/6 unit from the camera, matching WATER.
                    lod[2] = 0.2f; // Unrelated surface behind the adjacent pixel.
                    depths(farDepth, lod);
                    composite.markDistantTerrain(target);
                    composite.distantDepth(farDepth, 0f, 1f / 12f, true);
                    composite.distantColor(farColor);
                    composite.distantLayers(CameraInfoParameterizedEXT.builder().forward(0,-0.28f,0.96f)
                            .right(1,0,0).up(0,0.96f,0.28f).build(), 0.16f, 0, 1, 0, 1);
                    composite.distantRtx(0f, 0f, 0f, 0L, 0L);
                    colors(hostColor, mixedHost);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            machines, 0, null, true, true, state, false), "DH fallback water transition");
                    require(readColor(1) != RTX && readColor(1) != HOST_BLEND && readColor(2) == RTX
                            && readColor(9) == HOST_OVERLAY && Math.abs(readDepth(1) - WATER) < 1e-6f,
                            "DH fallback blend must preserve unmatched water, overlay and host depth");
                    composite.distantRtx(0.16f, 0f, 0f, -1L, 1L);
                    colors(hostColor, mixedHost);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            machines, 0, null, true, true, state, false) && readColor(1) != RTX
                            && readColor(2) == RTX && readColor(9) == HOST_OVERLAY,
                            "land and unrelated water sectors do not disable local water fallback");
                    composite.distantRtx(0.16f, 0f, 0f, 0L, -1L);
                    colors(hostColor, mixedHost);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            machines, 0, null, true, true, state, false), "DH RTX water seam");
                    require(readColor(1) == RTX && readColor(2) == RTX
                            && readColor(9) == HOST_OVERLAY && Math.abs(readDepth(1) - WATER) < 1e-6f,
                            "DH RTX water must stay pure RTX without raster band");
                } finally {
                    glDeleteTextures(new int[]{farColor, farDepth});
                }
            }
            colors(hostColor, mixedHost);
            depths(rtxDepth, new float[WIDTH]);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    machines, 0, null, true, requireTerrainCoverage, state, false), "physical warmup draw");
            for (int x = 0; x < WIDTH; x++) {
                if (readColor(x) != mixedHost[x]) {
                    failures.add("%s: unwritten warmup must preserve color for %s".formatted(mode, CASES[x]));
                }
            }
            require(glGetError() == GL_NO_ERROR, "OpenGL error");
            System.out.println(mode + ": " + Arrays.toString(CASES));
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback, machines});
        }
    }

    private static void verifyClearGlassWithPendingTerrain() {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8), rtxDepth = texture(GL_R32F), physical = texture(GL_RGBA32F);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(target != null, "partial clear glass target");
            var host = new int[WIDTH];
            var rtx = new int[WIDTH];
            var opaque = new float[WIDTH];
            var hits = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            Arrays.fill(opaque, OPAQUE);
            Arrays.fill(hits, 0.95f);
            hits[2] = 0.2f;
            hits[3] = 0f;
            colors(hostColor, host);
            colors(rtxColor, rtx);
            depths(hostDepth, opaque);
            depths(rtxDepth, hits);
            var mask = stack.mallocFloat(WIDTH * 4);
            for (int x = 0; x < WIDTH; x++) mask.put(CLEAR).put(2f).put(OPAQUE).put(1f);
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, mask.flip());
            var camera = new CameraInfoParameterizedEXT();
            var sections = new SectionColorCoverage();
            sections.reset(0d, 0d);
            sections.mark(0, 0, 0, true);
            sections.mark(16, 0, 0, false);
            composite.captureTerrainPreview(target, false);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.checkpointLateRaster(target), "partial clear glass raster checkpoint");
            host[1] = HOST_OVERLAY;
            colors(hostColor, host);
            var state = new TerrainComposite.DeferredTranslucency(physical, 0, true, true, false, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, state, false), "partial clear glass composite");
            require(readColor(0) == RTX, "verified clear glass refracts through to a different RTX depth");
            require(readColor(1) == HOST_OVERLAY, "partial clear glass preserves a late raster overlay");
            require(readColor(2) == HOST_BACKGROUND, "partial clear glass rejects a nearer RTX hit");
            require(readColor(3) == HOST_BACKGROUND, "partial clear glass rejects unwritten RTX depth");
            require(glGetError() == GL_NO_ERROR, "partial clear glass OpenGL error");
            System.out.println("PASS clear glass in a ready section with pending terrain");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, physical});
        }
    }

    private static void verifyClearCenterPass1GlassOverGlass(boolean translucentDepthOnly,
            TerrainComposite.TerrainPreview preview) {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8), rtxDepth = texture(GL_R32F);
        int physical = texture(GL_RG32F), fallback = texture(GL_R32F);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(target != null, "stacked Pass 1 glass target");
            float[] before = new float[WIDTH];
            Arrays.fill(before, OPAQUE);
            before[1] = 1f;
            int[] opaque = new int[WIDTH];
            Arrays.fill(opaque, HOST_BACKGROUND);
            colors(hostColor, opaque);
            depths(hostDepth, before);
            composite.captureTerrainPreview(target, preview);
            require(composite.hasCoveredTerrainPreview(target), "covered preview is active for " + preview);
            require(composite.checkpointLateRaster(target), "stacked Pass 1 glass checkpoint");
            composite.captureDeferredTranslucency(target, false, false);

            // Pixel 0: clear-center Pass 1 glass (0.60) over stained glass (0.75) over opaque.
            // Pixel 1: clear-center Pass 1 glass (0.60) over stained glass (0.75) over sky.
            // Pixel 2: closer untracked Pass 1 depth (0.45) in front of glass (0.60).
            // Pixel 3: fallback Pass 1 surface (0.75) behind clear-center glass (0.60).
            // Pixel 4: late raster overlay after Pass 1 over stacked glasses.
            // Pixel 5: nearer RTX foreground hit (0.30) in front of stacked glasses.
            // Pixel 6: water (0.70) with deeper mismatched host depth (0.80) must still reject.
            float[] after = before.clone();
            after[0] = 0.75f;
            after[1] = 0.75f;
            after[2] = 0.45f;
            after[3] = 0.75f;
            after[4] = 0.75f;
            after[5] = 0.75f;
            after[6] = 0.80f;
            depths(hostDepth, after);
            int hostAfterPass = translucentDepthOnly ? HOST_BACKGROUND : HOST_BLEND;
            int[] mixed = opaque.clone();
            for (int x = 0; x <= 6; x++) mixed[x] = hostAfterPass;
            colors(hostColor, mixed);
            composite.captureDeferredTranslucency(target, true, translucentDepthOnly);
            mixed[4] = HOST_OVERLAY;
            colors(hostColor, mixed);

            int[] rtx = new int[WIDTH];
            Arrays.fill(rtx, RTX);
            colors(rtxColor, rtx);
            float[] hits = new float[WIDTH];
            Arrays.fill(hits, 0.84f);
            hits[1] = 1f;
            hits[5] = 0.30f;
            depths(rtxDepth, hits);
            float[] fallbackDepth = new float[WIDTH];
            Arrays.fill(fallbackDepth, 1f);
            fallbackDepth[3] = 0.75f;
            depths(fallback, fallbackDepth);
            var mask = stack.mallocFloat(WIDTH * 2);
            for (int x = 0; x < WIDTH; x++) {
                if (x <= 5) mask.put(GLASS).put(1f);
                else if (x == 6) mask.put(WATER).put(0f);
                else mask.put(1f).put(0f);
            }
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RG, GL_FLOAT, mask.flip());
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, true, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0, translucentDepthOnly);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, state, false), "stacked Pass 1 glass composite");
            require(readColor(0) == RTX, "clear-center Pass 1 glass over stained glass keeps RTX (" + preview + ", " + translucentDepthOnly + ")");
            require(readColor(1) == RTX, "clear-center Pass 1 glass over stained glass against sky keeps RTX (" + preview + ", " + translucentDepthOnly + ")");
            require(readColor(2) == hostAfterPass, "closer host Pass 1 depth in front of glass still preserves host");
            require(readColor(3) == hostAfterPass, "fallback Pass 1 block behind clear-center glass still preserves host");
            require(readColor(4) == HOST_OVERLAY, "late overlay over stacked Pass 1 glasses still preserves host");
            require(readColor(5) == hostAfterPass, "foreground RTX hit before stacked Pass 1 glasses still preserves host");
            require(readColor(6) == hostAfterPass, "water keeps strict host depth match");
            require(glGetError() == GL_NO_ERROR, "stacked Pass 1 glass OpenGL error");
            System.out.println("PASS clear-center Pass 1 glass over stained glass (preview=" + preview
                    + ", depthOnly=" + translucentDepthOnly + ")");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback});
        }
    }

    private static void verifyReusedRg32fClearGlassLivePreviewDepth() {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8), rtxDepth = texture(GL_R32F);
        int physical = texture(GL_RG32F);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(target != null, "rg32f clear glass target");
            var mask = stack.mallocFloat(WIDTH * 2);
            for (int x = 0; x < WIDTH; x++) mask.put(CLEAR).put(2f);
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RG, GL_FLOAT, mask.flip());
            var camera = new CameraInfoParameterizedEXT();
            int[] host = new int[WIDTH];
            int[] rtx = new int[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            colors(rtxColor, rtx);
            float[] hits = new float[WIDTH];
            Arrays.fill(hits, 0.92f);
            depths(rtxDepth, hits);

            // Frame 1: clear glass in front of opaque wall at 0.90 -> RTX refracts cleanly using live terrainPreviewDepth.
            float[] depthFrame1 = new float[WIDTH];
            Arrays.fill(depthFrame1, OPAQUE);
            colors(hostColor, host);
            depths(hostDepth, depthFrame1);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            require(composite.checkpointLateRaster(target), "rg32f frame1 checkpoint");
            var state = new TerrainComposite.DeferredTranslucency(physical, 0, true, true, false, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, state, false), "rg32f frame1 draw");
            require(readColor(0) == RTX, "reused RG32F clear glass composite displays RTX on frame 1");

            // Frame 2: same unchanged RG32F mask, but host terrain preview depth changes on pixel 0 and an entity
            // replaces depth on pixel 1 -> live terrainPreviewDepth detects the entity while keeping pixel 0 RTX.
            float[] depthFrame2 = new float[WIDTH];
            Arrays.fill(depthFrame2, 0.85f);
            colors(hostColor, host);
            depths(hostDepth, depthFrame2);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            depthFrame2[1] = 0.65f; // uncaptured entity behind clear glass (0.50) and in front of terrain (0.85)
            host[1] = HOST_OVERLAY;
            depths(hostDepth, depthFrame2);
            colors(hostColor, host);
            require(composite.checkpointLateRaster(target), "rg32f frame2 checkpoint");
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, state, false), "rg32f frame2 draw");
            require(readColor(0) == RTX, "reused RG32F clear glass follows updated live terrainPreviewDepth");
            require(readColor(1) == HOST_OVERLAY, "reused RG32F clear glass preserves uncaptured entity behind glass");
            require(glGetError() == GL_NO_ERROR, "rg32f clear glass OpenGL error");
            System.out.println("PASS reused RG32F clear glass reads live terrainPreviewDepth");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, physical});
        }
    }

    private static void verifyDarkNightWaterAlphaDelta() {
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8), rtxDepth = texture(GL_R32F);
        int physical = texture(GL_RGBA32F), fallback = texture(GL_R32F);
        int fbo = glCreateFramebuffers();
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>()); var stack = stackPush()) {
            composite.setProjection(70, WIDTH);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            float[] before = new float[WIDTH];
            Arrays.fill(before, OPAQUE);
            int[] black = new int[WIDTH];
            depths(hostDepth, before);
            colors(hostColor, black); // (0,0,0,255) pitch-black seabed at midnight
            composite.captureTerrainPreview(target, true);
            require(composite.checkpointLateRaster(target), "dark night water checkpoint");
            composite.captureDeferredTranslucency(target, false, false);

            // Pixel 0: host night water keeps RGB=(0,0,0) while changing alpha 255->180 and writing water depth.
            // Pixel 1: same, plus DH Pass 1 later clears rasterColor alpha to 0 while keeping RGB=(0,0,0).
            float[] after = before.clone();
            after[0] = WATER;
            after[1] = WATER;
            depths(hostDepth, after);
            var waterPixel = stack.bytes((byte) 0, (byte) 0, (byte) 0, (byte) 180);
            glTextureSubImage2D(hostColor, 0, 0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, waterPixel);
            glTextureSubImage2D(hostColor, 0, 1, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, waterPixel);
            composite.captureDeferredTranslucency(target, true, false);
            var dhZeroAlpha = stack.bytes((byte) 0, (byte) 0, (byte) 0, (byte) 0);
            glTextureSubImage2D(hostColor, 0, 1, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, dhZeroAlpha);

            int[] rtx = new int[WIDTH];
            Arrays.fill(rtx, RTX);
            colors(rtxColor, rtx);
            float[] traced = new float[WIDTH];
            Arrays.fill(traced, OPAQUE);
            traced[0] = 0.84f;
            traced[1] = 0.84f;
            depths(rtxDepth, traced);
            float[] fb = new float[WIDTH];
            Arrays.fill(fb, 1f);
            depths(fallback, fb);
            var mask = stack.mallocFloat(WIDTH * 4);
            for (int x = 0; x < WIDTH; x++) {
                boolean isWater = x == 0 || x == 1;
                mask.put(isWater ? WATER : 1f).put(0f).put(1f).put(1f);
            }
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, mask.flip());
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, true, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, state, false), "dark night water composite draw");
            var rgba = stack.malloc(WIDTH * 4);
            glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            for (int px = 0; px <= 1; px++) {
                int off = px * 4;
                int rgb = Byte.toUnsignedInt(rgba.get(off)) << 16
                        | Byte.toUnsignedInt(rgba.get(off + 1)) << 8 | Byte.toUnsignedInt(rgba.get(off + 2));
                require(rgb == RTX, "dark night water pixel " + px + " expected RTX, got " + Integer.toHexString(rgb));
            }
            System.out.println("PASS dark night water with RGB=(0,0,0) and alpha delta retains RTX reflection");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback});
        }
    }

    private static void verifyEntityOwnershipShading() {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8), rtxDepth = texture(GL_R32F);
        int entityShape = texture(GL_R32F), physical = texture(GL_RGBA32F);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(target != null, "entity ownership target");
            float[] terrain = new float[WIDTH];
            Arrays.fill(terrain, OPAQUE);
            int[] host = new int[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            colors(hostColor, host);
            depths(hostDepth, terrain);
            composite.captureTerrainPreview(target, true);

            // Entity & chest pass writes foreground depths before checkpointLateRaster.
            float entity = 0.55f;
            float[] afterEntities = terrain.clone();
            afterEntities[0] = entity;      // Captured entity/chest over terrain -> RTX
            afterEntities[1] = entity;      // Uncaptured modded entity -> preserve host
            afterEntities[2] = OPAQUE;      // Cutout entity transparent hole over terrain -> RTX terrain
            afterEntities[3] = 0.72f;       // Cutout entity hole over uncaptured modded entity -> preserve host
            afterEntities[4] = entity;      // Captured entity with late overlay after Pass 1 -> preserve overlay
            afterEntities[5] = entity;      // Captured entity with missed/warmup RTX depth -> preserve host
            afterEntities[6] = 0.65f;       // Captured entity behind Pass 1 stained glass -> RTX glass+entity
            afterEntities[7] = 0.45f;       // Captured entity in front of Pass 1 water -> RTX entity
            depths(hostDepth, afterEntities);
            host[1] = HOST_OVERLAY;
            host[3] = HOST_OVERLAY;
            colors(hostColor, host);
            require(composite.checkpointLateRaster(target), "entity ownership late checkpoint");
            composite.captureDeferredTranslucency(target, false, false);

            // Pass 1 translucency: glass at 0.45 covers entity at 0.65 on pixel 6; water at 0.70 is behind entity at 0.45 on pixel 7.
            float[] afterPass1 = afterEntities.clone();
            afterPass1[6] = 0.45f;
            depths(hostDepth, afterPass1);
            int[] afterPass1Color = host.clone();
            afterPass1Color[6] = HOST_BLEND;
            colors(hostColor, afterPass1Color);
            composite.captureDeferredTranslucency(target, true, false);
            afterPass1Color[4] = HOST_OVERLAY; // Late particle/nametag after Pass 1.
            colors(hostColor, afterPass1Color);

            float[] shapes = new float[WIDTH];
            Arrays.fill(shapes, 1f);
            shapes[0] = entity;
            shapes[2] = entity;
            shapes[3] = entity;
            shapes[4] = entity;
            shapes[5] = entity;
            shapes[6] = 0.65f;
            shapes[7] = 0.45f;
            depths(entityShape, shapes);

            int[] rtx = new int[WIDTH];
            Arrays.fill(rtx, RTX);
            colors(rtxColor, rtx);
            float[] hits = new float[WIDTH];
            Arrays.fill(hits, OPAQUE);
            hits[0] = entity;
            hits[1] = entity;
            hits[2] = OPAQUE;
            hits[3] = 0.72f;
            hits[4] = entity;
            hits[5] = 0.0f; // Warmup / missed RTX trace
            hits[6] = 0.65f;
            hits[7] = 0.45f;
            depths(rtxDepth, hits);

            var mask = stack.mallocFloat(WIDTH * 4);
            for (int x = 0; x < WIDTH; x++) {
                if (x == 6) mask.put(0.45f).put(1f).put(1f).put(1f);
                else if (x == 7) mask.put(WATER).put(0f).put(1f).put(1f);
                else mask.put(1f).put(0f).put(1f).put(1f);
            }
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, mask.flip());
            var state = new TerrainComposite.DeferredTranslucency(physical, 0, true, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    entityShape, 0, null, true, true, state, false), "entity ownership composite");
            require(readColor(0) == RTX, "captured entity/chest gets RTX shading under requireTerrainCoverage");
            require(readColor(1) == HOST_OVERLAY, "uncaptured modded entity preserves host color");
            require(readColor(2) == RTX, "cutout entity transparent hole over terrain keeps RTX terrain");
            require(readColor(3) == HOST_OVERLAY, "cutout entity transparent hole over uncaptured entity preserves host");
            require(readColor(4) == HOST_OVERLAY, "late overlay over captured entity preserves host overlay");
            require(readColor(5) == HOST_BACKGROUND, "captured entity without matching RTX depth preserves host");
            require(readColor(6) == RTX, "captured entity behind Pass 1 stained glass gets RTX glass refraction");
            require(readColor(7) == RTX, "captured entity in front of Pass 1 water occludes water with RTX color");
            require(glGetError() == GL_NO_ERROR, "entity ownership OpenGL error");
            System.out.println("PASS entity and chest ownership shading under Angelica requireTerrainCoverage");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth, entityShape, physical});
        }
    }

    /** Reproduces missing-chunk background fill, foreground RTX hits on glass/water, and IC2 host cutout protection. */
    private static void verifyDepthOnlyAdversarialCases(boolean writesDepth, boolean requireTerrainCoverage,
            List<String> failures) {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F);
        int physical = texture(GL_RGBA32F);
        int fallback = texture(GL_R32F);
        int machines = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        String[] adversarialCases = {
                "host-only opaque depth versus unrelated RTX background", "water over glass at shore", "water over glass",
                "stained glass over water", "clear glass with visibly nearer RTX hit", "foreground fallback",
                "background fallback", "uncovered host transparency", "shadowed machine", "late overlay over clear glass",
                "foreground RTX hit", "color-only entity before late checkpoint", "unchanged covered opaque terrain",
                "ic2 clear glass opaque frame", "ic2 clear glass transparent pane", "ic2 clear glass host cutout fallback",
                "ic2 early color-only overlay", "bartworks early color-only overlay",
                "stained glass TIR sky reflection over opaque", "water with foreground RTX hit",
                "untraced physical glass warmup"
        };
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            float[] before = {0.40f, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE, OPAQUE,
                    OPAQUE, OPAQUE, CLEAR, OPAQUE, CLEAR, CLEAR, OPAQUE, OPAQUE, OPAQUE, OPAQUE};
            var terrainPreview = before.clone();
            terrainPreview[0] = 1f; // Host-only foreground will arrive after the covered draw.
            depths(hostDepth, terrainPreview);
            int[] opaqueColor = new int[WIDTH];
            Arrays.fill(opaqueColor, HOST_BACKGROUND);
            colors(hostColor, opaqueColor);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "host framebuffer");
            composite.captureTerrainPreview(target, true);
            depths(hostDepth, before);
            opaqueColor[15] = HOST_OVERLAY;
            opaqueColor[11] = HOST_OVERLAY;
            opaqueColor[16] = HOST_OVERLAY;
            opaqueColor[17] = HOST_OVERLAY;
            colors(hostColor, opaqueColor);
            require(composite.checkpointLateRaster(target), "late raster checkpoint");
            composite.captureDeferredTranslucency(target, false, false);

            float[] after = writesDepth
                    ? new float[] {0.40f, WATER, WATER, GLASS, WATER, 0.55f, WATER, 0.75f, OPAQUE, WATER, GLASS, OPAQUE,
                            OPAQUE, CLEAR, OPAQUE, CLEAR, CLEAR, GLASS, GLASS, WATER, GLASS}
                    : before;
            depths(hostDepth, after);
            int[] mixedHost = {HOST_BACKGROUND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND,
                    HOST_BLEND, HOST_BACKGROUND, HOST_BLEND, HOST_BLEND, HOST_OVERLAY, HOST_BACKGROUND,
                    HOST_BACKGROUND, HOST_BACKGROUND, HOST_OVERLAY, HOST_OVERLAY, HOST_BLEND,
                    HOST_BLEND, HOST_BLEND, HOST_BLEND};
            colors(hostColor, mixedHost);
            composite.captureDeferredTranslucency(target, true, false);
            mixedHost[9] = HOST_OVERLAY;
            colors(hostColor, mixedHost);

            colors(rtxColor, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX_SHADOW, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX, RTX,
                    RTX, RTX, RTX);
            depths(rtxDepth, 0.90f, 0.84f, 0.84f, 0.84f, 0.01f, 0.84f, 0.84f, 0.84f, OPAQUE, 0.84f, 0.30f, OPAQUE, OPAQUE,
                    CLEAR, OPAQUE, OPAQUE, CLEAR, 0.84f, 1.0f, 0.30f, 0.0f);
            depths(fallback, 1, 1, 1, 1, 1, 0.55f, 0.80f, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
            depths(machines, 1, 1, 1, 1, 1, 1, 1, 1, OPAQUE, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
            glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, stack.floats(
                    1, 0, 1, 1, WATER, 0, 1, 1, WATER, 0, 1, 1, GLASS, 1, 1, 1, CLEAR, 2, OPAQUE, 1,
                    WATER, 0, 1, 1, WATER, 0, 1, 1, 1, 0, 1, 1, 1, 0, 1, 1, CLEAR, 2, OPAQUE, 1, GLASS, 1, 1, 1,
                    1, 0, 1, 1, 1, 0, 1, 1, CLEAR, 2, CLEAR, 1, CLEAR, 2, OPAQUE, 1, 1, 0, 1, 1,
                    CLEAR, 2, CLEAR, 1, GLASS, 1, 1, 1,
                    GLASS, 1, 1, 1, WATER, 0, 1, 1, GLASS, 1, 1, 1));
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, writesDepth, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    machines, 0, null, true, requireTerrainCoverage, state, false), "adversarial depth-only composite draw");
            var rgba = stack.malloc(WIDTH * 4);
            var depth = stack.mallocFloat(WIDTH);
            glReadPixels(0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            glReadPixels(0, 0, WIDTH, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            int[] expected = {HOST_BACKGROUND, RTX, RTX, RTX, HOST_BLEND, HOST_BLEND, HOST_BLEND, HOST_BLEND,
                    RTX_SHADOW, HOST_OVERLAY, HOST_BLEND, HOST_OVERLAY, RTX, RTX, RTX, HOST_OVERLAY, HOST_OVERLAY, HOST_BLEND,
                    RTX, HOST_BLEND, HOST_BLEND};
            String mode = "adversarial depth-only (" + (writesDepth ? "depth-writing" : "depth-write-disabled")
                    + (requireTerrainCoverage ? ", verified terrain only" : "") + ")";
            for (int x = 0; x < WIDTH; x++) {
                int offset = x * 4;
                int rgb = Byte.toUnsignedInt(rgba.get(offset)) << 16
                        | Byte.toUnsignedInt(rgba.get(offset + 1)) << 8 | Byte.toUnsignedInt(rgba.get(offset + 2));
                if (rgb != expected[x] || Math.abs(depth.get(x) - after[x]) > 0.000001f) {
                    failures.add("%s: %s expected %06x at depth %.4f, got %06x at %.4f"
                            .formatted(mode, adversarialCases[x], expected[x], after[x], rgb, depth.get(x)));
                }
            }
            require(glGetError() == GL_NO_ERROR, "adversarial depth-only OpenGL error");
            System.out.println("PASS " + mode);
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback, machines});
        }
    }

    private static void verifyReducedPhysicalEdges(boolean writesDepth, boolean translucentDepthOnly) {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rayWidth = (WIDTH + 1) / 2;
        int rtxDepth = texture(GL_R32F, rayWidth);
        int physical = texture(GL_RGBA32F);
        int fallback = texture(GL_R32F);
        int pixel = 10, neighbor = 12;
        float foreground = 0.20f;
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            int[] opaque = new int[WIDTH];
            Arrays.fill(opaque, HOST_BACKGROUND);
            float[] before = new float[WIDTH];
            Arrays.fill(before, OPAQUE);
            before[pixel - 1] = foreground;
            int[] traceColor = new int[WIDTH];
            Arrays.fill(traceColor, RTX_SHADOW);
            traceColor[neighbor] = RTX;
            colors(rtxColor, traceColor);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, writesDepth, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0, translucentDepthOnly);
            for (int material = 0; material <= 2; material++) {
                float depth = material == 0 ? WATER : material == 1 ? GLASS : CLEAR;
                var host = opaque.clone();
                var after = before.clone();
                if (material != 2) {
                    if (!translucentDepthOnly) host[pixel] = host[neighbor] = HOST_BLEND;
                    if (writesDepth) after[pixel] = after[neighbor] = depth;
                }
                colors(hostColor, opaque);
                depths(hostDepth, before);
                composite.captureTerrainPreview(target, true);
                require(composite.hasDepthOnlyTerrainPreview(target), "covered terrain depth-only checkpoint");
                require(composite.checkpointLateRaster(target), "optical edge checkpoint");
                composite.captureDeferredTranslucency(target, false, false);
                colors(hostColor, host);
                depths(hostDepth, after);
                // The owned pass can finish with only a readable depth attachment.
                if (translucentDepthOnly) glNamedFramebufferReadBuffer(fbo, GL_NONE);
                try {
                    composite.captureDeferredTranslucency(target, true, translucentDepthOnly);
                } finally {
                    if (translucentDepthOnly) glNamedFramebufferReadBuffer(fbo, GL_COLOR_ATTACHMENT0);
                }
                float[] rays = new float[rayWidth];
                Arrays.fill(rays, foreground);
                float[] fallbackDepth = new float[WIDTH];
                var mask = stack.mallocFloat(WIDTH * 4);
                for (int x = 0; x < WIDTH; x++) {
                    boolean optics = x == pixel || x == neighbor;
                    mask.put(optics ? depth : 1f).put(optics ? material : 0).put(OPAQUE).put(1f);
                }
                mask.flip();
                String[] cases = {"foreground rays only", "valid neighboring ray", "different transparent layer",
                        "unknown transparency at neighbor", "unknown transparency at center",
                        "late color at neighbor", "late color at center"};
                for (int trial = 0; trial < cases.length; trial++) {
                    if (trial > 0) rays[6] = 0.84f;
                    mask.put(neighbor * 4 + 1, trial == 2 ? (material == 0 ? 1 : 0) : material);
                    Arrays.fill(fallbackDepth, 1f);
                    if (trial == 3) fallbackDepth[neighbor] = foreground;
                    if (trial == 4) fallbackDepth[pixel] = foreground;
                    depths(fallback, fallbackDepth);
                    depths(rtxDepth, rays);
                    int[] current = host.clone();
                    if (trial == 5) current[neighbor] = HOST_OVERLAY;
                    if (trial == 6) current[pixel] = HOST_OVERLAY;
                    colors(hostColor, current);
                    glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, mask);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            0, 0, null, true, true, state, false), "reduced-resolution optical edge composite");
                    int expected = trial == 1 ? RTX : current[pixel];
                    require(readColor(pixel) == expected, "optical edge material " + material + ": " + cases[trial]);
                }
                if (writesDepth && material < 2) {
                    // Celeritas drops a fully transparent glass texel before it can affect depth or color.
                    colors(hostColor, opaque);
                    depths(hostDepth, before);
                    composite.captureDeferredTranslucency(target, true, translucentDepthOnly);
                    rays[pixel / 2] = 0.84f;
                    depths(rtxDepth, rays);
                    for (int trial = 0; trial < 3; trial++) {
                        int[] current = opaque.clone();
                        if (trial == 1) current[pixel] = HOST_OVERLAY;
                        if (trial == 2) fallbackDepth[pixel] = foreground;
                        colors(hostColor, current);
                        depths(fallback, fallbackDepth);
                        require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                                0, 0, null, true, true, state, false), "clear texel composite");
                        int expected = material == 1 && trial == 0 ? RTX_SHADOW : current[pixel];
                        require(readColor(pixel) == expected, "clear texel material " + material + ", trial " + trial);
                    }
                }
            }
            require(glGetError() == GL_NO_ERROR, "reduced optical edge OpenGL error");
            System.out.println("PASS reduced-depth water, stained and clear glass reject foreground and host overlays"
                    + (translucentDepthOnly ? " with host translucent color disabled" : ""));
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback});
        }
    }

    private static void verifyCutoutFrameOverGlass() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rayWidth = 10;
        int rtxDepth = texture(GL_R32F, rayWidth);
        int physical = texture(GL_RGBA32F);
        int fallback = texture(GL_R32F);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var stack = stackPush(); var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            int[] opaque = new int[WIDTH];
            Arrays.fill(opaque, HOST_BACKGROUND);
            int[] traceColor = new int[WIDTH];
            Arrays.fill(traceColor, RTX);
            colors(rtxColor, traceColor);
            float frameBar = 0.40f;
            float[] before = new float[WIDTH];
            Arrays.fill(before, OPAQUE);
            // Cutout frame bars on both sides of pixel 10 (hole in front of glass) and a bar at pixel 4 over sky+glass.
            before[9] = before[11] = frameBar;
            before[3] = before[4] = frameBar;
            before[5] = 1f;
            float[] fallbackDepth = new float[WIDTH];
            Arrays.fill(fallbackDepth, 1f);
            depths(fallback, fallbackDepth);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            var state = new TerrainComposite.DeferredTranslucency(physical, fallback, true, true, true,
                    new CameraInfoParameterizedEXT(), 0, 0, true);
            for (int material = 1; material <= 2; material++) {
                float depth = material == 1 ? GLASS : CLEAR;
                float[] after = before.clone();
                if (material == 1) after[10] = depth;
                colors(hostColor, opaque);
                depths(hostDepth, before);
                composite.captureTerrainPreview(target, true);
                require(composite.checkpointLateRaster(target), "cutout over glass checkpoint");
                composite.captureDeferredTranslucency(target, false, false);
                depths(hostDepth, after);
                glNamedFramebufferReadBuffer(fbo, GL_NONE);
                try {
                    composite.captureDeferredTranslucency(target, true, true);
                } finally {
                    glNamedFramebufferReadBuffer(fbo, GL_COLOR_ATTACHMENT0);
                }
                var mask = stack.mallocFloat(WIDTH * 4);
                for (int x = 0; x < WIDTH; x++) {
                    boolean behindFrame = x >= 3 && x <= 12;
                    mask.put(behindFrame ? depth : 1f).put(behindFrame ? material : 0).put(before[x]).put(1f);
                }
                glTextureSubImage2D(physical, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_FLOAT, mask.flip());
                float[] rays = new float[rayWidth];
                Arrays.fill(rays, frameBar);
                // Pixel 4 (ray 2) misses into sky over rear glass while adjacent frame bar ray 1 hits the frame.
                rays[2] = 1f;
                rays[1] = frameBar;
                depths(rtxDepth, rays);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, true, true, state, false), "cutout frame over glass draw");
                require(readColor(10) == RTX,
                        "enclosed cutout hole over glass keeps RTX instead of flashing host/sky (material=" + material + ")");
                require(readColor(4) == RTX,
                        "foreground cutout bar over rear glass recovers neighbor bar ray (material=" + material + ")");

                // A late host overlay over the enclosed cutout hole must still stay visible.
                int[] withOverlay = opaque.clone();
                withOverlay[10] = HOST_OVERLAY;
                colors(hostColor, withOverlay);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, true, true, state, false), "cutout hole late overlay draw");
                require(readColor(10) == HOST_OVERLAY,
                        "late overlay over enclosed cutout glass hole stays preserved (material=" + material + ")");
            }
            require(glGetError() == GL_NO_ERROR, "cutout frame over glass OpenGL error");
            System.out.println("PASS cutout frame over stained/clear glass avoids host/sky flicker while preserving overlays");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, physical, fallback});
        }
    }


    private static void verifyRemixDepthHandoff() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8);
        int rayDepth = texture(GL_R32F);
        int reducedDepth = texture(GL_R32F, 11);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "native depth handoff framebuffer");
            glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, 0, 0);
            require(TerrainComposite.currentTarget(fbo, WIDTH, 1) == null, "detached depth is rejected");
            glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);

            int[] rasterColor = new int[WIDTH];
            int[] tracedColor = new int[WIDTH];
            float[] raster = new float[WIDTH];
            float[] traced = new float[WIDTH];
            Arrays.fill(rasterColor, HOST_BACKGROUND);
            Arrays.fill(tracedColor, RTX);
            Arrays.fill(raster, OPAQUE);
            float rayHit = OPAQUE - 0.001f;
            Arrays.fill(traced, rayHit);
            traced[2] = 0f;
            traced[3] = OPAQUE + 0.001f;
            colors(hostColor, rasterColor);
            colors(rayColor, tracedColor);
            depths(hostDepth, raster);
            depths(rayDepth, traced);
            composite.captureTerrainPreview(target, true);
            rasterColor[1] = HOST_OVERLAY;
            raster[1] = GLASS;
            colors(hostColor, rasterColor);
            depths(hostDepth, raster);
            require(composite.checkpointLateRaster(target), "checkpoint before native depth handoff");

            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f,
                    false, 0, 0, null, true, true, null, false), "reference draw without depth handoff");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - OPAQUE) < 1e-6f, "default depth stays host-owned");

            colors(hostColor, rasterColor);
            glEnable(GL_DEPTH_TEST);
            glDepthMask(false);
            glDepthFunc(GL_GREATER);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f,
                    false, 0, 0, null, true, true, null, true), "native depth handoff");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - rayHit) < 1e-6f, "owned RTX depth is written");
            require(readColor(1) == HOST_OVERLAY && Math.abs(readDepth(1) - GLASS) < 1e-6f, "host foreground stays intact");
            require(readColor(2) == HOST_BACKGROUND && Math.abs(readDepth(2) - OPAQUE) < 1e-6f, "invalid RTX pixel stays host-owned");
            require(Math.abs(readDepth(3) - OPAQUE) < 1e-6f, "RTX depth cannot weaken existing occlusion");
            require(glIsEnabled(GL_DEPTH_TEST) && !glGetBoolean(GL_DEPTH_WRITEMASK)
                    && glGetInteger(GL_DEPTH_FUNC) == GL_GREATER, "depth state is restored after handoff");

            colors(hostColor, rasterColor);
            depths(hostDepth, raster);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f,
                    true, 0, 0, null, false, true, null, true), "early pass with downstream host depth reads");
            require(Math.abs(readDepth(0) - OPAQUE) < 1e-6f, "early handoff leaves downstream host depth intact");

            float[] reduced = new float[11];
            Arrays.fill(reduced, rayHit);
            depths(reducedDepth, reduced);
            colors(hostColor, rasterColor);
            depths(hostDepth, raster);
            require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f,
                    false, 0, 0, null, true, true, null, true), "reduced depth compatibility draw");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - OPAQUE) < 1e-6f,
                    "reduced resolution retains host depth");
            require(glGetError() == GL_NO_ERROR, "depth handoff OpenGL errors");
        } finally {
            glDepthFunc(GL_LESS);
            glDepthMask(true);
            glDisable(GL_DEPTH_TEST);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rayColor, rayDepth, reducedDepth});
        }
        System.out.println("RTX depth handoff: owned hit, host fallback, reduced resolution, and GL state verified");
    }

    private static float readDepth(int pixel) {
        try (var stack = stackPush()) {
            var depth = stack.mallocFloat(1);
            glReadPixels(pixel, 0, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            return depth.get(0);
        }
    }

    private static void verifyDirectFrameOutput() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8);
        int rayDepth = texture(GL_R32F);
        int reducedDepth = texture(GL_R32F, 11);
        int sky = texture(GL_RGBA8);
        int indexed = glCreateBuffers();
        int generic = glCreateBuffers();
        glNamedBufferStorage(indexed, 256, 0);
        glBindBufferRange(GL_SHADER_STORAGE_BUFFER, 0, indexed, 128, 64);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, generic);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>()); var stack = stackPush()) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "whole-frame output framebuffer");
            int[] host = new int[WIDTH];
            int[] rtx = new int[WIDTH];
            float[] raster = new float[WIDTH];
            float[] traced = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            Arrays.fill(raster, OPAQUE);
            Arrays.fill(traced, 0.4f);
            colors(hostColor, host);
            depths(hostDepth, raster);
            colors(rayColor, rtx);
            depths(rayDepth, traced);
            composite.captureTerrainPreview(target);
            require(composite.checkpointLateRaster(target), "direct frame checkpoint");

            var direct = TerrainComposite.WorldOutput.DIRECT_IF_COVERED;
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "whole-frame compositor draw");
            require(readColor(0) == RTX && readColor(WIDTH - 1) == RTX && Math.abs(readDepth(0) - 0.4f) < 1e-6f,
                    "whole-frame output copies native RGB and depth even across raster depth differences");
            require(glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING) == generic
                    && glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, 0) == indexed
                    && glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, 0) == 128
                    && glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, 0) == 64, "proof restores the host buffer range");

            for (var preview : new TerrainComposite.TerrainPreview[] {
                    TerrainComposite.TerrainPreview.COVERED_WITH_COLOR, TerrainComposite.TerrainPreview.DEPTH_ONLY}) {
                colors(hostColor, host);
                depths(hostDepth, raster);
                traced[0] = 1f;
                depths(rayDepth, traced);
                composite.discardTerrainPreview();
                composite.markDistantTerrain(target);
                composite.captureTerrainPreview(target, preview);
                require(composite.checkpointLateRaster(target), "miss checkpoint");
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false,
                        0, 0, null, true, true, null, false, direct), "host solid, ray sky");
                require(Math.abs(readDepth(0) - OPAQUE) < 1e-6f && readColor(1) == RTX
                        && readColor(0) == (preview == TerrainComposite.TerrainPreview.DEPTH_ONLY ? RTX : HOST_BACKGROUND),
                        "sky miss preserves wall depth and available host color " + preview);
            }
            composite.discardTerrainPreview();
            traced[0] = 0.4f;
            depths(rayDepth, traced);
            colors(hostColor, host);
            depths(hostDepth, raster);
            composite.captureTerrainPreview(target);
            require(composite.checkpointLateRaster(target), "restore direct checkpoint");
            // The same distant opaque surface must keep its fog when switching output modes.
            glClearTexImage(sky, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
            float near = 0.05f, far = 256f;
            float distant = (far - far * near / 96f) / (far - near);
            Arrays.fill(raster, distant);
            Arrays.fill(traced, distant);
            depths(hostDepth, raster);
            depths(rayDepth, traced);
            colors(hostColor, host);
            composite.captureTerrainPreview(target);
            composite.setProjection(70f, 1f);
            composite.setAerialPerspective(com.nvidia.rtxremix.CameraInfoParameterizedEXT.builder()
                    .forward(0, 0, 1).right(1, 0, 0).up(0, 1, 0).build(), sky, 0.025f);
            require(composite.checkpointLateRaster(target), "fog checkpoint");
            require(composite.drawTerrain(target, rayColor, rayDepth, near, far, false, 0, 0, null,
                    true, true, null, false, direct), "fog direct");
            int directFog = readColor(WIDTH / 2);
            colors(hostColor, host);
            depths(hostDepth, raster);
            require(composite.checkpointLateRaster(target), "fog hybrid checkpoint");
            require(composite.drawTerrain(target, rayColor, rayDepth, near, far, false, 0, 0, null,
                    true, true, null, false, TerrainComposite.WorldOutput.CHECK_ALPHA), "fog hybrid");
            require(directFog != RTX && directFog != HOST_BACKGROUND && directFog == readColor(WIDTH / 2),
                    "direct and hybrid produce the same fogged color");
            composite.setAerialPerspective(null, 0, 0f);
            Arrays.fill(raster, OPAQUE);
            Arrays.fill(traced, 0.4f);
            depths(hostDepth, raster);
            depths(rayDepth, traced);
            colors(hostColor, host);
            composite.captureTerrainPreview(target);

            host[1] = HOST_OVERLAY;
            colors(hostColor, host);
            depths(hostDepth, raster);
            require(composite.checkpointLateRaster(target), "checkpoint including a color-only entity");
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "color overlay fallback draw");
            require(readColor(1) == HOST_OVERLAY && readColor(0) == HOST_BACKGROUND,
                    "a color-only host overlay prevents full output across the whole frame");

            host[1] = HOST_BACKGROUND;
            raster[1] = GLASS;
            colors(hostColor, host);
            depths(hostDepth, raster);
            require(composite.checkpointLateRaster(target), "checkpoint including unowned depth");
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "depth-only overlay fallback draw");
            require(Math.abs(readDepth(1) - GLASS) < 1e-6f && readColor(0) == HOST_BACKGROUND,
                    "unowned depth also prevents whole-frame output");

            raster[1] = OPAQUE;
            depths(hostDepth, raster);
            require(composite.checkpointLateRaster(target), "checkpoint with covered terrain again");
            glClearTexSubImage(rayColor, 0, 1, 0, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(1f, 0f, 0f, 0f));
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "unwritten native output fallback draw");
            require(readColor(0) == HOST_BACKGROUND && readColor(1) == HOST_BACKGROUND,
                    "an unwritten pixel rejects direct output and preserves the host pixel");

            colors(rayColor, rtx);
            float[] reduced = new float[11];
            Arrays.fill(reduced, 0.4f);
            depths(reducedDepth, reduced);
            require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "unmatched-size fallback draw");
            require(readColor(0) == HOST_BACKGROUND && Math.abs(readDepth(0) - OPAQUE) < 1e-6f,
                    "lower-resolution primary depth is never broadcast to the whole frame");

            // Verified DEPTH_ONLY terrain under DLSS (reduced-resolution primary depth, full-res RTX color):
            // outputs full-res RTX color while keeping full-res host depth and preserving held first-person hand.
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(raster, OPAQUE);
            raster[WIDTH - 1] = 1.0f; // Sky pixel
            colors(hostColor, host);
            depths(hostDepth, raster);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            require(composite.checkpointLateRaster(target), "DLSS direct checkpoint");
            require(composite.checkpointBeforeHand(target), "DLSS hand checkpoint");
            // Minecraft clears the depth buffer before rendering the first-person hand.
            Arrays.fill(raster, 1.0f);
            host[1] = HOST_OVERLAY; // Held sword pixel drawn after before-hand checkpoint
            raster[1] = 0.25f;
            colors(hostColor, host);
            depths(hostDepth, raster);
            composite.markHandDrawn();
            reduced[10] = 1.0f; // Sky miss on reduced depth
            depths(reducedDepth, reduced);
            require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "DLSS direct output with held hand");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - 1.0f) < 1e-6f,
                    "DLSS direct output writes full-res RTX color without overwriting host depth");
            require(readColor(1) == HOST_OVERLAY && Math.abs(readDepth(1) - 0.25f) < 1e-6f,
                    "DLSS direct output preserves the held first-person hand");
            require(readColor(WIDTH - 1) == HOST_BACKGROUND,
                    "DLSS direct output preserves host sky pixels");
            int fallbackWeather = composite.weatherHostColor();
            require(fallbackWeather != 0 && readTextureColor(fallbackWeather, WIDTH - 1) == HOST_BACKGROUND,
                    "rain retains the host sky on the fallback path");
            composite.setNativeRtxSky(true);
            try {
                colors(hostColor, host);
                depths(hostDepth, raster);
                require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f, false, 0, 0, null,
                        true, true, null, false, direct), "native sky with DLSS and a late hand");
                require(readColor(WIDTH - 1) == RTX && readDepth(WIDTH - 1) == 1f,
                        "native sky uses full-resolution color and far depth on a reduced-depth miss");
                int nativeWeather = composite.weatherHostColor();
                require(nativeWeather != 0 && readTextureColor(nativeWeather, WIDTH - 1) == RTX
                        && readTextureColor(nativeWeather, 1) == HOST_OVERLAY,
                        "native sky rain samples the completed composite instead of the old raster sky");
                require(readColor(1) == HOST_OVERLAY && Math.abs(readDepth(1) - 0.25f) < 1e-6f,
                        "native sky preserves the first-person hand");
            } finally {
                composite.setNativeRtxSky(false);
            }
            composite.discardLateRasterCheckpoint();

            // Also verify DLSS direct output without hand keeps exact full-res terrain depth untouched.
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(raster, OPAQUE);
            raster[WIDTH - 1] = 1.0f;
            colors(hostColor, host);
            depths(hostDepth, raster);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            require(composite.checkpointLateRaster(target), "DLSS direct no-hand checkpoint");
            require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, direct), "DLSS direct output without hand");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - OPAQUE) < 1e-6f,
                    "DLSS direct output writes full-res RTX color and keeps full-res terrain depth");
            require(readColor(WIDTH - 1) == HOST_BACKGROUND,
                    "DLSS direct output preserves host sky without hand");

            String key = "rtxremix.gtnh.experimentalUpstreamColor";
            String previous = System.setProperty(key, "true");
            try {
                colors(hostColor, host);
                depths(hostDepth, raster);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                require(composite.checkpointLateRaster(target), "upstream overlay checkpoint");
                require(composite.drawTerrain(target, rayColor, reducedDepth, 0.05f, 256f, false, 0, 0, null,
                        true, true, null, false, direct), "upstream overlay draw");
                require(readColor(WIDTH - 1) == RTX && readDepth(WIDTH - 1) == 1.0f,
                        "upstream overlay includes dome color while retaining host sky depth");
            } finally {
                if (previous == null) System.clearProperty(key);
                else System.setProperty(key, previous);
            }

            // Extended Remix far plane (2048m vs host 256m) must trace distant DH mountains at 600m
            // without breaking near host terrain depth matching or overwriting host depth.
            int dhColor = texture(GL_RGBA8), dhDepth = texture(GL_R32F);
            try {
                float dhNear = 0.05f, hostFar = 256f, remixFar = 2048f;
                float nearHostDepth = (hostFar - hostFar * dhNear / 40f) / (hostFar - dhNear);
                float nearRemixDepth = (remixFar - remixFar * dhNear / 40f) / (remixFar - dhNear);
                float mountainRemixDepth = (remixFar - remixFar * dhNear / 600f) / (remixFar - dhNear);
                Arrays.fill(host, HOST_BACKGROUND);
                Arrays.fill(raster, nearHostDepth);
                raster[WIDTH - 3] = 1.0f; // Distant DH mountain at 600m (beyond host 256m far plane)
                raster[WIDTH - 1] = 1.0f; // Open sky
                colors(hostColor, host);
                depths(hostDepth, raster);
                composite.markDistantTerrain(target);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                require(composite.checkpointLateRaster(target), "extended far DH checkpoint");
                int[] lodTint = new int[WIDTH];
                Arrays.fill(lodTint, HOST_BLEND);
                colors(dhColor, lodTint);
                float[] lodD = new float[WIDTH];
                lodD[WIDTH - 3] = 1f / 600f; // lodViewDepth = 1.0 / (1/600 + 0) = 600m
                depths(dhDepth, lodD);
                composite.distantDepth(dhDepth, 0f, 1f, true);
                composite.distantColor(dhColor);
                composite.distantLayers(CameraInfoParameterizedEXT.builder().forward(0, 0, 1)
                        .right(1, 0, 0).up(0, 1, 0).build(), 160f, 0, -0.5f, 1, 0);
                composite.distantRtx(160f, 0f, 0f, -1L, -1L);
                composite.setRemixFarPlane(remixFar);
                Arrays.fill(reduced, nearRemixDepth);
                reduced[9] = mountainRemixDepth; // Maps to pixel WIDTH - 3 (18.5/21 * 11 = 9.69)
                reduced[10] = 1.0f;              // Maps to pixel WIDTH - 1 (sky)
                depths(reducedDepth, reduced);
                require(composite.drawTerrain(target, rayColor, reducedDepth, dhNear, hostFar, false, 0, 0, null,
                        true, true, null, false, direct), "extended Remix far plane DH direct output");
                require(readColor(0) == RTX && Math.abs(readDepth(0) - nearHostDepth) < 1e-6f,
                        "extended Remix far plane keeps near terrain RTX and exact host depth");
                require(readColor(WIDTH - 3) == RTX,
                        "distant DH mountain at 600m beyond host far plane stays RTX-lit");
                require(readColor(WIDTH - 1) == HOST_BACKGROUND,
                        "open sky stays host sky under extended Remix far plane");
                int wetMask = texture(GL_R32F);
                try {
                    composite.setNativeRtxSky(true);
                    colors(hostColor, host);
                    depths(hostDepth, raster);
                    // Simulate DH Pass 1 transparent copy clearing sky alpha to 0 while keeping RGB identical.
                    try (var alphaStack = stackPush()) {
                        var skyZeroAlpha = alphaStack.bytes((byte) ((HOST_BACKGROUND >> 16) & 0xFF),
                                (byte) ((HOST_BACKGROUND >> 8) & 0xFF), (byte) (HOST_BACKGROUND & 0xFF), (byte) 0);
                        glTextureSubImage2D(hostColor, 0, WIDTH - 1, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, skyZeroAlpha);
                    }
                    require(composite.drawTerrain(target, rayColor, reducedDepth, dhNear, hostFar, false, 0, 0, null,
                                    true, true, null, false, direct)
                                    && readColor(WIDTH - 1) == RTX && readDepth(WIDTH - 1) == 1f
                                    && readColor(WIDTH - 3) == RTX && readColor(0) == RTX,
                            "native sky and DH terrain retain their own depths under DLSS even when DH clears sky alpha");
                    int dhWeather = composite.weatherHostColor();
                    require(dhWeather != 0 && readTextureColor(dhWeather, WIDTH - 1) == RTX
                            && readTextureColor(dhWeather, WIDTH - 3) == RTX,
                            "DH rain refraction samples the completed composited sky and DH terrain");
                    float[] wetDepth = new float[WIDTH];
                    Arrays.fill(wetDepth, 1f);
                    wetDepth[WIDTH - 3] = (remixFar - remixFar / 600f) / (remixFar - 1f);
                    depths(wetMask, wetDepth);
                    composite.distantWater(wetMask, CameraInfoParameterizedEXT.builder().forward(0,-0.6f,0.8f)
                            .right(1,0,0).up(0,0.8f,0.6f).build(), 0f, 1f);
                    for (int frame = 0; frame < 12; frame++) {
                        composite.setNativeRtxSky(frame >= 6);
                        reduced[9] = frame % 2 == 0 ? 1f : (remixFar - remixFar * dhNear / 640f) / (remixFar - dhNear);
                        depths(reducedDepth, reduced);
                        colors(hostColor, host);
                        depths(hostDepth, raster);
                        require(composite.drawTerrain(target, rayColor, reducedDepth, dhNear, hostFar, false, 0, 0, null,
                                true, true, null, false, direct) && readColor(WIDTH - 3) == RTX
                                && readDepth(WIDTH - 3) == 1f, "DH water keeps RTX across sky and riverbed rays");
                    }
                    composite.distantWater(0, CameraInfoParameterizedEXT.builder().build(), 0f, 0f);
                } finally {
                    composite.setNativeRtxSky(false);
                    glDeleteTextures(wetMask);
                }
                Arrays.fill(raster, nearHostDepth);
                float[] nativeHits = new float[WIDTH];
                Arrays.fill(nativeHits, nearRemixDepth);
                nativeHits[0] = mountainRemixDepth;
                depths(rayDepth, nativeHits);
                Arrays.fill(lodD, 1f / 40f);
                depths(dhDepth, lodD);
                composite.distantLayers(CameraInfoParameterizedEXT.builder().forward(0, 0, 1)
                        .right(1, 0, 0).up(0, 1, 0).build(), 40f, 0, -1, 0, 0);
                for (long land : new long[]{1L, -1L}) {
                    colors(hostColor, host);
                    depths(hostDepth, raster);
                    composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
                    require(composite.checkpointLateRaster(target), "native rim checkpoint");
                    composite.distantRtx(40f, 0f, 0f, land, -1L);
                    require(composite.drawTerrain(target, rayColor, rayDepth, dhNear, hostFar, false, 0, 0, null,
                            true, true, null, false, direct), "native land seam");
                    require(readColor(0) == HOST_BACKGROUND && Math.abs(readDepth(0) - nearHostDepth) < 1e-6f,
                            "beyond-far ray must not clear host wall");
                    require(readColor(WIDTH / 2) == (land == -1L ? RTX : HOST_BLEND),
                            "direct land transition follows local geometry independently of water");
                }
                depths(rayDepth, traced);
            } finally {
                glDeleteTextures(new int[]{dhColor, dhDepth});
            }
            composite.discardTerrainPreview();
            composite.discardLateRasterCheckpoint();
            Arrays.fill(raster, OPAQUE);
            Arrays.fill(reduced, 0.4f);
            depths(reducedDepth, reduced);

            // Native resolution. Toggle a color-only animation that rejects the whole-frame proof.
            for (int frame = 0; frame < 32; frame++) {
                host[1] = HOST_BACKGROUND;
                colors(hostColor, host);
                depths(hostDepth, raster);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
                boolean overlay = (frame & 1) != 0;
                if (overlay) {
                    host[1] = HOST_OVERLAY;
                    colors(hostColor, host);
                }
                require(composite.checkpointLateRaster(target), "animation checkpoint");
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                        true, true, null, false, direct), "native animation draw");
                require(readColor(0) == RTX && readColor(1) == (overlay ? HOST_OVERLAY : RTX),
                        "only the animated pixel changes when direct output falls back");
                require(Math.abs(readDepth(0) - (overlay ? OPAQUE : 0.4f)) < 1e-6f,
                        "the whole-frame proof still controls depth writes");
            }
            require(glGetError() == GL_NO_ERROR, "whole-frame compositor OpenGL state");
        } finally {
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, 0);
            glDeleteBuffers(indexed);
            glDeleteBuffers(generic);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rayColor, rayDepth, reducedDepth, sky});
        }
        System.out.println("PASS whole-frame RTX color/depth, fog parity, same-frame fallbacks and asynchronous output counts");
    }

    private static void verifyShapeMaskReuse() {
        int buffer = glCreateBuffers();
        glNamedBufferStorage(buffer, new float[] {-1f, -1f, 0f, 1f, -1f, 0f, 0f, 1f, 0f}, 0);
        var commands = new GeometryDepthMask.ShapeBatch();
        var mesh = new Object();
        var matrix = new Matrix4f();
        try (var mask = new GeometryDepthMask()) {
            commands.add(mesh, buffer, 3, matrix);
            int depth = mask.renderShapes(WIDTH, 1, null, List.of(), false, commands);
            require(depth != 0 && mask.reusedShapeMasks() == 0, "initial entity mask replay");
            require(Math.abs(readMaskDepth(depth) - 0.5f) < 1e-6f, "entity depth covers the center pixel");
            matrix.translation(2, 0, 0);
            require(mask.renderShapes(WIDTH, 1, null, List.of(), false, commands) == depth
                    && mask.reusedShapeMasks() == 1, "identical recorded part reuses depth mask");

            commands.clear();
            commands.add(mesh, buffer, 3, matrix);
            require(mask.renderShapes(WIDTH, 1, null, List.of(), false, commands) == depth
                    && mask.reusedShapeMasks() == 1, "moving the part replays its mask");
            require(readMaskDepth(depth) == 1f, "moving the part clears the previous silhouette");
            commands.clear();
            commands.add(new Object(), buffer, 3, matrix);
            mask.renderShapes(WIDTH, 1, null, List.of(), false, commands);
            require(mask.reusedShapeMasks() == 1, "new mesh using the same GL buffer name replays its mask");
            mask.renderShapes(WIDTH, 2, null, List.of(), false, commands);
            require(mask.reusedShapeMasks() == 1, "resized framebuffer replays the mask");
            commands.clear();
            require(mask.renderShapes(WIDTH, 2, null, List.of(), false, commands) == 0, "empty replay skips the mask");
            require(glGetError() == GL_NO_ERROR, "shape mask OpenGL errors");
        } finally {
            glDeleteBuffers(buffer);
        }
        System.out.println("Shape mask reuse: static, moved, replaced, resized, and empty draws verified");
    }

    private static void verifyEarlyPass0Fallback() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int replacementColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rayColor = texture(GL_RGBA8);
        int rayDepth = texture(GL_R32F);
        int vao = glCreateVertexArrays();
        int hostProgram = GlProgram.fullscreen("""
                #version 330 core
                out vec4 color;
                void main() {
                    color = vec4(1.0, 0.0, 0.0, 1.0);
                    gl_FragDepth = 0.2;
                }
                """);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        glEnable(GL_DEPTH_TEST);
        glDepthMask(true);
        glDepthFunc(GL_ALWAYS);
        glUseProgram(hostProgram);
        glBindVertexArray(vao);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>()); var stack = stackPush()) {
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            int[] host = new int[WIDTH], ray = new int[WIDTH];
            float[] traced = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(ray, RTX);
            Arrays.fill(traced, OPAQUE);
            colors(hostColor, host);
            colors(rayColor, ray);
            depths(rayDepth, traced);
            var raster = (Runnable) () -> glDrawArrays(GL_TRIANGLES, 0, 3);

            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "schedule RTX before Pass 0");
            require(composite.drawPass0Fallback(target, raster), "conditional solid draw");
            require(composite.drawPass0Fallback(target, raster), "conditional cutout draw");
            require(composite.pass0WrittenForTest(target), "entity ownership requires the same accepted frame");
            require(readColor(0) == RTX && Math.abs(readDepth(0) - OPAQUE) < 1e-6f,
                    "both opaque draws skip when RTX writes color and depth");
            int reduced = texture(GL_R32F, 11);
            try {
                float[] cells = new float[11];
                Arrays.fill(cells, 0.81f);
                cells[10] = 0.63f;
                depths(reduced, cells);
                colors(hostColor, host);
                require(composite.drawPass0(target, rayColor, reduced, 0.05f, 256f), "DLSS Pass 0");
                require(composite.drawPass0Fallback(target, raster) && composite.pass0WrittenForTest(target),
                        "DLSS suppresses the fallback only with complete GPU coverage");
                require(readColor(0) == RTX && Math.abs(readDepth(WIDTH - 1) - 0.63f) < 1e-5f,
                        "odd-sized reduced depth maps to the final ray");
                cells[10] = Float.NaN;
                depths(reduced, cells);
                colors(hostColor, host);
                require(composite.drawPass0(target, rayColor, reduced, 0.05f, 256f), "invalid reduced ray");
                require(!composite.pass0WrittenForTest(target) && composite.drawPass0Fallback(target, raster)
                        && readColor(0) == 0xff0000, "single invalid DLSS ray restores the entire host draw");
            } finally {
                glDeleteTextures(reduced);
            }
            host[1] = 0x101820;
            ray[1] = 0xffffff;
            traced[1] = 1f;
            colors(hostColor, host);
            colors(rayColor, ray);
            depths(rayDepth, traced);
            glClearTexImage(hostDepth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(1f));
            composite.markDistantTerrain(target);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "daytime DH Pass 0");
            require(readColor(0) == RTX && readColor(1) == host[1] && readDepth(1) == 1f,
                    "DH color survives daytime dome misses without occluding near terrain");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, replacementColor, 0);
            colors(replacementColor, host);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "DH attachment replacement");
            require(readColor(1) == ray[1], "a replacement attachment cannot inherit DH");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
            composite.discardTerrainPreview();
            colors(hostColor, host);
            composite.markNightSky(target);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "night Pass 0");
            require(composite.drawPass0Fallback(target, raster), "conditional night cutout draw");
            require(readColor(0) == RTX && readColor(1) == host[1] && readDepth(1) == 1f,
                    "a white dome behind a leaf must leave the visible night sky and far depth intact");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, replacementColor, 0);
            colors(replacementColor, host);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "replacement color target");
            require(readColor(1) == ray[1], "a different color attachment has no visible night sky to preserve");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
            composite.discardTerrainPreview();
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "next frame without night sky");
            require(readColor(1) == ray[1], "night sky ownership expires with the frame");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, replacementColor, 0);
            require(!composite.drawPass0Fallback(target, raster), "replaced host color must draw normally");
            require(!composite.pass0WrittenForTest(target), "replacement attachment cannot inherit model ownership");
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);

            Arrays.fill(traced, 1f);
            depths(rayDepth, traced);
            composite.markNightSky(target);
            colors(hostColor, host);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "all sky night frame");
            require(composite.drawPass0Fallback(target, raster) && readColor(0) == 0xff0000,
                    "a sky-only frame cannot authorize skipping host terrain");
            composite.discardTerrainPreview();
            Arrays.fill(traced, OPAQUE);
            depths(rayDepth, traced);

            glClearTexSubImage(rayColor, 0, 1, 0, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0f, 0f, 0f, 0f));
            colors(hostColor, host);
            require(composite.drawPass0(target, rayColor, rayDepth, 0.05f, 256f), "schedule unwritten RTX image");
            require(readColor(0) == HOST_BACKGROUND, "incomplete RTX output leaves the whole host target intact");
            require(composite.drawPass0Fallback(target, raster), "conditional fallback draw");
            require(!composite.pass0WrittenForTest(target), "failed Pass 0 must draw the host models too");
            require(readColor(0) == 0xff0000 && Math.abs(readDepth(0) - 0.2f) < 1e-6f,
                    "current-frame fallback writes host color and depth even after a previous accepted frame");
            require(glGetError() == GL_NO_ERROR, "conditional Pass 0 OpenGL state");
        } finally {
            glUseProgram(0);
            glBindVertexArray(0);
            glDepthFunc(GL_LESS);
            glDisable(GL_DEPTH_TEST);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteProgram(hostProgram);
            glDeleteVertexArrays(vao);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, replacementColor, hostDepth, rayColor, rayDepth});
        }
        System.out.println("PASS Angelica Pass 0 early RTX output and same-frame GPU conditional fallback");
    }

    private static float readMaskDepth(int texture) {
        try (var stack = stackPush()) {
            var depth = stack.mallocFloat(1);
            glGetTextureSubImage(texture, 0, WIDTH / 2, 0, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            return depth.get(0);
        }
    }

    private static void verifyHostSnapshot(int texture) {
        try (var stack = stackPush()) {
            var rgba = stack.malloc(4);
            glGetTextureSubImage(texture, 0, WIDTH / 2, 0, 0, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            require(rgba.getInt(0) == -1, "standalone draws must leave the white host snapshot intact");
        }
    }

    private static void verifySharedOpaqueDepth(int format) throws ReflectiveOperationException {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8), hostDepth = texture(format);
        int rayColor = texture(GL_RGBA8), rayDepth = texture(GL_R32F);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        var frame = new CompositeDepthFrame<CompositeDepthFrame.Target>();
        try (var composite = new TerrainComposite(frame)) {
            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[] {1f, 1f, 1f, 1f});
            glClearTexImage(rayColor, 0, GL_RGBA, GL_FLOAT, new float[] {0f, 1f, 0f, 1f});
            glClearTexImage(rayDepth, 0, GL_RED, GL_FLOAT, new float[] {OPAQUE});
            glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, new float[] {OPAQUE});
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, true, 0, 0, null,
                    false, true, null, false), "capture opaque terrain for late draws");
            int opaque = composite.weatherWorldDepth();
            require(glGetTextureLevelParameteri(opaque, 0, GL_TEXTURE_INTERNAL_FORMAT) == format,
                    "opaque snapshot preserves host depth precision");
            require(Math.abs(readMaskDepth(opaque) - OPAQUE) < 1e-6f, "weather sees original opaque depth");

            // Simulate the coordinator publishing a successful opaque pass.
            var publish = CompositeDepthFrame.class.getDeclaredMethod("opaqueCaptured", Object.class);
            publish.setAccessible(true);
            publish.invoke(frame, target);
            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[] {1f, 0f, 0f, 1f});
            glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, new float[] {GLASS});
            glClearTexImage(rayDepth, 0, GL_RED, GL_FLOAT, new float[] {GLASS});
            composite.drawChest(target, rayColor, rayDepth, 0.05f, 256f, opaque);
            require(readColor(WIDTH / 2) == 0xff0000, "occluded chest keeps host color");
            composite.drawChest(target, rayColor, rayDepth, 0.05f, 256f, rayDepth);
            require(readColor(WIDTH / 2) == 0x00ff00, "visible chest uses RTX color");
            verifyHostSnapshot(composite.weatherHostColor());

            glClearTexImage(hostColor, 0, GL_RGBA, GL_FLOAT, new float[] {1f, 0f, 0f, 1f});
            glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, new float[] {OPAQUE});
            // A foreground entity covers only the first water pixel.
            glTextureSubImage2D(hostDepth, 0, 0, 0, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, new float[] {GLASS});
            var capture = composite.captureBeforeTranslucent(target);
            glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, new float[] {WATER});
            composite.captureAfterTranslucent(capture);
            glClearTexImage(rayDepth, 0, GL_RED, GL_FLOAT, new float[] {WATER});
            require(composite.drawWater(target, rayColor, rayDepth, rayDepth, new CameraInfoParameterizedEXT(), 1f, 0f),
                    "standalone water capture");
            require(readColor(0) == 0xff0000, "occluded water keeps host color");
            require(readColor(WIDTH / 2) == 0x00ff00, "visible water uses RTX color");
            verifyHostSnapshot(composite.weatherHostColor());
            System.out.println("PASS standalone chest and water preserve opaque host color");
            glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, new float[] {GLASS});
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    false, true, null, false), "capture later depth into the scratch texture");
            require(Math.abs(readMaskDepth(composite.weatherWorldDepth()) - GLASS) < 1e-6f,
                    "the scratch snapshot holds the updated depth");
            require(Math.abs(readMaskDepth(opaque) - OPAQUE) < 1e-6f,
                    "later depth capture leaves the shared opaque snapshot intact");
            require(glGetError() == GL_NO_ERROR, "opaque snapshot supports the host depth format");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[] {hostColor, hostDepth, rayColor, rayDepth});
        }
        System.out.println("PASS shared opaque depth snapshot, hex format " + Integer.toHexString(format));
    }

    private static void verifySectionDraws() {
        int buffer = glCreateBuffers();
        float[] triangles = {
                0f,0f,0f, 8f,0f,0f, 8f,8f,0f,
                0f,0f,0f, 8f,8f,0f, 0f,8f,0f
        };
        float[] page = new float[triangles.length*2];
        System.arraycopy(triangles,0,page,triangles.length,triangles.length);
        glNamedBufferStorage(buffer,page,0);
        try (var mask = new GeometryDepthMask()) {
            var camera = new SceneCamera();
            camera.update(new Matrix4f(),new Matrix4f().ortho(-24,24,-6,12,1,80),0.5,0.75,0.25);
            TerrainScene.DepthStorage storage = (start,count) -> {};
            var expected = new float[96*36*2];
            var actual = new float[expected.length];
            for (int count : new int[]{1,101}) {
                var glass = new java.util.ArrayList<TerrainScene.DepthGeometry>();
                for (int i=0; i<3; i++) for (int j=0; j<count; j++) {
                    glass.add(new TerrainScene.DepthGeometry(buffer,6,16*(i-1),0,-16-i*4,6,count == 1 ? null : storage));
                }
                int label = mask.renderPhysicalTranslucency(96,36,camera,List.of(),glass,List.of(),0,false);
                glGetTextureImage(label,0,GL_RG,GL_FLOAT,count == 1 ? expected : actual);
            }
            require(expected[2*(14*96+54)] < 1f && Arrays.equals(expected,actual), "page offsets and scalar depths agree");
            require(mask.savedSectionDraws() >= 299, "multi-draw crosses uniform batches");
            var unresolved = new java.util.ArrayList<TerrainSection.Build>();
            for (int i=0; i<200; i++) unresolved.add(new TerrainSection.Build(-16,0,-32,new Object(),i));
            int pending = mask.renderTranslucentFallback(96,36,camera,List.of(),unresolved,false);
            var marked = new float[96*36];
            glGetTextureImage(pending,0,GL_DEPTH_COMPONENT,GL_FLOAT,marked);
            require(marked[14*96+30] < 1f && marked[14*96+87] == 1f, "instanced bounds preserve adjacent pixels");
            require(glGetError() == GL_NO_ERROR, "section batching GL errors");
            System.out.println("PASS multi-draw terrain masks, instanced unresolved bounds and subrange offsets");
        } finally {
            glDeleteBuffers(buffer);
        }
    }

    private static void verifyTranslucentMaskReuse() {
        verifySectionDraws();
        int buffer = glCreateBuffers(), preview = glCreateTextures(GL_TEXTURE_2D);
        float[] triangles = {
                -8f, -5f, -20f, 8f, -5f, -20f, 8f, 5f, -20f,
                -8f, -5f, -20f, 8f, 5f, -20f, -8f, 5f, -20f
        };
        glNamedBufferStorage(buffer, triangles, GL_DYNAMIC_STORAGE_BIT);
        glTextureStorage2D(preview, 1, GL_DEPTH_COMPONENT32F, 64, 32);
        try (var mask = new GeometryDepthMask()) {
            var camera = new SceneCamera();
            var view = new Matrix4f();
            var projection = new Matrix4f().ortho(-16, 16, -8, 8, 1, 64);
            camera.update(view, projection, 0, 0, 0);
            var glass = List.of(new TerrainScene.DepthGeometry(buffer, 6, 0, 0, 0));
            var expected = new float[64 * 32 * 2];
            var actual = new float[expected.length];

            int physical = mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            glGetTextureImage(physical, 0, GL_RG, GL_FLOAT, expected);
            mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            int reused = mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            glGetTextureImage(reused, 0, GL_RG, GL_FLOAT, actual);
            int center = (16 * 64 + 32) * 2;
            require(reused == physical && mask.reusedTranslucentMasks() == 2 && Arrays.equals(expected, actual),
                    "static physical mask reuses all depth and classification pixels from frame 2 onward");
            require(expected[center] < 1f && expected[center + 1] == 1f, "center starts with stained glass");

            glDepthRange(0, 0.5);
            try {
                mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
                glGetTextureImage(physical, 0, GL_RG, GL_FLOAT, actual);
                require(mask.reusedTranslucentMasks() == 2 && Math.abs(actual[center] * 2f - expected[center]) < 1e-6f,
                        "changed depth range redraws the physical mask");
            } finally {
                glDepthRange(0, 1);
            }
            mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            for (int i = 2; i < triangles.length; i += 3) triangles[i] = -12f;
            glNamedBufferSubData(buffer, 0, triangles);
            glass = List.of(new TerrainScene.DepthGeometry(buffer, 6, 0, 0, 0));
            mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            glGetTextureImage(physical, 0, GL_RG, GL_FLOAT, actual);
            require(mask.reusedTranslucentMasks() == 2 && actual[center] < expected[center],
                    "replacement geometry with the same buffer name redraws the mask");
            float movedMeshDepth = actual[center];

            camera.update(view, projection, 0, 0, 2);
            mask.renderPhysicalTranslucency(64, 32, camera, List.of(), glass, List.of(), 0, false);
            glGetTextureImage(physical, 0, GL_RG, GL_FLOAT, actual);
            require(mask.reusedTranslucentMasks() == 2 && actual[center] > movedMeshDepth,
                    "camera translation redraws even when its projection matrix is unchanged");

            try (var stack = stackPush()) {
                var rg = stack.mallocFloat(2);
                int firstClear = mask.renderPhysicalTranslucency(64, 32, camera, List.of(), List.of(), glass, preview, false);
                require(glGetTextureLevelParameteri(firstClear, 0, GL_TEXTURE_INTERNAL_FORMAT) == GL_RG32F,
                        "clear glass uses the 64-bit RG32F surface mask");
                glGetTextureSubImage(firstClear, 0, 32, 16, 0, 1, 1, 1, GL_RG, GL_FLOAT, rg);
                require(rg.get(0) < 1f && rg.get(1) == 2f && mask.reusedTranslucentMasks() == 2,
                        "clear glass writes depth and surface class 2.0");
                int reusedClear = mask.renderPhysicalTranslucency(64, 32, camera, List.of(), List.of(), glass, preview, false);
                require(reusedClear == firstClear && mask.reusedTranslucentMasks() == 3,
                        "stationary clear glass reuses the RG32F mask while TerrainComposite reads live preview depth");
                int noClear = mask.renderPhysicalTranslucency(64, 32, camera, List.of(), List.of(), glass, 0, false);
                require(noClear == 0 && mask.reusedTranslucentMasks() == 3,
                        "disabling preview depth skips clear glass instead of returning the cached clear-glass mask");
            }
            int water = mask.renderWater(64, 32, camera, glass, true);
            for (int i = 0; i < 2; i++) require(mask.renderWater(64, 32, camera, glass, true) == water,
                    "stationary water reuses the depth-only texture");
            require(mask.reusedTranslucentMasks() == 5, "water-only mask also reuses immediately on stationary frames");
            int resized = mask.renderWater(32, 16, camera, glass, true);
            require(glGetTextureLevelParameteri(resized, 0, GL_TEXTURE_WIDTH) == 32
                    && mask.reusedTranslucentMasks() == 5, "viewport resize invalidates the cache");
            int fallback = mask.renderTranslucentFallback(32, 16, camera, glass, List.of(), true);
            require(fallback != 0 && mask.reusedTranslucentMasks() == 5, "backface modes cannot share a water texture");
            require(mask.renderTranslucentFallback(32, 16, camera, glass, List.of(), true) == fallback
                    && mask.reusedTranslucentMasks() == 6, "stationary fallback masks reuse identical geometry");
            mask.renderTranslucentFallback(32, 16, camera, glass,
                    List.of(new TerrainSection.Build(0, 0, -16, new Object(), 1)), true);
            require(mask.reusedTranslucentMasks() == 6, "pending sections invalidate fallback depth");
            require(glGetError() == GL_NO_ERROR, "translucent mask cache OpenGL state");
        } finally {
            glDeleteTextures(preview);
            glDeleteBuffers(buffer);
        }
        System.out.println("PASS translucent mask reuse (including RG32F clear glass), geometry and camera invalidation");
    }

    private static void verifyDistantWaterMaskReuse() {
        int buffer = glCreateBuffers();
        // Horizontal water quad at y=63.87 covering negative world coordinates (-256..-64, -320..-128).
        float[] triangles = {
                0f, 63.87f, 0f, 192f, 63.87f, 0f, 192f, 63.87f, 192f,
                0f, 63.87f, 0f, 192f, 63.87f, 192f, 0f, 63.87f, 192f
        };
        glNamedBufferStorage(buffer, triangles, 0);
        try (var mask = new GeometryDepthMask()) {
            var projection = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 256f);
            var view = new Matrix4f().lookAt(0f, 0f, 0f, -160f, -116f, -224f, 0f, 1f, 0f);
            var camera = new SceneCamera();
            camera.update(view, projection, 0.0, 180.0, 0.0);
            camera.parameters().farPlane = 2048f;
            var tileA = new TerrainScene.DepthGeometry(buffer, 6, -256, 0, -320);
            var listA = List.of(tileA);

            int first = mask.renderDistantWater(64, 36, camera, listA);
            require(first != 0 && mask.distantWaterDraws() == 1 && mask.reusedDistantWaterMasks() == 0,
                    "first distant water mask renders and caches immediately");
            var expected = new float[64 * 36];
            glGetTextureImage(first, 0, GL_DEPTH_COMPONENT, GL_FLOAT, expected);
            boolean hitWater = false;
            for (float d : expected) if (d > 0f && d < 1f) { hitWater = true; break; }
            require(hitWater, "negative-coordinate distant water tile rasterizes into depth mask");

            // Frame 2: identical camera, farPlane, and object identity -> reuse hit without redrawing.
            int reused = mask.renderDistantWater(64, 36, camera, listA);
            require(reused == first && mask.distantWaterDraws() == 1 && mask.reusedDistantWaterMasks() == 1,
                    "static distant water mask reuses cached depth texture");

            // Invalidation 1: farPlane change with identical rasterProjection must redraw.
            camera.parameters().farPlane = 4096f;
            int afterFar = mask.renderDistantWater(64, 36, camera, listA);
            require(afterFar != 0 && mask.distantWaterDraws() == 2 && mask.reusedDistantWaterMasks() == 1,
                    "farPlane change invalidates distant water mask cache");
            var farDepths = new float[64 * 36];
            glGetTextureImage(afterFar, 0, GL_DEPTH_COMPONENT, GL_FLOAT, farDepths);
            require(!Arrays.equals(expected, farDepths), "farPlane change produces distinct depth encoding");

            // Invalidation 2: camera translation invalidates cache.
            camera.update(view, projection, 1.0, 180.0, 0.0);
            camera.parameters().farPlane = 4096f;
            mask.renderDistantWater(64, 36, camera, listA);
            require(mask.distantWaterDraws() == 3, "camera move invalidates distant water mask cache");

            // Invalidation 3: replaced DepthGeometry object with SAME GL buffer ID and list size must invalidate.
            var tileB = new TerrainScene.DepthGeometry(buffer, 6, -256, 0, -320);
            mask.renderDistantWater(64, 36, camera, List.of(tileB));
            require(mask.distantWaterDraws() == 4, "replaced DepthGeometry identity invalidates cache");

            // Invalidation 4: target resize invalidates cache.
            mask.renderDistantWater(60, 36, camera, List.of(tileB));
            require(mask.distantWaterDraws() == 5, "target resize invalidates cache");

            // Invalidation 5: non-standard depth range invalidates cache.
            glDepthRange(0.1, 0.9);
            try {
                mask.renderDistantWater(60, 36, camera, List.of(tileB));
                require(mask.distantWaterDraws() == 6, "non-standard GL depth range invalidates cache");
            } finally {
                glDepthRange(0.0, 1.0);
            }

            // Invalidation 6: explicit invalidateCache() (world reset / reload) forces redraw.
            mask.renderDistantWater(60, 36, camera, List.of(tileB)); // fresh standard-state cache entry (draw 7)
            mask.renderDistantWater(60, 36, camera, List.of(tileB)); // reuse hit (reuse 2)
            require(mask.distantWaterDraws() == 7 && mask.reusedDistantWaterMasks() == 2,
                    "standard state restores distant water mask reuse");
            mask.invalidateCache();
            mask.renderDistantWater(60, 36, camera, List.of(tileB));
            require(mask.distantWaterDraws() == 8, "explicit world/reload cache invalidation forces redraw");
            require(glGetError() == GL_NO_ERROR, "distant water mask reuse OpenGL errors");
        } finally {
            glDeleteBuffers(buffer);
        }
        System.out.println("PASS distant water mask reuse, farPlane/camera/identity/resize/state/reload invalidation");
    }

    private static void verifyBatchedShapeDepth() {
        int buffer = glCreateBuffers();
        glNamedBufferStorage(buffer, new float[] {
                -0.20f, -1f, 0f, 0.20f, -1f, 0f, 0f, 1f, 0f,
                -1f, -1f, 0f, -0.5f, -1f, 0f, -0.75f, 1f, 0f
        }, 0);
        var commands = new GeometryDepthMask.ShapeBatch();
        var mesh = new Object();
        var matrix = new Matrix4f();
        for (int i = 0; i < 65; i++) {
            float x = (i % 11 - 5) * 0.16f;
            commands.add(mesh, buffer, 3, matrix.translation(x, 0, 0.7f - i * 0.014f));
        }
        // Same VBO, different range. This draw must keep its own transform and vertex count.
        commands.add(mesh, buffer, 6, matrix.translation(0, 0, -0.62f));
        for (int i = 0; i < 4; i++) {
            commands.add(mesh, buffer, 3, matrix.translation(0.80f, 0, -0.32f - i * 0.08f));
        }
        try (var reference = new GeometryDepthMask(false); var batched = new GeometryDepthMask(true)) {
            int plainDepth = reference.renderShapes(WIDTH, 1, null, List.of(), false, commands);
            int batchedDepth = batched.renderShapes(WIDTH, 1, null, List.of(), false, commands);
            var plain = new float[WIDTH];
            var result = new float[WIDTH];
            glGetTextureImage(plainDepth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, plain);
            glGetTextureImage(batchedDepth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, result);
            require(Arrays.equals(plain, result), "batched shape depth equals individual draws");
            require(plain[WIDTH / 2] < 0.3f && plain[2] < 0.2f, "fixture covers separate depths and the six-vertex draw");
            require(reference.savedShapeDraws() == 0 && batched.savedShapeDraws() == 66,
                    "70 interleaved shapes are grouped and drawn in four calls (32 + 32 + 5 + 1)");
            require(glGetError() == GL_NO_ERROR, "batched shape mask OpenGL errors");

            // Also verify heavily interleaved multi-part models ([A, B, C] x 10 = 30 draws -> 3 instanced calls).
            int bufferB = glCreateBuffers();
            int bufferC = glCreateBuffers();
            try {
                glNamedBufferStorage(bufferB, new float[] {
                        -0.18f, -1f, 0f, 0.18f, -1f, 0f, 0f, 1f, 0f
                }, 0);
                glNamedBufferStorage(bufferC, new float[] {
                        -0.15f, -1f, 0f, 0.15f, -1f, 0f, 0f, 1f, 0f
                }, 0);
                var interleaved = new GeometryDepthMask.ShapeBatch();
                for (int i = 0; i < 10; i++) {
                    float x = (i - 4.5f) * 0.18f;
                    interleaved.add(mesh, bufferC, 3, matrix.translation(x, 0, 0.6f - i * 0.05f));
                    interleaved.add(mesh, buffer, 3, matrix.translation(x + 0.02f, 0, 0.55f - i * 0.05f));
                    interleaved.add(mesh, bufferB, 3, matrix.translation(x - 0.02f, 0, 0.50f - i * 0.05f));
                }
                long beforeSaved = batched.savedShapeDraws();
                int plainInterleaved = reference.renderShapes(WIDTH, 1, null, List.of(), false, interleaved);
                int groupedInterleaved = batched.renderShapes(WIDTH, 1, null, List.of(), false, interleaved);
                glGetTextureImage(plainInterleaved, 0, GL_DEPTH_COMPONENT, GL_FLOAT, plain);
                glGetTextureImage(groupedInterleaved, 0, GL_DEPTH_COMPONENT, GL_FLOAT, result);
                require(Arrays.equals(plain, result), "grouped multi-buffer shape depth equals individual draws");
                require(batched.savedShapeDraws() - beforeSaved == 27,
                        "30 interleaved 3-part shapes collapse into 3 instanced calls (saving 27 draws)");
            } finally {
                glDeleteBuffers(bufferB);
                glDeleteBuffers(bufferC);
            }
        } finally {
            glDeleteBuffers(buffer);
        }
        System.out.println("Batched shape masks: exact depth match with grouped instancing (4/70 and 3/30 draw calls)");
    }

    private static void verifyTerrainColorOwnership() {
        int fbo = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F);
        int rayWidth = 11;
        int lowResolutionDepth = texture(GL_R32F, rayWidth);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            int[] host = new int[WIDTH];
            int[] rtx = new int[WIDTH];
            float[] rasterDepth = new float[WIDTH];
            float[] tracedDepth = new float[WIDTH];
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            Arrays.fill(rasterDepth, OPAQUE);
            Arrays.fill(tracedDepth, 0.907f); // Valid correspondence with a fractional legacy confidence.
            colors(hostColor, host);
            colors(rtxColor, rtx);
            depths(hostDepth, rasterDepth);
            depths(rtxDepth, tracedDepth);
            var target = TerrainComposite.currentTarget(fbo, WIDTH, 1);
            require(target != null, "terrain ownership framebuffer");

            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, false, null, false), "legacy compatibility draw");
            int legacyColor = readColor(0);
            require(legacyColor != HOST_BACKGROUND && legacyColor != RTX, "fixture exercises legacy color mixing");

            colors(hostColor, host);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "uncovered terrain draw");
            require(readColor(0) == HOST_BACKGROUND, "compatible depth alone keeps host color without terrain coverage");

            composite.captureTerrainPreview(target);
            host[1] = HOST_OVERLAY;
            host[2] = HOST_OVERLAY;
            rasterDepth[2] = GLASS;
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "covered terrain draw");
            require(readColor(0) == RTX, "covered terrain uses only RTX color with fractional confidence");
            require(readColor(1) == HOST_OVERLAY, "same-depth host overlays stay visible");
            require(readColor(2) == HOST_OVERLAY, "host depth changes stay visible");

            colors(hostColor, host);
            Arrays.fill(tracedDepth, 1f);
            depths(rtxDepth, tracedDepth);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "covered terrain with missing RTX depth");
            require(readColor(0) == HOST_BACKGROUND, "missing RTX depth preserves the host frame");
            Arrays.fill(host, HOST_BACKGROUND);
            for (int x = 0; x < WIDTH; x++) rasterDepth[x] = 0.993f + x * 0.00035f;
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            composite.captureTerrainPreview(target);
            float[] grazingDepth = new float[rayWidth];
            Arrays.fill(grazingDepth, 1f);
            grazingDepth[5] = rasterDepth[10] + 0.00024f;
            depths(lowResolutionDepth, grazingDepth);
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "covered grazing plane draw");
            require(readColor(10) == RTX, "same-plane jitter at half resolution keeps RTX color");

            colors(hostColor, host);
            grazingDepth[5] = rasterDepth[10] - 0.001f;
            depths(lowResolutionDepth, grazingDepth);
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "foreign grazing depth draw");
            require(readColor(10) == HOST_BACKGROUND, "depth outside the projected plane footprint keeps host color");

            // An unproven terrain draw still needs depth correspondence, even at reduced resolution.
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rasterDepth, 0.40f);
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            composite.captureTerrainPreview(target);
            Arrays.fill(grazingDepth, 0.99f); // Unrelated distant RTX background behind missing chunk.
            depths(lowResolutionDepth, grazingDepth);
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "unproven foreground chunk draw");
            require(readColor(0) == HOST_BACKGROUND && readColor(10) == HOST_BACKGROUND,
                    "missing foreground chunk must stay empty instead of borrowing distant RTX background");

            // Covered depth-only terrain trusts RTX color where an entire ray footprint
            // disagrees with host depth, including nearly edge-on cutout surfaces.
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rasterDepth, OPAQUE);
            rasterDepth[12] = 0.99f; // 1px cutout hole showing background wall flanked by OPAQUE leaf pixels.
            // Host cutout missed RTX terrain at 16-17. Both renderers miss at 18.
            rasterDepth[16] = rasterDepth[17] = rasterDepth[18] = 1f;
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            composite.captureTerrainPreview(target, true);
            host[1] = HOST_OVERLAY;
            host[2] = HOST_OVERLAY;
            host[17] = HOST_OVERLAY;
            rasterDepth[2] = GLASS;
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            Arrays.fill(grazingDepth, 0.99f);
            grazingDepth[9] = 1f;
            grazingDepth[10] = 1f;
            grazingDepth[3] = 0.25f;
            grazingDepth[4] = 0.25f;
            grazingDepth[5] = 0.25f;
            depths(lowResolutionDepth, grazingDepth);
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false, TerrainComposite.WorldOutput.CHECK_ALPHA),
                    "depth-only reduced-resolution cutout draw with marked RTX output");
            require(readColor(0) == RTX, "covered edge with no matching nearby ray uses reconstructed RTX color");
            require(readColor(20) == RTX, "covered edge with a sky ray uses reconstructed RTX color");
            require(readColor(8) == RTX, "covered edge with a nearer ray uses reconstructed RTX color");
            require(readColor(16) == RTX, "RTX covers a cutout gap where the host wrote no depth");
            require(readColor(17) == HOST_OVERLAY, "a color-only host overlay on an RTX hit over sky stays visible");
            require(readColor(18) == HOST_BACKGROUND, "the host still draws the sky where both renderers miss");
            try (var stack = stackPush()) {
                var depth = stack.mallocFloat(1);
                glReadPixels(16, 0, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
                require(depth.get(0) == 1f, "RTX cutout color over sky leaves host depth available to later draws");
            }
            require(readColor(1) == HOST_OVERLAY, "depth-only terrain still preserves same-depth host overlays");
            require(readColor(2) == HOST_OVERLAY, "depth-only terrain still preserves foreground host entities");

            colors(hostColor, host);
            glClearTexImage(rtxColor, 0, GL_RGBA, GL_FLOAT,
                    new float[] {0x17 / 255f, 0xdc / 255f, 0x64 / 255f, 0f});
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false, TerrainComposite.WorldOutput.CHECK_ALPHA),
                    "depth-only reduced-resolution draw with unwritten RTX output");
            require(readColor(16) == HOST_BACKGROUND && readColor(17) == HOST_OVERLAY,
                    "unwritten RTX output cannot fill the sky or overwrite host overlays");
            colors(rtxColor, rtx);

            colors(hostColor, host);
            Arrays.fill(tracedDepth, 1f);
            tracedDepth[16] = tracedDepth[17] = 0.99f;
            depths(rtxDepth, tracedDepth);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "depth-only native-resolution cutout draw");
            require(readColor(0) == RTX && readColor(1) == HOST_OVERLAY && readColor(2) == HOST_OVERLAY,
                    "native-resolution terrain uses RTX color and preserves host overlays");
            require(readColor(16) == RTX && readColor(17) == HOST_OVERLAY && readColor(18) == HOST_BACKGROUND,
                    "native-resolution cutout gap uses RTX color while preserving the overlay and sky");

            composite.markNightSky(target);
            colors(hostColor, host);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "night cutout draw");
            require(readColor(0) == HOST_BACKGROUND && readColor(16) == RTX && readColor(17) == HOST_OVERLAY,
                    "night sky replaces dome misses only, preserving traced hits and overlays");
            colors(hostColor, host);
            Arrays.fill(tracedDepth, 0f);
            depths(rtxDepth, tracedDepth);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "depth-only unwritten RTX warmup draw");
            require(readColor(0) == HOST_BACKGROUND && readColor(16) == HOST_BACKGROUND,
                    "unwritten RTX depth still skips both covered host surfaces and cutout gaps");
            composite.discardTerrainPreview();
            composite.setProjection(70f, 1f);
            Arrays.fill(host, HOST_BACKGROUND);
            Arrays.fill(rasterDepth, 0.9998f);
            rasterDepth[9] = 0.9f;
            rasterDepth[10] = (256f - 0.05f * 256f / 96f) / (256f - 0.05f);
            colors(hostColor, host);
            depths(hostDepth, rasterDepth);
            depths(rtxDepth, rasterDepth);
            composite.markDistantTerrain(target);
            composite.distantFade(64f, 128f);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "DH transition");
            require(readColor(9) == RTX && readColor(11) == HOST_BACKGROUND
                    && Math.abs((readColor(10) >> 16) - 134) <= 2, "near RTX, midpoint blend and distant DH");
            require(Math.abs(readDepth(10) - rasterDepth[10]) < 1e-6f, "DH fade preserves opaque depth");
            colors(hostColor, host);
            Arrays.fill(grazingDepth, 0.9998f);
            depths(lowResolutionDepth, grazingDepth);
            require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "DH reduced-resolution transition");
            require(readColor(9) == RTX && readColor(11) == HOST_BACKGROUND
                    && Math.abs((readColor(10) >> 16) - 134) <= 2, "DH follows output depth at reduced resolution");
            composite.distantDepth(rtxDepth, -(256f + 0.05f) / (256f - 0.05f), -25.6f / (256f - 0.05f), false);
            composite.distantRtx(100f, 0f, 0f, -1L, -1L);
            colors(hostColor, host);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false) && readColor(10) == RTX && readColor(11) == RTX,
                    "DH mesh submission keeps near RTX at the transition");
            composite.discardTerrainPreview();
            Arrays.fill(rasterDepth, 1f);
            depths(hostDepth, rasterDepth);
            colors(hostColor, host);
            composite.markDistantTerrain(target);
            composite.distantDepth(rtxDepth, -(256f + 0.05f) / (256f - 0.05f), -25.6f / (256f - 0.05f), false);
            composite.distantRtx(100f, 0f, 0f, -1L, -1L);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            host[12] = HOST_OVERLAY;
            colors(hostColor, host);
            composite.distantDepth(rtxDepth, -1.0f, -0.01f, false);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false) && readColor(11) == HOST_BACKGROUND,
                    "DH surface in front rejects an unrelated far ray");
            composite.distantDepth(rtxDepth, -(256f + 0.05f) / (256f - 0.05f), -25.6f / (256f - 0.05f), false);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false) && readColor(11) == RTX && readColor(12) == HOST_OVERLAY
                    && readDepth(11) == 1f, "DH far hits keep host overlays and depth");
            // Forge17 preview8 uses a reversed projection even with default GL clip control.
            float viewZ = 0.05f * 256f / (256f - 0.9998f * (256f - 0.05f));
            for (boolean zeroToOne : new boolean[] {false, true}) {
                float ndc = 7.539045f / viewZ - 0.0052059665f;
                Arrays.fill(grazingDepth, zeroToOne ? ndc : ndc * 0.5f + 0.5f);
                depths(lowResolutionDepth, grazingDepth);
                colors(hostColor, host);
                composite.distantDepth(lowResolutionDepth, 0.0052059665f, 7.539045f, zeroToOne);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false) && readColor(11) == RTX,
                        "DH reverse depth matches for clip control zeroToOne=" + zeroToOne);
            }
            int lodColor = texture(GL_RGBA8);
            try {
                int[] lod = new int[WIDTH];
                Arrays.fill(lod, HOST_BLEND);
                colors(lodColor, lod);
                composite.distantColor(lodColor);
                composite.distantLayers(CameraInfoParameterizedEXT.builder()
                        .forward(0, 0, 1).right(1, 0, 0).up(0, 1, 0).build(), 112f, 0f, 1f, 0f, 1f);
                colors(hostColor, host);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "independent DH color");
                require(readColor(11) == RTX
                        && readColor(12) == HOST_OVERLAY && readDepth(11) == 1f,
                        "traced DH land uses full RTX lighting while preserving overlays and depth");
                composite.distantLayers(CameraInfoParameterizedEXT.builder()
                        .forward(0, 0, 1).right(1, 0, 0).up(0, 1, 0).build(), 48f, 0f, 1f, 0f, 1f);
                colors(hostColor, host);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false) && readColor(11) == RTX
                        && readColor(12) == HOST_OVERLAY, "traced far DH land retains full RTX color");
                Arrays.fill(grazingDepth, 7.539045f / 85f - 0.0052059665f);
                depths(lowResolutionDepth, grazingDepth);
                colors(hostColor, host);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false) && readColor(11) == HOST_BLEND
                        && readColor(12) == HOST_OVERLAY && readDepth(11) == 1f,
                        "closer DH surface supplies its own color when the traced mesh is incomplete");
                composite.reconstruction(true);
                for (boolean complete : new boolean[] {false, true, false}) {
                    composite.distantRtx(70f, 0f, 0f, -1L, -1L, complete);
                    colors(hostColor, host);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                            0, 0, null, false, true, null, false)
                            && readColor(11) == (complete ? RTX : HOST_BLEND)
                            && readColor(12) == HOST_OVERLAY && readDepth(11) == 1f,
                            "a mismatched ray needs current, complete DH submission outside the clipped rim");
                }
                composite.distantRtx(100f, 0f, 0f, -1L, -1L, true);
                colors(hostColor, host);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false) && readColor(11) == HOST_BLEND,
                        "full submission does not cover clipped inner terrain");
                composite.distantRtx(100f, 0f, 0f, -1L, -1L);
                composite.reconstruction(false);
                int fullLod = texture(GL_R32F);
                try {
                    float[] samples = new float[WIDTH];
                    composite.distantDepth(fullLod, 0.0052059665f, 7.539045f, true);
                    Arrays.fill(grazingDepth, 0.9998f);
                    depths(lowResolutionDepth, grazingDepth);
                    for (int depth : new int[]{rtxDepth, lowResolutionDepth}) {
                        for (int neighbor : new int[]{10, 12}) {
                            Arrays.fill(samples, 7.539045f / 85f - 0.0052059665f);
                            samples[neighbor] = 7.539045f / viewZ - 0.0052059665f;
                            depths(fullLod, samples);
                            colors(hostColor, host);
                            require(composite.drawTerrain(target, rtxColor, depth, 0.05f, 256f, false,
                                    0, 0, null, false, true, null, false) && readColor(11) == HOST_BLEND
                                    && readColor(12) == HOST_OVERLAY && readDepth(11) == 1f,
                                    "one adjacent far hit cannot overwrite a foreground DH silhouette");
                        }
                    }
                    // The jittered hit can also agree with the foreground. A reduced
                    // ray must use the same layer in both phases of the jitter.
                    Arrays.fill(samples, 7.539045f / viewZ - 0.0052059665f);
                    samples[10] = 1f;
                    depths(fullLod, samples);
                    for (int depth : new int[]{lowResolutionDepth, rtxDepth}) {
                        colors(hostColor, host);
                        require(composite.drawTerrain(target, rtxColor, depth, 0.05f, 256f, false,
                                0, 0, null, false, true, null, false)
                                && readColor(11) == (depth == rtxDepth ? RTX : HOST_BLEND)
                                && readColor(12) == HOST_OVERLAY && readDepth(11) == 1f,
                                "reduced DH silhouette is stable while native land keeps RTX lighting");
                    }
                    composite.reconstruction(true);
                    for (float hit : new float[]{0.9998f, 1f}) {
                        grazingDepth[6] = hit;
                        depths(lowResolutionDepth, grazingDepth);
                        colors(hostColor, host);
                        require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                                0, 0, null, false, true, null, false) && readColor(11) == RTX,
                                "DH retains reconstructed color with neighboring support");
                    }
                    composite.reconstruction(false);
                    grazingDepth[6] = 0.9998f;
                    depths(lowResolutionDepth, grazingDepth);
                    samples[11] = 1f;
                    depths(fullLod, samples);
                    colors(hostColor, host);
                    require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                            0, 0, null, false, true, null, false) && readColor(11) == HOST_BACKGROUND
                            && readDepth(11) == 1f, "sky beside DH foliage rejects a jittered far hit");
                    // Ray 6 of 11 falls 10/11 of a DH pixel to the right of pixel 11 of 21.
                    for (int i = 0; i < WIDTH; i++)
                        samples[i] = 7.539045f / (viewZ - 3f + (i - 11) * 3.3f) - 0.0052059665f;
                    depths(fullLod, samples);
                    colors(hostColor, host);
                    require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                            0, 0, null, false, true, null, false) && readColor(11) == RTX,
                            "reduced ray still owns continuous sloped DH land");
                    int wetMask = texture(GL_R32F);
                    try {
                        Arrays.fill(samples, 7.539045f / 85f - 0.0052059665f);
                        samples[9] = 7.539045f / 45f - 0.0052059665f;
                        depths(fullLod, samples);
                        Arrays.fill(samples, (256f - 256f / 85f) / 255f);
                        samples[10] = 1f;
                        depths(wetMask, samples);
                        composite.distantWater(wetMask, CameraInfoParameterizedEXT.builder().forward(0,-0.6f,0.8f)
                                .right(1,0,0).up(0,0.8f,0.6f).build(), 0f, 1f);
                        colors(hostColor, host);
                        require(composite.drawTerrain(target, rtxColor, lowResolutionDepth, 0.05f, 256f, false,
                                0, 0, null, false, true, null, false) && readColor(11) == RTX
                                && readColor(10) != RTX && readColor(9) != RTX && readColor(12) == HOST_OVERLAY,
                                "DH hybrid transmission is confined to water and respects bank and overlay");
                    } finally {
                        glDeleteTextures(wetMask);
                    }
                } finally {
                    glDeleteTextures(fullLod);
                }
            } finally {
                glDeleteTextures(lodColor);
            }
            Arrays.fill(rasterDepth, 0.9998f);
            depths(hostDepth, rasterDepth);
            composite.discardTerrainPreview();
            colors(hostColor, host);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false) && readColor(11) == RTX, "DH fade expires next frame");
            require(glGetError() == GL_NO_ERROR, "terrain ownership OpenGL error");
            System.out.println("Verified terrain ownership: direct RTX color on covered cutouts, host overlays, sky and unwritten frames");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[] {hostColor, hostDepth, rtxColor, rtxDepth, lowResolutionDepth});
        }
    }

    private static void verifyReconstructedEdge() {
        int framebuffer = glCreateFramebuffers();
        int host = glCreateTextures(GL_TEXTURE_2D), depth = glCreateTextures(GL_TEXTURE_2D);
        int color = glCreateTextures(GL_TEXTURE_2D), rays = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(host, 1, GL_RGBA8, 9, 9);
        glTextureStorage2D(depth, 1, GL_DEPTH_COMPONENT32F, 9, 9);
        glTextureStorage2D(color, 1, GL_RGBA8, 9, 9);
        glTextureStorage2D(rays, 1, GL_R32F, 5, 5);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, host, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, depth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, 9, 9);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>()); var stack = stackPush()) {
            var target = TerrainComposite.currentTarget(framebuffer, 9, 9);
            require(target != null, "reconstruction framebuffer");
            composite.setProjection(90f, 1f);
            composite.reconstruction(true);
            glClearTexImage(color, 0, GL_RGBA, GL_UNSIGNED_BYTE, stack.bytes((byte)23, (byte)220, (byte)100, (byte)255));
            for (int shape : new int[]{0, depth}) for (float hit : new float[]{OPAQUE, 1f}) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
                glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(1f));
                glClearTexSubImage(depth, 0, 0, 0, 0, 5, 9, 1, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
                glClearTexImage(rays, 0, GL_RED, GL_FLOAT, stack.floats(hit));
                composite.captureTerrainPreview(target, true);
                require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                        shape, 0, null, false, true, null, false), "reconstructed terrain composite");
                require(readColor(4, 4) == RTX, "raster edge retains reconstructed foreground at " + hit);
                require(readColor(5, 4) == 0xffffff, "raster edge retains sky at " + hit);
            }
            glTextureParameteri(rays, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTextureParameteri(rays, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            // A reconstructed spike on either side of loaded terrain must not form a white outline.
            composite.setNativeRtxSky(true);
            for (int edge : new int[]{4, 5}) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(0.2f,0.3f,0.4f,1f));
                glClearTexImage(rays, 0, GL_RED, GL_FLOAT, stack.floats(OPAQUE));
                glClearTexImage(color, 0, GL_RGBA, GL_FLOAT, stack.floats(0.3f,0.4f,0.5f,1f));
                glClearTexSubImage(color, 0, 5, 0, 0, 4, 9, 1, GL_RGBA, GL_FLOAT, stack.floats(0.52f,0.63f,0.71f,1f));
                glClearTexSubImage(color, 0, edge, 0, 0, 1, 9, 1, GL_RGBA, GL_FLOAT, stack.floats(0.81f,0.88f,0.91f,1f));
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
                require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "native sky edge composite");
                require(readColor(edge,4) == readColor(7,4), "remove both sides of a neutral sky spike");
            }
            composite.setNativeRtxSky(false);
            glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexImage(color, 0, GL_RGBA, GL_FLOAT, stack.floats(0.8f,0.8f,0.8f,1f));
            var coverage = new SectionColorCoverage();
            var camera = new CameraInfoParameterizedEXT();
            camera.position.x = 12f;
            camera.position.y = 8f;
            camera.position.z = 8f;
            camera.forward.z = 1f;
            camera.right.x = camera.up.y = 1f;
            int last = 0;
            for (int i = 0; i < 4; i++) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(0f,0f,0f,1f));
                coverage.reset(12, 8, true);
                coverage.mark(0, 0, 0, true);
                coverage.mark(16, 0, 0, i != 0);
                composite.captureTerrainPreview(target, false);
                composite.setSectionColorCoverage(coverage,camera,0,0);
                require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "streaming terrain");
                int now = readColor(4,4) & 255;
                require(now > last, "the transition must brighten monotonically through the handoff " + i);
                last = now;
            }
            require(last == 204, "settled surface uses full RTX radiance");
            // The raster sees a second leaf instead of sky on the right.
            glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(0.96f));
            glClearTexSubImage(depth, 0, 0, 0, 0, 5, 9, 1, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexImage(color, 0, GL_RGBA, GL_FLOAT, stack.floats(0f, 0f, 0f, 1f));
            glClearTexSubImage(color, 0, 6, 6, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0.3f, 0.5f, 0.7f, 1f));
            glClearTexSubImage(color, 0, 4, 4, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0.15f, 0.25f, 0.35f, 1f));
            glClearTexSubImage(color, 0, 4, 3, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0f, 0f, 1f, 1f));
            for (boolean miss : new boolean[]{false, true}) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
                glClearTexImage(rays, 0, GL_RED, GL_FLOAT, stack.floats(OPAQUE));
                if (miss) glClearTexSubImage(rays, 0, 3, 3, 0, 1, 1, 1, GL_RED, GL_FLOAT, stack.floats(1f));
                composite.captureTerrainPreview(target, true);
                composite.markNightSky(target);
                require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "layered night canopy");
                require((readColor(4, 4) == 0) == miss, "only correct a mixture with a diagonal sky miss " + miss + " rgb=" + Integer.toHexString(readColor(4, 4)));
                require(readColor(4, 5) == 0x0000ff, "retain unrelated saturated blue material");
            }
            // A flat raster depth can still be a layered cutout. Moving the one
            // sky ray must not toggle between a star and the foreground.
            glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexSubImage(color, 0, 3, 4, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0.6f, 0.4f, 0.2f, 1f));
            glClearTexSubImage(color, 0, 5, 4, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0.2f, 0.4f, 0.1f, 1f));
            glClearTexSubImage(color, 0, 2, 4, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
            for (int phase : new int[]{2, 4, 0, -1}) {
                glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
                glClearTexImage(rays, 0, GL_RED, GL_FLOAT, stack.floats(OPAQUE));
                if (phase >= 0) glClearTexSubImage(rays, 0, phase, phase, 0, 1, 1, 1, GL_RED, GL_FLOAT, stack.floats(1f));
                composite.captureTerrainPreview(target, true);
                composite.markNightSky(target);
                require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "night cutout with flat host depth");
                require((readColor(4, 4) == 0) == (phase >= 0), "use only the current frame's sky coverage");
                require(readColor(3, 4) == 0x996633 && (readColor(5, 4) >> 8) == 0x3366
                        && readColor(2, 4) == 0xffffff, "retain torchlit surfaces, leaves and white emitters");
            }
            // Lit cherry/lavender foliage (B >= R > G), moonlit grey stone, and lit cyan surfaces
            // must not be crushed to black shadows when adjacent to dark twigs or deeper unlit layers.
            glClearTexImage(depth, 0, GL_DEPTH_COMPONENT, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexImage(color, 0, GL_RGBA, GL_FLOAT, stack.floats(0f, 0f, 0f, 1f));
            glClearTexSubImage(color, 0, 6, 6, 0, 1, 1, 1, GL_RGBA, GL_FLOAT, stack.floats(0.30f, 0.50f, 0.70f, 1f));
            glClearTexSubImage(color, 0, 4, 4, 0, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE,
                    stack.bytes((byte)121, (byte)110, (byte)126, (byte)255));
            glClearTexSubImage(color, 0, 3, 4, 0, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE,
                    stack.bytes((byte)90, (byte)82, (byte)97, (byte)255));
            glClearTexSubImage(color, 0, 5, 4, 0, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE,
                    stack.bytes((byte)100, (byte)102, (byte)108, (byte)255));
            glClearTexImage(host, 0, GL_RGBA, GL_FLOAT, stack.floats(1f, 1f, 1f, 1f));
            glClearTexImage(rays, 0, GL_RED, GL_FLOAT, stack.floats(OPAQUE));
            glClearTexSubImage(rays, 0, 2, 2, 0, 1, 1, 1, GL_RED, GL_FLOAT, stack.floats(1f));
            composite.captureTerrainPreview(target, true);
            composite.markNightSky(target);
            require(composite.drawTerrain(target, color, rays, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "cherry and grey night canopy");
            require(readColor(4, 4) == 0x796e7e, "retain lit cherry/lavender leaves next to sky and dark twigs: "
                    + Integer.toHexString(readColor(4, 4)));
            require(readColor(3, 4) == 0x5a5261, "retain darker lavender leaves: "
                    + Integer.toHexString(readColor(3, 4)));
            require(readColor(5, 4) == 0x64666c, "retain moonlit neutral-cool grey surface: "
                    + Integer.toHexString(readColor(5, 4)));
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{host, depth, color, rays});
        }
    }

    private static void verifyPartialTerrainColorOwnership() {
        int framebuffer = glCreateFramebuffers();
        int hostColor = texture(GL_RGBA8);
        int hostDepth = texture(GL_DEPTH_COMPONENT32F);
        int rtxColor = texture(GL_RGBA8);
        int rtxDepth = texture(GL_R32F, 11);
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, WIDTH, 1);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(framebuffer, WIDTH, 1);
            require(target != null, "partial ownership framebuffer");
            int[] background = new int[WIDTH];
            Arrays.fill(background, HOST_BACKGROUND);
            int[] rtx = new int[WIDTH];
            Arrays.fill(rtx, RTX);
            float[] raster = new float[WIDTH];
            Arrays.fill(raster, OPAQUE);
            raster[2] = raster[16] = 1f;
            float[] rays = new float[11];
            Arrays.fill(rays, 0.99f);
            rays[0] = 0f;
            rays[3] = 1f;
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.setProjection(90f, 1f);
            var camera = new CameraInfoParameterizedEXT();
            camera.position.y = 8f;
            camera.forward.z = 1f;
            camera.right.x = 1f;
            camera.up.y = 1f;
            var sections = new SectionColorCoverage();
            // A rebased camera is on the boundary of two columns. Only the left column is current.
            sections.reset(1024d, -1024d);
            sections.mark(1008, 0, -1024, true);
            sections.mark(1024, 0, -1024, false);
            composite.captureTerrainPreview(target, false);
            require(composite.setSectionColorCoverage(sections, camera, 0, 0), "initial section buffer upload");
            require(!composite.setSectionColorCoverage(sections, camera, 1024, -1024),
                    "rebasing updates uniforms without resending identical section bits");
            background[4] = HOST_OVERLAY;
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "partial terrain composite");
            require(readColor(0) == HOST_BACKGROUND, "an unwritten ray leaves the host background");
            require(readColor(2) == RTX, "an RTX cutout hit uses the ready section when the host sees sky");
            require(readColor(4) == HOST_OVERLAY, "partial coverage preserves a host overlay");
            require(readColor(6) == RTX, "a sky ray over a ready host section uses the RTX image");
            require(readColor(9) == RTX, "a ready section keeps RTX color next to an unresolved section");
            require(readColor(15) == HOST_BACKGROUND, "a missing foreground section leaves the host background");
            require(readColor(16) == HOST_BACKGROUND, "an RTX-only ray cannot opt in an unverified section");

            // A remote rebuild must not toggle an unchanged cutout between raster and RTX color.
            background[4] = HOST_BACKGROUND;
            colors(hostColor, background);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            require(!composite.hasDepthOnlyTerrainPreview(target), "fallback color remains available to entities");
            background[4] = HOST_OVERLAY;
            colors(hostColor, background);
            require(composite.checkpointLateRaster(target), "animated color-only overlay checkpoint");
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, true, true, null, false, TerrainComposite.WorldOutput.CHECK_ALPHA),
                    "verified terrain with host color retained");
            require(readColor(4) == HOST_OVERLAY && readColor(0) == HOST_BACKGROUND,
                    "animated overlay and unwritten background remain host-owned");
            require(readColor(6) == RTX && readColor(9) == RTX,
                    "ready background must not flash when a remote section becomes ready");

            // A fresh checkpoint must not reuse the previous frame's grid.
            colors(hostColor, background);
            composite.captureTerrainPreview(target, false);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "fresh unverified checkpoint");
            require(readColor(6) == HOST_BACKGROUND && readColor(9) == HOST_BACKGROUND,
                    "unverified terrain has no stale section ownership");

            // Coarse/jittered RTX depth bleeding from a solid silhouette onto host sky must keep host sky.
            Arrays.fill(background, HOST_BACKGROUND);
            Arrays.fill(raster, 1f);
            raster[4] = OPAQUE; // Pixel 4 is solid, pixel 5 is sky inside the same 2x1 coarse ray texel (ray 2).
            raster[11] = OPAQUE; // Pixel 11 is solid (ray 5), pixel 12 is sky (ray 6) with jittered hit onto OPAQUE, ray 7 is open sky.
            Arrays.fill(rays, 1f);
            rays[2] = OPAQUE;
            rays[5] = OPAQUE;
            rays[6] = OPAQUE;
            colors(hostColor, background);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.captureTerrainPreview(target, true);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "sky silhouette bleed guard");
            require(readColor(4) == RTX && readColor(11) == RTX, "solid silhouette pixels keep RTX color");
            require(readColor(5) == HOST_BACKGROUND, "coarse ray texel shared with solid edge must not overwrite host sky");
            require(readColor(12) == HOST_BACKGROUND, "jittered ray hitting adjacent solid edge next to open sky must keep host sky");

            Arrays.fill(raster, OPAQUE);
            raster[5] = 1f;
            Arrays.fill(rays, OPAQUE);
            colors(hostColor, background);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.captureTerrainPreview(target, true);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "interior cutout draw");
            require(readColor(5) == RTX, "shared depth texel must not suppress an interior cutout without open sky");

            // A valid foreground depth can still carry the reconstructed dome at a cutout.
            Arrays.fill(raster, 1f);
            Arrays.fill(rays, 1f);
            raster[2] = raster[3] = raster[4] = raster[5] = OPAQUE;
            rays[1] = rays[2] = OPAQUE;
            Arrays.fill(rtx, 0x30506e);
            rtx[2] = rtx[3] = 0x030a02;
            rtx[4] = 0x223649;
            rtx[5] = 0x0066ff;
            rays[7] = OPAQUE;
            rtx[13] = 0x223649;
            rtx[14] = 0x0066ff;
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.captureTerrainPreview(target, true);
            composite.markNightSky(target);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "night reconstructed cutout");
            require(readColor(4) == rtx[2] && readColor(5) == rtx[5] && readColor(7) == HOST_BACKGROUND,
                    "dome mixture resolves to foreground without recoloring blue material or sky");
            require(readColor(13) == HOST_BACKGROUND && readColor(14) == rtx[14],
                    "a dome-colored ray over host sky keeps the stars but a blue RTX-only hit survives");
            Arrays.fill(rtx, 0xffffff);
            rtx[2] = rtx[3] = 0x080808;
            rtx[4] = 0x888888;
            colors(hostColor, background);
            colors(rtxColor, rtx);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "white dome on a dark frame");
            require(readColor(4) == rtx[2], "neutral dome contamination on a frame is removed");
            rays[1] = 0.99f;
            depths(rtxDepth, rays);
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "different depth behind frame");
            require(readColor(4) == rtx[4], "a distant dark object cannot recolor a foreground frame");
            composite.discardTerrainPreview();
            Arrays.fill(rtx, RTX);
            Arrays.fill(raster, 1f);
            raster[2] = raster[3] = raster[4] = OPAQUE;
            Arrays.fill(rays, 1f);
            rays[1] = OPAQUE;
            rtx[4] = SHORE; // The upscaled horizon color on the solid side of the silhouette.
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.captureTerrainPreview(target, true);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "inner silhouette draw");
            require(readColor(4) == RTX, "inner silhouette uses a neighboring ray on the same foreground");
            colors(hostColor, background);
            rays[1] = 1f;
            depths(rtxDepth, rays);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "inner silhouette without a foreground ray");
            require(readColor(4) == HOST_BACKGROUND, "inner silhouette must not use dome color without a matching ray");

            // A DLSS pixel can alternate between a sky miss and a hit on a steep ceiling.
            // Screen-space depth is affine, even when adjacent view depths differ by metres.
            Arrays.fill(raster, 1f);
            for (int x = 0; x <= 4; x++) raster[x] = 0.99970f - (4 - x) * 0.00003f;
            Arrays.fill(rays, 1f);
            rays[1] = raster[2];
            Arrays.fill(rtx, RTX_SHADOW);
            rtx[4] = 0x7d7e7f;
            background[4] = 0x7d7e7f;
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            colors(hostColor, background);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            for (float edge : new float[]{1f, raster[4]}) {
                rays[2] = edge;
                depths(rtxDepth, rays);
                colors(hostColor, background);
                require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                        0, 0, null, false, true, null, false), "distant ceiling edge");
                require(readColor(4) == RTX_SHADOW && readColor(5) == HOST_BACKGROUND,
                        "a jittered ceiling edge stays shaded without extending into sky");
            }
            rays[1] = OPAQUE;
            rays[2] = 1f;
            depths(rtxDepth, rays);
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "unrelated foreground at ceiling edge");
            require(readColor(4) == background[4], "a nearer machine cannot supply the ceiling color");

            rays[1] = raster[2];
            rays[2] = raster[4];
            depths(rtxDepth, rays);
            background[2] = HOST_OVERLAY;
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "animated skyline neighbor");
            require(readColor(2) == HOST_OVERLAY && readColor(4) == rtx[4],
                    "a machine overlay cannot be used to shade the skyline");
            background[2] = HOST_BACKGROUND;
            colors(hostColor, background);
            composite.captureTerrainPreview(target, false);
            sections.reset(0d, 0d);
            sections.mark(-64, 0, 96, true);
            sections.mark(-80, 0, 80, false);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "pending skyline neighbor");
            require(readColor(4) == rtx[4], "a pending section cannot supply skyline color");
            sections.reset(0d, 0d);
            sections.mark(-64, 0, 96, true);
            sections.mark(-80, 0, 80, true);
            colors(hostColor, background);
            require(composite.setSectionColorCoverage(sections, camera, 0, 0),
                    "a pending-to-ready transition updates the in-place grid");
            require(!composite.setSectionColorCoverage(sections, camera, 0, 0),
                    "stationary scene reuses the updated section buffer");
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "ready skyline neighbor");
            require(readColor(4) == RTX_SHADOW, "a confirmed neighbor restores plane recovery");

            // Reconstructed wall interiors can have isolated primary-depth misses, too.
            Arrays.fill(raster, 0.99970f);
            Arrays.fill(rays, raster[0]);
            Arrays.fill(background, 0xcacbcc);
            Arrays.fill(rtx, RTX_SHADOW);
            rays[5] = 1f;
            rtx[10] = 0xffffff;
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            composite.markNightSky(target);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "night wall with a missing ray");
            require(readColor(10) == RTX_SHADOW, "a plane-confirmed wall miss cannot reveal white raster color");
            composite.discardTerrainPreview();

            // Verified host geometry and extra RTX rays into open sky have distinct ownership.
            raster[15] = raster[16] = raster[17] = 1f;
            Arrays.fill(rays, raster[0]);
            Arrays.fill(rtx, RTX);
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            sections.reset(0d, 0d);
            sections.mark(-64, 0, 96, true);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.COVERED_WITH_COLOR);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, 0.05f, 256f, false,
                    0, 0, null, false, true, null, false), "verified terrain and restricted sky");
            require(readColor(10) == RTX && readColor(16) == background[16],
                    "the visibility grid only restricts extra rays when the entire raster layer was verified");

            // Distant section boundary with 24-bit depth quantization landing slightly short of Z=160 still resolves its section.
            float near = 0.05f, far = 256f;
            float quantizedZ = 159.95f; // 5cm short of the Z=160 section boundary due to 24-bit depth quantization at 160m.
            float distantDepth = far * (quantizedZ - near) / (quantizedZ * (far - near));
            Arrays.fill(background, HOST_BACKGROUND);
            Arrays.fill(rtx, RTX);
            Arrays.fill(raster, distantDepth);
            Arrays.fill(rays, distantDepth);
            colors(hostColor, background);
            colors(rtxColor, rtx);
            depths(hostDepth, raster);
            depths(rtxDepth, rays);
            camera.position.x = 8f;
            camera.position.y = 8f;
            camera.position.z = 0f;
            sections.reset(8d, 0d);
            sections.mark(0, 0, 160, true);
            composite.captureTerrainPreview(target, false);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "distant section boundary draw");
            require(readColor(10) == RTX, "distant section boundary with 24-bit quantization keeps RTX color");
            require(readColor(11) == HOST_BACKGROUND, "matching depth alone does not grant an unmarked section ownership");

            sections.mark(0, 0, 144, false);
            colors(hostColor, background);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "pending foreground at a section boundary");
            require(readColor(10) == HOST_BACKGROUND,
                    "the ready section behind a pending foreground must not supply its color");

            sections.reset(8d, 0d);
            sections.mark(0, 0, 160, true);
            colors(hostColor, background);
            Arrays.fill(rays, 1f);
            depths(rtxDepth, rays);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "unconfirmed section boundary");
            require(readColor(10) == HOST_BACKGROUND, "an ambiguous boundary without a matching RTX hit stays empty");

            // An interior wall miss right on the quantized boundary needs a verified adjacent hit.
            camera.right.x = 0.1f;
            rays[4] = rays[6] = distantDepth;
            depths(rtxDepth, rays);
            composite.markNightSky(target);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "night wall on a section boundary");
            require(readColor(10) == RTX, "matching wall samples confirm the ready section despite a central miss");
            sections.mark(0, 0, 144, false);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            colors(hostColor, background);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "pending night wall boundary");
            require(readColor(10) == HOST_BACKGROUND, "plane recovery cannot override a pending foreground");
            camera.right.x = 1f;

            // Quantization at a horizontal section boundary can put a grazing ray just over the ground.
            camera.position.y = 64.03f;
            Arrays.fill(rays, distantDepth);
            depths(rtxDepth, rays);
            sections.reset(8d, 0d);
            sections.mark(0, 48, 144, true);
            sections.mark(0, 48, 160, true);
            colors(hostColor, background);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "grazing horizontal section boundary");
            require(readColor(10) == RTX, "matching ray recovers the ready ground below Y=64");
            sections.mark(0, 64, 144, false);
            colors(hostColor, background);
            composite.setSectionColorCoverage(sections, camera, 0, 0);
            require(composite.drawTerrain(target, rtxColor, rtxDepth, near, far, false,
                    0, 0, null, false, true, null, false), "pending foreground at a horizontal boundary");
            require(readColor(10) == HOST_BACKGROUND, "pending geometry at Y=64 cannot borrow the ground below");

            require(glGetError() == GL_NO_ERROR, "partial coverage OpenGL error");
            System.out.println("PASS ready terrain keeps its color while an adjacent section is unresolved");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(new int[]{hostColor, hostDepth, rtxColor, rtxDepth});
        }
    }

    private static void verifyWeatherRefraction() {
        String fragment;
        try (var source = RenderOwnershipProbe.class.getResourceAsStream("/assets/rtxremixgtnh/shaders/rain_refraction.fsh")) {
            require(source != null, "rain shader resource");
            fragment = new String(source.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
        int program = GlProgram.graphics("""
                #version 330 core
                out vec2 texCoord;
                out vec4 vertexColor;
                out vec3 viewPosition;
                out vec2 lightmapUv;
                void main() {
                    texCoord = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                    vec2 position = texCoord * 2.0 - 1.0;
                    viewPosition = vec3(position, -2.0);
                    vertexColor = vec4(1.0);
                    lightmapUv = texCoord;
                    gl_Position = vec4(position, 0.0, 1.0);
                }
                """, fragment);
        int[] inputs = {texture(GL_RGBA8), texture(GL_RGBA8), texture(GL_R32F),
                texture(GL_RGBA8), texture(GL_R32F), texture(GL_RGBA8)};
        int color = texture(GL_RGBA8);
        int framebuffer = glCreateFramebuffers(), vao = glCreateVertexArrays();
        try {
            glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, color, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            glBindVertexArray(vao);
            glViewport(0, 0, WIDTH, 1);
            glDisable(GL_BLEND);
            glDisable(GL_DEPTH_TEST);
            glUseProgram(program);
            String[] names = {"Sampler0", "Sampler1", "RemixDepth", "Lightmap", "HostDepth", "HostColor"};
            for (int i = 0; i < inputs.length; i++) {
                glBindTextureUnit(i, inputs[i]);
                glProgramUniform1i(program, glGetUniformLocation(program, names[i]), i);
            }
            glUniformMatrix4fv(glGetUniformLocation(program, "ProjMat"), false,
                    new org.joml.Matrix4f().get(new float[16]));
            glUniform2f(glGetUniformLocation(program, "FramebufferSize"), WIDTH, 1);
            for (String flag : new String[] {"HasRemixImage", "HasHostDepth", "HasHostColor"}) {
                glUniform1i(glGetUniformLocation(program, flag), 1);
            }
            glClearTexImage(inputs[0], 0, GL_RGBA, GL_FLOAT, new float[] {1, 1, 1, 1});
            glClearTexImage(inputs[1], 0, GL_RGBA, GL_FLOAT, new float[] {1, 1, 1, 1});
            glClearTexImage(inputs[2], 0, GL_RED, GL_FLOAT, new float[] {1});
            glClearTexImage(inputs[4], 0, GL_RED, GL_FLOAT, new float[] {1});
            glClearTexImage(inputs[5], 0, GL_RGBA, GL_FLOAT, new float[] {0.08f, 0.1f, 0.12f, 1});
            glClearColor(0, 0, 0, 1);
            glClear(GL_COLOR_BUFFER_BIT);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            int sky = readColor(10);
            require(sky != 0 && (sky & 0xff) < 60, "rain refracts visible host sky without exposing the bright dome");

            // Distant DH mountain behind rain (RemixDepth=0.9 > rain z=0.5): composite mode samples
            // the aerial-perspectived HostColor instead of raw pre-composite Sampler1.
            glClear(GL_COLOR_BUFFER_BIT);
            glClearTexImage(inputs[2], 0, GL_RED, GL_FLOAT, new float[] {0.9f});
            glUniform1i(glGetUniformLocation(program, "HostColorIsComposite"), 1);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            int distantMtn = readColor(10);
            require(distantMtn != 0 && (distantMtn & 0xff) < 60,
                    "composite rain refracts aerial-perspectived DH mountain instead of raw Sampler1");
            glUniform1i(glGetUniformLocation(program, "HostColorIsComposite"), 0);

            glClear(GL_COLOR_BUFFER_BIT);
            glClearTexImage(inputs[2], 0, GL_RED, GL_FLOAT, new float[] {0.3f});
            glDrawArrays(GL_TRIANGLES, 0, 3);
            require(readColor(10) == 0, "RTX foreground occludes rain");
            glUniform1i(glGetUniformLocation(program, "Snow"), 1);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            require(readColor(10) == 0, "RTX foreground occludes snow");
            glClearTexImage(inputs[2], 0, GL_RED, GL_FLOAT, new float[] {1});
            glDrawArrays(GL_TRIANGLES, 0, 3);
            require(readColor(10) == 0xffffff, "foreground snow draws its own texture");

            glClear(GL_COLOR_BUFFER_BIT);
            glUniform1i(glGetUniformLocation(program, "Snow"), 0);
            glClearTexImage(inputs[1], 0, GL_RGBA, GL_FLOAT, new float[] {1, 1, 1, 0});
            glDrawArrays(GL_TRIANGLES, 0, 3);
            require(readColor(10) == 0, "rain leaves an unwritten RTX frame alone");
            require(glGetError() == GL_NO_ERROR, "weather OpenGL error");
            System.out.println("PASS weather refraction uses visible sky, occludes rain and snow, and skips unwritten frames");
        } finally {
            glUseProgram(0);
            glBindVertexArray(0);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteVertexArrays(vao);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(color);
            glDeleteTextures(inputs);
            glDeleteProgram(program);
        }
    }

    private static int readColor(int x) {
        return readColor(x, 0);
    }

    private static int readColor(int x, int y) {
        try (var stack = stackPush()) {
            var rgba = stack.malloc(4);
            glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            return Byte.toUnsignedInt(rgba.get(0)) << 16 | Byte.toUnsignedInt(rgba.get(1)) << 8
                    | Byte.toUnsignedInt(rgba.get(2));
        }
    }

    private static int readTextureColor(int texture, int x) {
        try (var stack = stackPush()) {
            var rgba = stack.malloc(4);
            glGetTextureSubImage(texture, 0, x, 0, 0, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            return Byte.toUnsignedInt(rgba.get(0)) << 16 | Byte.toUnsignedInt(rgba.get(1)) << 8
                    | Byte.toUnsignedInt(rgba.get(2));
        }
    }

    private static int texture(int format) {
        return texture(format, WIDTH);
    }

    private static int texture(int format, int width) {
        int texture = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(texture, 1, format, width, 1);
        glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return texture;
    }

    private static void depths(int texture, float... values) {
        try (var stack = stackPush()) {
            int internal = glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_INTERNAL_FORMAT);
            int format = internal == GL_DEPTH_COMPONENT32F ? GL_DEPTH_COMPONENT : GL_RED;
            glTextureSubImage2D(texture, 0, 0, 0, values.length, 1, format, GL_FLOAT, stack.floats(values));
        }
    }

    private static void colors(int texture, int... values) {
        try (var stack = stackPush()) {
            var rgba = stack.malloc(values.length * 4);
            for (int rgb : values) rgba.put((byte) (rgb >> 16)).put((byte) (rgb >> 8)).put((byte) rgb).put((byte) 255);
            glTextureSubImage2D(texture, 0, 0, 0, WIDTH, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba.flip());
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
