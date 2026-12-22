package io.github.west3436.zas.compat.kubejs;

import io.github.west3436.zas.api.mutation.SourceId;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * A change's answer as a server script gets it (COMPAT-051): the API's future, which reports what a
 * script's callback throws.
 *
 * <p>A {@link CompletableFuture} keeps what a function given to {@code thenAccept} or its like
 * throws to itself, for whoever asks the future that call returned. A script hardly ever does, so
 * its mistake would go unseen. Here each follow-up is remembered, and one that has failed by the end
 * of a server tick with nothing following it is written to KubeJS's server console ({@link
 * ScriptFaults#callback}). One that something follows is left to that, so a script that handles the
 * error itself, as with {@code exceptionally}, logs nothing.
 *
 * @param <T> what the change answers
 */
public final class ScriptFuture<T> extends CompletableFuture<T> {
    /** The follow-ups that aren't known to have gone well yet. */
    private static final Queue<ScriptFuture<?>> FOLLOW_UPS = new ConcurrentLinkedQueue<>();

    private final String call;
    private final SourceId source;

    /** Whether something follows this one, and so gets its failure. */
    private volatile boolean followed;

    private ScriptFuture(String call, SourceId source) {
        this.call = call;
        this.source = source;
    }

    /**
     * The API's answer to a change, for a script.
     *
     * @param <T> what the change answers
     * @param call the call, as the script writes it
     * @param source who the script said makes the change
     * @param answer the API's future
     * @return a future that completes with it
     */
    static <T> CompletableFuture<T> of(String call, SourceId source, CompletableFuture<T> answer) {
        ScriptFuture<T> future = new ScriptFuture<>(call, source);
        answer.whenComplete((value, fault) -> {
            if (fault == null) {
                future.complete(value);
            } else {
                future.completeExceptionally(fault);
            }
        });
        return future;
    }

    /** Called by each of {@link CompletableFuture}'s own methods that makes a follow-up of this one. */
    @Override
    public <U> CompletableFuture<U> newIncompleteFuture() {
        followed = true;
        ScriptFuture<U> next = new ScriptFuture<>(call, source);
        FOLLOW_UPS.add(next);
        return next;
    }

    /** Called when this one is handed to another as what it waits for, which then gets its failure. */
    @Override
    public CompletableFuture<T> toCompletableFuture() {
        followed = true;
        return this;
    }

    /** Reports the follow-ups that have failed, and forgets those that are done. Once a server tick. */
    static void reportFaults() {
        FOLLOW_UPS.removeIf(next -> {
            if (!next.isDone()) {
                return false;
            }
            if (next.state() == State.FAILED && !next.followed) {
                ScriptFaults.callback(next.call, next.source, next.exceptionNow());
            }
            return true;
        });
    }

    /** The server has stopped: nothing is kept for the next one. */
    static void clear() {
        FOLLOW_UPS.clear();
    }
}
