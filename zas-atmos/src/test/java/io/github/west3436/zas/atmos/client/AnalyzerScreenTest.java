package io.github.west3436.zas.atmos.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.west3436.ss13.client.tgui.Ui;
import io.github.west3436.zas.api.life.ComfortBand;
import org.junit.jupiter.api.Test;

/** The colour an analyzer's window gives an air temperature: the HUD's levels (CLIENT-008). */
class AnalyzerScreenTest {
    @Test
    void client_008_an_air_temperature_has_the_huds_colour() {
        assertColours(ComfortBand.DEFAULT);
    }

    /** A server that moves its comfort band moves the colours with it, as it moves the harm. */
    @Test
    void client_008_an_air_temperatures_colour_follows_the_servers_comfort_band() {
        assertColours(new ComfortBand(150, 500));
        assertColours(new ComfortBand(280, 330));
    }

    private static void assertColours(ComfortBand band) {
        assertEquals(Ui.BAD, colour(band.min() - 1, band), "below " + band);
        assertEquals(Ui.AVERAGE, colour(band.min() + 1, band), "just inside the bottom of " + band);
        assertEquals(Ui.WHITE, colour((band.min() + band.max()) / 2, band), "the middle of " + band);
        assertEquals(Ui.AVERAGE, colour(band.max() - 1, band), "just inside the top of " + band);
        assertEquals(Ui.BAD, colour(band.max() + 1, band), "above " + band);
    }

    private static int colour(double kelvin, ComfortBand band) {
        return AnalyzerScreen.temperatureColour(kelvin, band);
    }
}
