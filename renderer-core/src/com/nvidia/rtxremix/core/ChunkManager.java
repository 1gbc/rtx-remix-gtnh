package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.Transform;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** Schedules captured sections and owns their native layers and placements. */
public final class ChunkManager<F, S, D, M> {
    public interface Host<F, S, D, M> {
        /** Return a render-thread predicate to opt in to parallel conversion and time-sliced uploads. */
        default Predicate<TerrainSection> streamingPriority() { return null; }
        boolean prepareMaterials(F frame);
        List<S> splitSurfaces(List<S> surfaces);
        /** Immutable CPU-only partitioner for this atlas generation, or null to split on the host thread. */
        default UnaryOperator<List<S>> workerSplit() { return null; }
        TerrainSectionMeshes<D, M> buildSection(F frame, TerrainSection section, List<S> surfaces);
        void requestRebuild(F frame, TerrainSection section);
        void releaseDepth(D depth);
        void sectionChanged(M previous, M replacement);
    }

    @FunctionalInterface
    public interface SubmittedSection<D, M> {
        void accept(M metadata, boolean usesAtlas, D opaqueDepth, D solidLeafDepth, D waterDepth);
    }

    public record CaptureStatus(int pending, long bytes, boolean asynchronous, int preparing, int deferred) {}
    public record DrawState(double x, double y, double z, int originX, int originZ, boolean water,
                            boolean glass, boolean clearGlass, boolean solidDistantLeaves,
                            long terrainBlend, long solidLeafBlend, long decalBlend) {
        public DrawState(double x, double y, double z, int originX, int originZ, boolean water, boolean glass,
                boolean clearGlass, boolean solidDistantLeaves, long terrainBlend, long solidLeafBlend) {
            this(x, y, z, originX, originZ, water, glass, clearGlass, solidDistantLeaves, terrainBlend, solidLeafBlend, 0);
        }
        public DrawState(double x, double y, double z, int originX, int originZ, boolean water, boolean glass,
                boolean solidDistantLeaves, long terrainBlend, long solidLeafBlend) {
            this(x, y, z, originX, originZ, water, glass, false, solidDistantLeaves, terrainBlend, solidLeafBlend);
        }

        public DrawState(double x, double y, double z, int originX, int originZ, boolean water,
                boolean solidDistantLeaves, long terrainBlend, long solidLeafBlend) {
            this(x, y, z, originX, originZ, water, false, solidDistantLeaves, terrainBlend, solidLeafBlend);
        }
    }

    private final RemixMeshStore meshes;
    private final Host<F, S, D, M> host;
    private final SectionCapture<S> capture;
    private final TerrainSectionStore<TerrainSectionMeshes<D, M>> sections;
    private final Transform placement = new Transform();
    private long generation;
    private int submittedDistance;
    private boolean releaseReadyPending = true;

    ChunkManager(RemixMeshStore meshes, Host<F, S, D, M> host, boolean asynchronous, UnaryOperator<S> prepare) {
        this.meshes = meshes;
        this.host = host;
        capture = new SectionCapture<>(asynchronous, prepare, host.streamingPriority());
        sections = new TerrainSectionStore<>(assets -> assets.retire(host::releaseDepth),
                assets -> assets.discard(host::releaseDepth), assets -> assets.releaseHostDepth(host::releaseDepth),
                (previous, replacement) -> host.sectionChanged(previous == null ? null : previous.metadata,
                        replacement == null ? null : replacement.metadata));
    }

    public boolean accepts(TerrainSection section, int buildTime) {
        return sections.accepts(section, buildTime) && !capture.hasNewerBuild(section, buildTime);
    }

    public enum OpaqueStatus { INCOMPLETE, OPAQUE_ONLY, WITH_OPTICS }

    /** Resolve both decisions from the same generation and live meshes in one section lookup. */
    public OpaqueStatus opaqueStatus(int x, int y, int z, Object owner, int buildTime) {
        var resident = sections.resident(TerrainSection.key(x, y, z));
        if (resident == null || resident.buildTime() != buildTime || !hasLiveOpaqueAssets(resident, owner)) {
            return OpaqueStatus.INCOMPLETE;
        }
        var assets = resident.assets();
        return assets.clearGlass == null && assets.water == null && assets.glass == null
                && assets.translucentFallback() == null ? OpaqueStatus.OPAQUE_ONLY : OpaqueStatus.WITH_OPTICS;
    }

