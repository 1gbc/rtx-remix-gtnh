package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.core.TerrainSection;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.terrain.Ae2ModelCapture;
import com.nvidia.rtxremix.gtnh.terrain.Ae2ModelCapture.CaptureDisposition;
import com.nvidia.rtxremix.gtnh.terrain.ForgeGlassCapture;
import com.nvidia.rtxremix.gtnh.terrain.ForgeTerrainBuild;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import com.nvidia.rtxremix.gtnh.terrain.TerrainVertexFormat;
import com.nvidia.rtxremix.gtnh.terrain.WaterOilContactFaces;
import net.minecraft.block.Block;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.material.Material;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.shader.TesselatorVertexState;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

@Mixin(WorldRenderer.class)
public abstract class WorldRendererMixin implements ForgeTerrainBuild {
    @Shadow private int glRenderList;
    @Unique private ArrayList<TerrainScene.RawSurface> remixGtnh$surfaces;
    @Unique private final ArrayList<int[]> remixGtnh$specialRanges = new ArrayList<>();
    @Unique private final WaterOilContactFaces.Collector remixGtnh$waterOilContacts = new WaterOilContactFaces.Collector();
    @Unique private static final Map<Block, TerrainScene.Layer> remixGtnh$blockLayers = new IdentityHashMap<>();
    @Unique private static final Map<Block, Boolean> remixGtnh$standardAlbedo = new IdentityHashMap<>();
    @Unique private static final TerrainScene.Layer[] remixGtnh$layers = TerrainScene.Layer.values();
    @Unique private int remixGtnh$pass;
    @Unique private boolean remixGtnh$trackedTranslucentBlocks;
    @Unique private boolean remixGtnh$opaqueSupported;
    @Unique private boolean remixGtnh$sawOpaqueBlock;
    @Unique private boolean remixGtnh$capturedOpaque;
    @Unique private boolean remixGtnh$translucentSupported;
    @Unique private boolean remixGtnh$capturedTranslucent;
    @Unique private boolean remixGtnh$rebuilding;
    @Unique private final ForgeTerrainBuild.DisplayListState remixGtnh$displayLists = new ForgeTerrainBuild.DisplayListState();

    @Override
    public int remixGtnh$terrainBuildVersion() { return remixGtnh$displayLists.buildVersion(); }

    @Override
    public int remixGtnh$opaqueDisplayListVersion() { return remixGtnh$displayLists.opaqueDisplayListVersion(); }

    @Override
    public int remixGtnh$translucentDisplayListVersion() { return remixGtnh$displayLists.translucentDisplayListVersion(); }

    @Inject(method = "setDontDraw", at = @At("HEAD"))
    private void remixGtnh$resetDisplayLists(CallbackInfo ci) {
        // Forge invalidates the pass flags here but keeps the GL list contents. Clear retired geometry
        // before ArchaicFix can re-enable the flags or RenderGlobal assigns these IDs to another section.
        if (remixGtnh$displayLists.opaqueDisplayListVersion() != ForgeTerrainBuild.EMPTY_DISPLAY_LIST) {
            remixGtnh$clearDisplayList(glRenderList);
        }
        if (remixGtnh$displayLists.translucentDisplayListVersion() != ForgeTerrainBuild.EMPTY_DISPLAY_LIST) {
            remixGtnh$clearDisplayList(glRenderList + 1);
        }
        remixGtnh$displayLists.reset();
    }

    @Unique
    private static void remixGtnh$clearDisplayList(int list) {
        GL11.glNewList(list, GL11.GL_COMPILE);
        GL11.glEndList();
    }

