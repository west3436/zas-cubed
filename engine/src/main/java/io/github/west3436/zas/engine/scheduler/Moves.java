package io.github.west3436.zas.engine.scheduler;

import io.github.west3436.zas.engine.Face;
import io.github.west3436.zas.engine.FaceMask;
import io.github.west3436.zas.engine.Geometry;
import io.github.west3436.zas.engine.GeometryPalette;
import io.github.west3436.zas.engine.SectionKeys;
import io.github.west3436.zas.engine.gas.GasConfig;
import io.github.west3436.zas.engine.gas.GasMixture;
import io.github.west3436.zas.engine.gas.GasRegistry;
import io.github.west3436.zas.engine.zone.Zone;
import io.github.west3436.zas.engine.zone.ZoneGraph;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.LongConsumer;
import java.util.function.LongToIntFunction;
import java.util.function.Supplier;

/**
 * The moves under way in a dimension (API-065, GEO-046): zones carried along with their blocks, in the
 * steps {@link Relocation} describes. Part of {@link DimensionEngine}, which calls it on its thread in
 * three places of a tick: begins and cancels go before any block change is looked at, arrivals after
 * the changes, and completed moves after the undo point, so that a rejected component puts their zones
 * back (CORE-070).
 */
final class Moves {
    private final GasRegistry registry;
    private final GasConfig config;
    private final SectionMirror mirror;
    private final CellSpace space;
    private final ZoneGraph graph;
    private final GeometryPalette palette;
    private final MembershipTracker membership;

    /** Open tickets: ticket to the zones it suspends, ascending. */
    private final TreeMap<Long, long[]> relocating = new TreeMap<>();
    /** Arrivals waiting for the sections their cells are in, in sequence order. */
    private final List<Relocation.Arrive> waitingArrivals = new ArrayList<>();
    /** Sections waiting arrivals need, asked for at the end of the tick. */
    private final TreeSet<Long> arrivalSections = new TreeSet<>();
    /** The cells zones left by a move last tick, ascending: refreshed and classified this tick. */
    private long[] vacated = new long[0];
    /** What this tick's move operations did. */
    private final List<Relocation.Outcome> tickRelocations = new ArrayList<>();
    /** The moves this tick completed or tried to. */
    private final List<Relocation.Complete> completes = new ArrayList<>();
    /** Where the outcome of each of {@link #completes} is in {@link #tickRelocations}. */
    private int[] completeOutcome = new int[0];
    /** The last tick's completed moves by the component they were in, which a rejection puts back. */
    private Map<Integer, List<Relocation.Complete>> lastCompletes = Map.of();
    /** The zones of the last tick's completed moves, by ticket. */
    private Map<Long, long[]> lastDeparted = Map.of();
    /** Completed moves a rejection put back, run again this tick. */
    private final List<Relocation.Complete> requeuedCompletes = new ArrayList<>();

    Moves(
            GasRegistry registry,
            GasConfig config,
            SectionMirror mirror,
            CellSpace space,
            ZoneGraph graph,
            GeometryPalette palette,
            MembershipTracker membership) {
        this.registry = registry;
        this.config = config;
        this.mirror = mirror;
        this.space = space;
        this.graph = graph;
        this.palette = palette;
        this.membership = membership;
    }

    /** The open tickets and the zones each suspends, ascending. */
    Map<Long, long[]> relocating() {
        Map<Long, long[]> out = new TreeMap<>();
        for (Map.Entry<Long, long[]> e : relocating.entrySet()) {
            out.put(e.getKey(), e.getValue().clone());
        }
        return out;
    }

    /** How many arrivals wait for their sections. */
    int waitingArrivals() {
        return waitingArrivals.size();
    }

    /** Starts a tick: what its move operations do is listed afresh. */
    void beginTick() {
        tickRelocations.clear();
    }

    /** What this tick's move operations did so far. Not a copy. */
    List<Relocation.Outcome> outcomes() {
        return tickRelocations;
    }

    /** The sections waiting arrivals need, which are then no longer listed. */
    TreeSet<Long> takeArrivalSections() {
        TreeSet<Long> out = new TreeSet<>(arrivalSections);
        arrivalSections.clear();
        return out;
    }