    /** Requires the current loader build and at least one live native opaque or cutout mesh. */
    public boolean coversOpaque(int x, int y, int z, Object owner, int buildTime) {
        return opaqueStatus(x, y, z, owner, buildTime) != OpaqueStatus.INCOMPLETE;
    }

    /** Early presentation cannot rely on a later optical pass to fill in visible glass or liquid. */
    public boolean coversOpaqueWithoutOptics(int x, int y, int z, Object owner, int buildTime) {
        return opaqueStatus(x, y, z, owner, buildTime) == OpaqueStatus.OPAQUE_ONLY;
    }

    /** True when this section already has a live resident opaque mesh for the same owner while a rebuild is queued. */
    public boolean hasLiveOpaque(int x, int y, int z, Object owner, int buildTime) {
        var resident = sections.resident(TerrainSection.key(x, y, z));
        if (resident == null || resident.buildTime() > buildTime) return false;
        return hasLiveOpaqueAssets(resident, owner);
    }

    /** Returns a short diagnostic tag explaining why a visible section is not live-covered, or {@code null} if covered. */
    public String diagnoseOpaque(int x, int y, int z, Object owner, int buildTime) {
        var resident = sections.resident(TerrainSection.key(x, y, z));
        if (resident == null) return "no_resident";
        if (resident.buildTime() > buildTime) return "newer_resident(" + resident.buildTime() + ">" + buildTime + ")";
        var section = resident.section();
        var assets = resident.assets();
        if (section.owner() != owner) return "owner_mismatch";
        if (section.isDisposed()) return "disposed";
        if (!section.opaqueComplete()) return "opaque_incomplete";
        if (assets.opaque == null && assets.leaves == null && assets.clearGlass == null) return "no_opaque_mesh";
        if (assets.opaque != null && !available(assets.opaque)) return "opaque_unavail";
        if (assets.decal != null && (!available(assets.opaque) || !available(assets.decal))) return "decal_unavail";
        if (assets.leaves != null && !available(assets.leaves)) return "leaves_unavail";
        if (assets.clearGlass != null && !available(assets.clearGlass.cutout())) return "clear_glass_unavail";
        return null;
    }

    private static <D, M> boolean hasLiveOpaqueAssets(
            TerrainSectionStore.Resident<TerrainSectionMeshes<D, M>> resident, Object owner) {
        var section = resident.section();
        var assets = resident.assets();
        return section.owner() == owner && section.opaqueComplete() && !section.isDisposed()
                && (assets.opaque != null || assets.leaves != null || assets.clearGlass != null)
                && (assets.opaque == null || available(assets.opaque))
                && (assets.decal == null || (available(assets.opaque) && available(assets.decal)))
                && (assets.leaves == null || available(assets.leaves))
                && (assets.clearGlass == null || available(assets.clearGlass.cutout()));
    }

    public boolean coversTranslucent(TerrainSection.Build build) {
        return translucentAssets(build) != null;
    }

    public enum TranslucentCoverage { OWNED, NO_DRAWS, UNAVAILABLE, HOST_MATERIAL, DISABLED }

    /** The host can omit color only when every drawn build has live native optics. */
    public boolean ownsTranslucentColor(List<TerrainSection.Build> builds, boolean water, boolean glass) {
        return translucentCoverage(builds, water, glass) == TranslucentCoverage.OWNED;
    }

    /** Report the first blocker in draw order without a second resident scan. */
    public TranslucentCoverage translucentCoverage(List<TerrainSection.Build> builds, boolean water, boolean glass) {
        if (builds == null || builds.isEmpty()) return TranslucentCoverage.NO_DRAWS;
        for (var build : builds) {
            var assets = translucentAssets(build);
            if (assets == null) return TranslucentCoverage.UNAVAILABLE;
            if (assets.translucentFallback() != null) return TranslucentCoverage.HOST_MATERIAL;
            if ((assets.water != null && !water) || (assets.glass != null && !glass)) return TranslucentCoverage.DISABLED;
        }
        return TranslucentCoverage.OWNED;
    }

    /** True when a single section's translucent geometry is completely covered by live RTX optics with no host fallback. */
    public boolean ownsTranslucentSection(int x, int y, int z, Object owner, int buildTime,
            boolean water, boolean glass) {
        var resident = sections.resident(TerrainSection.key(x, y, z));
        if (resident == null || resident.buildTime() != buildTime) return false;
        var section = resident.section();
        var assets = resident.assets();
        return section.owner() == owner && !section.isDisposed() && section.translucentComplete()
                && assets.translucentFallback() == null
                && (assets.water != null || assets.glass != null)
                && (assets.water == null || (water && available(assets.water) && assets.water.depth != null))
                && (assets.glass == null || (glass && available(assets.glass) && assets.glass.depth != null));
    }