    @Inject(method = "updateRenderer", at = @At("HEAD"))
    private void remixGtnh$startCapture(EntityLivingBase viewer, CallbackInfo ci) {
        boolean rebuilding = ((WorldRenderer) (Object) this).needsUpdate;
        remixGtnh$rebuilding = rebuilding;
        if (rebuilding) remixGtnh$displayLists.beginBuild();
        remixGtnh$surfaces = rebuilding && RemixClient.wantsTerrainCapture() && !RemixClient.angelicaLoaded()
                ? new ArrayList<>(3) : null;
        remixGtnh$opaqueSupported = true;
        remixGtnh$sawOpaqueBlock = false;
        remixGtnh$capturedOpaque = false;
        remixGtnh$translucentSupported = true;
        remixGtnh$capturedTranslucent = false;
        remixGtnh$specialRanges.clear();
        remixGtnh$waterOilContacts.clear();
    }

    @Inject(method = "preRenderBlocks", at = @At("HEAD"), require = 0)
    private void remixGtnh$trackRenderPass(int pass, CallbackInfo ci) {
        remixGtnh$pass = pass;
        remixGtnh$specialRanges.clear();
        if (pass == 1) remixGtnh$waterOilContacts.clear();
        remixGtnh$trackedTranslucentBlocks = false;
    }

