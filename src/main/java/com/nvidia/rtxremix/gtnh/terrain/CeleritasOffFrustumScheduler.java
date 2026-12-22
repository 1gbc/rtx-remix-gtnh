package com.nvidia.rtxremix.gtnh.terrain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/**
 * Bounded, distance-prioritized off-frustum and occluded section supplement for Celeritas meshing.
 *
 * <p>Adapts the loaded-only, distance-first dirty selection policy of NVIDIA's
 * {@code ColumnPublicationOrchestrator#submitDirtyBuilds} to Celeritas's stock
 * {@code RenderSectionManager#updateChunks} / {@code submitRebuildTasks} pipeline without loading
 * world chunks, creating a second worker pool, tampering with {@code pendingUpdate} or
 * {@code buildId}, or scheduling translucency sort tasks.
 */
public final class CeleritasOffFrustumScheduler<S> {
    public static final String ENABLED_PROPERTY = "rtxremix.gtnh.celeritasOffFrustumTerrain";
    public static final String RADIUS_PROPERTY = "rtxremix.gtnh.celeritasOffFrustumRadius";
    public static final String MAX_SCAN_PROPERTY = "rtxremix.gtnh.celeritasOffFrustumMaxScan";
    public static final String MAX_QUEUE_PROPERTY = "rtxremix.gtnh.celeritasOffFrustumMaxQueue";

    public static final int DEFAULT_RADIUS_XZ = 4;
    public static final int DEFAULT_RADIUS_Y = 4;
    public static final int MIN_RADIUS = 1;
    public static final int MAX_RADIUS = 8;

    public static final int DEFAULT_MAX_SCAN_PER_FRAME = 512;
    public static final int MIN_MAX_SCAN_PER_FRAME = 32;
    public static final int MAX_MAX_SCAN_PER_FRAME = 4096;

    public static final int DEFAULT_MAX_QUEUE_PER_FRAME = 16;
    public static final int MIN_MAX_QUEUE_PER_FRAME = 1;
    public static final int MAX_MAX_QUEUE_PER_FRAME = 128;
    private static final long SUPPLEMENTAL_PRIORITY_BASE = 1L << 62;

    public enum UpdateKind {
        REBUILD,
        INITIAL_BUILD
    }

    @FunctionalInterface
    public interface SectionLookup<S> {
        S findLoaded(int sectionX, int sectionY, int sectionZ);
    }

    public interface SectionInspector<S> {
        boolean isDisposed(S section);

        boolean isBuildInFlight(S section);

        UpdateKind pendingBuildKind(S section);

        long squaredDistanceFromBlockCenter(S section, int cameraBlockX, int cameraBlockY, int cameraBlockZ);

        long positionKey(S section);
    }

    /** Celeritas takes the lowest priority number first. Preserve distance order within supplemental work. */
    public static long supplementalPriority(long squaredDistance) {
        return SUPPLEMENTAL_PRIORITY_BASE
                + Math.min(Math.max(squaredDistance, 0L), Long.MAX_VALUE - SUPPLEMENTAL_PRIORITY_BASE);
    }

    private final int configuredRadiusXZ;
    private final int configuredRadiusY;
    private final int maxScanPerFrame;
    private final int maxQueuePerFrame;

    private final ArrayList<S> stagedRebuilds;
    private final ArrayList<S> stagedInitialBuilds;

    private boolean updateImmediately;
    private boolean hasStagedBatch;
    private boolean wasCaptureActive;

    private int cachedRadiusXZ = -1;
    private int cachedRadiusY = -1;
    private int[] cachedOffsets = new int[0];

    private boolean hasLastCameraSection;
    private int lastCamSectionX;
    private int lastCamSectionY;
    private int lastCamSectionZ;
    private int scanCursor;

    public CeleritasOffFrustumScheduler(int radiusXZ, int radiusY, int maxScanPerFrame, int maxQueuePerFrame) {
        this.configuredRadiusXZ = clamp(radiusXZ, MIN_RADIUS, MAX_RADIUS);
        this.configuredRadiusY = clamp(radiusY, MIN_RADIUS, this.configuredRadiusXZ);
        this.maxScanPerFrame = clamp(maxScanPerFrame, MIN_MAX_SCAN_PER_FRAME, MAX_MAX_SCAN_PER_FRAME);
        this.maxQueuePerFrame = clamp(maxQueuePerFrame, MIN_MAX_QUEUE_PER_FRAME, MAX_MAX_QUEUE_PER_FRAME);
        this.stagedRebuilds = new ArrayList<>(this.maxQueuePerFrame);
        this.stagedInitialBuilds = new ArrayList<>(this.maxQueuePerFrame);
    }

