package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.api.tesr.TesrMaterial;
import com.gtnewhorizons.angelica.glsm.GLSMEnable;
import com.gtnewhorizons.angelica.glsm.GLSMTextures;
import com.gtnewhorizons.angelica.rendering.tesr.TemplateBuffer;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import com.nvidia.rtxremix.core.SceneCamera;
import net.minecraft.util.ResourceLocation;
import org.joml.Matrix4fc;

import java.util.IdentityHashMap;
import java.util.WeakHashMap;

import static com.nvidia.rtxremix.gtnh.client.WorldEntityCapture.colorByte;
import static org.lwjgl.opengl.GL11.GL_POLYGON_OFFSET_FILL;
import static org.lwjgl.opengl.GL11.GL_STENCIL_TEST;

/** Imports Angelica's queued geometry while the owner and the original draw state are active. */
final class AngelicaTemplateCapture {
    private static final int MAX_TEMPLATE_COPIES = 128;
    private static final int MAX_DEPTH_ONLY_MATERIALS = 256;
    private static final IdentityHashMap<TesrMaterial, TesrMaterial> DEPTH_ONLY_MATERIALS = new IdentityHashMap<>();
    private final WeakHashMap<TemplateBuffer, TintedTemplate> templates = new WeakHashMap<>();
    private final WorldEntityCapture entities;
    private final WorldCamera source;
    private final SceneCamera camera;

    AngelicaTemplateCapture(WorldEntityCapture entities, WorldCamera source, SceneCamera camera) {
        this.entities = entities;
        this.source = source;
        this.camera = camera;
    }

    Object capture(Object owner, Object hostTemplate, ResourceLocation texture, Object hostMaterial,
            boolean usesTextureMatrix, boolean tesr, boolean allowDepthOnly) {
        if (!(hostTemplate instanceof TemplateBuffer template) || !(hostMaterial instanceof TesrMaterial material)
                || texture == null || material.special() != TesrMaterial.SpecialRender.NONE || material.shader() != null
                || material.isDepthEqual() || material.isDepthOnly()) return hostMaterial;
        boolean blended = material.transparency() == TesrMaterial.Transparency.TRANSLUCENT;
        if (!blended && (material.transparency() != TesrMaterial.Transparency.OPAQUE || material.isNoDepthWrite())) {
            return hostMaterial;
        }
        if (!entities.acceptsTemplate(blended) || GLSMEnable.glIsEnabled(GL_STENCIL_TEST)
                || GLSMEnable.glIsEnabled(GL_POLYGON_OFFSET_FILL)) return hostMaterial;
        var topology = WorldEntityCapture.topology(template.drawMode);
        if (topology == null || !Float.isFinite(material.cutoutAlpha())) return hostMaterial;

        int tint = material.hasColor()
                ? colorByte(material.colorAlpha()) << 24 | colorByte(material.colorBlue()) << 16
                        | colorByte(material.colorGreen()) << 8 | colorByte(material.colorRed())
                : WorldEntityCapture.currentColorAbgr(true);
        Matrix4fc matrix = usesTextureMatrix ? GLSMTextures.getTextures().getTextureUnitMatrix(0) : null;
        if (matrix != null && (matrix.properties() & Matrix4fc.PROPERTY_IDENTITY) != 0) matrix = null;
        var geometry = geometry(template, topology, tint, matrix);
        if (geometry == null) return hostMaterial;
        var surface = new EntitySurface(material.cutoutAlpha() > 0f ? colorByte(material.cutoutAlpha()) : -1, blended);
        boolean depthOnly = entities.captureTemplate(owner, texture, surface, geometry, source, camera, tesr,
                allowDepthOnly && !blended && matrix == null && canUseDepthOnly(material));
        return depthOnly ? toDepthOnlyMaterial(material) : hostMaterial;
    }

