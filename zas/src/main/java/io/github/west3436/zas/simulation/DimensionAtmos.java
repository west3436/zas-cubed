package io.github.west3436.zas.simulation;

import com.mojang.logging.LogUtils;
import io.github.west3436.zas.airflow.PressureBreaks;
import io.github.west3436.zas.api.atmosphere.ZoneId;
import io.github.west3436.zas.api.event.FireExtinguishedEvent;
import io.github.west3436.zas.api.event.FireIgnitedEvent;
import io.github.west3436.zas.api.event.OpenAirGasEvent;
import io.github.west3436.zas.api.event.ZoneBreachedEvent;
import io.github.west3436.zas.api.event.ZoneCreatedEvent;
import io.github.west3436.zas.api.event.ZoneDissolvedEvent;
import io.github.west3436.zas.api.event.ZoneLifecycleEvent;
import io.github.west3436.zas.api.event.ZoneMergedEvent;
import io.github.west3436.zas.api.event.ZonePausedEvent;
import io.github.west3436.zas.api.event.ZoneRelocatedEvent;
import io.github.west3436.zas.api.event.ZoneResumedEvent;
import io.github.west3436.zas.api.event.ZoneSealedEvent;
import io.github.west3436.zas.api.event.ZoneSplitEvent;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.mutation.HeatResult;
import io.github.west3436.zas.api.mutation.MutationOutcome;
import io.github.west3436.zas.api.mutation.MutationResult;
import io.github.west3436.zas.api.mutation.PinOutcome;
import io.github.west3436.zas.api.mutation.PinResult;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.change.ChangeTracker;
import io.github.west3436.zas.change.SectionCapture;
import io.github.west3436.zas.config.AirflowConfig;
import io.github.west3436.zas.config.FireConfig;
import io.github.west3436.zas.config.ZasServerConfig;
import io.github.west3436.zas.config.ZoneTrigger;
import io.github.west3436.zas.engine.Ambient;
import io.github.west3436.zas.engine.DirtySection;
import io.github.west3436.zas.engine.SectionKeys;
import io.github.west3436.zas.engine.SectionSnapshot;
import io.github.west3436.zas.engine.classify.CellIds;
import io.github.west3436.zas.engine.conservation.ConservationReport;
import io.github.west3436.zas.engine.conservation.LedgerCategory;
import io.github.west3436.zas.engine.gas.GasConfig;
import io.github.west3436.zas.engine.gas.GasRegistry;
import io.github.west3436.zas.engine.persist.ChunkRecordCodec;
import io.github.west3436.zas.engine.reaction.ReactionSet;
import io.github.west3436.zas.engine.scheduler.AtmosSnapshot;
import io.github.west3436.zas.engine.scheduler.ChunkRecord;
import io.github.west3436.zas.engine.scheduler.DimensionEngine;
import io.github.west3436.zas.engine.scheduler.DimensionPipeline;
import io.github.west3436.zas.engine.scheduler.DimensionScheduler;
import io.github.west3436.zas.engine.scheduler.EnclosureClassifier;
import io.github.west3436.zas.engine.scheduler.EngineSettings;
import io.github.west3436.zas.engine.scheduler.FireEvent;
import io.github.west3436.zas.engine.scheduler.FireIntent;
import io.github.west3436.zas.engine.scheduler.GasOp;
import io.github.west3436.zas.engine.scheduler.GeometryAudit;
import io.github.west3436.zas.engine.scheduler.HotspotTable;
import io.github.west3436.zas.engine.scheduler.OpOutcome;
import io.github.west3436.zas.engine.scheduler.OpenAirEvent;
import io.github.west3436.zas.engine.scheduler.Relocation;
import io.github.west3436.zas.engine.scheduler.SchedulerSettings;
import io.github.west3436.zas.engine.zone.ExchangeSettings;
import io.github.west3436.zas.engine.zone.ZoneEvent;
import io.github.west3436.zas.environment.Ambients;
import io.github.west3436.zas.gas.ServerGasRegistry;
import io.github.west3436.zas.geometry.Geometries;
import io.github.west3436.zas.geometry.GeometryTable;
import io.github.west3436.zas.hotspot.FireIntents;
import io.github.west3436.zas.life.HazardLevels;
import io.github.west3436.zas.persistence.AtmosPersistence;
import io.github.west3436.zas.persistence.DimensionData;
import io.github.west3436.zas.persistence.DimensionPause;
import io.github.west3436.zas.provider.PointResolver;
import io.github.west3436.zas.reaction.ServerReactions;
import io.github.west3436.zas.sound.IgnitionWhoomps;
import io.github.west3436.zas.sound.ZasSounds;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

/**
 * One dimension's atmos simulation on the server thread (CORE-042): its {@link DimensionPipeline}
 * and engine, the futures of its queued mutations, and the publishing of its zone table.
 *
 * <p>An excluded dimension (ENV-007) has no engine: its mutations act on the open air, with the
 * same latency.
 *
 * <p><b>Engine faults</b> (D-55, NFR-014). An exception inside the engine pauses the dimension
 * through {@link #pauseSimulation}, by {@link #ENGINE_FAULT}, with a logged error. The failed tick
 * is thrown away whole: nothing it did was published, and its engine is never used again. A new
 * engine is built at once from the last published table, as after a geometry change ({@link
 * #rebuild}), and the outstanding operations move to it, so from there on the dimension is exactly
 * as an operator's pause leaves it, and {@code /zas resume} ends it.
 *
 * <p>An engine that throws while the dimension is already paused isn't replaced, since a paused
 * engine failing suggests the next would too. It stays faulted until the dimension resumes, which
 * builds a new one: its last table stays readable, and waiting and new mutations fail. The gas of
 * additions that were waiting has left its callers, so it is kept for the new engine, or saved.
 *
 * <p><b>Hardcore zone triggers</b> (CORE-056). At each batch close, the combustion and planting
 * the change hook saw start since the last ({@link ChangeTracker#drainTriggers}) become operations
 * that may form a zone and move no gas: one per trigger, at the cell a mutation at the block's
 * centre would act on (API-015), so a full block such as a furnace acts on its nearest open
 * neighbour. A trigger whose cell is already zoned in the published table, or that has no cell
 * next to it, is dropped: it would change nothing. The engine then treats the operation as any
 * other zone-forming one: in an enclosed, unzoned region it forms a zone holding the region's
 * ambient gas (CORE-051), and in the open it does nothing.
 *
 * <p><b>Zone pins</b> (API-017, API-050). A pin is an operation that moves no gas, at the cell its
 * point resolves to; an unpin has no target. Both travel with the gas operations and complete when
 * their tick is applied. An owner that unpins is recorded in the dimension's saved data until it
 * pins again ({@link DimensionData#releasedPins}), and its pins are taken off the records of
 * chunks that load, so a zone that was stored in unloaded chunks, or saved before an unpin queued
 * at shutdown was applied, comes back without them.
 *
 * <p><b>The dimension pause</b> (OPS-005). {@link #pauseSimulation} is the one way to pause the
 * whole dimension, whoever asks; it records who and why ({@link DimensionPause}) in the dimension's
 * saved data, and every batch closed from then on tells the engine, so the pause outlasts a restart
 * or a rebuild of the engine with nothing to carry over.
 *
 * <p><b>Ambient providers</b> (ENV-015). Each batch close takes the answer of the dimension's
 * provider before anything reads the ambient, so the batch and every query until the next close
 * see one value. It happens whether or not the dimension has an engine.
 *
 * <p><b>Persistence</b> (architecture §4.5). The dimension is the {@link AtmosPersistence.Store}
 * of its level: a chunk saves {@link DimensionPipeline#recordFor its record}, built from the
 * published table, and a loaded chunk's saved record goes to the pipeline. At server stop the
 * worker is abandoned, never awaited; queued additions are saved with their chunk, or with the
 * dimension ({@link DimensionData}) if their chunk isn't loaded, and queued removals complete with
 * nothing moved (DATA-011). Chunks whose saved atmosphere changed are marked for saving at every
 * apply. Nothing here forces a chunk to load or stay loaded (GEO-034).
 *
 * <p>Server thread only, except {@link #published()}.
 */
public final class DimensionAtmos {
    /** Who a pause caused by an exception inside the engine is by (NFR-014). */
    public static final String ENGINE_FAULT = "zas:engine";

    private static final Logger LOGGER = LogUtils.getLogger();

    private final ServerLevel level;
    private final Executor workers;
    private volatile DimensionPipeline pipeline;
    private GasRegistry registry = GasRegistry.EMPTY;
    private ResourceLocation[] gasIds = new ResourceLocation[0];
    private GeometryTable geometry;
    private long nextAtmosTick = 1;
    private long closedAtGameTick = Long.MIN_VALUE;
    /** How many batches have closed: the number of the one in flight, if any. */
    private long closedBatches;

    /**
     * What waits for each queued operation, by sequence number, or by a negative number of its own in a
     * dimension with no engine.
     */
    private final Map<Long, Waiter<?>> waiting = new TreeMap<>();

    private long nextExcludedSeq = -1;
    private List<Long> excludedInFlight = List.of();
    private boolean excludedClosed;
    private final List<Long> excludedQueue = new ArrayList<>();

