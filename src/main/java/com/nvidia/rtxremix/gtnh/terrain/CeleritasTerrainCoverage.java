package com.nvidia.rtxremix.gtnh.terrain;

import com.gtnewhorizons.angelica.rendering.celeritas.AngelicaRenderSectionManager;
import com.gtnewhorizons.angelica.rendering.celeritas.BlockRenderLayer;
import com.nvidia.rtxremix.core.TerrainSection;
import net.minecraft.tileentity.TileEntity;
import org.embeddedt.embeddium.impl.render.chunk.compile.sorting.QuadPrimitiveType;
import org.embeddedt.embeddium.impl.render.chunk.data.MinecraftBuiltRenderSectionData;
import org.embeddedt.embeddium.impl.render.chunk.region.RenderRegion;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkMeshFormats;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

public final class CeleritasTerrainCoverage {
    private CeleritasTerrainCoverage() {}

    public static boolean captures(TerrainRenderPass pass) {
        return pass.name().equals("solid") || pass.name().equals("cutout_mipped");
    }

    /**
     * Keep sections that Celeritas marks visible, off-frustum sections within render distance (for reflections/shadows),
     * and interior in-frustum sections well inside render distance so async occlusion lag or graph occlusion cannot
     * hide and pop whole local chunks when moving back and forth. Only the outer 2-chunk horizon ring defers to
     * Celeritas's published visibility snapshot.
     */
    public static boolean shouldKeepSection(boolean hostVisible, boolean withinFrustum, boolean withinRenderDistance,
            boolean withinInteriorDistance) {
        if (hostVisible) return true;
        if (!withinRenderDistance) return false;
        return !withinFrustum || withinInteriorDistance;
    }

    /** These renderers can blend against the terrain without writing depth. */
    public static boolean hasBlockEntityDraws(AngelicaRenderSectionManager manager) {
        if (!manager.getSectionsWithGlobalEntities().isEmpty()) return true;
        var lists = manager.getRenderLists().iterator(false);
        while (lists.hasNext()) {
            if (lists.next().getSectionsWithEntitiesCount() != 0) return true;
        }
        return false;
    }

    /**
     * Streams visible and global Celeritas block entities without allocating a combined iterator list.
     * Checks global block entities first because multiblocks and beacons reject early pass-0 in O(1).
     */
    @SuppressWarnings("unchecked")
    public static void visitBlockEntities(AngelicaRenderSectionManager manager, Predicate<TileEntity> visitor) {
        for (var section : manager.getSectionsWithGlobalEntities()) {
            var context = section.getBuiltContext();
            if (context instanceof MinecraftBuiltRenderSectionData<?, ?> built && built.globalBlockEntities != null) {
                var tiles = (List<TileEntity>) built.globalBlockEntities;
                for (int i = 0, n = tiles.size(); i < n; i++) {
                    if (!visitor.test(tiles.get(i))) return;
                }
            }
        }
        var lists = manager.getRenderLists().iterator(false);
        while (lists.hasNext()) {
            var list = lists.next();
            if (list.getSectionsWithEntitiesCount() == 0) continue;
            var region = list.getRegion();
            var sections = list.sectionsWithEntitiesIterator();
            if (sections == null) continue;
            while (sections.hasNext()) {
                var section = region.getSection(sections.nextByteAsInt());
                if (section == null) continue;
                var context = section.getBuiltContext();
                if (context instanceof MinecraftBuiltRenderSectionData<?, ?> built && built.culledBlockEntities != null) {
                    var tiles = (List<TileEntity>) built.culledBlockEntities;
                    for (int i = 0, n = tiles.size(); i < n; i++) {
                        if (!visitor.test(tiles.get(i))) return;
                    }
                }
            }
        }
    }

