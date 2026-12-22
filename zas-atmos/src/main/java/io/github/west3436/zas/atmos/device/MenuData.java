package io.github.west3436.zas.atmos.device;

/**
 * Numbers as a window's synced data carries them. NeoForge sends each value as a whole int, where the
 * game alone sends a short, so one is only rounded, and held to what an int holds.
 */
public final class MenuData {
    private MenuData() {}

    /** A value to the nearest whole number; NaN is 0. */
    public static int whole(double value) {
        return (int) Math.floor(value + 0.5); // the cast stops at an int's ends, as Math.round's long wouldn't
    }

    /** A value in tenths, to the nearest one; NaN is 0. */
    public static int tenths(double value) {
        return whole(value * 10);
    }

    /** A value in hundredths, to the nearest one; NaN is 0. */
    public static int hundredths(double value) {
        return whole(value * 100);
    }
}