    /** Adds the zones the open tickets suspend. */
    void addSuspended(Set<Long> out) {
        for (long[] ids : relocating.values()) {
            for (long id : ids) {
                out.add(id);
            }
        }
    }

    /** Adds the state that carries over between ticks to a hash (CORE-044). */
    void hash(LongConsumer h) {
        for (Map.Entry<Long, long[]> e : relocating.entrySet()) {
            h.accept(e.getKey());
            for (long id : e.getValue()) {
                h.accept(id);
            }
        }
        for (Relocation.Arrive a : waitingArrivals) {
            h.accept(a.seq());
        }
        for (long c : vacated) {
            h.accept(c);
        }
    }

    /**
     * Runs a batch's begins and cancels, in sequence order, before any block change is looked at.
     *
     * @param dimensionPaused whether the whole dimension is paused, so that nothing may begin
     * @param still the zones that are paused for any reason or were rebuilt and haven't resumed
     */
    void beginsAndCancels(List<Relocation.Op> ops, boolean dimensionPaused, Supplier<Set<Long>> still) {
        for (Relocation.Op op : ops) {
            if (op instanceof Relocation.Begin b) {
                tickRelocations.add(begin(b, dimensionPaused, still));
            } else if (op instanceof Relocation.Cancel c) {
                tickRelocations.add(cancel(c));
            }
        }
    }

    /**
     * Suspends the zones wholly inside a box (GEO-046): they pause without news, so they keep their
     * gas and the block changes touching them are held (GEO-037). Zones with cells on both sides
     * stay where they are and are listed, as are those the named blocks don't take along ({@link
     * #goesWith}). Fails whole; a zone that stays never makes it fail.
     */
    private Relocation.Outcome begin(Relocation.Begin op, boolean dimensionPaused, Supplier<Set<Long>> still) {
        if (dimensionPaused) {
            return Relocation.Outcome.of(op.seq(), Relocation.Status.PAUSED);
        }
        if (relocating.containsKey(op.ticket())) {
            return Relocation.Outcome.of(op.seq(), Relocation.Status.BUSY);
        }
        Relocation.Box box = op.box();
        Set<Long> taken = new HashSet<>();
        for (long[] ids : relocating.values()) {
            for (long id : ids) {
                taken.add(id);
            }
        }
        Set<Long> paused = still.get();
        List<Long> inside = new ArrayList<>();
        List<Long> straddling = new ArrayList<>();
        long cells = 0;
        boolean busy = false;
        boolean held = false;
        for (Zone z : graph.zones()) {
            boolean near = false;
            for (long c : membership.chunks(z.id())) {
                if (box.touchesChunk(c)) {
                    near = true;
                    break;
                }
            }
            if (!near) {
                continue;
            }
            int in = 0;
            int out = 0;
            for (long cell : z.cells()) {
                if (box.contains(space.position(cell))) {
                    in++;
                } else {
                    out++;
                }
            }
            if (in == 0) {
                continue;
            }
            if (out > 0 || (op.moving() != null && !goesWith(z, box, op.moving()))) {
                straddling.add(z.id());
                continue;
            }
            inside.add(z.id());
            cells += z.cellCount();
            if (taken.contains(z.id())) {
                busy = true;
            } else if (z.isPaused() || paused.contains(z.id())) {
                held = true;
            }
        }
        if (busy) {
            return Relocation.Outcome.of(op.seq(), Relocation.Status.BUSY);
        }
        if (held) {
            return Relocation.Outcome.of(op.seq(), Relocation.Status.PAUSED);
        }
        if (cells > op.maxCells()) {
            return Relocation.Outcome.of(op.seq(), Relocation.Status.TOO_LARGE);
        }
        long[] ids = LongArrays.toArray(inside);
        for (long id : ids) {
            graph.setReportedPaused(graph.zone(id), true);
        }
        relocating.put(op.ticket(), ids);
        return new Relocation.Outcome(
                op.seq(), Relocation.Status.BEGUN, ids, LongArrays.toArray(straddling), List.of(), 0, -1);
    }