    public static boolean covers(AngelicaRenderSectionManager manager, TerrainSection.OpaqueCoverage coverage,
            boolean requireAll) {
        var stages = manager.getRenderPassConfiguration().vanillaRenderStages();
        var passes = new ArrayList<>(stages.getOrDefault(BlockRenderLayer.SOLID, List.of()));
        passes.addAll(stages.getOrDefault(BlockRenderLayer.CUTOUT_MIPPED, List.of()));
        if (passes.isEmpty() || passes.stream().anyMatch(pass -> !captures(pass)
                || !(pass.primitiveType() instanceof QuadPrimitiveType)
                || (pass.vertexType() != ChunkMeshFormats.COMPACT && pass.vertexType() != ChunkMeshFormats.VANILLA_LIKE))) {
            return false;
        }

        boolean hasOpaque = false;
        var lists = manager.getRenderLists().iterator(false);
        while (lists.hasNext()) {
            var list = lists.next();
            var region = list.getRegion();
            var sections = list.getSectionsWithGeometry();
            for (int i = 0; i < list.getSectionsWithGeometryCount(); i++) {
                int index = Byte.toUnsignedInt(sections[i]);
                if (!hasOpaqueData(region, passes, index)) continue;
                var section = region.getSection(index);
                if (!(section instanceof CeleritasTerrainBuild version)) return false;
                if (requireAll && section.isDisposed()) return false;
                boolean ready = coverage.covers(section.getOriginX(), section.getOriginY(), section.getOriginZ(),
                        section, version.remixGtnh$meshVersion());
                if (requireAll && !ready) return false;
                hasOpaque = true;
            }
        }
        return hasOpaque;
    }

    public static List<TerrainSection.Build> translucentDraw(AngelicaRenderSectionManager manager, TerrainRenderPass pass) {
        if (!isSupportedTranslucentPass(pass) || !pass.equals(configuredTranslucentPass(manager))) return null;
        var builds = new ArrayList<TerrainSection.Build>();
        var lists = manager.getRenderLists().iterator(false);
        while (lists.hasNext()) {
            var list = lists.next();
            var region = list.getRegion();
            var storage = region.getStorage(pass);
            if (storage == null) continue;
            var sections = list.getSectionsWithGeometry();
            for (int i = 0; i < list.getSectionsWithGeometryCount(); i++) {
                int index = Byte.toUnsignedInt(sections[i]);
                if (storage.getSliceMask(index) == 0) continue;
                var section = region.getSection(index);
                if (!(section instanceof CeleritasTerrainBuild version) || section.isDisposed()) return null;
                builds.add(new TerrainSection.Build(section.getOriginX(), section.getOriginY(), section.getOriginZ(),
                        section, version.remixGtnh$meshVersion()));
            }
        }
        return builds;
    }

    public static boolean hasEmptyTranslucentDraw(AngelicaRenderSectionManager manager) {
        var pass = configuredTranslucentPass(manager);
        if (!isSupportedTranslucentPass(pass)) return false;
        var lists = manager.getRenderLists().iterator(false);
        while (lists.hasNext()) {
            var list = lists.next();
            var storage = list.getRegion().getStorage(pass);
            if (storage == null) continue;
            var sections = list.getSectionsWithGeometry();
            for (int i = 0; i < list.getSectionsWithGeometryCount(); i++) {
                if (storage.getSliceMask(Byte.toUnsignedInt(sections[i])) != 0) return false;
            }
        }
        return true;
    }

    private static TerrainRenderPass configuredTranslucentPass(AngelicaRenderSectionManager manager) {
        var stages = manager.getRenderPassConfiguration().vanillaRenderStages();
        var passes = stages.getOrDefault(BlockRenderLayer.TRANSLUCENT, List.of());
        return passes.size() == 1 ? passes.iterator().next() : null;
    }

    private static boolean isSupportedTranslucentPass(TerrainRenderPass pass) {
        return pass != null && pass.name().equals("translucent") && pass.primitiveType() == QuadPrimitiveType.TRIANGULATED
                && (pass.vertexType() == ChunkMeshFormats.COMPACT || pass.vertexType() == ChunkMeshFormats.VANILLA_LIKE);
    }

    private static boolean hasOpaqueData(RenderRegion region, List<TerrainRenderPass> passes, int index) {
        for (var pass : passes) {
            var storage = region.getStorage(pass);
            if (storage != null && storage.getSliceMask(index) != 0) return true;
        }
        return false;
    }
}
