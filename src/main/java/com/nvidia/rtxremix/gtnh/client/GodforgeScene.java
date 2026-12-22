package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;

import com.gtnewhorizon.gtnhlib.client.renderer.vao.IVertexArrayObject;
import com.gtnewhorizon.gtnhlib.client.renderer.vao.IndexBuffer;
import com.gtnewhorizon.gtnhlib.client.renderer.vao.IndexedVAO;
import com.gtnewhorizon.gtnhlib.client.renderer.vbo.IVertexBuffer;
import com.gtnewhorizon.gtnhlib.client.renderer.vertex.VertexFormat;
import com.gtnewhorizon.gtnhlib.client.renderer.vertex.VertexFormatElement;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import com.nvidia.rtxremix.core.QuadIndexBuffer;
import com.nvidia.rtxremix.core.RemixMaterialStore;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.RetainedEntityPartRegistry;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL11.GL_TRIANGLES;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Captures GregTech/TecTech Forge of the Gods rotating StructureVBO rings into RTX with the shared
 * PBR block atlas material and publishes a synchronized dynamic colored sphere light for the central star.
 */
@Lwjgl3Aware
final class GodforgeScene {
    private static final int MAX_RING_PARTS = 64;
    private static final int MAX_RING_VERTICES = 2_000_000;
    private static final float DEFAULT_STAR_RADIANCE = 18.0f;
    private static final float STAR_RADIANCE = parseFloatProperty("rtxremix.gtnh.godforgeStarRadiance", DEFAULT_STAR_RADIANCE);

    private static final ClassValue<StarAccessor> STAR_ACCESSORS = new ClassValue<>() {
        @Override
        protected StarAccessor computeValue(Class<?> type) {
            return StarAccessor.resolve(type);
        }
    };

    private final MeshUploader meshUploader;
    private final RendererScene scene;
    private final Function<RemixMaterialStore, Material> blockAtlasMaterialFactory;
    private final RetainedEntityPartRegistry<TileEntity, RemixMeshStore.Instance> retained;
    private final RetainedLightRegistry<TileEntity, StarPlacement> starLights;
    private final Map<IVertexArrayObject, RingMesh> ringMeshes = new IdentityHashMap<>();
    private final IdentityHashMap<TileEntity, Integer> frameSlots = new IdentityHashMap<>();
    private final ArrayList<Part> captured = new ArrayList<>();
    private final ArrayList<Part> submitted = new ArrayList<>();
    private final ArrayList<Runnable> deferredOverlays = new ArrayList<>();
    private final Map<TileEntity, StarLight> capturedStars = new HashMap<>();
    private final Map<TileEntity, StarPlacement> activeStars = new HashMap<>();
    private final Matrix4f partToClip = new Matrix4f();
    private final Transform nativeTransform = new Transform();
    private Material atlasMaterial;
    private boolean loggedRing;
    private boolean loggedRingSkip;
    private boolean loggedStar;

    GodforgeScene(MeshUploader meshUploader, RendererScene scene,
            Function<RemixMaterialStore, Material> blockAtlasMaterialFactory) {
        this.meshUploader = meshUploader;
        this.scene = scene;
        this.blockAtlasMaterialFactory = blockAtlasMaterialFactory;
        retained = new RetainedEntityPartRegistry<>(RemixMeshStore.Instance::close);
        starLights = scene.terrainLights().registry(GodforgeScene::describeStarLight);
    }

    boolean captureRing(TileEntity owner, Object ringVao, Matrix4fc ringMatrix, SceneCamera camera) {
        if (owner == null || owner.isInvalid() || ringMatrix == null || !(ringVao instanceof IVertexArrayObject vao)
                || captured.size() >= MAX_RING_PARTS) {
            return false;
        }
        var mesh = resolveRingMesh(vao);
        if (mesh == null) return false;
        int slot = frameSlots.merge(owner, 1, Integer::sum) - 1;
        var pose = new Matrix4f(camera.worldRelativeToScene(ringMatrix));
        captured.add(new Part(owner, slot, mesh, pose, camera.originX(), camera.originZ()));
        return true;
    }

