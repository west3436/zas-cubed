package io.github.west3436.zas.atmos.particle;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Caps how many flowing jets a player is sent in a window of game ticks (CLIENT-019), so a station full
 * of open ends can't take more than its share of a player's connection (DATA-006). Past the cap they
 * take turns: devices step in the same order each period, so without turns the same ones would be sent
 * every time. A jet that is held back has a place kept for it in the next window, those that have
 * waited longest first.
 *
 * <p>It counts over a window as long as a device's period, not per game tick: a device's place in the
 * period comes from the order it was added, so a few flowing ends can share a game tick, and a cap on
 * each game tick would hide one of them every time while the rest of the period sat unused. Server
 * thread.
 */
final class SendLimiter {
    private final int perWindow;
    private final int windowTicks;
    private final Map<UUID, Turns> players = new HashMap<>();
    private long window = Long.MIN_VALUE;

    /** A player's jets. */
    private static final class Turns {
        /** How many this window has sent. */
        private int sent;

        /** The sources whose jets came in this window. */
        private final Set<Object> came = new HashSet<>();

        /** The sources held back since they were last sent, the longest wait first. */
        private final Set<Object> waiting = new LinkedHashSet<>();

        /** Those of them this window still keeps a place for. */
        private final Set<Object> kept = new HashSet<>();
    }

    /**
     * @param perWindow the most a player is sent in a window
     * @param windowTicks the game ticks in a window
     */
    SendLimiter(int perWindow, int windowTicks) {
        this.perWindow = perWindow;
        this.windowTicks = windowTicks;
    }

    /**
     * Whether a player may be sent another now, counting it if so.
     *
     * @param player the player
     * @param source what the jet comes from, equal for each jet of the same end or leak
     * @param now the game tick
     * @return whether to send it
     */
    boolean allow(UUID player, Object source, long now) {
        long current = Math.floorDiv(now, windowTicks);
        if (current != window) {
            if (current == window + 1) {
                players.values().removeIf(turns -> !next(turns));
            } else {
                players.clear();
            }
            window = current;
        }
        Turns turns = players.computeIfAbsent(player, id -> new Turns());
        turns.came.add(source);
        int keptForOthers = turns.kept.remove(source) ? 0 : turns.kept.size();
        if (turns.sent + keptForOthers >= perWindow) {
            turns.waiting.add(source);
            return false;
        }
        turns.waiting.remove(source);
        turns.sent++;
        return true;
    }

    /** Starts a player's next window; false if none came for them in the last. */
    private boolean next(Turns turns) {
        boolean any = !turns.came.isEmpty();
        turns.waiting.retainAll(turns.came); // an end that has stopped needs no place
        turns.came.clear();
        turns.kept.clear();
        turns.waiting.stream().limit(perWindow).forEach(turns.kept::add);
        turns.sent = 0;
        return any;
    }
}
