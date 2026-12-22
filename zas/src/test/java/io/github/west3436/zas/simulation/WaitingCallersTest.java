package io.github.west3436.zas.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.west3436.zas.engine.conservation.ConservationReport;
import io.github.west3436.zas.engine.scheduler.Relocation;
import io.github.west3436.zas.simulation.WaitingCallers.Pending;
import io.github.west3436.zas.simulation.WaitingCallers.Waiter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Everything that waits on a dimension's atmosphere hears of its end, whatever ends it. */
class WaitingCallersTest {
    private final WaitingCallers callers = new WaitingCallers();
    private final List<Relocation.Status> moves = new ArrayList<>();
    private final List<Long> arrivals = new ArrayList<>();
    private final CompletableFuture<ConservationReport> checkAsked = new CompletableFuture<>();
    private final CompletableFuture<ConservationReport> checkInFlight = new CompletableFuture<>();

    /** An operation that says "stopped" at a stop if {@code answers}, or else is cancelled. */
    private static Waiter<String> waiter(boolean answers) {
        Pending mutation = new Pending(null, true, null, -1, null, Map.of(), null);
        return new Waiter<>(new CompletableFuture<>(), o -> "applied", answers ? () -> "stopped" : null, mutation);
    }

    /** One of everything that can wait: two operations, two without an engine, a move, an arrival and two checks. */
    private List<Waiter<String>> oneOfEach() {
        List<Waiter<String>> out = List.of(waiter(true), waiter(false), waiter(true), waiter(true));
        callers.operation(1, out.get(0));
        callers.operation(2, out.get(1));
        callers.excluded(out.get(2));
        callers.closeExcluded();
        callers.excluded(out.get(3));
        callers.move(3, o -> moves.add(o.status()));
        callers.arrival(7, arrivals::add);
        callers.check(checkInFlight);
        assertTrue(callers.closeChecks());
        callers.check(checkAsked);
        assertEquals(4, callers.mutations());
        return out;
    }

    private void assertNothingWaits() {
        assertEquals(0, callers.mutations());
        assertFalse(callers.isExcludedInFlight());
        assertFalse(callers.hasExcluded());
        assertFalse(callers.closeChecks());
        // Ending it all again tells nobody anything twice.
        callers.fail(new IllegalStateException("again"));
        assertEquals(List.of(Relocation.Status.ENDED), moves);
        assertEquals(1, arrivals.size());
    }

    private static void assertFailed(Throwable why, CompletableFuture<?> future) {
        assertTrue(future.isDone());
        assertEquals(
                why,
                assertThrows(CompletionException.class, () -> joined(future)).getCause());
    }

    /** {@link CompletableFuture#join} throws a cancellation as it is, so it is wrapped as other failures are. */
    private static void joined(CompletableFuture<?> future) {
        try {
            future.join();
        } catch (CancellationException e) {
            throw new CompletionException(e);
        }
    }

    @Test
    void a_failure_ends_everything_and_keeps_the_arrivals() {
        endsEverything(callers::fail, -1);
    }

    @Test
    void dropping_the_zones_ends_everything_and_the_arrivals_with_it() {
        endsEverything(callers::drop, 0);
    }

    private void endsEverything(Consumer<Throwable> end, long arrival) {
        List<Waiter<String>> all = oneOfEach();
        Throwable why = new IllegalStateException("the engine failed");
        end.accept(why);
        all.forEach(w -> assertFailed(why, w.future()));
        assertFailed(why, checkAsked);
        assertFailed(why, checkInFlight);
        assertEquals(List.of(arrival), arrivals);
        assertNothingWaits();
    }

    @Test
    void a_stop_answers_what_it_can_and_cancels_the_rest() {
        List<Waiter<String>> all = oneOfEach();
        callers.stop();
        for (Waiter<String> w : List.of(all.get(0), all.get(2), all.get(3))) {
            assertEquals("stopped", w.future().getNow("still waiting"));
        }
        assertThrows(CancellationException.class, () -> all.get(1).future().getNow("still waiting"));
        assertThrows(CancellationException.class, () -> checkAsked.getNow(null));
        assertThrows(CancellationException.class, () -> checkInFlight.getNow(null));
        assertEquals(List.of(-1L), arrivals);
        assertNothingWaits();
    }

    @Test
    void what_a_caller_queues_on_hearing_of_the_end_isnt_ended_with_it() {
        Waiter<String> next = waiter(true);
        Waiter<String> first = waiter(true);
        first.future().whenComplete((ok, error) -> callers.operation(5, next));
        callers.operation(4, first);
        callers.move(6, o -> callers.move(8, again -> moves.add(again.status())));
        callers.fail(new IllegalStateException("the engine failed"));
        assertFalse(next.future().isDone());
        assertTrue(callers.awaits(5));
        assertEquals(List.of(), moves);
    }

    @Test
    void a_new_engine_keeps_what_it_took_over_and_ends_the_rest() {
        List<Waiter<String>> all = oneOfEach();
        // Its numbers start again, so one operation can take the old number of another.
        callers.engineReplaced(Map.of(2L, 1L));
        assertTrue(all.get(0).future().isCompletedExceptionally());
        assertEquals(List.of(Relocation.Status.ENDED), moves);
        assertTrue(callers.awaits(1));
        assertFalse(callers.awaits(2));
        for (int i = 1; i < 4; i++) {
            assertFalse(all.get(i).future().isDone());
        }
        assertEquals(List.of(), arrivals);
        assertFalse(checkAsked.isDone());
        assertTrue(callers.isExcludedInFlight());
    }

    @Test
    void a_batch_without_an_engine_completes_only_the_mutations_it_closed_with() {
        List<Waiter<String>> all = oneOfEach();
        List<Pending> applied = new ArrayList<>();
        callers.applyExcluded(applied::add);
        assertEquals(1, applied.size());
        assertEquals(3, callers.mutations());
        assertFalse(callers.isExcludedInFlight());
        assertTrue(callers.hasExcluded());
        assertEquals(4, all.size());
    }
}