    @WrapOperation(method = "updateRenderer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderBlocks;renderBlockByRenderType(Lnet/minecraft/block/Block;III)Z"),
            require = 0)
    private boolean remixGtnh$trackSpecialLayer(RenderBlocks renderer, Block block, int x, int y, int z,
            Operation<Boolean> draw) {
        if (remixGtnh$surfaces == null) return draw.call(renderer, block, x, y, z);
        if (Ae2ModelCapture.enabled()) {
            var ae2 = Ae2ModelCapture.inspectBlock(block, renderer.blockAccess, x, y, z);
            if (ae2 != CaptureDisposition.NOT_AE2) return remixGtnh$captureAe2(renderer, block, x, y, z, draw, ae2);
        }
        boolean waterPass = remixGtnh$pass == 1;
        boolean wantsWater = RemixClient.wantsWater();
        int meta = renderer.blockAccess.getBlockMetadata(x, y, z);
        var optics = RemixClient.terrainOptics();
        var glass = RemixClient.wantsPhysicalGlass() && !renderer.hasOverrideBlockTexture()
                ? optics.glassLayer(block, meta) : null;
        var modFluid = waterPass && !renderer.hasOverrideBlockTexture()
                ? optics.modFluidLayer(block, renderer.blockAccess, x, y, z, wantsWater) : null;
        TerrainScene.Layer layer;
        boolean captureAlbedo = false;
        boolean validateIndustrialGlass = false;
        if (waterPass) {
            remixGtnh$trackedTranslucentBlocks = true;
            boolean customGlass = glass != null && glass.isCustomPassOneGlass();
            if (RemixClient.wantsDeferredTranslucency() && modFluid == null && !customGlass
                    && !remixGtnh$standardDraw(block.getRenderType())) {
                remixGtnh$translucentSupported = false;
            }
            if (glass != null && glass.isGlass()) {
                layer = glass;
                validateIndustrialGlass = glass.isIndustrialGlass() || glass.isTexturedStainedGlass();
                captureAlbedo = validateIndustrialGlass && optics.usesDiffuseLayer(glass);
            } else if (modFluid != null) {
                layer = modFluid;
            } else if (wantsWater && !renderer.hasOverrideBlockTexture()
                    && optics.isVanillaWater(block) && optics.waterEnabled(block, meta)) {
                layer = TerrainScene.waterLayer(renderer.blockAccess.getBiomeGenForCoords(x, z));
                var oilBlock = optics.oilBlock();
                if (oilBlock != null) {
                    var owner = (WorldRenderer) (Object) this;
                    remixGtnh$waterOilContacts.appendWaterBlock(layer, renderer.blockAccess, oilBlock,
                            owner.posX, owner.posY, owner.posZ, x, y, z);
                }
            } else {
                return draw.call(renderer, block, x, y, z);
            }
        } else {
            remixGtnh$sawOpaqueBlock = true;
            int type = block.getRenderType();
            boolean customPass0Glass = glass != null && glass.isCustomPassZeroGlass();
            // Other render IDs dispatch to an ISimpleBlockRenderingHandler that can record its own GL commands.
            if (!customPass0Glass && !remixGtnh$standardDraw(type)) remixGtnh$opaqueSupported = false;
            if (glass != null && (glass.isClearGlass() || glass == TerrainScene.Layer.HOST_CUTOUT)) {
                layer = glass;
                validateIndustrialGlass = glass.isIndustrialGlass();
                if (layer == TerrainScene.Layer.HOST_CUTOUT) remixGtnh$opaqueSupported = false;
            } else {
                layer = remixGtnh$blockLayers.computeIfAbsent(block, WorldRendererMixin::remixGtnh$layer);
                if (layer == TerrainScene.Layer.HOST_CUTOUT) remixGtnh$opaqueSupported = false;
            }
            captureAlbedo = !renderer.hasOverrideBlockTexture() && (layer.isClearGlass()
                    || remixGtnh$standardAlbedo.computeIfAbsent(block, WorldRendererMixin::remixGtnh$usesStandardAlbedo));
            if (layer == TerrainScene.Layer.CUTOUT && !captureAlbedo) return draw.call(renderer, block, x, y, z);
        }
        var tessellator = (TessellatorAccessor) Tessellator.instance;
        int start = tessellator.remixGtnh$usedInts();
        boolean drew = draw.call(renderer, block, x, y, z);
        int end = tessellator.remixGtnh$usedInts();
        if (modFluid != null) {
            if (end == start) return drew;
            var raw = tessellator.remixGtnh$vertices();
            if (!ForgeGlassCapture.isWellFormedQuadRange(raw, start, end,
                    tessellator.remixGtnh$primitive(), tessellator.remixGtnh$hasTexture())) {
                remixGtnh$translucentSupported = false;
                return drew;
            }
            if (renderer.hasOverrideBlockTexture()
                    || renderer.blockAccess.getBlock(x, y, z) != block
                    || renderer.blockAccess.getBlockMetadata(x, y, z) != meta
                    || optics.modFluidLayer(block, renderer.blockAccess, x, y, z, wantsWater) != modFluid
                    || !ForgeGlassCapture.matchesBlockSprites(raw, start, end, block, meta)) return drew;
        }
        if (validateIndustrialGlass) {
            var decision = waterPass
                    ? ForgeGlassCapture.classifyPass1(optics, RemixClient.wantsPhysicalGlass(),
                            renderer.hasOverrideBlockTexture(), block, meta, tessellator.remixGtnh$vertices(),
                            start, end, tessellator.remixGtnh$primitive(), tessellator.remixGtnh$hasTexture())
                    : ForgeGlassCapture.classifyPass0(optics, RemixClient.wantsPhysicalGlass(),
                            renderer.hasOverrideBlockTexture(), block, meta, tessellator.remixGtnh$vertices(),
                            start, end, tessellator.remixGtnh$primitive(), tessellator.remixGtnh$hasTexture());
            if (decision.status() == ForgeGlassCapture.Status.EMPTY) return drew;
            if (decision.status() == ForgeGlassCapture.Status.INCOMPLETE_CAPTURE) {
                if (waterPass) remixGtnh$translucentSupported = false;
                else remixGtnh$opaqueSupported = false;
                return drew;
            }
            if (decision.status() == ForgeGlassCapture.Status.HOST_FALLBACK) {
                if (!waterPass) {
                    remixGtnh$opaqueSupported = false;
                    if (end > start && start % 32 == 0 && end % 32 == 0) {
                        remixGtnh$recordRange(start, end, TerrainScene.Layer.HOST_CUTOUT, -1);
                    }
                }
                return drew;
            }
            layer = decision.layer();
            captureAlbedo = decision.restoreAlbedo();
        }
        if (end > start && start % 32 == 0 && end % 32 == 0) {
            int tint = captureAlbedo ? block.colorMultiplier(renderer.blockAccess, x, y, z) & 0xffffff : -1;
            if (!waterPass && layer.isInsetClearGlass()) {
                int[] raw = tessellator.remixGtnh$vertices();
                for (int quad = start; quad < end; quad += 32) {
                    boolean frame = ForgeGlassCapture.isAe2FrameQuad(raw, quad, block);
                    remixGtnh$recordRange(quad, quad + 32, frame ? TerrainScene.Layer.CUTOUT : layer, frame ? -1 : tint);
                }
            } else {
                remixGtnh$recordRange(start, end, layer, tint);
            }
        }
        return drew;
    }

    @Unique
    private boolean remixGtnh$captureAe2(RenderBlocks renderer, Block block, int x, int y, int z,
            Operation<Boolean> draw, CaptureDisposition before) {
        var tessellator = (TessellatorAccessor) Tessellator.instance;
        int start = tessellator.remixGtnh$usedInts();
        boolean textureOverride = renderer.hasOverrideBlockTexture();
        boolean drew = draw.call(renderer, block, x, y, z);
        int end = tessellator.remixGtnh$usedInts();
        var after = Ae2ModelCapture.inspectBlock(block, renderer.blockAccess, x, y, z);
        boolean stable = before == after && !textureOverride && !renderer.hasOverrideBlockTexture();
        if (remixGtnh$pass == 1) {
            remixGtnh$trackedTranslucentBlocks = true;
            if (RemixClient.wantsDeferredTranslucency() && !(stable && before.coversEmptyForgePass(true, drew, start, end))) {
                remixGtnh$translucentSupported = false;
            }
            return drew;
        }
        remixGtnh$sawOpaqueBlock = true;
        if (stable && before.coversEmptyForgePass(false, drew, start, end)) return drew;
        boolean accepted = stable && tessellator.remixGtnh$primitive() == 7 && tessellator.remixGtnh$hasTexture()
                && Ae2ModelCapture.coversForgeBlock(tessellator.remixGtnh$vertices(), start, end,
                x & 15, y & 15, z & 15, before);
        if (!accepted) remixGtnh$opaqueSupported = false;
        if (end > start && start % 32 == 0 && end % 32 == 0) {
            var layer = accepted ? (before == CaptureDisposition.NATIVE_OPAQUE_INTERFACE
                    ? TerrainScene.Layer.SOLID : TerrainScene.Layer.MACHINE) : TerrainScene.Layer.HOST_CUTOUT;
            remixGtnh$recordRange(start, end, layer, -1);
        }
        return drew;
    }

    @Unique
    private void remixGtnh$recordRange(int start, int end, TerrainScene.Layer layer, int tint) {
        int count = remixGtnh$specialRanges.size();
        int[] previous = count == 0 ? null : remixGtnh$specialRanges.get(count - 1);
        if (previous != null && previous[1] == start && previous[2] == layer.ordinal() && previous[3] == tint) {
            previous[1] = end;
        } else {
            remixGtnh$specialRanges.add(new int[]{start, end, layer.ordinal(), tint});
        }
    }

    @Unique
    private static boolean remixGtnh$standardDraw(int type) {
        return type >= -1 && type <= 41 && type != 22;
    }

    @Unique
    private static boolean remixGtnh$usesStandardAlbedo(Block block) {
        int type = block.getRenderType();
        String name = Block.blockRegistry.getNameForObject(block);
        return name != null && name.startsWith("minecraft:") && (type == 0 || type == 31 || type == 39);
    }

    @Unique
    private static TerrainScene.Layer remixGtnh$layer(Block block) {
        // Forge emits each tinted grass-side overlay on the same plane as its base quad.
        if (block == Blocks.grass) return TerrainScene.Layer.GRASS_BLOCK;
        if (block == Blocks.tallgrass) return TerrainScene.Layer.TALL_GRASS;
        Material material = block.getMaterial();
        if (material == Material.leaves) return TerrainScene.Layer.LEAVES;
        if (material == Material.plants || material == Material.vine) {
            return TerrainScene.Layer.FOLIAGE;
        }
        String id = Block.blockRegistry.getNameForObject(block);
        if ("IC2:blockAlloyGlass".equalsIgnoreCase(id)
                || "EnderIO:blockFusedQuartz".equalsIgnoreCase(id)
                || "appliedenergistics2:tile.BlockQuartzGlass".equalsIgnoreCase(id)
                || "appliedenergistics2:tile.BlockQuartzLamp".equalsIgnoreCase(id)) return TerrainScene.Layer.HOST_CUTOUT;
        if ("gregtech:gt.blockmachines".equalsIgnoreCase(id)
                || (id != null && id.startsWith("appliedenergistics2:tile.") && block.hasTileEntity(0))) {
            return TerrainScene.Layer.MACHINE;
        }
        return TerrainScene.Layer.CUTOUT;
    }

    @WrapOperation(method = "postRenderBlocks", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/Tessellator;getVertexState(FFF)Lnet/minecraft/client/shader/TesselatorVertexState;"),
            require = 0)
    private TesselatorVertexState remixGtnh$sortTranslucentVertices(Tessellator tessellator, float x, float y, float z,
            Operation<TesselatorVertexState> sort) {
        // An enclosed liquid may report a draw without emitting any faces.
        // The legacy sorter builds a PriorityQueue with the raw buffer length as capacity.
        if (((TessellatorAccessor) tessellator).remixGtnh$usedInts() == 0) return null;
        return sort.call(tessellator, x, y, z);
    }

    @Inject(method = "postRenderBlocks", at = @At("HEAD"), require = 0)
    private void remixGtnh$captureForgeTerrain(int pass, EntityLivingBase viewer, CallbackInfo ci) {
        if (RemixClient.angelicaLoaded()) return;
        RemixClient.markTerrainHook();
        if (remixGtnh$surfaces == null || (pass != 0 && !RemixClient.wantsWater() && !RemixClient.wantsPhysicalGlass())) return;

        var source = (TessellatorAccessor) Tessellator.instance;
        int size = source.remixGtnh$usedInts();
        // Forge's chunk mesher emits quads with eight 32-bit fields per vertex.
        if (source.remixGtnh$primitive() != 7 || !source.remixGtnh$hasTexture()
                || size <= 0 || size > 1_048_576 || size % 32 != 0) return;

        int[] raw = source.remixGtnh$vertices();
        if (pass == 0) {
            remixGtnh$addOpaque(raw, size, source.remixGtnh$hasColor());
            remixGtnh$capturedOpaque = true;
        } else if (remixGtnh$trackedTranslucentBlocks) {
            remixGtnh$capturedTranslucent = remixGtnh$addTranslucent(raw, size,
                    RemixClient.wantsDeferredTranslucency() && remixGtnh$translucentSupported);
        } else if (RemixClient.wantsWater()) {
            // A replacement Forge mesher may bypass RenderBlocks and provide only atlas quads.
            var vertices = ByteBuffer.allocate(size * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            IIcon still = Blocks.water.getIcon(1, 0);
            IIcon flowing = Blocks.water.getIcon(2, 0);
            for (int offset = 0; offset < size; offset += 32) {
                float minU = Float.POSITIVE_INFINITY, minV = Float.POSITIVE_INFINITY;
                float maxU = Float.NEGATIVE_INFINITY, maxV = Float.NEGATIVE_INFINITY;
                for (int vertex = offset; vertex < offset + 32; vertex += 8) {
                    float u = Float.intBitsToFloat(raw[vertex + 3]);
                    float v = Float.intBitsToFloat(raw[vertex + 4]);
                    minU = Math.min(minU, u);
                    maxU = Math.max(maxU, u);
                    minV = Math.min(minV, v);
                    maxV = Math.max(maxV, v);
                }
                if (remixGtnh$contains(still, minU, minV, maxU, maxV)
                        || remixGtnh$contains(flowing, minU, minV, maxU, maxV)) {
                    vertices.asIntBuffer().put(raw, offset, 32);
                    vertices.position(vertices.position() + 32 * Integer.BYTES);
                }
            }
            vertices.flip();
            if (!vertices.hasRemaining()) return;
            remixGtnh$surfaces.add(new TerrainScene.RawSurface(TerrainVertexFormat.FORGE, TerrainScene.Layer.WATER, vertices));
        }
    }

    @Unique
    private boolean remixGtnh$addTranslucent(int[] raw, int size, boolean keepFallback) {
        if (remixGtnh$specialRanges.isEmpty() && !keepFallback) return false;
        int fallbackLayer = TerrainScene.Layer.TRANSLUCENT_FALLBACK.ordinal();
        int[] sizes = new int[remixGtnh$layers.length];
        if (keepFallback) sizes[fallbackLayer] = size;
        int cursor = 0;
        for (int[] range : remixGtnh$specialRanges) {
            if (range[0] < cursor || range[1] > size || !remixGtnh$layers[range[2]].isTranslucent()) return false;
            int length = range[1] - range[0];
            sizes[range[2]] += length;
            if (keepFallback) sizes[fallbackLayer] -= length;
            cursor = range[1];
        }
        var buffers = new ByteBuffer[sizes.length];
        var vertices = new IntBuffer[sizes.length];
        for (int layer = 0; layer < sizes.length; layer++) {
            if (sizes[layer] == 0) continue;
            buffers[layer] = ByteBuffer.allocate(sizes[layer] * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            vertices[layer] = buffers[layer].asIntBuffer();
        }
        cursor = 0;
        var fallback = vertices[fallbackLayer];
        for (int[] range : remixGtnh$specialRanges) {
            if (fallback != null) fallback.put(raw, cursor, range[0] - cursor);
            var target = vertices[range[2]];
            int start = target.position();
            target.put(raw, range[0], range[1] - range[0]);
            if (range[3] >= 0) remixGtnh$restoreAlbedo(target, start, range[3], false);
            cursor = range[1];
        }
        if (fallback != null) fallback.put(raw, cursor, size - cursor);
        for (int layer = 0; layer < buffers.length; layer++) {
            if (buffers[layer] != null) remixGtnh$surfaces.add(new TerrainScene.RawSurface(
                    TerrainVertexFormat.FORGE, remixGtnh$layers[layer], buffers[layer]));
        }
        return keepFallback;
    }

    @Unique
    private void remixGtnh$addOpaque(int[] raw, int size, boolean hasColor) {
        if (remixGtnh$specialRanges.isEmpty()) {
            var bytes = ByteBuffer.allocate(size * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            bytes.asIntBuffer().put(raw, 0, size);
            remixGtnh$addLayer(bytes, hasColor, TerrainScene.Layer.CUTOUT);
            return;
        }
        int base = TerrainScene.Layer.CUTOUT.ordinal();
        int[] sizes = new int[remixGtnh$layers.length];
        sizes[base] = size;
        List<int[]> ranges = remixGtnh$specialRanges;
        int cursor = 0;
        for (var range : ranges) {
            if (range[0] < cursor || range[1] > size) {
                ranges = List.of();
                Arrays.fill(sizes, 0);
                sizes[base] = size;
                break;
            }
            int count = range[1] - range[0];
            sizes[base] -= count;
            sizes[range[2]] += count;
            cursor = range[1];
        }
        var bytes = new ByteBuffer[sizes.length];
        var vertices = new IntBuffer[sizes.length];
        for (int layer = 0; layer < sizes.length; layer++) {
            if (sizes[layer] == 0 && layer != base) continue;
            bytes[layer] = ByteBuffer.allocate(sizes[layer] * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            vertices[layer] = bytes[layer].asIntBuffer();
        }
        cursor = 0;
        for (var range : ranges) {
            vertices[base].put(raw, cursor, range[0] - cursor);
            var target = vertices[range[2]];
            int start = target.position();
            target.put(raw, range[0], range[1] - range[0]);
            if (range[3] >= 0) {
                remixGtnh$restoreAlbedo(target, start, range[3],
                        remixGtnh$layers[range[2]] == TerrainScene.Layer.GRASS_BLOCK);
            }
            cursor = range[1];
        }
        vertices[base].put(raw, cursor, size - cursor);
        for (int layer = 0; layer < sizes.length; layer++) {
            if (sizes[layer] != 0) remixGtnh$addLayer(bytes[layer], hasColor, remixGtnh$layers[layer]);
        }
    }

    @Unique
    private static void remixGtnh$restoreAlbedo(IntBuffer vertices, int start, int rgb, boolean grass) {
        int tint = 0xff000000 | (rgb & 255) << 16 | (rgb & 0xff00) | rgb >>> 16;
        IIcon grassTop = grass ? Blocks.grass.getIcon(1, 0) : null;
        IIcon grassOverlay = grass ? BlockGrass.getIconSideOverlay() : null;
        // Remove Forge's directional shade and corner AO from the snapshot only.
        // Grass dirt sides and undersides are uncoloured. The top and overlay carry biome tint.
        for (int quad = start; quad < vertices.position(); quad += 32) {
            int color = tint;
            if (grass) {
                float u = (Float.intBitsToFloat(vertices.get(quad + 3))
                        + Float.intBitsToFloat(vertices.get(quad + 19))) * 0.5f;
                float v = (Float.intBitsToFloat(vertices.get(quad + 4))
                        + Float.intBitsToFloat(vertices.get(quad + 20))) * 0.5f;
                if (!remixGtnh$contains(grassTop, u, v, u, v) && !remixGtnh$contains(grassOverlay, u, v, u, v)) color = -1;
            }
            for (int vertex = quad + 5; vertex < quad + 32; vertex += 8) vertices.put(vertex, color);
        }
    }

    @Unique
    private void remixGtnh$addLayer(ByteBuffer vertices, boolean hasColor, TerrainScene.Layer layer) {
        if (!vertices.hasRemaining()) return;
        if (!hasColor) {
            for (int offset = 20; offset < vertices.limit(); offset += 32) vertices.putInt(offset, -1);
        }
        remixGtnh$surfaces.add(new TerrainScene.RawSurface(TerrainVertexFormat.FORGE, layer, vertices));
    }

    @Unique
    private static boolean remixGtnh$contains(IIcon sprite, float minU, float minV, float maxU, float maxV) {
        return sprite != null && minU >= sprite.getMinU() && maxU <= sprite.getMaxU()
                && minV >= sprite.getMinV() && maxV <= sprite.getMaxV();
    }

    @Inject(method = "updateRenderer", at = @At("RETURN"))
    private void remixGtnh$publishCapture(EntityLivingBase viewer, CallbackInfo ci) {
        var renderer = (WorldRenderer) (Object) this;
        if (remixGtnh$rebuilding) {
            remixGtnh$rebuilding = false;
            remixGtnh$displayLists.finishBuild(!renderer.skipRenderPass[0], !renderer.skipRenderPass[1]);
        }
        var surfaces = remixGtnh$surfaces;
        remixGtnh$surfaces = null;
        if (surfaces == null) {
            remixGtnh$waterOilContacts.clear();
            return;
        }
        if (!remixGtnh$waterOilContacts.isEmpty()) {
            surfaces.addAll(remixGtnh$waterOilContacts.buildSurfaces());
            remixGtnh$waterOilContacts.clear();
        }
        int x = renderer.posX, y = renderer.posY, z = renderer.posZ;
        var originWorld = renderer.worldObj;
        var section = new TerrainSection(x, y, z, renderer, () -> renderer.worldObj != originWorld
                || renderer.posX != x || renderer.posY != y || renderer.posZ != z
                || !remixGtnh$displayLists.hasAnyCompiledPass(),
                remixGtnh$opaqueSupported && remixGtnh$sawOpaqueBlock && remixGtnh$capturedOpaque,
                remixGtnh$capturedTranslucent);
        RemixClient.capture(section, remixGtnh$displayLists.buildVersion(), surfaces);
    }
}
