package io.github.west3436.zas.atmos.device;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** The numbers a window's synced data carries. */
class MenuDataTest {
    @Test
    void a_value_past_a_shorts_range_is_whole() {
        assertEquals(50_000, MenuData.whole(49_999.6));
        assertEquals(50_000, MenuData.tenths(5_000));
        assertEquals(50_000, MenuData.hundredths(500));
        assertEquals(-50_000, MenuData.whole(-50_000.2));
    }

    @Test
    void a_value_rounds_to_the_nearest() {
        assertEquals(3, MenuData.whole(2.5));
        assertEquals(2, MenuData.whole(2.49));
        assertEquals(2932, MenuData.tenths(293.15));
        assertEquals(1, MenuData.hundredths(0.0126));
    }

    /** Past what an int holds, it stops there and doesn't wrap round to a negative number. */
    @Test
    void a_value_past_an_ints_range_stops_at_its_end() {
        assertEquals(Integer.MAX_VALUE, MenuData.whole(1e12));
        assertEquals(Integer.MAX_VALUE, MenuData.tenths(Double.POSITIVE_INFINITY));
        assertEquals(Integer.MIN_VALUE, MenuData.whole(-1e12));
        assertEquals(0, MenuData.whole(Double.NaN));
    }
}
