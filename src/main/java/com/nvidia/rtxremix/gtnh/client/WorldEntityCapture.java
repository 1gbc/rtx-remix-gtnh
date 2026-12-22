package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;

import com.gtnewhorizons.angelica.glsm.GLStateManager;
import com.gtnewhorizons.angelica.glsm.GLSMEnable;
import com.gtnewhorizons.angelica.glsm.GLSMQueries;
import com.gtnewhorizons.angelica.glsm.GLSMTextures;
import com.gtnewhorizon.gtnhlib.client.renderer.TessellatorManager;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import com.nvidia.rtxremix.gtnh.client.LegacyEntityVertices.Primitive;
import com.nvidia.rtxremix.core.RemixEntitySubmitter;
import com.nvidia.rtxremix.core.RemixEntitySubmitter.SurfaceBinding;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.gtnh.mixin.ModelBoxAccessor;
import com.nvidia.rtxremix.gtnh.mixin.TessellatorAccessor;
import com.nvidia.rtxremix.gtnh.terrain.TerrainVertexFormat;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelBox;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntToLongFunction;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST_FUNC;
import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST_REF;
import static org.lwjgl.opengl.GL11.GL_CURRENT_COLOR;
import static org.lwjgl.opengl.GL11.GL_LIST_INDEX;
import static org.lwjgl.opengl.GL11.GL_POLYGON_OFFSET_FILL;
import static org.lwjgl.opengl.GL11.GL_STENCIL_TEST;
import static org.lwjgl.opengl.GL45C.*;

/** Adapts ordinary Minecraft model draws to the shared entity scene. */
@Lwjgl3Aware
final class WorldEntityCapture {
    enum BatchCapture { NONE, DEPTH_WRITING, BLENDED }

    private static final int MAX_TEXTURES = 256;
    private static final int MAX_MATERIALS = 512;
    private static final int MAX_TEXTURE_BYTES = 64 * 1024 * 1024;
    private static final int MAX_ITEM_ATLAS_BYTES = 64 * 1024 * 1024;
    private static final AtomicLong NEXT_HASH = new AtomicLong(1L << 54);
    private final RendererScene scene;
    private final EarlyEntityProbe earlyProbe;
    private final boolean captureBlended;
    private final IntToLongFunction blockAtlasAlbedo;
    private final RemixEntitySubmitter<Surface> submitter;
    private final LegacyEntityVertices.BatchCache batches = new LegacyEntityVertices.BatchCache();
    private final Map<ModelRenderer, ModelGeometry> models = new WeakHashMap<>();
    private final Map<Integer, Texture> textures = new HashMap<>();
    private final Map<Surface, SurfaceBinding> materials = new HashMap<>();
    private final Map<EntitySurface, InstanceInfoBlendEXT> blends = new HashMap<>();
    private final Matrix4f partToClip = new Matrix4f();
    private int textureBytes;
    private int itemAtlasSource;
    private long itemAtlas;
    private int blendedParts;
    private int cachedTesrParts;
    private int instancedTemplateParts;
    private final Object viewModelOwner = new Object();
    private int viewModelParts;
    private boolean loggedSubmission;
    private final Runnable countCachedTesrPart = () -> cachedTesrParts++;
    private final Runnable countInstancedTemplatePart = () -> instancedTemplateParts++;

    WorldEntityCapture(MeshUploader uploader, RendererScene scene, boolean captureBlended, IntToLongFunction blockAtlasAlbedo,
            EarlyEntityProbe earlyProbe) {
        this.earlyProbe = earlyProbe;
        this.scene = scene;
        this.captureBlended = captureBlended;
        this.blockAtlasAlbedo = blockAtlasAlbedo;
        submitter = scene.attachEntities(uploader, new RemixEntitySubmitter.DepthHost<>() {
            @Override
            public boolean includeInDepth(Surface surface) {
                return !surface.state().blended();
            }

            @Override
            public Object uploadDepth(FloatBuffer positions) {
                return uploadDepthGeometry(positions);
            }

            @Override
            public void releaseDepth(Object depth) {
                releaseDepthGeometry(depth);
            }
        });
    }