    // Persistence.
    private boolean stopping;
    private final Set<Long> withData = new HashSet<>();
    private final Set<Long> simulatedUnloaded = ConcurrentHashMap.newKeySet();
    /** What each simulated-unloaded chunk saved at its unload, which its saves keep writing. */
    private final Map<Long, byte[]> simulatedSaved = new ConcurrentHashMap<>();
    // The record an unloading chunk just saved and the pipeline that built it, kept until that
    // pipeline's own unload of the chunk takes it (AtmosPersistence's unload listener runs first).
    // unloadingPipeline is null when there is none.
    private DimensionPipeline unloadingPipeline;
    private long unloadingChunk;
    private ChunkRecord unloadingRecord;

    private final AtmosPersistence.Store store = new AtmosPersistence.Store() {
        @Override
        public byte[] save(long chunk) {
            if (simulatedUnloaded.contains(chunk)) {
                // An unloaded chunk is never saved again; its data stays what it saved at unload.
                byte[] saved = simulatedSaved.get(chunk);
                return saved == null ? null : saved.clone();
            }
            DimensionPipeline p = pipeline;
            return p == null ? null : encode(chunk, p.recordFor(chunk, stopping), new long[0]);
        }

        @Override
        public byte[] unloading(long chunk) {
            DimensionPipeline p = pipeline;
            if (p == null) {
                return null;
            }
            long[] unseen = unseenChanges(chunk);
            ChunkRecord record = p.recordFor(chunk, stopping);
            // The pipeline's unload, a moment later, takes this record rather than building it again.
            unloadingPipeline = p;
            unloadingChunk = chunk;
            unloadingRecord = record;
            return encode(chunk, record, unseen);
        }

        @Override
        public boolean hadData(long chunk) {
            return withData.remove(chunk);
        }
    };

    // Statistics for commands and the profiler (OPS-004).
    private final AtmosProfiler profiler = new AtmosProfiler();
    private long lastCloseNanos;
    private long lastApplyNanos;
    private long applyWaits;
    private long rejectedComponents;
    private boolean lastApplyOnServerThread;
    private ConservationReport lastConservation;

    // On-demand invariant checks (OPS-010): asked for, then carried by the next batch.
    private final List<CompletableFuture<ConservationReport>> checkRequests = new ArrayList<>();
    private final List<CompletableFuture<ConservationReport>> checksInFlight = new ArrayList<>();

    /** A queued gas mutation. */
    private record Pending(
            CompletableFuture<MutationResult> future,
            boolean add,
            BlockPos pos,
            int sub,
            GasParcel offered,
            Map<ResourceLocation, Double> wanted,
            SourceId source) {}

    /**
     * What waits for a queued operation, whatever its kind, and the three ways its future completes:
     * its outcome is applied, the server stops first, or it fails.
     *
     * @param future the caller's
     * @param answer what the operation's outcome says
     * @param stopped what it says if the server stops before the operation is applied, or null if it is
     *     cancelled then, its gas saved
     * @param mutation the gas mutation it is, or null
     */
    private record Waiter<T>(
            CompletableFuture<T> future, Function<OpOutcome, T> answer, Supplier<T> stopped, Pending mutation) {
        void applied(OpOutcome o) {
            future.complete(answer.apply(o));
        }

        void stop() {
            if (stopped != null) {
                future.complete(stopped.get());
            } else {
                fail(new CancellationException("server stopping; the gas is saved and added after the restart"));
            }
        }

        void fail(Throwable why) {
            future.completeExceptionally(why);
        }
    }

    /** The gases an addition named that the registry lacks, each logged once (CORE-016). */
    private final Set<ResourceLocation> unknownGases = new HashSet<>();

    private final IgnitionWhoomps whoomps = new IgnitionWhoomps();
    /**
     * The boxes put out (API-057) while a batch was in flight, with the number of that batch: a gas
     * fire it asks for in one isn't placed, since it didn't see the spray. Cleared at each apply.
     */
    private final List<Sprayed> extinguished = new ArrayList<>();

    private record Sprayed(BoundingBox box, long batch) {}

    // Moves (API-065, DATA-020).
    /** The outcome of a step of a move whose engine went before the step was applied. */
    private static final Relocation.Outcome MOVE_ENDED =
            new Relocation.Outcome(0, Relocation.Status.ENDED, new long[0], new long[0], List.of(), 0, -1);
    /** What waits for each queued step of a move, by sequence number. */
    private final Map<Long, Consumer<Relocation.Outcome>> relocationWaiters = new TreeMap<>();
    /** The zones arriving here, by their number in {@link DimensionData}: kept until they arrive. */
    private final Map<Long, PendingArrival> arrivals = new TreeMap<>();
    /** Whether {@link #arrivals} holds what {@link DimensionData} saved, after a restart. */
    private boolean arrivalsRead;
    /** The queued arrivals of the current engine: sequence number to arrival number. */
    private final Map<Long, Long> arrivalSeqs = new TreeMap<>();
    /** What waits for each arrival, by its number, as {@link #queueArrival} tells it. This session only. */
    private final Map<Long, LongConsumer> arrivalWaiters = new HashMap<>();
    /** Chunks zones are arriving in, with how many marks each has: they read as settling. Any thread. */
    private final Map<Long, Integer> arriving = new ConcurrentHashMap<>();
    /** The zones that arrived in the result being applied, by their id here. */
    private final Map<Long, PendingArrival> arrivedNow = new HashMap<>();

    DimensionAtmos(ServerLevel level, Executor workers) {
        this.level = level;
        this.workers = workers;
        AtmosPersistence.attach(level, store);
    }

    public ServerLevel level() {
        return level;
    }

    public ResourceKey<Level> dimension() {
        return level.dimension();
    }

    /** The published zone table, or null while the dimension has no engine. Any thread (API-046). */
    public AtmosSnapshot published() {
        DimensionPipeline p = pipeline;
        return p == null ? null : p.published();
    }

    /** The gas registry the published table's moles are indexed by. Any thread. */
    public GasRegistry registry() {
        return registry;
    }

    /** The gas id of each registry index. Any thread. */
    ResourceLocation gasId(int index) {
        return gasIds[index];
    }

    /** The pipeline, or null if the dimension is excluded or not started. */
    public DimensionPipeline pipeline() {
        return pipeline;
    }

    /**
     * Whether the dimension has an engine that threw and hasn't been replaced (NFR-014): see the
     * class comment. The dimension is paused meanwhile.
     */
    public boolean isFaulted() {
        DimensionPipeline p = pipeline;
        return p != null && p.scheduler().isFaulted();
    }

    /**
     * Pauses this dimension's simulation from the next atmos tick, without a restart (OPS-005):
     * every zone then behaves as a paused zone (GEO-030, GEO-035 to GEO-038), no zone forms, and the
     * pause lasts through restarts until {@link #resumeSimulation}. Assumes nothing about who asks:
     * an operator's command and code that has to stop the dimension both come here. Server thread.
     *
     * @param why who or what is pausing it, and why
     * @return false if it was already paused, in which case the first pause and its reason stay
     */
    public boolean pauseSimulation(DimensionPause why) {
        DimensionData data = DimensionData.of(level);
        if (data.pause() != null) {
            return false;
        }
        data.setPause(why);
        LOGGER.info("The atmosphere of {} is paused by {}: {}", dimension().location(), why.by(), why.reason());
        return true;
    }

    /**
     * Ends the {@linkplain #pauseSimulation pause}, from the next atmos tick: zones carry on from
     * their last-known state, and block changes held meanwhile apply (GEO-033, GEO-037). An engine
     * that threw while paused is replaced now (NFR-014). Server thread.
     *
     * @return false if it wasn't paused
     */
    public boolean resumeSimulation() {
        DimensionData data = DimensionData.of(level);
        if (data.pause() == null) {
            return false;
        }
        data.setPause(null);
        LOGGER.info("The atmosphere of {} resumes", dimension().location());
        if (isFaulted()) {
            ensureEngine();
        }
        return true;
    }

    /** Why this dimension's simulation is paused, or null if it isn't (OPS-005). Server thread. */
    public DimensionPause simulationPause() {
        return DimensionData.of(level).pause();
    }

    public boolean isInFlight() {
        DimensionPipeline p = pipeline;
        return (p != null && p.isInFlight()) || excludedClosed;
    }

    /** The name of the worker thread that ran the last atmos tick (CORE-045). */
    public String lastWorkerThread() {
        return profiler.workerThread();
    }

    /** The timings of the last atmos ticks (OPS-004). Server thread. */
    public AtmosProfiler profiler() {
        return profiler;
    }

    /** Whether the last result was applied on the server thread (CORE-069). */
    public boolean lastApplyOnServerThread() {
        return lastApplyOnServerThread;
    }

    /** The invariant checker's last report, or null if it hasn't run (CORE-073). */
    public ConservationReport lastConservation() {
        return lastConservation;
    }

    public long lastCloseNanos() {
        return lastCloseNanos;
    }

    public long lastApplyNanos() {
        return lastApplyNanos;
    }

    /** How many applies had to wait for the worker. */
    public long applyWaits() {
        return applyWaits;
    }

    /** How many exchange components have been rejected as stale (CORE-070). */
    public long rejectedComponents() {
        return rejectedComponents;
    }

    /** How many mutations wait for their atmos tick. */
    public int pendingMutations() {
        int n = 0;
        for (Waiter<?> w : waiting.values()) {
            if (w.mutation() != null) {
                n++;
            }
        }
        return n;
    }

    // ---- Mutations ----------------------------------------------------------------

