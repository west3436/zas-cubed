package io.github.west3436.zas.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import io.github.west3436.zas.api.gas.GasMixture;
import io.github.west3436.zas.engine.gas.GasDefinition;
import io.github.west3436.zas.engine.gas.GasRegistry;
import io.github.west3436.zas.engine.scheduler.ZoneView;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

/** The mixtures the API gives for published zones (API-010). */
class ZoneMixturesTest {
    private static final GasRegistry REGISTRY =
            GasRegistry.of(List.of(gas("argon"), gas("neon"), gas("xenon")), Map.of());

    private static GasDefinition gas(String name) {
        return new GasDefinition("pack:" + name, "gas.pack." + name, name, 0.04, 12.5, Optional.empty());
    }

    private static ZoneView zone(double argon, double neon) {
        double[] moles = new double[REGISTRY.size()];
        moles[REGISTRY.indexOf("pack:argon")] = argon;
        moles[REGISTRY.indexOf("pack:neon")] = neon;
        return new ZoneView(7, 9000, 9, moles, 290, 0, 0, 0, false);
    }

    @Test
    void api_010_a_zones_mixture_is_its_gases_temperature_and_volume() {
        assertEquals(
                new GasMixture(
                        Map.of(
                                ResourceLocation.parse("pack:argon"), 3.0,
                                ResourceLocation.parse("pack:neon"), 0.5),
                        290,
                        9000),
                ZoneMixtures.of(zone(3, 0.5), REGISTRY));
        assertEquals(new GasMixture(Map.of(), 290, 9000), ZoneMixtures.of(zone(0, 0), REGISTRY), "a vacuum");
    }

    @Test
    void a_published_zones_mixture_is_made_once() {
        ZoneView zone = zone(3, 0.5);
        assertSame(ZoneMixtures.of(zone, REGISTRY), ZoneMixtures.of(zone, REGISTRY));
        // The next atmos tick's view of the same zone has its own.
        assertEquals(2.0, ZoneMixtures.of(zone(2, 0.5), REGISTRY).moles(ResourceLocation.parse("pack:argon")));
    }
}
