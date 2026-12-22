package io.github.west3436.zas.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Where the HUD's rows go (CLIENT-001), on a screen of 400 × 240 GUI pixels unless it says so. */
class HudColumnTest {
    private static HudColumn on(int alerts, boolean left, int offset) {
        return HudColumn.on(400, 240, alerts, left, offset);
    }

    @Test
    void client_001_alerts_are_centred_at_the_right_edge_by_default() {
        HudColumn two = on(2, false, 0);
        assertEquals(new HudColumn(false, 382, 102, 66), two);
        assertEquals(382 - 3 - 50, two.textX(50), "a reading ends 3 pixels left of its icon");
        assertEquals(two.internalsY(), on(4, false, 0).internalsY(), "the internals row moved with the alerts");
        assertEquals(66 + HudColumn.ROW, on(4, false, 0).alertsY(), "a full column starts below the internals row");
    }

    @Test
    void the_left_edge_mirrors_the_right() {
        HudColumn left = on(2, true, 0);
        assertEquals(new HudColumn(true, 2, 102, 66), left);
        assertEquals(2 + 16 + 3, left.textX(50), "a reading starts 3 pixels right of its icon");
        assertEquals(400 - on(2, false, 0).textX(50), left.textX(50) + 50, "the edges aren't mirrored");
    }

    @Test
    void the_offset_moves_every_row_but_none_off_the_screen() {
        assertEquals(new HudColumn(false, 382, 102 + 30, 66 + 30), on(2, false, 30));
        assertEquals(new HudColumn(false, 382, 102 - 30, 66 - 30), on(2, false, -30));
        assertEquals(0, on(4, false, -10_000).internalsY(), "the top row went above the screen");
        assertEquals(240 - 4 * HudColumn.ROW, on(4, false, 10_000).alertsY(), "the last row went below the screen");
        // A window too low for a full column: nothing to move within, so the column stays as it was.
        assertEquals(HudColumn.on(400, 60, 4, false, 0), HudColumn.on(400, 60, 4, false, -10_000));
        assertEquals(HudColumn.on(400, 60, 4, false, 0), HudColumn.on(400, 60, 4, false, 10_000));
    }
}
