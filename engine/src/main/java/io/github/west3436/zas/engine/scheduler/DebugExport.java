package io.github.west3436.zas.engine.scheduler;

import io.github.west3436.zas.engine.Face;
import io.github.west3436.zas.engine.SectionKeys;
import io.github.west3436.zas.engine.classify.EnclosureFill;
import io.github.west3436.zas.engine.zone.Zone;
import io.github.west3436.zas.engine.zone.ZoneGraph;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Lists the zoned cells, the faces leading out of zones and the cells of unresolved regions inside some
 * regions, for the operator debug overlay (CLIENT-005, CLIENT-011). Part of {@link DimensionEngine}: see
 * {@link DimensionEngine#debugView}. It only reads.
 */
final class DebugExport {
    /**
     * The most cells a {@link DimensionEngine#debugView} lists: the largest enclosure the game allows
     * (GEO-020), so a zone of any size it can form is listed whole.
     */
    static final int DEBUG_MAX_CELLS = EnclosureFill.SETTABLE_MAX_CELLS;

    /** The most faces a {@link DimensionEngine#debugView} lists. */
    static final int DEBUG_MAX_FACES = 32_768;

    /** The most unresolved cells a {@link DimensionEngine#debugView} lists. */
    static final int DEBUG_MAX_UNRESOLVED = 16_384;

    private final ZoneGraph graph;
    private final CellSpace space;
    private final Classifier classifier;
    private final Hotspots hotspots;

    DebugExport(ZoneGraph graph, CellSpace space, Classifier classifier, Hotspots hotspots) {
        this.graph = graph;
        this.space = space;
        this.classifier = classifier;
        this.hotspots = hotspots;
    }

    /**
     * Lists what is in the regions, up to the caps.
     *
     * @param tick the atmos tick last run
     * @param operations the cells its operations found unresolved
     */
    DebugView collect(List<DebugRegion> regions, long tick, List<Long> operations) {
        DebugCollector out = new DebugCollector(regions);
        for (Zone z : graph.zones()) {
            z.forEachCell(cell -> {
                long block = space.position(cell);
                if (!out.inside(block)) {
                    return;
                }
                int sub = subIndex(cell, block);
                out.cell(new DebugView.CellEntry(block, sub, z.id()));
                space.forEachOpenNeighbour(cell, (neighbour, direct) -> {
                    Zone other = graph.zoneOf(neighbour);
                    if (other == z) {
                        return;
                    }
                    long there = space.position(neighbour);
                    if (other != null && other.id() < z.id() && out.inside(there)) {
                        return; // listed from the other zone's side
                    }
                    Face face = faceBetween(block, there);
                    if (face != null) {
                        out.face(new DebugView.FaceEntry(
                                block, sub, face, z.id(), other == null ? DebugView.AMBIENT : other.id(), direct));
                    }
                });
            });
        }

        // Unresolved regions: flood the unzoned cells reachable from known seeds, inside the regions.
        TreeSet<Long> seeds = new TreeSet<>(operations);
        for (long s : classifier.unresolvedSeeds()) {
            seeds.add(s);
        }
        Set<Long> seen = new HashSet<>(seeds);
        ArrayDeque<Long> queue = new ArrayDeque<>(seeds);
        while (!queue.isEmpty() && !out.unresolvedFull()) {
            long cell = queue.poll();
            long block = space.position(cell);
            if (graph.zoneOf(cell) != null || !out.inside(block) || space.volume(cell) <= 0) {
                continue;
            }
            out.unresolved(new DebugView.UnresolvedEntry(block, subIndex(cell, block)));
            space.forEachOpenNeighbour(cell, (neighbour, direct) -> {
                if (seen.add(neighbour)) {
                    queue.add(neighbour);
                }
            });
        }
        return new DebugView(
                tick,
                out.cells,
                out.faces,
                out.unresolved,
                out.truncated || (out.unresolvedFull() && !queue.isEmpty()),
                hotspots.debug(regions));
    }

    /** A cell's index among the cells of its block, in {@link CellSpace#forEachCellAt} order. */
    private int subIndex(long cell, long block) {
        int[] index = {-1};
        int[] n = {0};
        space.forEachCellAt(block, c -> {
            if (c == cell) {
                index[0] = n[0];
            }
            n[0]++;
        });
        return Math.max(index[0], 0);
    }

    /** The face of block {@code from} that touches the adjacent block {@code to}, or null. */
    private static Face faceBetween(long from, long to) {
        int dx = SectionKeys.blockX(to) - SectionKeys.blockX(from);
        int dy = SectionKeys.blockY(to) - SectionKeys.blockY(from);
        int dz = SectionKeys.blockZ(to) - SectionKeys.blockZ(from);
        for (Face f : Face.values()) {
            if (f.dx() == dx && f.dy() == dy && f.dz() == dz) {
                return f;
            }
        }
        return null;
    }

    /** Collects a {@link DebugView}'s entries up to their caps. */
    private static final class DebugCollector {
        final List<DebugRegion> regions;
        final List<DebugView.CellEntry> cells = new ArrayList<>();
        final List<DebugView.FaceEntry> faces = new ArrayList<>();
        final List<DebugView.UnresolvedEntry> unresolved = new ArrayList<>();
        boolean truncated;

        DebugCollector(List<DebugRegion> regions) {
            this.regions = regions;
        }

        boolean inside(long block) {
            for (DebugRegion r : regions) {
                if (r.contains(block)) {
                    return true;
                }
            }
            return false;
        }

        void cell(DebugView.CellEntry e) {
            if (cells.size() < DEBUG_MAX_CELLS) {
                cells.add(e);
            } else {
                truncated = true;
            }
        }

        void face(DebugView.FaceEntry e) {
            if (faces.size() < DEBUG_MAX_FACES) {
                faces.add(e);
            } else {
                truncated = true;
            }
        }

        void unresolved(DebugView.UnresolvedEntry e) {
            unresolved.add(e);
        }

        boolean unresolvedFull() {
            return unresolved.size() >= DEBUG_MAX_UNRESOLVED;
        }
    }
}