    private TerrainSectionMeshes<D, M> translucentAssets(TerrainSection.Build build) {
        var resident = sections.resident(TerrainSection.key(build.x(), build.y(), build.z()));
        if (resident == null || resident.buildTime() != build.version()) return null;
        var section = resident.section();
        var assets = resident.assets();
        boolean covered = section.owner() == build.owner() && !section.isDisposed() && section.translucentComplete()
                && (assets.water == null || (available(assets.water) && assets.water.depth != null))
                && (assets.glass == null || (available(assets.glass) && assets.glass.depth != null))
                && (assets.water != null || assets.glass != null || assets.translucentFallback() != null);
        return covered ? assets : null;
    }

    public boolean collectTranslucentGeometry(List<TerrainSection.Build> builds, Consumer<D> water, Consumer<D> fallback) {
        return collectTranslucentGeometry(builds, water, fallback, fallback);
    }

    public boolean collectTranslucentGeometry(List<TerrainSection.Build> builds, Consumer<D> water, Consumer<D> glass,
            Consumer<D> fallback) {
        if (builds.isEmpty() || !builds.stream().allMatch(this::coversTranslucent)) return false;
        return collectTranslucentGeometry(builds, water, glass, fallback, ignored -> {});
    }

    public boolean collectTranslucentGeometry(List<TerrainSection.Build> builds, Consumer<D> water, Consumer<D> glass,
            Consumer<D> fallback, Consumer<TerrainSection.Build> unresolved) {
        boolean covered = false;
        for (var build : builds) {
            var assets = translucentAssets(build);
            if (assets == null) {
                unresolved.accept(build);
                continue;
            }
            covered = true;
            if (assets.water != null) water.accept(assets.water.depth);
            if (assets.glass != null) glass.accept(assets.glass.depth);
            if (assets.translucentFallback() != null) fallback.accept(assets.translucentFallback());
        }
        return covered;
    }

    public void accept(TerrainSection section, int buildTime, long bytes, long preparedBytes, Supplier<List<S>> copy) {
        if (accepts(section, buildTime)) capture.accept(section, buildTime, bytes, preparedBytes, copy);
    }

    /** Shares terrain maintenance limits between coverage and scene publication in the same world render. */
    public void beginFrame() {
        capture.beginFrame();
        releaseReadyPending = true;
    }

    /** Runs before draw. A reentrant scene transition invalidates the old frame. */
    public boolean update(F frame, double x, double y, double z) {
        long frameGeneration = generation;
        if (releaseReadyPending) {
            releaseReadyPending = false;
            meshes.releaseReady();
        }
        capture.pruneDisposed();
        sections.pruneDisposed();
        if (capture.pendingCount() != 0 && host.prepareMaterials(frame) && generation == frameGeneration) {
            capture.upload(x, y, z, meshes::hasUploadBudget, host::splitSurfaces,
                    capture.async() ? host.workerSplit() : null, (snapshot, surfaces) ->
                    sections.publish(snapshot.section(), snapshot.buildTime(), () -> capture.isCurrent(snapshot),
                            () -> host.buildSection(frame, snapshot.section(), surfaces)));
        }
        if (generation != frameGeneration) return false;
        capture.drainRecaptures(meshes.hasUploadBudget(), section -> host.requestRebuild(frame, section));
        return generation == frameGeneration;
    }

    public int draw(DrawState state, SubmittedSection<D, M> onSubmitted) {
        return draw(state, null, onSubmitted, ignored -> {});
    }

    public int draw(DrawState state, SubmittedSection<D, M> onSubmitted, Consumer<D> onClearGlass) {
        return draw(state, null, onSubmitted, onClearGlass);
    }

    public int draw(DrawState state, Predicate<TerrainSection> withinRange, SubmittedSection<D, M> onSubmitted,
            Consumer<D> onClearGlass) {
        return draw(state, withinRange, null, onSubmitted, onClearGlass);
    }

