package io.github.west3436.zas.engine.scheduler;

import io.github.west3436.zas.engine.Ambient;
import io.github.west3436.zas.engine.EngineLog;
import io.github.west3436.zas.engine.Face;
import io.github.west3436.zas.engine.Geometry;
import io.github.west3436.zas.engine.GeometryPalette;
import io.github.west3436.zas.engine.SectionKeys;
import io.github.west3436.zas.engine.SectionSnapshot;
import io.github.west3436.zas.engine.classify.EnclosureFill;
import io.github.west3436.zas.engine.classify.WorldLimits;
import io.github.west3436.zas.engine.conservation.ConservationLedger;
import io.github.west3436.zas.engine.conservation.ConservationReport;
import io.github.west3436.zas.engine.conservation.LedgerCategory;
import io.github.west3436.zas.engine.flow.FlowEdge;
import io.github.west3436.zas.engine.gas.GasConfig;
import io.github.west3436.zas.engine.gas.GasMixture;
import io.github.west3436.zas.engine.gas.GasRegistry;
import io.github.west3436.zas.engine.reaction.ReactionResult;
import io.github.west3436.zas.engine.reaction.ReactionSet;
import io.github.west3436.zas.engine.zone.Edge;
import io.github.west3436.zas.engine.zone.MembershipListener;
import io.github.west3436.zas.engine.zone.Zone;
import io.github.west3436.zas.engine.zone.ZoneEvent;
import io.github.west3436.zas.engine.zone.ZoneGraph;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * One dimension's simulation (CORE-042): its zone graph, section mirror, classifier and the
 * operations waiting for classification, advanced one atmos tick per {@link Batch} by {@link
 * #tick}. Plain Java with no Minecraft (CORE-043).
 *
 * <p><b>Threads.</b> The engine is owned by whichever thread calls {@link #tick}: the atmos worker
 * in game (CORE-045), or the caller in single-threaded mode (CORE-071). Ticks of one engine must
 * not overlap. It never sees the live world, only batches (CORE-049); what it returns is
 * immutable.
 *
 * <p><b>One tick</b> (CORE-040, architecture §3.2):
 *
 * <ol start="0">
 *   <li>Restore the components the server thread rejected from the previous result, and re-queue
 *       their operations (CORE-070, CORE-074).
 *   <li>Geometry: note chunk loads and unloads, take zones whose chunks have all unloaded out of
 *       memory, store the batch's section snapshots in the mirror and refresh the cells of every
 *       changed position and its neighbours (GEO-012), holding changes that touch paused zones
 *       (GEO-037); then build or extend zones from the saved shares of chunks that loaded
 *       (DATA-002).
 *   <li>Boundaries: the classifier resolves breaches ({@link Classifier#afterGeometry}); then every
 *       zone is paused or resumed (GEO-030).
 *   <li>Gas operations ({@link GasOperations}), in sequence order: each finds the cell it targets. A
 *       zone-triggering operation at an unzoned cell has it classified; if enclosed, the zone is
 *       created here (CORE-051, CORE-055). Then the <i>undo point</i> ({@link UndoPoint}) is taken,
 *       and every operation that isn't waiting for classification is applied to its zone, the open
 *       air (CORE-053, CORE-057) or an unresolved region.
 *   <li>Exchange (CORE-031 to CORE-038, CORE-023, CORE-076).
 *   <li>Heat: conduction through zone boundaries, heat sources and radiation to a vacuum
 *       ({@link Conduction}, HEAT-001 to HEAT-015).
 *   <li>Hotspots: fires that burn their zone's gas, spread, go out and start ({@link Hotspots},
 *       FIRE-010 to FIRE-019), with this tick's ignition operations; and flammable blocks catching
 *       fire from gas fires and hot gas ({@link BlockIgniter}, FIRE-033, FIRE-034).
 *   <li>Zone updates: each zone's reactions that don't need ignition ({@link ReactionSet#react},
 *       FIRE-001).
 *   <li>Garbage collection: sealed zones that have matched the ambient for the configured time
 *       dissolve into it ({@link ZoneGraph#collectSealed}, CORE-052).
 * </ol>
 *
 * <p>Then the invariant checker runs if enabled (CORE-073), and the engine builds the {@link
 * Result}: the zone table, the exchange components with the chunks they span, operation outcomes,
 * open-air events (CORE-058) and the fragile blocks the tick's pressures break ({@link
 * FragileBlocks}, FLOW-007).
 *
 * <p><b>Paused zones</b> (GEO-030 to GEO-038, architecture §4.6). A zone pauses while any chunk
 * it spans is unloaded, while it waits for chunks its saved shares list, or while it opens onto a
 * region that can't be classified because it reaches an unloaded chunk ({@link
 * Classifier#heldZones}, GEO-026). A paused zone keeps its mixture and its cells: it doesn't
 * exchange, gas operations on it are voided or supplied at its last-known state (GEO-036,
 * GEO-038), and block changes touching it are held, in order, until it resumes (GEO-037). The
 * engine never asks for a chunk to be loaded (GEO-034). Once every chunk a paused zone spans has
 * unloaded, and no zone with a loaded chunk shares an edge with it, it is taken out of memory: its
 * state is in the chunks' saved shares, from which it is rebuilt when they load again (DATA-002,
 * DATA-008).
 *
 * <p><b>Moves</b> (API-065, GEO-046): zones carried along with their blocks are paused, taken out and
 * put back by {@link Moves}.
 *
 * <p><b>A paused dimension</b> (OPS-005). While a batch's {@link EngineSettings#dimensionPaused} is
 * set, every zone pauses, whatever else is true of it, so all the rules above apply to each. Nothing
 * is classified: an operation that would form a zone at an unzoned cell is treated as at an
 * unresolved region, and what the boundaries phase would have looked at waits until a batch resumes
 * the dimension. Chunks still load and unload, and zones are still rebuilt from their shares and
 * stored in them.
 *
 * <p><b>Determinism</b> (CORE-044, CORE-072, architecture §3.5): operations run in sequence order,
 * sections in key order, cells in ascending id order, zones and edges in id order; hash
 * collections are used for lookups only; nothing reads a clock or a shared random source.
 */
public final class DimensionEngine {
    private final GasRegistry registry;
    private final GasConfig config;
    private final EngineLog log;
    private final SectionMirror mirror;
    private final Classifier classifier;
    private final CellSpace space;
    private final ZoneGraph graph;
    private final GeometryPalette palette;
    private boolean paletteFullLogged;

    private Ambient ambient;
    private Phase.Listener phases = Phase.Listener.NONE;
    private long lastTick = Long.MIN_VALUE;

    // Paused zones and storage (architecture §4.5, §4.6).
    /** Zone id: the chunks its saved shares list that haven't loaded yet, ascending. */
    private final TreeMap<Long, long[]> missingChunks = new TreeMap<>();
    /** Zones rebuilt from saved shares whose surface is classified when they resume: id to held blocks. */
    private final TreeMap<Long, long[]> rebuilt = new TreeMap<>();
    /** Whether a zone whose chunks have all unloaded stays in memory for an edge, to be evicted later. */
    private boolean evictLater;
    /** The latest capture of each section with changes held for paused zones (GEO-037). */
    private final TreeMap<Long, SectionSnapshot> heldTruth = new TreeMap<>(SectionKeys::compare);
    /** The world's limits as of the last batch (GEO-031). */
    private WorldLimits limits = WorldLimits.OPEN;
    /** Zones that were paused when the limits changed, and take in the change when they resume. */
    private final TreeSet<Long> behindLimits = new TreeSet<>();
    /** Zones the classifier holds at unresolved breaches (GEO-026), from the last boundaries phase. */
    private long[] heldZoneIds = new long[0];
    /** Whether this tick's batch pauses the whole dimension (OPS-005). */
    private boolean dimensionPaused;
    /** Cells to classify once the dimension resumes, ascending: found while it was paused. */
    private long[] classifyOnResume = new long[0];

    /**
     * Which zone each cell is in, by section palette (architecture §4.4): kept up to date by the
     * graph change by change, and published as immutable tables for the undo point and the snapshot.
     */
    private final MembershipTracker membership;

    /** The heat phase, with each zone's cached heat paths (architecture §4.8). */
    private final Conduction conduction;

    /** The hotspot phase (FIRE-010 to FIRE-019). */
    private final Hotspots hotspots;

    /** Which fragile blocks each tick's pressures break (FLOW-007). */
    private final FragileBlocks fragile;

    /** The gas operations phase, with the operations that wait for classification. */
    private final GasOperations operations;

    /** The moves under way (API-065, GEO-046). */
    private final Moves moves;

    private final DebugExport debug;

    private AtmosSnapshot lastSnapshot;

    /** The last tick's undo point, kept until the next tick in case its components are rejected. */
    private UndoPoint lastUndo = UndoPoint.NONE;

    private Map<Long, GasOp> lastZoneOps = Map.of();

    /** The cells operations found unresolved in the last tick, for the debug overlay (CLIENT-005). */
    private final List<Long> lastUnresolved = new ArrayList<>();

    // The held-breach table of the published snapshot (GEO-026), kept until what it is built from
    // changes.
    private long[] heldFor = new long[0];
    private Membership heldMembership;
    private boolean geometryChanged;
    private CellTable heldCells = CellTable.EMPTY;

    /**
     * @param registry the gases; fixed for the engine's lifetime
     * @param config mixture settings
     * @param classifierFactory builds the classifier over this engine's mirror
     * @param palette the geometry palette section snapshots refer to; the engine works on its own
     *     extensible copy, which takes in the geometries of single positions (GEO-043, API-023)
     * @param minSectionY the dimension's lowest section y
     * @param maxSectionY its highest section y
     * @param ambient the dimension's ambient until a batch brings another
     * @param settings exchange settings until a batch brings others
     */
    public DimensionEngine(
            GasRegistry registry,
            GasConfig config,
            Classifier.Factory classifierFactory,
            GeometryPalette palette,
            int minSectionY,
            int maxSectionY,
            Ambient ambient,
            EngineSettings settings) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.config = Objects.requireNonNull(config, "config");
        this.log = config.log();
        this.palette = Objects.requireNonNull(palette, "palette").extensible();
        palette = this.palette;
        this.mirror = new SectionMirror(minSectionY, maxSectionY);
        this.classifier = Objects.requireNonNull(classifierFactory.create(mirror, palette), "classifier");
        this.space = Objects.requireNonNull(classifier.space(), "cell space");
        this.ambient = Objects.requireNonNull(ambient, "ambient");
        this.graph = new ZoneGraph(
                registry,
                config,
                space,
                ambientMixture(ambient),
                settings.exchange(),
                ConservationLedger.of(registry, config));
        this.membership = new MembershipTracker(space.naming(), graph::cellVolume);
        this.conduction = new Conduction(graph, mirror, palette, space.naming(), membership);
        this.hotspots = new Hotspots(graph, space, mirror, palette);
        this.fragile = new FragileBlocks(graph, space, mirror, palette);
        this.operations = new GasOperations(registry, config, mirror, classifier, space, graph);
        this.moves = new Moves(registry, config, mirror, space, graph, palette, membership);
        this.debug = new DebugExport(graph, space, classifier, hotspots);
        graph.setMembershipListener(
                MembershipListener.both(MembershipListener.both(membership, conduction), hotspots.igniter()));
        this.lastSnapshot = AtmosSnapshot.empty(registry);
    }

    /**
     * Seeds the random draws of hotspot spread (FIRE-016) and of blocks catching fire (FIRE-033,
     * FIRE-034) for this dimension, so two dimensions don't draw alike (§3.5). Owner thread, before
     * the first tick.
     */
    public void setSeed(long seed) {
        hotspots.setSeed(seed);
    }

    /** How many hotspots burn, pending ones included. Same thread rule as {@link #graph()}. */
    public int hotspotCount() {
        return hotspots.count();
    }

    /** How many zones have their flammable faces cached (FIRE-033). Same thread rule as {@link #graph()}. */
    int cachedFlammableZones() {
        return hotspots.igniter().cachedZones();
    }

    /** How many fragile blocks have been judged (FLOW-007). Same thread rule as {@link #graph()}. */
    public long fragileBlocksJudged() {
        return fragile.judged();
    }

    // ---- Queries (owner thread) -----------------------------------------------

    /** The zone graph. Read it only on the thread that ticks this engine, between ticks. */
    public ZoneGraph graph() {
        return graph;
    }

    /** The heat phase, for tests of what it keeps between ticks (ENV-017). */
    Conduction conduction() {
        return conduction;
    }

    /** The section mirror. Same thread rule as {@link #graph()}. */
    public SectionMirror mirror() {
        return mirror;
    }

    /** The geometry palette the mirrored sections' ids index. Same thread rule as {@link #graph()}. */
    public GeometryPalette palette() {
        return palette;
    }

    /**
     * A snapshot with its overrides' geometries given ids in this engine's palette (GEO-043,
     * API-023), as the mirror holds it. Same thread rule as {@link #graph()}.
     */
    public SectionSnapshot resolve(SectionSnapshot snapshot) {
        return snapshot.resolved(this::internOverride);
    }

    private int internOverride(Geometry geometry) {
        int before = palette.size();
        int id = palette.internExtra(geometry);
        if (id < 0 && !paletteFullLogged) {
            paletteFullLogged = true;
            log.warn("The geometry palette is full; a block with its own geometry uses its block state's instead");
        }
        if (palette.size() != before) {
            hotspots.geometriesAdded();
            fragile.geometriesAdded();
        }
        return id;
    }

    public Classifier classifier() {
        return classifier;
    }

    public GasRegistry registry() {
        return registry;
    }

    /**
     * Makes sure new zones get ids of at least {@code next} (CORE-026): the platform passes the
     * counter saved with the dimension before the first tick, so ids are never reused across
     * sessions. Owner thread, between ticks.
     */
    public void reserveZoneIds(long next) {
        graph.reserveZoneIds(next);
    }

    /** The atmos tick last run, or {@link Long#MIN_VALUE}. */
    public long lastTick() {
        return lastTick;
    }

    /** The operations waiting for classification, in sequence order. */
    public List<GasOp> bufferedOps() {
        return List.copyOf(operations.buffered());
    }

    /** The table built by the last tick. */
    public AtmosSnapshot lastSnapshot() {
        return lastSnapshot;
    }

    /** Observes the phases of each tick (CORE-040). */
    public void setPhaseListener(Phase.Listener listener) {
        phases = Objects.requireNonNull(listener, "listener");
    }

    /**
     * A hash of the engine's state: zones with their cells, mixtures and edges, waiting operations
     * and mirrored sections. Equal states hash equally in any JVM (CORE-044, CORE-071).
     */
    public long stateHash() {
        Hasher h = new Hasher();
        h.add(lastTick);
        for (Zone z : graph.zones()) {
            h.add(z.id());
            long[] cells = z.cells();
            Arrays.sort(cells);
            for (long c : cells) {
                h.add(c);
            }
            h.add(z.volume());
            GasMixture m = z.mixture();
            for (int i = 0; i < registry.size(); i++) {
                h.add(m.moles(i));
            }
            h.add(m.temperature());
            h.add(z.isPaused() ? 1 : 0);
            for (Edge e : z.edges()) {
                Zone other = e.other(z);
                h.add(other == null ? 0 : other.id());
                h.add(e.connections());
                h.add(e.directConnections());
                h.add(e.isSleeping() ? 1 : 0);
            }
        }
        for (GasOp op : operations.buffered()) {
            h.add(op.seq());
        }
        for (long c : classifyOnResume) {
            h.add(c);
        }
        moves.hash(h::add);
        long[] keys = mirror.keys();
        for (long k : keys) {
            h.add(k);
        }
        hotspots.hash(h::add);
        return h.value;
    }

    /** The open tickets and the zones each suspends, ascending. Same thread rule as {@link #graph()}. */
    public Map<Long, long[]> relocating() {
        return moves.relocating();
    }

    /** How many arrivals wait for their sections. Same thread rule as {@link #graph()}. */
    public int waitingArrivals() {
        return moves.waitingArrivals();
    }

    // ---- The tick ---------------------------------------------------------------

    /**
     * Runs one atmos tick.
     *
     * @throws IllegalArgumentException if the batch's tick isn't after the last one
     */
    public Result tick(Batch batch) {
        if (batch.tick() <= lastTick) {
            throw new IllegalArgumentException("atmos tick " + batch.tick() + " is not after " + lastTick);
        }
        long tick = batch.tick();

        // 0. Restore rejected components.
        phases.enter(Phase.RESTORE);
        graph.setSettings(batch.settings().exchange());
        graph.setZoneSettings(batch.settings().zones());
        classifier.fillBound(batch.settings().enclosureMaxCells());
        dimensionPaused = batch.settings().dimensionPaused();
        if (!batch.ambient().equals(ambient)) {
            ambient = batch.ambient();
            graph.setAmbient(ambientMixture(ambient));
        }
        moves.beginTick();
        List<GasOp> requeued = restore(batch.rejection());
        lastTick = tick;
        graph.beginConservationPeriod();

        // 1. Geometry.
        phases.enter(Phase.GEOMETRY);
        CellSet surfaces = new CellSet();
        List<Long> resuming = new ArrayList<>();
        long[] refreshed = geometry(batch, surfaces, resuming);

        // 2. Boundaries, then pause and resume zones.
        phases.enter(Phase.BOUNDARIES);
        TreeSet<Long> requested = moves.takeArrivalSections();
        long[] extra = surfaces.sorted();
        long[] toClassify = extra.length == 0 ? refreshed : LongArrays.union(refreshed, extra);
        geometryChanged = toClassify.length > 0;
        if (dimensionPaused) {
            // Nothing is classified while the dimension is paused (OPS-005): a breach resolving now
            // would change zones that are meant to keep still.
            classifyOnResume = LongArrays.union(classifyOnResume, toClassify);
        } else {
            if (classifyOnResume.length > 0) {
                toClassify = LongArrays.union(toClassify, classifyOnResume);
                classifyOnResume = new long[0];
            }
            classifier.afterGeometry(graph, toClassify, requested::add);
            heldZoneIds = classifier.heldZones();
        }
        // A rebuilt zone stays paused until what its surface opens onto is classified.
        Set<Long> waiting = new HashSet<>();
        for (long id : resuming) {
            if (classifier.hasPendingFor(id)) {
                waiting.add(id);
            } else {
                rebuilt.remove(id);
            }
        }
        updatePaused(waiting);
        graph.reportPaused();

        // 3. Gas operations.
        phases.enter(Phase.GAS_OPERATIONS);
        List<GasOp> ops = GasOperations.mergeBySeq(requeued, operations.buffered(), batch.ops());
        operations.buffered().clear();
        // Resets go first, so the other operations see the cells unzoned, and ahead of the undo
        // point, so a rejected component never undoes one (OPS-013).
        OpOutcome[] outcomes = new OpOutcome[ops.size()];
        for (int i = 0; i < ops.size(); i++) {
            if (ops.get(i).kind() == GasOp.Kind.RESET) {
                outcomes[i] = operations.applyReset(ops.get(i));
            }
        }
        GasOperations.Target[] targets = operations.classifyAll(ops, requested, limits, dimensionPaused);
        lastUnresolved.clear();
        for (GasOperations.Target t : targets) {
            if (t.route() == GasOperations.Route.UNRESOLVED && t.cell() != CellSpace.NO_CELL) {
                lastUnresolved.add(t.cell());
            }
        }
        // Pins and unpins are applied before the undo point, like the zones classification forms
        // for them, so a rejected component never undoes one (API-017, API-050).
        for (int i = 0; i < ops.size(); i++) {
            if (ops.get(i).kind().isPin()) {
                outcomes[i] = operations.applyPin(ops.get(i), targets[i]);
            }
        }
        // What has happened to zones so far stands, even if their component is rejected (API-030).
        graph.reportBreaches(classifier::hasPendingFor);
        List<ZoneEvent> zoneEvents = graph.drainZoneEvents();
        UndoPoint undo = UndoPoint.of(graph, membership.publish());
        long endedBefore = graph.dissolveCount();
        List<OpenAirEvent> events = new ArrayList<>();
        long[] opZone = new long[ops.size()];
        int ignitionCount = 0;
        for (int i = 0; i < ops.size(); i++) {
            GasOp.Kind kind = ops.get(i).kind();
            if (kind == GasOp.Kind.IGNITE) {
                ignitionCount++;
            } else if (!kind.isPin() && kind != GasOp.Kind.RESET) {
                outcomes[i] = operations.apply(ops.get(i), targets[i], events, opZone, i);
            }
        }
        // Moves complete after the undo point, so a rejected component puts their zones back
        // (API-065, CORE-070).
        List<long[]> together = moves.complete(batch.relocations());

        // 4. Exchange.
        phases.enter(Phase.EXCHANGE);
        graph.exchange();

        // 5. Heat (HEAT-001 to HEAT-015).
        phases.enter(Phase.HEAT);
        conduction.tick(batch.settings().heat(), batch.settings().exchange().periodSeconds(), ambient);

        // 6. Hotspots (FIRE-010 to FIRE-019), and the blocks they and hot gas light (FIRE-033, FIRE-034).
        phases.enter(Phase.HOTSPOTS);
        int[] ignitionOps = new int[ignitionCount];
        long[] ignitionBlocks = new long[ignitionCount];
        for (int i = 0, k = 0; i < ops.size(); i++) {
            if (ops.get(i).kind() == GasOp.Kind.IGNITE) {
                ignitionOps[k] = i;
                ignitionBlocks[k++] = ops.get(i).block();
            }
        }
        List<FireIntent> fireIntents = new ArrayList<>();
        List<FireEvent> fireEvents = new ArrayList<>();
        Hotspots.Ignition[] ignited = hotspots.tick(
                tick,
                batch.settings().exchange().periodSeconds(),
                batch.settings(),
                ignitionBlocks,
                fireIntents,
                fireEvents);
        for (int k = 0; k < ignitionCount; k++) {
            int i = ignitionOps[k];
            outcomes[i] = operations.ignitionOutcome(ops.get(i), ignited[k]);
            if (ignited[k].status() == OpOutcome.IgnitionStatus.IGNITED) {
                opZone[i] = ignited[k].zone().id();
            }
        }

        // 7. Zone updates: reactions (FIRE-001).
        phases.enter(Phase.ZONE_UPDATES);
        reactions(batch.settings());

        // 8. Garbage collection (CORE-052).
        phases.enter(Phase.GARBAGE_COLLECTION);
        graph.collectSealed(classifier::hasPendingFor);
        // Merges and dissolutions, which a rejection takes back. An edge one of them gave a zone is
        // reported next tick, by when it has either stood or been taken back.
        for (ZoneEvent e : graph.drainZoneEvents()) {
            zoneEvents.add(e.asUndoable());
        }

        ConservationReport report = batch.settings().checkConservation() ? graph.checkConservation(tick) : null;

        // Components, outcomes and the snapshot.
        List<Component> components = undo.findComponents(graph, ops, opZone, together, conduction.exchanged());
        moves.inComponents(undo::componentOf);
        List<OpOutcome> finished = new ArrayList<>(ops.size());
        Map<Long, GasOp> zoneOps = new HashMap<>();
        for (int i = 0; i < ops.size(); i++) {
            OpOutcome o = outcomes[i];
            if (o == null) {
                continue; // waiting for classification
            }
            if (opZone[i] != 0) {
                int component = undo.componentOf(opZone[i]);
                o = o.inComponent(component);
                if (component >= 0) {
                    zoneOps.put(o.seq(), ops.get(i));
                }
            }
            finished.add(o);
        }
        AtmosSnapshot snapshot = snapshot(tick);
        if (!moves.anyDeparted() && graph.dissolveCount() == endedBefore) {
            // A zone that left or dissolved keeps its sections mirrored for a tick: a rejection puts it
            // back, cells and openings included, and otherwise the cells a departure left are refreshed
            // next tick.
            retain();
        }
        List<PressureBreak> breaks =
                fragile.find(batch.settings().fragile(), block -> snapshot.heldAt(block, -1), section -> {
                    // Only a section retain() keeps: another would be asked for again every other tick.
                    if (membership.hasSection(section) || bordersZoned(section)) {
                        requested.add(section);
                    }
                });

        lastUndo = undo;
        lastZoneOps = zoneOps;
        lastSnapshot = snapshot;

        long[] mirrored = mirror.keys();
        Arrays.sort(mirrored);
        long[] wanted = new long[requested.size()];
        int w = 0;
        for (long k : requested) {
            wanted[w++] = k;
        }
        Result result = new Result(
                tick,
                snapshot,
                components,
                finished,
                events,
                report,
                mirrored,
                wanted,
                operations.buffered().size(),
                heldBlocks(),
                graph.nextZoneId(),
                flows(batch.settings().airflowKpa()),
                fireIntents,
                fireEvents,
                hotspots.table(),
                breaks,
                zoneEvents,
                moves.outcomes());
        phases.finished();
        return result;
    }

    // ---- Airflow (FLOW-001, FLOW-006) --------------------------------------------------

    /** The most openings exported for one edge. */
    static final int MAX_OPENINGS_PER_EDGE = 256;

    /**
     * The active edges whose pressure difference is at least {@code minKpa}, with their openings.
     * An edge's openings are searched once and kept until its connections or its zones' cells
     * change ({@link ZoneGraph#openings}), so a steady breach costs nothing per tick beyond its
     * edges (FLOW-006). Paused zones are left out.
     */
    private List<FlowEdge> flows(double minKpa) {
        if (!(minKpa < Double.POSITIVE_INFINITY)) {
            return List.of();
        }
        double ambient = graph.ambient().pressure();
        List<FlowEdge> out = new ArrayList<>();
        for (Edge e : graph.edges()) {
            Zone a = e.first();
            Zone b = e.second();
            if (e.isSleeping() || a.isPaused() || (b != null && b.isPaused())) {
                continue;
            }
            double pa = a.mixture().pressure();
            double pb = b == null ? ambient : b.mixture().pressure();
            if (Math.abs(pa - pb) < minKpa) {
                continue;
            }
            long[][] open = graph.openings(e, MAX_OPENINGS_PER_EDGE);
            out.add(new FlowEdge(
                    a.id(), b == null ? FlowEdge.AMBIENT : b.id(), pa, pb, open[0], open[1], e.molesPerSecond()));
        }
        return out;
    }

    // ---- 0. Restore ---------------------------------------------------------------

    private List<GasOp> restore(Rejection rejection) {
        if (rejection == null || rejection.isEmpty()) {
            return List.of();
        }
        if (rejection.tick() != lastTick) {
            log.warn("Ignoring a rejection of atmos tick " + rejection.tick() + "; the last tick was " + lastTick);
            return List.of();
        }
        List<GasOp> requeued = new ArrayList<>();
        for (int index : rejection.components()) {
            if (index < 0 || index >= lastUndo.components().size()) {
                log.warn("Ignoring a rejection of unknown component " + index + " of atmos tick " + lastTick);
                continue;
            }
            Component c = lastUndo.components().get(index);
            lastUndo.restore(graph, c);
            for (long seq : c.opSeqs()) {
                requeued.add(lastZoneOps.get(seq));
            }
            moves.restore(index);
            hotspots.restore(c.zoneIds());
        }
        return requeued;
    }

    // ---- 1. Geometry ----------------------------------------------------------------

    private long[] geometry(Batch batch, CellSet surfaces, List<Long> resuming) {
        for (long chunk : batch.unloadedChunks()) {
            mirror.chunkUnloaded(chunk);
            classifier.chunkUnloaded(chunk);
            mirror.keysIn(chunk).forEach(conduction::sectionLoadingChanged);
        }
        for (long section : batch.changedOutsideMirror()) {
            classifier.sectionChanged(section);
        }
        for (long chunk : batch.loadedChunks()) {
            mirror.chunkLoaded(chunk);
            mirror.keysIn(chunk).forEach(conduction::sectionLoadingChanged);
            chunkArrived(chunk);
        }
        for (long section : batch.unavailableSections()) {
            mirror.unavailable(section);
        }
        // The cells of changed positions are refreshed before their neighbours, so a filled cell's
        // gas stays in its zone (CORE-022) before any split the change causes is found (CORE-024).
        CellSet changedCells = new CellSet();
        CellSet toRefresh = new CellSet();
        if (batch.unloadedChunks().length > 0 || evictLater) {
            evictUnloaded();
        }
        dropUnloadedSections(toRefresh);
        moves.beginsAndCancels(batch.relocations(), dimensionPaused, this::stillZones);
        moves.refreshVacated(toRefresh);
        Set<Long> pausedNow = pausedZones();
        // Before any block change: one could take a zone's last cell out of a chunk that kept its gas.
        Set<ZoneShare> sharesInMemory = sharesInMemory(batch);
        applyLimits(batch.limits(), pausedNow, changedCells);
        // This batch's captures, and the latest capture of every section with held changes, unless its
        // chunk has unloaded since: that stays as it is, and a fresh capture replaces it on loading.
        TreeMap<Long, SectionSnapshot> truths = new TreeMap<>(SectionKeys::compare);
        for (java.util.Iterator<Map.Entry<Long, SectionSnapshot>> it =
                        heldTruth.entrySet().iterator();
                it.hasNext(); ) {
            Map.Entry<Long, SectionSnapshot> e = it.next();
            if (!mirror.isChunkUnloaded(SectionKeys.chunkOf(e.getKey()))) {
                truths.put(e.getKey(), e.getValue());
                it.remove();
            }
        }
        for (SectionSource source : batch.sections()) {
            SectionSnapshot s = resolve(source.decode());
            if (s.key() != source.key()) {
                log.warn("Section capture decoded to the wrong key; skipped");
                continue;
            }
            truths.put(s.key(), s);
        }
        for (SectionSnapshot truth : truths.values()) {
            SectionSnapshot s = truth;
            SectionSnapshot old = mirror.section(s.key());
            if (old == null) {
                mirror.put(s);
                conduction.sectionArrived(s.key());
                hotspots.igniter().sectionArrived();
                addBorderCells(s.key(), toRefresh);
                continue;
            }
            if (old.isUniform() && s.isUniform() && old.geometryId(0) == s.geometryId(0)) {
                mirror.put(s);
                continue;
            }
            int[] changed = changedIndices(old, s);
            long base = s.key();
            if (changed.length > 0 && !pausedNow.isEmpty()) {
                // Hold the changes that touch a paused zone (GEO-037): the mirror keeps the old
                // geometry there until the zone resumes.
                int[] applied = new int[changed.length];
                int a = 0;
                short[] ids = null;
                for (int index : changed) {
                    if (touchesPaused(blockAt(base, index), pausedNow)) {
                        if (ids == null) {
                            ids = s.geometryIds();
                        }
                        ids[index] = (short) old.geometryId(index);
                    } else {
                        applied[a++] = index;
                    }
                }
                if (ids != null) {
                    heldTruth.put(s.key(), truth);
                    s = SectionSnapshot.of(s.key(), s.lifecycleGeneration(), s.blockGeneration(), ids);
                    changed = Arrays.copyOf(applied, a);
                }
            }
            if (changed.length > 0) {
                classifier.sectionChanged(s.key());
            }
            for (int index : changed) {
                space.forEachCellAt(blockAt(base, index), changedCells::add);
            }
            mirror.put(s);
            for (int index : changed) {
                long block = blockAt(base, index);
                conduction.blockChanged(block);
                hotspots.igniter().blockChanged(block);
                space.forEachCellAt(block, changedCells::add);
                for (Face f : Face.values()) {
                    space.forEachCellAt(offset(block, f), toRefresh::add);
                }
            }
        }
        long[] first = changedCells.sorted();
        for (long cell : first) {
            graph.refresh(cell);
            toRefresh.add(cell);
        }
        long[] cells = toRefresh.sorted();
        for (long cell : cells) {
            if (Arrays.binarySearch(first, cell) < 0) {
                graph.refresh(cell);
            }
        }
        ingest(batch, sharesInMemory);
        moves.arrivals(batch.relocations(), id -> rebuilt.put(id, new long[0]));
        resumeRebuilt(surfaces, resuming);
        return cells;
    }

    /**
     * Takes in a change of the world's limits (GEO-031). The zoned cells that touch them, before or
     * after, are refreshed as if their blocks had changed: one now outside the world leaves its zone, as
     * a filled cell does, and one with a face onto a new edge gets its ambient connection. So is every
     * cell of a zone open to the ambient, since what it opens onto may be closed now. A paused zone keeps
     * still, as it does for its blocks (GEO-037), and takes in the change when it resumes.
     */
    private void applyLimits(WorldLimits now, Set<Long> paused, CellSet changedCells) {
        CellSet affected = new CellSet();
        if (!now.equals(limits)) {
            for (Zone zone : graph.zones()) {
                if (paused.contains(zone.id())) {
                    behindLimits.add(zone.id());
                } else {
                    addAffectedByLimits(zone, affected);
                }
            }
            limits = now;
            classifier.limits(now);
            for (Zone zone : graph.zones()) {
                if (!paused.contains(zone.id())) {
                    addAffectedByLimits(zone, affected);
                }
            }
        }
        for (java.util.Iterator<Long> it = behindLimits.iterator(); it.hasNext(); ) {
            long id = it.next();
            Zone zone = graph.zone(id);
            if (zone == null) {
                it.remove();
            } else if (!paused.contains(id)) {
                zone.forEachCell(affected::add);
                it.remove();
            }
        }
        for (long cell : affected.sorted()) {
            long block = space.position(cell);
            conduction.blockChanged(block);
            hotspots.igniter().blockChanged(block);
            if (space.volume(cell) > 0) {
                changedCells.add(cell);
            } else {
                // Before any cell beside it is refreshed, or that cell would find this one in the way
                // of the position beyond its new edge.
                graph.refresh(cell);
            }
        }
    }

    private void addAffectedByLimits(Zone zone, CellSet out) {
        boolean open = zone.ambientEdge() != null;
        zone.forEachCell(cell -> {
            if (open || classifier.touchesLimit(cell)) {
                out.add(cell);
            }
        });
    }

    /** The world's limits as of the last batch (GEO-031). */
    WorldLimits limits() {
        return limits;
    }

    // ---- 1. Paused zones and storage (architecture §4.5, §4.6) ----------------------------

    /** A chunk the zones rebuilt from saved shares were waiting for has loaded. */
    private void chunkArrived(long chunk) {
        for (Map.Entry<Long, long[]> e : missingChunks.entrySet()) {
            long[] waiting = e.getValue();
            int i = Arrays.binarySearch(waiting, chunk);
            if (i >= 0) {
                long[] rest = new long[waiting.length - 1];
                System.arraycopy(waiting, 0, rest, 0, i);
                System.arraycopy(waiting, i + 1, rest, i, rest.length - i);
                e.setValue(rest);
            }
        }
        missingChunks.values().removeIf(w -> w.length == 0);
    }

    /**
     * Takes out of memory every zone whose chunks have all unloaded and that shares no edge with a
     * zone that has a loaded chunk (architecture §4.5). Its state is in the chunks' saved shares. One
     * that stays for such an edge is looked at again every tick, since the zone across it may end.
     */
    private void evictUnloaded() {
        evictLater = false;
        Zone[] zs = graph.zones().toArray(Zone[]::new);
        int n = zs.length;
        long[] ids = new long[n];
        boolean[] evict = new boolean[n];
        boolean any = false;
        for (int i = 0; i < n; i++) {
            ids[i] = zs[i].id();
            long[] chunks = membership.chunks(ids[i]);
            boolean all = chunks.length > 0;
            for (long c : chunks) {
                if (!mirror.isChunkUnloaded(c)) {
                    all = false;
                    break;
                }
            }
            evict[i] = all;
            any |= all;
        }
        if (!any) {
            return;
        }
        // Keep zones linked by edges to a zone that stays, so loaded zones keep exchanging with their
        // last-known state (GEO-035).
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < n; i++) {
                if (!evict[i]) {
                    continue;
                }
                for (Edge e : zs[i].edges()) {
                    Zone other = e.other(zs[i]);
                    if (other != null && !evict[Arrays.binarySearch(ids, other.id())]) {
                        evict[i] = false;
                        evictLater = true;
                        changed = true;
                        break;
                    }
                }
            }
        }
        for (int i = 0; i < n; i++) {
            if (evict[i]) {
                graph.evict(zs[i]);
                missingChunks.remove(ids[i]);
                rebuilt.remove(ids[i]);
            }
        }
    }

    /**
     * Drops mirrored sections of unloaded chunks that hold no zoned cells, refreshing the zoned
     * cells across their faces: faces into unloaded chunks lead nowhere until they load, and fills
     * that reach them are unresolved (GEO-024, GEO-026). So do walls: the zones nearby conduct
     * nothing through them until what is behind is known again.
     */
    private void dropUnloadedSections(CellSet toRefresh) {
        if (!mirror.hasUnloadedChunks()) {
            return;
        }
        for (long key : mirror.keys()) {
            if (mirror.isChunkUnloaded(SectionKeys.chunkOf(key)) && !membership.hasSection(key)) {
                mirror.remove(key);
                heldTruth.remove(key);
                conduction.sectionDropped(key);
                addBorderCells(key, toRefresh);
            }
        }
    }

    /** Whether a position or one of its neighbours holds a cell of a paused zone. */
    private boolean touchesPaused(long block, Set<Long> paused) {
        if (holdsPaused(block, paused)) {
            return true;
        }
        for (Face f : Face.values()) {
            if (holdsPaused(offset(block, f), paused)) {
                return true;
            }
        }
        return false;
    }

    private boolean holdsPaused(long block, Set<Long> paused) {
        boolean[] found = {false};
        space.forEachCellAt(block, cell -> {
            Zone z = graph.zoneOf(cell);
            if (z != null && paused.contains(z.id())) {
                found[0] = true;
            }
        });
        return found[0];
    }

    /** The zones paused by a paused dimension, an unloaded chunk, a missing share or a held breach. */
    private Set<Long> pausedZones() {
        Set<Long> out = new HashSet<>();
        if (dimensionPaused) {
            for (Zone z : graph.zones()) {
                out.add(z.id());
            }
            return out;
        }
        if (mirror.hasUnloadedChunks()) {
            for (Zone z : graph.zones()) {
                for (long c : membership.chunks(z.id())) {
                    if (mirror.isChunkUnloaded(c)) {
                        out.add(z.id());
                        break;
                    }
                }
            }
        }
        out.addAll(missingChunks.keySet());
        for (long z : heldZoneIds) {
            out.add(z);
        }
        moves.addSuspended(out);
        return out;
    }

    /**
     * The {@linkplain #pausedZones paused zones} and those rebuilt that haven't resumed: a move can't
     * begin with one.
     */
    private Set<Long> stillZones() {
        Set<Long> out = pausedZones();
        out.addAll(rebuilt.keySet());
        return out;
    }

    /** Sets every zone's paused flag for this tick (GEO-030); {@code extra} are paused too. */
    private void updatePaused(Set<Long> extra) {
        missingChunks.keySet().removeIf(id -> graph.zone(id) == null);
        rebuilt.keySet().removeIf(id -> graph.zone(id) == null);
        Set<Long> paused = pausedZones();
        paused.addAll(extra);
        for (Zone z : graph.zones()) {
            graph.setPaused(z, paused.contains(z.id()));
        }
    }

    /**
     * The shares in a batch's records of zones in memory with cells in that chunk: the zone was paused
     * there, so it hasn't changed, and it still holds that gas (architecture §4.5).
     */
    private Set<ZoneShare> sharesInMemory(Batch batch) {
        Set<ZoneShare> out = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ChunkRecord r : batch.records()) {
            for (ZoneShare share : r.zones()) {
                Zone z = graph.zone(share.zoneId());
                if (z != null && Arrays.binarySearch(membership.chunks(z.id()), r.chunk()) >= 0) {
                    out.add(share);
                }
            }
        }
        return out;
    }

    /**
     * Builds or extends zones from the saved shares of chunks that loaded (DATA-002), leaving out the
     * {@linkplain #sharesInMemory shares the zones still hold}. A zone stays paused while chunks its
     * shares list are unloaded, and its surface is classified once it resumes.
     */
    private void ingest(Batch batch, Set<ZoneShare> inMemory) {
        if (batch.records().isEmpty()) {
            return;
        }
        long[] unloadedListed = batch.unloadedListedChunks();
        for (ChunkRecord r : batch.records()) {
            for (ZoneShare share : r.zones()) {
                if (inMemory.contains(share)) {
                    continue;
                }
                Zone loaded = graph.loadShare(share.zoneId(), share.cells(), shareMixture(share), share.pins());
                if (loaded == null) {
                    log.warn("The saved share of zone " + share.zoneId() + " in chunk " + SectionKeys.chunkX(r.chunk())
                            + ", " + SectionKeys.chunkZ(r.chunk()) + " has no cells left; its gas is dropped");
                    continue;
                }
                TreeSet<Long> waiting = new TreeSet<>();
                for (long c : missingChunks.getOrDefault(loaded.id(), new long[0])) {
                    waiting.add(c);
                }
                for (long c : share.zoneChunks()) {
                    if (c != r.chunk() && Arrays.binarySearch(unloadedListed, c) >= 0) {
                        waiting.add(c);
                    }
                }
                waiting.remove(r.chunk());
                if (waiting.isEmpty()) {
                    missingChunks.remove(loaded.id());
                } else {
                    missingChunks.put(loaded.id(), LongArrays.toArray(new ArrayList<>(waiting)));
                }
                long[] held = rebuilt.getOrDefault(loaded.id(), new long[0]);
                rebuilt.put(loaded.id(), Membership.sortedDistinct(LongArrays.concat(held, r.heldBlocks())));
            }
        }
    }

    private GasMixture shareMixture(ZoneShare share) {
        GasMixture m = new GasMixture(registry, config, 1, share.temperature());
        int n = Math.min(share.moles().length, registry.size());
        for (int i = 0; i < n; i++) {
            if (share.moles(i) > 0) {
                m.setMoles(i, share.moles(i));
            }
        }
        return m;
    }

    /**
     * For every zone rebuilt from saved shares that is no longer waiting for a chunk, adds its cells
     * and those of its held blocks to {@code surfaces}, so the boundaries phase classifies whatever
     * they open onto (GEO-023, GEO-025, GEO-026): the blocks may have changed while it was saved
     * (GEO-013, DATA-010). If that left it in parts, it splits first, and each part goes on from here
     * as a rebuilt zone. Their ids go to {@code resuming}; they stay paused, and are classified again,
     * while the classification waits for sections. In a paused dimension they wait until it resumes
     * (OPS-005).
     */
    private void resumeRebuilt(CellSet surfaces, List<Long> resuming) {
        if (rebuilt.isEmpty() || dimensionPaused) {
            return;
        }
        List<Long> splitOff = new ArrayList<>();
        for (java.util.Iterator<Map.Entry<Long, long[]>> it = rebuilt.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Long, long[]> e = it.next();
            Zone z = graph.zone(e.getKey());
            if (z == null) {
                it.remove();
                continue;
            }
            if (missingChunks.containsKey(z.id())) {
                continue;
            }
            boolean unloaded = false;
            for (long c : membership.chunks(z.id())) {
                unloaded |= mirror.isChunkUnloaded(c);
            }
            if (unloaded) {
                continue;
            }
            for (Zone part : graph.splitDisconnected(z)) {
                part.forEachCell(surfaces::add);
                resuming.add(part.id());
                splitOff.add(part.id());
            }
            z.forEachCell(surfaces::add);
            for (long block : e.getValue()) {
                space.forEachCellAt(block, surfaces::add);
                for (Face f : Face.values()) {
                    space.forEachCellAt(offset(block, f), surfaces::add);
                }
            }
            resuming.add(z.id());
        }
        for (long id : splitOff) {
            rebuilt.put(id, new long[0]);
        }
    }

    /**
     * The positions whose block changes are held for paused zones, ascending (GEO-037, DATA-010).
     * Engine thread, between ticks.
     */
    public long[] heldBlocks() {
        if (heldTruth.isEmpty()) {
            return new long[0];
        }
        List<Long> out = new ArrayList<>();
        for (SectionSnapshot truth : heldTruth.values()) {
            SectionSnapshot now = mirror.section(truth.key());
            for (int i = 0; i < SectionSnapshot.SIZE; i++) {
                if (now == null || now.geometryId(i) != truth.geometryId(i)) {
                    out.add(blockAt(truth.key(), i));
                }
            }
        }
        return Membership.sortedDistinct(LongArrays.toArray(out));
    }

    /** For a newly mirrored section, the cells on each face that borders a zoned section, both sides. */
    private void addBorderCells(long key, CellSet out) {
        int sx = SectionKeys.x(key);
        int sy = SectionKeys.y(key);
        int sz = SectionKeys.z(key);
        for (Face f : Face.values()) {
            long neighbour = SectionKeys.section(sx + f.dx(), sy + f.dy(), sz + f.dz());
            if (!membership.hasSection(neighbour)) {
                continue;
            }
            for (int a = 0; a < 16; a++) {
                for (int b = 0; b < 16; b++) {
                    int lx = f.dx() != 0 ? (f.dx() > 0 ? 15 : 0) : a;
                    int ly = f.dy() != 0 ? (f.dy() > 0 ? 15 : 0) : (f.dx() != 0 ? a : b);
                    int lz = f.dz() != 0 ? (f.dz() > 0 ? 15 : 0) : b;
                    long block = SectionKeys.block(sx * 16 + lx, sy * 16 + ly, sz * 16 + lz);
                    space.forEachCellAt(block, out::add);
                    space.forEachCellAt(offset(block, f), out::add);
                }
            }
        }
    }

    private static int[] changedIndices(SectionSnapshot old, SectionSnapshot now) {
        int[] out = new int[SectionSnapshot.SIZE];
        int n = 0;
        for (int i = 0; i < SectionSnapshot.SIZE; i++) {
            if (old.geometryId(i) != now.geometryId(i)) {
                out[n++] = i;
            }
        }
        return Arrays.copyOf(out, n);
    }

    private static long blockAt(long section, int index) {
        int x = index & 15;
        int z = (index >> 4) & 15;
        int y = index >> 8;
        return SectionKeys.block(
                SectionKeys.x(section) * 16 + x, SectionKeys.y(section) * 16 + y, SectionKeys.z(section) * 16 + z);
    }

    private static long offset(long block, Face f) {
        return SectionKeys.block(
                SectionKeys.blockX(block) + f.dx(),
                SectionKeys.blockY(block) + f.dy(),
                SectionKeys.blockZ(block) + f.dz());
    }

    // ---- 7. Zone updates (FIRE-001) ---------------------------------------------------------

    /**
     * Phase 7: each zone's reactions that don't need ignition (FIRE-001), in id order. Paused zones
     * keep their state (GEO-035). The moles each reaction changes are recorded under {@link
     * LedgerCategory#REACTION} (CORE-073), and a zone that reacted wakes its edges.
     */
    private void reactions(EngineSettings settings) {
        ReactionSet set = settings.reactions();
        if (set.isEmpty()) {
            return;
        }
        double seconds = settings.exchange().periodSeconds();
        for (Zone z : graph.zones()) {
            if (z.isPaused()) {
                continue;
            }
            ReactionResult r = set.react(z.mixture(), seconds, settings.fire());
            if (r.reacted()) {
                graph.ledger().record(LedgerCategory.REACTION, r.moles());
                graph.markChanged(z);
            }
        }
    }

    // ---- Snapshot and mirror retention ---------------------------------------------------

    private AtmosSnapshot snapshot(long tick) {
        Membership table = membership.publish();
        List<ZoneView> views = new ArrayList<>(graph.zoneCount());
        for (Zone z : graph.zones()) {
            GasMixture m = z.mixture();
            double[] moles = new double[registry.size()];
            for (int i = 0; i < moles.length; i++) {
                moles[i] = m.moles(i);
            }
            int zoneEdges = 0;
            int ambientEdges = 0;
            int faces = 0;
            for (Edge e : z.edges()) {
                if (e.isAmbient()) {
                    ambientEdges++;
                } else {
                    zoneEdges++;
                }
                faces += e.connections();
            }
            views.add(new ZoneView(
                    z.id(),
                    z.volume(),
                    z.cellCount(),
                    moles,
                    m.temperature(),
                    zoneEdges,
                    ambientEdges,
                    faces,
                    z.isPaused(),
                    z.pins()));
        }
        long[][] chunks = new long[table.size()][];
        for (int i = 0; i < chunks.length; i++) {
            long[] waiting = missingChunks.get(table.zoneIds[i]);
            chunks[i] = waiting == null ? table.chunks(i) : LongArrays.union(table.chunks(i), waiting);
        }
        return AtmosSnapshot.of(tick, registry, views, table, chunks, heldCells(table));
    }

    /** The most cells {@link #heldCells} lists: the largest enclosure the game allows (GEO-020). */
    static final int HELD_MAX_CELLS = EnclosureFill.SETTABLE_MAX_CELLS;

    /**
     * The unzoned cells of the regions whose breaches pause zones because they reach unloaded
     * chunks (GEO-026): those reachable from the classifier's {@linkplain Classifier#heldSeeds held
     * seeds} through open faces without crossing a zoned cell, as far as the mirror holds them, up
     * to {@link #HELD_MAX_CELLS}. Rebuilt when the seeds, the zones or the geometry change.
     */
    private CellTable heldCells(Membership table) {
        long[] seeds = classifier.heldSeeds();
        if (seeds.length == 0) {
            heldFor = seeds;
            heldCells = CellTable.EMPTY;
            return heldCells;
        }
        if (!geometryChanged && heldMembership == table && Arrays.equals(seeds, heldFor)) {
            return heldCells;
        }
        CellTable.Builder b = new CellTable.Builder();
        Set<Long> seen = new HashSet<>();
        java.util.ArrayDeque<Long> queue = new java.util.ArrayDeque<>();
        for (long s : seeds) {
            if (seen.add(s)) {
                queue.add(s);
            }
        }
        int listed = 0;
        while (!queue.isEmpty() && listed < HELD_MAX_CELLS) {
            long cell = queue.poll();
            if (graph.zoneOf(cell) != null || space.volume(cell) <= 0) {
                continue;
            }
            int sub = space.naming().subIndex(cell);
            if (sub < 0) {
                continue;
            }
            b.add(space.position(cell), sub, 0);
            listed++;
            space.forEachOpenNeighbour(cell, (neighbour, direct) -> {
                if (seen.add(neighbour)) {
                    queue.add(neighbour);
                }
            });
        }
        heldCells = b.build();
        heldFor = seeds;
        heldMembership = table;
        return heldCells;
    }

    /**
     * Keeps the sections holding zoned cells and their six neighbours, and those of regions held at
     * unloaded chunks, and drops the rest (architecture §4.3). While a classification waits for
     * loaded sections nothing is dropped, so each round of fetching adds to what the next fill sees and
     * the classification always finishes.
     */
    private void retain() {
        if (!operations.buffered().isEmpty() || classifier.hasPending() || moves.waitingArrivals() > 0) {
            return;
        }
        for (long key : mirror.keys()) {
            if (!membership.hasSection(key)
                    && !bordersZoned(key)
                    && !heldTruth.containsKey(key)
                    && !classifier.keeps(key)) {
                mirror.remove(key);
            }
        }
        mirror.forgetDistant(classifier::awaits);
    }

    private boolean bordersZoned(long key) {
        int x = SectionKeys.x(key);
        int y = SectionKeys.y(key);
        int z = SectionKeys.z(key);
        for (Face f : Face.values()) {
            if (membership.hasSection(SectionKeys.section(x + f.dx(), y + f.dy(), z + f.dz()))) {
                return true;
            }
        }
        return false;
    }

    // ---- Debug export (CLIENT-005, CLIENT-011) ------------------------------------------

    /**
     * Exports the zoned cells, the faces leading out of zones and the cells of unresolved regions
     * inside the given regions, for the operator debug overlay (CLIENT-005, CLIENT-011). Read
     * only: it changes nothing, so it can't affect the simulation (CORE-044). Call it on the thread
     * that ticks this engine, between ticks; {@link DimensionScheduler} does so right after a tick
     * when the server asked for regions.
     *
     * <p>The cost is one pass over the zones' cells plus the neighbours of those inside a region.
     * Each list stops at its cap ({@link DebugExport#DEBUG_MAX_CELLS}, {@link
     * DebugExport#DEBUG_MAX_FACES}, {@link DebugExport#DEBUG_MAX_UNRESOLVED}) and the view is then
     * marked truncated. A failure is logged and gives an empty view: the overlay never faults the
     * dimension.
     */
    public DebugView debugView(List<DebugRegion> regions) {
        if (regions.isEmpty()) {
            return DebugView.EMPTY;
        }
        try {
            return debug.collect(regions, lastTick, lastUnresolved);
        } catch (RuntimeException e) {
            log.warn("The debug overlay export failed: " + e);
            return DebugView.EMPTY;
        }
    }

    // ---- Helpers -----------------------------------------------------------------------

    private GasMixture ambientMixture(Ambient a) {
        double litres = 1000;
        GasMixture m = new GasMixture(registry, config, litres, a.temperature());
        for (String id : a.partialPressures().keySet()) {
            int index = registry.indexOf(id);
            if (index < 0) {
                log.warn("The ambient holds " + id + ", which the gas registry lacks; it is left out");
                continue;
            }
            m.setMoles(index, a.moles(id, litres));
        }
        return m;
    }

    /** FNV-1a over 64-bit words. */
    private static final class Hasher {
        long value = 0xcbf29ce484222325L;

        void add(long v) {
            for (int i = 0; i < 8; i++) {
                value ^= (v >>> (i * 8)) & 0xFF;
                value *= 0x100000001b3L;
            }
        }

        void add(double v) {
            add(Double.doubleToLongBits(v));
        }
    }
}