    boolean captureModel(Object owner, ModelRenderer model, float scale, WorldCamera source, SceneCamera camera,
            boolean allowDepthOnly) {
        if (model.cubeList.isEmpty() || !submitter.hasCaptureRoom()) return false;
        boolean angelica = RemixClient.angelicaLoaded();
        if (angelica ? GLStateManager.isRecordingDisplayList() : glGetInteger(GL_LIST_INDEX) != 0) return false;
        var surface = currentSurface();
        if (surface == null) return false;
        var modelGeom = cachedModelGeometry(model, scale);
        if (modelGeom.geometry == null) return false;
        int color = currentColor(angelica);
        var vertices = modelGeom.tinted(color);
        if (angelica) {
            var matrix = GLSMTextures.getTextures().getTextureUnitMatrix(0);
            if (matrix != null && (matrix.properties() & Matrix4fc.PROPERTY_IDENTITY) == 0) {
                vertices = vertices.withTextureTransform(matrix);
                if (vertices == null) return false;
            }
        }
        if (!capturePart(owner, surface, vertices, source, camera, null)) return false;
        return allowDepthOnly && angelica && canDepthOnlyModelPart(owner, surface, vertices);
    }

    private boolean canDepthOnlyModelPart(Object owner, Surface surface, CapturedEntityGeometry vertices) {
        if (!isOwnedDepthOnly(owner, surface, vertices)) return false;
        if (GLSMEnable.glIsEnabled(GL_STENCIL_TEST) || GLSMEnable.glIsEnabled(GL_POLYGON_OFFSET_FILL)) return false;
        Matrix4fc texMatrix = GLSMTextures.getTextures().getTextureUnitMatrix(0);
        if (texMatrix != null && (texMatrix.properties() & Matrix4fc.PROPERTY_IDENTITY) == 0) return false;
        int alphaRef = surface.state().alphaReference();
        if (alphaRef >= 0 && Math.abs(GLSMQueries.glGetFloat(GL_ALPHA_TEST_REF) - 0.1f) >= 1.0e-4f) return false;
        return true;
    }

    BatchCapture captureTessellator(Object owner, TessellatorAccessor batch, WorldCamera source, SceneCamera camera,
            Runnable onPublished) {
        if (!submitter.hasCaptureRoom() || !batch.remixGtnh$isDrawing() || !batch.remixGtnh$hasTexture()
                || batch.remixGtnh$usedInts() == 0) return BatchCapture.NONE;
        var primitive = Primitive.of(batch.remixGtnh$primitive());
        if (primitive == null) return BatchCapture.NONE;
        // Building a display list or GTNHLib template can call draw without emitting a host draw.
        boolean angelica = RemixClient.angelicaLoaded();
        boolean recording = angelica ? GLStateManager.isRecordingDisplayList()
                || TessellatorManager.shouldInterceptDraw((Tessellator) batch) : glGetInteger(GL_LIST_INDEX) != 0;
        if (recording) return BatchCapture.NONE;
        var surface = currentSurface();
        if (surface == null) return BatchCapture.NONE;
        boolean blended = surface.state().blended();
        boolean hasColor = batch.remixGtnh$hasColor();
        int currentColor = hasColor ? -1 : currentColor(angelica);
        Matrix4fc matrix = angelica ? GLSMTextures.getTextures().getTextureUnitMatrix(0) : null;
        if (matrix != null && (matrix.properties() & Matrix4fc.PROPERTY_IDENTITY) != 0) matrix = null;
        var vertices = batches.read(batch.remixGtnh$vertices(), batch.remixGtnh$usedInts(),
                hasColor, batch.remixGtnh$hasNormals(), primitive, currentColor, matrix);
        if (vertices == null || !capturePart(owner, surface, vertices, source, camera,
                blended ? null : onPublished)) return BatchCapture.NONE;
        return blended ? BatchCapture.BLENDED : BatchCapture.DEPTH_WRITING;
    }