    /**
     * Whether a zone inside the box belongs to the blocks that move, and so goes with them: one of them
     * is in it or against it, and together they close it in, so that nothing leads from it out of the
     * box but through them. A mover names a hull's blocks, seldom the air inside, so the zone's cells
     * alone can't tell. Blocks that stay don't count, not even as walls: a room they alone close in
     * is another's.
     */
    private boolean goesWith(Zone z, Relocation.Box box, Relocation.Blocks moving) {
        Set<Long> seen = new HashSet<>();
        ArrayDeque<Long> open = new ArrayDeque<>();
        boolean against = false;
        for (long cell : z.cells()) {
            long block = space.position(cell);
            if (moving.contains(block)) {
                against = true;
            } else if (seen.add(block)) {
                open.push(block);
                for (Face f : Face.values()) {
                    against |= moving.contains(beside(block, f));
                }
            }
        }
        if (!against) {
            return false;
        }
        while (!open.isEmpty()) {
            long block = open.pop();
            for (Face f : Face.values()) {
                long next = beside(block, f);
                if (moving.contains(next)) {
                    continue;
                }
                if (!box.contains(next)) {
                    return false;
                }
                if (seen.add(next)) {
                    open.push(next);
                }
            }
        }
        return true;
    }

    /** The block position next to one, across a face. */
    private static long beside(long block, Face f) {
        return SectionKeys.block(
                SectionKeys.blockX(block) + f.dx(),
                SectionKeys.blockY(block) + f.dy(),
                SectionKeys.blockZ(block) + f.dz());
    }

    /** Lets a ticket's zones resume where they are, as quietly as they paused. */
    private Relocation.Outcome cancel(Relocation.Cancel op) {
        long[] ids = relocating.remove(op.ticket());
        if (ids == null) {
            return Relocation.Outcome.of(op.seq(), Relocation.Status.ENDED);
        }
        quietlyResume(ids);
        return new Relocation.Outcome(op.seq(), Relocation.Status.CANCELLED, ids, new long[0], List.of(), 0, -1);
    }

    /**
     * Marks a ticket's live zones as having last reported running: they resume without news, or, if
     * they are still paused for another reason, report that.
     */
    private void quietlyResume(long[] ids) {
        for (long id : ids) {
            Zone z = graph.zone(id);
            if (z != null) {
                graph.setReportedPaused(z, false);
            }
        }
    }

    /**
     * Runs a batch's completed moves, after those a rejection put back.
     *
     * @return the zones each move that departed took out of the graph
     */
    List<long[]> complete(List<Relocation.Op> ops) {
        completes.clear();
        completes.addAll(requeuedCompletes);
        requeuedCompletes.clear();
        for (Relocation.Op op : ops) {
            if (op instanceof Relocation.Complete c) {
                completes.add(c);
            }
        }
        List<long[]> together = new ArrayList<>();
        Map<Long, long[]> departed = new HashMap<>();
        completeOutcome = new int[completes.size()];
        for (int k = 0; k < completes.size(); k++) {
            Relocation.Complete c = completes.get(k);
            Relocation.Outcome o = complete(c);
            completeOutcome[k] = tickRelocations.size();
            tickRelocations.add(o);
            if (o.status() == Relocation.Status.DEPARTED && o.zones().length > 0) {
                together.add(o.zones());
                departed.put(c.ticket(), o.zones());
            }
        }
        lastDeparted = departed;
        return together;
    }

    /** Whether the last completed moves took any zone out of the graph. */
    boolean anyDeparted() {
        return !lastDeparted.isEmpty();
    }

