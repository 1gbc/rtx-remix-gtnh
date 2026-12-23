package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.block.Block;
import net.minecraft.world.IBlockAccess;

import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

/**
 * Experimental mesh-version-bound Pass-1 block provenance for Angelica / Celeritas chunk builds.
 *
 * <p>Records the emitting {@link Block}, its metadata, and the surrounding block states from
 * Angelica's build view. The immutable snapshot follows the emitted mesh's {@code buildTime}.
 */
public final class CeleritasTranslucentProvenance {
    public static final String ENABLED_PROPERTY = "rtxremix.gtnh.celeritasTranslucentProvenance";
    private static final boolean ENABLED = RemixClient.booleanProperty(ENABLED_PROPERTY, true);

    private CeleritasTranslucentProvenance() {}

    public static boolean enabled() {
        return ENABLED || RemixClient.wantsModFluids();
    }

    /** Immutable per-cell Pass-1 observation recorded during chunk meshing. */
    public record Entry(Block block, int meta, boolean trusted) {
        public static final Entry AMBIGUOUS = new Entry(null, -1, false);

        public boolean matches(Block liveBlock, int liveMeta) {
            return trusted && block != null && block == liveBlock && meta == liveMeta;
        }
    }

    /** Immutable build-version-bound snapshot of Pass-1 block observations for one 16x16x16 section. */
    public static final class SectionSnapshot {
        private final int buildTime;
        private final Map<Integer, Entry> entries;
        private final Neighborhood neighborhood;
        private final CeleritasTranslucentFaces faces;
        private final boolean enclosedFluid;

        SectionSnapshot(int buildTime, Map<Integer, Entry> entries, Neighborhood neighborhood,
                CeleritasTranslucentFaces faces) {
            this(buildTime, entries, neighborhood, faces, false);
        }

        SectionSnapshot(int buildTime, Map<Integer, Entry> entries, Neighborhood neighborhood,
                CeleritasTranslucentFaces faces, boolean enclosedFluid) {
            this.buildTime = buildTime;
            this.entries = Map.copyOf(entries);
            this.neighborhood = neighborhood;
            this.faces = faces;
            this.enclosedFluid = enclosedFluid;
        }

        CeleritasTranslucentFaces faces() { return faces; }

        Map<Integer, Entry> entries() { return entries; }

        public boolean hasEnclosedFluid() { return enclosedFluid; }

        static int cellX(int key) { return key & 15; }
        static int cellY(int key) { return (key >>> 4) & 15; }
        static int cellZ(int key) { return (key >>> 8) & 15; }

        public boolean matchesBuild(int meshBuildTime) {
            return buildTime == meshBuildTime;
        }

        public Entry at(int localX, int localY, int localZ) {
            if ((localX | localY | localZ) < 0 || localX >= 16 || localY >= 16 || localZ >= 16) {
                return null;
            }
            return entries.get(cellKey(localX, localY, localZ));
        }

        public boolean matches(int meshBuildTime, int localX, int localY, int localZ,
                Block liveBlock, int liveMeta) {
            if (buildTime != meshBuildTime || liveBlock == null) return false;
            var entry = at(localX, localY, localZ);
            return entry != null && entry.matches(liveBlock, liveMeta);
        }

        BitSet newVerificationMask() {
            return new BitSet(neighborhood == null ? 0 : neighborhood.blocks.length);
        }

        boolean matchesNeighborhood(int x, int y, int z, CeleritasTranslucentCapture.BlockAt blockAt,
                CeleritasTranslucentCapture.MetaAt metaAt, BitSet verified) {
            return neighborhood != null && neighborhood.matches(x, y, z, blockAt, metaAt, verified);
        }

        public static SectionSnapshotBuilder builder() {
            return new SectionSnapshotBuilder();
        }

        private static int cellKey(int localX, int localY, int localZ) {
            return (localX & 15) | ((localY & 15) << 4) | ((localZ & 15) << 8);
        }
    }

