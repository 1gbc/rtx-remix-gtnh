package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.glsm.backend.BackendManager;
import com.gtnewhorizons.angelica.render.CloudRenderer;
import com.nvidia.rtxremix.core.TerrainReloadBarrier;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.mixin.TessellatorAccessor;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentCapture;
import com.nvidia.rtxremix.gtnh.terrain.ForgeTerrainDraw;
import com.nvidia.rtxremix.gtnh.terrain.TerrainOptics;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import me.eigenraven.lwjgl3ify.api.DisplayEvents;
import net.coderbot.iris.Iris;
import net.irisshaders.iris.api.v0.IrisApi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiOptions;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.I18n;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityEnderChest;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.common.MinecraftForge;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4fc;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class RemixClient {
    static final Logger LOG = LogManager.getLogger("RTXRemixGTNH");
    private static RemixSession session;
    private static final TerrainReloadBarrier terrainReload = new TerrainReloadBarrier();
    private static WorldClient world;
    private static boolean requested;
    private static boolean irisSuppressed;
    private static boolean irisRestorePending;
    private static boolean terrainHookSeen;
    private static boolean opaqueHookSeen;
    private static boolean translucentHookSeen;
    private static boolean presentHookSeen;
    private static int worldRenderDepth;
    private static TileEntity renderingChest;
    private static boolean renderingChestDepthOnly;
    private static final ThreadLocal<Object> renderingWorldEntity = new ThreadLocal<>();
    private static String failure;
    private static boolean startOnJoin;
    private static boolean runtimeProbe;
    private static boolean blockAtlasAnimation;
    private static GraphicsSettings graphicsSettings;
    private static boolean graphicsMenuRequested;
    private static final int GRAPHICS_MENU_BUTTON = 0x52545801;
    private static final boolean WATER_ENABLED = !Boolean.getBoolean("rtxremix.gtnh.disableWater");
    private static final boolean CELERITAS_WATER = Boolean.getBoolean("rtxremix.gtnh.celeritasWater");
    private static final boolean PRIMARY_SCENE = booleanProperty("rtxremix.gtnh.primaryScene", true)
            || Boolean.getBoolean("rtxremix.gtnh.primaryTerrain") || Boolean.getBoolean("rtxremix.gtnh.sameFrameScene");
    private static final boolean PHYSICAL_GLASS = PRIMARY_SCENE && booleanProperty("rtxremix.gtnh.physicalGlass", true);
    private static final boolean MOD_FLUIDS = PHYSICAL_GLASS && booleanProperty("rtxremix.gtnh.modFluids", true);
    private static final boolean CELERITAS_OFF_FRUSTUM_TERRAIN =
            Boolean.getBoolean("rtxremix.gtnh.celeritasOffFrustumTerrain");

    private RemixClient() {}

    public static boolean booleanProperty(String name, boolean defaultValue) {
        String value = System.getProperty(name);
        return value == null ? defaultValue : Boolean.parseBoolean(value);
    }

    public static void register() {
        startOnJoin = booleanProperty("rtxremix.gtnh.startOnJoin", true);
        runtimeProbe = Boolean.getBoolean("rtxremix.gtnh.runtimeProbe");
        var events = new RemixClient();
        FMLCommonHandler.instance().bus().register(events);
        MinecraftForge.EVENT_BUS.register(events);
        ClientCommandHandler.instance.registerCommand(new RemixCommand());
        if (compatiblePack()) {
            DisplayEvents.addPreSwapchainInvalidatingChangeListener(change -> beforeWindowChange());
        }
        LOG.info("RTX Remix is available through /rtxremix on.");
    }

    static String enable() {
        if (failure != null) return status();
        var mc = Minecraft.getMinecraft();
        if (mc.theWorld == null) return "RTX Remix: join a world first.";
        if (!compatiblePack()) {
            return "RTX Remix requires LWJGL3ify 3.0.42/3.1.0 with Forge terrain or Angelica 2.2.43/2.2.46.";
        }
        if (!opaqueHookSeen || !terrainHookSeen) return "RTX Remix: waiting for terrain hooks.";
        if (requested) return status();
        try {
            if (shadersActive()) {
                irisSuppressed = true;
                Iris.reload();
                if (shadersActive()) throw new IllegalStateException("Unable to suspend the Angelica shader pack");
                LOG.info("RTX Remix suspended the Angelica shader pack for this session.");
            }
            if (session == null) {
                session = RemixSession.open(mc.mcDataDir.toPath(), presentHookSeen);
            }
            session.queueGraphicsSettings(graphicsSettings().values());
            world = mc.theWorld;
            requested = true;
            mc.renderGlobal.loadRenderers();
        } catch (IOException | RuntimeException | LinkageError error) {
            fail(error);
        }
        return status();
    }

    static String disable() {
        boolean restoreIris = irisSuppressed || irisRestorePending;
        requested = false;
        terrainReload.cancel();
        if (session != null) {
            try {
                // The offscreen bridge is process-scoped. Release the scene and reuse the
                // device on the next switch instead of trying to start it a second time.
                session.suspend();
            } catch (RuntimeException | LinkageError error) {
                fail(error);
            }
        }
        if (restoreIris) {
            irisSuppressed = false;
            irisRestorePending = false;
            if (!restoreIrisShaders()) return "RTX Remix off. Angelica shader reload failed. See the client log.";
        }
        return status();
    }

    static String status() {
        if (failure != null) return "RTX Remix disabled for this launch: " + failure;
        if (!requested || session == null) return "RTX Remix off. Terrain hooks: "
                + (opaqueHookSeen ? "Minecraft ready" : "waiting for Minecraft") + ", "
                + (terrainHookSeen ? "terrain ready" : "waiting for terrain") + ".";
        return "RTX Remix on: " + (terrainReload.pending() ? "waiting for the terrain renderer to rebuild, " : "")
                + session.status() + ".";
    }

    static String preset(String name, int profile) {
        if (!wantsTerrain()) return "RTX Remix: turn on ray tracing first.";
        try {
            session.setGraphicsPreset(profile);
            return "RTX Remix requested the " + name + " graphics preset.";
        } catch (RuntimeException | LinkageError error) {
            LOG.warn("Unable to change the RTX Remix graphics preset.", error);
            return "RTX Remix: could not change the graphics preset. See the client log.";
        }
    }

    static String graphicsStatus() {
        if (!wantsTerrain()) return "";
        try {
            return " " + session.graphicsStatus() + ".";
        } catch (RuntimeException | LinkageError error) {
            LOG.debug("Unable to read the RTX Remix graphics settings.", error);
            return "";
        }
    }

    static GraphicsSettings graphicsSettings() {
        if (graphicsSettings == null) graphicsSettings = new GraphicsSettings(Minecraft.getMinecraft().mcDataDir.toPath());
        return graphicsSettings;
    }

    static void saveGraphics(Map<GraphicsSettings.Option, String> values) throws IOException {
        graphicsSettings().save(values);
        if (session != null) session.queueGraphicsSettings(values);
    }

    static boolean previewGraphics(Map<GraphicsSettings.Option, String> values) {
        if (!wantsTerrain()) return false;
        session.queueGraphicsSettings(values);
        return true;
    }

    static String effectiveGraphics(GraphicsSettings.Option option) {
        if (session != null) {
            try {
                String value = option.validValue(session.graphicsValue(option));
                if (value != null) return value;
            } catch (RuntimeException | LinkageError error) {
                LOG.debug("Unable to read {} from RTX Remix.", option.key, error);
            }
        }
        return option.defaultValue;
    }

    static boolean frameGenerationAvailable() {
        return wantsTerrain() && session.usesNativePresentation();
    }

    static String graphicsResolution() {
        var framebuffer = Minecraft.getMinecraft().getFramebuffer();
        if (framebuffer == null || framebuffer.framebufferWidth <= 0 || framebuffer.framebufferHeight <= 0) return "";
        int width = framebuffer.framebufferWidth, height = framebuffer.framebufferHeight;
        return wantsTerrain() ? session.graphicsResolution(width, height) : "MC " + width + "×" + height;
    }

    static void openGraphics(GuiScreen parent) {
        Minecraft.getMinecraft().displayGuiScreen(new GuiRemixGraphics(parent));
    }

    static void requestGraphicsMenu() {
        graphicsMenuRequested = true;
    }

    @SubscribeEvent
    @SuppressWarnings("unchecked")
    public void addGraphicsButton(GuiScreenEvent.InitGuiEvent.Post event) {
        if (!(event.gui instanceof GuiOptions) || event.gui.width < 310) return;
        for (Object control : event.buttonList) {
            if (control instanceof GuiButton stage && stage.id == 200) {
                stage.xPosition = event.gui.width / 2 - 155;
                stage.width = 150;
                event.buttonList.add(new GuiButton(GRAPHICS_MENU_BUTTON, event.gui.width / 2 + 5,
                        stage.yPosition, 150, 20, I18n.format("rtxremix.gui.open")));
                return;
            }
        }
    }

    @SubscribeEvent
    public void onGraphicsButton(GuiScreenEvent.ActionPerformedEvent.Pre event) {
        if (event.gui instanceof GuiOptions && event.button.id == GRAPHICS_MENU_BUTTON) {
            event.setCanceled(true);
            openGraphics(event.gui);
        }
    }

    public static void markTerrainHook() {
        if (!terrainHookSeen) LOG.info("RTX Remix detected the {} terrain hook.", angelicaLoaded() ? "Angelica" : "Forge");
        terrainHookSeen = true;
    }

    public static boolean angelicaLoaded() { return Loader.isModLoaded("angelica"); }

    static boolean canCheckpointWorldRaster() {
        return !angelicaLoaded() || (!BackendManager.RENDER_BACKEND.isSDLGPU()
                && !IrisApi.getInstance().isShaderPackInUse() && !IrisApi.getInstance().isRenderingShadowPass());
    }

    public static boolean suppressesIrisShaders() { return irisSuppressed; }

    public static boolean wantsTerrain() { return requested && session != null; }

    public static void recordExplosion(World sourceWorld, double x, double y, double z, float strength) {
        if (wantsTerrain() && sourceWorld == world) {
            session.terrain.recordExplosion(sourceWorld, x, y, z, strength);
        }
    }

    public static boolean wantsTerrainCapture() { return wantsTerrain() && !terrainReload.pending(); }

    public static boolean wantsOffFrustumTerrainCapture() {
        if (!CELERITAS_OFF_FRUSTUM_TERRAIN || !PRIMARY_SCENE || !wantsTerrainCapture() || worldRenderDepth != 1) {
            return false;
        }
        var mc = Minecraft.getMinecraft();
        return mc != null && mc.theWorld != null && mc.theWorld == world && mc.renderViewEntity != null
                && !mc.gameSettings.anaglyph && canCheckpointWorldRaster();
    }

    public static boolean wantsWater() { return WATER_ENABLED; }

    public static boolean drewUnderwater() {
        return worldRenderDepth == 1 && wantsTerrain() && session.drewUnderwater();
    }

    static boolean primarySceneEnabled() { return PRIMARY_SCENE; }

    public static boolean wantsCeleritasWater() { return WATER_ENABLED && (CELERITAS_WATER || PRIMARY_SCENE); }

    public static boolean wantsPhysicalGlass() { return PHYSICAL_GLASS; }

    public static boolean wantsModFluids() { return MOD_FLUIDS; }

    public static boolean wantsDeferredTranslucency() { return PRIMARY_SCENE && (WATER_ENABLED || PHYSICAL_GLASS); }

    public static TerrainOptics terrainOptics() { return session.terrain.optics(); }

    static boolean supportsWater() { return WATER_ENABLED && (!angelicaLoaded() || wantsCeleritasWater()); }

    public static void capture(TerrainSection section, int buildTime, List<TerrainScene.RawSurface> surfaces) {
        capture(section, buildTime, surfaces, null);
    }

    public static void capture(TerrainSection section, int buildTime, List<TerrainScene.RawSurface> surfaces,
            CeleritasTranslucentCapture.Input translucent) {
        var mc = Minecraft.getMinecraft();
        if (!wantsTerrainCapture() || mc.theWorld != world || mc.renderViewEntity == null) return;
        try {
            if (angelicaLoaded()) {
                try {
                    var classified = new ArrayList<TerrainScene.RawSurface>(surfaces.size());
                    for (var surface : surfaces) {
                        if (surface.layer() == TerrainScene.Layer.CUTOUT || surface.layer() == TerrainScene.Layer.SOLID) {
                            classified.addAll(CeleritasTranslucentCapture.captureOpaque(mc.theWorld, section, surface,
                                    session.terrain.optics(), PHYSICAL_GLASS && session.acceptsClearGlassCapture()));
                        } else {
                            classified.add(surface);
                        }
                    }
                    surfaces = classified;
                } catch (RuntimeException | LinkageError error) {
                    session.failClearGlassCapture(error);
                    section = new TerrainSection(section.x(), section.y(), section.z(), section.owner(),
                            section.discarded(), false, section.translucentComplete());
                }
            }
            boolean deferred = wantsDeferredTranslucency();
            if (translucent != null && (deferred ? session.acceptsDeferredTranslucency() : session.acceptsWaterCapture())) {
                try {
                    var classified = CeleritasTranslucentCapture.capture(mc.theWorld, section, translucent,
                            WATER_ENABLED, PHYSICAL_GLASS, deferred, session.terrain.optics());
                    surfaces.addAll(classified);
                    if (deferred && classified.stream().filter(surface -> !surface.synthesized())
                            .mapToLong(surface -> surface.vertices().remaining()).sum()
                            == translucent.vertices().remaining()) {
                        section = new TerrainSection(section.x(), section.y(), section.z(), section.owner(),
                                section.discarded(), section.opaqueComplete(), true);
                    }
                } catch (RuntimeException | LinkageError error) {
                    if (deferred) session.failDeferredTranslucency(error);
                    else session.failWater(error);
                }
            }
            session.terrain.accept(section, buildTime, surfaces, mc.theWorld, WATER_ENABLED);
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static void afterOpaqueTerrain(float partialTicks) {
        if (!opaqueHookSeen) LOG.info("RTX Remix detected the Minecraft opaque terrain hook.");
        opaqueHookSeen = true;
        if (!wantsTerrainCapture() || worldRenderDepth != 1) return;
        var mc = Minecraft.getMinecraft();
        if (mc.theWorld != world || mc.renderViewEntity == null || mc.gameSettings.anaglyph) return;
        try {
            if (shadersActive() || (angelicaLoaded() && IrisApi.getInstance().isRenderingShadowPass())) return;
            session.render(mc, partialTicks, WATER_ENABLED && translucentHookSeen);
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static int renderTranslucent(RenderGlobal renderer, IntSupplier draw) {
        translucentHookSeen = true;
        if (!wantsTerrain() || worldRenderDepth != 1) return draw.getAsInt();
        var game = Minecraft.getMinecraft();
        if (!angelicaLoaded() && wantsDeferredTranslucency() && wantsTerrainCapture()
                && renderer instanceof ForgeTerrainDraw forge) {
            return session.captureDeferredTranslucency(game, draw, forge::remixGtnh$translucentBuilds);
        }
        return session.renderTranslucent(game, draw);
    }

    public static void renderCapturedTranslucent(Supplier<List<TerrainSection.Build>> builds, Runnable draw) {
        if (wantsDeferredTranslucency() && wantsTerrainCapture() && worldRenderDepth == 1) {
            session.drawAngelicaTranslucency(Minecraft.getMinecraft(), draw, builds);
        } else {
            draw.run();
        }
    }

    public static boolean shouldSkipTranslucentSort(int x, int y, int z, Object owner, int buildTime) {
        if (!wantsDeferredTranslucency() || !wantsTerrainCapture()) return false;
        var game = Minecraft.getMinecraft();
        return game.theWorld == world && session.shouldSkipTranslucentSort(game, x, y, z, owner, buildTime);
    }

    public static boolean shadingDistantTerrain() {
        return worldRenderDepth == 1 && wantsTerrain() && session.shadingDistantTerrain();
    }

    static int lightDistantTerrain(int sun, int sky, int waves, int range) {
        return session.lightDistantTerrain(sun, sky, waves, range);
    }

    static boolean stableDistantDepth() {
        return session.stableDistantDepth();
    }

    public static boolean separateDistantLayers() {
        return shadingDistantTerrain() && session.separateDistantLayers();
    }

    public static boolean preserveDistantTranslucency() {
        return worldRenderDepth == 1 && wantsTerrain() && session.preserveDistantTranslucency();
    }

    public static void distantBuffer(byte[] data, int x, int y, int z) {
        if (worldRenderDepth == 1 && wantsTerrain()) session.distantBuffer(data, x, y, z);
    }

    public static void distantDepth(int texture, int color, Object param) {
        if (worldRenderDepth == 1 && wantsTerrain()) session.distantDepth(texture, color, param);
    }

    public static void distantTerrainApplied() {
        if (worldRenderDepth == 1 && wantsTerrain()) session.distantTerrainApplied();
    }

    public static void distantTerrainFaded(float start, float end) {
        if (worldRenderDepth == 1 && wantsTerrain()) session.distantTerrainFaded(start, end);
    }

    public static int renderOpaqueTerrain(float partialTicks, IntSupplier draw) {
        var game = Minecraft.getMinecraft();
        if (wantsTerrain() && worldRenderDepth == 1 && game.theWorld != null && game.theWorld == world
                && game.renderViewEntity != null && !game.gameSettings.anaglyph) {
            return session.renderHostOpaqueTerrain(game, partialTicks, draw);
        }
        return draw.getAsInt();
    }

    public static void assessPrimaryTerrain(Predicate<TerrainSection.OpaqueCoverage> covered) {
        if (!wantsTerrainCapture() || worldRenderDepth != 1) return;
        try {
            session.assessPrimaryTerrain(Minecraft.getMinecraft(), covered);
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static void renderAngelicaOpaqueTerrain(Predicate<TerrainSection.OpaqueCoverage> covered,
            Predicate<TerrainSection.OpaqueCoverage> collectCoverage, Predicate<TerrainSection> withinRange,
            BooleanSupplier blockEntityDraws, Consumer<Predicate<TileEntity>> blockEntities,
            BooleanSupplier emptyTranslucency, Runnable draw) {
        if (wantsTerrain() && worldRenderDepth == 1) {
            try {
                var game = Minecraft.getMinecraft();
                boolean reloadPending = terrainReload.pending();
                session.assessAngelicaTerrain(game, covered, collectCoverage, withinRange, blockEntityDraws, reloadPending);
                if (!reloadPending) session.tryAngelicaPass0(game, emptyTranslucency, blockEntityDraws, blockEntities);
            } catch (RuntimeException | LinkageError error) {
                fail(error);
            }
        }
        if (wantsTerrain() && worldRenderDepth == 1) {
            session.drawAngelicaOpaqueTerrain(draw);
        } else {
            draw.run();
        }
    }

    public static TileEntity beginChestRender(TileEntity tile) {
        var previous = renderingChest;
        renderingChest = wantsTerrain() && worldRenderDepth == 1 && session.wantsChestCapture() && tile.getWorldObj() == world
                && isOpaqueChest(tile) ? tile : null;
        if (renderingChest != null) session.observeChestDispatch(tile);
        renderingChestDepthOnly = false;
        return previous;
    }

    public static void endChestRender(TileEntity previous) {
        renderingChest = previous;
        renderingChestDepthOnly = false;
    }

    private static boolean isOpaqueChest(TileEntity tile) {
        if (tile instanceof TileEntityChest || tile instanceof TileEntityEnderChest) return true;
        // Iron Chests is optional. Its crystal variant uses a translucent model and draws its contents separately.
        String type = tile.getClass().getName();
        return type.startsWith("cpw.mods.ironchest.TileEntity")
                && !type.equals("cpw.mods.ironchest.TileEntityCrystalChest");
    }

    public static boolean separateAnimalTexture() {
        var owner = currentWorldEntity();
        return owner != null && session.separateAnimal(owner);
    }

    public static boolean checkEntityLayers() {
        return worldRenderDepth == 1 && wantsTerrain() && session.checkEntityLayers();
    }

    public static boolean drawEntityFallback(ResourceLocation texture, Object layer, Runnable draw) {
        return session.drawEntityFallback(texture, layer, draw);
    }

    public static void renderCachedChest(ModelChest model, ResourceLocation texture, Runnable draw) {
        boolean previous = renderingChestDepthOnly;
        boolean depthOnly = false;
        var chest = renderingChest;
        if (chest != null && wantsTerrain() && session.wantsChestCapture()) {
            if (session.queuePass0Fallback(chest)) {
                draw.run();
                return;
            }
            try {
                depthOnly = session.captureChest(chest, model, texture);
            } catch (RuntimeException | LinkageError error) {
                session.disableChests(error);
            }
        }
        renderingChestDepthOnly = depthOnly;
        try {
            draw.run();
        } finally {
            renderingChestDepthOnly = previous;
        }
    }

    public static void renderChestModel(ModelChest model, Runnable draw) {
        boolean depthOnly = false;
        var chest = renderingChest;
        if (chest != null && wantsTerrain() && session.wantsChestCapture()) {
            if (session.queuePass0Fallback(chest)) {
                draw.run();
                return;
            }
            try {
                depthOnly = session.captureChest(chest, model, null);
            } catch (RuntimeException | LinkageError error) {
                session.disableChests(error);
            }
        }
        if (depthOnly) {
            RemixSession.drawAngelicaDepthOnly(draw);
        } else {
            draw.run();
        }
    }

    public static Object beginWorldEntityRender(Object owner) {
        var previous = renderingWorldEntity.get();
        if (previous != null && session != null && session.isFirstPersonOwner(previous)) return previous;
        if (worldRenderDepth == 1 && wantsTerrain() && session.wantsWorldEntityCapture()
                && Minecraft.getMinecraft().func_152345_ab()
                && !(owner instanceof TileEntity tile && isOpaqueChest(tile))) {
            renderingWorldEntity.set(owner);
        } else if (previous != null) {
            renderingWorldEntity.remove();
        }
        return previous;
    }

    public static void endWorldEntityRender(Object previous) {
        if (previous != null) renderingWorldEntity.set(previous);
        else renderingWorldEntity.remove();
    }

    public static void captureWorldModel(ModelRenderer model, float scale) {
        var owner = currentWorldEntity();
        if (owner != null) session.captureWorldModel(owner, model, scale, false);
    }

    public static boolean renderWorldModelPart(ModelRenderer model, float scale, BooleanSupplier draw) {
        var owner = currentWorldEntity();
        if (owner != null && session.queuePass0Fallback(owner)) return draw.getAsBoolean();
        if (owner != null && session.captureWorldModel(owner, model, scale, true)) {
            return session.drawAngelicaDepthOnly(draw);
        }
        return draw.getAsBoolean();
    }

    public static Object captureCachedTesr(Object template, ResourceLocation texture, Object material,
            boolean usesTextureMatrix) {
        if (renderingChest != null && renderingChestDepthOnly && wantsTerrain()) {
            return session.chestDepthOnlyMaterial(material);
        }
        if (currentWorldEntity() instanceof TileEntity tile) {
            return session.captureAngelicaTemplate(tile, template, texture, material, usesTextureMatrix, true, false);
        }
        return material;
    }

    public static Object prepareInstancedTemplateMaterial(Object template, ResourceLocation texture, Object material) {
        var owner = currentWorldEntity();
        return owner != null ? session.prepareInstancedTemplateMaterial(owner, template, texture, material) : material;
    }

    public static void captureInstancedTemplate(Object template, ResourceLocation texture, Object material,
            boolean depthOnlyQueued) {
        var owner = currentWorldEntity();
        if (owner != null) {
            session.captureAngelicaTemplate(owner, template, texture, material, true, false, depthOnlyQueued);
        }
    }

    public static void renderGodforgeRing(TileEntity tile, Object ringVao, Matrix4fc ringMatrix, Runnable draw) {
        if (tile != null && worldRenderDepth == 1 && wantsTerrain() && session.wantsGodforgeCapture()
                && tile.getWorldObj() == world) {
            session.captureGodforgeRing(tile, ringVao, ringMatrix);
        }
        draw.run();
    }

    public static void captureGodforgeStarLight(TileEntity tile) {
        if (tile != null && worldRenderDepth == 1 && wantsTerrain() && session.wantsGodforgeCapture()
                && tile.getWorldObj() == world) {
            session.captureGodforgeStarLight(tile);
        }
    }

    public static boolean canDeferGodforgeOverlay(TileEntity tile) {
        return tile != null && worldRenderDepth == 1 && wantsTerrain() && session.canDeferGodforgeOverlays()
                && tile.getWorldObj() == world;
    }

    public static boolean deferGodforgeOverlay(TileEntity tile, Runnable draw) {
        if (canDeferGodforgeOverlay(tile)) {
            session.deferGodforgeOverlay(draw);
            return true;
        }
        return false;
    }

    public static int drawWorldTessellator(TessellatorAccessor batch, IntSupplier draw) {
        if (worldRenderDepth == 1 && wantsTerrain()) {
            int captured = session.captureWeatherTessellator(batch);
            if (captured >= 0) return captured;
        }
        var owner = currentWorldEntity();
        return owner == null ? draw.getAsInt() : session.drawWorldTessellator(owner, batch, draw);
    }

    public static void captureWeather(float partialTicks, Runnable draw) {
        if (worldRenderDepth == 1 && wantsTerrain() && canCheckpointWorldRaster()) {
            session.captureWeather(Minecraft.getMinecraft(), partialTicks, draw);
        } else {
            draw.run();
        }
    }

    public static boolean captureInstancedWeather(ResourceLocation texture, int buffer, int first, int count) {
        return worldRenderDepth == 1 && wantsTerrain() && session.captureInstancedWeather(texture, buffer, first, count);
    }

    public static int captureInstancedWeatherBatch(ResourceLocation[] textures, int[] firsts, int layers, int count, int buffer) {
        return worldRenderDepth == 1 && wantsTerrain()
                ? session.captureInstancedWeatherBatch(textures, firsts, layers, count, buffer) : -1;
    }

    private static Object currentWorldEntity() {
        var owner = renderingWorldEntity.get();
        return owner != null && worldRenderDepth == 1 && wantsTerrain() && session.wantsWorldEntityCapture() ? owner : null;
    }

    public static void renderOpaqueEntities(Runnable draw) {
        if (wantsTerrain() && worldRenderDepth == 1 && session.hasTessellatorColorHandoff()) {
            session.renderOpaqueEntities(Minecraft.getMinecraft(), draw, RemixClient::fail);
            return;
        }
        draw.run();
        afterEntities();
    }

    private static void afterEntities() {
        if (!wantsTerrain() || worldRenderDepth != 1) return;
        try {
            session.afterEntities(Minecraft.getMinecraft());
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static void beforeRenderLast(boolean stockHandCamera) {
        if (!wantsTerrain() || worldRenderDepth != 1) return;
        try {
            session.beforeRenderLast(Minecraft.getMinecraft(), stockHandCamera);
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static void afterForgeHand(boolean handled) {
        if (!wantsTerrain() || worldRenderDepth != 1) return;
        try {
            session.afterForgeHand(Minecraft.getMinecraft(), handled);
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static void renderFirstPersonItem(Runnable draw) {
        if (!wantsTerrain() || worldRenderDepth != 1 || !session.hasHandBackground()) {
            draw.run();
            return;
        }
        var active = session;
        var previous = renderingWorldEntity.get();
        var owner = active.beginFirstPersonItem();
        if (owner != null) renderingWorldEntity.set(owner);
        try {
            draw.run();
        } finally {
            endWorldEntityRender(previous);
        }
        if (session != active || !wantsTerrain()) return;
        try {
            active.afterFirstPersonItem();
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static void beginWorldFrame() {
        if (++worldRenderDepth != 1 || !wantsTerrain()) return;
        var game = Minecraft.getMinecraft();
        synchronizeWorld(game.theWorld);
        if (wantsTerrain() && terrainReload.pending() && game.theWorld != null && game.renderGlobal != null) {
            try {
                // Some host renderers rebuild without entering the normal world reload hook.
                long atlasGeneration = terrainReload.beginHostReload();
                game.renderGlobal.loadRenderers();
                terrainReload.endHostReload(atlasGeneration);
            } catch (RuntimeException | LinkageError error) {
                fail(error);
            }
        }
        if (wantsTerrain()) session.beginWorldFrame();
    }

    public static long beginTerrainRendererReload(RenderGlobal renderer, WorldClient rendererWorld) {
        if (!terrainReload.pending() || !wantsTerrain() || rendererWorld == null) return 0;
        var game = Minecraft.getMinecraft();
        return game.renderGlobal == renderer && game.theWorld == rendererWorld ? terrainReload.beginHostReload() : 0;
    }

    public static void endTerrainRendererReload(long atlasGeneration) {
        terrainReload.endHostReload(atlasGeneration);
    }

    public static void finishWorldFrame(boolean completed) {
        if (--worldRenderDepth != 0 || session == null) return;
        try {
            session.finishWorldFrame(completed);
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static void presentFrame(Minecraft minecraft) {
        presentHookSeen = true;
        if (session == null) return;
        try {
            session.presentFrame(minecraft);
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    private static void beforeWindowChange() {
        if (session == null) return;
        try {
            session.beforeWindowChange();
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static void afterSky(float partialTicks) {
        if (!wantsTerrain() || worldRenderDepth != 1) return;
        var mc = Minecraft.getMinecraft();
        if (mc.theWorld != world || mc.renderViewEntity == null || mc.gameSettings.anaglyph) return;
        try {
            if (!shadersActive()) session.renderSky(mc, partialTicks);
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static boolean shouldSuppressVanillaClouds(WorldClient rendererWorld) {
        return wantsTerrain() && rendererWorld != null && rendererWorld == world
                && rendererWorld.provider.getCloudRenderer() == null
                && !(angelicaLoaded() && CloudRenderer.supportsLayers(rendererWorld, null));
    }

    public static void animateAtlas(TextureMap atlas, Runnable animate) {
        boolean previous = blockAtlasAnimation;
        blockAtlasAnimation = wantsTerrain() && atlas == Minecraft.getMinecraft().getTextureMapBlocks();
        try {
            animate.run();
        } finally {
            blockAtlasAnimation = previous;
        }
    }

    public static void atlasPixelsUploaded(int[][] levels, int width, int height, int x, int y) {
        if (blockAtlasAnimation && wantsTerrain() && levels.length > 0) {
            session.terrain.recordAtlasUpload(levels[0], width, height, x, y);
        }
    }

    private static void synchronizeWorld(WorldClient current) {
        if (world == current) return;
        try {
            session.clearWorld();
            world = current;
            if (current != null) LOG.info("RTX Remix reset its scene for dimension {}.", current.provider.dimensionId);
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    @SubscribeEvent
    public void atlasRestitched(TextureStitchEvent.Post event) {
        if (session == null) return;
        try {
            var game = Minecraft.getMinecraft();
            if (event.map == game.getTextureMapBlocks()) {
                if (wantsTerrain()) terrainReload.atlasChanged();
                session.atlasRestitched();
            } else if (event.map == game.getTextureManager().getTexture(TextureMap.locationItemsTexture)) {
                session.itemAtlasRestitched();
            }
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var mc = Minecraft.getMinecraft();
        if (irisRestorePending) {
            irisRestorePending = false;
            restoreIrisShaders();
        }
        if (graphicsMenuRequested) {
            graphicsMenuRequested = false;
            openGraphics(mc.currentScreen);
        }
        if (runtimeProbe) {
            runtimeProbe = false;
            if (compatiblePack()) {
                try {
                    session = RemixSession.open(mc.mcDataDir.toPath(), presentHookSeen);
                    LOG.info("RTX Remix native runtime probe initialized successfully.");
                } catch (RuntimeException | LinkageError error) {
                    fail(error);
                }
            }
        }
        if (startOnJoin && mc.theWorld != null && opaqueHookSeen && terrainHookSeen) {
            startOnJoin = false;
            LOG.info(enable());
        }
        if (!wantsTerrain()) return;
        try {
            synchronizeWorld(mc.theWorld);
            if (shadersActive() || mc.gameSettings.anaglyph) {
                LOG.info("RTX Remix paused because a shader pack or anaglyph mode was enabled.");
                disable();
            }
        } catch (RuntimeException | LinkageError error) {
            fail(error);
        }
    }

    public static Runnable closeBeforeDisplay() {
        Runnable finish = session == null ? null : session.deferNativeShutdown();
        shutdown();
        if (finish == null) return null;
        return () -> {
            try {
                finish.run();
                LOG.info("RTX Remix native presentation closed after window destruction.");
            } catch (RuntimeException | LinkageError error) {
                LOG.error("RTX Remix shutdown after display close failed", error);
            }
        };
    }

    public static void shutdown() {
        requested = false;
        terrainReload.cancel();
        irisSuppressed = false;
        irisRestorePending = false;
        if (session == null) return;
        var closing = session;
        session = null;
        try {
            closing.close();
        } catch (RuntimeException | LinkageError error) {
            LOG.error("RTX Remix shutdown failed", error);
        }
    }

    private static boolean compatiblePack() {
        var mods = Loader.instance().getIndexedModList();
        var angelica = mods.get("angelica");
        var lwjgl3ify = mods.get("lwjgl3ify");
        return isCompatiblePack(
                lwjgl3ify == null ? null : lwjgl3ify.getVersion(),
                angelica == null ? null : angelica.getVersion(),
                Boolean.getBoolean("rtxremix.gtnh.allowUnsupportedPack"));
    }

    static boolean isCompatiblePack(String lwjgl3ifyVersion, String angelicaVersion, boolean allowUnsupported) {
        if (lwjgl3ifyVersion == null) return false;
        if (allowUnsupported) return true;
        boolean lwjglOk = "3.0.42".equals(lwjgl3ifyVersion) || "3.1.0".equals(lwjgl3ifyVersion);
        boolean angelicaOk = angelicaVersion == null
                || "2.2.43".equals(angelicaVersion)
                || "2.2.46".equals(angelicaVersion);
        return lwjglOk && angelicaOk;
    }

    private static boolean shadersActive() {
        return angelicaLoaded() && IrisApi.getInstance().isShaderPackInUse();
    }

    private static boolean restoreIrisShaders() {
        try {
            Iris.reload();
            LOG.info("RTX Remix restored Angelica's configured shader pipeline.");
            return true;
        } catch (IOException | RuntimeException | LinkageError error) {
            LOG.warn("RTX Remix could not reload Angelica shaders.", error);
            return false;
        }
    }

    private static void fail(Throwable error) {
        failure = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
        LOG.error("RTX Remix disabled; Minecraft will keep its normal renderer.", error);
        boolean restoreIris = irisSuppressed || irisRestorePending;
        shutdown();
        irisRestorePending = restoreIris;
    }
}