    CompletableFuture<MutationResult> add(BlockPos pos, int sub, GasParcel gas, SourceId source) {
        // CORE-055: an API call may form a zone in an enclosed, unzoned area, under either preset.
        return add(pos, sub, gas, source, LedgerCategory.API, ZoneTrigger.API_CALLS.active());
    }

    /** An addition recorded under {@code category}, which forms a zone only if {@code triggers}. */
    CompletableFuture<MutationResult> add(
            BlockPos pos, int sub, GasParcel gas, SourceId source, LedgerCategory category, boolean triggers) {
        CompletableFuture<MutationResult> future = new CompletableFuture<>();
        Pending p = new Pending(future, true, pos.immutable(), sub, gas, Map.of(), source);
        queue(p, gas.moles(), gas.temperature(), category, triggers);
        return future;
    }

    CompletableFuture<MutationResult> remove(
            BlockPos pos, int sub, Map<ResourceLocation, Double> moles, SourceId source) {
        return remove(pos, sub, moles, source, LedgerCategory.API, ZoneTrigger.API_CALLS.active());
    }

    /** A removal recorded under {@code category}, which forms a zone only if {@code triggers}. */
    CompletableFuture<MutationResult> remove(
            BlockPos pos,
            int sub,
            Map<ResourceLocation, Double> moles,
            SourceId source,
            LedgerCategory category,
            boolean triggers) {
        CompletableFuture<MutationResult> future = new CompletableFuture<>();
        Pending p = new Pending(future, false, pos.immutable(), sub, GasParcel.EMPTY, moles, source);
        queue(p, moles, 0, category, triggers);
        return future;
    }

    private void queue(
            Pending p,
            Map<ResourceLocation, Double> moles,
            double temperature,
            LedgerCategory category,
            boolean triggers) {
        if (refused(p.future())) {
            return;
        }
        ensureEngine();
        DimensionPipeline pl = pipeline;
        if (pl == null) {
            long seq = nextExcludedSeq--;
            waiting.put(seq, waiter(p));
            excludedQueue.add(seq);
            return;
        }
        double[] amounts = new double[registry.size()];
        moles.forEach((gas, n) -> {
            int index = registry.indexOf(gas.toString());
            if (index >= 0) {
                amounts[index] = n;
            } else if (p.add() && n > 0 && unknownGases.add(gas)) {
                AtmosPersistence.warnDroppedGas(
                        dimension(),
                        gas.toString(),
                        n,
                        "added at " + p.pos().toShortString() + " by " + p.source()
                                + "; further additions of it aren't logged");
            }
        });
        long block = p.pos().asLong();
        String source = p.source().toString();
        long seq = p.add()
                ? pl.add(block, p.sub(), amounts, temperature, category, triggers, source)
                : pl.remove(block, p.sub(), amounts, category, triggers, source);
        waiting.put(seq, waiter(p));
    }

    /** What waits for a gas mutation: at a stop an addition's gas is saved, and a removal moved nothing. */
    private Waiter<MutationResult> waiter(Pending p) {
        return new Waiter<>(
                p.future(),
                o -> new MutationResult(outcome(o.outcome()), parcel(o.moved(), o.temperature())),
                p.add() ? null : () -> new MutationResult(MutationOutcome.PAUSED, GasParcel.EMPTY),
                p);
    }

    /** Fails an operation's future if none can be queued, since the engine has failed or the dimension stopped. */
    private boolean refused(CompletableFuture<?> future) {
        if (!stopping && !isFaulted()) {
            return false;
        }
        future.completeExceptionally(refusal());
        return true;
    }

    private IllegalStateException refusal() {
        return new IllegalStateException("the atmosphere of " + dimension().location()
                + (stopping ? " has stopped" : " is paused after an error"));
    }

    /**
     * Queues a pin of the zone at sub-cell {@code sub} of a position, or with -1 its largest cell,
     * under {@code owner} (API-017, API-050). In an excluded dimension there are no zones, so it
     * completes at once as open.
     */
    CompletableFuture<PinResult> pin(BlockPos pos, int sub, SourceId owner) {
        CompletableFuture<PinResult> future = new CompletableFuture<>();
        if (refused(future)) {
            return future;
        }
        ensureEngine();
        DimensionData.of(level).keepPins(owner.toString());
        DimensionPipeline pl = pipeline;
        if (pl == null) {
            future.complete(PinResult.none(PinOutcome.OPEN));
            return future;
        }
        // At a stop, a pin not yet applied pinned nothing.
        waiting.put(
                pl.pin(pos.asLong(), sub, owner.toString()),
                new Waiter<>(future, DimensionAtmos::pinResult, () -> PinResult.none(PinOutcome.UNRESOLVED), null));
        return future;
    }

    private static PinResult pinResult(OpOutcome o) {
        return switch (o.outcome()) {
            case ZONE -> PinResult.pinned(new ZoneId(o.zoneId()));
            case AMBIENT -> PinResult.none(PinOutcome.OPEN);
            case UNRESOLVED -> PinResult.none(PinOutcome.UNRESOLVED);
        };
    }