    void captureStarLight(TileEntity owner) {
        if (owner == null || owner.isInvalid() || STAR_RADIANCE <= 0f) return;
        var accessor = STAR_ACCESSORS.get(owner.getClass());
        if (accessor == null) return;
        try {
            if (accessor.ringCount(owner) < 1) return;
            float starRadius = accessor.starRadius(owner);
            if (!Float.isFinite(starRadius) || starRadius <= 0.05f) return;
            float r = srgbToLinear(accessor.colorR(owner));
            float g = srgbToLinear(accessor.colorG(owner));
            float b = srgbToLinear(accessor.colorB(owner));
            if (r + g + b <= 1e-4f) return;
            float clampedRadius = Math.max(0.5f, Math.min(32f, starRadius * 0.85f));
            capturedStars.put(owner, new StarLight(
                    owner.xCoord + 0.5, owner.yCoord + 0.5, owner.zCoord + 0.5,
                    quantize(clampedRadius, 20f),
                    quantize(r * STAR_RADIANCE, 20f),
                    quantize(g * STAR_RADIANCE, 20f),
                    quantize(b * STAR_RADIANCE, 20f)));
        } catch (Throwable error) {
            RemixClient.LOG.debug("Unable to read Forge of the Gods star light parameters.", error);
        }
    }

    int submit(World world, int originX, int originZ) {
        int parts = 0;
        submitted.clear();
        retained.beginFrame();
        for (var part : captured) {
            var tile = part.tile();
            if (tile.getWorldObj() != world || tile.isInvalid()
                    || world.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord) != tile) continue;
            writeTransform(part, originX, originZ);
            retained.retain(tile, part.slot(), scene.entities()::newInstance)
                    .show(part.mesh().nativeMesh(), nativeTransform, 0, 0);
            submitted.add(part);
            parts++;
        }
        retained.endFrame();
        captured.clear();
        frameSlots.clear();

