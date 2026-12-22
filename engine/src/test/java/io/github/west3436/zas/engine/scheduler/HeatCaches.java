package io.github.west3436.zas.engine.scheduler;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.west3436.zas.engine.zone.Zone;

/**
 * Checks what the heat phase keeps between ticks, each zone's links and what they resolve to, against
 * the same found afresh from the zones and sections as they are: they must be equal to the last bit.
 */
final class HeatCaches {
    private HeatCaches() {}

    /** Call it between ticks. */
    static void assertFresh(Sim sim, String when) {
        Conduction kept = sim.engine.conduction();
        Conduction fresh = kept.afresh();
        Conduction.Resolved a = fresh.refresh(sim.settings.heat(), sim.world.ambient);
        Conduction.Resolved b = kept.refresh(sim.settings.heat(), sim.world.ambient);
        for (Zone z : sim.engine.graph().zones()) {
            String zone = when + ": zone " + z.id() + "'s ";
            Conduction.ZoneLinks la = fresh.linksFor(z);
            Conduction.ZoneLinks lb = kept.linksFor(z);
            assertArrayEquals(la.cells(), lb.cells(), zone + "linked cells");
            assertArrayEquals(la.cellU(), lb.cellU(), zone + "links' U");
            assertArrayEquals(la.cellArea(), lb.cellArea(), zone + "links' area");
            assertEquals(la.sourceG(), lb.sourceG(), zone + "links to sources");
            assertEquals(la.sourceGT(), lb.sourceGT(), zone + "links to sources");
            assertEquals(la.groundG(), lb.groundG(), zone + "links to the ground");
        }
        assertArrayEquals(a.zones(), b.zones(), when + ": zones");
        assertArrayEquals(a.sourceG(), b.sourceG(), when + ": sources");
        assertArrayEquals(a.sourceGT(), b.sourceGT(), when + ": sources");
        assertArrayEquals(a.ambientG(), b.ambientG(), when + ": the ambient");
        assertArrayEquals(a.radiatingU(), b.radiatingU(), when + ": radiating walls");
        assertArrayEquals(a.radiatingArea(), b.radiatingArea(), when + ": radiating walls");
        assertArrayEquals(a.pairA(), b.pairA(), when + ": pairs");
        assertArrayEquals(a.pairB(), b.pairB(), when + ": pairs");
        assertArrayEquals(a.pairG(), b.pairG(), when + ": pairs");
    }
}
