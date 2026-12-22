package io.github.west3436.zas.engine.scheduler;

import io.github.west3436.zas.engine.Ambient;
import io.github.west3436.zas.engine.EngineLog;
import io.github.west3436.zas.engine.Face;
import io.github.west3436.zas.engine.FaceMask;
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
import java.util.ArrayDeque;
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
 *   <li>Gas operations, in sequence order: each finds the cell it targets. A zone-triggering
 *       operation at an unzoned cell has it classified; if enclosed, the zone is created here
 *       (CORE-051, CORE-055). Then the <i>undo point</i> is taken, and every operation that isn't
 *       waiting for classification is applied to its zone, the open air (CORE-053, CORE-057) or an
 *       unresolved region.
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
    private final List<GasOp> buffered = new ArrayList<>();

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

    // Moves (API-065, GEO-046): zones carried along with their blocks ({@link Relocation}).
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
    /** The last tick's completed moves by the component they were in, which a rejection puts back. */
    private Map<Integer, List<Relocation.Complete>> lastCompletes = Map.of();
    /** The zones of the last tick's completed moves, by ticket. */
    private Map<Long, long[]> lastDeparted = Map.of();
    /** Completed moves a rejection put back, run again this tick. */
    private final List<Relocation.Complete> requeuedCompletes = new ArrayList<>();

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

    private AtmosSnapshot lastSnapshot;

    // The last tick's undo point, kept until the next tick in case its components are rejected.
    private Membership undoMembership = Membership.EMPTY;
    private GasMixture[] undoMixtures = new GasMixture[0];
    private List<List<String>> undoPinned = List.of();
    private List<Component> lastComponents = List.of();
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
        return List.copyOf(buffered);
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
        for (GasOp op : buffered) {
            h.add(op.seq());
        }
        for (long c : classifyOnResume) {
            h.add(c);
        }
        for (Map.Entry<Long, long[]> e : relocating.entrySet()) {
            h.add(e.getKey());
            for (long id : e.getValue()) {
                h.add(id);
            }
        }
        for (Relocation.Arrive a : waitingArrivals) {
            h.add(a.seq());
        }
        for (long c : vacated) {
            h.add(c);
        }
        long[] keys = mirror.keys();
        for (long k : keys) {
            h.add(k);
        }
        hotspots.hash(h::add);
        return h.value;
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
        tickRelocations.clear();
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
        TreeSet<Long> requested = new TreeSet<>(arrivalSections);
        arrivalSections.clear();
        long[] extra = surfaces.sorted();
        long[] toClassify = extra.length == 0 ? refreshed : union(refreshed, extra);
        geometryChanged = toClassify.length > 0;
        if (dimensionPaused) {
            // Nothing is classified while the dimension is paused (OPS-005): a breach resolving now
            // would change zones that are meant to keep still.
            classifyOnResume = union(classifyOnResume, toClassify);
        } else {
            if (classifyOnResume.length > 0) {
                toClassify = union(toClassify, classifyOnResume);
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
        List<GasOp> ops = mergeBySeq(requeued, buffered, batch.ops());
        buffered.clear();
        // Resets go first, so the other operations see the cells unzoned, and ahead of the undo
        // point, so a rejected component never undoes one (OPS-013).
        OpOutcome[] outcomes = new OpOutcome[ops.size()];
        for (int i = 0; i < ops.size(); i++) {
            if (ops.get(i).kind() == GasOp.Kind.RESET) {
                outcomes[i] = applyReset(ops.get(i));
            }
        }
        Target[] targets = classifyAll(ops, requested);
        lastUnresolved.clear();
        for (Target t : targets) {
            if (t.route() == Route.UNRESOLVED && t.cell() != CellSpace.NO_CELL) {
                lastUnresolved.add(t.cell());
            }
        }
        // Pins and unpins are applied before the undo point, like the zones classification forms
        // for them, so a rejected component never undoes one (API-017, API-050).
        for (int i = 0; i < ops.size(); i++) {
            if (ops.get(i).kind().isPin()) {
                outcomes[i] = applyPin(ops.get(i), targets[i]);
            }
        }
        // What has happened to zones so far stands, even if their component is rejected (API-030).
        graph.reportBreaches(classifier::hasPendingFor);
        List<ZoneEvent> zoneEvents = graph.drainZoneEvents();
        Membership undo = membership.publish();
        long endedBefore = graph.dissolveCount();
        if (undo.size() != graph.zoneCount()) {
            throw new IllegalStateException(
                    "zone membership lists " + undo.size() + " zones; the graph has " + graph.zoneCount());
        }
        GasMixture[] undoCopies = new GasMixture[undo.zoneIds.length];
        long[][] undoPartners = new long[undo.zoneIds.length][];
        List<List<String>> undoPins = new ArrayList<>(undo.zoneIds.length);
        int zi = 0;
        for (Zone z : graph.zones()) {
            if (undo.zoneIds[zi] != z.id()) {
                throw new IllegalStateException("zone membership lists zone " + undo.zoneIds[zi] + " for " + z);
            }
            undoCopies[zi] = z.mixture().copy();
            undoPins.add(z.pins());
            undoPartners[zi] = partners(z);
            zi++;
        }
        List<OpenAirEvent> events = new ArrayList<>();
        long[] opZone = new long[ops.size()];
        int ignitionCount = 0;
        for (int i = 0; i < ops.size(); i++) {
            GasOp.Kind kind = ops.get(i).kind();
            if (kind == GasOp.Kind.IGNITE) {
                ignitionCount++;
            } else if (!kind.isPin() && kind != GasOp.Kind.RESET) {
                outcomes[i] = apply(ops.get(i), targets[i], events, opZone, i);
            }
        }
        // Moves complete after the undo point, so a rejected component puts their zones back
        // (API-065, CORE-070).
        List<Relocation.Complete> completes = new ArrayList<>(requeuedCompletes);
        requeuedCompletes.clear();
        for (Relocation.Op op : batch.relocations()) {
            if (op instanceof Relocation.Complete c) {
                completes.add(c);
            }
        }
        List<long[]> together = new ArrayList<>();
        Map<Long, long[]> departed = new HashMap<>();
        int[] completeOutcome = new int[completes.size()];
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
            outcomes[i] = ignitionOutcome(ops.get(i), ignited[k]);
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
        int[] componentOf = new int[undo.zoneIds.length];
        List<Component> components = components(undo, undoCopies, undoPartners, ops, opZone, componentOf, together);
        Map<Integer, List<Relocation.Complete>> completesByComponent = new HashMap<>();
        for (int k = 0; k < completes.size(); k++) {
            Relocation.Outcome o = tickRelocations.get(completeOutcome[k]);
            if (o.status() != Relocation.Status.DEPARTED || o.zones().length == 0) {
                continue;
            }
            int idx = undo.indexOf(o.zones()[0]);
            int component = idx >= 0 ? componentOf[idx] : -1;
            if (component >= 0) {
                tickRelocations.set(completeOutcome[k], o.inComponent(component));
                completesByComponent
                        .computeIfAbsent(component, x -> new ArrayList<>())
                        .add(completes.get(k));
            }
        }
        List<OpOutcome> finished = new ArrayList<>(ops.size());
        Map<Long, GasOp> zoneOps = new HashMap<>();
        for (int i = 0; i < ops.size(); i++) {
            OpOutcome o = outcomes[i];
            if (o == null) {
                continue; // waiting for classification
            }
            if (opZone[i] != 0) {
                int idx = undo.indexOf(opZone[i]);
                int component = idx >= 0 ? componentOf[idx] : -1;
                o = o.inComponent(component);
                if (component >= 0) {
                    zoneOps.put(o.seq(), ops.get(i));
                }
            }
            finished.add(o);
        }
        AtmosSnapshot snapshot = snapshot(tick);
        if (departed.isEmpty() && graph.dissolveCount() == endedBefore) {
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

        undoMembership = undo;
        undoMixtures = undoCopies;
        undoPinned = undoPins;
        lastComponents = components;
        lastZoneOps = zoneOps;
        lastCompletes = completesByComponent;
        lastDeparted = departed;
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
                buffered.size(),
                heldBlocks(),
                graph.nextZoneId(),
                flows(batch.settings().airflowKpa()),
                fireIntents,
                fireEvents,
                hotspots.table(),
                breaks,
                zoneEvents,
                tickRelocations);
        phases.finished();
        return result;
    }

    /** The outcome of an ignition operation (FIRE-014). */
    private OpOutcome ignitionOutcome(GasOp op, Hotspots.Ignition found) {
        double[] none = new double[registry.size()];
        long zone = found.zone() == null ? 0 : found.zone().id();
        OpOutcome.Outcome outcome = switch (found.status()) {
            case IGNITED, BURNING, NOT_FLAMMABLE, NO_SPACE -> OpOutcome.Outcome.ZONE;
            case OPEN -> OpOutcome.Outcome.AMBIENT;
            case PAUSED -> OpOutcome.Outcome.UNRESOLVED;
        };
        double temperature = found.zone() == null
                ? graph.ambient().temperature()
                : found.zone().mixture().temperature();
        return new OpOutcome(
                op.seq(),
                outcome,
                zone,
                none,
                temperature,
                -1,
                0,
                new OpOutcome.Ignition(found.status(), found.block()));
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
            if (index < 0 || index >= lastComponents.size()) {
                log.warn("Ignoring a rejection of unknown component " + index + " of atmos tick " + lastTick);
                continue;
            }
            Component c = lastComponents.get(index);
            // Recreate destroyed zones first: they take their cells back from the zones that absorbed them.
            for (long id : c.zoneIds()) {
                if (graph.zone(id) == null) {
                    int i = undoMembership.indexOf(id);
                    graph.restoreZone(id, undoMembership.cells(i), undoMixtures[i], undoPinned.get(i));
                }
            }
            for (long id : c.zoneIds()) {
                int i = undoMembership.indexOf(id);
                graph.restoreMixture(graph.zone(id), undoMixtures[i]);
                graph.setPins(graph.zone(id), undoPinned.get(i));
            }
            for (long seq : c.opSeqs()) {
                requeued.add(lastZoneOps.get(seq));
            }
            // A move that completed in it runs again, its zones suspended as they were (API-065).
            for (Relocation.Complete op : lastCompletes.getOrDefault(index, List.of())) {
                long[] ids = lastDeparted.get(op.ticket());
                relocating.put(op.ticket(), ids);
                for (long id : ids) {
                    graph.setReportedPaused(graph.zone(id), true);
                }
                requeuedCompletes.add(op);
            }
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
        beginsAndCancels(batch.relocations());
        refreshVacated(toRefresh);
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
        arrivals(batch.relocations());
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
        for (long[] ids : relocating.values()) {
            for (long id : ids) {
                out.add(id);
            }
        }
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
                    missingChunks.put(loaded.id(), toArray(new ArrayList<>(waiting)));
                }
                long[] held = rebuilt.getOrDefault(loaded.id(), new long[0]);
                rebuilt.put(loaded.id(), Membership.sortedDistinct(concat(held, r.heldBlocks())));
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
        return Membership.sortedDistinct(toArray(out));
    }

    private static long[] concat(long[] a, long[] b) {
        long[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static long[] union(long[] a, long[] b) {
        return Membership.sortedDistinct(concat(a, b));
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

    // ---- Moves (API-065, GEO-046) -----------------------------------------------------

    /** The open tickets and the zones each suspends, ascending. Same thread rule as {@link #graph()}. */
    public Map<Long, long[]> relocating() {
        Map<Long, long[]> out = new TreeMap<>();
        for (Map.Entry<Long, long[]> e : relocating.entrySet()) {
            out.put(e.getKey(), e.getValue().clone());
        }
        return out;
    }

    /** How many arrivals wait for their sections. Same thread rule as {@link #graph()}. */
    public int waitingArrivals() {
        return waitingArrivals.size();
    }

    /** Runs a batch's begins and cancels, in sequence order, before any block change is looked at. */
    private void beginsAndCancels(List<Relocation.Op> ops) {
        for (Relocation.Op op : ops) {
            if (op instanceof Relocation.Begin b) {
                tickRelocations.add(begin(b));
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
    private Relocation.Outcome begin(Relocation.Begin op) {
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
        Set<Long> paused = pausedZones();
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
            } else if (z.isPaused() || paused.contains(z.id()) || rebuilt.containsKey(z.id())) {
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
        long[] ids = toArray(inside);
        for (long id : ids) {
            graph.setReportedPaused(graph.zone(id), true);
        }
        relocating.put(op.ticket(), ids);
        return new Relocation.Outcome(op.seq(), Relocation.Status.BEGUN, ids, toArray(straddling), List.of(), 0, -1);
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
            left = concat(left, cells);
        }
        vacated = Membership.sortedDistinct(left);
        return new Relocation.Outcome(op.seq(), Relocation.Status.DEPARTED, ids, new long[0], out, 0, -1);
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
    private void refreshVacated(CellSet toRefresh) {
        if (vacated.length == 0) {
            return;
        }
        for (long cell : vacated) {
            long block = space.position(cell);
            space.forEachCellAt(block, toRefresh::add);
            for (Face f : Face.values()) {
                space.forEachCellAt(offset(block, f), toRefresh::add);
            }
        }
        vacated = new long[0];
    }

    /**
     * Rebuilds the zones arriving in this batch and those that waited (GEO-046), once the sections
     * their cells are in are mirrored. Each is then classified before it resumes, as a zone rebuilt
     * from saved shares is (DATA-002).
     */
    private void arrivals(List<Relocation.Op> ops) {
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
                tickRelocations.add(arrive(a));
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

    private Relocation.Outcome arrive(Relocation.Arrive a) {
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
        rebuilt.put(z.id(), new long[0]);
        return new Relocation.Outcome(
                a.seq(), Relocation.Status.ARRIVED, new long[] {z.id()}, new long[0], List.of(), z.id(), -1);
    }

    // ---- 3. Gas operations ------------------------------------------------------------

    private enum Route {
        ZONE,
        AMBIENT,
        UNRESOLVED,
        WAIT,
        /** An unpin, which has no target cell. */
        NONE
    }

    private record Target(Route route, long cell) {}

    private Target[] classifyAll(List<GasOp> ops, TreeSet<Long> requested) {
        Target[] targets = new Target[ops.size()];
        for (int i = 0; i < ops.size(); i++) {
            GasOp op = ops.get(i);
            if (op.kind() == GasOp.Kind.UNPIN || op.kind() == GasOp.Kind.IGNITE || op.kind() == GasOp.Kind.RESET) {
                // An ignition looks at its position and the neighbours in the hotspot phase, and a
                // reset has already been applied.
                targets[i] = new Target(Route.NONE, CellSpace.NO_CELL);
                continue;
            }
            long cell = space.cellAt(op.block(), op.sub());
            Route route;
            long section = SectionKeys.sectionOfBlockKey(op.block());
            int sy = SectionKeys.y(section);
            if (sy < mirror.minSectionY()
                    || sy > mirror.maxSectionY()
                    || !limits.contains(SectionKeys.blockX(op.block()), SectionKeys.blockZ(op.block()))) {
                route = Route.AMBIENT; // outside the world, which holds no gas (GEO-031)
            } else if (cell == CellSpace.NO_CELL && mirror.section(section) == null) {
                // The target's section isn't mirrored: wait for it, or treat it as unresolved if
                // its chunk isn't loaded (GEO-024) or nothing may be classified (OPS-005).
                if (mirror.isUnloaded(section) || (dimensionPaused && op.triggersZone())) {
                    route = Route.UNRESOLVED;
                } else if (op.triggersZone()) {
                    requested.add(section);
                    route = Route.WAIT;
                } else {
                    route = Route.AMBIENT;
                }
            } else if (cell == CellSpace.NO_CELL) {
                // A position with no cells: the platform resolves a point inside a full block to a
                // neighbour's cell (API-015), so this is a block with no cell next to it, or one
                // that filled in since the call. It holds no gas of its own.
                route = Route.AMBIENT;
            } else if (graph.zoneOf(cell) == null && mirror.isChunkUnloaded(SectionKeys.chunkOf(section))) {
                route = Route.UNRESOLVED; // an unzoned cell in an unloaded chunk (GEO-024)
            } else if (graph.zoneOf(cell) != null) {
                route = Route.ZONE;
            } else if (!op.triggersZone()) {
                route = Route.AMBIENT;
            } else if (dimensionPaused) {
                route = Route.UNRESOLVED; // no zone forms in a paused dimension (OPS-005)
            } else {
                route = classify(op, cell, requested);
            }
            if (route == Route.WAIT) {
                buffered.add(op);
            }
            targets[i] = new Target(route, cell);
        }
        return targets;
    }

    private Route classify(GasOp op, long cell, TreeSet<Long> requested) {
        Classification c = classifier.classify(graph, cell);
        if (c instanceof Classification.Enclosed e) {
            try {
                classifier.zone(graph, e);
                return graph.zoneOf(cell) != null ? Route.ZONE : Route.AMBIENT;
            } catch (IllegalArgumentException ex) {
                log.warn("Classifier returned an enclosure that can't be zoned (" + ex.getMessage() + "); " + op
                        + " goes to the ambient");
                return Route.AMBIENT;
            }
        } else if (c instanceof Classification.Unresolved) {
            return Route.UNRESOLVED;
        } else if (c instanceof Classification.NeedsSections n) {
            for (long k : n.sections()) {
                requested.add(k);
            }
            return Route.WAIT;
        }
        return Route.AMBIENT;
    }

    /**
     * Applies a pin or an unpin (API-017, API-050). A pin at a zoned cell, paused or not, pins that
     * zone, which classification has formed if the cell was enclosed and unzoned; at an open cell,
     * or a cell with no geometry, it pins nothing and reports the ambient; at an unresolved region
     * it pins nothing and reports it unresolved. An unpin takes the owner's pin off every zone in
     * memory. Neither moves gas or belongs to an exchange component.
     *
     * @return the outcome, or null while the pin waits for classification
     */
    private OpOutcome applyPin(GasOp op, Target target) {
        double[] none = new double[registry.size()];
        if (op.kind() == GasOp.Kind.UNPIN) {
            graph.unpinEverywhere(op.source());
            return new OpOutcome(op.seq(), OpOutcome.Outcome.AMBIENT, 0, none, 0, -1);
        }
        return switch (target.route()) {
            case WAIT -> null;
            case ZONE -> {
                Zone zone = graph.zoneOf(target.cell());
                graph.pin(zone, op.source());
                yield new OpOutcome(op.seq(), OpOutcome.Outcome.ZONE, zone.id(), none, 0, -1);
            }
            case UNRESOLVED -> new OpOutcome(op.seq(), OpOutcome.Outcome.UNRESOLVED, 0, none, 0, -1);
            case AMBIENT, NONE -> new OpOutcome(op.seq(), OpOutcome.Outcome.AMBIENT, 0, none, 0, -1);
        };
    }

    /**
     * Applies a reset (OPS-013): the zone at the target's cell, whole, reverts to the ambient, and
     * the outcome holds the gas removed. A paused zone keeps its state (GEO-030), so it is left as
     * it was, and reported as paused. Where there is no zone there is nothing to do.
     */
    private OpOutcome applyReset(GasOp op) {
        double[] moved = new double[registry.size()];
        long cell = space.cellAt(op.block(), op.sub());
        Zone zone = cell == CellSpace.NO_CELL ? null : graph.zoneOf(cell);
        if (zone == null) {
            return new OpOutcome(
                    op.seq(),
                    OpOutcome.Outcome.AMBIENT,
                    0,
                    moved,
                    graph.ambient().temperature(),
                    -1);
        }
        long id = zone.id();
        double temperature = zone.mixture().temperature();
        if (zone.isPaused()) {
            return new OpOutcome(op.seq(), OpOutcome.Outcome.UNRESOLVED, id, moved, temperature, -1);
        }
        GasMixture gas = graph.reset(zone, op.source());
        for (int i = 0; i < moved.length; i++) {
            moved[i] = gas.moles(i);
        }
        return new OpOutcome(op.seq(), OpOutcome.Outcome.ZONE, id, moved, temperature, -1);
    }

    private OpOutcome apply(GasOp op, Target target, List<OpenAirEvent> events, long[] opZone, int index) {
        if (op.kind().isHeat()) {
            return applyHeat(op, target, opZone, index);
        }
        double[] moved = new double[registry.size()];
        int n = Math.min(op.gasCount(), moved.length);
        switch (target.route()) {
            case WAIT:
                return null;
            case ZONE: {
                Zone zone = graph.zoneOf(target.cell());
                if (zone.isPaused()) {
                    return atPausedZone(op, zone, moved, n);
                }
                opZone[index] = zone.id();
                if (op.kind() == GasOp.Kind.ADD) {
                    GasMixture parcel = new GasMixture(registry, config, 1, op.temperature());
                    for (int i = 0; i < n; i++) {
                        if (op.moles(i) > 0) {
                            parcel.setMoles(i, op.moles(i));
                        }
                    }
                    if (graph.add(zone, parcel, op.category())) {
                        for (int i = 0; i < n; i++) {
                            moved[i] = parcel.moles(i);
                        }
                    }
                    return new OpOutcome(op.seq(), OpOutcome.Outcome.ZONE, zone.id(), moved, op.temperature(), -1);
                }
                double temperature = zone.mixture().temperature();
                for (int i = 0; i < n; i++) {
                    if (op.moles(i) > 0) {
                        moved[i] = zone.mixture().removeGas(i, op.moles(i));
                        graph.ledger().record(op.category(), i, -moved[i]);
                    }
                }
                graph.markChanged(zone);
                return new OpOutcome(op.seq(), OpOutcome.Outcome.ZONE, zone.id(), moved, temperature, -1);
            }
            case UNRESOLVED:
            case AMBIENT: {
                boolean open = target.route() == Route.AMBIENT;
                OpOutcome.Outcome outcome = open ? OpOutcome.Outcome.AMBIENT : OpOutcome.Outcome.UNRESOLVED;
                double temperature;
                if (op.kind() == GasOp.Kind.ADD) {
                    // Released to the open air, or voided at an unresolved region (GEO-036).
                    for (int i = 0; i < n; i++) {
                        moved[i] = op.moles(i);
                        if (!open && moved[i] > 0) {
                            graph.ledger().recordVoided(i, moved[i]);
                        }
                    }
                    temperature = op.temperature();
                } else {
                    // The ambient supplies any gas it holds without depleting (CORE-057, GEO-038).
                    GasMixture air = graph.ambient();
                    for (int i = 0; i < n; i++) {
                        moved[i] = air.moles(i) > 0 ? op.moles(i) : 0;
                        if (!open && moved[i] > 0) {
                            graph.ledger().recordSupplied(i, moved[i]);
                        }
                    }
                    temperature = air.temperature();
                }
                if (open && any(moved)) {
                    events.add(new OpenAirEvent(op.seq(), op.block(), op.kind() == GasOp.Kind.ADD, moved, temperature));
                }
                return new OpOutcome(op.seq(), outcome, 0, moved, temperature, -1);
            }
            default:
                throw new AssertionError(target.route());
        }
    }

    /**
     * Adds or removes heat (API-013). In a zone, added heat raises its temperature by ΔE/C, and
     * removed heat lowers it, never below the temperature floor, so less may be delivered; a
     * request the mixture rejects (a temperature that would overflow) applies nothing. At an open
     * point the ambient takes or supplies it all, unchanged (HEAT-010); at a paused zone or an
     * unresolved region it is voided or supplied as gas is (GEO-036, GEO-038), up to what a paused
     * zone holds above the floor. Energy has no ledger: only moles are conserved by the checker
     * (CORE-073).
     *
     * @return the outcome, or null while the operation waits for classification
     */
    private OpOutcome applyHeat(GasOp op, Target target, long[] opZone, int index) {
        double[] none = new double[registry.size()];
        boolean add = op.kind() == GasOp.Kind.ADD_HEAT;
        double joules = op.energy();
        switch (target.route()) {
            case WAIT:
                return null;
            case ZONE: {
                Zone zone = graph.zoneOf(target.cell());
                GasMixture m = zone.mixture();
                if (zone.isPaused()) {
                    double supplied = add ? joules : Math.min(joules, heatAboveFloor(m));
                    return new OpOutcome(
                            op.seq(), OpOutcome.Outcome.UNRESOLVED, zone.id(), none, m.temperature(), -1, supplied);
                }
                opZone[index] = zone.id();
                double applied = add ? m.addThermalEnergy(joules) : m.removeThermalEnergy(joules);
                if (applied > 0) {
                    graph.markChanged(zone);
                }
                return new OpOutcome(op.seq(), OpOutcome.Outcome.ZONE, zone.id(), none, m.temperature(), -1, applied);
            }
            case UNRESOLVED:
                return new OpOutcome(op.seq(), OpOutcome.Outcome.UNRESOLVED, 0, none, 0, -1, joules);
            case AMBIENT:
                return new OpOutcome(
                        op.seq(),
                        OpOutcome.Outcome.AMBIENT,
                        0,
                        none,
                        graph.ambient().temperature(),
                        -1,
                        joules);
            default:
                throw new AssertionError(target.route());
        }
    }

    /** The heat a mixture holds above the temperature floor, in J. */
    private double heatAboveFloor(GasMixture m) {
        return Math.max(0, (m.temperature() - config.temperatureFloor()) * m.heatCapacity());
    }

    /**
     * An operation on a paused zone (GEO-036, GEO-038): an addition is voided, and a removal is
     * supplied at the zone's last-known state, up to what it holds, without depleting it. Neither
     * changes the zone; both are kept by the ledger.
     */
    private OpOutcome atPausedZone(GasOp op, Zone zone, double[] moved, int n) {
        double temperature;
        if (op.kind() == GasOp.Kind.ADD) {
            for (int i = 0; i < n; i++) {
                moved[i] = op.moles(i);
                if (moved[i] > 0) {
                    graph.ledger().recordVoided(i, moved[i]);
                }
            }
            temperature = op.temperature();
        } else {
            GasMixture m = zone.mixture();
            for (int i = 0; i < n; i++) {
                moved[i] = Math.min(op.moles(i), m.moles(i));
                if (moved[i] > 0) {
                    graph.ledger().recordSupplied(i, moved[i]);
                }
            }
            temperature = m.temperature();
        }
        return new OpOutcome(op.seq(), OpOutcome.Outcome.UNRESOLVED, zone.id(), moved, temperature, -1);
    }

    private static boolean any(double[] values) {
        for (double v : values) {
            if (v > 0) {
                return true;
            }
        }
        return false;
    }

    private static List<GasOp> mergeBySeq(List<GasOp> a, List<GasOp> b, List<GasOp> c) {
        List<GasOp> all = new ArrayList<>(a.size() + b.size() + c.size());
        all.addAll(a);
        all.addAll(b);
        all.addAll(c);
        all.sort((x, y) -> Long.compare(x.seq(), y.seq()));
        for (int i = 1; i < all.size(); i++) {
            if (all.get(i).seq() == all.get(i - 1).seq()) {
                throw new IllegalStateException("operation " + all.get(i).seq() + " is queued twice");
            }
        }
        return all;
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

    // ---- Components (architecture §3.3) -------------------------------------------------

    /** The ids of the zones a zone shares a zone edge with, ascending. */
    private static long[] partners(Zone z) {
        long[] out = new long[z.edges().size()];
        int n = 0;
        for (Edge e : z.edges()) {
            Zone other = e.other(z);
            if (other != null) {
                out[n++] = other.id();
            }
        }
        return Arrays.copyOf(out, n);
    }

    /**
     * Groups the zones changed since the undo point: zones whose mixture differs, or that were
     * destroyed (merged or dissolved), linked when they shared a zone edge at the undo point or
     * exchanged heat through a wall this tick.
     * Merges need such an edge, and a zone that absorbs another inherits its edges, so every
     * chain of exchange stays inside one component.
     */
    private List<Component> components(
            Membership undo,
            GasMixture[] copies,
            long[][] partners,
            List<GasOp> ops,
            long[] opZone,
            int[] componentOf,
            List<long[]> together) {
        int n = undo.zoneIds.length;
        boolean[] changed = new boolean[n];
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            Zone z = graph.zone(undo.zoneIds[i]);
            changed[i] = z == null || !sameState(z.mixture(), copies[i]);
        }
        for (int i = 0; i < n; i++) {
            if (!changed[i]) {
                continue;
            }
            for (long other : partners[i]) {
                int j = undo.indexOf(other);
                if (j >= 0 && changed[j]) {
                    union(parent, i, j);
                }
            }
        }
        // The zones one move carried are linked, so a rejection puts them all back (API-065).
        for (long[] ids : together) {
            int first = undo.indexOf(ids[0]);
            for (long id : ids) {
                int j = undo.indexOf(id);
                if (first >= 0 && j >= 0 && changed[first] && changed[j]) {
                    union(parent, first, j);
                }
            }
        }
        // Zones that exchanged heat through a wall are linked too, so a rejection restores both
        // and energy stays conserved (HEAT-001, architecture §4.8).
        for (long[] pair : conduction.exchanged()) {
            int i = undo.indexOf(pair[0]);
            int j = undo.indexOf(pair[1]);
            if (i >= 0 && j >= 0 && changed[i] && changed[j]) {
                union(parent, i, j);
            }
        }
        Arrays.fill(componentOf, -1);
        List<List<Integer>> groups = new ArrayList<>();
        int[] groupOfRoot = new int[n];
        Arrays.fill(groupOfRoot, -1);
        for (int i = 0; i < n; i++) {
            if (!changed[i]) {
                continue;
            }
            int r = find(parent, i);
            if (groupOfRoot[r] < 0) {
                groupOfRoot[r] = groups.size();
                groups.add(new ArrayList<>());
            }
            groups.get(groupOfRoot[r]).add(i);
            componentOf[i] = groupOfRoot[r];
        }
        // Each component's operations, in one pass over them: with heat, every zone in a vacuum
        // changes each tick, so there can be as many components as zones.
        List<List<Long>> seqsOf = new ArrayList<>(groups.size());
        for (int g = 0; g < groups.size(); g++) {
            seqsOf.add(new ArrayList<>());
        }
        for (int i = 0; i < ops.size(); i++) {
            if (opZone[i] != 0) {
                int idx = undo.indexOf(opZone[i]);
                if (idx >= 0 && componentOf[idx] >= 0) {
                    seqsOf.get(componentOf[idx]).add(ops.get(i).seq());
                }
            }
        }
        List<Component> out = new ArrayList<>(groups.size());
        for (int g = 0; g < groups.size(); g++) {
            List<Integer> members = groups.get(g);
            long[] ids = new long[members.size()];
            Set<Long> chunks = new HashSet<>();
            for (int k = 0; k < members.size(); k++) {
                int i = members.get(k);
                ids[k] = undo.zoneIds[i];
                undo.addChunks(i, chunks);
            }
            out.add(new Component(g, ids, sortedArray(chunks), toArray(seqsOf.get(g))));
        }
        return out;
    }

    private static boolean sameState(GasMixture a, GasMixture b) {
        if (Double.compare(a.temperature(), b.temperature()) != 0 || Double.compare(a.volume(), b.volume()) != 0) {
            return false;
        }
        for (int i = 0; i < a.registry().size(); i++) {
            if (Double.compare(a.moles(i), b.moles(i)) != 0) {
                return false;
            }
        }
        return true;
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra != rb) {
            parent[Math.max(ra, rb)] = Math.min(ra, rb);
        }
    }

    private static long[] sortedArray(Set<Long> set) {
        long[] out = new long[set.size()];
        int i = 0;
        for (long v : set) {
            out[i++] = v;
        }
        Arrays.sort(out);
        return out;
    }

    private static long[] toArray(List<Long> list) {
        long[] out = new long[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = list.get(i);
        }
        return out;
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
            chunks[i] = waiting == null ? table.chunks(i) : union(table.chunks(i), waiting);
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
        if (!buffered.isEmpty() || classifier.hasPending() || !waitingArrivals.isEmpty()) {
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
     * The most cells a {@link #debugView} lists: the largest enclosure the game allows (GEO-020), so
     * a zone of any size it can form is listed whole.
     */
    public static final int DEBUG_MAX_CELLS = EnclosureFill.SETTABLE_MAX_CELLS;

    /** The most faces a {@link #debugView} lists. */
    public static final int DEBUG_MAX_FACES = 32_768;

    /** The most unresolved cells a {@link #debugView} lists. */
    public static final int DEBUG_MAX_UNRESOLVED = 16_384;

    /**
     * Exports the zoned cells, the faces leading out of zones and the cells of unresolved regions
     * inside the given regions, for the operator debug overlay (CLIENT-005, CLIENT-011). Read
     * only: it changes nothing, so it can't affect the simulation (CORE-044). Call it on the thread
     * that ticks this engine, between ticks; {@link DimensionScheduler} does so right after a tick
     * when the server asked for regions.
     *
     * <p>The cost is one pass over the zones' cells plus the neighbours of those inside a region.
     * Each list stops at its cap ({@link #DEBUG_MAX_CELLS}, {@link #DEBUG_MAX_FACES}, {@link
     * #DEBUG_MAX_UNRESOLVED}) and the view is then marked truncated. A failure is logged and
     * gives an empty view: the overlay never faults the dimension.
     */
    public DebugView debugView(List<DebugRegion> regions) {
        if (regions.isEmpty()) {
            return DebugView.EMPTY;
        }
        try {
            return collectDebugView(regions);
        } catch (RuntimeException e) {
            log.warn("The debug overlay export failed: " + e);
            return DebugView.EMPTY;
        }
    }

    private DebugView collectDebugView(List<DebugRegion> regions) {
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
        TreeSet<Long> seeds = new TreeSet<>(lastUnresolved);
        for (long s : classifier.unresolvedSeeds()) {
            seeds.add(s);
        }
        Set<Long> seen = new HashSet<>(seeds);
        java.util.ArrayDeque<Long> queue = new java.util.ArrayDeque<>(seeds);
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
                lastTick,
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

    /** A sorted, de-duplicated set of cells, built by appending. */
    private static final class CellSet {
        private long[] values = new long[64];
        private int size;

        void add(long cell) {
            if (size == values.length) {
                values = Arrays.copyOf(values, size * 2);
            }
            values[size++] = cell;
        }

        long[] sorted() {
            long[] out = Arrays.copyOf(values, size);
            Arrays.sort(out);
            int n = 0;
            for (int i = 0; i < out.length; i++) {
                if (n == 0 || out[i] != out[n - 1]) {
                    out[n++] = out[i];
                }
            }
            return Arrays.copyOf(out, n);
        }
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