    /** Queues the removal of an owner's pins from every zone of the dimension (API-017). */
    CompletableFuture<Void> unpin(SourceId owner) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        if (refused(future)) {
            return future;
        }
        ensureEngine();
        DimensionData.of(level).releasePins(owner.toString());
        DimensionPipeline pl = pipeline;
        if (pl == null) {
            future.complete(null);
            return future;
        }
        // At a stop it is done once the zones load, since its owner is recorded as released (API-017).
        waiting.put(pl.unpin(owner.toString()), new Waiter<>(future, o -> null, () -> null, null));
        return future;
    }

    /**
     * Queues an addition ({@code add}) or removal of heat at sub-cell {@code sub} of a position, or
     * with -1 its largest cell (API-013). It forms a zone in an enclosed, unzoned area as a gas
     * mutation through the API does (CORE-055). In an excluded dimension, which is all open air,
     * the ambient takes or supplies it all at once (ENV-007, HEAT-010).
     */
    CompletableFuture<HeatResult> heat(BlockPos pos, int sub, boolean add, double joules, SourceId source) {
        // CORE-055: an API call may form a zone in an enclosed, unzoned area, under either preset.
        return heat(pos, sub, add, joules, source, ZoneTrigger.API_CALLS.active());
    }

    /** A change of heat that forms a zone only if {@code triggers}. */
    CompletableFuture<HeatResult> heat(
            BlockPos pos, int sub, boolean add, double joules, SourceId source, boolean triggers) {
        CompletableFuture<HeatResult> future = new CompletableFuture<>();
        if (refused(future)) {
            return future;
        }
        ensureEngine();
        DimensionPipeline pl = pipeline;
        if (pl == null) {
            future.complete(new HeatResult(
                    MutationOutcome.AMBIENT,
                    joules,
                    Ambients.ambient(level.dimension()).temperature()));
            return future;
        }
        long seq = pl.heat(pos.asLong(), sub, add, joules, triggers, source.toString());
        // Heat isn't saved (API-013): at a stop, a heat mutation not yet applied moved nothing.
        waiting.put(
                seq,
                new Waiter<>(
                        future,
                        DimensionAtmos::heatResult,
                        () -> new HeatResult(MutationOutcome.PAUSED, 0, Double.NaN),
                        null));
        return future;
    }

    private static HeatResult heatResult(OpOutcome o) {
        // A paused region with no zone has no temperature to report.
        boolean known = o.outcome() != OpOutcome.Outcome.UNRESOLVED || o.zoneId() != 0;
        return new HeatResult(outcome(o.outcome()), o.energy(), known ? o.temperature() : Double.NaN);
    }

    /**
     * Queues an ignition at a position for the next atmos tick (FIRE-014): a flammable zone in the
     * position's cell or a neighbouring one starts burning there, as a hotspot. It never forms a
     * zone. In an excluded dimension there are no zones, so it completes at once as open.
     */
    public CompletableFuture<Ignited> ignite(BlockPos pos, SourceId source) {
        CompletableFuture<Ignited> future = new CompletableFuture<>();
        if (refused(future)) {
            return future;
        }
        ensureEngine();
        DimensionPipeline pl = pipeline;
        if (pl == null) {
            future.complete(Ignited.OPEN);
            return future;
        }
        // Nor is an ignition saved: at a stop, one not yet applied lit nothing.
        waiting.put(
                pl.ignite(pos.asLong(), source.toString()),
                new Waiter<>(
                        future,
                        DimensionAtmos::ignited,
                        () -> new Ignited(OpOutcome.IgnitionStatus.PAUSED, null, 0),
                        null));
        return future;
    }

    /**
     * Queues a reset to the ambient of the zone at sub-cell {@code sub} of a position (OPS-013): its
     * cells revert to unzoned, and its gas is removed and attributed to {@code source}. The result
     * says {@link MutationOutcome#ZONE} with the gas removed, {@link MutationOutcome#PAUSED} if the
     * zone was paused and is left as it was, or {@link MutationOutcome#AMBIENT} if no zone is there
     * any more. In an excluded dimension there are no zones, so it completes at once.
     */
    public CompletableFuture<MutationResult> reset(BlockPos pos, int sub, SourceId source) {
        CompletableFuture<MutationResult> future = new CompletableFuture<>();
        if (refused(future)) {
            return future;
        }
        ensureEngine();
        DimensionPipeline pl = pipeline;
        if (pl == null) {
            future.complete(new MutationResult(MutationOutcome.AMBIENT, GasParcel.EMPTY));
            return future;
        }
        Pending p = new Pending(future, false, pos.immutable(), sub, GasParcel.EMPTY, Map.of(), source);
        waiting.put(pl.reset(pos.asLong(), sub, source.toString()), waiter(p));
        return future;
    }

    /**
     * Puts out every fire block in a box, now (API-057). A gas fire the batch in flight asks for in
     * the box isn't placed. Server thread.
     *
     * @return how many fire blocks were removed
     */
    public int extinguish(BlockPos from, BlockPos to) {
        if (isInFlight()) {
            extinguished.add(new Sprayed(BoundingBox.fromCorners(from, to), closedBatches));
        }
        return FireIntents.extinguish(level, from, to, this::isChunkLoaded, block -> {});
    }

    /** The hotspots of the last applied atmos tick; none while the dimension has no engine. Any thread (API-055). */
    public HotspotTable hotspots() {
        DimensionPipeline p = pipeline;
        return p == null ? HotspotTable.EMPTY : p.hotspots();
    }

    // ---- Lifecycle ------------------------------------------------------------------

    void chunkLoaded(long chunk) {
        DimensionPipeline p = pipeline;
        unloadingPipeline = null;
        unloadingRecord = null;
        if (p != null && !stopping) {
            byte[] saved = AtmosPersistence.take(level, chunk);
            if (saved != null) {
                deliver(chunk, saved);
            } else {
                p.chunkLoaded(chunk);
            }
        }
    }

    void chunkUnloaded(long chunk) {
        DimensionPipeline p = pipeline;
        if (p != null && !stopping) {
            unloaded(p, chunk);
        } else {
            unloadingPipeline = null;
            unloadingRecord = null;
        }
    }

    /** The pipeline's unload of a chunk, from the record its save just built if it has one. */
    private void unloaded(DimensionPipeline p, long chunk) {
        boolean saved = unloadingPipeline == p && unloadingChunk == chunk;
        ChunkRecord record = unloadingRecord;
        unloadingPipeline = null;
        unloadingRecord = null;
        if (saved) {
            p.chunkUnloaded(chunk, record);
        } else {
            p.chunkUnloaded(chunk);
        }
    }

    /**
     * Hands a loaded chunk's saved bytes to the pipeline, decoded; corrupt bytes reset it
     * (DATA-004). The pins of owners that unpinned since are taken off (API-017).
     */
    private void deliver(long chunk, byte[] saved) {
        ChunkRecord record = decode(saved, chunk);
        if (record != null) {
            ChunkRecord kept = record.withoutPins(DimensionData.of(level).releasedPins());
            if (kept != record) {
                record = kept;
                markUnsaved(chunk);
            }
        }
        withData.add(chunk);
        pipeline.chunkLoaded(chunk, record);
        if (record != null && !record.queuedAdditions().isEmpty()) {
            markUnsaved(chunk); // they are queued again, so the saved copy must go
        }
    }

    /**
     * Decodes a chunk's saved record. Gas of gases the registry no longer defines is dropped, with a
     * warning naming the gas, the amount and where it was (CORE-013, CORE-016), and the chunk is
     * marked for saving, so the next save writes it without that gas and the warning isn't repeated
     * at every load.
     */
    private ChunkRecord decode(byte[] saved, long chunk) {
        try {
            boolean[] dropped = {false};
            ChunkRecord record = ChunkRecordCodec.decode(saved, chunk, registry, message -> {
                dropped[0] = true;
                AtmosPersistence.warnDroppedGas(dimension(), message);
            });
            if (dropped[0]) {
                markUnsaved(chunk);
            }
            return record;
        } catch (ChunkRecordCodec.CorruptRecordException | RuntimeException e) {
            AtmosPersistence.warnCorrupt(dimension(), chunk, e.getMessage());
            return null;
        }
    }

    /**
     * What a chunk saves, encoded: its record from the pipeline, or null, with extra held positions;
     * null if nothing (DATA-002).
     */
    private byte[] encode(long chunk, ChunkRecord r, long[] extraHeld) {
        if (extraHeld.length > 0) {
            ChunkRecord base = r != null ? r : ChunkRecord.empty(chunk);
            long[] held = Arrays.copyOf(base.heldBlocks(), base.heldBlocks().length + extraHeld.length);
            System.arraycopy(extraHeld, 0, held, base.heldBlocks().length, extraHeld.length);
            r = new ChunkRecord(chunk, base.zones(), held, base.queuedAdditions());
        }
        return r == null ? null : ChunkRecordCodec.encode(r, registry);
    }

    /**
     * The changed positions of an unloading chunk the worker hasn't seen, in sections it mirrors:
     * they are saved as held changes (DATA-010), since the change tracker forgets them at unload.
     */
    private long[] unseenChanges(long chunk) {
        DimensionPipeline p = pipeline;
        if (p == null) {
            return new long[0];
        }
        int x = SectionKeys.chunkX(chunk) * 16;
        int z = SectionKeys.chunkZ(chunk) * 16;
        BoundingBox box =
                new BoundingBox(x, level.getMinBuildHeight(), z, x + 15, level.getMaxBuildHeight() - 1, z + 15);
        List<Long> out = new ArrayList<>();
        for (DirtySection d : ChangeTracker.drainWithin(level, box)) {
            if (!p.mirrors(d.key())) {
                continue;
            }
            d.forEachIndex(i -> out.add(SectionKeys.block(
                    d.sectionX() * 16 + (i & 15), d.sectionY() * 16 + (i >> 8), d.sectionZ() * 16 + ((i >> 4) & 15))));
        }
        long[] blocks = new long[out.size()];
        for (int i = 0; i < blocks.length; i++) {
            blocks[i] = out.get(i);
        }
        return blocks;
    }

    private void markUnsaved(long chunk) {
        LevelChunk c = level.getChunkSource().getChunkNow(SectionKeys.chunkX(chunk), SectionKeys.chunkZ(chunk));
        if (c != null) {
            c.setUnsaved(true);
        }
    }

    /**
     * Whether a loaded chunk's saved zones haven't reached the published table yet (API-010): its
     * record waits for the next batch or for that batch's result, or, before the engine exists,
     * its saved bytes wait to be read. Its cells then look unzoned without being so. Any thread.
     */
    public boolean isSettling(long chunk) {
        if (arriving.containsKey(chunk)) {
            return true; // a move is bringing zones here (API-065)
        }
        DimensionPipeline p = pipeline;
        if (p != null) {
            return p.isSettling(chunk);
        }
        return !Ambients.isExcluded(level.dimension()) && AtmosPersistence.hasUntaken(level, chunk);
    }

    /** Whether a chunk is loaded, as the atmosphere sees it. Any thread. */
    public boolean isChunkLoaded(long chunk) {
        return !simulatedUnloaded.contains(chunk) && AtmosPersistence.isLoaded(dimension(), chunk);
    }

    // ---- Moves (API-065) ------------------------------------------------------------

    /**
     * Queues the start of a move, with what waits for its outcome; or returns -1 if the dimension has
     * no engine, as an excluded one, in which case nothing is queued and there are no zones to carry.
     *
     * @throws IllegalStateException if the dimension's atmosphere has failed or stopped
     */
    long beginRelocation(
            long ticket,
            BoundingBox box,
            @Nullable Relocation.Blocks moving,
            int maxCells,
            Consumer<Relocation.Outcome> then) {
        if (stopping || isFaulted()) {
            throw refusal();
        }
        ensureEngine();
        DimensionPipeline pl = pipeline;
        if (pl == null) {
            return -1;
        }
        long seq = pl.beginRelocation(
                ticket,
                new Relocation.Box(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ()),
                moving,
                maxCells);
        relocationWaiters.put(seq, then);
        return seq;
    }

    /** Queues the end of a move; -1 if the dimension has no engine. An engine that failed ended its moves. */
    long completeRelocation(long ticket, Relocation.Transform transform, Consumer<Relocation.Outcome> then) {
        DimensionPipeline pl = pipeline;
        if (pl == null) {
            return -1;
        }
        if (isFaulted()) {
            then.accept(MOVE_ENDED);
            return 0;
        }
        long seq = pl.completeRelocation(ticket, transform);
        relocationWaiters.put(seq, then);
        return seq;
    }

    /** Queues the cancelling of a move, as {@link #completeRelocation} queues its end. */
    long cancelRelocation(long ticket, Consumer<Relocation.Outcome> then) {
        DimensionPipeline pl = pipeline;
        if (pl == null) {
            return -1;
        }
        if (isFaulted()) {
            then.accept(MOVE_ENDED);
            return 0;
        }
        long seq = pl.cancelRelocation(ticket);
        relocationWaiters.put(seq, then);
        return seq;
    }

    /** Marks chunks as settling while a move brings zones into them (API-065). */
    void expectArrival(long[] chunks) {
        for (long c : chunks) {
            arriving.merge(c, 1, Integer::sum);
        }
    }

    /** Takes off one {@link #expectArrival} mark of each chunk. */
    void arrived(long[] chunks) {
        for (long c : chunks) {
            arriving.computeIfPresent(c, (k, n) -> n > 1 ? n - 1 : null);
        }
    }

    /** The gas ids of this dimension's registry, for a departure's moles. */
    Map<String, Double> molesById(double[] moles) {
        Map<String, Double> out = new TreeMap<>();
        for (int i = 0; i < moles.length && i < gasIds.length; i++) {
            if (moles[i] > 0) {
                out.put(gasIds[i].toString(), moles[i]);
            }
        }
        return out;
    }

    /**
     * Brings a zone here (API-065, DATA-020): it is kept in the dimension's data until it has arrived,
     * so a save in between holds it, and its chunks read as settling. {@code then} gets its id here
     * once it has, or 0 if none of its cells could be had and its gas was added as gas is. In a
     * dimension excluded from simulation its gas joins the open air at once, and {@code then} gets 0.
     * In one that has stopped or failed {@code then} gets -1: the zone arrives when it starts again.
     */
    void queueArrival(PendingArrival arrival, LongConsumer then) {
        if (Ambients.isExcluded(level.dimension())) {
            then.accept(0);
            return;
        }
        readArrivals();
        DimensionData data = DimensionData.of(level);
        PendingArrival a = arrival.withKey(data.nextArrivalKey());
        data.putArrival(a.key(), a.toTag());
        arrivals.put(a.key(), a);
        expectArrival(a.chunks());
        if (stopping || isFaulted()) {
            then.accept(-1);
            return;
        }
        arrivalWaiters.put(a.key(), then);
        ensureEngine();
        if (pipeline != null && !arrivalSeqs.containsValue(a.key())) {
            submitArrival(a);
        }
    }

    /** Reads the arrivals the dimension saved, once per session (DATA-020). */
    private void readArrivals() {
        if (arrivalsRead) {
            return;
        }
        arrivalsRead = true;
        for (Map.Entry<Long, CompoundTag> e : DimensionData.of(level).arrivals().entrySet()) {
            try {
                PendingArrival a = PendingArrival.fromTag(e.getValue()).withKey(e.getKey());
                arrivals.put(a.key(), a);
                expectArrival(a.chunks());
            } catch (RuntimeException ex) {
                LOGGER.warn(
                        "A zone arriving in {} couldn't be read, and is dropped: {}",
                        dimension().location(),
                        ex.toString());
                DimensionData.of(level).removeArrival(e.getKey());
            }
        }
    }

    /** Queues an arrival on the current engine. */
    private void submitArrival(PendingArrival a) {
        double[] moles = new double[registry.size()];
        a.moles().forEach((gas, n) -> {
            int index = registry.indexOf(gas);
            if (index >= 0) {
                moles[index] = n;
            } else if (n > 0) {
                AtmosPersistence.warnDroppedGas(
                        dimension(),
                        gas,
                        n,
                        "held by a zone moved by " + a.mover() + ", arriving at "
                                + BlockPos.of(a.blocks()[0]).toShortString());
            }
        });
        long seq = pipeline.arrive(
                a.keepId(), a.fromId(), a.blocks(), a.hints(), moles, a.temperature(), a.pins(), a.breached());
        arrivalSeqs.put(seq, a.key());
    }

    /** Queues every arrival on a new engine. */
    private void submitArrivals() {
        readArrivals();
        arrivalSeqs.clear();
        for (PendingArrival a : arrivals.values()) {
            submitArrival(a);
        }
    }

    /** Drops every arrival, as the zones here are dropped. */
    private void dropArrivals() {
        for (PendingArrival a : arrivals.values()) {
            DimensionData.of(level).removeArrival(a.key());
            arrived(a.chunks());
        }
        arrivals.clear();
        arrivalSeqs.clear();
    }

    /** What the result being applied did to moves: departures, arrivals and the rest. */
    private void applyRelocations(List<Relocation.Outcome> outcomes) {
        arrivedNow.clear();
        for (Relocation.Outcome o : outcomes) {
            Long key = arrivalSeqs.remove(o.seq());
            if (key != null) {
                arrivalApplied(key, o);
                continue;
            }
            Consumer<Relocation.Outcome> then = relocationWaiters.remove(o.seq());
            if (then != null) {
                then.accept(o);
            }
        }
    }

    private void arrivalApplied(long key, Relocation.Outcome o) {
        PendingArrival a = arrivals.remove(key);
        if (a == null) {
            return;
        }
        DimensionData.of(level).removeArrival(key);
        arrived(a.chunks());
        long zone = 0;
        if (o.status() == Relocation.Status.ARRIVED) {
            zone = o.arrivedId();
            arrivedNow.put(zone, a);
        } else {
            // No cell of it could be had here: its gas is added where its first cell would be.
            Map<ResourceLocation, Double> moles = new TreeMap<>();
            a.moles().forEach((gas, n) -> moles.put(ResourceLocation.parse(gas), n));
            add(
                    BlockPos.of(a.blocks()[0]),
                    -1,
                    new GasParcel(moles, a.temperature()),
                    new SourceId(ResourceLocation.parse(a.mover())),
                    LedgerCategory.API,
                    true);
        }
        LongConsumer then = arrivalWaiters.remove(key);
        if (then != null) {
            then.accept(zone);
        }
    }

    /**
     * Takes what waits for this engine's steps of moves, as after a rebuild or a stop: they never
     * apply. Arrivals stay, to be queued again.
     */
    private List<Consumer<Relocation.Outcome>> takeRelocationWaiters() {
        List<Consumer<Relocation.Outcome>> out = new ArrayList<>(relocationWaiters.values());
        relocationWaiters.clear();
        return out;
    }

    /** Whether this dimension has an engine to carry zones. */
    boolean simulates() {
        ensureEngine();
        return pipeline != null;
    }

    // ---- Simulated unloads and restarts, for GameTests -------------------------------------

    /**
     * What a chunk writes if it is saved now, as {@link AtmosPersistence#TAG} would hold it, or
     * null. A chunk unloaded with {@link #simulateUnload} writes what it saved at its unload, as a
     * really unloaded chunk keeps its data. For GameTests. Server thread.
     */
    public byte[] simulateSave(ChunkPos pos) {
        return store.save(pos.toLong());
    }

    /** What a chunk writes in the final save after {@link #stop}. Server thread. */
    byte[] finalSave(long chunk) {
        return store.save(chunk);
    }

    /** Stops saving through this dimension. */
    void detach() {
        AtmosPersistence.detach(level, store);
    }

    /** Creates the engine now if the dimension simulates and has none. Server thread. */
    void start() {
        ensureEngine();
    }

    /**
     * Treats a loaded chunk as unloaded, without touching it: it saves as it would at unload and
     * stops being captured, and the engine pauses its zones. For GameTests, which can't unload a
     * chunk on demand and must not force chunks (GEO-034). Server thread.
     *
     * @return the bytes the chunk saved, as {@link AtmosPersistence#TAG} would hold them, or null
     */
    public byte[] simulateUnload(ChunkPos pos) {
        long chunk = pos.toLong();
        byte[] saved = store.unloading(chunk);
        withData.remove(chunk);
        simulatedUnloaded.add(chunk);
        if (saved != null) {
            simulatedSaved.put(chunk, saved.clone());
        }
        DimensionPipeline p = pipeline;
        if (p != null) {
            unloaded(p, chunk);
        }
        return saved;
    }

    /**
     * Ends a {@link #simulateUnload}: the chunk loads again with the given saved bytes (null for
     * none), which are decoded as a real load would decode them. Server thread.
     */
    public void simulateLoad(ChunkPos pos, byte[] saved) {
        long chunk = pos.toLong();
        simulatedUnloaded.remove(chunk);
        simulatedSaved.remove(chunk);
        ChangeTracker.markReloaded(level, pos);
        DimensionPipeline p = pipeline;
        if (p == null) {
            return;
        }
        if (saved != null) {
            deliver(chunk, saved);
        } else {
            p.chunkLoaded(chunk);
        }
    }

    /**
     * Creates the engine if the dimension isn't excluded and has none; drops it if the dimension
     * became excluded, and rebuilds it from the loaded chunks' records if any block state's geometry
     * changed ({@link #rebuild}).
     */
    private void ensureEngine() {
        if (stopping) {
            return;
        }
        boolean excluded = Ambients.isExcluded(level.dimension());
        if (excluded) {
            if (pipeline != null) {
                LOGGER.warn(
                        "{} is now excluded from simulation; its zones are dropped",
                        dimension().location());
                retire("the dimension is now excluded from simulation");
            }
            return;
        }
        GeometryTable table = Geometries.tableIfReady();
        if (table == null) {
            return; // keep the current engine until the rebuilt table is ready
        }
        if (pipeline != null && table != geometry) {
            if (table.sameGeometry(geometry)) {
                geometry = table;
            } else if (!pipeline.isInFlight()) {
                LOGGER.warn(
                        "Gas geometry changed; the zones of {} are rebuilt from the loaded chunks' saved"
                                + " atmosphere and their surfaces classified again",
                        dimension().location());
                rebuild(table);
            }
        }
        if (pipeline != null && pipeline.scheduler().isFaulted() && simulationPause() == null) {
            replaceFaulted(table); // it threw while paused, and the dimension has now resumed
        }
        if (pipeline == null) {
            create(table);
        }
    }

    /**
     * Replaces the engine after a geometry change or a fault, as a restart would
     * (architecture §4.5, O-10): each loaded chunk's record is built from the published table,
     * exactly what a save would write, and goes to a new engine with the new palette through the
     * path of a chunk load; the zones rebuilt from those records classify their surfaces again with
     * the new geometry. Unloaded chunks keep what they saved, and zones across them wait for them
     * to load. The operations still outstanding are queued again on the new engine, their futures
     * kept, so no gas is lost. Only between batches, so no result is in flight; the old worker is
     * abandoned, never awaited.
     */
    private void rebuild(GeometryTable table) {
        DimensionPipeline old = pipeline;
        GasRegistry oldRegistry = registry;
        Map<Long, byte[]> records = new TreeMap<>();
        for (long chunk : old.recordChunks()) {
            if (!isChunkLoaded(chunk)) {
                continue; // it saved its record at unload, and keeps it
            }
            ChunkRecord r = old.recordFor(chunk, false);
            if (r != null) {
                // Through the byte format, so the new engine reads it as after a restart, under
                // the gas registry it is created with.
                records.put(chunk, ChunkRecordCodec.encode(r, oldRegistry));
            }
        }
        List<GasOp> carried = old.outstanding();
        List<Consumer<Relocation.Outcome>> moves = takeRelocationWaiters();
        DimensionData.of(level).raiseNextZoneId(old.nextZoneId());
        old.scheduler().abandon();
        pipeline = null;
        create(table);
        for (Map.Entry<Long, byte[]> e : records.entrySet()) {
            deliver(e.getKey(), e.getValue());
        }
        Map<Long, Waiter<?>> moved = new TreeMap<>();
        for (GasOp op : carried) {
            Waiter<?> w = waiting.remove(op.seq());
            // Its future failed with a fault, so it isn't run again. An addition is: its gas has
            // left the caller whether or not anyone still waits for the result.
            if (op.kind() != GasOp.Kind.ADD && w == null) {
                continue;
            }
            long seq = pipeline.resubmit(remap(op, oldRegistry));
            if (w != null) {
                moved.put(seq, w);
            }
        }
        // Anything left under the old engine's numbers has no operation to complete it.
        List<Waiter<?>> orphans = new ArrayList<>();
        waiting.entrySet().removeIf(e -> e.getKey() > 0 && orphans.add(e.getValue()));
        waiting.putAll(moved);
        orphans.forEach(w -> w.fail(new CancellationException("the gas geometry changed")));
        // The steps of moves the old engine had are gone with it: its tickets are over, and their
        // zones are in the records it handed over. Arrivals were queued again with create().
        moves.forEach(then -> then.accept(MOVE_ENDED));
    }

    /**
     * An exception inside the engine (D-55, NFR-014): see the class comment. Whatever it left in the
     * engine stops here, since nothing reads that engine again.
     */
    private void engineFailed(DimensionPipeline failed, Throwable fault) {
        failed.scheduler().fail(fault);
        LOGGER.error(
                "The atmosphere of {} failed and is paused, with the state of its last finished atmos tick;"
                        + " /zas resume runs it again",
                dimension().location(),
                fault);
        completeChecks(null);
        boolean paused = pauseSimulation(new DimensionPause(ENGINE_FAULT, "the engine failed: " + fault));
        GeometryTable table = Geometries.tableIfReady();
        if (!paused || table == null || !replaceFaulted(table)) {
            failAll(new IllegalStateException("the atmosphere of " + dimension().location() + " failed", fault));
        }
    }

    /**
     * {@link #rebuild}s a faulted engine. If even that throws the server carries on, with the
     * dimension paused and resuming as the way to try again.
     *
     * @return whether the engine was replaced
     */
    private boolean replaceFaulted(GeometryTable table) {
        try {
            rebuild(table);
            return true;
        } catch (RuntimeException e) {
            LOGGER.error(
                    "The atmosphere of {} couldn't be rebuilt after its engine failed, and stays paused",
                    dimension().location(),
                    e);
            pauseSimulation(new DimensionPause(ENGINE_FAULT, "the engine couldn't be rebuilt: " + e));
            return false;
        }
    }

    /** An operation with its amounts indexed by the current gas registry instead of {@code from}. */
    private GasOp remap(GasOp op, GasRegistry from) {
        if (from == registry
                || op.kind().isPin()
                || op.kind().isHeat()
                || op.kind() == GasOp.Kind.IGNITE
                || op.kind() == GasOp.Kind.RESET) {
            return op;
        }
        double[] moles = new double[registry.size()];
        double[] old = op.moles();
        for (int i = 0; i < old.length && i < from.size(); i++) {
            int index = registry.indexOf(from.definition(i).id());
            if (index >= 0) {
                moles[index] = old[i];
            }
        }
        return new GasOp(
                op.seq(),
                op.kind(),
                op.block(),
                moles,
                op.temperature(),
                op.category(),
                op.triggersZone(),
                op.source(),
                op.sub());
    }

    private void create(GeometryTable table) {
        registry = ServerGasRegistry.current();
        ResourceLocation[] ids = new ResourceLocation[registry.size()];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = ResourceLocation.parse(registry.definition(i).id());
        }
        gasIds = ids;
        geometry = table;
        int minSectionY = level.getMinSection();
        int maxSectionY = level.getMaxSection() - 1;
        Ambient ambient = Ambients.ambient(level.dimension());
        GasConfig config = GasConfig.DEFAULT.withLog(
                message -> LOGGER.warn("[{}] {}", dimension().location(), message));
        DimensionEngine engine = new DimensionEngine(
                registry,
                config,
                EnclosureClassifier.FACTORY,
                table.palette(),
                minSectionY,
                maxSectionY,
                ambient,
                settings(ZasServerConfig.scheduler()));
        engine.setPhaseListener(profiler.listener);
        // Hotspot spread and block ignition draws (§3.5): the same world and dimension burn the same way.
        engine.setSeed(
                level.getSeed() ^ (long) dimension().location().toString().hashCode() * 0x9E3779B97F4A7C15L);
        DimensionData data = DimensionData.of(level);
        engine.reserveZoneIds(data.nextZoneId());
        if (data.reserveZoneIds() && !level.noSave) {
            level.getDataStorage().save(); // before a chunk saves an id past the last ones written
        }
        DimensionPause paused = data.pause();
        if (paused != null) {
            LOGGER.warn(
                    "The atmosphere of {} stays paused, by {}: {}. /zas resume runs it again",
                    dimension().location(),
                    paused.by(),
                    paused.reason());
        }
        DimensionScheduler scheduler =
                new DimensionScheduler(engine, ZasServerConfig.singleThreaded() ? null : workers);
        pipeline = new DimensionPipeline(
                scheduler, new LevelWorld(level, simulatedUnloaded::contains), minSectionY, maxSectionY);
        // Chunks that loaded before the engine existed, then additions saved with the dimension.
        for (Map.Entry<Long, byte[]> e : new TreeMap<>(AtmosPersistence.takeLoaded(level)).entrySet()) {
            deliver(e.getKey(), e.getValue());
        }
        submitArrivals();
        byte[] queued = data.takeQueued();
        if (queued != null) {
            ChunkRecord r = decode(queued, ChunkRecordCodec.LEVEL_WIDE);
            if (r != null) {
                for (GasOp op : r.queuedAdditions()) {
                    pipeline.requeue(op);
                }
            }
        }
    }

    /** Drops the engine and its zones, those arriving too, failing the operations still waiting on it. */
    private void retire(String why) {
        DimensionPipeline p = pipeline;
        if (p != null) {
            p.scheduler().abandon(); // never wait for the worker; its results are discarded
        }
        pipeline = null;
        dropArrivals();
        CancellationException failure = new CancellationException(why);
        endWaiting(w -> w.fail(failure), failure, 0);
    }

    /** The API's event for a change to a zone (API-030). */
    private ZoneLifecycleEvent zoneEvent(ZoneEvent e) {
        ZoneId zone = new ZoneId(e.zoneId());
        ZoneId other = new ZoneId(e.otherId());
        BlockPos pos = new BlockPos(CellIds.x(e.cell()), CellIds.y(e.cell()), CellIds.z(e.cell()));
        return switch (e.kind()) {
            case CREATED -> new ZoneCreatedEvent(level, zone, pos);
            case MERGED -> new ZoneMergedEvent(level, zone, other, pos);
            case SPLIT -> new ZoneSplitEvent(level, zone, other, pos);
            case BREACHED -> new ZoneBreachedEvent(level, zone, pos);
            case SEALED -> new ZoneSealedEvent(level, zone, pos);
            case DISSOLVED -> new ZoneDissolvedEvent(level, zone, pos);
            case PAUSED -> new ZonePausedEvent(level, zone, pos);
            case RESUMED -> new ZoneResumedEvent(level, zone, pos);
            case RELOCATED -> {
                PendingArrival a = arrivedNow.get(e.zoneId());
                yield a == null
                        ? null
                        : new ZoneRelocatedEvent(
                                level, zone, pos, a.from(), other, new SourceId(ResourceLocation.parse(a.mover())));
            }
        };
    }

    /**
     * The engine's settings for the next atmos tick, from the config (CORE-035, CORE-068, HEAT),
     * with the openings exported for airflow (FLOW-001, FLOW-014), the fire oxygen threshold
     * (FIRE-030), the server's reactions (FIRE-001), the hotspot spread (FIRE-016), how blocks catch
     * fire under the {@code doFireTick} game rule (FIRE-033, FIRE-034), when a pressure difference
     * breaks them (FLOW-007), whether the dimension is paused (OPS-005), whether a filled cell's gas
     * is deleted (CORE-029), how long a sealed zone waits to dissolve and the hazard levels that
     * keep it (CORE-052, LIFE-004), and the most cells an enclosure can have (GEO-020).
     */
    private EngineSettings settings(SchedulerSettings timing) {
        ExchangeSettings exchange =
                ExchangeSettings.DEFAULT.withPeriod(timing.periodSeconds()).withVenting(ZasServerConfig.venting());
        return new EngineSettings(exchange, ZasServerConfig.conservationChecker(), ZasServerConfig.heat())
                .withAirflow(AirflowConfig.exportKpa(dimension().location()))
                .withFire(FireConfig.settings())
                .withReactions(reactions())
                .withHotspots(FireConfig.hotspots())
                .withBlockIgnition(FireConfig.blockIgnition()
                        .withEnabled(level.getGameRules().getBoolean(GameRules.RULE_DOFIRETICK)))
                .withFragile(AirflowConfig.fragile())
                .withDimensionPaused(simulationPause() != null)
                .withZones(ZasServerConfig.zones().withGuard(HazardLevels.guard(registry)))
                .withEnclosureMaxCells(ZasServerConfig.enclosureMaxCells());
    }

    /** The server's reactions, if they were compiled for this engine's gases; none otherwise. */
    private ReactionSet reactions() {
        ReactionSet set = ServerReactions.current();
        return set.registry().equals(registry) ? set : ReactionSet.EMPTY;
    }

    // ---- Commands and the profiler ------------------------------------------------------

    /**
     * Runs a read-only query on the engine on the thread that owns it, between atmos ticks
     * (OPS-004, GEO-032). The future completes on the worker. Server thread.
     *
     * @return the query's result; failed if the dimension has no engine or is faulted
     */
    public <T> CompletableFuture<T> inspect(Function<? super DimensionEngine, ? extends T> query) {
        ensureEngine();
        DimensionPipeline p = pipeline;
        if (p == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException(dimension().location() + " isn't simulated"));
        }
        return p.scheduler().inspect(query);
    }

    /**
     * Runs the invariant checker on the next atmos tick, whether or not it is switched on
     * (OPS-010, CORE-073). The future completes on the server thread when that tick is applied.
     * Server thread.
     */
    public CompletableFuture<ConservationReport> checkConservation() {
        CompletableFuture<ConservationReport> f = new CompletableFuture<>();
        ensureEngine();
        if (pipeline == null || isFaulted()) {
            f.completeExceptionally(new IllegalStateException(dimension().location() + " isn't simulated"));
        } else {
            checkRequests.add(f);
        }
        return f;
    }

    /**
     * What a geometry audit found (GEO-032).
     *
     * @param report the engine's findings
     * @param unloadedSections sections of the region whose chunks aren't loaded, never loaded for
     *     the audit (GEO-034)
     * @param pendingSections sections with block changes the engine hasn't been sent yet, left out
     *     of the comparison
     */
    public record AuditResult(GeometryAudit.Report report, int unloadedSections, int pendingSections) {}

    /**
     * Audits a region (GEO-032): captures its loaded sections now, without loading any chunk, and
     * compares them with the engine on the worker, between atmos ticks. Sections with block
     * changes still waiting for the next batch are left out. The future completes on the worker.
     * Server thread.
     *
     * @param maxFindings how many findings to list
     */
    public CompletableFuture<AuditResult> audit(GeometryAudit.Region region, int maxFindings) {
        ensureEngine();
        DimensionPipeline p = pipeline;
        if (p == null || isFaulted()) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException(dimension().location() + " isn't simulated"));
        }
        GeometryTable table = Geometries.tableIfReady();
        if (table == null || table != geometry) {
            return CompletableFuture.failedFuture(new IllegalStateException("the gas geometry is being rebuilt"));
        }
        int minY = level.getMinSection();
        int maxY = level.getMaxSection() - 1;
        List<SectionCapture> captures = new ArrayList<>();
        int unloaded = 0;
        int dirty = 0;
        for (long key : region.sections()) {
            int y = SectionKeys.y(key);
            if (y < minY || y > maxY) {
                continue;
            }
            if (ChangeTracker.isSectionDirty(level, key)) {
                dirty++;
                continue;
            }
            SectionCapture c = SectionCapture.capture(level, key);
            if (c == null) {
                unloaded++;
            } else {
                captures.add(c);
            }
        }
        int unloadedSections = unloaded;
        int pendingSections = dirty;
        return p.scheduler().inspect(engine -> {
            List<SectionSnapshot> fresh = new ArrayList<>(captures.size());
            for (SectionCapture c : captures) {
                fresh.add(c.decode());
            }
            return new AuditResult(
                    GeometryAudit.run(engine, region, fresh, maxFindings), unloadedSections, pendingSections);
        });
    }

    /**
     * Has the next batch send stale sections to the engine again, so its geometry phase brings the
     * mirror and zones back in step with the blocks: the audit's repair (GEO-032). Server thread.
     */
    public void resend(long[] sections) {
        for (long key : sections) {
            ChangeTracker.markDirty(
                    level, new BlockPos(SectionKeys.x(key) << 4, SectionKeys.y(key) << 4, SectionKeys.z(key) << 4));
        }
    }

    // ---- Close and apply ----------------------------------------------------------------

    /**
     * Closes a batch at game tick {@code gameTick} (architecture §3.2).
     *
     * <p>While a {@code /reload} rebuilds the gas geometry, a dimension with an engine closes none: a
     * section copied now would wait for the new table, on the server thread, and hold ids of its
     * palette, which this engine doesn't have. Nothing is lost by it: the operations, triggers and
     * changed blocks stay queued for the first batch after, whose engine has the new table.
     */
    void close(long gameTick, SchedulerSettings timing, BooleanSupplier overBudget) {
        if (stopping) {
            return;
        }
        if (isInFlight()) {
            apply();
        }
        if (pipeline != null && Geometries.rebuilding()) {
            return;
        }
        long start = System.nanoTime();
        // Every dimension, even one with no engine: an excluded one keeps its ambient (ENV-018).
        Ambients.takeProviderAnswer(level);
        ensureEngine();
        DimensionPipeline p = pipeline;
        closedAtGameTick = gameTick;
        closedBatches++;
        // Taken every batch, so triggers in an excluded or faulted dimension don't pile up.
        List<ChangeTracker.Trigger> triggers = ChangeTracker.drainTriggers(level);
        if (p == null || !excludedQueue.isEmpty()) { // or it was excluded until now
            excludedInFlight = List.copyOf(excludedQueue);
            excludedQueue.clear();
            excludedClosed = true;
        }
        if (p != null && !p.scheduler().isFaulted()) {
            queueTriggers(p, triggers);
            EngineSettings settings = settings(timing);
            if (!checkRequests.isEmpty()) {
                settings = settings.withConservationCheck(true);
                checksInFlight.addAll(checkRequests);
                checkRequests.clear();
            }
            try {
                p.close(nextAtmosTick++, settings, overBudget);
            } catch (RuntimeException e) {
                engineFailed(p, e);
            }
        }
        lastCloseNanos = System.nanoTime() - start;
        profiler.closed(lastCloseNanos);
    }

    /**
     * Queues an operation for each trigger that may form a zone (CORE-056): no gas, the ambient's
     * temperature, and nobody waiting on its outcome. See the class comment.
     */
    private void queueTriggers(DimensionPipeline p, List<ChangeTracker.Trigger> triggers) {
        if (triggers.isEmpty()) {
            return;
        }
        AtmosSnapshot table = p.published();
        double[] none = new double[registry.size()];
        double temperature = Ambients.ambient(level.dimension()).temperature();
        for (ChangeTracker.Trigger t : triggers) {
            PointResolver.Cell cell = PointResolver.resolve(level, Vec3.atCenterOf(t.pos()));
            long block = cell.pos().asLong();
            if (cell.cells() == 0 || table.zoneAt(block, cell.sub()) != null) {
                continue;
            }
            boolean combustion = t.trigger() == ZoneTrigger.COMBUSTION;
            p.add(
                    block,
                    cell.sub(),
                    none,
                    temperature,
                    combustion ? LedgerCategory.REACTION : LedgerCategory.LIFE,
                    true,
                    combustion ? "zas:combustion" : "zas:planting");
        }
    }

    /** The game tick the last batch closed at. For GameTests. Server thread. */
    public long closedAtGameTick() {
        return closedAtGameTick;
    }

    /** Whether the in-flight batch is due at {@code gameTick}. */
    boolean dueAt(long gameTick, SchedulerSettings timing) {
        return isInFlight() && gameTick - closedAtGameTick >= timing.applyDelayTicks();
    }

    /** Applies the in-flight batch on the server thread (CORE-069). Never split (CORE-047). */
    void apply() {
        long start = System.nanoTime();
        boolean ranTick = applyBatch();
        lastApplyNanos = System.nanoTime() - start;
        profiler.applied(lastApplyNanos, ranTick);
    }

    /** Applies the in-flight batch; returns whether it held an engine tick. */
    private boolean applyBatch() {
        lastApplyOnServerThread = level.getServer().isSameThread();
        if (excludedClosed) {
            excludedClosed = false;
            for (long seq : excludedInFlight) {
                Waiter<?> w = waiting.remove(seq);
                if (w != null) {
                    completeInOpenAir(w.mutation());
                }
            }
            excludedInFlight = List.of();
        }
        DimensionPipeline pl = pipeline;
        if (pl == null || !pl.isInFlight()) {
            return false;
        }
        if (!pl.scheduler().isDone()) {
            applyWaits++;
        }
        DimensionPipeline.Applied a;
        try {
            a = pl.apply();
        } catch (RuntimeException e) {
            engineFailed(pl, e);
            return true;
        }
        if (a.fault() != null) {
            engineFailed(pl, a.fault());
            return true;
        }
        rejectedComponents += a.rejected();
        if (a.conservation() != null) {
            lastConservation = a.conservation();
        }
        for (long chunk : a.changedChunks()) {
            markUnsaved(chunk);
        }
        DimensionData.of(level).raiseNextZoneId(pl.nextZoneId());
        completeChecks(a.conservation());
        // Gas fires first, so an ignition's caller finds its block (FIRE-018).
        List<BoundingBox> sprayed = new ArrayList<>();
        for (Sprayed s : extinguished) {
            if (s.batch() == closedBatches) {
                sprayed.add(s.box());
            }
        }
        extinguished.clear();
        List<FireIntent> intents = a.fireIntents();
        if (!arriving.isEmpty()) {
            // A gas fire carried with its blocks burns on until its zone arrives (API-065, DATA-009).
            intents = new ArrayList<>(intents);
            intents.removeIf(i ->
                    i.kind() == FireIntent.Kind.REMOVE && arriving.containsKey(SectionKeys.chunkOfBlockKey(i.block())));
        }
        FireIntents.apply(
                level,
                intents,
                this::isChunkLoaded,
                block -> {
                    BlockPos p = BlockPos.of(block);
                    for (BoundingBox box : sprayed) {
                        if (box.isInside(p)) {
                            return true;
                        }
                    }
                    return false;
                },
                this::gasCaught);
        PressureBreaks.apply(level, a.pressureBreaks(), chunk -> isChunkLoaded(chunk) && !isSettling(chunk));
        // API-030, ahead of what happened inside the zones.
        applyRelocations(a.relocations());
        for (ZoneEvent e : a.zoneEvents()) {
            ZoneLifecycleEvent event = zoneEvent(e);
            if (event != null) {
                ApiEvents.post(event);
            }
        }
        // API-031, after the blocks: a listener finds the fire's blocks as the event says.
        for (FireEvent e : a.fireEvents()) {
            ZoneId zone = new ZoneId(e.zoneId());
            BlockPos at = BlockPos.of(e.block());
            ApiEvents.post(
                    e.kind() == FireEvent.Kind.IGNITED
                            ? new FireIgnitedEvent(level, zone, at)
                            : new FireExtinguishedEvent(level, zone, at));
        }
        for (OpenAirEvent e : a.events()) {
            Waiter<?> w = waiting.get(e.seq());
            SourceId source = w != null && w.mutation() != null ? w.mutation().source() : SourceId.of("zas", "unknown");
            ApiEvents.post(new OpenAirGasEvent(
                    level, BlockPos.of(e.block()), e.added(), parcel(e.moles(), e.temperature()), source));
        }
        for (OpOutcome o : a.outcomes()) {
            Waiter<?> w = waiting.remove(o.seq());
            if (w != null) {
                w.applied(o);
            }
        }
        return true;
    }

    /** Gas caught fire: its whoomp, unless another has just played nearby (FIRE-036). */
    private void gasCaught(BlockPos pos, double fuelMoles) {
        float volume = IgnitionWhoomps.volume(fuelMoles);
        if (whoomps.allow(pos.getX(), pos.getY(), pos.getZ(), level.getGameTime(), volume)) {
            level.playSound(
                    null,
                    pos.getX() + 0.5,
                    pos.getY() + 0.5,
                    pos.getZ() + 0.5,
                    ZasSounds.FIRE_IGNITE.get(),
                    SoundSource.BLOCKS,
                    volume,
                    1);
        }
    }

    private static Ignited ignited(OpOutcome o) {
        OpOutcome.Ignition i = o.ignition();
        if (i == null) {
            return Ignited.OPEN;
        }
        boolean at = i.status() == OpOutcome.IgnitionStatus.IGNITED || i.status() == OpOutcome.IgnitionStatus.BURNING;
        return new Ignited(i.status(), at ? BlockPos.of(i.block()) : null, o.zoneId());
    }

    private void completeChecks(ConservationReport report) {
        List<CompletableFuture<ConservationReport>> done = new ArrayList<>(checksInFlight);
        checksInFlight.clear();
        for (CompletableFuture<ConservationReport> f : done) {
            if (report != null) {
                f.complete(report);
            } else {
                f.completeExceptionally(new IllegalStateException("the atmos tick produced no report"));
            }
        }
    }

    private static MutationOutcome outcome(OpOutcome.Outcome o) {
        return switch (o) {
            case ZONE -> MutationOutcome.ZONE;
            case AMBIENT -> MutationOutcome.AMBIENT;
            case UNRESOLVED -> MutationOutcome.PAUSED;
        };
    }

    /** Mutations in an excluded dimension act on the open air (ENV-007, ENV-018). */
    private void completeInOpenAir(Pending p) {
        GasParcel moved;
        if (p.add()) {
            moved = p.offered();
        } else {
            Ambient ambient = Ambients.ambient(level.dimension());
            Map<ResourceLocation, Double> supplied = new TreeMap<>();
            p.wanted().forEach((gas, n) -> {
                if (ambient.partialPressure(gas.toString()) > 0) {
                    supplied.put(gas, n);
                }
            });
            moved = new GasParcel(supplied, ambient.temperature());
        }
        if (!moved.isEmpty()) {
            ApiEvents.post(new OpenAirGasEvent(level, p.pos(), p.add(), moved, p.source()));
        }
        p.future().complete(new MutationResult(MutationOutcome.AMBIENT, moved));
    }

    private GasParcel parcel(double[] moles, double temperature) {
        Map<ResourceLocation, Double> map = new TreeMap<>();
        for (int i = 0; i < moles.length; i++) {
            if (moles[i] > 0) {
                map.put(gasIds[i], moles[i]);
            }
        }
        return new GasParcel(map, temperature);
    }

    /**
     * Stops the dimension for a level unload: abandons the tick in flight without waiting for the
     * worker, and fails the waiting mutations.
     */
    void shutdown(String why) {
        stopping = true;
        DimensionPipeline p = pipeline;
        pipeline = null;
        if (p != null) {
            p.scheduler().abandon();
        }
        AtmosPersistence.detach(level, store);
        failAll(new CancellationException(why));
    }

    /**
     * Stops the dimension for a server stop, before the final save (DATA-011): abandons the tick in
     * flight without waiting for the worker, saves queued additions with their chunks, or with the
     * dimension if their chunk isn't loaded, and marks every chunk with saved atmosphere for saving.
     * The published table stays, for the final save. Waiting removals complete with nothing moved;
     * waiting additions are cancelled, their gas saved.
     */
    void stop() {
        stopping = true;
        DimensionPipeline p = pipeline;
        if (p != null) {
            p.scheduler().abandon();
            List<GasOp> unassigned = new ArrayList<>();
            for (GasOp op : p.outstandingAdditions()) {
                long chunk = SectionKeys.chunkOfBlockKey(op.block());
                if (isChunkLoaded(chunk)) {
                    markUnsaved(chunk);
                } else {
                    unassigned.add(op);
                }
            }
            DimensionData data = DimensionData.of(level);
            data.putQueued(
                    unassigned.isEmpty()
                            ? null
                            : ChunkRecordCodec.encode(
                                    new ChunkRecord(ChunkRecordCodec.LEVEL_WIDE, List.of(), new long[0], unassigned),
                                    registry));
            data.raiseNextZoneId(p.nextZoneId());
            data.releaseZoneIds();
            for (long chunk : p.published().chunks()) {
                markUnsaved(chunk);
            }
            for (long block : p.heldBlocks()) {
                markUnsaved(SectionKeys.chunkOfBlockKey(block));
            }
        }
        endWaiting(Waiter::stop, new CancellationException("server stopping"), -1);
    }

    /** Fails every waiting operation and invariant check. Arrivals are kept for the next engine. */
    void failAll(Throwable why) {
        endWaiting(w -> w.fail(why), why, -1);
    }

    /**
     * Ends everything that waits on this dimension, the one way for a stop, a level unload, an exclusion
     * and a fault. All of it is taken first, so what a caller queues on hearing of it isn't ended twice.
     * A step of a move not yet applied didn't happen: its zones are saved, or dropped, where they are.
     *
     * @param end ends a queued operation
     * @param why what fails an invariant check
     * @param arrival what the arrivals' callers hear, as {@link #queueArrival} says: -1 if the zones are
     *     kept and arrive later (DATA-020), 0 if they are gone
     */
    private void endWaiting(Consumer<Waiter<?>> end, Throwable why, long arrival) {
        List<CompletableFuture<ConservationReport>> checks = new ArrayList<>(checkRequests);
        checks.addAll(checksInFlight);
        List<Waiter<?>> operations = new ArrayList<>(waiting.values());
        List<Consumer<Relocation.Outcome>> moves = takeRelocationWaiters();
        List<LongConsumer> arrivalsWaiting = new ArrayList<>(arrivalWaiters.values());
        checkRequests.clear();
        checksInFlight.clear();
        waiting.clear();
        excludedQueue.clear();
        excludedInFlight = List.of();
        excludedClosed = false;
        arrivalWaiters.clear();
        checks.forEach(f -> f.completeExceptionally(why));
        operations.forEach(end);
        moves.forEach(then -> then.accept(MOVE_ENDED));
        arrivalsWaiting.forEach(then -> then.accept(arrival));
    }
}