    private boolean capturePart(Object owner, Surface surface, CapturedEntityGeometry geometry, WorldCamera source,
            SceneCamera camera, Runnable onPublished) {
        boolean viewModel = owner == viewModelOwner;
        boolean blended = surface.state().blended();
        var pose = viewModel ? source.currentViewModelToScene(camera) : source.currentModelToScene(camera);
        if (earlyProbe != null) earlyProbe.observe(owner, pose, geometry, surface.texture(), surface.state());
        Runnable receipt = viewModel || blended ? () -> {
            if (viewModel) viewModelParts++;
            if (blended) blendedParts++;
            if (onPublished != null) onPublished.run();
        } : onPublished;
        return submitter.capture(owner, surface, geometry, pose, camera.originX(), camera.originZ(),
                viewModel ? InstanceCategoryBit.VIEW_MODEL : 0, receipt);
    }

    boolean captureEarlyPart(Object owner, int texture, CapturedEntityGeometry geometry, Matrix4fc pose,
            SceneCamera camera) {
        return submitter.capture(owner, new Surface(texture, null, new EntitySurface(26, false)), geometry,
                pose, camera.originX(), camera.originZ());
    }

    boolean acceptsTemplate(boolean blended) {
        return (!blended || captureBlended) && submitter.hasCaptureRoom();
    }

    boolean captureTemplate(Object owner, ResourceLocation texture, EntitySurface state,
            CapturedEntityGeometry geometry, WorldCamera source, SceneCamera camera, boolean tesr,
            boolean allowDepthOnly) {
        var surface = new Surface(0, texture, state);
        if (!capturePart(owner, surface, geometry, source, camera,
                tesr ? countCachedTesrPart : countInstancedTemplatePart)) return false;
        return allowDepthOnly && isOwnedDepthOnly(owner, surface, geometry);
    }

    boolean canDepthOnlyTemplate(Object owner, ResourceLocation texture, EntitySurface state,
            CapturedEntityGeometry geometry) {
        var surface = new Surface(0, texture, state);
        return submitter.hasCaptureRoom(geometry.vertexCount()) && isOwnedDepthOnly(owner, surface, geometry);
    }

    private boolean isOwnedDepthOnly(Object owner, Surface surface, CapturedEntityGeometry geometry) {
        return owner != viewModelOwner && !surface.state().blended()
                && isPresent(owner, Minecraft.getMinecraft().theWorld)
                && submitter.hasResidentDepthMesh(surface, geometry);
    }

