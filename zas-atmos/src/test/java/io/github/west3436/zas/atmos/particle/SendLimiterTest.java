package io.github.west3436.zas.atmos.particle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.west3436.ss13.device.DeviceTicks;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The cap on the flowing jets each player is sent (CLIENT-019, DATA-006). */
class SendLimiterTest {
    private static final UUID ONE = new UUID(0, 1);
    private static final UUID TWO = new UUID(0, 2);
    private static final Object END = "an open end";

    /** A jet on the wire: a packet ID, its channel's name and the payload. */
    private static final int PACKET_BYTES = 1 + 1 + "zas_atmos:gas_jet".length() + GasJetTest.PAYLOAD_BYTES;

    @Test
    void client_019_a_player_gets_up_to_the_cap_in_a_window() {
        SendLimiter limiter = new SendLimiter(2, 20);
        assertTrue(limiter.allow(ONE, END, 100));
        assertTrue(limiter.allow(ONE, END, 110));
        assertFalse(limiter.allow(ONE, END, 110));
        assertFalse(limiter.allow(ONE, END, 119));
    }

    @Test
    void client_019_each_player_has_their_own_cap() {
        SendLimiter limiter = new SendLimiter(1, 20);
        assertTrue(limiter.allow(ONE, END, 100));
        assertFalse(limiter.allow(ONE, END, 100));
        assertTrue(limiter.allow(TWO, END, 100));
    }

    @Test
    void client_019_the_next_window_starts_again() {
        SendLimiter limiter = new SendLimiter(1, 20);
        assertTrue(limiter.allow(ONE, END, 119));
        assertFalse(limiter.allow(ONE, END, 119));
        assertTrue(limiter.allow(ONE, END, 120));
        assertFalse(limiter.allow(ONE, END, 139));
        assertTrue(limiter.allow(ONE, END, 140));
    }

    @Test
    void client_019_ends_sharing_a_game_tick_all_send_under_the_cap() {
        // A device's phase comes from the order it was added, so any few of them can share one.
        SendLimiter limiter = new SendLimiter(GasJets.FLOWING_PER_SECOND, DeviceTicks.PERIOD);
        for (int end = 0; end < GasJets.FLOWING_PER_SECOND; end++) {
            assertTrue(limiter.allow(ONE, end, 100), "end " + end + " lost out with the cap not reached");
        }
        assertFalse(limiter.allow(ONE, END, 100));
    }

    @Test
    void data_006_a_large_station_stays_within_the_budget() {
        SendLimiter limiter = new SendLimiter(GasJets.FLOWING_PER_SECOND, DeviceTicks.PERIOD);
        int seconds = 10;
        int sent = 0;
        for (long tick = 0; tick < seconds * DeviceTicks.PERIOD; tick++) {
            for (int end = 0; end < 100; end++) {
                if (limiter.allow(ONE, end, tick)) {
                    sent++;
                }
            }
        }
        assertEquals(GasJets.FLOWING_PER_SECOND * seconds, sent);
        double bytesPerSecond = (double) sent * PACKET_BYTES / seconds;
        assertTrue(bytesPerSecond < 2048, bytesPerSecond + " bytes a second");
    }

    /** Devices step in the same order each period, so without turns the last ones never showed. */
    @Test
    void past_the_cap_every_end_gets_its_turn() {
        SendLimiter limiter = new SendLimiter(GasJets.ENDS_PER_SECOND, DeviceTicks.PERIOD);
        int ends = 2 * GasJets.ENDS_PER_SECOND + 7;
        int[] last = new int[ends];
        for (int window = 1; window <= 30; window++) {
            int now = 0;
            for (int end = 0; end < ends; end++) {
                if (limiter.allow(ONE, end, window * DeviceTicks.PERIOD)) {
                    last[end] = window;
                    now++;
                }
                assertTrue(window - last[end] < 3, "end " + end + " waited 3 windows, to window " + window);
            }
            assertEquals(GasJets.ENDS_PER_SECOND, now, "sent in window " + window);
        }
    }

    /** Those that got no turn because they were past the cap don't cost the rest theirs once they stop. */
    @Test
    void ends_that_fit_again_are_all_sent() {
        SendLimiter limiter = new SendLimiter(10, 20);
        for (int end = 0; end < 14; end++) {
            assertEquals(end < 10, limiter.allow(ONE, end, 0), "end " + end);
        }
        for (int window = 1; window < 4; window++) {
            for (int end = 0; end < 6; end++) {
                assertTrue(limiter.allow(ONE, end, window * 20L), "end " + end + " in window " + window);
            }
        }
    }

    /** A leak is what a player most needs to see, so open ends can't use up its place. */
    @Test
    void a_leak_shows_however_many_ends_are_open() {
        UUID player = new UUID(0, 3);
        for (long second = 0; second < 5; second++) {
            long now = 1_000_000 + second * DeviceTicks.PERIOD;
            int ends = 0;
            for (int end = 0; end < 100; end++) {
                if (GasJets.allowed(jet(GasJetKind.OPEN_END, end), player, now)) {
                    ends++;
                }
            }
            assertEquals(GasJets.ENDS_PER_SECOND, ends, "open ends sent");
            assertTrue(
                    GasJets.allowed(jet(GasJetKind.LEAK, second), player, now),
                    "the leak lost its place in second " + second);
        }
    }

    /** A burst or a spray happens once, so no cap holds it back. */
    @Test
    void one_shot_jets_are_never_held_back() {
        UUID player = new UUID(0, 4);
        for (int i = 0; i < 100; i++) {
            assertTrue(GasJets.allowed(jet(GasJetKind.BURST, i), player, 2_000_000));
            assertTrue(GasJets.allowed(jet(GasJetKind.SPRAY, i), player, 2_000_000));
        }
    }

    private static GasJet jet(GasJetKind kind, double x) {
        return new GasJet(kind, x, 64, 0, 1, 0, 0, 5);
    }
}