    public static <S> CeleritasOffFrustumScheduler<S> createDefault() {
        boolean automatic = System.getProperty(ENABLED_PROPERTY) == null;
        int radiusXZ = clamp(Integer.getInteger(RADIUS_PROPERTY, automatic ? 3 : DEFAULT_RADIUS_XZ), MIN_RADIUS, MAX_RADIUS);
        int radiusY = Math.min(radiusXZ, automatic ? 2 : DEFAULT_RADIUS_Y);
        int maxScan = clamp(Integer.getInteger(MAX_SCAN_PROPERTY, automatic ? 48 : DEFAULT_MAX_SCAN_PER_FRAME),
                MIN_MAX_SCAN_PER_FRAME, MAX_MAX_SCAN_PER_FRAME);
        int maxQueue = clamp(Integer.getInteger(MAX_QUEUE_PROPERTY, automatic ? 3 : DEFAULT_MAX_QUEUE_PER_FRAME),
                MIN_MAX_QUEUE_PER_FRAME, MAX_MAX_QUEUE_PER_FRAME);
        return new CeleritasOffFrustumScheduler<>(radiusXZ, radiusY, maxScan, maxQueue);
    }

    public void beginFrame(boolean updateImmediately) {
        this.updateImmediately = updateImmediately;
        clearStagedBatch();
    }

    public void endFrame() {
        this.updateImmediately = false;
        clearStagedBatch();
    }

    /**
     * Called when stock {@code rebuildListHasUpdates()} returns {@code false}.
     *
     * <p>If eligible nearby off-frustum sections exist, stages them for this {@code updateChunks}
     * invocation and returns {@code true} so stock {@code updateChunks} constructs its normal
     * {@code deferredRebuilds} collector and invokes {@code submitRebuildTasks} + {@code builder.tick()}.
     */
    public boolean prepareWhenVisibleQueuesEmpty(
            boolean inShadowPass,
            boolean captureActive,
            int schedulingBudget,
            boolean hasCamera,
            int cameraBlockX,
            int cameraBlockY,
            int cameraBlockZ,
            int renderDistance,
            int minSection,
            int maxSection,
            SectionLookup<S> lookup,
            SectionInspector<S> inspector) {
        if (inShadowPass) {
            return false;
        }
        if (!captureActive) {
            onCaptureInactive();
            return false;
        }
        if (this.updateImmediately || schedulingBudget <= 0 || !hasCamera) {
            return false;
        }
        collectCandidates(cameraBlockX, cameraBlockY, cameraBlockZ, renderDistance, minSection, maxSection,
                lookup, inspector);
        this.hasStagedBatch = true;
        return !this.stagedRebuilds.isEmpty() || !this.stagedInitialBuilds.isEmpty();
    }

    /**
     * Called immediately after stock visible {@code REBUILD} and {@code INITIAL_BUILD} queues have
     * had their execution opportunity on the shared {@code deferredRebuilds} collector.
     */
    public void afterVisibleInitialBuild(
            boolean inShadowPass,
            boolean captureActive,
            boolean hasCamera,
            int cameraBlockX,
            int cameraBlockY,
            int cameraBlockZ,
            int renderDistance,
            int minSection,
            int maxSection,
            SectionLookup<S> lookup,
            SectionInspector<S> inspector,
            BooleanSupplier canOffer,
            BiConsumer<UpdateKind, List<S>> dispatch) {
        try {
            if (inShadowPass) {
                return;
            }
            if (!captureActive) {
                onCaptureInactive();
                return;
            }
            if (this.updateImmediately || !hasCamera || !canOffer.getAsBoolean()) {
                return;
            }
            if (!this.hasStagedBatch) {
                collectCandidates(cameraBlockX, cameraBlockY, cameraBlockZ, renderDistance, minSection, maxSection,
                        lookup, inspector);
            }
            if (!this.stagedRebuilds.isEmpty() && canOffer.getAsBoolean()) {
                dispatch.accept(UpdateKind.REBUILD, this.stagedRebuilds);
            }
            if (!this.stagedInitialBuilds.isEmpty() && canOffer.getAsBoolean()) {
                dispatch.accept(UpdateKind.INITIAL_BUILD, this.stagedInitialBuilds);
            }
        } finally {
            clearStagedBatch();
        }
    }

    int scanCursorForTest() {
        return this.scanCursor;
    }

    int cachedOffsetCountForTest() {
        return this.cachedOffsets.length / 3;
    }

    private void onCaptureInactive() {
        if (this.wasCaptureActive) {
            this.wasCaptureActive = false;
            this.scanCursor = 0;
            this.hasLastCameraSection = false;
        }
        clearStagedBatch();
    }

    private void clearStagedBatch() {
        this.stagedRebuilds.clear();
        this.stagedInitialBuilds.clear();
        this.hasStagedBatch = false;
    }