    private Surface currentSurface() {
        boolean angelica = RemixClient.angelicaLoaded();
        int activeTexture = integerState(angelica, GL_ACTIVE_TEXTURE);
        if (activeTexture != GL_TEXTURE0) return null;
        int texture = angelica ? GLSMTextures.getBoundTextureForServerState(0) : glGetInteger(GL_TEXTURE_BINDING_2D);
        if (texture <= 0) return null;
        boolean textured = angelica ? GLSMEnable.glIsEnabled(GL_TEXTURE_2D) : glIsEnabled(GL_TEXTURE_2D);
        boolean blended = angelica ? GLSMEnable.glIsEnabled(GL_BLEND) : glIsEnabled(GL_BLEND);
        boolean depthTest = angelica ? GLSMEnable.glIsEnabled(GL_DEPTH_TEST) : glIsEnabled(GL_DEPTH_TEST);
        boolean writesDepth = angelica ? GLSMQueries.glGetBoolean(GL_DEPTH_WRITEMASK) : glGetBoolean(GL_DEPTH_WRITEMASK);
        int depthFunc = integerState(angelica, GL_DEPTH_FUNC);
        if (!textured || !depthTest || (depthFunc != GL_LESS && depthFunc != GL_LEQUAL)) return null;
        if (blended) {
            if (!captureBlended || (angelica ? GLSMEnable.glIsEnabled(GL_STENCIL_TEST) : glIsEnabled(GL_STENCIL_TEST))
                    || !supportsAlphaBlend(integerState(angelica, GL_BLEND_SRC_RGB), integerState(angelica, GL_BLEND_DST_RGB),
                            integerState(angelica, GL_BLEND_EQUATION_RGB), integerState(angelica, GL_BLEND_SRC_ALPHA),
                            integerState(angelica, GL_BLEND_DST_ALPHA), integerState(angelica, GL_BLEND_EQUATION_ALPHA))) return null;
        } else if (!writesDepth) {
            return null;
        }
        boolean alphaTest = angelica ? GLSMEnable.glIsEnabled(GL_ALPHA_TEST) : glIsEnabled(GL_ALPHA_TEST);
        int function = alphaTest ? integerState(angelica, GL_ALPHA_TEST_FUNC) : GL_ALWAYS;
        if (function == GL_ALWAYS) return new Surface(texture, null, new EntitySurface(-1, blended));
        if (function != GL_GREATER) return null;
        float reference = angelica ? GLSMQueries.glGetFloat(GL_ALPHA_TEST_REF) : glGetFloat(GL_ALPHA_TEST_REF);
        return new Surface(texture, null, new EntitySurface(Math.round(reference * 255), blended));
    }

    static boolean supportsAlphaBlend(int srcRgb, int dstRgb, int rgbEquation,
            int srcAlpha, int dstAlpha, int alphaEquation) {
        if (srcRgb != GL_SRC_ALPHA || dstRgb != GL_ONE_MINUS_SRC_ALPHA
                || rgbEquation != GL_FUNC_ADD || alphaEquation != GL_FUNC_ADD) return false;
        return (srcAlpha == GL_SRC_ALPHA && dstAlpha == GL_ONE_MINUS_SRC_ALPHA)
                || (srcAlpha == GL_ONE && (dstAlpha == GL_ZERO || dstAlpha == GL_ONE_MINUS_SRC_ALPHA));
    }

    private static int integerState(boolean angelica, int name) {
        return angelica ? GLSMQueries.glGetInteger(name) : glGetInteger(name);
    }

    static int currentColor(boolean angelica) {
        try (var stack = MemoryStack.stackPush()) {
            var color = stack.mallocFloat(4);
            if (angelica) GLSMQueries.glGetFloat(GL_CURRENT_COLOR, color);
            else glGetFloatv(GL_CURRENT_COLOR, color);
            return colorByte(color.get(3)) << 24 | colorByte(color.get(0)) << 16
                    | colorByte(color.get(1)) << 8 | colorByte(color.get(2));
        }
    }

    static int currentColorAbgr(boolean angelica) {
        try (var stack = MemoryStack.stackPush()) {
            var color = stack.mallocFloat(4);
            if (angelica) GLSMQueries.glGetFloat(GL_CURRENT_COLOR, color);
            else glGetFloatv(GL_CURRENT_COLOR, color);
            return colorByte(color.get(3)) << 24 | colorByte(color.get(2)) << 16
                    | colorByte(color.get(1)) << 8 | colorByte(color.get(0));
        }
    }

    static int colorByte(float value) {
        return Math.round(255f * Math.max(0f, Math.min(1f, value)));
    }

    CapturedEntityGeometry modelGeometry(ModelRenderer model, float scale) {
        return cachedModelGeometry(model, scale).geometry;
    }

    private ModelGeometry cachedModelGeometry(ModelRenderer model, float scale) {
        var geometry = models.get(model);
        if (geometry == null || !geometry.matches(model, scale)) {
            geometry = new ModelGeometry(model, scale, readModel(model, scale));
            models.put(model, geometry);
        }
        return geometry;
    }