    /**
     * Accumulates Pass-1 block observations during one section build. Any override texture,
     * null/torn read, or contradictory repeated observation at the same cell downgrades that
     * cell to {@link Entry#AMBIGUOUS}.
     */
    public static final class SectionSnapshotBuilder {
        private final Map<Integer, Entry> entries = new HashMap<>();
        private Neighborhood neighborhood;
        private boolean enclosedFluid;

        SectionSnapshotBuilder() {}

        public void markEnclosedFluid() {
            enclosedFluid = true;
        }

        public void captureNeighborhood(IBlockAccess slice, int sectionX, int sectionY, int sectionZ) {
            if (neighborhood != null) return;
            captureNeighborhood((x, y, z) -> slice.getBlock(sectionX + x, sectionY + y, sectionZ + z),
                    (x, y, z) -> slice.getBlockMetadata(sectionX + x, sectionY + y, sectionZ + z));
        }

        void captureNeighborhood(CeleritasTranslucentCapture.BlockAt blockAt, CeleritasTranslucentCapture.MetaAt metaAt) {
            if (neighborhood == null) neighborhood = new Neighborhood(blockAt, metaAt);
        }

        public void recordPass1Draw(int localX, int localY, int localZ,
                Block beforeBlock, int beforeMeta, boolean beforeOverride,
                Block afterBlock, int afterMeta, boolean afterOverride) {
            if ((localX | localY | localZ) < 0 || localX >= 16 || localY >= 16 || localZ >= 16) {
                return;
            }
            Entry observed = (beforeOverride || afterOverride || beforeBlock == null
                    || beforeBlock != afterBlock || beforeMeta < 0 || beforeMeta != afterMeta)
                    ? Entry.AMBIGUOUS : new Entry(beforeBlock, beforeMeta, true);
            int key = SectionSnapshot.cellKey(localX, localY, localZ);
            entries.merge(key, observed, (prev, next) ->
                    prev.trusted() && next.trusted() && prev.block() == next.block() && prev.meta() == next.meta()
                            ? prev : Entry.AMBIGUOUS);
        }

        public SectionSnapshot build(int buildTime) {
            return build(buildTime, null);
        }

        public SectionSnapshot build(int buildTime, CeleritasTranslucentFaces faces) {
            return new SectionSnapshot(buildTime, entries, neighborhood, faces, enclosedFluid);
        }
    }

    /** A frozen one-block border. Vanilla liquid corners read diagonal neighbors as well as adjacent faces. */
    private static final class Neighborhood {
        private static final int SIDE = 18;
        private final Block[] blocks = new Block[SIDE * SIDE * SIDE];
        // Match WorldSlice's full metadata. GT frames use extra bits for material and covers.
        private final int[] metadata = new int[blocks.length];

        Neighborhood(CeleritasTranslucentCapture.BlockAt blockAt, CeleritasTranslucentCapture.MetaAt metaAt) {
            for (int z = -1; z <= 16; z++) {
                for (int y = -1; y <= 16; y++) {
                    for (int x = -1; x <= 16; x++) {
                        int meta = metaAt.at(x, y, z);
                        if (meta < 0) continue;
                        int index = index(x, y, z);
                        blocks[index] = blockAt.at(x, y, z);
                        metadata[index] = meta;
                    }
                }
            }
        }

        boolean matches(int x, int y, int z, CeleritasTranslucentCapture.BlockAt blockAt,
                CeleritasTranslucentCapture.MetaAt metaAt, BitSet verified) {
            for (int nz = z - 1; nz <= z + 1; nz++) {
                for (int ny = y - 1; ny <= y + 1; ny++) {
                    for (int nx = x - 1; nx <= x + 1; nx++) {
                        int index = index(nx, ny, nz);
                        if (verified.get(index)) continue;
                        var block = blocks[index];
                        if (block == null || block != blockAt.at(nx, ny, nz)
                                || metadata[index] != metaAt.at(nx, ny, nz)) return false;
                        verified.set(index);
                    }
                }
            }
            return true;
        }

        private static int index(int x, int y, int z) {
            return x + 1 + SIDE * (y + 1 + SIDE * (z + 1));
        }
    }
}
