package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.glsm.GLSMBlend;
import com.gtnewhorizons.angelica.glsm.GLSMEnable;
import com.gtnewhorizons.angelica.glsm.GLSMQueries;
import com.nvidia.rtxremix.CameraInfo;
import com.gtnewhorizons.angelica.glsm.GLSMTextures;
import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Option;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoDistantEXT;
import com.nvidia.rtxremix.LightInfoRectEXT;
import com.nvidia.rtxremix.InteropInfo;
import com.nvidia.rtxremix.PresentInfo;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.StartupInfo;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.core.ChunkManager;
import com.nvidia.rtxremix.core.RemixDomeLight;
import com.nvidia.rtxremix.core.RemixDomeLight.ImageLayout;
import com.nvidia.rtxremix.core.RendererFrameCoordinator;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import com.nvidia.rtxremix.core.RendererFrameCoordinator.LatePass;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.QuadIndexBuffer;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.gtnh.mixin.TessellatorAccessor;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import com.nvidia.rtxremix.minecraft.cloud.CloudShadows;
import com.nvidia.rtxremix.minecraft.gl.GlInterop;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;
import me.eigenraven.lwjgl3ify.core.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.block.material.Material;
import net.minecraft.util.MathHelper;
import net.minecraft.util.ResourceLocation;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.EnumSkyBlock;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.lwjgl.opengl.GL11.GL_QUADS;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.sdl.SDLProperties.SDL_GetPointerProperty;
import static org.lwjgl.sdl.SDLVideo.*;