    private static CapturedEntityGeometry readModel(ModelRenderer model, float scale) {
        int boxes = model.cubeList.size();
        if (boxes > CapturedEntityGeometry.MAX_VERTICES / 24) return null;
        var input = ByteBuffer.allocate(boxes * 24 * 32).order(ByteOrder.LITTLE_ENDIAN);
        for (Object item : model.cubeList) {
            // Custom ModelBox subclasses can emit different geometry than their inherited quads.
            if (item == null || item.getClass() != ModelBox.class) return null;
            for (var quad : ((ModelBoxAccessor) item).remixGtnh$quads()) {
                if (quad.vertexPositions.length != 4 || input.remaining() < 4 * 32) return null;
                for (var vertex : quad.vertexPositions) {
                    var pos = vertex.vector3D;
                    input.putFloat((float) pos.xCoord * scale).putFloat((float) pos.yCoord * scale)
                            .putFloat((float) pos.zCoord * scale);
                    input.putFloat(vertex.texturePositionX).putFloat(vertex.texturePositionY).putInt(-1).putLong(0);
                }
            }
        }
        if (input.position() == 0) return null;
        byte[] outputBytes = new byte[input.position() / 32 * HardcodedVertex.STRIDE];
        var output = ByteBuffer.wrap(outputBytes).order(ByteOrder.nativeOrder());
        TerrainVertexFormat.FORGE.transcode(input.flip(), output);
        return CapturedEntityGeometry.adopt(outputBytes, Topology.QUADS);
    }

    int publish(World world, SceneCamera camera) {
        resetPartCounts();
        int parts = submitter.publish(owner -> owner == viewModelOwner || isPresent(owner, world), this::bindSurface,
                camera.originX(), camera.originZ());
        if (parts != 0 && !loggedSubmission) {
            RemixClient.LOG.info("RTX Remix submitted {} world entity parts ({} depth parts).",
                    parts, submitter.submittedDepth().size());
            loggedSubmission = true;
        }
        return parts;
    }

    void collectSubmittedDepth(GeometryDepthMask.ShapeBatch shapes, SceneCamera camera) {
        var parts = submitter.submittedDepth();
        for (int i = 0, count = parts.size(); i < count; i++) {
            var part = parts.get(i);
            var mesh = (DepthMesh) part.geometry();
            camera.modelToRaster(part.pose(), part.originX(), part.originZ(), partToClip);
            if (GeometryDepthMask.boxInClipFrustum(partToClip, mesh.bounds())) {
                shapes.add(mesh, mesh.buffer(), mesh.vertices(), partToClip);
            }
        }
    }

