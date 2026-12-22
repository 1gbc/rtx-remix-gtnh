package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;

import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.IdentityHashMap;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.system.MemoryUtil.memAddress;

@Lwjgl3Aware
final class GeometryDepthMask implements AutoCloseable {
    private static final int BOUNDS_PADDING = 2;
    // Leave room for the section uniforms within the minimum vertex uniform limit.
    private static final int MAX_SHAPE_INSTANCES = 32;
    private static final int MIN_SHAPE_INSTANCES = 3;
    private static final int MAX_SECTION_DRAWS = 96;
    private final boolean drawId = org.lwjgl.opengl.GL.getCapabilities().GL_ARB_shader_draw_parameters;
    private static final int MATRIX_FLOATS = 16;
    private static final int[] BOX_TRIANGLES = {
            0, 2, 3, 0, 3, 1, 4, 5, 7, 4, 7, 6,
            0, 4, 6, 0, 6, 2, 1, 3, 7, 1, 7, 5,
            0, 1, 5, 0, 5, 4, 2, 6, 7, 2, 7, 3
    };
    private final String vertex = """
            #version 330 core
            %s
            layout(location = 0) in vec3 position;
            uniform vec3 drawOffsets[%d];
            uniform int sectionBatch;
            uniform mat4 modelToClip;
            uniform mat4 shapeToClip[%d];
            uniform bool instancedShapes;
            uniform vec3 sectionOffset;
            uniform bool expandSection;
            void main() {
                // Match the slight expansion in Forge's chunk display lists.
                vec3 vertex = expandSection ? (position + 8.0) * 1.000001 - 8.0 : position;
                mat4 transform = instancedShapes ? shapeToClip[gl_InstanceID] : modelToClip;
                vec3 offset = sectionOffset;
                if (sectionBatch == 1) offset = drawOffsets[gl_InstanceID];
                %s
                gl_Position = transform * vec4(vertex + offset, 1.0);
            }
            """.formatted(drawId ? "#extension GL_ARB_shader_draw_parameters : require" : "",
                    MAX_SECTION_DRAWS, MAX_SHAPE_INSTANCES,
                    drawId ? "if (sectionBatch == 2) offset = drawOffsets[gl_DrawIDARB];" : "");
    private static final String FRAGMENT = """
            #version 330 core
            uniform float glassSurface;
            out vec2 surface;
            void main() {
                surface = vec2(gl_FragCoord.z, glassSurface);
            }
            """;
    private static final int[] STATES = {
            GL_DEPTH_TEST, GL_CULL_FACE, GL_STENCIL_TEST, GL_SCISSOR_TEST,
            GL_COLOR_LOGIC_OP, GL_POLYGON_OFFSET_FILL, GL_RASTERIZER_DISCARD, GL_SAMPLE_ALPHA_TO_COVERAGE
    };
    private final boolean[] enabled = new boolean[STATES.length];
    private final boolean compatibilityProfile =
            (glGetInteger(GL_CONTEXT_PROFILE_MASK) & GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) != 0;
    private final int clipDistances = glGetInteger(GL_MAX_CLIP_DISTANCES);
    private final int program = GlProgram.graphics(vertex, FRAGMENT);
    private final int matrix = glGetUniformLocation(program, "modelToClip");
    private final int shapeMatrices = glGetUniformLocation(program, "shapeToClip[0]");
    private final int instancedShapes = glGetUniformLocation(program, "instancedShapes");
    private final int sectionOffset = glGetUniformLocation(program, "sectionOffset");
    private final int sectionBatch = glGetUniformLocation(program, "sectionBatch");
    private final int drawOffsets = glGetUniformLocation(program, "drawOffsets[0]");
    private final IdentityHashMap<TerrainScene.DepthStorage, SectionDraws> buffers = new IdentityHashMap<>();
    private final ArrayList<SectionDraws> batches = new ArrayList<>();
    private final SectionDraws boxes = new SectionDraws();
    private long savedSectionDraws;