@Lwjgl3Aware
final class RemixSession implements AutoCloseable, RendererScene.HostResources,
        RendererFrameCoordinator.PrimaryTerrainHost<RemixSession.OpaqueInput, CompositeDepthFrame.Target> {
    private static final float SUN_RADIANCE = 30f;
    static final int TWILIGHT_DIRECT_TICKS = 2;
    static final int GOLDEN_HOUR_DIRECT_TICKS = 8;
    static final int DAY_DIRECT_TICKS = 40;
    static final int TWILIGHT_CLEAR_DOME_TICKS = 6;
    static final int DAY_CLEAR_DOME_TICKS = 40;
    static final float TWILIGHT_SUN_Y_LIMIT = 0.10f;
    static final float GOLDEN_HOUR_SUN_Y_LIMIT = 0.30f;
    private static final int CLOUD_DOME_TICKS = 40;
    private static final double OVERWORLD_SUN_PATH_TILT = UpstreamSkyLights.SUN_PATH_ROTATION_RAD;
    static final float ATMOSPHERE_DOME_EXPOSURE = 1.0f;
    static final float DEFAULT_DAY_AMBIENT_BOOST = 0.0f;
    static final float DEFAULT_NIGHT_AMBIENT_BOOST = 2.5f;
    static final double SKY_AMBIENT_RECT_Y = 325.0;
    static final float SKY_AMBIENT_RECT_SIZE = 8000.0f;
    static final double SKY_AMBIENT_GRID = 256.0;
    private static final boolean NATIVE_RTX_SKY = RemixClient.booleanProperty("rtxremix.gtnh.nativeRtxSky", true);
    private static final ImageLayout ATMOSPHERE_DOME = new ImageLayout(SkyAtmosphere.WIDTH, SkyAtmosphere.HEIGHT,
            TextureFormat.RGBA16_SFLOAT, SkyAtmosphere.WIDTH * SkyAtmosphere.BYTES_PER_PIXEL);
    private static final ImageLayout DIMENSION_DOME = new ImageLayout(32, 16, TextureFormat.RGBA32_SFLOAT,
            32 * 4 * Float.BYTES);
    final TerrainScene terrain;
    private final RendererScene scene;
    private final RemixAPI api;
    private final GlInterop interop;
    private final TerrainComposite composite;
    private final ChestScene chests;
    private final GodforgeScene godforge;
    private final WorldEntityCapture worldEntities;
    private static final boolean DIRECT_ENTITIES = RemixClient.booleanProperty("rtxremix.gtnh.pass0Entities", true);
    private static final boolean REDUCED_PASS0 = RemixClient.booleanProperty("rtxremix.gtnh.pass0ReducedDepth", true);
    private static final boolean PROBE_EARLY_ENTITIES = Boolean.getBoolean("rtxremix.gtnh.probeEarlyEntities");
    private final EarlyEntityProbe earlyProbe = RemixClient.angelicaLoaded() && (DIRECT_ENTITIES || PROBE_EARLY_ENTITIES)
            ? new EarlyEntityProbe() : null;
    private final TessellatorColorHandoff tessellatorColor;
    private final boolean nativePresent;
    private boolean deferNativeShutdown;
    private final boolean directOutputExperiment;
    private boolean directOutputFailed;
    private final OffscreenResizeWindow resizeWindow;
    private final WorldCamera cameraCapture = new WorldCamera();
    private final SceneCamera camera = new SceneCamera();
    private final SceneCamera skyCamera = new SceneCamera();
    private SceneCamera horizonCamera = camera;
    private final PresentInfo present = new PresentInfo();
    final RocketTexturePreload rocketTextures = new RocketTexturePreload();
    private final Runnable presentCall;
    private final NativePresentTiming presentTiming;
    private FramePathStats pathStats = Boolean.getBoolean("rtxremix.gtnh.frameStats") ? new FramePathStats() : null;
    private final QuadIndexBuffer quadIndices = new QuadIndexBuffer(MemoryUtil::memAlloc, MemoryUtil::memFree);
    private final TerrainUploadArena uploadArena = new TerrainUploadArena(4 << 20, MemoryUtil::memAlloc, MemoryUtil::memFree);
    private final RendererFrameCoordinator<CompositeDepthFrame.Target> worldFrame;
    private int sunStep = Integer.MIN_VALUE;
    private int rainStep = Integer.MIN_VALUE;
    private int thunderStep = Integer.MIN_VALUE;
    private float sunX;
    private float sunY;
    private float sunZ;
    private float lastSkyAngle;
    private float lastWeatherOpacity;
    private float lastWeatherIntensity;
    private SkyAtmosphere atmosphere;
    private final SkyCelestials skyCelestials;
    private final OvercastDome overcastDome;
    private final UpstreamProfileDriver profileDriver;
    private final CloudShadows cloudShadows;
    private boolean cloudShadowsFailed;
    private boolean atmosphereFailed;
    private long atmosphereTick = Long.MIN_VALUE;
    private int atmosphereSunStep = Integer.MIN_VALUE;
    private int atmosphereRainStep = Integer.MIN_VALUE;
    private float atmosphereSunY = Float.NaN;
    private float pendingAtmosphereSunY = Float.NaN;
    private Boolean uploadedDomeDay;
    private boolean pendingDomeDay;
    private boolean sunLightActive;
    private boolean moonLightActive;
    private boolean overcastDomeActive;
    private boolean skyAmbientActive;
    private float skyAmbientX = Float.NaN;
    private float skyAmbientZ = Float.NaN;
    private float skyAmbientR = Float.NaN;
    private float skyAmbientG = Float.NaN;
    private float skyAmbientB = Float.NaN;
    private SkyCloudDome.Frame lastCloudFrame;
    private final RetainedLightRegistry<DirectionalLight, LightInfo> directionalLights;
    private final RemixDomeLight skyDome;
    private final Map<Option, String> localGraphics = new EnumMap<>(Option.class);
    private boolean atmosphereCloudLighting;
    private long compositedFrames;
    private long primaryTerrainFrames;
    private long directOutputCandidates;
    private long directOutputHostFallbacks;
    private long pass0OutputCandidates, reducedPass0Candidates;
    private boolean pass0Attempted;
    private boolean submittingPass0;
    private boolean stagedEntities;
    private boolean earlyEntityFailed;
    private long machineCandidates, conditionalLayers;
    private CompositeDepthFrame.Target pass0Target;
    private final DistantScene distantScene;
    private boolean distantTerrain;
    private float hostFarPlane;
    private static final float DISTANT_REMIX_FAR = Math.max(512f, Math.min(8192f,
            Integer.getInteger("rtxremix.gtnh.dhFarPlane", 2048)));
    private float visibleSkyOpacity;
    private float primaryTerrainTicks = Float.NaN;
    private boolean primaryTerrainAttempted;
    private boolean primaryTerrainCovered;
    private boolean partialTerrainVisible;
    private long skippedEmptyTranslucentDraws;
    private long underwaterDepthOnlyDraws;
    private CompositeDepthFrame.Target angelicaDepthOnlyTarget;
    private boolean retainedTerrainColorForDirectOutput;
    private boolean keepBlockEntityBackground;
    private boolean primaryTerrainHasOptics;
    private Predicate<TerrainSection.OpaqueCoverage> angelicaTerrainCoverage;
    private Predicate<TerrainSection.OpaqueCoverage> directTerrainCoverage;
    private Predicate<TerrainSection> angelicaTerrainRange;
    private final SectionColorCoverage sectionColorCoverage = new SectionColorCoverage();
    private long lastPartialCoverageLogNanos;
    private int outputWidth;
    private int outputHeight;
    private int traceWidth;
    private int traceHeight;
    private Map<GraphicsSettings.Option, String> pendingGraphics = Map.of();
    private int framesWaitingForPreset;
    private int framesWaitingForFrameGeneration;
    private int framesWaitingForBounceLimit;
    private boolean offscreenResizePending;
    private boolean waterFailed;
    private boolean loggedTranslucent;
    private boolean loggedUnavailableFrame;
    private boolean waterComposited;
    private final RemixWeather weather = new RemixWeather();
    private WeatherLook weatherLook;
    private final UnderwaterLook underwaterLook;
    private boolean cameraUnderwater;
    private boolean underwaterComposited;
    private boolean chestCaptureReady;
    private boolean chestFailed;
    private int chestParts;
    private boolean godforgeCaptureReady;
    private boolean godforgeFailed;
    private int godforgeRingParts;
    private boolean entityCaptureReady;
    private boolean entityCaptureFailed;
    private boolean templateCaptureFailed;
    private AngelicaTemplateCapture angelicaTemplates;
    private int entityParts;
    private int entityDepthOnlyParts;
    private long entityDepthOnlyFrames;
    private long sameFrameComposites;
    private long lateRasterComposites;
    private long tessellatorHandoffs;
    private long tessellatorReplays;
    private boolean tessellatorHandoffFailed;
    private boolean lateRasterCheckpointFailed;
    private boolean handCheckpointFailed;
    private GeometryDepthMask specialMask;
    private GeometryDepthMask fallbackTranslucencyMask;
    private final List<TerrainScene.DepthGeometry> deferredWaterGeometry = new ArrayList<>();
    private final List<TerrainScene.DepthGeometry> deferredGlassGeometry = new ArrayList<>();
    private final List<TerrainScene.DepthGeometry> deferredFallbackGeometry = new ArrayList<>();
    private final List<TerrainSection.Build> unresolvedTranslucency = new ArrayList<>();
    private int checkedTranslucentSections;
    private int unresolvedTranslucentSections;
    private List<TerrainSection.Build> deferredTranslucentBuilds = List.of();
    private boolean deferredTranslucencyAttempted;
    private boolean translucentDepthOnly;
    private String translucentPassStatus = "pass not reached";
    private long deferredWaterFrames;
    private long translucentDepthOnlyFrames;
    private long skippedTranslucentSorts;
    private long skippedOpaqueTerrainDraws;
    private long deferredGlassFrames;
    private long clearGlassFrames;
    private boolean coveredHostTranslucency;
    private boolean submittingLateScene;
    private boolean deferredTranslucencyFailed;
    private boolean clearGlassPreviewFailed;
    private boolean clearGlassCaptureFailed;
    private GeometryDepthMask machineMask;
    private final GeometryDepthMask.ShapeBatch submittedShapes = new GeometryDepthMask.ShapeBatch();
    private GeometryDepthMask leafMask;
    private GeometryDepthMask distantWaterMask;
    private boolean distantWaterFailed;
    private boolean leafMaskFailed;
    private String[] roomBloomBaseline;
    private static final boolean DIAGNOSTICS = Boolean.getBoolean("rtxremix.gtnh.diagnostics");
    private static final boolean PRIMARY_SCENE = RemixClient.primarySceneEnabled();
    private static final boolean ANGELICA_CHESTS = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.angelicaChests", PRIMARY_SCENE ? "true" : "false"));
    private static final boolean ANGELICA_TRANSLUCENT_DEPTH_ONLY =
            PRIMARY_SCENE && RemixClient.booleanProperty("rtxremix.gtnh.angelicaTranslucentDepthOnly", true);
    private static final boolean ANGELICA_ENTITY_DEPTH_ONLY =
            PRIMARY_SCENE && RemixClient.booleanProperty("rtxremix.gtnh.angelicaEntityDepthOnly", true);
    private static final boolean SKIP_TRANSLUCENT_SORT =
            PRIMARY_SCENE && RemixClient.booleanProperty("rtxremix.gtnh.skipTranslucentSort", true);
    private static final boolean EXPERIMENTAL_SKIP_ANGELICA_OPAQUE_DRAW =
            PRIMARY_SCENE && Boolean.getBoolean("rtxremix.gtnh.experimentalSkipAngelicaOpaqueDraw");
    private static final boolean SEED_REMIX_DEPTH =
            PRIMARY_SCENE && Boolean.getBoolean("rtxremix.gtnh.seedRemixDepth");
    private static final boolean DIRECT_RTX_OUTPUT =
            PRIMARY_SCENE && RemixClient.booleanProperty("rtxremix.gtnh.directRtxOutput", true);
    private static final boolean ANGELICA_PASS0_HANDOFF = DIRECT_RTX_OUTPUT
            && RemixClient.booleanProperty("rtxremix.gtnh.angelicaPass0Handoff", true);
    private static final boolean CAPTURE_FIRST_PERSON = PRIMARY_SCENE && Boolean.getBoolean("rtxremix.gtnh.captureFirstPerson");
    private static final boolean TESSELLATOR_RTX_COLOR = !PRIMARY_SCENE && Boolean.getBoolean("rtxremix.gtnh.tessellatorRtxColor");
    private static final boolean SAME_FRAME_SCENE = TESSELLATOR_RTX_COLOR || PRIMARY_SCENE;
    private static final boolean CAPTURE_WORLD_ENTITIES = SAME_FRAME_SCENE || Boolean.getBoolean("rtxremix.gtnh.captureEntities");
    private static final boolean GODFORGE_RTX = SAME_FRAME_SCENE && RemixClient.booleanProperty("rtxremix.gtnh.godforgeRtx", true);
    static final String DEFAULT_MIN_NVIDIA_DRIVER = "535.00";
    static final String MIN_NVIDIA_DRIVER_PROPERTY = "rtxremix.gtnh.minNvidiaDriver";

    static RemixSession open(Path gameDirectory, boolean presentHookSeen) {
        if (!System.getProperty("os.name").startsWith("Windows")
                || !System.getProperty("os.arch").toLowerCase(Locale.ROOT).matches("amd64|x86_64")) {
            throw new IllegalStateException("Windows x64 is required");
        }
        var capabilities = GL.getCapabilities();
        if (!capabilities.OpenGL45 || !capabilities.GL_EXT_memory_object_win32
                || !capabilities.GL_EXT_semaphore_win32 || !capabilities.GL_NV_timeline_semaphore) {
            throw new IllegalStateException("OpenGL 4.5 and NVIDIA Win32 external-memory/timeline semaphore support are required");
        }
        long window = SDL_GL_GetCurrentWindow();
        if (window == 0) throw new IllegalStateException("No active LWJGL3ify SDL window");
        long hwnd = SDL_GetPointerProperty(SDL_GetWindowProperties(window), SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0);
        if (hwnd == 0) throw new IllegalStateException("LWJGL3ify did not expose a Win32 window");

        Path runtime = gameDirectory.resolve("remix-sdk").toAbsolutePath();
        RuntimeCompatibility.VerifiedRuntime verifiedRuntime = RuntimeCompatibility.verifyRuntimeDirectory(runtime);
        RemixClient.LOG.info(
                "Verified RTX Remix runtime (C API {}): dir={} d3d9='{}' d3d9Sha256={} bridgeSha256={}",
                RuntimeCompatibility.EXPECTED_CAPI_VERSION,
                verifiedRuntime.runtimeDirectory(),
                verifiedRuntime.d3d9ProductName(),
                verifiedRuntime.d3d9Sha256(),
                verifiedRuntime.bridgeSha256());
        ensureDxvkDriverOverride(gameDirectory, System.getProperty(MIN_NVIDIA_DRIVER_PROPERTY));
        String dll = verifiedRuntime.d3d9Dll().toString();
        RemixAPI.redactCommandLineOptions(dll,
                List.of("--username", "--accessToken", "--uuid", "--xuid", "--clientId", "--userProperties"));
        RemixAPI api = RemixAPI.load(dll);
        String nativePresentProp = System.getProperty("rtxremix.gtnh.nativePresent");
        boolean requestedNativePresent = shouldRequestNativePresent(nativePresentProp);
        boolean nativePresent = shouldUseNativePresent(nativePresentProp, presentHookSeen,
                Config.WINDOW_BORDERLESS_REPLACES_FULLSCREEN);
        if (requestedNativePresent && !nativePresent) {
            if (nativePresentProp != null && !nativePresentProp.isBlank()) {
                RemixClient.LOG.warn("Native Remix presentation needs the game-loop hook and LWJGL3ify borderless fullscreen.");
            } else {
                RemixClient.LOG.info("Using OpenGL window presentation (enable LWJGL3ify borderless fullscreen for Vulkan Native Present and DLSS Frame Generation).");
            }
        }
        OffscreenResizeWindow resizeWindow = null;
        if (!nativePresent) {
            var framebuffer = Minecraft.getMinecraft().getFramebuffer();
            try {
                resizeWindow = OffscreenResizeWindow.create(framebuffer.framebufferWidth, framebuffer.framebufferHeight);
                hwnd = resizeWindow.hwnd;
            } catch (RuntimeException | LinkageError error) {
                RemixClient.LOG.warn("Unable to create RTX Remix resize target. Using Minecraft's window size at startup.", error);
            }
        }
        boolean started = false;
        GlInterop interop = null;
        TerrainComposite composite = null;
        try {
            var startup = StartupInfo.builder().hwnd(hwnd).interopImage(true)
                    .forceNoVkSwapchain(!nativePresent).useRemixOwnedChildWindow(nativePresent).build();
            if (nativePresent) MainThreadExec.runOnMainThread(() -> api.startup(startup));
            else api.startup(startup);
            started = true;
            configurePrimaryRayQuery(api);
            api.setConfigVariable("rtx.viewDistance.distanceMode", "0");
            api.setConfigVariable("rtx.playerModel.enableInPrimarySpace", "False");
            api.setConfigVariable("rtx.playerModel.enablePrimaryShadows", "True");
            if (nativePresent) {
                api.setConfigVariable(GraphicsSettings.DLFG_INTERPOLATED_FRAMES, "1");
                api.setConfigVariable(GraphicsSettings.DLFG_ENABLE, "False");
            }
            interop = new GlInterop(api.dxvkGetInteropInfo());
            var frameDepth = new CompositeDepthFrame<CompositeDepthFrame.Target>();
            composite = new TerrainComposite(frameDepth);
            if (nativePresent) RemixClient.LOG.info("RTX Remix native window presentation enabled.");
            return new RemixSession(api, interop, composite, frameDepth, nativePresent, resizeWindow, gameDirectory);
        } catch (RuntimeException | LinkageError error) {
            try {
                if (composite != null) composite.close();
                if (interop != null) interop.destroy();
                if (nativePresent && started) MainThreadExec.runOnMainThread(api::shutdown);
                if (resizeWindow != null && !started) resizeWindow.destroy();
            } catch (RuntimeException | LinkageError cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    static void ensureDxvkDriverOverride(Path gameDirectory, String configuredProperty) {
        boolean explicit = configuredProperty != null && !configuredProperty.isBlank();
        String target = explicit ? configuredProperty.trim() : DEFAULT_MIN_NVIDIA_DRIVER;
        if ("default".equalsIgnoreCase(target) || "strict".equalsIgnoreCase(target)) return;
        try {
            float parsed = Float.parseFloat(target);
            if (!Float.isFinite(parsed) || parsed < 0f) {
                RemixClient.LOG.warn("Ignoring invalid {} value '{}'.", MIN_NVIDIA_DRIVER_PROPERTY, target);
                return;
            }
        } catch (NumberFormatException error) {
            RemixClient.LOG.warn("Ignoring invalid {} value '{}'.", MIN_NVIDIA_DRIVER_PROPERTY, target);
            return;
        }
        Path dxvkConf = gameDirectory.resolve("dxvk.conf");
        try {
            if (!Files.exists(dxvkConf)) {
                Files.createDirectories(gameDirectory);
                String content = "# Managed by RTX Remix for GTNH to allow testing on older NVIDIA drivers." + System.lineSeparator()
                        + "# Override with -D" + MIN_NVIDIA_DRIVER_PROPERTY + "=<ver> (e.g. 535.00, 0.00, or default)." + System.lineSeparator()
                        + "dxvk.nvidiaMinDriver = " + target + System.lineSeparator();
                Files.writeString(dxvkConf, content, StandardCharsets.UTF_8);
                RemixClient.LOG.info("Configured dxvk.nvidiaMinDriver = {} in {}.", target, dxvkConf);
                return;
            }
            var lines = new ArrayList<>(Files.readAllLines(dxvkConf, StandardCharsets.UTF_8));
            int existingIndex = -1;
            for (int i = 0; i < lines.size(); i++) {
                String trimmed = lines.get(i).trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                int eq = trimmed.indexOf('=');
                if (eq > 0 && "dxvk.nvidiaMinDriver".equals(trimmed.substring(0, eq).trim())) {
                    existingIndex = i;
                    break;
                }
            }
            if (existingIndex >= 0) {
                if (!explicit) return;
                String updated = "dxvk.nvidiaMinDriver = " + target;
                if (updated.equals(lines.get(existingIndex).trim())) return;
                lines.set(existingIndex, updated);
            } else {
                lines.add("dxvk.nvidiaMinDriver = " + target);
            }
            Files.write(dxvkConf, lines, StandardCharsets.UTF_8);
            RemixClient.LOG.info("Configured dxvk.nvidiaMinDriver = {} in {}.", target, dxvkConf);
        } catch (IOException error) {
            RemixClient.LOG.warn("Unable to write dxvk.nvidiaMinDriver override to {}.", dxvkConf, error);
        }
    }

    private RemixSession(RemixAPI api, GlInterop interop, TerrainComposite composite,
            CompositeDepthFrame<CompositeDepthFrame.Target> frameDepth, boolean nativePresent,
            OffscreenResizeWindow resizeWindow, Path gameDirectory) {
        this.api = api;
        this.interop = interop;
        this.composite = composite;
        composite.reconstruction(GraphicsSettings.reconstructedColor(api.getConfigVariableResolved("rtx.upscalerType")));
        underwaterLook = new UnderwaterLook(api, gameDirectory);
        this.nativePresent = nativePresent;
        presentCall = () -> api.present(present);
        presentTiming = nativePresent && Boolean.getBoolean("rtxremix.gtnh.presentTiming")
                ? new NativePresentTiming(presentCall, System::nanoTime) : null;
        directOutputExperiment = DIRECT_RTX_OUTPUT && RemixClient.angelicaLoaded()
                && !EXPERIMENTAL_SKIP_ANGELICA_OPAQUE_DRAW;
        this.resizeWindow = resizeWindow;
        scene = new RendererScene(api, RemixClient.booleanProperty("rtxremix.gtnh.retainedTerrain", true));
        directionalLights = scene.skyLights().registry(Function.identity());
        worldFrame = new RendererFrameCoordinator<>(api, nativePresent, this::acquireInterop, this::presentNativeFrame,
                frameDepth, scene.terrain());
        skyDome = scene.skyDome();
        var meshes = new MeshUploader(quadIndices, MemoryUtil::memAlloc, MemoryUtil::memFree);
        chests = new ChestScene(meshes, scene);
        var terrainUploader = new MeshUploader(quadIndices, uploadArena::reserve, uploadArena::release);
        terrain = new TerrainScene(api, terrainUploader, scene, gameDirectory, RemixClient.wantsPhysicalGlass(),
                RemixClient.wantsModFluids(), section ->
                        sectionColorCoverage.waiting(section.x(), section.y(), section.z()));
        distantScene = new DistantScene(scene, meshes, terrain);
        godforge = GODFORGE_RTX ? new GodforgeScene(meshes, scene, terrain::createBlockAtlasEntityMaterial) : null;
        worldEntities = CAPTURE_WORLD_ENTITIES
                ? new WorldEntityCapture(meshes, scene, SAME_FRAME_SCENE, terrain::blockAtlasAlbedo, earlyProbe) : null;
        tessellatorColor = TESSELLATOR_RTX_COLOR && !PRIMARY_SCENE && !RemixClient.angelicaLoaded()
                ? new TessellatorColorHandoff() : null;
        cloudShadows = new CloudShadows(scene);
        skyCelestials = new SkyCelestials(api);
        overcastDome = new OvercastDome(scene.textures(), gameDirectory);
        profileDriver = new UpstreamProfileDriver(api, gameDirectory);
    }

    // Do not compete with visible uploads on a turn or a section reload.
    private int quietTerrainFrames;

    boolean hasTerrainHeadroom() {
        return quietTerrainFrames >= 3 && composite.matchedTerrain();
    }

    void beginWorldFrame() {
        worldFrame.beginWorld();
        distantScene.begin();
        terrain.beginFrame();
        var pressure = terrain.captureStatus();
        if (pathStats != null) pathStats.begin(pressure);
        quietTerrainFrames = pressure.pending() == 0 && pressure.deferred() == 0 && pressure.preparing() == 0
                ? Math.min(3, quietTerrainFrames + 1) : 0;
        weather.reset();
        composite.discardTerrainPreview();
        composite.setNativeRtxSky(false);
        visibleSkyOpacity = 0f;
        angelicaTerrainCoverage = null;
        partialTerrainVisible = false;
        directTerrainCoverage = null;
        pass0Attempted = false;
        stagedEntities = false;
        if (earlyProbe != null) earlyProbe.reset();
        pass0Target = null;
        retainedTerrainColorForDirectOutput = false;
        angelicaTerrainRange = null;
        primaryTerrainCovered = false;
        cameraUnderwater = false;
        underwaterComposited = false;
        waterComposited = false;
        deferredTranslucencyAttempted = false;
        translucentPassStatus = "pass not reached";
        clearDeferredTranslucency();
        chestCaptureReady = false;
        chestParts = 0;
        if (!godforgeCaptureReady && godforge != null) godforge.discardCapture();
        godforgeCaptureReady = false;
        godforgeRingParts = 0;
        if (!entityCaptureReady && worldEntities != null) worldEntities.discardCapture();
        entityCaptureReady = false;
        entityParts = 0;
        entityDepthOnlyParts = 0;
    }

    void render(Minecraft minecraft, float partialTicks, boolean translucentHookSeen) {
        var frame = new OpaqueInput(minecraft, partialTicks, translucentHookSeen, SAME_FRAME_SCENE);
        if (frame.sameFrame()) worldFrame.beginOpaqueCapture(this, frame);
        else worldFrame.renderOpaque(this, frame);
    }

    boolean shadingDistantTerrain() {
        return Float.isFinite(primaryTerrainTicks) && visibleSkyOpacity > 0f && atmosphere != null;
    }

    int lightDistantTerrain(int sun, int sky, int waves, int range) {
        var world = Minecraft.getMinecraft().theWorld;
        glUniform1f(range, cameraUnderwater || unknownDhProjection ? 0f : lodChunks(Minecraft.getMinecraft()) * 16f);
        float rain = world.getRainStrength(primaryTerrainTicks);
        glUniform4f(sun, sunX, sunY, sunZ, 1f - 0.8f * rain);
        atmosphere.uploadHorizon(skyCamera.parameters(), sky);
        // Keep the phase continuous at large coordinates without uploading the full camera position.
        float time = ((world.getTotalWorldTime() & 4095L) + primaryTerrainTicks) / 4096f;
        glUniform3f(waves, (float) (skyCamera.eyeX() % 256), (float) (skyCamera.eyeZ() % 256), time);
        return atmosphere.lightingTexture();
    }

    private static int lodChunks(Minecraft game) {
        // Angelica CameraUniforms.getRenderDistanceInBlocks, default Celeritas tracking.
        return Math.max(1, game.gameSettings.renderDistanceChunks - 1);
    }

    boolean separateDistantLayers() {
        return distantTerrain && composite.hasDistantDepth() && !cameraUnderwater;
    }

    boolean stableDistantDepth() {
        // DH binds the terrain shader before it publishes this frame's depth.
        // Only opt in after observing the optional depth hook on this session.
        return dhProjection != null && !unknownDhProjection && !cameraUnderwater;
    }

    boolean preserveDistantTranslucency() {
        // DH's second fullscreen fade would modify the color after the verified Celeritas pass.
        return distantTerrain && worldFrame.hasLateOpaqueCapture() && !deferredTranslucentBuilds.isEmpty();
    }

    void distantBuffer(byte[] data, int x, int y, int z) {
        if (Float.isFinite(primaryTerrainTicks) && !primaryTerrainAttempted) distantScene.capture(data,x,y,z);
    }

    // DH is optional. Read the actual matrix because RenderUtil may clamp the near plane
    // independently of DhApiRenderParam.nearClipPlane.
    private java.lang.reflect.Field dhProjection, dh22, dh23;
    private boolean unknownDhProjection;

    void distantDepth(int texture, int color, Object param) {
        if (unknownDhProjection || !distantTerrain || primaryTerrainAttempted || param == null || texture <= 0) return;
        try {
            if (dhProjection == null) {
                dhProjection = param.getClass().getField("dhProjectionMatrix");
                dh22 = dhProjection.getType().getField("m22");
                dh23 = dhProjection.getType().getField("m23");
                RemixClient.LOG.info("Using Distant Horizons depth texture {} for LOD visibility", texture);
            }
            Object matrix = dhProjection.get(param);
            // Sample the live GL clip control before DH restores host state. Forge17
            // can use a reversed projection with the default [-1,1] clip range.
            if (matrix != null) {
                composite.distantColor(color);
                composite.distantDepth(texture, dh22.getFloat(matrix), dh23.getFloat(matrix),
                        glGetInteger(GL_CLIP_DEPTH_MODE) == GL_ZERO_TO_ONE);
            }
        } catch (ReflectiveOperationException | IllegalArgumentException error) {
            unknownDhProjection = true;
            RemixClient.LOG.warn("Unknown DH projection, retaining raster LODs", error);
        }
    }

    void distantTerrainApplied() {
        if (Float.isFinite(primaryTerrainTicks) && !primaryTerrainAttempted) distantTerrain = true;
    }

    void distantTerrainFaded(float start, float end) {
        if (distantTerrain && Float.isFinite(primaryTerrainTicks) && pass0Target == null) {
            composite.distantFade(start, end);
        }
    }

    int renderHostOpaqueTerrain(Minecraft game, float partialTicks, IntSupplier draw) {
        distantTerrain = false;
        if (PRIMARY_SCENE) primaryTerrainTicks = partialTicks;
        primaryTerrainAttempted = false;
        keepBlockEntityBackground = false;
        primaryTerrainHasOptics = false;
        primaryTerrainCovered = false;
        angelicaDepthOnlyTarget = null;
        try {
            int rendered = RemixClient.angelicaLoaded() ? draw.getAsInt() : renderHorizonFog(game, partialTicks, draw);
            if (!primaryTerrainAttempted && distantTerrain && beginTerrainAssessment(game)) {
                var target = prepareTarget(new OpaqueInput(game, primaryTerrainTicks, false, true));
                if (composite.supportsPrimaryTerrain(target)) angelicaDepthOnlyTarget = target;
            }
            if (pass0Target == null && (primaryTerrainCovered || angelicaDepthOnlyTarget != null)) {
                checkpointPrimaryTerrain(game);
            }
            return rendered;
        } finally {
            primaryTerrainTicks = Float.NaN;
            angelicaDepthOnlyTarget = null;
        }
    }

    void assessPrimaryTerrain(Minecraft game, Predicate<TerrainSection.OpaqueCoverage> covered) {
        assessPrimaryTerrain(game, () -> covered.test(terrain::coversOpaque));
    }

    private void assessPrimaryTerrain(Minecraft game, BooleanSupplier covered) {
        if (!beginTerrainAssessment(game)) return;
        var input = new OpaqueInput(game, primaryTerrainTicks, false, true);
        primaryTerrainCovered = worldFrame.beginPrimaryTerrainCapture(this, input, covered);
    }

    private boolean assessAngelicaSection(int x, int y, int z, Object owner, int buildTime) {
        var status = terrain.opaqueStatus(x, y, z, owner, buildTime);
        if (status == ChunkManager.OpaqueStatus.WITH_OPTICS) primaryTerrainHasOptics = true;
        return status != ChunkManager.OpaqueStatus.INCOMPLETE;
    }

    static boolean useSectionBackground(boolean direct, boolean underwater, boolean nativeDepth,
            BooleanSupplier blockEntityDraws) {
        return direct && !underwater && !nativeDepth && blockEntityDraws.getAsBoolean();
    }

    void assessAngelicaTerrain(Minecraft game, Predicate<TerrainSection.OpaqueCoverage> covered,
            Predicate<TerrainSection.OpaqueCoverage> collectCoverage, Predicate<TerrainSection> withinRange,
            BooleanSupplier blockEntityDraws, boolean reloadPending) {
        angelicaTerrainRange = withinRange;
        if (!reloadPending) {
            // Blending a block entity needs raster color, but does not invalidate verified terrain.
            assessPrimaryTerrain(game, () -> {
                keepBlockEntityBackground = useSectionBackground(directOutputExperiment && !directOutputFailed,
                        cameraUnderwater, previousImagesMatchTarget(angelicaDepthOnlyTarget), blockEntityDraws);
                return covered.test(this::assessAngelicaSection);
            });
            if (directOutputExperiment && !directOutputFailed && primaryTerrainCovered) directTerrainCoverage = covered;
            if ((!primaryTerrainCovered || keepBlockEntityBackground || sectionColorCoverage.needsPreview())
                    && angelicaDepthOnlyTarget != null) {
                angelicaTerrainCoverage = collectCoverage;
            }
            return;
        }
        if (!beginTerrainAssessment(game)) return;
        // The previous atlas cannot be used during a reload, but the frame still belongs to RTX.
        var target = prepareTarget(new OpaqueInput(game, primaryTerrainTicks, false, true));
        if (composite.supportsPrimaryTerrain(target)) angelicaDepthOnlyTarget = target;
    }

    private boolean beginTerrainAssessment(Minecraft game) {
        if (!Float.isFinite(primaryTerrainTicks) || primaryTerrainAttempted) return false;
        primaryTerrainAttempted = true;
        if (distantTerrain) composite.markDistantTerrain(currentCompositeTarget(game.getFramebuffer()));
        return RemixClient.canCheckpointWorldRaster()
                && (underwaterEnabled() || !game.renderViewEntity.isInsideOfMaterial(Material.water))
                && !game.renderViewEntity.isInsideOfMaterial(Material.lava);
    }

    void tryAngelicaPass0(Minecraft game, BooleanSupplier emptyTranslucency, BooleanSupplier blockEntityDraws,
            Consumer<Predicate<TileEntity>> blockEntities) {
        if (!ANGELICA_PASS0_HANDOFF || !directOutputExperiment || pass0Attempted
                || !Float.isFinite(primaryTerrainTicks) || sectionColorCoverage.needsPreview()) return;
        // The solid and cutout callbacks share one opportunity to run before host terrain rasterization.
        // Early draws bypass the coverage query that enables the visible sky.
        pass0Attempted = true;
        boolean pass0Eligible = !primaryTerrainHasOptics && composite.matchedTerrain() && !directOutputFailed && !CAPTURE_FIRST_PERSON
                && !cameraUnderwater && directTerrainCoverage != null && worldFrame.hasOpaqueCapture()
                && interop.colorOutputMarked() && composite.canTryPass0()
                && pass0Images(angelicaDepthOnlyTarget, outputWidth, outputHeight, traceWidth, traceHeight)
                && game.gameSettings.thirdPersonView == 0 && game.renderViewEntity == game.thePlayer
                && supportsAtmosphere(game) && game.theWorld.getRainStrength(primaryTerrainTicks) <= 0f
                && game.theWorld.loadedEntityList.size() - 1 <= EarlyEntityProbe.LIMIT
                && emptyTranslucency.getAsBoolean();
        // Angelica's render lists include both visible-section and global TESRs. The loaded-world list
        // also includes unrelated chunks, and can lag the renderer when a tile has just been replaced.
        boolean checkBackground = keepBlockEntityBackground && checkEntityLayers() && primaryTerrainCovered
                && !directOutputFailed && interop.colorOutputMarked() && !cameraUnderwater
                && (!distantTerrain || separateDistantLayers())
                && game.gameSettings.thirdPersonView == 0 && game.renderViewEntity == game.thePlayer;
        if (!pass0Eligible && !checkBackground && !PROBE_EARLY_ENTITIES) return;
        boolean inspect = earlyProbe != null && !earlyEntityFailed && entityCaptureReady && worldFrame.hasOpaqueCapture();
        boolean listed = keepBlockEntityBackground || blockEntityDraws.getAsBoolean();
        if (inspect) {
            try {
                Consumer<Predicate<TileEntity>> candidates = listed ? blockEntities : ignored -> {};
                int modelLimit = (pass0Eligible || PROBE_EARLY_ENTITIES) ? EarlyEntityProbe.LIMIT : 0;
                if (!earlyProbe.inspectTiles(game.theWorld, camera, candidates, modelLimit)) return;
                if (checkBackground && !earlyProbe.needsBlockEntityBackground()) {
                    keepBlockEntityBackground = false;
                    angelicaTerrainCoverage = null;
                }
            } catch (RuntimeException | LinkageError error) {
                disableEarlyEntities(error);
                return;
            }
        }
        if (inspect && (PROBE_EARLY_ENTITIES || pass0Eligible)) {
            try {
                earlyProbe.capture(game.theWorld, game.renderViewEntity, camera, primaryTerrainTicks, worldEntities);
            } catch (RuntimeException | LinkageError error) {
                disableEarlyEntities(error);
                return;
            }
        }
        if (!pass0Eligible) return;
        boolean populated = listed || !game.theWorld.loadedTileEntityList.isEmpty();
        for (Object entity : game.theWorld.loadedEntityList) {
            if (entity != game.renderViewEntity) {
                populated = true;
                break;
            }
        }
        if (populated && (!checkEntityLayers() || !entityCaptureReady || !chestCaptureReady)) return;
        // Empty reduced-depth scenes already have a verified late direct path with exact host depth.
        if (!populated && !previousImagesMatchTarget(angelicaDepthOnlyTarget)) return;
        if (populated) {
            try {
                if (!earlyProbe.stage(worldEntities, chests, camera)) return;
            } catch (RuntimeException | LinkageError error) {
                disableEarlyEntities(error);
                return;
            }
            stagedEntities = true;
        }
        submittingPass0 = true;
        try {
            worldFrame.submitCapturedOpaque();
        } finally {
            submittingPass0 = false;
            // Submission consumes the late capture even if no GPU fallback query could be armed.
            // In that case both host terrain passes must still write color and depth.
            if (pass0Target == null) angelicaDepthOnlyTarget = null;
        }
    }

    void drawAngelicaOpaqueTerrain(Runnable draw) {
        if (pass0Target != null) {
            if (pass0Target.equals(currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer()))
                    && composite.drawPass0Fallback(pass0Target, draw)) return;
            draw.run();
            return;
        }
        if (angelicaDepthOnlyTarget == null) {
            draw.run();
            return;
        }
        // Vanilla DH fades host color at sortAndRender TAIL. When separateDistantLayers() cancels
        // that fade, covered near terrain can use depth-only rendering to skip host fragment shading.
        // Retain the host color for the final two blend frames, including the first fully ready frame.
        if ((distantTerrain && !separateDistantLayers() && !cameraUnderwater)
                || (angelicaTerrainCoverage != null && sectionColorCoverage.needsPreview())) {
            retainedTerrainColorForDirectOutput = true;
            draw.run();
            return;
        }
        // Fully covered terrain can use the existing depth-only path at reduced RTX resolution.
        // Submerged views never use whole-frame direct output. Keep depth for water and entity occlusion.
        if (directOutputExperiment && !directOutputFailed && (keepBlockEntityBackground
                || !primaryTerrainCovered || !interop.colorOutputMarked()
                || (!cameraUnderwater && previousImagesMatchTarget(angelicaDepthOnlyTarget)))) {
            retainedTerrainColorForDirectOutput = true;
            draw.run();
            return;
        }
        if (EXPERIMENTAL_SKIP_ANGELICA_OPAQUE_DRAW && primaryTerrainCovered && !cameraUnderwater) {
            skippedOpaqueTerrainDraws++;
            return;
        }
        if (cameraUnderwater) underwaterDepthOnlyDraws++;
        drawAngelicaDepthOnly(draw);
    }

    boolean shouldSkipTranslucentSort(Minecraft game, int x, int y, int z, Object owner, int buildTime) {
        if (!SKIP_TRANSLUCENT_SORT || deferredTranslucencyFailed || game.renderViewEntity == null) return false;
        boolean water = waterAllowed(game);
        boolean glass = glassAllowed(game);
        if (!water && !glass) return false;
        if (!terrain.ownsTranslucentSection(x, y, z, owner, buildTime, water, glass)) return false;
        skippedTranslucentSorts++;
        return true;
    }

    static int drawAngelicaDepthOnly(IntSupplier draw) {
        var mask = GLSMBlend.getColorMask();
        boolean red = mask.red, green = mask.green, blue = mask.blue, alpha = mask.alpha;
        if (!red && !green && !blue && !alpha) return draw.getAsInt();
        GLSMBlend.glColorMask(false, false, false, false);
        try {
            return draw.getAsInt();
        } finally {
            GLSMBlend.glColorMask(red, green, blue, alpha);
        }
    }

    static void drawAngelicaDepthOnly(Runnable draw) {
        var mask = GLSMBlend.getColorMask();
        boolean red = mask.red, green = mask.green, blue = mask.blue, alpha = mask.alpha;
        if (!red && !green && !blue && !alpha) {
            draw.run();
            return;
        }
        GLSMBlend.glColorMask(false, false, false, false);
        try {
            draw.run();
        } finally {
            GLSMBlend.glColorMask(red, green, blue, alpha);
        }
    }

    boolean drawAngelicaDepthOnly(BooleanSupplier draw) {
        var mask = GLSMBlend.getColorMask();
        boolean red = mask.red, green = mask.green, blue = mask.blue, alpha = mask.alpha;
        if (!red && !green && !blue && !alpha) return draw.getAsBoolean();
        GLSMBlend.glColorMask(false, false, false, false);
        try {
            boolean queued = draw.getAsBoolean();
            if (queued) entityDepthOnlyParts++;
            return queued;
        } finally {
            GLSMBlend.glColorMask(red, green, blue, alpha);
        }
    }

    private boolean wantsAngelicaEntityDepthOnly() {
        if (stagedEntities || !ANGELICA_ENTITY_DEPTH_ONLY || !RemixClient.angelicaLoaded()
                || !composite.hasCoveredTerrainPreview()) return false;
        var target = currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer());
        return target != null && composite.hasCoveredTerrainPreview(target);
    }

    private void checkpointPrimaryTerrain(Minecraft game) {
        if (clearGlassPreviewFailed) return;
        try {
            var target = currentCompositeTarget(game.getFramebuffer());
            if (target != null && (target.equals(angelicaDepthOnlyTarget) || worldFrame.hasOpaqueCapture(target))) {
                // Keeping raster color for direct-output fallback does not revoke RTX terrain coverage.
                var preview = TerrainComposite.TerrainPreview.UNVERIFIED;
                if (primaryTerrainCovered && target.equals(angelicaDepthOnlyTarget)) {
                    preview = retainedTerrainColorForDirectOutput ? TerrainComposite.TerrainPreview.COVERED_WITH_COLOR
                            : TerrainComposite.TerrainPreview.DEPTH_ONLY;
                }
                composite.captureTerrainPreview(target, preview);
            }
        } catch (RuntimeException | LinkageError error) {
            clearGlassPreviewFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot checkpoint the host terrain depth. Keeping the host clear-glass layer.", error);
        }
    }

    record OpaqueInput(Minecraft minecraft, float partialTicks, boolean translucentHookSeen, boolean sameFrame) {}

    @Override
    public CompositeDepthFrame.Target prepareTarget(OpaqueInput frame) {
        var minecraft = frame.minecraft();
        var framebuffer = minecraft.getFramebuffer();
        var target = canPresent(minecraft) ? currentCompositeTarget(framebuffer) : null;
        if (target == null) {
            if (DIAGNOSTICS && !loggedUnavailableFrame) {
                RemixClient.LOG.info("RTX frame unavailable: missing or incompatible draw framebuffer={}",
                        framebuffer == null ? 0 : framebuffer.framebufferObject);
                loggedUnavailableFrame = true;
            }
            return null;
        }
        loggedUnavailableFrame = false;
        return target;
    }

    @Override
    public CameraInfo captureCamera(OpaqueInput frame) {
        applyGraphicsSettings();
        var view = cameraCapture.capture(camera, frame.minecraft().renderViewEntity, frame.partialTicks());
        hostFarPlane = camera.parameters().farPlane;
        boolean submerged = underwaterEnabled() && terrain.optics().isWaterAtCamera(frame.minecraft().theWorld,
                camera.eyeX(), camera.eyeY(), camera.eyeZ());
        if (submerged && weatherLook != null) weatherLook.restore();
        underwaterLook.update(submerged, terrain::waterCameraMedium);
        cameraUnderwater = underwaterLook.active();
        if (distantTerrain && composite.hasDistantDepth() && supportsAtmosphere(frame.minecraft())
                && !cameraUnderwater && !unknownDhProjection) {
            camera.parameters().farPlane = Math.max(hostFarPlane, DISTANT_REMIX_FAR);
        }
        horizonCamera = camera;
        chestCaptureReady = !chestFailed && (!RemixClient.angelicaLoaded() || ANGELICA_CHESTS);
        godforgeCaptureReady = godforge != null && !godforgeFailed;
        entityCaptureReady = worldEntities != null && !entityCaptureFailed;
        var params = camera.parameters();
        composite.setProjection(params.fovYInDegrees, params.aspect);
        composite.setRemixFarPlane(params.farPlane);
        return view;
    }

    @Override
    public int publishTerrain(OpaqueInput frame, CompositeDepthFrame.Target target, boolean capturedTranslucency) {
        var minecraft = frame.minecraft();
        if (!terrain.prepare(minecraft, camera.eyeX(), camera.eyeY(), camera.eyeZ())) return 0;
        boolean canUseWater = waterAllowed(minecraft);
        boolean canUseGlass = glassAllowed(minecraft);
        coveredHostTranslucency = !deferredTranslucencyFailed && (canUseWater || canUseGlass) && frame.sameFrame()
                && capturedTranslucency && terrain.collectTranslucentGeometry(deferredTranslucentBuilds,
                        canUseWater ? deferredWaterGeometry : deferredFallbackGeometry,
                        canUseGlass ? deferredGlassGeometry : deferredFallbackGeometry, deferredFallbackGeometry,
                        unresolvedTranslucency);
        checkedTranslucentSections = deferredTranslucentBuilds.size();
        unresolvedTranslucentSections = unresolvedTranslucency.size();
        // With the camera too close, an unresolved box may be clipped before it can mask host geometry.
        boolean nearUnresolved = unresolvedTranslucency.stream().anyMatch(section -> GeometryDepthMask.nearSectionBounds(camera, section));
        if (nearUnresolved) {
            coveredHostTranslucency = false;
            deferredWaterGeometry.clear();
            deferredGlassGeometry.clear();
        }
        boolean deferredWater = coveredHostTranslucency && !deferredWaterGeometry.isEmpty();
        boolean deferredGlass = coveredHostTranslucency && !deferredGlassGeometry.isEmpty();
        boolean terrainPreview = composite.terrainPreviewDepth(target) != 0;
        boolean partialAngelica = terrainPreview && angelicaTerrainCoverage != null;
        if (partialAngelica) collectSectionColorCoverage();
        else sectionColorCoverage.clear();
        boolean clearGlass = canUseGlass && submittingLateScene && terrainPreview && !deferredTranslucencyFailed
                && (partialAngelica || (primaryTerrainCovered
                        && (RemixClient.angelicaLoaded() || coveredHostTranslucency || unresolvedTranslucency.isEmpty())));
        boolean enableWater = deferredWater || (canUseWater && !frame.sameFrame() && frame.translucentHookSeen());
        // The outer chunk ring can lack renderable neighbors. Let the LOD fill uncovered rays there.
        int lodChunks = lodChunks(minecraft);
        boolean distantDrawn = false;
        if (distantTerrain && composite.hasDistantDepth() && supportsAtmosphere(minecraft) && !cameraUnderwater
                && !unknownDhProjection) {
            float sunlight = Math.min(1f, Math.max(0f, sunY * 4f))
                    * (1f - minecraft.theWorld.getRainStrength(frame.partialTicks()));
            composite.distantLayers(camera.parameters(), lodChunks * 16f, sunX, sunY, sunZ, sunlight);
            if (distantScene.draw(camera, lodChunks, minecraft.theWorld)) {
                var rim = distantScene.rim();
                composite.distantRtx(lodChunks * 16f, (float)(rim.cx - camera.eyeX()),
                        (float)(rim.cz - camera.eyeZ()), rim.land, rim.water, distantScene.submittedAll());
                distantDrawn = true;
            }
        } else {
            distantScene.hideAll();
        }
        int drawn = terrain.drawPrepared(camera.eyeX(), camera.eyeY(), camera.eyeZ(), camera.originX(), camera.originZ(), enableWater,
                deferredGlass, clearGlass,
                enabled(Option.SOLID_LEAVES) && !RemixClient.angelicaLoaded() && !leafMaskFailed, angelicaTerrainRange,
                partialAngelica && !primaryTerrainCovered
                        ? section -> sectionColorCoverage.keepResidentGlass(section.x(), section.y(), section.z()) : null);
        return drawn == 0 && distantDrawn ? 1 : drawn;
    }

    private void collectSectionColorCoverage() {
        var queue = terrain.captureStatus();
        sectionColorCoverage.reset(camera.eyeX(), camera.eyeZ(), queue.pending() != 0 || queue.deferred() != 0);
        int[] counts = new int[2]; // [0]=ready, [1]=pending
        StringBuilder samples = null;
        long now = System.nanoTime();
        long interval = DIAGNOSTICS ? 2_000_000_000L : 30_000_000_000L;
        boolean logSample = now - lastPartialCoverageLogNanos >= interval;
        if (logSample) samples = new StringBuilder();
        final StringBuilder sampleOut = samples;
        boolean recognized = angelicaTerrainCoverage.test((x, y, z, owner, buildTime) -> {
            boolean ready = terrain.hasLiveOpaque(x, y, z, owner, buildTime);
            sectionColorCoverage.mark(x, y, z, ready);
            if (ready) {
                counts[0]++;
            } else {
                counts[1]++;
                if (sampleOut != null && counts[1] <= 4) {
                    if (sampleOut.length() > 0) sampleOut.append(", ");
                    double dx = x + 8 - camera.eyeX();
                    double dz = z + 8 - camera.eyeZ();
                    int dist = (int) Math.round(Math.hypot(dx, dz));
                    sampleOut.append('(');
                    if (DIAGNOSTICS) sampleOut.append(x >> 4).append(',').append(y >> 4).append(',').append(z >> 4);
                    sampleOut.append(" d=").append(dist).append("m ")
                            .append(terrain.diagnoseOpaque(x, y, z, owner, buildTime)).append(')');
                }
            }
            return ready;
        });
        partialTerrainVisible = recognized && counts[0] > 0;
        if (!recognized) sectionColorCoverage.clear();
        if (logSample) {
            lastPartialCoverageLogNanos = now;
            if (!DIAGNOSTICS) {
                if (!recognized || counts[1] != 0) {
                    RemixClient.LOG.info("RTX terrain coverage: recognized={}, ready={}, pending={}, samples=[{}]",
                            recognized, counts[0], counts[1], sampleOut);
                }
                return;
            }
            RemixClient.LOG.info("RTX partial terrain coverage: recognized={}, ready={}, pending={}, eye=({}, {}, {}), samples=[{}]",
                    recognized, counts[0], counts[1],
                    Math.round(camera.eyeX()), Math.round(camera.eyeY()), Math.round(camera.eyeZ()),
                    sampleOut);
        }
    }

    private boolean waterAllowed(Minecraft game) {
        return enabled(Option.REFRACTIVE_WATER) && !waterFailed && RemixClient.supportsWater()
                && (cameraUnderwater || !game.renderViewEntity.isInsideOfMaterial(Material.water))
                && !game.renderViewEntity.isInsideOfMaterial(Material.lava);
    }

    private boolean glassAllowed(Minecraft game) {
        return RemixClient.wantsPhysicalGlass() && (cameraUnderwater || !game.renderViewEntity.isInsideOfMaterial(Material.water))
                && !game.renderViewEntity.isInsideOfMaterial(Material.lava);
    }

    private boolean underwaterEnabled() {
        return PRIMARY_SCENE && enabled(Option.REFRACTIVE_WATER) && !waterFailed
                && RemixClient.supportsWater() && underwaterLook.available();
    }

    boolean drewUnderwater() { return underwaterComposited; }

    @Override
    public boolean prepareTerrainCoverage(OpaqueInput frame, CompositeDepthFrame.Target target) {
        if (!composite.supportsPrimaryTerrain(target)) return false;
        if (!cameraUnderwater && frame.minecraft().renderViewEntity.isInsideOfMaterial(Material.water)) return false;
        // Retain the host depths even if part of the current terrain generation is still being built.
        if (RemixClient.angelicaLoaded()) angelicaDepthOnlyTarget = target;
        return terrain.prepare(frame.minecraft(), camera.eyeX(), camera.eyeY(), camera.eyeZ());
    }

    @Override
    public int publishEntities(OpaqueInput frame) {
        if (earlyProbe != null && !stagedEntities) earlyProbe.finish();
        chestParts = submitChestParts(frame.minecraft());
        godforgeRingParts = submitGodforgeParts(frame.minecraft());
        if (worldEntities != null) {
            if (entityCaptureReady) {
                try {
                    entityParts = worldEntities.publish(frame.minecraft().theWorld, camera);
                    if (worldEntities.viewModelParts() > 0) api.setupCamera(camera.viewModelInfo());
                } catch (RuntimeException | LinkageError error) {
                    disableWorldEntityCapture(error);
                }
            }
            if (!entityCaptureReady || entityCaptureFailed) worldEntities.clearWorld();
        }
        return chestParts + godforgeRingParts + entityParts;
    }

    @Override
    public void prepareEnvironment(OpaqueInput frame, CompositeDepthFrame.Target target) {
        var game = frame.minecraft();
        var world = game.theWorld;
        boolean atmospheric = supportsAtmosphere(game) && !atmosphereFailed;
        if (pendingGraphics.isEmpty()) {
            profileDriver.update(atmospheric, world.getWorldTime(),
                    world.getRainStrength(frame.partialTicks()), world.getWeightedThunderStrength(frame.partialTicks()),
                    cameraUnderwater, isInCave(game), currentBiomeName(game),
                    game.gameSettings.renderDistanceChunks, distantTerrain, System.nanoTime());
            if (!profileDriver.active() && !cameraUnderwater) {
                if (weatherLook == null) weatherLook = new WeatherLook(api);
                weatherLook.update(world.getRainStrength(frame.partialTicks()),
                        world.getWeightedThunderStrength(frame.partialTicks()));
            }
        }
        if (resizeWindow != null) {
            try {
                offscreenResizePending |= resizeWindow.resize(target.width(), target.height());
            } catch (RuntimeException | LinkageError error) {
                RemixClient.LOG.warn("Unable to resize the RTX Remix target to {}×{}.",
                        target.width(), target.height(), error);
            }
        }
        terrain.drawEntityLights(frame.minecraft(), camera, frame.partialTicks());
        submitSky(frame.minecraft(), frame.partialTicks());
        prepareAerialPerspective(frame.minecraft(), frame.partialTicks());
        updateMachineBloom(frame.minecraft());

        // These masks use only host geometry and the camera already published for this frame.
        // Record them before the GL wait on Vulkan. Only the final composite needs the RTX images.
        if (submittingLateScene && !submittingPass0) {
            preparedShapeDepth = prepareShapeDepth(target, PRIMARY_SCENE && RemixClient.angelicaLoaded());
            preparedDeferred = prepareDeferredTranslucentComposite(target, composite.terrainPreviewDepth(target));
            preparedMaskTarget = target;
        }
    }

    private CompositeDepthFrame.Target preparedMaskTarget;
    private int preparedShapeDepth;
    private TerrainComposite.DeferredTranslucency preparedDeferred;

    private int prepareShapeDepth(CompositeDepthFrame.Target target, boolean requireTerrainCoverage) {
        var machines = requireTerrainCoverage ? List.<TerrainScene.DepthGeometry>of() : terrain.visibleMachines();
        submittedShapes.clear();
        chests.collectSubmittedDepth(submittedShapes, camera);
        if (godforge != null) godforge.collectSubmittedDepth(submittedShapes, camera);
        if (worldEntities != null) worldEntities.collectSubmittedDepth(submittedShapes, camera);
        int shapeDepth = 0;
        if (!machines.isEmpty() || !submittedShapes.isEmpty()) {
            if (machineMask == null) machineMask = new GeometryDepthMask();
            shapeDepth = machineMask.renderShapes(target.width(), target.height(), camera, machines,
                    !RemixClient.angelicaLoaded(), submittedShapes);
        }
        return shapeDepth;
    }

    @Override
    public boolean hasTranslucentGeometry() { return !terrain.visibleWater().isEmpty(); }

    @Override
    public boolean compositeOpaque(CompositeDepthFrame.Target target, InteropInfo images, int terrainSections,
            boolean keepHostDepth, boolean preserveLaterRaster) {
        boolean directOutputAvailable = directOutputExperiment && !directOutputFailed;
        boolean verifyNativeOutput = directOutputAvailable && (submittingPass0 || retainedTerrainColorForDirectOutput);
        boolean checkNativeAlpha = directOutputAvailable && interop.colorOutputMarked();
        if (interop.getTexture() == 0 || interop.getDepthTexture() == 0) {
            if (verifyNativeOutput) directOutputHostFallbacks++;
            return false;
        }
        if (verifyNativeOutput && !checkNativeAlpha) {
            directOutputHostFallbacks++;
            if (godforge != null) godforge.drawDeferredOverlays();
            return false;
        }
        float hostFar = hostFarPlane > 0f ? hostFarPlane : camera.parameters().farPlane;
        if (submittingPass0) {
            var params = camera.parameters();
            if (stagedEntities && !earlyProbe.published(entityParts, chestParts)) return false;
            if (terrainSections == 0 || keepHostDepth || preserveLaterRaster
                    || !pass0Images(target, images.width, images.height, images.depthWidth, images.depthHeight)
                    || (!stagedEntities && (images.depthWidth != target.width() || images.depthHeight != target.height()))
                    || !directTerrainCoverage.test(terrain::coversOpaqueWithoutOptics)
                    || !composite.drawPass0(target, interop.getTexture(), interop.getDepthTexture(),
                            params.nearPlane, hostFar)) return false;
            if (stagedEntities && earlyProbe.machineScene()) machineCandidates++;
            pass0Target = target;
            pass0OutputCandidates++;
            if (images.depthWidth != target.width() || images.depthHeight != target.height()) reducedPass0Candidates++;
            compositedFrames++;
            return true;
        }
        if (DIAGNOSTICS && compositedFrames == 30) logFrame(images);
        boolean requireTerrainCoverage = PRIMARY_SCENE && RemixClient.angelicaLoaded();
        int shapeDepth = preparedMaskTarget == target ? preparedShapeDepth : prepareShapeDepth(target, requireTerrainCoverage);
        int leafDepth = 0;
        if (!composite.hasHandBackground() && !terrain.distantLeaves().isEmpty() && !leafMaskFailed) {
            try {
                if (leafMask == null) leafMask = new GeometryDepthMask();
                leafDepth = leafMask.renderLeaves(target.width(), target.height(), camera, terrain.distantLeaves());
            } catch (RuntimeException | LinkageError error) {
                leafMaskFailed = true;
                RemixClient.LOG.warn("RTX Remix distant leaf mask unavailable. Using cutout foliage.", error);
            }
        }
        var params = camera.parameters();
        int previewDepth = composite.terrainPreviewDepth(target);
        if (angelicaTerrainCoverage != null && previewDepth != 0) {
            composite.setSectionColorCoverage(sectionColorCoverage, params, camera.originX(), camera.originZ());
        }
        var handoff = tessellatorColor != null && tessellatorColor.attempted() ? tessellatorColor : null;
        var deferred = !preserveLaterRaster ? null : preparedMaskTarget == target
                ? preparedDeferred : prepareDeferredTranslucentComposite(target, previewDepth);
        boolean seedNativeDepth = SEED_REMIX_DEPTH && requireTerrainCoverage && preserveLaterRaster
                && !EXPERIMENTAL_SKIP_ANGELICA_OPAQUE_DRAW
                && images.depthWidth == target.width() && images.depthHeight == target.height();
        var output = checkNativeAlpha ? TerrainComposite.WorldOutput.CHECK_ALPHA : TerrainComposite.WorldOutput.HYBRID;
        if (directOutputAvailable && checkNativeAlpha) {
            boolean needsHost = directTerrainCoverage == null || !preserveLaterRaster || keepHostDepth
                    || previewDepth == 0 || terrainSections == 0;
            boolean hasOptics = cameraUnderwater || coveredHostTranslucency || deferred != null
                    || !terrain.visibleClearGlass().isEmpty();
            if (pathStats != null) pathStats.late(hasOptics, shapeDepth != 0, needsHost, weather.hasPendingDraws());
            boolean opaqueOnly = !needsHost && !hasOptics && shapeDepth == 0 && !weather.hasPendingDraws();
            if (opaqueOnly && imagesColorMatchesTarget(images, target) && supportsAtmosphere(Minecraft.getMinecraft())
                    && directTerrainCoverage.test(terrain::coversOpaque)) {
                output = TerrainComposite.WorldOutput.DIRECT_IF_COVERED;
                directOutputCandidates++;
            }
        }
        if (!distantWaterFailed && !distantScene.waterMasks().isEmpty()) {
            try {
                if (distantWaterMask == null) distantWaterMask = new GeometryDepthMask();
                int front = distantWaterMask.renderDistantWater(target.width(), target.height(), camera, distantScene.waterMasks());
                composite.distantWater(front, params, waterDaylight(Minecraft.getMinecraft()), number(Option.WATER_SCATTERING) / 100f);
            } catch (RuntimeException | LinkageError error) {
                distantWaterFailed = true;
                RemixClient.LOG.warn("RTX distant water mask unavailable, retaining DH fallback", error);
            }
        }
        if (!composite.drawTerrain(target, interop.getTexture(), interop.getDepthTexture(), params.nearPlane,
                hostFar, keepHostDepth, shapeDepth, leafDepth, handoff, preserveLaterRaster,
                requireTerrainCoverage, deferred, seedNativeDepth, output)) {
            if (verifyNativeOutput) directOutputHostFallbacks++;
            if (godforge != null) godforge.drawDeferredOverlays();
            return false;
        }
        // A pending distant section must not switch the full-screen water overlay back on.
        underwaterComposited = UnderwaterLook.ownsOverlay(underwaterLook.active(), previewDepth, terrainSections,
                composite.matchedTerrain(), primaryTerrainCovered, partialTerrainVisible);
        if (weather.hasPendingDraws()) {
            weather.draw(target, interop.getTexture(), interop.getDepthTexture(),
                    composite.weatherWorldDepth(), composite.weatherHostColor(), checkNativeAlpha,
                    composite.weatherColorIsComposite());
        }
        if (godforge != null) godforge.drawDeferredOverlays();
        if (deferred != null) {
            if (deferred.hostDepthOnly() && deferred.hostDrawCaptured()) translucentDepthOnlyFrames++;
            if (!deferredWaterGeometry.isEmpty()) deferredWaterFrames++;
            if (!deferredGlassGeometry.isEmpty()) deferredGlassFrames++;
            if (!terrain.visibleClearGlass().isEmpty()) clearGlassFrames++;
        }
        if (handoff != null) tessellatorHandoffs += handoff.commit();
        if (entityDepthOnlyParts > 0) entityDepthOnlyFrames++;
        if (primaryTerrainCovered && previewDepth != 0) primaryTerrainFrames++;
        if (++compositedFrames == 1) {
            RemixClient.LOG.info("RTX Remix submitted its first terrain frame ({} sections).", terrainSections);
        }
        return true;
    }

    private static void configurePrimaryRayQuery(RemixAPI api) {
        String option = "rtx.renderPassGBufferRaytraceMode";
        try {
            // Keep the Runtime's custom mode and environment overrides. Only change where
            // the same G-buffer ray query executes, never lighting, sampling or resolution.
            if (System.getenv("DXVK_RENDER_PASS_GBUFFER_RAYTRACE_MODE") != null
                    || System.getenv("DXVK_RAYTRACE_MODE_PRESET_TYPE") != null
                    || !GraphicsSettings.useRayQueryRayGen(glGetString(GL_RENDERER),
                            System.getProperty("rtxremix.gtnh.rayQueryRayGen"),
                            api.getConfigVariableResolved("rtx.raytraceModePreset"),
                            api.getConfigVariableResolved(option))) return;
            // Auto otherwise restores the vendor default (CS) at the next preset update.
            api.setConfigVariable("rtx.raytraceModePreset", "0");
            try {
                api.setConfigVariable(option, "1");
            } catch (RuntimeException | LinkageError ex) {
                api.setConfigVariable("rtx.raytraceModePreset", "1");
                throw ex;
            }
            RemixClient.LOG.info("Requested RTX G-buffer Ray Query (RGS).");
        } catch (RuntimeException | LinkageError ex) {
            RemixClient.LOG.warn("Keeping the Runtime's G-buffer execution mode.", ex);
        }
    }

    static boolean shouldRequestNativePresent(String configuredProperty) {
        if (configuredProperty == null || configuredProperty.isBlank()) return true;
        return Boolean.parseBoolean(configuredProperty.trim());
    }

    static boolean shouldUseNativePresent(String configuredProperty, boolean presentHookSeen, boolean borderlessFullscreen) {
        return shouldRequestNativePresent(configuredProperty) && presentHookSeen && borderlessFullscreen;
    }

    private static boolean imagesColorMatchesTarget(InteropInfo images, CompositeDepthFrame.Target target) {
        return images.width == target.width() && images.height == target.height()
                && images.depthWidth > 0 && images.depthHeight > 0;
    }

    private boolean pass0Images(CompositeDepthFrame.Target target, int width, int height, int dw, int dh) {
        return target != null && width == target.width() && height == target.height()
                && pass0Resolution(width, height, dw, dh, REDUCED_PASS0 && !distantTerrain);
    }

    static boolean pass0Resolution(int width, int height, int dw, int dh, boolean reduced) {
        if (dw <= 0 || dh <= 0 || dw > width || dh > height) return false;
        if (dw == width && dh == height) return true;
        // Restrict the experimental depth handoff to proportional scales of at least 1/2.
        return reduced && dw * 2L >= width && dh * 2L >= height
                && Math.abs((long) dw * height - (long) dh * width) <= Math.max(width, height);
    }

    private boolean previousImagesMatchTarget(CompositeDepthFrame.Target target) {
        return target != null && outputWidth == target.width() && outputHeight == target.height()
                && traceWidth == target.width() && traceHeight == target.height();
    }

    private TerrainComposite.DeferredTranslucency prepareDeferredTranslucentComposite(CompositeDepthFrame.Target target,
            int previewDepth) {
        boolean clearGlass = previewDepth != 0 && !terrain.visibleClearGlass().isEmpty();
        boolean glass = clearGlass || !deferredGlassGeometry.isEmpty();
        if (!glass && deferredWaterGeometry.isEmpty()) return null;
        try {
            boolean celeritas = RemixClient.angelicaLoaded();
            if (specialMask == null) specialMask = new GeometryDepthMask();
            int mask = glass ? specialMask.renderPhysicalTranslucency(target.width(), target.height(), camera,
                    deferredWaterGeometry, deferredGlassGeometry, terrain.visibleClearGlass(), previewDepth, !celeritas)
                    : specialMask.renderWater(target.width(), target.height(), camera, deferredWaterGeometry, !celeritas);
            if (mask == 0) return null;
            int fallback = 0;
            if (!deferredFallbackGeometry.isEmpty() || !unresolvedTranslucency.isEmpty()) {
                if (fallbackTranslucencyMask == null) fallbackTranslucencyMask = new GeometryDepthMask();
                fallback = fallbackTranslucencyMask.renderTranslucentFallback(target.width(), target.height(), camera,
                        deferredFallbackGeometry, unresolvedTranslucency, !celeritas);
            }
            return new TerrainComposite.DeferredTranslucency(mask, fallback, celeritas, glass, coveredHostTranslucency,
                    camera.parameters(),
                    waterDaylight(Minecraft.getMinecraft()), number(Option.WATER_SCATTERING) / 100f, translucentDepthOnly);
        } catch (RuntimeException | LinkageError error) {
            failDeferredTranslucency(error);
            return null;
        }
    }

    boolean wantsChestCapture() { return chestCaptureReady; }

    boolean wantsGodforgeCapture() { return godforgeCaptureReady; }

    boolean canDeferGodforgeOverlays() {
        return godforgeCaptureReady && godforge != null && PRIMARY_SCENE;
    }

    void deferGodforgeOverlay(Runnable draw) {
        if (!canDeferGodforgeOverlays()) return;
        godforge.deferOverlay(draw);
    }

    boolean wantsWorldEntityCapture() { return entityCaptureReady; }

    void captureGodforgeRing(TileEntity owner, Object ringVao, Matrix4fc ringMatrix) {
        if (!godforgeCaptureReady || godforge == null) return;
        try {
            godforge.captureRing(owner, ringVao, ringMatrix, camera);
        } catch (RuntimeException | LinkageError error) {
            disableGodforge(error);
        }
    }

    void captureGodforgeStarLight(TileEntity owner) {
        if (!godforgeCaptureReady || godforge == null) return;
        try {
            godforge.captureStarLight(owner);
        } catch (RuntimeException | LinkageError error) {
            disableGodforge(error);
        }
    }

    private int submitGodforgeParts(Minecraft game) {
        if (godforge == null) return 0;
        if (godforgeCaptureReady) {
            try {
                return godforge.submit(game.theWorld, camera.originX(), camera.originZ());
            } catch (RuntimeException | LinkageError error) {
                disableGodforge(error);
            }
        }
        godforge.clearWorld();
        return 0;
    }

    private void disableGodforge(Throwable error) {
        godforgeFailed = true;
        godforgeCaptureReady = false;
        if (godforge != null) godforge.discardCapture();
        RemixClient.LOG.warn("RTX Remix Forge of the Gods capture unavailable. Using the mod renderer.", error);
    }

    boolean captureWorldModel(Object owner, ModelRenderer model, float scale, boolean allowDepthOnly) {
        try {
            return worldEntities.captureModel(owner, model, scale, cameraCapture, camera,
                    allowDepthOnly && wantsAngelicaEntityDepthOnly());
        } catch (RuntimeException | LinkageError error) {
            disableWorldEntityCapture(error);
            return false;
        }
    }

    Object chestDepthOnlyMaterial(Object material) {
        return wantsAngelicaEntityDepthOnly() ? AngelicaTemplateCapture.toDepthOnlyMaterial(material) : material;
    }

    Object prepareInstancedTemplateMaterial(Object owner, Object template, ResourceLocation texture, Object material) {
        if (templateCaptureFailed || !wantsAngelicaEntityDepthOnly()) return material;
        try {
            if (!RemixClient.canCheckpointWorldRaster()) return material;
            if (angelicaTemplates == null) angelicaTemplates = new AngelicaTemplateCapture(worldEntities, cameraCapture, camera);
            return angelicaTemplates.prepareDepthOnlyMaterial(owner, template, texture, material);
        } catch (RuntimeException | LinkageError error) {
            templateCaptureFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot import Angelica's cached geometry.", error);
            return material;
        }
    }

    Object captureAngelicaTemplate(Object owner, Object template, ResourceLocation texture, Object material,
            boolean usesTextureMatrix, boolean tesr, boolean depthOnlyQueued) {
        if (templateCaptureFailed) return material;
        try {
            if (!RemixClient.canCheckpointWorldRaster()) return material;
            if (angelicaTemplates == null) angelicaTemplates = new AngelicaTemplateCapture(worldEntities, cameraCapture, camera);
            var effective = angelicaTemplates.capture(owner, template, texture, material, usesTextureMatrix, tesr,
                    tesr && wantsAngelicaEntityDepthOnly());
            if ((tesr && effective != material) || (!tesr && depthOnlyQueued)) entityDepthOnlyParts++;
            return effective;
        } catch (RuntimeException | LinkageError error) {
            templateCaptureFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot import Angelica's cached geometry.", error);
            return material;
        }
    }

    private WorldEntityCapture.BatchCapture captureWorldTessellator(Object owner, TessellatorAccessor batch,
            Runnable onPublished) {
        try {
            return worldEntities.captureTessellator(owner, batch, cameraCapture, camera, onPublished);
        } catch (RuntimeException | LinkageError error) {
            disableWorldEntityCapture(error);
            return WorldEntityCapture.BatchCapture.NONE;
        }
    }

    int drawWorldTessellator(Object owner, TessellatorAccessor batch, IntSupplier draw) {
        boolean candidate = tessellatorColor != null && tessellatorColor.hasCandidateSlot()
                && batch.getClass().equals(Tessellator.class)
                && batch.remixGtnh$primitive() == GL_QUADS
                && tessellatorColor.canWithhold(
                        currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer()));
        var captured = captureWorldTessellator(owner, batch, candidate ? tessellatorColor.publicationReceipt() : null);
        if (candidate && captured == WorldEntityCapture.BatchCapture.DEPTH_WRITING) {
            return tessellatorColor.drawDepthOnly(draw);
        }
        return draw.getAsInt();
    }

    boolean hasTessellatorColorHandoff() {
        return tessellatorColor != null && !tessellatorHandoffFailed && entityCaptureReady && worldFrame.hasOpaqueCapture();
    }

    void renderOpaqueEntities(Minecraft game, Runnable draw, Consumer<Throwable> onFailure) {
        try {
            tessellatorColor.begin(currentCompositeTarget(game.getFramebuffer()));
        } catch (RuntimeException | LinkageError error) {
            tessellatorHandoffFailed = true;
            RemixClient.LOG.warn("RTX Remix Tessellator color handoff is unavailable.", error);
        }
        Throwable submissionFailure = null;
        boolean drawn = false;
        try {
            draw.run();
            drawn = true;
            try {
                afterEntities(game);
            } catch (RuntimeException | LinkageError error) {
                submissionFailure = error;
            }
        } finally {
            boolean replay = tessellatorColor.needsRestore() && drawn;
            try {
                tessellatorColor.restore();
            } finally {
                tessellatorColor.end();
            }
            if (replay) {
                tessellatorReplays++;
                draw.run();
            }
        }
        if (submissionFailure != null) onFailure.accept(submissionFailure);
    }

    private void disableWorldEntityCapture(Throwable error) {
        entityCaptureReady = false;
        entityCaptureFailed = true;
        worldEntities.discardCapture();
        RemixClient.LOG.warn("RTX Remix world entity capture unavailable. Using the game's entity renderer.", error);
    }

    private void disableEarlyEntities(Throwable error) {
        earlyEntityFailed = true;
        earlyProbe.invalidate();
        earlyProbe.reset();
        RemixClient.LOG.warn("Pass 0 entity experiment unavailable. Keeping host model draws.", error);
    }

    boolean separateAnimal(Object owner) {
        return checkEntityLayers() && earlyProbe.separateAnimal(owner);
    }

    boolean checkEntityLayers() {
        return DIRECT_ENTITIES && earlyProbe != null && !earlyEntityFailed;
    }

    boolean drawEntityFallback(ResourceLocation texture, Object layer, Runnable draw) {
        var proof = earlyProbe.layerFor(texture, layer, stagedEntities);
        if (!stagedEntities || proof == null || !proof.accepts(layer) || pass0Target == null
                || !pass0Target.equals(currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer()))) return false;
        if (!composite.drawPass0Fallback(pass0Target, draw)) return false;
        proof.handled();
        conditionalLayers++;
        return true;
    }

    // Angelica queues a batch here. Keep its fallback commands but do not capture the model twice.
    boolean queuePass0Fallback(Object owner) {
        if (!stagedEntities || !earlyProbe.owns(owner)) return false;
        if (pass0Target != null) earlyProbe.arm(owner);
        return true;
    }

    void observeChestDispatch(TileEntity tile) {
        if (earlyProbe != null) earlyProbe.dispatched(tile);
    }

    boolean captureChest(TileEntity chest, ModelChest model, ResourceLocation textureLocation) {
        int textureId;
        if (textureLocation != null) {
            // Cached TESRs can queue draws for a named texture before it is bound.
            var texture = Minecraft.getMinecraft().getTextureManager().getTexture(textureLocation);
            if (texture == null) {
                if (earlyProbe != null) earlyProbe.unresolved(chest);
                return false;
            }
            textureId = texture.getGlTextureId();
        } else {
            textureId = RemixClient.angelicaLoaded() ? GLSMTextures.getBoundTextureForServerState()
                    : glGetInteger(GL_TEXTURE_BINDING_2D);
        }
        if (textureId <= 0) return false;
        var pose = cameraCapture.currentModelToScene(camera);
        if (earlyProbe != null) earlyProbe.observeChest(chest, pose, model, worldEntities, textureId);
        boolean captured = chests.capture(chest, model, textureId, pose,
                camera.originX(), camera.originZ());
        if (!captured || !wantsAngelicaEntityDepthOnly()) return false;
        var world = Minecraft.getMinecraft().theWorld;
        if (world == null || chest.getWorldObj() != world
                || world.getTileEntity(chest.xCoord, chest.yCoord, chest.zCoord) != chest) return false;
        if (textureLocation == null && (GLSMEnable.glIsEnabled(GL_BLEND)
                || !GLSMEnable.glIsEnabled(GL_DEPTH_TEST) || !GLSMQueries.glGetBoolean(GL_DEPTH_WRITEMASK))) {
            return false;
        }
        entityDepthOnlyParts++;
        return true;
    }

    private int submitChestParts(Minecraft game) {
        if (chestCaptureReady) {
            try {
                return chests.submit(game.theWorld, camera.originX(), camera.originZ());
            } catch (RuntimeException | LinkageError error) {
                disableChests(error);
            }
        }
        chests.clearWorld();
        return 0;
    }

    void disableChests(Throwable error) {
        chestFailed = true;
        chestCaptureReady = false;
        chests.discardCapture();
        RemixClient.LOG.warn("RTX Remix chest capture unavailable. Using the game's chest renderer.", error);
    }

    void afterEntities(Minecraft game) {
        if (SAME_FRAME_SCENE) {
            if (tessellatorColor == null && !game.gameSettings.anaglyph
                    && !lateRasterCheckpointFailed && (chestCaptureReady || godforgeCaptureReady || entityCaptureReady
                            || waterAllowed(game) || glassAllowed(game))) {
                if (worldFrame.deferOpaqueCapture(() -> checkpointLateRaster(game))) return;
            }
            if (!worldFrame.hasLateOpaqueCapture()) submitCapturedScene(false);
            return;
        }
        chestCaptureReady = false;
        var reader = worldFrame.openReader(LatePass.ENTITIES);
        if (reader == null) return;
        try (reader) {
            try {
                var target = currentCompositeTarget(game.getFramebuffer());
                if (!worldFrame.hasHostDepth(target)) return;
                if (specialMask == null) specialMask = new GeometryDepthMask();
                int depth = chests.drawDepth(specialMask, camera, target.width(), target.height());
                var params = camera.parameters();
                composite.drawChest(target, interop.getTexture(),
                        interop.getDepthTexture(), params.nearPlane, hostFarPlane > 0f ? hostFarPlane : params.farPlane, depth);
            } catch (RuntimeException | LinkageError error) {
                disableChests(error);
            }
        }
    }

    private boolean checkpointLateRaster(Minecraft game) {
        try {
            return RemixClient.canCheckpointWorldRaster()
                    && composite.checkpointLateRaster(currentCompositeTarget(game.getFramebuffer()));
        } catch (RuntimeException | LinkageError error) {
            lateRasterCheckpointFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot preserve late raster passes. Submitting after the first entity pass.",
                    error);
            return false;
        }
    }

    void beforeRenderLast(Minecraft game, boolean stockHandCamera) {
        if (worldFrame.hasLateOpaqueCapture() && (!stockHandCamera || !wantsStockHand(game))) {
            submitCapturedScene(true);
        }
    }

    private boolean wantsStockHand(Minecraft game) {
        return CAPTURE_FIRST_PERSON && !handCheckpointFailed && entityCaptureReady
                && game.thePlayer != null && game.renderViewEntity == game.thePlayer
                && game.gameSettings.thirdPersonView == 0 && !game.gameSettings.hideGUI && !game.gameSettings.anaglyph
                && !game.thePlayer.isPlayerSleeping() && game.playerController != null
                && !game.playerController.enableEverythingIsScrewedUpMode() && RemixClient.canCheckpointWorldRaster();
    }

    void afterForgeHand(Minecraft game, boolean handled) {
        if (!worldFrame.hasLateOpaqueCapture()) return;
        if (!handled && wantsStockHand(game)) {
            try {
                if (composite.checkpointBeforeHand(currentCompositeTarget(game.getFramebuffer()))) return;
            } catch (RuntimeException | LinkageError error) {
                handCheckpointFailed = true;
                RemixClient.LOG.warn("RTX Remix cannot preserve the stock hand framebuffer.", error);
            }
        }
        submitCapturedScene(true);
    }

    boolean hasHandBackground() {
        return worldFrame.hasLateOpaqueCapture() && composite.hasHandBackground();
    }

    boolean isFirstPersonOwner(Object owner) {
        return worldEntities != null && owner == worldEntities.viewModelOwner();
    }

    Object beginFirstPersonItem() {
        composite.markHandDrawn();
        try {
            return entityCaptureReady && cameraCapture.captureHandProjection() ? worldEntities.viewModelOwner() : null;
        } catch (RuntimeException | LinkageError error) {
            handCheckpointFailed = true;
            RemixClient.LOG.warn("RTX Remix cannot read the first-person projection.", error);
            return null;
        }
    }

    void afterFirstPersonItem() {
        if (worldFrame.hasLateOpaqueCapture()) submitCapturedScene(true);
    }

    private void submitCapturedScene(boolean late) {
        long before = compositedFrames;
        submittingLateScene = late;
        try {
            if (!late) worldFrame.submitCapturedOpaque();
            else if (RemixClient.canCheckpointWorldRaster()) worldFrame.submitLateCapturedOpaque();
            else worldFrame.invalidate();
            if (compositedFrames != before) {
                sameFrameComposites++;
                if (late) lateRasterComposites++;
            }
        } finally {
            submittingLateScene = false;
            preparedMaskTarget = null;
            preparedDeferred = null;
            composite.discardLateRasterCheckpoint();
            clearDeferredTranslucency();
            chestCaptureReady = false;
            entityCaptureReady = false;
        }
    }

    int captureDeferredTranslucency(Minecraft game, IntSupplier draw, IntFunction<List<TerrainSection.Build>> builds) {
        return captureDeferredTranslucency(game, draw, builds, null);
    }

    void drawAngelicaTranslucency(Minecraft game, Runnable draw, Supplier<List<TerrainSection.Build>> builds) {
        if (!worldFrame.hasLateOpaqueCapture() || deferredTranslucencyFailed) {
            translucentPassStatus = deferredTranslucencyFailed ? "capture disabled after error" : "no late scene capture";
            draw.run();
            return;
        }
        if (!waterAllowed(game) && !glassAllowed(game)) {
            translucentPassStatus = "optics disabled for current view";
            draw.run();
            return;
        }
        var planned = builds.get();
        if (planned == null || planned.isEmpty()) {
            // Only a recognized, empty Celeritas pass can be omitted. Unknown lists still draw.
            if (planned == null) {
                translucentPassStatus = "draw list mismatch";
                draw.run();
            } else {
                translucentPassStatus = "no transparent sections";
                skippedEmptyTranslucentDraws++;
            }
            return;
        }
        captureDeferredTranslucency(game, () -> {
            draw.run();
            return 1;
        }, ignored -> planned, ANGELICA_TRANSLUCENT_DEPTH_ONLY ? () -> planned : null);
    }

    private int captureDeferredTranslucency(Minecraft game, IntSupplier draw,
            IntFunction<List<TerrainSection.Build>> builds, Supplier<List<TerrainSection.Build>> beforeDraw) {
        if (!worldFrame.hasLateOpaqueCapture() || deferredTranslucencyFailed) {
            translucentPassStatus = deferredTranslucencyFailed ? "capture disabled after error" : "no late scene capture";
            return draw.getAsInt();
        }
        boolean water = waterAllowed(game);
        boolean glass = glassAllowed(game);
        if (!water && !glass) {
            translucentPassStatus = "optics disabled for current view";
            return draw.getAsInt();
        }
        if (deferredTranslucencyAttempted) {
            // The capture represents exactly one complete host terrain draw.
            translucentPassStatus = "multiple terrain draws";
            clearDeferredTranslucency();
            return draw.getAsInt();
        }
        deferredTranslucencyAttempted = true;
        CompositeDepthFrame.Capture<CompositeDepthFrame.Target> capture = null;
        List<TerrainSection.Build> ownedBuilds = null;
        String capturedStatus = "captured";
        try {
            var target = currentCompositeTarget(game.getFramebuffer());
            translucentPassStatus = "before-draw framebuffer unavailable";
            if (composite.canCaptureDeferredRaster(target)) {
                capture = worldFrame.beginDeferredTranslucent(target, () -> composite.captureDeferredTranslucency(target, false, false));
                translucentPassStatus = "frame target mismatch";
                if (capture != null && beforeDraw != null) {
                    if (composite.hasCoveredTerrainPreview(target) && (!distantTerrain || separateDistantLayers())) {
                        var candidate = beforeDraw.get();
                        var coverage = terrain.translucentCoverage(candidate, water, glass);
                        if (pathStats != null) pathStats.translucent(coverage);
                        if (coverage == ChunkManager.TranslucentCoverage.OWNED) {
                            ownedBuilds = candidate;
                            capturedStatus = "captured depth-only";
                        } else {
                            capturedStatus = "captured with host color (translucent layer incomplete)";
                        }
                    } else {
                        capturedStatus = composite.hasCoveredTerrainPreview(target)
                                ? "captured with host color (distant fade active)"
                                : "captured with host color (primary terrain not ready)";
                    }
                }
            }
        } catch (RuntimeException | LinkageError error) {
            failDeferredTranslucency(error);
        }
        if (deferredTranslucencyFailed) ownedBuilds = null;
        int rendered = ownedBuilds == null ? draw.getAsInt() : drawAngelicaDepthOnly(draw);
        if (capture == null || deferredTranslucencyFailed) return rendered;
        try {
            var drawn = ownedBuilds == null ? builds.apply(rendered) : ownedBuilds;
            if (drawn == null || drawn.isEmpty()) {
                translucentPassStatus = drawn == null ? "draw list mismatch" : "no transparent sections";
                return rendered;
            }
            var target = currentCompositeTarget(game.getFramebuffer());
            translucentPassStatus = "after-draw framebuffer unavailable";
            boolean depthOnly = ownedBuilds != null;
            if (composite.canCaptureDeferredRaster(target) && worldFrame.finishDeferredTranslucent(capture, target,
                    () -> composite.captureDeferredTranslucency(target, true, depthOnly))) {
                deferredTranslucentBuilds = drawn;
                translucentDepthOnly = depthOnly;
                translucentPassStatus = capturedStatus;
            }
        } catch (RuntimeException | LinkageError error) {
            failDeferredTranslucency(error);
        }
        return rendered;
    }

    private void clearDeferredTranslucency() {
        coveredHostTranslucency = false;
        translucentDepthOnly = false;
        deferredTranslucentBuilds = List.of();
        deferredWaterGeometry.clear();
        deferredGlassGeometry.clear();
        deferredFallbackGeometry.clear();
        unresolvedTranslucency.clear();
    }

    int renderTranslucent(Minecraft game, IntSupplier draw) {
        var reader = worldFrame.openReader(LatePass.TRANSLUCENT);
        if (reader == null) return draw.getAsInt();
        try (reader) {
            return !waterFailed ? renderWater(game, draw) : draw.getAsInt();
        }
    }

    private int renderWater(Minecraft game, IntSupplier draw) {
        var framebuffer = game.getFramebuffer();
        if (DIAGNOSTICS && !loggedTranslucent) {
            RemixClient.LOG.info("RTX water hook: draw framebuffer={}, game framebuffer={}, stencil={}, front={}, back={}",
                    glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), framebuffer == null ? 0 : framebuffer.framebufferObject,
                    glIsEnabled(GL_STENCIL_TEST), glGetInteger(GL_STENCIL_FUNC), glGetInteger(GL_STENCIL_BACK_FUNC));
            loggedTranslucent = true;
        }
        CompositeDepthFrame.Target target = null;
        TranslucentDepthReplay.Pass capture = null;
        CompositeDepthFrame.Capture<CompositeDepthFrame.Target> captureHostDepth = null;
        boolean celeritas = RemixClient.angelicaLoaded();
        int mask = 0;
        try {
            target = currentCompositeTarget(framebuffer);
            boolean stencilCompatible = !glIsEnabled(GL_STENCIL_TEST) || (glGetInteger(GL_STENCIL_FUNC) == GL_ALWAYS
                    && glGetInteger(GL_STENCIL_BACK_FUNC) == GL_ALWAYS);
            if (worldFrame.hasHostDepth(target) && stencilCompatible) {
                if (specialMask == null) specialMask = new GeometryDepthMask();
                mask = specialMask.renderWater(target.width(), target.height(), camera, terrain.visibleWater(), !celeritas);
                if (mask != 0) {
                    if (celeritas) captureHostDepth = composite.captureBeforeTranslucent(target);
                    else capture = composite.beginTranslucentDepth(target);
                }
            }
        } catch (RuntimeException | LinkageError error) {
            failWater(error);
        }
        boolean captured = capture != null && TranslucentDepthReplay.capture(capture, draw::getAsInt, this::failWater);
        int count = draw.getAsInt();
        if (!captured && captureHostDepth == null) return count;
        try {
            if (target.equals(currentCompositeTarget(game.getFramebuffer()))) {
                if (captureHostDepth != null) composite.captureAfterTranslucent(captureHostDepth);
                waterComposited = composite.drawWater(target, interop.getTexture(), interop.getDepthTexture(),
                        mask, camera.parameters(), waterDaylight(game), number(Option.WATER_SCATTERING) / 100f)
                        && composite.matchedWater();
            }
        } catch (RuntimeException | LinkageError error) {
            failWater(error);
        }
        return count;
    }

    private float waterDaylight(Minecraft game) {
        if (cameraUnderwater || game.theWorld.provider.hasNoSky) return 0f;
        return Math.min(1f, Math.max(0f, sunY) * 2f) * cameraSkylight(game)
                * (1f - 0.45f * game.theWorld.getRainStrength(1f));
    }

    private float cameraSkylight(Minecraft game) {
        return game.theWorld.getSavedLightValue(EnumSkyBlock.Sky, MathHelper.floor_double(camera.eyeX()),
                MathHelper.floor_double(camera.eyeY()), MathHelper.floor_double(camera.eyeZ())) / 15f;
    }

    private void updateMachineBloom(Minecraft game) {
        boolean lowLight = terrain.indicatorCount() != 0 && Math.max(0f, sunY) * cameraSkylight(game) < 0.14f;
        if (lowLight && roomBloomBaseline == null) {
            roomBloomBaseline = new String[] {
                    api.getConfigVariableResolved("rtx.bloom.luminanceThreshold"),
                    api.getConfigVariableResolved("rtx.bloom.burnIntensity"),
                    api.getConfigVariableResolved("rtx.bloom.steps")
            };
            api.setConfigVariable("rtx.bloom.luminanceThreshold", "4.0");
            api.setConfigVariable("rtx.bloom.burnIntensity", "0.34");
            api.setConfigVariable("rtx.bloom.steps", "5");
        } else if (!lowLight) restoreMachineBloom();
    }

    private void restoreMachineBloom() {
        var baseline = roomBloomBaseline;
        if (baseline == null) return;
        SceneCleanup.runAll(
                () -> api.setConfigVariable("rtx.bloom.luminanceThreshold", baseline[0]),
                () -> api.setConfigVariable("rtx.bloom.burnIntensity", baseline[1]),
                () -> api.setConfigVariable("rtx.bloom.steps", baseline[2]));
        roomBloomBaseline = null;
    }

    private void prepareAerialPerspective(Minecraft game, float partialTicks) {
        var viewer = game.renderViewEntity;
        if (atmosphere == null || !supportsAtmosphere(game) || cameraUnderwater || viewer.isInsideOfMaterial(Material.water)
                || viewer.isInsideOfMaterial(Material.lava)) {
            composite.setAerialPerspective(camera.parameters(), 0, 0f, 1f);
            return;
        }
        float skylight = cameraSkylight(game);
        float rain = game.theWorld.getRainStrength(partialTicks);
        float distanceScale = (float) Math.sqrt(12.0 / Math.max(4, game.gameSettings.renderDistanceChunks));
        float density = (0.0028f + 0.0028f * rain) * distanceScale * skylight * skylight * number(Option.FOG) / 100f;
        float effectiveSunY = Float.isFinite(atmosphereSunY) ? atmosphereSunY : sunY;
        composite.setAerialPerspective(camera.parameters(), atmosphere.lightingTexture(), density,
                SkyAtmosphere.displayToneScale(effectiveSunY));
    }

    boolean acceptsWaterCapture() { return !waterFailed; }

    boolean acceptsDeferredTranslucency() { return !deferredTranslucencyFailed; }

    boolean acceptsClearGlassCapture() { return !clearGlassCaptureFailed; }

    void failClearGlassCapture(Throwable error) {
        clearGlassCaptureFailed = true;
        RemixClient.LOG.warn("RTX Remix cannot classify Angelica clear glass. Keeping the captured cutout geometry.", error);
    }

    void failWater(Throwable error) {
        waterFailed = true;
        RemixClient.LOG.warn("RTX Remix translucency unavailable. Keeping rasterized water.", error);
    }

    void failDeferredTranslucency(Throwable error) {
        deferredTranslucencyFailed = true;
        RemixClient.LOG.warn("RTX Remix cannot composite the physical translucent terrain this session.", error);
    }

    private void acquireInterop(InteropInfo frame) {
        interop.recreateImagesIf(frame);
        interop.waitForVk(frame);
        outputWidth = frame.width;
        outputHeight = frame.height;
        traceWidth = frame.depthWidth;
        traceHeight = frame.depthHeight;
    }

    private static boolean canPresent(Minecraft game) {
        var framebuffer = game.getFramebuffer();
        long window = SDL_GL_GetCurrentWindow();
        return framebuffer != null && framebuffer.framebufferObject > 0
                && framebuffer.framebufferWidth > 0 && framebuffer.framebufferHeight > 0
                && window != 0 && (SDL_GetWindowFlags(window) & (SDL_WINDOW_MINIMIZED | SDL_WINDOW_HIDDEN)) == 0;
    }

    private static CompositeDepthFrame.Target currentCompositeTarget(Framebuffer framebuffer) {
        return framebuffer == null ? null : TerrainComposite.currentTarget(framebuffer.framebufferObject,
                framebuffer.framebufferWidth, framebuffer.framebufferHeight);
    }

    void captureWeather(Minecraft game, float partialTicks, Runnable draw) {
        if (worldFrame.hasLateOpaqueCapture() && game.theWorld != null && !game.gameSettings.anaglyph
                && game.theWorld.provider.getWeatherRenderer() == null && game.theWorld.getRainStrength(partialTicks) > 0) {
            var target = currentCompositeTarget(game.getFramebuffer());
            if (target != null) {
                weather.capture(target, cameraCapture, draw);
                return;
            }
        }
        draw.run();
    }

    int captureWeatherTessellator(TessellatorAccessor batch) { return weather.captureTessellator(batch); }

    boolean captureInstancedWeather(ResourceLocation texture, int buffer, int first, int count) {
        return weather.captureInstanced(texture, buffer, first, count);
    }

    int captureInstancedWeatherBatch(ResourceLocation[] textures, int[] firsts, int layers, int count, int buffer) {
        return weather.captureInstancedBatch(textures, firsts, layers, count, buffer);
    }

    void finishWorldFrame(boolean completed) {
        try {
            if (completed && hasHandBackground()) submitCapturedScene(true);
            if (completed && weather.hasPendingDraws()) {
                var target = currentCompositeTarget(Minecraft.getMinecraft().getFramebuffer());
                if (target != null) weather.draw(target, 0, 0, 0, 0);
            }
        } finally {
            weather.reset();
            chestCaptureReady = false;
            if (SAME_FRAME_SCENE) {
                composite.discardLateRasterCheckpoint();
                clearDeferredTranslucency();
                entityCaptureReady = false;
                chests.discardCapture();
                worldEntities.discardCapture();
            }
            worldFrame.endWorld();
        }
    }

    void beforeWindowChange() {
        pass0Target = null;
        directTerrainCoverage = null;
        retainedTerrainColorForDirectOutput = false;
        stagedEntities = false;
        outputWidth = outputHeight = traceWidth = traceHeight = 0;
        composite.discardTerrainPreview();
        visibleSkyOpacity = 0f;
        if (SAME_FRAME_SCENE) {
            worldFrame.invalidate();
            composite.discardLateRasterCheckpoint();
        }
        if (worldFrame.hasPendingNativeFrame() && SDL_GL_GetCurrentWindow() != 0) {
            if (DIAGNOSTICS) RemixClient.LOG.info("RTX Remix released the pending frame before changing the window.");
            worldFrame.discardPendingFrame();
        }
    }

    void presentFrame(Minecraft game) {
        if (!nativePresent) return;
        var framebuffer = game.getFramebuffer();
        worldFrame.presentWindow(canPresent(game), () -> interop.copyFromFramebuffer(framebuffer.framebufferObject,
                framebuffer.framebufferWidth, framebuffer.framebufferHeight));
    }

    private void presentNativeFrame(boolean interopAcquired, boolean showWindow) {
        if (interopAcquired) {
            if (directOutputExperiment && !directOutputFailed) {
                try {
                    interop.markColorOutputUnwritten();
                } catch (RuntimeException | LinkageError error) {
                    directOutputFailed = true;
                    RemixClient.LOG.warn("RTX direct output cannot mark the shared image. Using hybrid output.", error);
                }
            }
            interop.signalDone();
        }
        boolean swapchain = interopAcquired && (showWindow || offscreenResizePending);
        present.skipVulkanSwapchain = swapchain ? 0 : 1;
        present.interopFlipY = showWindow ? 1 : 0;
        present.clientDoneSemaphore_ValueToWait = interopAcquired ? interop.getClientDoneSemaphoreValue() : 0;
        // Remix's Vulkan child and SDL's parent must process window changes on the same thread.
        if (!nativePresent) presentCall.run();
        else if (presentTiming != null && showWindow && interopAcquired) presentTiming.measure(MainThreadExec::runOnMainThread);
        else MainThreadExec.runOnMainThread(presentCall);
        if (swapchain) offscreenResizePending = false;
    }

    private void logFrame(InteropInfo frame) {
        var params = camera.parameters();
        try (var stack = MemoryStack.stackPush()) {
            var depth = stack.mallocFloat(3);
            for (int i = 0; i < depth.capacity(); i++) {
                var value = stack.mallocFloat(1);
                glGetTextureSubImage(interop.getDepthTexture(), 0, (i + 1) * frame.depthWidth / 4,
                        frame.depthHeight / 2, 0, 1, 1, 1, GL_RED, GL_FLOAT, value);
                depth.put(i, value.get(0));
            }
            RemixClient.LOG.info("RTX diagnostic: tracing={} timeline={} depth=[{},{},{}]",
                    api.getConfigVariableResolved("rtx.enableRaytracing"), frame.dxvkDoneSemaphore_ValueToWait,
                    depth.get(0), depth.get(1), depth.get(2));
            RemixClient.LOG.info("RTX diagnostic: camera=({},{},{}) forward=({},{},{}) fov/aspect={}/{} clip={}/{}",
                    params.position.x, params.position.y, params.position.z, params.forward.x, params.forward.y,
                    params.forward.z, params.fovYInDegrees, params.aspect, params.nearPlane, params.farPlane);
        }
    }

    void renderSky(Minecraft game, float partialTicks) {
        if (!supportsAtmosphere(game) || !composite.matchedTerrain()
                || game.renderViewEntity.isInsideOfMaterial(Material.water)
                || game.renderViewEntity.isInsideOfMaterial(Material.lava)) return;
        prepareSky(game, partialTicks);
        if (atmosphere == null || !atmosphere.canDraw()) return;
        boolean clouds = atmosphere.showingClouds();
        float opacity = clouds ? 1 : 1 - game.theWorld.getRainStrength(partialTicks);
        if (opacity <= 0f) return;
        cameraCapture.capture(skyCamera, game.renderViewEntity, partialTicks);
        horizonCamera = skyCamera;
        atmosphere.draw(skyCamera.parameters(), sunX, sunY, sunZ, opacity, game.theWorld.getMoonPhase() / 8f);
        visibleSkyOpacity = opacity;
        if (sunY < -0.04f) composite.markNightSky(currentCompositeTarget(game.getFramebuffer()));
    }

    int renderHorizonFog(Minecraft game, float partialTicks, IntSupplier draw) {
        float opacity = skyOpacity(game, partialTicks);
        if (atmosphere != null && composite.matchedTerrain() && supportsAtmosphere(game) && opacity > 0f
                && !game.renderViewEntity.isInsideOfMaterial(Material.water)
                && !game.renderViewEntity.isInsideOfMaterial(Material.lava)) {
            return atmosphere.withHorizonFog(horizonCamera.parameters(), opacity, draw);
        }
        return draw.getAsInt();
    }

    private float skyOpacity(Minecraft game, float partialTicks) {
        float daylight = Math.max(0, Math.min(1, (sunY + 0.07f) / 0.15f));
        return daylight * (1 - game.theWorld.getRainStrength(partialTicks));
    }

    private void submitSky(Minecraft game, float partialTicks) {
        if (game.theWorld.provider.hasNoSky) {
            composite.setNativeRtxSky(false);
            return;
        }
        prepareSky(game, partialTicks);
        boolean atmospheric = supportsAtmosphere(game) && !atmosphereFailed;
        composite.setNativeRtxSky(NATIVE_RTX_SKY && atmospheric && atmosphere != null && atmosphere.canDraw());
        if (sunLightActive) directionalLights.draw(DirectionalLight.SUN);
        if (moonLightActive) directionalLights.draw(DirectionalLight.MOON);
        skyDome.draw();
        if (overcastDomeActive) directionalLights.draw(DirectionalLight.OVERCAST_DOME);
        if (skyAmbientActive) directionalLights.draw(DirectionalLight.SKY_AMBIENT);
        if (atmospheric && NATIVE_RTX_SKY) {
            float sunCloudT = atmosphere != null ? atmosphere.sunDiscTransmittance() : 1f;
            float moonCloudT = atmosphere != null ? atmosphere.moonDiscTransmittance() : 1f;
            skyCelestials.draw(game, camera.eyeX(), camera.eyeY(), camera.eyeZ(), camera.originX(), camera.originZ(),
                    lastSkyAngle, sunX, sunY, sunZ, game.theWorld.getMoonPhase(),
                    game.theWorld.getStarBrightness(partialTicks), lastWeatherOpacity, sunCloudT, moonCloudT);
        }
        submitCloudShadows(game, partialTicks);
    }

    private void submitCloudShadows(Minecraft game, float partialTicks) {
        if (cloudShadowsFailed) return;
        try {
            if (!enabled(Option.CLOUD_SHADOWS) || sunY < CloudShadows.MIN_SUN_HEIGHT
                    || atmosphere == null || !atmosphere.showingClouds()
                    || lastCloudFrame == null || !supportsAtmosphere(game)) {
                cloudShadows.clear();
                return;
            }
            cloudShadows.draw(camera.eyeX(), camera.eyeY(), camera.eyeZ(), camera.originX(), camera.originZ(),
                    sunX, sunY, sunZ, game.theWorld.getTotalWorldTime() + (double) partialTicks,
                    lastCloudFrame.weather(sunY), game.gameSettings.renderDistanceChunks);
        } catch (RuntimeException | LinkageError error) {
            cloudShadowsFailed = true;
            try {
                cloudShadows.close();
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            RemixClient.LOG.warn("RTX Remix cloud shadow meshes unavailable. Keeping sky clouds enabled.", error);
        }
    }

    private void prepareSky(Minecraft game, float partialTicks) {
        var world = game.theWorld;
        boolean atmospheric = supportsAtmosphere(game) && !atmosphereFailed;
        boolean refreshFallbackDome = false;
        if (atmospheric && atmosphere != null) {
            try {
                var data = atmosphere.pollDome();
                if (data != null) {
                    uploadAtmosphere(data);
                }
            } catch (RuntimeException | LinkageError error) {
                failAtmosphere(error);
                atmospheric = false;
                refreshFallbackDome = true;
            }
        }
        int dayTicks = Math.floorMod(world.getWorldTime(), 24000);
        float liveSkyAngle = world.provider.calculateCelestialAngle(dayTicks, 0);
        lastSkyAngle = world.provider.calculateCelestialAngle(dayTicks, partialTicks);
        float[] liveSunDir = UpstreamSkyLights.computeSunDirection(liveSkyAngle, atmospheric);
        float liveSunY = liveSunDir[1];
        int directInterval = directLightInterval(atmospheric, liveSunY);
        float rainStrength = UpstreamSkyLights.clamp01(world.getRainStrength(partialTicks));
        float thunderStrength = UpstreamSkyLights.clamp01(world.getWeightedThunderStrength(partialTicks));
        int rain = Math.round(rainStrength * 20);
        int thunder = Math.round(thunderStrength * 20);
        float clear = 1f - 0.8f * rain / 20f;
        boolean changed = (!sunLightActive && !moonLightActive && sunStep == Integer.MIN_VALUE)
                || rainStep != rain || thunderStep != thunder
                || shouldAdvanceSkyStep(sunStep, dayTicks, directInterval);
        if (changed) {
            int step = dayTicks;
            float stepSkyAngle = world.provider.calculateCelestialAngle(step, 0);
            float sunStrengthScale = number(Option.SUN_STRENGTH) / 100f;
            var eval = UpstreamSkyLights.evaluate(stepSkyAngle, atmospheric, rainStrength, thunderStrength,
                    sunStrengthScale);
            sunX = eval.sunX();
            sunY = eval.sunY();
            sunZ = eval.sunZ();
            lastWeatherOpacity = atmospheric ? eval.weatherOpacity() : 0f;
            lastWeatherIntensity = atmospheric ? eval.weatherIntensity() : 0f;

            if (eval.hasSunDirect()) {
                float sunDiameter = atmospheric ? number(Option.SUN_SOFTNESS) : UpstreamSkyLights.SUN_ANGULAR_DIAMETER_DEGREES;
                directionalLights.update(DirectionalLight.SUN,
                        UpstreamSkyLights.buildDistantLight(sunX, sunY, sunZ, sunDiameter,
                                eval.sunR(), eval.sunG(), eval.sunB()));
                sunLightActive = true;
            } else if (sunLightActive) {
                directionalLights.remove(DirectionalLight.SUN);
                sunLightActive = false;
            }

            if (eval.hasMoonDirect()) {
                directionalLights.update(DirectionalLight.MOON,
                        UpstreamSkyLights.buildDistantLight(-sunX, -sunY, -sunZ,
                                UpstreamSkyLights.MOON_ANGULAR_DIAMETER_DEGREES,
                                eval.moonR(), eval.moonG(), eval.moonB()));
                moonLightActive = true;
            } else if (moonLightActive) {
                directionalLights.remove(DirectionalLight.MOON);
                moonLightActive = false;
            }

            if (atmospheric) {
                var overcastLight = overcastDome.prepare(lastWeatherOpacity, lastWeatherIntensity);
                if (overcastLight != null) {
                    directionalLights.update(DirectionalLight.OVERCAST_DOME, overcastLight);
                } else if (!overcastDome.active() && overcastDomeActive) {
                    directionalLights.remove(DirectionalLight.OVERCAST_DOME);
                }
                overcastDomeActive = overcastDome.active();
            } else {
                if (overcastDomeActive) {
                    directionalLights.remove(DirectionalLight.OVERCAST_DOME);
                    overcastDomeActive = false;
                }
                overcastDome.resetLightState();
            }

            sunStep = step;
            rainStep = rain;
            thunderStep = thunder;
        }
        if (atmospheric) updateAtmosphere(game, partialTicks, clear, dayTicks, liveSunY);
        else if (changed || refreshFallbackDome) refreshSkyDome(game, partialTicks);
        updateSkyAmbient(atmospheric);
    }

    static int directLightInterval(boolean atmospheric, float sunY) {
        if (!atmospheric) return CLOUD_DOME_TICKS;
        float absY = Math.abs(sunY);
        if (absY < TWILIGHT_SUN_Y_LIMIT) return TWILIGHT_DIRECT_TICKS;
        if (absY < GOLDEN_HOUR_SUN_Y_LIMIT) return GOLDEN_HOUR_DIRECT_TICKS;
        return DAY_DIRECT_TICKS;
    }

    static int clearDomeInterval(float sunY) {
        return Math.abs(sunY) < TWILIGHT_SUN_Y_LIMIT ? TWILIGHT_CLEAR_DOME_TICKS : DAY_CLEAR_DOME_TICKS;
    }

    static boolean shouldAdvanceSkyStep(int previousStep, int dayTicks, int interval) {
        if (previousStep < 0 || previousStep >= 24000) return true;
        int forward = Math.floorMod(dayTicks - previousStep, 24000);
        return forward >= interval;
    }

    static float skyAmbientMultiplier(float sunY, float skyFillPercent) {
        // Matches upstream SkyRenderer.skyAmbientMultiplier + SkySettings defaults:
        // keep daytime sky at natural 1.0 dome exposure without an overhead rect light
        // that blows out specular water/glass reflections, and apply ambient fill at dusk/night.
        float visibility = twilightFade(sunY + 0.15f, 0.20f);
        float nightFactor = 1.0f - visibility;
        float fillScale = Math.max(0f, skyFillPercent / 300f);
        return (DEFAULT_DAY_AMBIENT_BOOST * visibility + DEFAULT_NIGHT_AMBIENT_BOOST * nightFactor) * fillScale;
    }

    static double snapSkyAmbientCoord(double coord) {
        return Math.round(coord / SKY_AMBIENT_GRID) * SKY_AMBIENT_GRID;
    }

    static LightInfo buildSkyAmbientRect(double eyeX, double eyeZ, int originX, int originZ,
            float r, float g, float b) {
        float relX = (float) (snapSkyAmbientCoord(eyeX) - originX);
        float relZ = (float) (snapSkyAmbientCoord(eyeZ) - originZ);
        var rect = LightInfoRectEXT.builder()
                .position(relX, (float) SKY_AMBIENT_RECT_Y, relZ)
                .xAxis(1f, 0f, 0f)
                .xSize(SKY_AMBIENT_RECT_SIZE)
                .yAxis(0f, 0f, 1f)
                .ySize(SKY_AMBIENT_RECT_SIZE)
                .direction(0f, -1f, 0f)
                .volumetricRadianceScale(1f)
                .build();
        return LightInfo.builder().radiance(r, g, b).rectExt(rect).build();
    }

    private static float twilightFade(float elevation, float range) {
        float t = Math.max(0f, Math.min(1f, elevation / range));
        return t * t * (3f - 2f * t);
    }

    private static boolean supportsAtmosphere(Minecraft game) {
        var provider = game.theWorld.provider;
        return atmosphereDimension(provider.dimensionId, provider.getClass().getName())
                && !provider.hasNoSky && provider.isSurfaceWorld()
                && provider.getSkyRenderer() == null;
    }

    // Personal Space allocates a dimension per player. Custom sky handlers still own their skies.
    static boolean atmosphereDimension(int id, String providerName) {
        return id == 0 || providerName.equals("me.eigenraven.personalspace.world.PersonalWorldProvider");
    }

    private void updateAtmosphere(Minecraft game, float partialTicks, float clear, int dayTicks, float liveSunY) {
        var world = game.theWorld;
        float coverage = number(Option.CLOUD_COVERAGE) / 100f;
        boolean clouds = enabled(Option.VOLUME_CLOUDS) && coverage > 0f
                && Float.isFinite(world.provider.getCloudHeight())
                && world.provider.getCloudRenderer() == null;
        // Cloud motion uses elapsed world time. When cloud shadows are off, moving cloud texels
        // stay in the visible sky and cannot change the dome used for lighting.
        boolean cloudsLightScene = clouds && enabled(Option.CLOUD_SHADOWS);
        int interval = cloudsLightScene ? CLOUD_DOME_TICKS : clearDomeInterval(liveSunY);
        int lightingStep = dayTicks;
        long tick = Math.floorDiv(world.getTotalWorldTime(), CLOUD_DOME_TICKS);
        var viewer = game.renderViewEntity;
        boolean moved = lastCloudFrame != null && (Math.abs(lastCloudFrame.x() - viewer.posX) >= 32
                || Math.abs(lastCloudFrame.z() - viewer.posZ) >= 32 || Math.abs(lastCloudFrame.y() - viewer.posY) >= 32);
        boolean lightingChanged = atmosphereRainStep != rainStep
                || atmosphere == null || !atmosphere.canDraw() || cloudsLightScene != atmosphereCloudLighting
                || shouldAdvanceSkyStep(atmosphereSunStep, dayTicks, interval);
        boolean refreshClouds = clouds && (lastCloudFrame == null || coverage != lastCloudFrame.coverage()
                || tick != atmosphereTick || moved
                || atmosphere == null || atmosphere.cloudNoiseReadyForFirstDome() || lightingChanged);
        if (!lightingChanged && !refreshClouds && clouds == (lastCloudFrame != null)) return;
        try {
            if (atmosphere == null) atmosphere = new SkyAtmosphere();
            var frame = !clouds ? null : refreshClouds
                    ? new SkyCloudDome.Frame(viewer.posX, viewer.posY, viewer.posZ, tick * CLOUD_DOME_TICKS,
                            world.getRainStrength(partialTicks), world.getWeightedThunderStrength(partialTicks), coverage)
                    : lastCloudFrame;
            int effectiveStep = lightingChanged ? lightingStep
                    : (atmosphereSunStep >= 0 && atmosphereSunStep < 24000 ? atmosphereSunStep : lightingStep);
            float skyAngle = world.provider.calculateCelestialAngle(effectiveStep, 0);
            float[] domeSunDir = UpstreamSkyLights.computeSunDirection(skyAngle, true);
            float domeSunY = domeSunDir[1];
            boolean refreshLighting = lightingChanged || (refreshClouds && cloudsLightScene);
            // Match upstream 1:1 sun/sky scattering radiance (30.0 sun, 0.06 moon);
            // when the HDR overcast dome is unavailable, fall back to clear-sky rain dimming.
            float rainDim = overcastDome.isAvailable() ? 1.0f : clear;
            float skySunRadiance = UpstreamSkyLights.BASE_SUN_LUMINANCE * (number(Option.SUN_STRENGTH) / 100f) * rainDim;
            float skyMoonRadiance = UpstreamSkyLights.BASE_MOON_LUMINANCE * rainDim;
            if (atmosphere.generate(domeSunDir[0], domeSunY, domeSunDir[2],
                    skySunRadiance, skyMoonRadiance, frame,
                    refreshClouds, cloudsLightScene, refreshLighting, ATMOSPHERE_DOME_EXPOSURE)) {
                atmosphereTick = tick;
                if (lightingChanged || atmosphereSunStep < 0) {
                    atmosphereSunStep = effectiveStep;
                }
                if (refreshLighting) {
                    pendingDomeDay = domeSunY >= -0.05f;
                    pendingAtmosphereSunY = domeSunY;
                }
                atmosphereRainStep = rainStep;
                atmosphereCloudLighting = cloudsLightScene;
                lastCloudFrame = frame;
            }
        } catch (RuntimeException | LinkageError error) {
            failAtmosphere(error);
            refreshSkyDome(game, partialTicks);
        }
    }

    private void uploadAtmosphere(ByteBuffer data) {
        boolean dayTransition = uploadedDomeDay != null && uploadedDomeDay != pendingDomeDay;
        if (dayTransition) {
            skyDome.replace(ATMOSPHERE_DOME, ATMOSPHERE_DOME_EXPOSURE, data);
        } else if (skyDome.upload(ATMOSPHERE_DOME, ATMOSPHERE_DOME_EXPOSURE, data)) {
            RemixClient.LOG.info("RTX Remix initialized atmospheric sky and environment lighting.");
        }
        uploadedDomeDay = pendingDomeDay;
        atmosphereSunY = pendingAtmosphereSunY;
    }

    private void updateSkyAmbient(boolean atmospheric) {
        if (!atmospheric || atmosphere == null || !atmosphere.hasUpperMean()) {
            clearSkyAmbient();
            return;
        }
        float effectiveSunY = Float.isFinite(atmosphereSunY) ? atmosphereSunY : sunY;
        float multiplier = skyAmbientMultiplier(effectiveSunY, number(Option.SKY_FILL));
        float weatherBlend = overcastDomeActive ? lastWeatherOpacity : 0f;
        float meanR = UpstreamSkyLights.lerp(atmosphere.meanRed(),
                UpstreamSkyLights.OVERCAST_MEAN_R * lastWeatherIntensity, weatherBlend);
        float meanG = UpstreamSkyLights.lerp(atmosphere.meanGreen(),
                UpstreamSkyLights.OVERCAST_MEAN_G * lastWeatherIntensity, weatherBlend);
        float meanB = UpstreamSkyLights.lerp(atmosphere.meanBlue(),
                UpstreamSkyLights.OVERCAST_MEAN_B * lastWeatherIntensity, weatherBlend);
        float r = meanR * multiplier;
        float g = meanG * multiplier;
        float b = meanB * multiplier;
        if (multiplier <= 0f || (r <= 0f && g <= 0f && b <= 0f)) {
            clearSkyAmbient();
            return;
        }
        float relX = (float) (snapSkyAmbientCoord(camera.eyeX()) - camera.originX());
        float relZ = (float) (snapSkyAmbientCoord(camera.eyeZ()) - camera.originZ());
        if (!skyAmbientActive
                || Float.compare(relX, skyAmbientX) != 0
                || Float.compare(relZ, skyAmbientZ) != 0
                || Float.compare(r, skyAmbientR) != 0
                || Float.compare(g, skyAmbientG) != 0
                || Float.compare(b, skyAmbientB) != 0) {
            directionalLights.update(DirectionalLight.SKY_AMBIENT,
                    buildSkyAmbientRect(camera.eyeX(), camera.eyeZ(), camera.originX(), camera.originZ(), r, g, b));
            skyAmbientX = relX;
            skyAmbientZ = relZ;
            skyAmbientR = r;
            skyAmbientG = g;
            skyAmbientB = b;
            skyAmbientActive = true;
        }
    }

    private void clearSkyAmbient() {
        if (skyAmbientActive) {
            directionalLights.remove(DirectionalLight.SKY_AMBIENT);
            skyAmbientActive = false;
        }
        skyAmbientX = skyAmbientZ = skyAmbientR = skyAmbientG = skyAmbientB = Float.NaN;
    }

    private void failAtmosphere(Throwable error) {
        atmosphereFailed = true;
        clearSkyAmbient();
        if (atmosphere != null) atmosphere.close();
        atmosphere = null;
        RemixClient.LOG.warn("RTX Remix atmosphere unavailable. Using dimension sky lighting.", error);
    }

    private void refreshSkyDome(Minecraft game, float partialTicks) {
        var color = game.theWorld.getSkyColor(game.renderViewEntity, partialTicks);
        int width = DIMENSION_DOME.width(), height = DIMENSION_DOME.height();
        try (var stack = MemoryStack.stackPush()) {
            var image = stack.malloc(width * height * 4 * Float.BYTES);
            for (int y = 0; y < height; y++) {
                float hemisphere = (float) Math.max(0.08, 0.25 + 0.75 * Math.cos(Math.PI * (y + 0.5) / height));
                for (int x = 0; x < width; x++) {
                    image.putFloat((float) Math.pow(color.xCoord, 2.2) * hemisphere * 0.7f);
                    image.putFloat((float) Math.pow(color.yCoord, 2.2) * hemisphere * 0.7f);
                    image.putFloat((float) Math.pow(color.zCoord, 2.2) * hemisphere * 0.7f);
                    image.putFloat(1f);
                }
            }
            image.flip();
            skyDome.upload(DIMENSION_DOME, 1f, image);
        }
    }

    private enum DirectionalLight { SUN, MOON, SKY_AMBIENT, OVERCAST_DOME }

    private static boolean isInCave(Minecraft game) {
        var viewer = game.renderViewEntity;
        var world = game.theWorld;
        int x = MathHelper.floor_double(viewer.posX);
        int y = MathHelper.floor_double(viewer.posY + viewer.getEyeHeight());
        int z = MathHelper.floor_double(viewer.posZ);
        if (y < 0 || y >= 58) return false;
        return world.getSavedLightValue(EnumSkyBlock.Sky, x, y, z) == 0 && !world.canBlockSeeTheSky(x, y, z);
    }

    private static String currentBiomeName(Minecraft game) {
        var viewer = game.renderViewEntity;
        var biome = game.theWorld.getBiomeGenForCoords(
                MathHelper.floor_double(viewer.posX), MathHelper.floor_double(viewer.posZ));
        return biome == null || biome.biomeName == null ? null
                : biome.biomeName.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
    }

    void clearWorld() {
        scene.clearWorld(this, false);
    }

    void suspend() {
        suspendFrameGeneration();
        scene.clearWorld(this, true);
    }

    @Override
    public void finishPendingFrame() {
        worldFrame.discardPendingFrame();
    }

    @Override
    public void clearSpecialEntityPlacements() {
        SceneCleanup.runAll(chests::clearWorld, () -> { if (godforge != null) godforge.clearWorld(); });
    }

    @Override
    public void releaseEntityTextures() {
        angelicaTemplates = null;
        SceneCleanup.runAll(chests::releaseTextures,
                () -> { if (godforge != null) godforge.releaseTextures(); },
                () -> { if (worldEntities != null) worldEntities.releaseTextures(); });
    }
    @Override public void resetTerrainState() {
        rocketTextures.reset();
        distantScene.reset();
        if (distantWaterMask != null) distantWaterMask.invalidateCache();
        terrain.resetHostState();
    }
    @Override public void releaseBlockAtlas() { terrain.releaseAtlas(); }
    @Override public void releaseWaterMaterials() {
        underwaterLook.clear();
        terrain.releaseWaterMaterials();
    }
    @Override public void closeTerrainHostResources() { terrain.closeHostResources(); }
    @Override public void clearCloudShadows() { cloudShadows.clear(); }
    @Override public void closeCloudShadows() { cloudShadows.close(); }

    @Override
    public void resetSkyLightState() {
        sunLightActive = false;
        moonLightActive = false;
        overcastDomeActive = false;
        // RendererScene has released all sky light references before calling this hook.
        overcastDome.close();
        uploadedDomeDay = null;
        atmosphereSunY = Float.NaN;
        pendingAtmosphereSunY = Float.NaN;
        lastWeatherOpacity = 0f;
        lastWeatherIntensity = 0f;
        skyAmbientActive = false;
        skyAmbientX = skyAmbientZ = skyAmbientR = skyAmbientG = skyAmbientB = Float.NaN;
    }

    @Override
    public void resetWorldState() {
        camera.resetOrigin();
        skyCamera.resetOrigin();
        horizonCamera = camera;
        lastCloudFrame = null;
        atmosphereTick = Long.MIN_VALUE;
        atmosphereCloudLighting = false;
        atmosphereSunStep = Integer.MIN_VALUE;
        atmosphereRainStep = Integer.MIN_VALUE;
        sunStep = Integer.MIN_VALUE;
        rainStep = Integer.MIN_VALUE;
        thunderStep = Integer.MIN_VALUE;
        sunX = sunY = sunZ = 0;
        profileDriver.clearWorld();
        SceneCleanup.runAll(this::restoreMachineBloom,
                () -> { if (atmosphere != null) atmosphere.resetDome(); }, this::resetWorldCoverage);
    }

    @Override
    public void resetWorldCoverage() {
        weather.reset();
        if (weatherLook != null) weatherLook.restore();
        underwaterLook.clear();
        cameraUnderwater = false;
        underwaterComposited = false;
        compositedFrames = 0;
        primaryTerrainFrames = 0;
        if (pathStats != null) pathStats = new FramePathStats();
        directOutputCandidates = 0;
        directOutputHostFallbacks = 0;
        pass0OutputCandidates = reducedPass0Candidates = machineCandidates = conditionalLayers = 0;
        if (earlyProbe != null) {
            earlyProbe.reset();
            earlyProbe.invalidate();
            earlyProbe.clearLayers();
        }
        sameFrameComposites = 0;
        deferredWaterFrames = 0;
        translucentDepthOnlyFrames = 0;
        skippedTranslucentSorts = 0;
        skippedOpaqueTerrainDraws = 0;
        deferredGlassFrames = 0;
        clearGlassFrames = 0;
        checkedTranslucentSections = 0;
        unresolvedTranslucentSections = 0;
        composite.discardTerrainPreview();
        visibleSkyOpacity = 0f;
        lateRasterComposites = 0;
        tessellatorHandoffs = tessellatorReplays = 0;
        waterComposited = false;
        chestCaptureReady = false;
        chestParts = 0;
        godforgeCaptureReady = false;
        godforgeRingParts = 0;
        entityCaptureReady = false;
        entityParts = 0;
        entityDepthOnlyParts = 0;
        entityDepthOnlyFrames = 0;
        composite.resetCoverage();
    }

    void atlasRestitched() {
        if (earlyProbe != null) {
            earlyProbe.reset();
            earlyProbe.invalidate();
            earlyProbe.clearLayers();
        }
        skyCelestials.reloadResources();
        scene.reloadResources(this);
    }

    void itemAtlasRestitched() {
        if (worldEntities == null || !worldEntities.usesItemAtlas()) return;
        scene.reloadEntityResources(this);
        chestCaptureReady = entityCaptureReady = false;
        chestParts = entityParts = 0;
    }

    void setGraphicsPreset(int preset) {
        api.setConfigVariable("rtx.graphicsPreset", Integer.toString(preset));
    }

    void queueGraphicsSettings(Map<GraphicsSettings.Option, String> values) {
        var updated = new EnumMap<GraphicsSettings.Option, String>(GraphicsSettings.Option.class);
        updated.putAll(values);
        for (var option : Option.values()) {
            if (!option.local()) continue;
            boolean explicit = updated.containsKey(option);
            String previous = localGraphics.getOrDefault(option, option.defaultValue);
            String value = updated.getOrDefault(option, option.defaultValue);
            updated.remove(option);
            if (option == Option.BLOCK_LIGHT_LIMIT) {
                if (explicit || System.getProperty("rtxremix.gtnh.maxBlockLights") == null) {
                    terrain.setMaxBlockLights(Integer.parseInt(value));
                }
            }
            if (!previous.equals(value)) {
                localGraphics.put(option, value);
                if (option == Option.SUN_STRENGTH) {
                    sunStep = Integer.MIN_VALUE;
                    atmosphereSunStep = Integer.MIN_VALUE;
                } else if (option == Option.SUN_SOFTNESS) {
                    sunStep = Integer.MIN_VALUE;
                }
            }
        }
        // Let upstream rtx.conf (shadows=1.4) + rain/thunder option-layers own SHADOW_TONE
        // when the player has not explicitly customized it; default LOW_LIGHT_EV and SATURATION still apply.
        for (var option : List.of(GraphicsSettings.Option.LOW_LIGHT_EV, GraphicsSettings.Option.SATURATION)) {
            updated.putIfAbsent(option, option.defaultValue);
        }
        if (pendingGraphics.equals(updated)) return;
        pendingGraphics = Map.copyOf(updated);
        framesWaitingForPreset = 0;
        framesWaitingForFrameGeneration = 0;
        framesWaitingForBounceLimit = 0;
    }

    boolean usesNativePresentation() {
        return nativePresent;
    }

    private void suspendFrameGeneration() {
        if (nativePresent) api.setConfigVariable(GraphicsSettings.DLFG_ENABLE, "False");
    }

    private void applyGraphicsSettings() {
        if (pendingGraphics.isEmpty()) return;
        if (weatherLook != null) weatherLook.restore();
        var presetOption = GraphicsSettings.Option.PRESET;
        var frameGeneration = GraphicsSettings.Option.FRAME_GENERATION;
        var pathBounces = GraphicsSettings.Option.INDIRECT_BOUNCES;
        String preset = pendingGraphics.get(presetOption);
        try {
            if (preset != null && framesWaitingForPreset == 0 && !preset.equals(graphicsValue(presetOption))) {
                api.setConfigVariable(presetOption.key, preset);
                framesWaitingForPreset++;
                return;
            }
            if ("4".equals(preset) && !preset.equals(graphicsValue(presetOption))) {
                framesWaitingForPreset++;
                if (framesWaitingForPreset >= 120) {
                    throw new IllegalStateException("RTX Remix did not enter the custom graphics preset");
                }
                return;
            }
            String multiplier = "4".equals(preset)
                    ? pendingGraphics.getOrDefault(frameGeneration, frameGeneration.defaultValue)
                    : frameGeneration.defaultValue;
            if (!canApplyFrameGeneration(multiplier)) return;
            String bounceLimit = pendingGraphics.get(pathBounces);
            if (bounceLimit != null && !awaitBounceLimit(bounceLimit)) return;
            if ("4".equals(preset)) api.setConfigVariable("rtx.dlssPreset", "2");
            for (var option : GraphicsSettings.Option.values()) {
                String value = pendingGraphics.get(option);
                if (option != presetOption && option != frameGeneration && option != pathBounces && value != null) {
                    api.setConfigVariable(option.key, value);
                    if (option == GraphicsSettings.Option.SATURATION) {
                        api.setConfigVariable("rtx.tonemap.colorGradingEnabled", value.equals("1") ? "False" : "True");
                    }
                }
            }
            if (bounceLimit != null || "4".equals(preset)) {
                String effectiveMax = bounceLimit != null ? bounceLimit : graphicsValue(pathBounces);
                api.setConfigVariable(GraphicsSettings.MIN_INDIRECT_BOUNCES,
                        GraphicsSettings.minIndirectBounces(effectiveMax));
            }
            if (nativePresent) {
                if ("0".equals(multiplier)) {
                    suspendFrameGeneration();
                } else {
                    api.setConfigVariable(GraphicsSettings.DLFG_INTERPOLATED_FRAMES, interpolatedFrames(multiplier));
                    api.setConfigVariable(GraphicsSettings.DLFG_ENABLE, "True");
                }
            }
            composite.reconstruction(GraphicsSettings.reconstructedColor(pendingGraphics.getOrDefault(GraphicsSettings.Option.UPSCALER,
                    api.getConfigVariableResolved("rtx.upscalerType"))));
            pendingGraphics = Map.of();
        } catch (RuntimeException | LinkageError error) {
            pendingGraphics = Map.of();
            RemixClient.LOG.warn("Unable to apply saved RTX Remix graphics settings.", error);
        }
    }

    private boolean awaitBounceLimit(String limit) {
        var option = GraphicsSettings.Option.INDIRECT_BOUNCES;
        if (framesWaitingForBounceLimit++ == 0) {
            api.setConfigVariable(GraphicsSettings.MIN_INDIRECT_BOUNCES, GraphicsSettings.minIndirectBounces(limit));
            api.setConfigVariable(option.key, limit);
        }
        // Remix constrains the minimum to the resolved maximum, which updates at a frame boundary.
        if (limit.equals(graphicsValue(option))) return true;
        if (framesWaitingForBounceLimit >= 120) {
            throw new IllegalStateException("RTX Remix did not apply the indirect bounce limit");
        }
        return false;
    }

    private boolean canApplyFrameGeneration(String multiplier) {
        if (!nativePresent || "0".equals(multiplier) || !frameGenerationEnabled()
                || interpolatedFrames(multiplier).equals(api.getConfigVariableResolved(GraphicsSettings.DLFG_INTERPOLATED_FRAMES))) {
            return true;
        }
        // Let the runtime retire its existing presentation queue before changing its size.
        if (++framesWaitingForFrameGeneration == 1) suspendFrameGeneration();
        if (framesWaitingForFrameGeneration >= 120) {
            throw new IllegalStateException("RTX Remix did not suspend frame generation before switching modes");
        }
        return false;
    }

    private boolean frameGenerationEnabled() {
        return Boolean.parseBoolean(api.getConfigVariableResolved(GraphicsSettings.DLFG_ENABLE));
    }

    private static String interpolatedFrames(String multiplier) {
        return Integer.toString(Integer.parseInt(multiplier) - 1);
    }

    private boolean enabled(Option option) { return Boolean.parseBoolean(localGraphics.getOrDefault(option, option.defaultValue)); }

    private float number(Option option) { return Float.parseFloat(localGraphics.getOrDefault(option, option.defaultValue)); }

    String graphicsValue(GraphicsSettings.Option option) {
        if (option.local()) return localGraphics.getOrDefault(option, option.defaultValue);
        if (option == GraphicsSettings.Option.FRAME_GENERATION) {
            return nativePresent && frameGenerationEnabled()
                    ? Integer.toString(1 + Integer.parseInt(api.getConfigVariableResolved(GraphicsSettings.DLFG_INTERPOLATED_FRAMES)))
                    : "0";
        }
        return api.getConfigVariableResolved(option.key);
    }

    String graphicsResolution(int gameWidth, int gameHeight) {
        String gameSize = "MC " + gameWidth + "×" + gameHeight;
        if (outputWidth <= 0) return gameSize;
        String sizes = "RTX " + traceWidth + "×" + traceHeight + " → " + outputWidth + "×" + outputHeight;
        return outputWidth == gameWidth && outputHeight == gameHeight ? sizes : sizes + " → " + gameSize;
    }

    String graphicsStatus() {
        return "Graphics preset " + switch (api.getConfigVariableResolved("rtx.graphicsPreset")) {
            case "0" -> "ultra";
            case "1" -> "high";
            case "2" -> "medium";
            case "3" -> "low";
            case "4" -> "custom";
            default -> "auto";
        } + ", " + switch (api.getConfigVariableResolved("rtx.upscalerType")) {
            case "1" -> switch (graphicsValue(GraphicsSettings.Option.DLSS_MODE)) {
                case "0" -> "DLSS ultra performance";
                case "1" -> "DLSS performance";
                case "2" -> "DLSS balanced";
                case "3" -> "DLSS quality";
                case "5" -> "DLAA";
                default -> "DLSS auto";
            };
            case "2" -> "NIS";
            case "3" -> "TAA-U";
            case "4" -> "XeSS";
            default -> "native resolution";
        } + (nativePresent ? ", Vulkan presentation" : "");
    }

    private String directOutputStatus() {
        if (!directOutputExperiment) return "";
        return directOutputCandidates + " direct output candidates, "
                + (ANGELICA_PASS0_HANDOFF ? pass0OutputCandidates + " early pass-0 candidates, reduced=" + reducedPass0Candidates + ", " : "")
                + (DIRECT_ENTITIES ? "machineCandidates=" + machineCandidates + " gpuLayers=" + conditionalLayers + ", " : "")
                + directOutputHostFallbacks + " host-only direct output fallbacks, "
                + (directOutputFailed ? "direct output disabled after error, " : "");
    }

    String status() {
        return terrain.status() + ", " + compositedFrames + " submitted frames, "
                + (PRIMARY_SCENE ? primaryTerrainFrames + " RTX primary terrain frames, " : "")
                + directOutputStatus()
                + (pathStats == null ? "" : pathStats.status())
                + (presentTiming == null ? "" : presentTiming.status())
                + (composite.matchedTerrain() ? "ray-traced terrain visible" : "waiting for matching terrain pixels")
                + (waterComposited && !waterFailed ? ", refractive water visible" : "")
                + (underwaterLook.active() ? ", RTX underwater medium" : "")
                + (underwaterDepthOnlyDraws == 0 ? "" : ", " + underwaterDepthOnlyDraws + " underwater depth-only terrain draws")
                + (skippedEmptyTranslucentDraws == 0 ? "" : ", " + skippedEmptyTranslucentDraws + " empty translucent draws skipped")
                + (cloudShadows.submittedTiles() > 0 ? ", " + cloudShadows.submittedTiles() + " cloud shadow tiles" : "")
                + (chestParts == 0 ? "" : composite.matchedChest() ? ", ray-traced chest visible"
                        : ", " + chestParts + " chest model parts submitted")
                + (godforge == null || (godforgeRingParts == 0 && godforge.activeStarLightCount() == 0) ? ""
                        : ", " + godforgeRingParts + " Godforge ring parts ("
                                + godforge.activeStarLightCount() + " star lights)")
                + (worldEntities == null ? "" : entityCaptureFailed ? ", world entity capture unavailable"
                        : ", " + entityParts + " world entity parts submitted"
                                + (RemixClient.angelicaLoaded() && entityParts > 0 ? ", "
                                        + worldEntities.cachedTesrParts() + " cached TESR parts, "
                                        + worldEntities.instancedTemplateParts() + " instanced template parts" : "")
                                + (SAME_FRAME_SCENE && entityParts > 0 ? ", " + worldEntities.blendedParts()
                                        + " blended entity parts" : "")
                                + (ANGELICA_ENTITY_DEPTH_ONLY && RemixClient.angelicaLoaded()
                                        ? ", " + entityDepthOnlyParts + " depth-only entity/chest parts ("
                                                + entityDepthOnlyFrames + " frames)" : "")
                                + (CAPTURE_FIRST_PERSON ? ", " + worldEntities.viewModelParts() + " first-person parts" : ""))
                + (SAME_FRAME_SCENE ? ", " + sameFrameComposites + " same-frame scene composites, "
                        + lateRasterComposites + " late raster composites, "
                        + deferredWaterFrames + " deferred water composites"
                        + (!ANGELICA_TRANSLUCENT_DEPTH_ONLY ? "" : ", " + translucentDepthOnlyFrames
                                + " depth-only translucent composites (" + translucentPassStatus + ")")
                        + (!SKIP_TRANSLUCENT_SORT ? "" : ", " + skippedTranslucentSorts + " translucent sorts skipped")
                        + (!EXPERIMENTAL_SKIP_ANGELICA_OPAQUE_DRAW ? ""
                                : ", " + skippedOpaqueTerrainDraws + " opaque terrain draws skipped (experimental)")
                        + (checkedTranslucentSections == 0 ? ", translucent pass " + translucentPassStatus : ", " + unresolvedTranslucentSections
                                + "/" + checkedTranslucentSections + " translucent sections pending or host-only")
                        + (RemixClient.wantsPhysicalGlass() ? ", " + deferredGlassFrames + " stained glass/ice composites, "
                                + clearGlassFrames + " clear glass composites" : "") : "")
                + (machineMask == null ? "" : ", " + machineMask.reusedShapeMasks() + " entity/chest depth mask reuses, "
                        + machineMask.savedShapeDraws() + " batched depth draws avoided")
                + (specialMask == null ? "" : ", " + specialMask.reusedTranslucentMasks() + " translucent terrain mask reuses")
                + (pathStats == null ? "" : ", " + ((specialMask == null ? 0 : specialMask.savedSectionDraws())
                        + (fallbackTranslucencyMask == null ? 0 : fallbackTranslucencyMask.savedSectionDraws()))
                        + " section draws batched")
                + (tessellatorColor == null ? "" : ", " + tessellatorHandoffs + " Tessellator color handoffs, "
                        + tessellatorReplays + " raster replays")
                + (compositedFrames == 0 ? "" : ", RTX color " + outputWidth + "x" + outputHeight
                        + ", primary depth " + traceWidth + "x" + traceHeight);
    }

    @Override
    public void close() {
        scene.close(this);
    }

    Runnable deferNativeShutdown() {
        if (!nativePresent) return null;
        deferNativeShutdown = true;
        return this::shutdownNative;
    }

    private void shutdownNative() {
        MainThreadExec.runOnMainThread(api::shutdown);
    }

    @Override
    public void closeHostResources() {
        SceneCleanup.runAll(quadIndices::close, uploadArena::close, this::restoreMachineBloom,
                () -> { if (tessellatorColor != null) tessellatorColor.close(); },
                () -> { if (specialMask != null) specialMask.close(); },
                () -> { if (fallbackTranslucencyMask != null) fallbackTranslucencyMask.close(); },
                () -> { if (machineMask != null) machineMask.close(); },
                () -> { if (leafMask != null) leafMask.close(); },
                distantScene::reset, () -> { if (distantWaterMask != null) distantWaterMask.close(); },
                () -> { if (atmosphere != null) atmosphere.close(); },
                skyCelestials::close, profileDriver::close,
                weather::close, underwaterLook::close, () -> { if (weatherLook != null) weatherLook.restore(); },
                composite::close, interop::destroy,
                // Offscreen runtime shutdown can block; its hidden window follows the process lifetime.
                () -> { if (nativePresent && !deferNativeShutdown) shutdownNative(); });
    }
}