    private static DepthMesh uploadDepthGeometry(FloatBuffer positions) {
        var bounds = DepthBounds.read(positions);
        int buffer = glCreateBuffers();
        if (buffer == 0) throw new IllegalStateException("Unable to allocate entity depth geometry");
        try {
            glNamedBufferData(buffer, positions, GL_STATIC_DRAW);
            return new DepthMesh(buffer, positions.remaining() / 3, bounds);
        } catch (RuntimeException | LinkageError error) {
            try {
                glDeleteBuffers(buffer);
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    private static void releaseDepthGeometry(Object depth) {
        if (depth instanceof DepthMesh mesh && mesh.buffer() != 0) glDeleteBuffers(mesh.buffer());
    }

    int blendedParts() { return blendedParts; }
    int cachedTesrParts() { return cachedTesrParts; }
    int instancedTemplateParts() { return instancedTemplateParts; }
    int viewModelParts() { return viewModelParts; }
    Object viewModelOwner() { return viewModelOwner; }

    private static boolean isPresent(Object owner, World world) {
        if (owner instanceof Entity entity) {
            return entity.worldObj == world && !entity.isDead && world.getEntityByID(entity.getEntityId()) == entity;
        }
        if (owner instanceof TileEntity tile) {
            return tile.getWorldObj() == world && !tile.isInvalid() && world.blockExists(tile.xCoord, tile.yCoord, tile.zCoord)
                    && world.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord) == tile;
        }
        return false;
    }

    private SurfaceBinding bindSurface(Surface surface) {
        int textureId = surface.texture();
        if (surface.name() != null) {
            // Angelica may first load the named texture when the queued layer is flushed.
            var hostTexture = Minecraft.getMinecraft().getTextureManager().getTexture(surface.name());
            if (hostTexture == null) return null;
            textureId = hostTexture.getGlTextureId();
        }
        if (!glIsTexture(textureId)) return null;
        var resolved = new Surface(textureId, null, surface.state());
        var existing = materials.get(resolved);
        if (existing != null) return existing;
        if (materials.size() >= MAX_MATERIALS) return null;
        long albedo = blockAtlasAlbedo.applyAsLong(textureId);
        if (albedo == 0) {
            // The block atlas is uploaded and updated by terrain even when an entity is its first user this frame.
            var game = Minecraft.getMinecraft();
            if (game.getTextureMapBlocks().getGlTextureId() == textureId) return null;
            var hostItemAtlas = game.getTextureManager().getTexture(TextureMap.locationItemsTexture);
            if (hostItemAtlas != null && hostItemAtlas.getGlTextureId() == textureId) {
                albedo = itemAtlasAlbedo(textureId);
            } else {
                var texture = textures.computeIfAbsent(textureId, this::uploadTexture);
                if (texture != null) albedo = texture.handle();
            }
            if (albedo == 0) return null;
        }
        var blend = blends.computeIfAbsent(surface.state(), WorldEntityCapture::allocateBlend);
        var material = scene.entityMaterials().create(surface.state().material(NEXT_HASH.getAndIncrement(), albedo));
        var binding = new SurfaceBinding(material, blend.nativePtr);
        materials.put(resolved, binding);
        return binding;
    }

    private static InstanceInfoBlendEXT allocateBlend(EntitySurface state) {
        var blend = state.instanceBlend();
        if (blend.allocNative(0) == 0) throw new IllegalStateException("Unable to allocate entity surface state");
        return blend;
    }

    private Texture uploadTexture(int glTexture) {
        int width = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_HEIGHT);
        if (width <= 0 || height <= 0 || width > 2048 || height > 2048 || textures.size() >= MAX_TEXTURES) return null;
        int bytes = width * height * 4;
        if (bytes > MAX_TEXTURE_BYTES - textureBytes) return null;
        long handle = uploadTexture(glTexture, width, height, bytes);
        textureBytes += bytes;
        return new Texture(handle, bytes);
    }

    private long itemAtlasAlbedo(int glTexture) {
        if (itemAtlasSource != 0) return itemAtlasSource == glTexture ? itemAtlas : 0;
        itemAtlasSource = glTexture;
        int width = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_WIDTH);
        int height = glGetTextureLevelParameteri(glTexture, 0, GL_TEXTURE_HEIGHT);
        int bytes = itemAtlasBytes(width, height);
        if (bytes == 0) return 0;
        try {
            itemAtlas = uploadTexture(glTexture, width, height, bytes);
        } catch (RuntimeException | LinkageError error) {
            RemixClient.LOG.warn("RTX Remix cannot import the item atlas ({}×{}).", width, height, error);
        }
        return itemAtlas;
    }

    static int itemAtlasBytes(int width, int height) {
        if (width <= 0 || height <= 0 || width > MAX_ITEM_ATLAS_BYTES / 4 / height) return 0;
        return width * height * 4;
    }

    boolean usesItemAtlas() { return itemAtlasSource != 0; }