    long savedSectionDraws() { return savedSectionDraws; }
    private final int expandSection = glGetUniformLocation(program, "expandSection");
    private final int glassSurface = glGetUniformLocation(program, "glassSurface");
    private final int vao = glCreateVertexArrays();
    private final int framebuffer = glCreateFramebuffers();
    private final FrustumIntersection frustum = new FrustumIntersection();
    private final Vector3f rasterOffset = new Vector3f();
    private final Matrix4f distantWaterProjection = new Matrix4f();
    private final FloatBuffer matrixBuffer = ByteBuffer.allocateDirect(MATRIX_FLOATS * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final boolean batchShapeDraws;
    private FloatBuffer shapeMatrixBuffer;
    private int boundBuffer;
    private int depth;
    private int waterGlassSurfaces;
    private int attachedColorTexture;
    private int sectionBounds;
    private int width;
    private int height;
    private final ShapeBatch cachedShapes = new ShapeBatch();
    private final TranslucentMask cachedTranslucency = new TranslucentMask();
    private long reusedTranslucentMasks;
    private long reusedDistantWaterMasks;
    private long distantWaterDraws;
    private long reusedShapeMasks;
    private long savedShapeDraws;
    private static final boolean REUSE_SHAPE_MASKS = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.reuseShapeDepthMasks", "true"));
    private final boolean reuseTranslucentMasks = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.reuseTranslucentMasks", "true"));

    GeometryDepthMask() {
        this(RemixClient.booleanProperty("rtxremix.gtnh.batchShapeDepthDraws", true));
    }

    GeometryDepthMask(boolean batchShapeDraws) {
        this.batchShapeDraws = batchShapeDraws;
        glEnableVertexArrayAttrib(vao, 0);
        glVertexArrayAttribFormat(vao, 0, 3, GL_FLOAT, false, 0);
        glVertexArrayAttribBinding(vao, 0, 0);
        glNamedFramebufferDrawBuffer(framebuffer, GL_NONE);
        glNamedFramebufferReadBuffer(framebuffer, GL_NONE);
    }

    int render(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean forgeExpansion) {
        return renderSections(frameWidth, frameHeight, camera, geometry, true, forgeExpansion, true);
    }

    int renderShapes(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> sections, boolean forgeExpansion, ShapeBatch models) {
        boolean hasSections = sections != null && !sections.isEmpty();
        var projection = hasSections ? camera.rasterProjection() : null;
        if (hasSections) {
            frustum.set(projection);
            hasSections = hasVisibleSection(camera, sections);
        }
        if (!hasSections && models.isEmpty()) return 0;
        if (batchShapeDraws && models.count >= MIN_SHAPE_INSTANCES) models.groupByGeometry();
        boolean cacheable = REUSE_SHAPE_MASKS && !forgeExpansion && !hasSections && standardShapeDepthState();
        if (cacheable && width == frameWidth && height == frameHeight && cachedShapes.matches(models)) {
            reusedShapeMasks++;
            return depth;
        }
        boolean drawVisibleSections = hasSections;
        int rendered = render(frameWidth, frameHeight, drawVisibleSections, drawVisibleSections && forgeExpansion,
                SurfaceMode.DEPTH_ONLY, () -> {
            if (drawVisibleSections) {
                setTransform(projection);
                drawSections(camera, sections, true);
                if (!models.isEmpty()) {
                    glDisable(GL_CULL_FACE);
                    glUniform1i(expandSection, 0);
                    glUniform3f(sectionOffset, 0, 0, 0);
                }
            }
            drawShapeModels(models);
        });
        if (rendered != 0 && cacheable) cachedShapes.copyFrom(models);
        return rendered;
    }

    long reusedShapeMasks() { return reusedShapeMasks; }

    long savedShapeDraws() { return savedShapeDraws; }

    private void drawShapeModels(ShapeBatch models) {
        for (int first = 0; first < models.count;) {
            var shape = models.draws.get(first);
            int end = first + 1;
            if (batchShapeDraws) {
                int limit = Math.min(models.count, first + MAX_SHAPE_INSTANCES);
                while (end < limit && shape.sharesGeometry(models.draws.get(end))) end++;
            }
            int instances = end - first;
            if (instances < MIN_SHAPE_INSTANCES) {
                setTransform(shape.transform);
                draw(shape.buffer, shape.vertices);
                end = first + 1;
            } else {
                if (shapeMatrixBuffer == null) {
                    shapeMatrixBuffer = ByteBuffer.allocateDirect(MAX_SHAPE_INSTANCES * MATRIX_FLOATS * Float.BYTES)
                            .order(ByteOrder.nativeOrder()).asFloatBuffer();
                }
                shapeMatrixBuffer.limit(instances * MATRIX_FLOATS);
                for (int index = first; index < end; index++) {
                    models.draws.get(index).transform.get((index - first) * MATRIX_FLOATS, shapeMatrixBuffer);
                }
                glUniformMatrix4fv(shapeMatrices, false, shapeMatrixBuffer);
                bindPositionBuffer(shape.buffer);
                glUniform1i(instancedShapes, 1);
                try {
                    glDrawArraysInstanced(GL_TRIANGLES, 0, shape.vertices, instances);
                } finally {
                    glUniform1i(instancedShapes, 0);
                }
                savedShapeDraws += instances - 1;
            }
            first = end;
        }
    }

    private boolean standardShapeDepthState() {
        if (glGetInteger(GL_CLIP_ORIGIN) != GL_LOWER_LEFT || glGetInteger(GL_CLIP_DEPTH_MODE) != GL_NEGATIVE_ONE_TO_ONE
                || glIsEnabled(GL_DEPTH_CLAMP)) return false;
        try (var stack = MemoryStack.stackPush()) {
            var depthRange = stack.mallocDouble(2);
            var polygon = stack.callocInt(2);
            glGetDoublev(GL_DEPTH_RANGE, depthRange);
            // Core contexts expose a single polygon mode. Compatibility profiles can differ by face.
            nglGetIntegerv(GL_POLYGON_MODE, memAddress(polygon));
            return depthRange.get(0) == 0 && depthRange.get(1) == 1
                    && polygon.get(0) == GL_FILL && (!compatibilityProfile || polygon.get(1) == GL_FILL);
        }
    }

    private boolean standardTranslucentDepthState() {
        if (!standardShapeDepthState() || glIsEnabled(GL_POLYGON_SMOOTH)) return false;
        for (int i = 0; i < clipDistances; i++) {
            if (glIsEnabled(GL_CLIP_DISTANCE0 + i)) return false;
        }
        return true;
    }

    /** Ordered visible replay commands. Matrices are copied because callers reuse their scratch transforms. */
    static final class ShapeBatch {
        private final List<ShapeDraw> draws = new ArrayList<>();
        private int count;

        boolean isEmpty() { return count == 0; }

        void clear() {
            for (int i = 0; i < count; i++) draws.get(i).mesh = null;
            count = 0;
        }

        void add(Object mesh, int buffer, int vertices, Matrix4fc transform) {
            if (count == draws.size()) draws.add(new ShapeDraw());
            var draw = draws.get(count++);
            draw.mesh = mesh;
            draw.buffer = buffer;
            draw.vertices = vertices;
            draw.transform.set(transform);
        }

        void copyFrom(ShapeBatch source) {
            clear();
            for (int i = 0; i < source.count; i++) {
                var draw = source.draws.get(i);
                add(draw.mesh, draw.buffer, draw.vertices, draw.transform);
            }
        }

        /** Groups interleaved entity/chest parts by (buffer, vertices) to maximize instanced draws. */
        void groupByGeometry() {
            // Skip sorting when already grouped (common fast path for single-mesh batches).
            boolean needsGroup = false;
            for (int i = 1; i < count; i++) {
                var current = draws.get(i);
                var prev = draws.get(i - 1);
                if (current.buffer < prev.buffer
                        || (current.buffer == prev.buffer && current.vertices < prev.vertices)) {
                    needsGroup = true;
                    break;
                }
            }
            if (!needsGroup) return;
            if (count > 64) {
                draws.subList(0, count).sort(ShapeDraw::compareGeometry);
                return;
            }
            // Insertion sort is zero-allocation and O(n) for small or nearly-sorted batches.
            for (int i = 1; i < count; i++) {
                var key = draws.get(i);
                int j = i - 1;
                while (j >= 0) {
                    var other = draws.get(j);
                    if (other.buffer < key.buffer
                            || (other.buffer == key.buffer && other.vertices <= key.vertices)) break;
                    draws.set(j + 1, other);
                    j--;
                }
                draws.set(j + 1, key);
            }
        }

        boolean matches(ShapeBatch other) {
            if (count != other.count) return false;
            for (int i = 0; i < count; i++) {
                var a = draws.get(i);
                var b = other.draws.get(i);
                if (a.mesh != b.mesh || a.buffer != b.buffer || a.vertices != b.vertices
                        || !a.transform.equals(b.transform)) return false;
            }
            return true;
        }

        private static final class ShapeDraw {
            private final Matrix4f transform = new Matrix4f();
            private Object mesh;
            private int buffer;
            private int vertices;

            private boolean sharesGeometry(ShapeDraw other) {
                return buffer == other.buffer && vertices == other.vertices;
            }

            private static int compareGeometry(ShapeDraw a, ShapeDraw b) {
                int cmp = Integer.compare(a.buffer, b.buffer);
                return cmp != 0 ? cmp : Integer.compare(a.vertices, b.vertices);
            }
        }
    }

    int renderWater(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean forgeExpansion) {
        if (geometry == null || geometry.isEmpty()) return 0;
        boolean cacheable = reuseTranslucentMasks && stableTranslucentView(frameWidth, frameHeight, camera);
        if (cacheable && cachedTranslucency.matches(geometry, List.of(), List.of(), forgeExpansion, SurfaceMode.DEPTH_ONLY, 0f)) {
            return reusedTranslucentMask();
        }
        int mask = render(frameWidth, frameHeight, camera, geometry, forgeExpansion);
        if (mask != 0 && reuseTranslucentMasks) {
            cachedTranslucency.recordView(camera);
            if (cacheable || (width == frameWidth && height == frameHeight && standardTranslucentDepthState())) {
                cachedTranslucency.save(mask, geometry, List.of(), List.of(), forgeExpansion, SurfaceMode.DEPTH_ONLY, 0f);
            }
        }
        return mask;
    }

    int renderPhysicalTranslucency(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> water, List<TerrainScene.DepthGeometry> glass,
            List<TerrainScene.DepthGeometry> clearGlass, int previewDepth, boolean forgeExpansion) {
        // TerrainComposite reads terrainPreviewDepth live on texture unit 17, so the RG32F
        // depth/classification mask is purely geometric and can be reused even with clear glass.
        var activeClearGlass = previewDepth != 0 && clearGlass != null ? clearGlass : List.<TerrainScene.DepthGeometry>of();
        boolean cacheable = reuseTranslucentMasks && stableTranslucentView(frameWidth, frameHeight, camera);
        if (cacheable && cachedTranslucency.matches(water, glass, activeClearGlass, forgeExpansion, SurfaceMode.WATER_GLASS, 0f)) {
            return reusedTranslucentMask();
        }
        var projection = camera.rasterProjection();
        frustum.set(projection);
        boolean hasWater = hasVisibleSection(camera, water);
        boolean hasGlass = hasVisibleSection(camera, glass);
        boolean hasClearGlass = !activeClearGlass.isEmpty() && hasVisibleSection(camera, activeClearGlass);
        if (!hasWater && !hasGlass && !hasClearGlass) return 0;
        int mask = render(frameWidth, frameHeight, true, forgeExpansion, SurfaceMode.WATER_GLASS, () -> {
            setTransform(projection);
            if (hasWater) {
                glUniform1f(glassSurface, 0f);
                drawSections(camera, water, true);
            }
            if (hasGlass) {
                glUniform1f(glassSurface, 1f);
                drawSections(camera, glass, true);
            }
            if (hasClearGlass) {
                glUniform1f(glassSurface, 2f);
                drawSections(camera, activeClearGlass, true);
            }
        });
        if (reuseTranslucentMasks) {
            cachedTranslucency.recordView(camera);
            if (mask != 0 && (cacheable || (width == frameWidth && height == frameHeight && standardTranslucentDepthState()))) {
                cachedTranslucency.save(mask, water, glass, activeClearGlass, forgeExpansion, SurfaceMode.WATER_GLASS, 0f);
            }
        }
        return mask;
    }

    private boolean stableTranslucentView(int frameWidth, int frameHeight, SceneCamera camera) {
        // Avoid GL state queries and geometry snapshots while the camera is moving.
        return width == frameWidth && height == frameHeight
                && cachedTranslucency.matchesView(camera)
                && standardTranslucentDepthState();
    }

    private int reusedTranslucentMask() {
        reusedTranslucentMasks++;
        return cachedTranslucency.texture;
    }

    long reusedTranslucentMasks() { return reusedTranslucentMasks; }
    long reusedDistantWaterMasks() { return reusedDistantWaterMasks; }
    long distantWaterDraws() { return distantWaterDraws; }

    void invalidateCache() {
        cachedShapes.clear();
        cachedTranslucency.clear();
    }

    private static final class TranslucentMask {
        private final Matrix4f projection = new Matrix4f();
        private final List<TerrainScene.DepthGeometry> water = new ArrayList<>();
        private final List<TerrainScene.DepthGeometry> glass = new ArrayList<>();
        private final List<TerrainScene.DepthGeometry> clearGlass = new ArrayList<>();
        private double x, y, z;
        private boolean hasView;
        private boolean forgeExpansion;
        private boolean fallbackOnly;
        private SurfaceMode mode;
        private float farPlane;
        private int texture;

        void clear() {
            texture = 0;
            hasView = fallbackOnly = false;
            farPlane = 0f;
            water.clear();
            glass.clear();
            clearGlass.clear();
        }

        void recordView(SceneCamera camera) {
            projection.set(camera.rasterProjection());
            x = camera.renderX();
            y = camera.renderY();
            z = camera.renderZ();
            hasView = true;
        }

        void save(int texture, List<TerrainScene.DepthGeometry> water, List<TerrainScene.DepthGeometry> glass,
                List<TerrainScene.DepthGeometry> clearGlass, boolean forgeExpansion, SurfaceMode mode, float farPlane) {
            this.forgeExpansion = forgeExpansion;
            this.mode = mode;
            this.farPlane = farPlane;
            this.water.clear();
            this.glass.clear();
            this.clearGlass.clear();
            if (water != null) for (var mesh : water) this.water.add(mesh);
            if (glass != null) for (var mesh : glass) this.glass.add(mesh);
            if (clearGlass != null) for (var mesh : clearGlass) this.clearGlass.add(mesh);
            this.texture = texture;
        }

        boolean matchesView(SceneCamera camera) {
            return hasView && x == camera.renderX() && y == camera.renderY() && z == camera.renderZ()
                    && projection.equals(camera.rasterProjection());
        }

        boolean matches(List<TerrainScene.DepthGeometry> water, List<TerrainScene.DepthGeometry> glass,
                List<TerrainScene.DepthGeometry> clearGlass, boolean forgeExpansion, SurfaceMode mode, float farPlane) {
            return !fallbackOnly && texture != 0 && this.mode == mode && this.forgeExpansion == forgeExpansion
                    && Float.floatToRawIntBits(this.farPlane) == Float.floatToRawIntBits(farPlane)
                    && sameMeshes(this.water, water) && sameMeshes(this.glass, glass)
                    && sameMeshes(this.clearGlass, clearGlass);
        }

        boolean matchesFallback(List<TerrainScene.DepthGeometry> meshes, boolean expanded) {
            return fallbackOnly && texture != 0 && forgeExpansion == expanded && sameMeshes(water, meshes);
        }

        private static boolean sameMeshes(List<TerrainScene.DepthGeometry> previous, List<TerrainScene.DepthGeometry> current) {
            if (current == null) return previous.isEmpty();
            if (previous.size() != current.size()) return false;
            // The GL buffer name can be recycled after a chunk rebuild or resource reload.
            for (int i = 0; i < previous.size(); i++) {
                if (previous.get(i) != current.get(i)) return false;
            }
            return true;
        }
    }

    int renderTranslucentFallback(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, List<TerrainSection.Build> unresolved, boolean forgeExpansion) {
        boolean stable = reuseTranslucentMasks && (unresolved == null || unresolved.isEmpty());
        if (stable && stableTranslucentView(frameWidth, frameHeight, camera)
                && cachedTranslucency.matchesFallback(geometry, forgeExpansion)) return reusedTranslucentMask();
        var projection = camera.rasterProjection();
        frustum.set(projection);
        boolean hasGeometry = hasVisibleSection(camera, geometry);
        boolean hasUnresolved = hasVisibleBounds(camera, unresolved);
        if (!hasGeometry && !hasUnresolved) return 0;
        int mask = render(frameWidth, frameHeight, false, forgeExpansion, SurfaceMode.DEPTH_ONLY, () -> {
            setTransform(projection);
            if (hasGeometry) drawSections(camera, geometry, true);
            if (hasUnresolved) drawSectionBounds(camera, unresolved);
        });
        if (stable && mask != 0 && standardTranslucentDepthState()) {
            cachedTranslucency.recordView(camera);
            cachedTranslucency.save(mask, geometry, null, null, forgeExpansion, SurfaceMode.DEPTH_ONLY, 0f);
            cachedTranslucency.fallbackOnly = true;
        }
        return mask;
    }

    static boolean nearSectionBounds(SceneCamera camera, TerrainSection.Build section) {
        int margin = BOUNDS_PADDING + 1;
        return within(camera.eyeX(), section.x(), margin) && within(camera.eyeY(), section.y(), margin)
                && within(camera.eyeZ(), section.z(), margin);
    }

    private static boolean within(double eye, int start, int margin) {
        return eye >= start - margin && eye <= start + 16 + margin;
    }

    private void drawSectionBounds(SceneCamera camera, List<TerrainSection.Build> unresolved) {
        if (sectionBounds == 0) {
            try (var stack = MemoryStack.stackPush()) {
                var vertices = stack.mallocFloat(BOX_TRIANGLES.length * 3);
                for (int corner : BOX_TRIANGLES) {
                    for (int axis = 0; axis < 3; axis++) {
                        vertices.put((corner & 1 << axis) == 0 ? -BOUNDS_PADDING : 16 + BOUNDS_PADDING);
                    }
                }
                int buffer = glCreateBuffers();
                if (buffer == 0) throw new IllegalStateException("Unable to allocate translucent section bounds");
                glNamedBufferStorage(buffer, vertices.flip(), 0);
                sectionBounds = buffer;
            }
        }
        glUniform1i(expandSection, 0);
        glUniform1i(sectionBatch, 1);
        bindPositionBuffer(sectionBounds);
        boxes.reset(sectionBounds);
        for (var section : unresolved) {
            camera.rasterOffset(section.x(), section.y(), section.z(), rasterOffset);
            if (!sectionInFrustum(frustum, rasterOffset.x, rasterOffset.y, rasterOffset.z)) continue;
            boxes.add(0, BOX_TRIANGLES.length, rasterOffset);
            if (boxes.count() == MAX_SECTION_DRAWS) flush(boxes, true);
        }
        flush(boxes, true);
        glUniform1i(sectionBatch, 0);
    }

    static boolean boxInClipFrustum(Matrix4fc modelToClip, DepthBounds bounds) {
        if (bounds == null || !bounds.valid()) return true;
        return boxInClipFrustum(modelToClip, bounds.minX(), bounds.minY(), bounds.minZ(),
                bounds.maxX(), bounds.maxY(), bounds.maxZ());
    }

    static boolean boxInClipFrustum(Matrix4fc m, float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ) {
        float m00 = m.m00(), m01 = m.m01(), m02 = m.m02(), m03 = m.m03();
        float m10 = m.m10(), m11 = m.m11(), m12 = m.m12(), m13 = m.m13();
        float m20 = m.m20(), m21 = m.m21(), m22 = m.m22(), m23 = m.m23();
        float m30 = m.m30(), m31 = m.m31(), m32 = m.m32(), m33 = m.m33();
        boolean allLeft = true, allRight = true, allBottom = true, allTop = true, allNear = true, allFar = true;
        for (int corner = 0; corner < 8; corner++) {
            float cx = (corner & 1) == 0 ? minX : maxX;
            float cy = (corner & 2) == 0 ? minY : maxY;
            float cz = (corner & 4) == 0 ? minZ : maxZ;
            float x = m00 * cx + m10 * cy + m20 * cz + m30;
            float y = m01 * cx + m11 * cy + m21 * cz + m31;
            float z = m02 * cx + m12 * cy + m22 * cz + m32;
            float w = m03 * cx + m13 * cy + m23 * cz + m33;
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z) || !Float.isFinite(w)) return true;
            allLeft &= x < -w;
            allRight &= x > w;
            allBottom &= y < -w;
            allTop &= y > w;
            allNear &= z < -w;
            allFar &= z > w;
            if (!(allLeft | allRight | allBottom | allTop | allNear | allFar)) return true;
        }
        return false;
    }

    static boolean sectionInFrustum(FrustumIntersection frustum, float x, float y, float z) {
        return frustum.testAab(x - BOUNDS_PADDING, y - BOUNDS_PADDING, z - BOUNDS_PADDING,
                x + 16 + BOUNDS_PADDING, y + 16 + BOUNDS_PADDING, z + 16 + BOUNDS_PADDING);
    }

    static boolean meshInFrustum(FrustumIntersection frustum, TerrainScene.DepthGeometry mesh, float x, float y, float z) {
        var b = mesh.bounds();
        if (b == null) return sectionInFrustum(frustum, x, y, z);
        if (b == DepthBounds.UNBOUNDED) return true;
        // Extra margin covers Forge's expansion and floating-point camera offsets.
        float pad = 1f / 64f;
        return frustum.testAab(x + b.minX() - pad, y + b.minY() - pad, z + b.minZ() - pad,
                x + b.maxX() + pad, y + b.maxY() + pad, z + b.maxZ() + pad);
    }

    private boolean hasVisibleSection(SceneCamera camera, List<TerrainScene.DepthGeometry> geometry) {
        if (geometry == null || geometry.isEmpty()) return false;
        for (var mesh : geometry) {
            camera.rasterOffset(mesh.x(), mesh.y(), mesh.z(), rasterOffset);
            if (meshInFrustum(frustum, mesh, rasterOffset.x, rasterOffset.y, rasterOffset.z)) return true;
        }
        return false;
    }

    private boolean hasVisibleBounds(SceneCamera camera, List<TerrainSection.Build> unresolved) {
        if (unresolved == null || unresolved.isEmpty()) return false;
        for (var section : unresolved) {
            camera.rasterOffset(section.x(), section.y(), section.z(), rasterOffset);
            if (sectionInFrustum(frustum, rasterOffset.x, rasterOffset.y, rasterOffset.z)) return true;
        }
        return false;
    }

    int renderLeaves(int frameWidth, int frameHeight, SceneCamera camera, List<TerrainScene.DepthGeometry> geometry) {
        return renderSections(frameWidth, frameHeight, camera, geometry, true, true, true);
    }

    private int renderSections(int frameWidth, int frameHeight, SceneCamera camera,
            List<TerrainScene.DepthGeometry> geometry, boolean cullSections, boolean forgeExpansion, boolean cullBackFaces) {
        if (geometry == null || geometry.isEmpty()) return 0;
        var projection = camera.rasterProjection();
        if (cullSections) {
            frustum.set(projection);
            if (!hasVisibleSection(camera, geometry)) return 0;
        }
        return render(frameWidth, frameHeight, cullBackFaces, forgeExpansion, SurfaceMode.DEPTH_ONLY, () -> {
            setTransform(projection);
            drawSections(camera, geometry, cullSections);
        });
    }

    int renderDistantWater(int frameWidth, int frameHeight, SceneCamera camera, List<TerrainScene.DepthGeometry> water) {
        if (water == null || water.isEmpty()) return 0;
        float far = camera.parameters().farPlane;
        boolean cacheable = reuseTranslucentMasks && stableTranslucentView(frameWidth, frameHeight, camera);
        if (cacheable && cachedTranslucency.matches(water, List.of(), List.of(), false, SurfaceMode.DEPTH_ONLY, far)) {
            reusedDistantWaterMasks++;
            return reusedTranslucentMask();
        }
        // Preserve raster X/Y/W. A 1-block near plane keeps 24-bit depth precise out to the Remix far plane.
        float a = (far + 1f) / (far - 1f);
        distantWaterProjection.set(camera.rasterProjection());
        distantWaterProjection.m02(a * distantWaterProjection.m03())
                .m12(a * distantWaterProjection.m13())
                .m22(a * distantWaterProjection.m23())
                .m32(a * distantWaterProjection.m33() - 2f * far / (far - 1f));
        distantWaterDraws++;
        int mask = render(frameWidth, frameHeight, false, () -> {
            setTransform(distantWaterProjection);
            drawSections(camera, water, false);
        });
        if (mask != 0 && reuseTranslucentMasks) {
            cachedTranslucency.recordView(camera);
            if (cacheable || (width == frameWidth && height == frameHeight && standardTranslucentDepthState())) {
                cachedTranslucency.save(mask, water, List.of(), List.of(), false, SurfaceMode.DEPTH_ONLY, far);
            }
        }
        return mask;
    }

    private static final class SectionDraws {
        private final ByteBuffer bytes = ByteBuffer.allocateDirect(MAX_SECTION_DRAWS * 20).order(ByteOrder.nativeOrder());
        private final IntBuffer first = bytes.slice(0, MAX_SECTION_DRAWS * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
        private final IntBuffer vertices = bytes.slice(MAX_SECTION_DRAWS * 4, MAX_SECTION_DRAWS * 4)
                .order(ByteOrder.nativeOrder()).asIntBuffer();
        private final FloatBuffer offsets = bytes.slice(MAX_SECTION_DRAWS * 8, MAX_SECTION_DRAWS * 12)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        private int buffer;

        void reset(int buffer) {
            this.buffer = buffer;
            first.clear();
            vertices.clear();
            offsets.clear();
        }

        int count() { return first.position(); }

        void add(int start, int count, Vector3f offset) {
            first.put(start);
            vertices.put(count);
            offsets.put(offset.x).put(offset.y).put(offset.z);
        }
    }

    private void flush(SectionDraws draws, boolean bounds) {
        int count = draws.count();
        if (count == 0) return;
        bindPositionBuffer(draws.buffer);
        glUniform3fv(drawOffsets, draws.offsets.flip());
        if (bounds) glDrawArraysInstanced(GL_TRIANGLES, 0, BOX_TRIANGLES.length, count);
        else glMultiDrawArrays(GL_TRIANGLES, draws.first.flip(), draws.vertices.flip());
        savedSectionDraws += count - 1;
        draws.reset(draws.buffer);
    }

    private void drawSections(SceneCamera camera, List<TerrainScene.DepthGeometry> geometry, boolean cullSections) {
        // Group only within one depth class. Equal-depth water/colored glass/clear glass retain
        // their original pass order. Offset arithmetic stays identical to the scalar draw.
        boolean batch = drawId && geometry.size() >= 3;
        int used = 0;
        boolean multi = false;
        try {
            for (var mesh : geometry) {
                camera.rasterOffset(mesh.x(), mesh.y(), mesh.z(), rasterOffset);
                if (cullSections && !meshInFrustum(frustum, mesh, rasterOffset.x, rasterOffset.y, rasterOffset.z)) continue;
                if (!batch || mesh.storage() == null) {
                    if (multi) {
                        glUniform1i(sectionBatch, 0);
                        multi = false;
                    }
                    glUniform3f(sectionOffset, rasterOffset.x, rasterOffset.y, rasterOffset.z);
                    bindPositionBuffer(mesh.buffer());
                    glDrawArrays(GL_TRIANGLES, mesh.first(), mesh.vertices());
                    continue;
                }
                var draws = buffers.get(mesh.storage());
                if (draws == null) {
                    if (used == batches.size()) batches.add(new SectionDraws());
                    draws = batches.get(used++);
                    draws.reset(mesh.buffer());
                    buffers.put(mesh.storage(), draws);
                }
                draws.add(mesh.first(), mesh.vertices(), rasterOffset);
                if (draws.count() == MAX_SECTION_DRAWS) {
                    if (!multi) glUniform1i(sectionBatch, 2);
                    multi = true;
                    flush(draws, false);
                }
            }
            if (used != 0) {
                glUniform1i(sectionBatch, 2);
                for (int i = 0; i < used; i++) flush(batches.get(i), false);
                glUniform1i(sectionBatch, 0);
            }
        } finally {
            buffers.clear();
        }
    }

    private enum SurfaceMode { DEPTH_ONLY, WATER_GLASS }

    int render(int frameWidth, int frameHeight, boolean chunkGeometry, Runnable drawGeometry) {
        return render(frameWidth, frameHeight, chunkGeometry, chunkGeometry, SurfaceMode.DEPTH_ONLY, drawGeometry);
    }

    private int makeSurfaceTexture(int internalFormat, int textureWidth, int textureHeight) {
        int texture = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(texture, 1, internalFormat, textureWidth, textureHeight);
        glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return texture;
    }

    private int render(int frameWidth, int frameHeight, boolean chunkGeometry, boolean forgeExpansion,
            SurfaceMode mode, Runnable drawGeometry) {
        cachedShapes.clear();
        cachedTranslucency.clear();
        boolean classify = mode != SurfaceMode.DEPTH_ONLY;
        if (depth == 0 || frameWidth != width || frameHeight != height) {
            if (depth != 0) glDeleteTextures(depth);
            if (waterGlassSurfaces != 0) {
                glDeleteTextures(waterGlassSurfaces);
                waterGlassSurfaces = 0;
            }
            glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, 0, 0);
            glNamedFramebufferDrawBuffer(framebuffer, GL_NONE);
            attachedColorTexture = 0;
            depth = TerrainComposite.makeDepthTexture(frameWidth, frameHeight);
            glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, depth, 0);
            if (glCheckNamedFramebufferStatus(framebuffer, GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("Geometry mask framebuffer is incomplete");
            }
            width = frameWidth;
            height = frameHeight;
        }
        int targetColorTexture = 0;
        boolean validateFramebuffer = false;
        if (mode == SurfaceMode.WATER_GLASS) {
            if (waterGlassSurfaces == 0) {
                waterGlassSurfaces = makeSurfaceTexture(GL_RG32F, width, height);
                validateFramebuffer = true;
            }
            targetColorTexture = waterGlassSurfaces;
        }

        int oldDraw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int oldDepthFunction = glGetInteger(GL_DEPTH_FUNC);
        int oldFrontFace = glGetInteger(GL_FRONT_FACE);
        int oldCull = glGetInteger(GL_CULL_FACE_MODE);
        boolean oldDepthMask = glGetBoolean(GL_DEPTH_WRITEMASK);
        boolean oldAlphaTest = compatibilityProfile && glIsEnabled(GL_ALPHA_TEST);
        for (int i = 0; i < STATES.length; i++) enabled[i] = glIsEnabled(STATES[i]);

        try (var stack = MemoryStack.stackPush()) {
            var viewport = stack.mallocInt(4);
            glGetIntegerv(GL_VIEWPORT, viewport);
            var colorMask = classify ? stack.malloc(4) : null;
            boolean blend = classify && glIsEnabledi(GL_BLEND, 0);
            // Angelica 2.2.43 redirects the buffer overload through a scalar query.
            if (classify) nglGetBooleani_v(GL_COLOR_WRITEMASK, 0, memAddress(colorMask));
            try {
                if (attachedColorTexture != targetColorTexture) {
                    glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, targetColorTexture, 0);
                    glNamedFramebufferDrawBuffer(framebuffer, targetColorTexture != 0 ? GL_COLOR_ATTACHMENT0 : GL_NONE);
                    attachedColorTexture = targetColorTexture;
                    if (validateFramebuffer
                            && glCheckNamedFramebufferStatus(framebuffer, GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                        throw new IllegalStateException("Physical transparency mask framebuffer is incomplete");
                    }
                }
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
                glViewport(0, 0, width, height);
                glEnable(GL_DEPTH_TEST);
                if (chunkGeometry) glEnable(GL_CULL_FACE);
                else glDisable(GL_CULL_FACE);
                glDisable(GL_STENCIL_TEST);
                glDisable(GL_SCISSOR_TEST);
                glDisable(GL_COLOR_LOGIC_OP);
                glDisable(GL_POLYGON_OFFSET_FILL);
                glDisable(GL_RASTERIZER_DISCARD);
                glDisable(GL_SAMPLE_ALPHA_TO_COVERAGE);
                if (compatibilityProfile) glDisable(GL_ALPHA_TEST);
                glCullFace(GL_BACK);
                glFrontFace(GL_CCW);
                glDepthMask(true);
                glDepthFunc(GL_LESS);
                if (classify) {
                    if (blend) glDisablei(GL_BLEND, 0);
                    glColorMaski(0, true, true, true, true);
                    glClearNamedFramebufferfv(framebuffer, GL_COLOR, 0, stack.floats(1f, 0f, 0f, 0f));
                }
                glClearNamedFramebufferfv(framebuffer, GL_DEPTH, 0, stack.floats(1f));
                glUseProgram(program);
                glUniform1f(glassSurface, 0f);
                glUniform1i(sectionBatch, 0);
                glUniform1i(expandSection, forgeExpansion ? 1 : 0);
                glUniform3f(sectionOffset, 0, 0, 0);
                glBindVertexArray(vao);
                boundBuffer = 0;
                drawGeometry.run();
            } finally {
                boundBuffer = 0;
                glVertexArrayVertexBuffer(vao, 0, 0, 0, 3 * Float.BYTES);
                glBindVertexArray(oldVao);
                glUseProgram(oldProgram);
                glDepthFunc(oldDepthFunction);
                glDepthMask(oldDepthMask);
                glFrontFace(oldFrontFace);
                glCullFace(oldCull);
                if (classify) {
                    glColorMaski(0, colorMask.get(0) != 0, colorMask.get(1) != 0,
                            colorMask.get(2) != 0, colorMask.get(3) != 0);
                    if (blend) glEnablei(GL_BLEND, 0);
                }
                for (int i = 0; i < STATES.length; i++) {
                    if (enabled[i]) glEnable(STATES[i]);
                    else glDisable(STATES[i]);
                }
                if (oldAlphaTest) glEnable(GL_ALPHA_TEST);
                glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, oldDraw);
            }
        }
        return classify ? targetColorTexture : depth;
    }

    void setTransform(Matrix4fc modelToClip) {
        glUniformMatrix4fv(matrix, false, modelToClip.get(matrixBuffer));
    }

    void draw(int buffer, int vertices) {
        bindPositionBuffer(buffer);
        glDrawArrays(GL_TRIANGLES, 0, vertices);
    }

    private void bindPositionBuffer(int buffer) {
        if (boundBuffer != buffer) {
            glVertexArrayVertexBuffer(vao, 0, buffer, 0, 3 * Float.BYTES);
            boundBuffer = buffer;
        }
    }

    @Override
    public void close() {
        glDeleteVertexArrays(vao);
        glDeleteFramebuffers(framebuffer);
        glDeleteProgram(program);
        if (depth != 0) glDeleteTextures(depth);
        if (waterGlassSurfaces != 0) glDeleteTextures(waterGlassSurfaces);
        if (sectionBounds != 0) glDeleteBuffers(sectionBounds);
    }
}