    Object prepareDepthOnlyMaterial(Object owner, Object hostTemplate, ResourceLocation texture, Object hostMaterial) {
        if (!(hostTemplate instanceof TemplateBuffer template) || !(hostMaterial instanceof TesrMaterial material)
                || texture == null || !canUseDepthOnly(material)) return hostMaterial;
        if (!entities.acceptsTemplate(false) || GLSMEnable.glIsEnabled(GL_STENCIL_TEST)
                || GLSMEnable.glIsEnabled(GL_POLYGON_OFFSET_FILL)) return hostMaterial;
        var topology = WorldEntityCapture.topology(template.drawMode);
        if (topology == null) return hostMaterial;
        Matrix4fc matrix = GLSMTextures.getTextures().getTextureUnitMatrix(0);
        if (matrix != null && (matrix.properties() & Matrix4fc.PROPERTY_IDENTITY) == 0) return hostMaterial;

        int tint = material.hasColor()
                ? colorByte(material.colorAlpha()) << 24 | colorByte(material.colorBlue()) << 16
                        | colorByte(material.colorGreen()) << 8 | colorByte(material.colorRed())
                : WorldEntityCapture.currentColorAbgr(true);
        var geometry = geometry(template, topology, tint, null);
        if (geometry == null) return hostMaterial;
        var surface = new EntitySurface(material.cutoutAlpha() > 0f ? colorByte(material.cutoutAlpha()) : -1, false);
        return entities.canDepthOnlyTemplate(owner, texture, surface, geometry) ? toDepthOnlyMaterial(material) : hostMaterial;
    }

    static boolean canUseDepthOnly(TesrMaterial material) {
        return material != null && canUseDepthOnly(
                material.isDepthOnly(),
                material.isNoDepthWrite(),
                material.isDepthEqual(),
                material.transparency() == TesrMaterial.Transparency.OPAQUE,
                material.special() == TesrMaterial.SpecialRender.NONE,
                material.shader() == null,
                material.cutoutAlpha());
    }

    static boolean canUseDepthOnly(boolean depthOnly, boolean noDepthWrite, boolean depthEqual,
            boolean opaque, boolean noSpecial, boolean noShader, float cutoutAlpha) {
        return !depthOnly && !noDepthWrite && !depthEqual && opaque && noSpecial && noShader
                && Float.isFinite(cutoutAlpha);
    }

    static Object toDepthOnlyMaterial(Object hostMaterial) {
        if (!(hostMaterial instanceof TesrMaterial material) || !canUseDepthOnly(material)) return hostMaterial;
        var cached = DEPTH_ONLY_MATERIALS.get(material);
        if (cached != null) return cached;
        var builder = TesrMaterial.builder().depthOnly();
        if (material.hasColor()) {
            builder.color(material.colorRed(), material.colorGreen(), material.colorBlue(), material.colorAlpha());
        }
        if (material.hasLightmap()) builder.lightmap(material.lightmapX(), material.lightmapY());
        if (material.isNoCull()) builder.noCull();
        if (material.isUnlit()) builder.unlit();
        if (material.isStream()) builder.stream();
        if (material.cutoutAlpha() > 0f) builder.cutout(material.cutoutAlpha());
        if (material.isUnfilteredAtlas()) builder.unfilteredAtlas();
        var depthOnly = builder.build();
        if (DEPTH_ONLY_MATERIALS.size() < MAX_DEPTH_ONLY_MATERIALS) DEPTH_ONLY_MATERIALS.put(material, depthOnly);
        return depthOnly;
    }

    private CapturedEntityGeometry geometry(TemplateBuffer template, Topology topology, int tint,
            Matrix4fc textureMatrix) {
        var cached = textureMatrix == null ? templates.get(template) : null;
        if (cached != null && cached.tint() == tint) return cached.geometry();
        var geometry = LegacyEntityVertices.decodeTemplateGeometry(template.data, template.vertexCount, topology, tint,
                textureMatrix);
        if (textureMatrix == null && (cached != null || templates.size() < MAX_TEMPLATE_COPIES)) {
            templates.put(template, new TintedTemplate(tint, geometry));
        }
        return geometry;
    }

    private record TintedTemplate(int tint, CapturedEntityGeometry geometry) {}
}