    private long uploadTexture(int glTexture, int width, int height, int bytes) {
        int packBuffer = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        int alignment = glGetInteger(GL_PACK_ALIGNMENT);
        int rowLength = glGetInteger(GL_PACK_ROW_LENGTH);
        int skipRows = glGetInteger(GL_PACK_SKIP_ROWS);
        int skipPixels = glGetInteger(GL_PACK_SKIP_PIXELS);
        var pixels = MemoryUtil.memAlloc(bytes);
        try {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
            glPixelStorei(GL_PACK_ALIGNMENT, 1);
            glPixelStorei(GL_PACK_ROW_LENGTH, 0);
            glPixelStorei(GL_PACK_SKIP_ROWS, 0);
            glPixelStorei(GL_PACK_SKIP_PIXELS, 0);
            glGetTextureImage(glTexture, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
            int albedoFormat = RemixClient.angelicaLoaded() ? TextureFormat.RGBA8_UNORM : TextureFormat.RGBA8_SRGB;
            return scene.textures().createFromMemory(TextureFromMemoryInfo.builder().hash(NEXT_HASH.getAndIncrement())
                    .size(width, height).format(albedoFormat).purpose(TexturePurpose.COLOR).pixelData(pixels).build());
        } finally {
            glPixelStorei(GL_PACK_ALIGNMENT, alignment);
            glPixelStorei(GL_PACK_ROW_LENGTH, rowLength);
            glPixelStorei(GL_PACK_SKIP_ROWS, skipRows);
            glPixelStorei(GL_PACK_SKIP_PIXELS, skipPixels);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuffer);
            MemoryUtil.memFree(pixels);
        }
    }

    void discardCapture() { submitter.discardCapture(); }
    void clearWorld() {
        resetPartCounts();
        submitter.clearWorld();
    }

    private void resetPartCounts() {
        blendedParts = 0;
        cachedTesrParts = 0;
        instancedTemplateParts = 0;
        viewModelParts = 0;
    }

    void releaseTextures() {
        materials.clear();
        models.clear();
        batches.clear();
        var releases = textures.entrySet().stream().map(entry -> (Runnable) () -> {
            scene.textures().destroy(entry.getValue().handle());
            textureBytes -= entry.getValue().bytes();
            textures.remove(entry.getKey());
        }).toArray(Runnable[]::new);
        SceneCleanup.runAll(() -> SceneCleanup.runAll(releases), () -> {
            if (itemAtlas != 0) scene.textures().destroy(itemAtlas);
            itemAtlas = 0;
            itemAtlasSource = 0;
        }, () -> {
            blends.values().forEach(InstanceInfoBlendEXT::freeNative);
            blends.clear();
        });
    }

    private record Surface(int texture, ResourceLocation name, EntitySurface state) {}
    private record Texture(long handle, int bytes) {}
    private static final class ModelGeometry {
        final float scale;
        final CapturedEntityGeometry geometry;
        private int lastTintColor = -1;
        private CapturedEntityGeometry lastTinted;

        private final Object[] boxes;

        ModelGeometry(ModelRenderer model, float scale, CapturedEntityGeometry geometry) {
            this.scale = scale;
            this.geometry = geometry;
            boxes = geometry == null ? null : model.cubeList.toArray();
        }

        boolean matches(ModelRenderer model, float scale) {
            if (boxes == null || this.scale != scale || boxes.length != model.cubeList.size()) return false;
            // Equipment renderers can replace a box without changing the ModelRenderer or scale.
            for (int i = 0; i < boxes.length; i++) if (model.cubeList.get(i) != boxes[i]) return false;
            return true;
        }

        CapturedEntityGeometry tinted(int color) {
            if (color == -1) return geometry;
            if (lastTinted != null && lastTintColor == color) return lastTinted;
            lastTintColor = color;
            lastTinted = geometry.withUniformColor(color);
            return lastTinted;
        }
    }
    private record DepthMesh(int buffer, int vertices, DepthBounds bounds) {}
}