    private void collectCandidates(
            int cameraBlockX,
            int cameraBlockY,
            int cameraBlockZ,
            int renderDistance,
            int minSection,
            int maxSection,
            SectionLookup<S> lookup,
            SectionInspector<S> inspector) {
        Objects.requireNonNull(lookup, "lookup");
        Objects.requireNonNull(inspector, "inspector");
        this.stagedRebuilds.clear();
        this.stagedInitialBuilds.clear();

        if (!this.wasCaptureActive) {
            this.wasCaptureActive = true;
            this.scanCursor = 0;
            this.hasLastCameraSection = false;
        }

        int effectiveRadiusXZ = Math.min(this.configuredRadiusXZ, Math.max(0, renderDistance));
        if (effectiveRadiusXZ <= 0 || minSection >= maxSection) {
            return;
        }
        int effectiveRadiusY = Math.min(this.configuredRadiusY, effectiveRadiusXZ);
        ensureOffsetTable(effectiveRadiusXZ, effectiveRadiusY);

        int totalOffsets = this.cachedOffsets.length / 3;
        if (totalOffsets == 0) {
            return;
        }

        int camSecX = cameraBlockX >> 4;
        int camSecY = cameraBlockY >> 4;
        int camSecZ = cameraBlockZ >> 4;
        if (!this.hasLastCameraSection
                || camSecX != this.lastCamSectionX
                || camSecY != this.lastCamSectionY
                || camSecZ != this.lastCamSectionZ) {
            this.lastCamSectionX = camSecX;
            this.lastCamSectionY = camSecY;
            this.lastCamSectionZ = camSecZ;
            this.hasLastCameraSection = true;
            this.scanCursor = 0;
        }

        if (this.scanCursor >= totalOffsets) {
            this.scanCursor = 0;
        }

        int scanLimit = Math.min(this.maxScanPerFrame, totalOffsets);
        for (int step = 0; step < scanLimit; step++) {
            int offsetIndex = this.scanCursor;
            this.scanCursor = (offsetIndex + 1 == totalOffsets) ? 0 : offsetIndex + 1;

            int base = offsetIndex * 3;
            int sy = camSecY + this.cachedOffsets[base + 1];
            if (sy < minSection || sy >= maxSection) {
                continue;
            }
            int sx = camSecX + this.cachedOffsets[base];
            int sz = camSecZ + this.cachedOffsets[base + 2];

            S section = lookup.findLoaded(sx, sy, sz);
            if (section == null || inspector.isDisposed(section) || inspector.isBuildInFlight(section)) {
                continue;
            }

            UpdateKind kind = inspector.pendingBuildKind(section);
            if (kind == UpdateKind.REBUILD) {
                this.stagedRebuilds.add(section);
            } else if (kind == UpdateKind.INITIAL_BUILD) {
                this.stagedInitialBuilds.add(section);
            } else {
                continue;
            }
            if (this.stagedRebuilds.size() + this.stagedInitialBuilds.size() >= this.maxQueuePerFrame) {
                break;
            }
        }

        Comparator<S> comparator = (left, right) -> {
            int distanceOrder = Long.compare(
                    inspector.squaredDistanceFromBlockCenter(left, cameraBlockX, cameraBlockY, cameraBlockZ),
                    inspector.squaredDistanceFromBlockCenter(right, cameraBlockX, cameraBlockY, cameraBlockZ));
            return distanceOrder != 0
                    ? distanceOrder
                    : Long.compare(inspector.positionKey(left), inspector.positionKey(right));
        };
        if (this.stagedRebuilds.size() > 1) {
            this.stagedRebuilds.sort(comparator);
        }
        if (this.stagedInitialBuilds.size() > 1) {
            this.stagedInitialBuilds.sort(comparator);
        }
    }

    private void ensureOffsetTable(int radiusXZ, int radiusY) {
        if (this.cachedRadiusXZ == radiusXZ && this.cachedRadiusY == radiusY) {
            return;
        }
        this.cachedRadiusXZ = radiusXZ;
        this.cachedRadiusY = radiusY;
        this.scanCursor = 0;

        int maxRadiusSq = radiusXZ * radiusXZ;
        int capacity = (2 * radiusXZ + 1) * (2 * radiusY + 1) * (2 * radiusXZ + 1);
        int[][] entries = new int[capacity][];
        int count = 0;
        for (int dx = -radiusXZ; dx <= radiusXZ; dx++) {
            int dxSq = dx * dx;
            for (int dz = -radiusXZ; dz <= radiusXZ; dz++) {
                if (dxSq + dz * dz > maxRadiusSq) {
                    continue;
                }
                for (int dy = -radiusY; dy <= radiusY; dy++) {
                    entries[count++] = new int[]{dx, dy, dz, dxSq + dy * dy + dz * dz};
                }
            }
        }
        Arrays.sort(entries, 0, count, (a, b) -> {
            int dist = Integer.compare(a[3], b[3]);
            if (dist != 0) return dist;
            int dy = Integer.compare(Math.abs(a[1]), Math.abs(b[1]));
            if (dy != 0) return dy;
            dy = Integer.compare(a[1], b[1]);
            if (dy != 0) return dy;
            int dx = Integer.compare(a[0], b[0]);
            if (dx != 0) return dx;
            return Integer.compare(a[2], b[2]);
        });
        int[] packed = new int[count * 3];
        for (int i = 0; i < count; i++) {
            packed[i * 3] = entries[i][0];
            packed[i * 3 + 1] = entries[i][1];
            packed[i * 3 + 2] = entries[i][2];
        }
        this.cachedOffsets = packed;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