    public int draw(DrawState state, Predicate<TerrainSection> withinRange, Predicate<TerrainSection> clearGlassReady,
            SubmittedSection<D, M> onSubmitted, Consumer<D> onClearGlass) {
        int drawn = 0;
        double farthestSquared = 0;
        var residentList = sections.residents();
        for (int i = 0, n = residentList.size(); i < n; i++) {
            var resident = residentList.get(i);
            var section = resident.section();
            var assets = resident.assets();
            if (withinRange != null && !withinRange.test(section)) {
                assets.hideInstances();
                // Light selection has its own distance budget and also visits sections with no mesh.
                onSubmitted.accept(assets.metadata, false, null, null, null);
                continue;
            }
            boolean opaque = available(assets.opaque);
            boolean leaves = available(assets.leaves);
            boolean water = state.water() && available(assets.water);
            boolean glass = state.glass() && available(assets.glass);
            placement.setTranslation(section.x() - state.originX(), section.y(), section.z() - state.originZ());
            if (opaque) {
                show(assets.opaque, 0, state.terrainBlend(), state);
                drawn++;
            }
            if (available(assets.decal)) {
                if (opaque) {
                    show(assets.decal, InstanceCategoryBit.DECAL_STATIC, state.decalBlend(), state);
                    drawn++;
                } else {
                    assets.decal.mesh.hide();
                }
            }
            if (leaves) {
                assets.solidLeaves = state.solidDistantLeaves()
                        && isDistant(section, state.x(), state.y(), state.z(), assets.solidLeaves);
                show(assets.leaves, 0, assets.solidLeaves ? state.solidLeafBlend() : state.terrainBlend(), state);
                drawn++;
            }
            if (water) {
                show(assets.water, InstanceCategoryBit.ANIMATED_WATER, 0, state);
                drawn++;
            } else if (available(assets.water)) {
                assets.water.mesh.hide();
            }
            if (glass) {
                show(assets.glass, 0, 0, state);
                drawn++;
            } else if (available(assets.glass)) {
                assets.glass.mesh.hide();
            }
            boolean clearGlass = drawClearGlass(state, section, assets.clearGlass, clearGlassReady, onClearGlass);
            if (clearGlass) drawn++;
            if (opaque || leaves || water || glass || clearGlass) {
                double dx = section.x() + 8 - state.x();
                double dz = section.z() + 8 - state.z();
                farthestSquared = Math.max(farthestSquared, dx * dx + dz * dz);
            }
            onSubmitted.accept(assets.metadata, opaque || leaves || glass || clearGlass, opaque ? assets.opaque.depth : null,
                    leaves && assets.solidLeaves ? assets.leaves.depth : null, water ? assets.water.depth : null);
        }
        submittedDistance = (int) Math.sqrt(farthestSquared);
        return drawn;
    }

    private boolean drawClearGlass(DrawState state, TerrainSection section, TerrainSectionMeshes.ClearGlass<D> glass,
            Predicate<TerrainSection> clearGlassReady, Consumer<D> onSubmitted) {
        if (glass == null) return false;
        var translucent = glass.translucent();
        var cutout = glass.cutout();
        if (state.clearGlass() && clearGlassReady != null && !clearGlassReady.test(section)) {
            cutout.mesh.hide();
            if (translucent != null) translucent.mesh.hide();
            return false;
        }
        if (state.clearGlass() && available(translucent) && translucent.depth != null) {
            if (available(cutout)) cutout.mesh.hide();
            show(translucent, 0, 0, state);
            onSubmitted.accept(translucent.depth);
            return true;
        }
        if (available(translucent)) translucent.mesh.hide();
        if (!available(cutout)) return false;
        show(cutout, 0, state.terrainBlend(), state);
        return true;
    }

    private static boolean available(TerrainSectionMeshes.Layer<?> layer) {
        return layer != null && layer.mesh.available();
    }

    private void show(TerrainSectionMeshes.Layer<D> layer, int category, long blend, DrawState state) {
        layer.mesh.show(placement, category, blend, state.originX(), state.originZ());
    }

    static boolean isDistant(TerrainSection section, double x, double y, double z, boolean previouslySolid) {
        double dx = Math.max(0, Math.abs(x - section.x() - 8) - 8);
        double dy = Math.max(0, Math.abs(y - section.y() - 8) - 8);
        double dz = Math.max(0, Math.abs(z - section.z() - 8) - 8);
        int limit = previouslySolid ? 64 : 72;
        return dx * dx + dy * dy + dz * dz >= limit * limit;
    }

    public int submittedDistance() { return submittedDistance; }
    public int residentCount() { return sections.size(); }

    public CaptureStatus captureStatus() {
        return new CaptureStatus(capture.pendingCount(), capture.pendingBytes(), capture.async(),
                capture.preparingCount(), capture.deferredCount());
    }

    void discardCapture() {
        generation++;
        capture.clear();
    }

    void releaseResidents() {
        submittedDistance = 0;
        sections.clearHostResources();
    }

    void closeCapture() { capture.close(); }
}