    /**
     * Takes a ticket's zones out of the graph as departures whose cells are where the move puts
     * them (GEO-046). After the undo point: a rejected component puts them back and the move runs
     * again next tick. If a zone has left memory or has a chunk unloaded, nothing leaves and the
     * ticket stays open.
     */
    private Relocation.Outcome complete(Relocation.Complete op) {
        long[] ids = relocating.get(op.ticket());
        if (ids == null) {
            return Relocation.Outcome.of(op.seq(), Relocation.Status.ENDED);
        }
        for (long id : ids) {
            Zone z = graph.zone(id);
            boolean unloaded = z == null;
            if (z != null) {
                for (long c : membership.chunks(id)) {
                    unloaded |= mirror.isChunkUnloaded(c);
                }
            }
            if (unloaded) {
                return new Relocation.Outcome(op.seq(), Relocation.Status.UNLOADED, ids, new long[0], List.of(), 0, -1);
            }
        }
        relocating.remove(op.ticket());
        Relocation.Transform t = op.transform();
        List<Relocation.Departure> out = new ArrayList<>(ids.length);
        long[] left = vacated;
        for (long id : ids) {
            Zone z = graph.zone(id);
            long[] cells = z.cells();
            Arrays.sort(cells);
            long[] blocks = new long[cells.length];
            int[] hints = new int[cells.length];
            for (int i = 0; i < cells.length; i++) {
                long block = space.position(cells[i]);
                blocks[i] = t.block(block);
                hints[i] = t.hint(hintOf(cells[i], block));
            }
            double[] moles = new double[registry.size()];
            for (int g = 0; g < moles.length; g++) {
                moles[g] = z.mixture().moles(g);
            }
            out.add(new Relocation.Departure(
                    id, blocks, hints, moles, z.mixture().temperature(), z.pins(), z.ambientEdge() != null));
            graph.relocateOut(z);
            left = LongArrays.concat(left, cells);
        }
        vacated = Membership.sortedDistinct(left);
        return new Relocation.Outcome(op.seq(), Relocation.Status.DEPARTED, ids, new long[0], out, 0, -1);
    }

    /**
     * Notes the exchange component each move that departed belongs to, for a rejection.
     *
     * @param componentOf the component of a zone, or -1 if it is in none
     */
    void inComponents(LongToIntFunction componentOf) {
        Map<Integer, List<Relocation.Complete>> completesByComponent = new HashMap<>();
        for (int k = 0; k < completes.size(); k++) {
            Relocation.Outcome o = tickRelocations.get(completeOutcome[k]);
            if (o.status() != Relocation.Status.DEPARTED || o.zones().length == 0) {
                continue;
            }
            int component = componentOf.applyAsInt(o.zones()[0]);
            if (component >= 0) {
                tickRelocations.set(completeOutcome[k], o.inComponent(component));
                completesByComponent
                        .computeIfAbsent(component, x -> new ArrayList<>())
                        .add(completes.get(k));
            }
        }
        lastCompletes = completesByComponent;
    }

    /**
     * Has the moves that completed in a component of the last tick run again, now that it is rejected and
     * its zones are back: suspended as they were (API-065).
     */
    void restore(int component) {
        for (Relocation.Complete op : lastCompletes.getOrDefault(component, List.of())) {
            long[] ids = lastDeparted.get(op.ticket());
            relocating.put(op.ticket(), ids);
            for (long id : ids) {
                graph.setReportedPaused(graph.zone(id), true);
            }
            requeuedCompletes.add(op);
        }
    }

    /**
     * A cell's {@linkplain Relocation hint}: -1 where its block has one cell; otherwise a bit of a
     * face that only it reaches, or failing that any bit it reaches.
     */
    private int hintOf(long cell, long block) {
        int id = mirror.geometryAt(block);
        if (id < 0) {
            return -1;
        }
        Geometry g = palette.geometry(id);
        int sub = space.naming().subIndex(cell);
        if (g.cellCount() <= 1 || sub < 0 || sub >= g.cellCount()) {
            return -1;
        }
        int fallback = -1;
        for (Face f : Face.values()) {
            FaceMask mine = g.cell(sub).footprint(f);
            if (mine.isEmpty()) {
                continue;
            }
            FaceMask others = FaceMask.EMPTY;
            for (int k = 0; k < g.cellCount(); k++) {
                if (k != sub) {
                    others = others.or(g.cell(k).footprint(f));
                }
            }
            FaceMask only = mine.and(others.not());
            if (!only.isEmpty()) {
                int bit = firstBit(only);
                return Relocation.hint(f, bit & 15, bit >> 4);
            }
            if (fallback < 0) {
                int bit = firstBit(mine);
                fallback = Relocation.hint(f, bit & 15, bit >> 4);
            }
        }
        return fallback;
    }

    private static int firstBit(FaceMask mask) {
        for (int w = 0; w < 4; w++) {
            long word = mask.word(w);
            if (word != 0) {
                return w * 64 + Long.numberOfTrailingZeros(word);
            }
        }
        return -1;
    }

