package io.github.west3436.zas.api.life;

import io.github.west3436.zas.api.AnyThread;
import io.github.west3436.zas.api.ZasApi;

/**
 * The exposure temperatures that harm no one (LIFE-011): below it is {@link Hazard#COLD}, above it
 * {@link Hazard#HEAT}. A screen or device that judges a temperature as ZAS³'s HUD does compares it
 * with {@link #current()}.
 *
 * <p>An immutable value that may be passed to any thread.
 *
 * @param min its bottom, in K
 * @param max its top, in K
 * @since 1.4.0
 */
public record ComfortBand(double min, double max) {
    /** LIFE-011's default, 220 to 360 K. A server may configure another ({@link #current()}). */
    public static final ComfortBand DEFAULT = new ComfortBand(220.0, 360.0);

    /**
     * The band in force. With ZAS³ it is the server's setting, on a client too; without ZAS³ it is
     * {@link #DEFAULT}.
     *
     * <p>Thread: any.
     *
     * @return the band
     */
    @AnyThread
    public static ComfortBand current() {
        return ZasApi.provider().comfortBand();
    }
}
