package io.github.west3436.zas.simulation;

import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.mutation.MutationResult;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.engine.conservation.ConservationReport;
import io.github.west3436.zas.engine.scheduler.OpOutcome;
import io.github.west3436.zas.engine.scheduler.Relocation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

/**
 * Everyone waiting to hear from one dimension's atmosphere: the callers of its queued operations, of the
 * steps of moves (API-065), of the zones arriving in it (DATA-020) and of its invariant checks (OPS-010).
 *
 * <p>All of them are here so that none is forgotten when what they wait for won't happen: a server stop
 * ({@link #stop}), a fault or a level unload ({@link #fail}), an exclusion from simulation ({@link
 * #drop}) and a new engine ({@link #engineReplaced}) each end whatever kind it is. What ends is taken
 * out first, so what a caller queues on hearing of it isn't ended with it.
 *
 * <p>Server thread only.
 */
final class WaitingCallers {
    /** The outcome of a step of a move whose engine went before the step was applied. */
    static final Relocation.Outcome MOVE_ENDED =
            new Relocation.Outcome(0, Relocation.Status.ENDED, new long[0], new long[0], List.of(), 0, -1);

    /** A queued gas mutation. */
    record Pending(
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
    record Waiter<T>(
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

    /**
     * What waits for each queued operation, by sequence number, or by a negative number of its own in a
     * dimension with no engine.
     */
    private final Map<Long, Waiter<?>> operations = new TreeMap<>();

    private long nextExcludedSeq = -1;
    private List<Long> excludedInFlight = List.of();
    private boolean excludedClosed;
    private final List<Long> excludedQueue = new ArrayList<>();

    /** What waits for each queued step of a move, by sequence number. */
    private final Map<Long, Consumer<Relocation.Outcome>> moves = new TreeMap<>();
    /** What waits for each arrival, by its number, as {@link DimensionAtmos#queueArrival} tells it. */
    private final Map<Long, LongConsumer> arrivals = new HashMap<>();

    // On-demand invariant checks (OPS-010): asked for, then carried by the next batch.
    private final List<CompletableFuture<ConservationReport>> checkRequests = new ArrayList<>();
    private final List<CompletableFuture<ConservationReport>> checksInFlight = new ArrayList<>();

    // ---- Operations -----------------------------------------------------------------

    /** Waits for the operation the engine numbered {@code seq}. */
    void operation(long seq, Waiter<?> waiter) {
        operations.put(seq, waiter);
    }

    /** Whether anyone waits for an operation. */
    boolean awaits(long seq) {
        return operations.containsKey(seq);
    }

    /** The gas mutation an operation is, or null if it is none or nobody waits for it. */
    Pending mutation(long seq) {
        Waiter<?> w = operations.get(seq);
        return w == null ? null : w.mutation();
    }

    /** How many gas mutations are waited for. */
    int mutations() {
        int n = 0;
        for (Waiter<?> w : operations.values()) {
            if (w.mutation() != null) {
                n++;
            }
        }
        return n;
    }

    /** An operation's outcome is applied. */
    void applied(OpOutcome o) {
        Waiter<?> w = operations.remove(o.seq());
        if (w != null) {
            w.applied(o);
        }
    }

    // ---- Mutations in an excluded dimension (ENV-007) ---------------------------------

    /** Waits for a gas mutation in a dimension with no engine, from the next batch. */
    void excluded(Waiter<?> waiter) {
        long seq = nextExcludedSeq--;
        operations.put(seq, waiter);
        excludedQueue.add(seq);
    }

    /** Whether any mutation waits for the next batch without an engine. */
    boolean hasExcluded() {
        return !excludedQueue.isEmpty();
    }

    /** Whether a batch without an engine is in flight. */
    boolean isExcludedInFlight() {
        return excludedClosed;
    }

    /** Closes a batch without an engine. */
    void closeExcluded() {
        excludedInFlight = List.copyOf(excludedQueue);
        excludedQueue.clear();
        excludedClosed = true;
    }

    /** Applies the batch without an engine, if one is in flight: {@code complete} completes each mutation. */
    void applyExcluded(Consumer<Pending> complete) {
        if (excludedClosed) {
            excludedClosed = false;
            for (long seq : excludedInFlight) {
                Waiter<?> w = operations.remove(seq);
                if (w != null) {
                    complete.accept(w.mutation());
                }
            }
            excludedInFlight = List.of();
        }
    }

    // ---- Moves (API-065, DATA-020) ----------------------------------------------------

    /** Waits for the step of a move the engine numbered {@code seq}. */
    void move(long seq, Consumer<Relocation.Outcome> then) {
        moves.put(seq, then);
    }

    /** A step of a move is applied. */
    void moved(Relocation.Outcome o) {
        Consumer<Relocation.Outcome> then = moves.remove(o.seq());
        if (then != null) {
            then.accept(o);
        }
    }

    /** Waits for an arrival, by its number in {@link DimensionData}. */
    void arrival(long key, LongConsumer then) {
        arrivals.put(key, then);
    }

    /** An arrival is applied: the zone's id here, or 0 if its gas was added as gas is. */
    void arrived(long key, long zone) {
        LongConsumer then = arrivals.remove(key);
        if (then != null) {
            then.accept(zone);
        }
    }

    // ---- Invariant checks (OPS-010) -----------------------------------------------------

    /** Waits for an invariant check in the next batch. */
    void check(CompletableFuture<ConservationReport> future) {
        checkRequests.add(future);
    }

    /** Has the batch being closed carry the checks asked for; returns whether there are any. */
    boolean closeChecks() {
        if (checkRequests.isEmpty()) {
            return false;
        }
        checksInFlight.addAll(checkRequests);
        checkRequests.clear();
        return true;
    }

    /** The batch in flight is applied, with its report, or null if it has none. */
    void checked(ConservationReport report) {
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

    // ---- When what they wait for won't happen -------------------------------------------

    /**
     * A new engine has taken over the operations in {@code renumbered}, from their numbers in the old
     * one to those in the new. The old engine's other operations and its steps of moves went with it:
     * its tickets are over, and their zones are in the records it handed over. Arrivals and checks asked
     * for stay, for the new engine.
     */
    void engineReplaced(Map<Long, Long> renumbered) {
        Map<Long, Waiter<?>> kept = new TreeMap<>();
        List<Waiter<?>> orphans = new ArrayList<>();
        operations.forEach((seq, w) -> {
            Long now = seq > 0 ? renumbered.get(seq) : seq;
            if (now != null) {
                kept.put(now, w);
            } else {
                orphans.add(w);
            }
        });
        operations.clear();
        operations.putAll(kept);
        List<Consumer<Relocation.Outcome>> steps = new ArrayList<>(moves.values());
        moves.clear();
        orphans.forEach(w -> w.fail(new CancellationException("the gas geometry changed")));
        steps.forEach(then -> then.accept(MOVE_ENDED));
    }

    /** The server stops: each operation says what {@link Waiter#stop} does, and arrivals are saved. */
    void stop() {
        endAll(Waiter::stop, new CancellationException("server stopping"), -1);
    }

    /** The engine failed, or the level unloads: everything fails, and arrivals are kept for the next engine. */
    void fail(Throwable why) {
        endAll(w -> w.fail(why), why, -1);
    }

    /** The engine and its zones are dropped, those arriving too: everything fails. */
    void drop(Throwable why) {
        endAll(w -> w.fail(why), why, 0);
    }

    /**
     * Ends everything. A step of a move not yet applied didn't happen: its zones are saved, or dropped,
     * where they are.
     *
     * @param end ends a queued operation
     * @param why what fails an invariant check
     * @param arrival what the arrivals' callers hear, as {@link DimensionAtmos#queueArrival} says: -1 if
     *     the zones are kept and arrive later (DATA-020), 0 if they are gone
     */
    private void endAll(Consumer<Waiter<?>> end, Throwable why, long arrival) {
        List<CompletableFuture<ConservationReport>> checks = new ArrayList<>(checkRequests);
        checks.addAll(checksInFlight);
        List<Waiter<?>> waiters = new ArrayList<>(operations.values());
        List<Consumer<Relocation.Outcome>> steps = new ArrayList<>(moves.values());
        List<LongConsumer> arriving = new ArrayList<>(arrivals.values());
        checkRequests.clear();
        checksInFlight.clear();
        operations.clear();
        excludedQueue.clear();
        excludedInFlight = List.of();
        excludedClosed = false;
        moves.clear();
        arrivals.clear();
        checks.forEach(f -> f.completeExceptionally(why));
        waiters.forEach(end);
        steps.forEach(then -> then.accept(MOVE_ENDED));
        arriving.forEach(then -> then.accept(arrival));
    }
}