        activeStars.clear();
        for (var entry : capturedStars.entrySet()) {
            var tile = entry.getKey();
            if (tile.getWorldObj() != world || tile.isInvalid()
                    || world.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord) != tile) continue;
            activeStars.put(tile, new StarPlacement(entry.getValue(), originX, originZ));
        }
        capturedStars.clear();
        starLights.reconcile(activeStars);
        starLights.drawAll();

        if (parts != 0 && !loggedRing) {
            RemixClient.LOG.info("RTX Remix submitted {} Forge of the Gods rotating ring part(s).", parts);
            loggedRing = true;
        }
        if (!activeStars.isEmpty() && !loggedStar) {
            RemixClient.LOG.info("RTX Remix synchronized {} Forge of the Gods dynamic star light(s).", activeStars.size());
            loggedStar = true;
        }
        return parts;
    }

    void collectSubmittedDepth(GeometryDepthMask.ShapeBatch shapes, SceneCamera camera) {
        for (var part : submitted) {
            var mesh = part.mesh();
            camera.modelToRaster(part.transform(), part.originX(), part.originZ(), partToClip);
            if (GeometryDepthMask.boxInClipFrustum(partToClip, mesh.bounds())) {
                shapes.add(mesh, mesh.depthBuffer(), mesh.depthVertices(), partToClip);
            }
        }
    }

    void deferOverlay(Runnable draw) {
        if (draw != null && deferredOverlays.size() < MAX_RING_PARTS) deferredOverlays.add(draw);
    }

    void drawDeferredOverlays() {
        if (deferredOverlays.isEmpty()) return;
        for (var draw : deferredOverlays) {
            try {
                draw.run();
            } catch (RuntimeException | LinkageError error) {
                RemixClient.LOG.warn("Unable to draw deferred Forge of the Gods overlay.", error);
            }
        }
        deferredOverlays.clear();
    }

    void discardCapture() {
        captured.clear();
        frameSlots.clear();
        capturedStars.clear();
        deferredOverlays.clear();
    }

    void clearWorld() {
        discardCapture();
        submitted.clear();
        retained.clear();
        activeStars.clear();
        starLights.reconcile(Map.of());
    }

    void releaseTextures() {
        submitted.clear();
        var iterator = ringMeshes.values().iterator();
        while (iterator.hasNext()) {
            var mesh = iterator.next();
            if (mesh.depthBuffer() != 0) glDeleteBuffers(mesh.depthBuffer());
            iterator.remove();
        }
        atlasMaterial = null;
    }

    int activeStarLightCount() { return starLights.size(); }

    private RingMesh resolveRingMesh(IVertexArrayObject vao) {
        IVertexBuffer vbo = vao.getVBO();
        if (vbo == null) {
            logSkipOnce("ring VAO has null VBO ({})", vao.getClass().getName());
            return null;
        }
        int vboId = vbo.getId();
        int reportedCount = vbo.getVertexCount();
        if (vboId <= 0 || reportedCount <= 0 || reportedCount > MAX_RING_VERTICES) {
            logSkipOnce("ring VBO invalid id/count (id={}, count={})", vboId, reportedCount);
            return null;
        }

        var cached = ringMeshes.get(vao);
        if (cached != null && cached.sourceVboId() == vboId && cached.sourceVertexCount() == reportedCount
                && cached.nativeMesh().available()) {
            return cached;
        }
        if (cached != null) {
            if (cached.depthBuffer() != 0) glDeleteBuffers(cached.depthBuffer());
            ringMeshes.remove(vao);
        }

        if (atlasMaterial == null) {
            atlasMaterial = blockAtlasMaterialFactory.apply(scene.entityMaterials());
            if (atlasMaterial == null) return null;
        }

        var layout = inspectLayout(vbo.getVertexFormat());
        if (layout == null) {
            logSkipOnce("ring VBO unsupported layout (id={}, format={}, elements={})",
                    vboId, vbo.getVertexFormat(), vbo.getVertexFormat() == null ? null : vbo.getVertexFormat().getElements());
            return null;
        }
        if (!glIsBuffer(vboId)) {
            logSkipOnce("ring VBO handle is not an OpenGL buffer (id={}, format={})", vboId, vbo.getVertexFormat());
            return null;
        }
        int bufferBytes = glGetNamedBufferParameteri(vboId, GL_BUFFER_SIZE);
        if (bufferBytes <= 0 || bufferBytes > 128 * 1024 * 1024 || bufferBytes % layout.stride() != 0) {
            logSkipOnce("ring VBO unexpected buffer size (bytes={}, stride={})", bufferBytes, layout.stride());
            return null;
        }
        int vboVertices = bufferBytes / layout.stride();
        int drawMode = vbo.getDrawMode();

        // GTNHLib VertexOptimizer#optimizeQuads converts GL_QUADS into an IndexedVAO whose VBO still stores
        // sequential 4-vertex quads while vbo.getVertexCount() reports the 6-per-quad triangle index count.
        boolean indexedQuads = vao instanceof IndexedVAO && drawMode == GL_TRIANGLES
                && vboVertices % 4 == 0 && (vboVertices / 4) * 6 == reportedCount;
        Topology topology;
        int uploadVertexCount;
        IndexBuffer generalEbo = null;
        if (indexedQuads) {
            topology = Topology.QUADS;
            uploadVertexCount = vboVertices;
        } else if (vao instanceof IndexedVAO indexed && drawMode == GL_TRIANGLES && reportedCount % 3 == 0) {
            generalEbo = indexed.getEBO();
            if (generalEbo == null || generalEbo.getId() <= 0 || !glIsBuffer(generalEbo.getId())) {
                logSkipOnce("ring IndexedVAO missing EBO (id={}, count={})", vboId, reportedCount);
                return null;
            }
            topology = Topology.TRIANGLES;
            uploadVertexCount = reportedCount;
        } else {
            topology = topology(drawMode);
            uploadVertexCount = Math.min(reportedCount, vboVertices);
            if (topology == null || uploadVertexCount <= 0 || uploadVertexCount % topology.verticesPerFace() != 0) {
                logSkipOnce("ring VBO unsupported topology (vao={}, mode={}, reported={}, vboVerts={})",
                        vao.getClass().getSimpleName(), drawMode, reportedCount, vboVertices);
                return null;
            }
        }

        var raw = MemoryUtil.memAlloc(bufferBytes);
        ByteBuffer rawIndices = null;
        try {
            glGetNamedBufferSubData(vboId, 0, raw);
            raw.position(0).limit(bufferBytes);
            raw.order(ByteOrder.LITTLE_ENDIAN);
            int indexBytes = 0;
            int indexDataSize = 0;
            if (generalEbo != null) {
                indexDataSize = generalEbo.getDataSize();
                indexBytes = reportedCount * indexDataSize;
                int eboSize = glGetNamedBufferParameteri(generalEbo.getId(), GL_BUFFER_SIZE);
                if (indexBytes <= 0 || indexBytes > eboSize || (indexDataSize != 2 && indexDataSize != 4)) {
                    logSkipOnce("ring EBO size mismatch (needed={}, eboSize={}, dataSize={})",
                            indexBytes, eboSize, indexDataSize);
                    return null;
                }
                rawIndices = MemoryUtil.memAlloc(indexBytes);
                glGetNamedBufferSubData(generalEbo.getId(), 0, rawIndices);
                rawIndices.position(0).limit(indexBytes);
                rawIndices.order(ByteOrder.LITTLE_ENDIAN);
            }
            var material = atlasMaterial;
            final ByteBuffer indices = rawIndices;
            final int elemSize = indexDataSize;
            final Topology uploadTopology = topology;
            final int finalCount = uploadVertexCount;
            var source = new MeshUploader.Source(finalCount, true, uploadTopology, output -> {
                if (indices != null) {
                    transcodeIndexedTriangles(raw, vboVertices, indices, finalCount, elemSize, layout, output);
                } else {
                    transcodeVbo(raw, finalCount, uploadTopology, layout, output);
                }
                return new MeshUploader.WrittenSurface(finalCount, material);
            });
            var upload = meshUploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX,
                    GodforgeScene::uploadDepthGeometry);
            var depth = upload.depthGeometry();
            int depthVertices = uploadTopology == Topology.QUADS ? QuadIndexBuffer.indexCount(finalCount) : finalCount;
            var uploaded = new RingMesh(vboId, reportedCount, upload.mesh(), depth.buffer(), depthVertices, depth.bounds());
            ringMeshes.put(vao, uploaded);
            RemixClient.LOG.info("RTX Remix uploaded Forge of the Gods ring mesh ({} {} vertices, mode={}, indexedQuads={}).",
                    finalCount, uploadTopology, drawMode, indexedQuads);
            return uploaded;
        } finally {
            if (rawIndices != null) MemoryUtil.memFree(rawIndices);
            MemoryUtil.memFree(raw);
        }
    }

    private void logSkipOnce(String message, Object... args) {
        if (!loggedRingSkip) {
            loggedRingSkip = true;
            RemixClient.LOG.warn("RTX Remix skipped Forge of the Gods ring: " + message, args);
        }
    }

    private void writeTransform(Part part, int originX, int originZ) {
        var pose = part.transform();
        var matrix = nativeTransform.matrix;
        matrix[0] = pose.m00();
        matrix[1] = pose.m10();
        matrix[2] = pose.m20();
        matrix[3] = pose.m30() + (part.originX() - originX);
        matrix[4] = pose.m01();
        matrix[5] = pose.m11();
        matrix[6] = pose.m21();
        matrix[7] = pose.m31();
        matrix[8] = pose.m02();
        matrix[9] = pose.m12();
        matrix[10] = pose.m22();
        matrix[11] = pose.m32() + (part.originZ() - originZ);
    }

    private static DepthGeometry uploadDepthGeometry(FloatBuffer positions) {
        var bounds = DepthBounds.read(positions);
        int buffer = glCreateBuffers();
        if (buffer == 0) throw new IllegalStateException("Unable to allocate Godforge ring depth geometry");
        try {
            glNamedBufferData(buffer, positions, GL_STATIC_DRAW);
            return new DepthGeometry(buffer, bounds);
        } catch (RuntimeException | LinkageError error) {
            try {
                glDeleteBuffers(buffer);
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    static Topology topology(int drawMode) {
        return switch (drawMode) {
            case GL_QUADS -> Topology.QUADS;
            case GL_TRIANGLES -> Topology.TRIANGLES;
            default -> null;
        };
    }

    static VertexLayout inspectLayout(VertexFormat format) {
        if (format == null) return null;
        var elements = format.getElements();
        var specs = new ArrayList<ElementSpec>(elements.size());
        for (var element : elements) {
            var usage = element.getUsage();
            var type = element.getType();
            var writer = element.getWriter();
            specs.add(new ElementSpec(
                    usage == null ? "" : usage.name(),
                    type == null ? "" : type.name(),
                    writer == null ? "" : writer.getClass().getSimpleName(),
                    element.getCount(),
                    element.getVertexBit(),
                    element.getByteSize()));
        }
        return inspectLayout(format.getVertexSize(), specs);
    }

    static VertexLayout inspectLayout(int stride, List<ElementSpec> elements) {
        if (stride <= 0 || elements == null) return null;
        int posOffset = -1;
        int uvOffset = -1;
        int colorOffset = -1;
        int normalOffset = -1;
        boolean normalFloat = false;
        int offset = 0;
        for (var element : elements) {
            String usage = element.usageName();
            String type = element.typeName();
            String writer = element.writerSimpleName();
            int count = element.count();
            int vertexBit = element.vertexBit();
            boolean generic = "GENERIC".equals(usage);
            if (("POSITION".equals(usage) || (generic && "PositionVertexAttributeWriter".equals(writer)))
                    && "FLOAT".equals(type) && count >= 3) {
                posOffset = offset;
            } else if (("PRIMARY_UV".equals(usage)
                    || (generic && ("TextureVertexAttributeWriter".equals(writer) || vertexBit == 1)))
                    && "FLOAT".equals(type) && count >= 2) {
                uvOffset = offset;
            } else if (("COLOR".equals(usage)
                    || (generic && ("ColorVertexAttributeWriter".equals(writer) || vertexBit == 2)))
                    && "UBYTE".equals(type) && count >= 4) {
                colorOffset = offset;
            } else if (("NORMAL".equals(usage)
                    || (generic && ("NormalVertexAttributeWriter".equals(writer) || vertexBit == 4)))
                    && count >= 3) {
                if ("BYTE".equals(type)) {
                    normalOffset = offset;
                    normalFloat = false;
                } else if ("FLOAT".equals(type)) {
                    normalOffset = offset;
                    normalFloat = true;
                }
            }
            offset += element.byteSize();
        }
        if (posOffset < 0 || uvOffset < 0 || offset > stride) return null;
        return new VertexLayout(stride, posOffset, uvOffset, colorOffset, normalOffset, normalFloat);
    }

    record ElementSpec(String usageName, String typeName, String writerSimpleName,
            int count, int vertexBit, int byteSize) {}

    /** Expands an indexed GL_TRIANGLES VBO/EBO pair into Remix {@link HardcodedVertex} layout. */
    static void transcodeIndexedTriangles(ByteBuffer rawVertices, int vboVertexCount, ByteBuffer rawIndices,
            int indexCount, int indexSize, VertexLayout layout, ByteBuffer output) {
        rawVertices.order(ByteOrder.LITTLE_ENDIAN);
        rawIndices.order(ByteOrder.LITTLE_ENDIAN);
        int stride = layout.stride();
        var positions = new Vector3f[] { new Vector3f(), new Vector3f(), new Vector3f() };
        var faceNormal = new Vector3f();
        var diagonal = new Vector3f();
        int[] idx = new int[3];
        for (int tri = 0; tri < indexCount; tri += 3) {
            for (int i = 0; i < 3; i++) {
                int vIdx = indexSize == 2
                        ? Short.toUnsignedInt(rawIndices.getShort((tri + i) * 2))
                        : rawIndices.getInt((tri + i) * 4);
                if (vIdx < 0 || vIdx >= vboVertexCount) vIdx = 0;
                idx[i] = vIdx;
                int posBase = vIdx * stride + layout.posOffset();
                positions[i].set(rawVertices.getFloat(posBase), rawVertices.getFloat(posBase + 4),
                        rawVertices.getFloat(posBase + 8));
            }
            positions[1].sub(positions[0], faceNormal);
            positions[2].sub(positions[0], diagonal);
            faceNormal.cross(diagonal);
            if (faceNormal.lengthSquared() > 1e-12f) faceNormal.normalize();
            else faceNormal.set(0f, 1f, 0f);
            for (int i = 0; i < 3; i++) {
                writeRemixVertex(rawVertices, idx[i] * stride, positions[i], faceNormal, layout, output);
            }
        }
        output.flip();
    }

    /** Transcodes a GTNHLib VBO byte buffer into Remix {@link HardcodedVertex} layout. */
    static void transcodeVbo(ByteBuffer raw, int vertexCount, Topology topology, VertexLayout layout, ByteBuffer output) {
        raw.order(ByteOrder.LITTLE_ENDIAN);
        int stride = layout.stride();
        int verticesPerFace = topology.verticesPerFace();
        var positions = new Vector3f[] { new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f() };
        var faceNormal = new Vector3f();
        var diagonal = new Vector3f();
        for (int faceStart = 0; faceStart < vertexCount; faceStart += verticesPerFace) {
            for (int i = 0; i < verticesPerFace; i++) {
                int posBase = (faceStart + i) * stride + layout.posOffset();
                positions[i].set(raw.getFloat(posBase), raw.getFloat(posBase + 4), raw.getFloat(posBase + 8));
            }
            if (verticesPerFace == 4) {
                positions[2].sub(positions[0], faceNormal);
                positions[3].sub(positions[1], diagonal);
            } else {
                positions[1].sub(positions[0], faceNormal);
                positions[2].sub(positions[0], diagonal);
            }
            faceNormal.cross(diagonal);
            if (faceNormal.lengthSquared() > 1e-12f) faceNormal.normalize();
            else faceNormal.set(0f, 1f, 0f);

            for (int i = 0; i < verticesPerFace; i++) {
                writeRemixVertex(raw, (faceStart + i) * stride, positions[i], faceNormal, layout, output);
            }
        }
        output.flip();
    }

    private static void writeRemixVertex(ByteBuffer raw, int vBase, Vector3f pos, Vector3f faceNormal,
            VertexLayout layout, ByteBuffer output) {
        float nx = faceNormal.x, ny = faceNormal.y, nz = faceNormal.z;
        if (layout.normalOffset() >= 0) {
            int nBase = vBase + layout.normalOffset();
            float rx, ry, rz;
            if (layout.normalFloat()) {
                rx = raw.getFloat(nBase);
                ry = raw.getFloat(nBase + 4);
                rz = raw.getFloat(nBase + 8);
            } else {
                rx = raw.get(nBase);
                ry = raw.get(nBase + 1);
                rz = raw.get(nBase + 2);
            }
            float lenSq = rx * rx + ry * ry + rz * rz;
            if (lenSq > 1e-8f) {
                float inv = 1f / (float) Math.sqrt(lenSq);
                nx = rx * inv;
                ny = ry * inv;
                nz = rz * inv;
            }
        }
        int uvBase = vBase + layout.uvOffset();
        float u = raw.getFloat(uvBase);
        float v = raw.getFloat(uvBase + 4);
        int argb = -1;
        if (layout.colorOffset() >= 0) {
            int rgba = raw.getInt(vBase + layout.colorOffset());
            // Convert little-endian RGBA bytes into Remix ARGB (opaque vertex alpha; opacity comes from atlas).
            argb = 0xff000000 | ((rgba & 0xff) << 16) | (rgba & 0xff00) | ((rgba >>> 16) & 0xff);
        }
        int start = output.position();
        output.putFloat(pos.x).putFloat(pos.y).putFloat(pos.z);
        output.putFloat(nx).putFloat(ny).putFloat(nz);
        output.putFloat(u).putFloat(v);
        output.putInt(argb);
        while (output.position() < start + HardcodedVertex.STRIDE) output.putInt(0);
    }

    static LightInfo describeStarLight(StarPlacement placement) {
        var light = placement.light();
        var sphere = LightInfoSphereEXT.builder()
                .position((float) (light.x() - placement.originX()), (float) light.y(),
                        (float) (light.z() - placement.originZ()))
                .radius(light.radius())
                .build();
        return LightInfo.builder()
                .radiance(light.red(), light.green(), light.blue())
                .sphereExt(sphere)
                .build();
    }

    static float srgbToLinear(float c) {
        if (!Float.isFinite(c) || c <= 0f) return 0f;
        if (c >= 1f) return 1f;
        return (float) Math.pow(c, 2.2);
    }

    private static float quantize(float value, float steps) {
        return Math.round(value * steps) / steps;
    }

    private static float parseFloatProperty(String name, float fallback) {
        String value = System.getProperty(name);
        if (value == null || value.isEmpty()) return fallback;
        try {
            float parsed = Float.parseFloat(value);
            return Float.isFinite(parsed) && parsed >= 0f ? parsed : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    record VertexLayout(int stride, int posOffset, int uvOffset, int colorOffset, int normalOffset, boolean normalFloat) {}
    record StarLight(double x, double y, double z, float radius, float red, float green, float blue) {}
    record StarPlacement(StarLight light, int originX, int originZ) {}
    private record DepthGeometry(int buffer, DepthBounds bounds) {}
    private record RingMesh(int sourceVboId, int sourceVertexCount, RemixMeshStore.Mesh nativeMesh,
                            int depthBuffer, int depthVertices, DepthBounds bounds) {}
    private record Part(TileEntity tile, int slot, RingMesh mesh, Matrix4f transform, int originX, int originZ) {}

    private static final class StarAccessor {
        private final MethodHandle getRingCount;
        private final MethodHandle getStarRadius;
        private final MethodHandle getColorR;
        private final MethodHandle getColorG;
        private final MethodHandle getColorB;

        private StarAccessor(MethodHandle getRingCount, MethodHandle getStarRadius,
                MethodHandle getColorR, MethodHandle getColorG, MethodHandle getColorB) {
            this.getRingCount = getRingCount;
            this.getStarRadius = getStarRadius;
            this.getColorR = getColorR;
            this.getColorG = getColorG;
            this.getColorB = getColorB;
        }

        static StarAccessor resolve(Class<?> type) {
            try {
                var lookup = MethodHandles.publicLookup();
                var ringCount = lookup.findVirtual(type, "getRingCount", MethodType.methodType(int.class));
                var starRadius = lookup.findVirtual(type, "getStarRadius", MethodType.methodType(float.class));
                var colorR = lookup.findVirtual(type, "getColorR", MethodType.methodType(float.class));
                var colorG = lookup.findVirtual(type, "getColorG", MethodType.methodType(float.class));
                var colorB = lookup.findVirtual(type, "getColorB", MethodType.methodType(float.class));
                return new StarAccessor(ringCount, starRadius, colorR, colorG, colorB);
            } catch (ReflectiveOperationException | IllegalAccessError ignored) {
                return null;
            }
        }

        int ringCount(Object tile) throws Throwable { return (int) getRingCount.invoke(tile); }
        float starRadius(Object tile) throws Throwable { return (float) getStarRadius.invoke(tile); }
        float colorR(Object tile) throws Throwable { return (float) getColorR.invoke(tile); }
        float colorG(Object tile) throws Throwable { return (float) getColorG.invoke(tile); }
        float colorB(Object tile) throws Throwable { return (float) getColorB.invoke(tile); }
    }
}