    /**
     * The cell an arriving cell takes at a block: the sub-cell that reaches its hint's bit, or the
     * block's largest cell for a hint of -1 or none that reaches it; {@link CellSpace#NO_CELL} if the
     * block has no cell.
     */
    private long arrivalCell(long block, int hint) {
        if (hint < 0) {
            return space.cellAt(block);
        }
        int id = mirror.geometryAt(block);
        if (id < 0) {
            return CellSpace.NO_CELL;
        }
        Geometry g = palette.geometry(id);
        if (g.cellCount() > 1) {
            Face f = Relocation.hintFace(hint);
            int u = Relocation.hintU(hint);
            int v = Relocation.hintV(hint);
            for (int k = 0; k < g.cellCount(); k++) {
                if (g.cell(k).footprint(f).get(u, v) && g.cell(k).volume() > 0) {
                    return space.naming().cell(block, k);
                }
            }
        }
        return space.cellAt(block);
    }

    /** Refreshes and classifies the cells zones left by a move, with their neighbours. */
    void refreshVacated(CellSet toRefresh) {
        if (vacated.length == 0) {
            return;
        }
        for (long cell : vacated) {
            long block = space.position(cell);
            space.forEachCellAt(block, toRefresh::add);
            for (Face f : Face.values()) {
                space.forEachCellAt(beside(block, f), toRefresh::add);
            }
        }
        vacated = new long[0];
    }

    /**
     * Rebuilds the zones arriving in this batch and those that waited (GEO-046), once the sections
     * their cells are in are mirrored. Each is then classified before it resumes, as a zone rebuilt
     * from saved shares is (DATA-002).
     *
     * @param rebuilt told the id of each zone that arrived, to classify
     */
    void arrivals(List<Relocation.Op> ops, LongConsumer rebuilt) {
        if (waitingArrivals.isEmpty()) {
            boolean any = false;
            for (Relocation.Op op : ops) {
                any |= op instanceof Relocation.Arrive;
            }
            if (!any) {
                return;
            }
        }
        List<Relocation.Arrive> todo = new ArrayList<>(waitingArrivals);
        waitingArrivals.clear();
        for (Relocation.Op op : ops) {
            if (op instanceof Relocation.Arrive a) {
                todo.add(a);
            }
        }
        for (Relocation.Arrive a : todo) {
            if (ready(a)) {
                tickRelocations.add(arrive(a, rebuilt));
            } else {
                waitingArrivals.add(a);
            }
        }
    }

    /**
     * Whether every section an arrival's cells are in is mirrored; the missing ones in loaded chunks
     * are asked for. Positions outside the world's height have no cells and need nothing.
     */
    private boolean ready(Relocation.Arrive a) {
        boolean ready = true;
        long last = Long.MIN_VALUE;
        for (int i = 0; i < a.cellCount(); i++) {
            long section = SectionKeys.sectionOfBlockKey(a.block(i));
            if (section == last) {
                continue;
            }
            last = section;
            int y = SectionKeys.y(section);
            if (y < mirror.minSectionY() || y > mirror.maxSectionY() || mirror.section(section) != null) {
                continue;
            }
            ready = false;
            if (!mirror.isChunkUnloaded(SectionKeys.chunkOf(section))) {
                arrivalSections.add(section);
            }
        }
        return ready;
    }

    private Relocation.Outcome arrive(Relocation.Arrive a, LongConsumer rebuilt) {
        long[] cells = new long[a.cellCount()];
        int n = 0;
        for (int i = 0; i < a.cellCount(); i++) {
            long c = arrivalCell(a.block(i), a.hint(i));
            if (c != CellSpace.NO_CELL) {
                cells[n++] = c;
            }
        }
        double[] moles = a.moles();
        GasMixture gas = new GasMixture(registry, config, 1, a.temperature());
        for (int g = 0; g < Math.min(moles.length, registry.size()); g++) {
            if (moles[g] > 0) {
                gas.setMoles(g, moles[g]);
            }
        }
        Zone z = n == 0
                ? null
                : graph.arrive(a.keepId(), a.fromId(), Arrays.copyOf(cells, n), gas, a.pins(), a.breached());
        if (z == null) {
            return Relocation.Outcome.of(a.seq(), Relocation.Status.ADDED);
        }
        // Classified before it resumes, as a zone back from its chunks is.
        rebuilt.accept(z.id());
        return new Relocation.Outcome(
                a.seq(), Relocation.Status.ARRIVED, new long[] {z.id()}, new long[0], List.of(), z.id(), -1);
    }
}
