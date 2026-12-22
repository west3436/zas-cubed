package io.github.west3436.zas.engine.scheduler;

import static io.github.west3436.zas.engine.scheduler.Sim.N2;
import static io.github.west3436.zas.engine.scheduler.Sim.O2;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.west3436.zas.engine.Ambient;
import io.github.west3436.zas.engine.Geometry;
import io.github.west3436.zas.engine.GeometryDeriver;
import io.github.west3436.zas.engine.GeometryPalette;
import io.github.west3436.zas.engine.SectionKeys;
import io.github.west3436.zas.engine.conservation.LedgerCategory;
import io.github.west3436.zas.engine.heat.HeatMath;
import io.github.west3436.zas.engine.heat.HeatSettings;
import java.util.BitSet;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Conduction through zone boundaries (HEAT-001, HEAT-011 to HEAT-013, HEAT-015, HEAT-008,
 * HEAT-006), radiation to a vacuum (HEAT-004) and rejection with heat (architecture §4.8).
 *
 * <p>Each test checks the exact step: a zone coupled to reservoirs of total conductance G at T_eq
 * moves as T' − T_eq = (T − T_eq)·e^(−G·dt/C), and two zones coupled by G close their difference
 * as ΔT' = ΔT·e^(−G·(1/C₁ + 1/C₂)·dt). Rooms are single cells in the middle of a section, so every
 * wall is a straight line of blocks.
 */
class HeatTest {
    private static final double CV_N2 = 20.8;
    private static final double CV_O2 = 21.0;

    private static final GeometryPalette.Builder BUILDER = GeometryPalette.builder();
    /** A solid block that barely conducts, so a test's other paths don't matter. */
    private static final int INSULATOR = BUILDER.intern(Geometry.SOLID.withThermal(1e-9, Double.NaN));

    private static final int WOOD = BUILDER.intern(Geometry.SOLID.withThermal(0.15, Double.NaN));
    private static final int LAVA = BUILDER.intern(Geometry.SOLID.withThermal(Double.NaN, 1450));
    /** A glass pane running north to south: sub-cell 0 is its west half, 1 its east half. */
    private static final int PANE = BUILDER.intern(pane().withThermal(5.8, Double.NaN));
    /** A solid block of U 0, which no heat crosses (HEAT-019). */
    private static final int NONE = BUILDER.intern(Geometry.SOLID.withThermal(0, Double.NaN));
    /** The pane, of U 0. */
    private static final int PANE_NONE = BUILDER.intern(pane().withThermal(0, Double.NaN));

    private static final GeometryPalette PALETTE = BUILDER.build();
    private static final int AIR = GeometryPalette.AIR_ID;
    private static final int SOLID = GeometryPalette.SOLID_ID;
    private static final double STONE = HeatSettings.DEFAULT.fallbackTransmittance();

    /** The room cell most tests use, in the middle of a section. */
    private static final int X = 8;

    private static final int Y = 72;
    private static final int Z = 8;

    private static Geometry pane() {
        BitSet s = new BitSet(GeometryDeriver.VOXELS);
        GeometryDeriver.fill(s, 7, 0, 0, 9, 16, 16);
        return GeometryDeriver.derive(s);
    }

    private static Sim sim(Ambient ambient, int background) {
        return new Sim(new TestWorld(ambient, background), PALETTE);
    }

    /** Adds nitrogen at a temperature. */
    private static void add(Sim sim, int x, int y, int z, double n2, double temperature) {
        sim.addSeqs.add(sim.pipeline.add(
                SectionKeys.block(x, y, z), Sim.moles(n2, 0), temperature, LedgerCategory.API, true, "test"));
    }

    private static double heatCapacity(ZoneView z) {
        return z.moles(N2) * CV_N2 + z.moles(O2) * CV_O2;
    }

    private static double dt(Sim sim) {
        return sim.settings.exchange().periodSeconds();
    }

    /**
     * Steps once and checks the zone at the point moved toward {@code teq} at conductance {@code g}.
     */
    private static void assertStep(Sim sim, int x, int y, int z, double g, double teq, String what) {
        ZoneView before = sim.zoneAt(x, y, z);
        assertNotNull(before, what + ": no zone");
        sim.step();
        ZoneView after = sim.zoneAt(x, y, z);
        double expected = teq + (before.temperature() - teq) * Math.exp(-g * dt(sim) / heatCapacity(before));
        assertEquals(expected, after.temperature(), 1e-7, what);
        assertTrue(Math.abs(after.temperature() - before.temperature()) > 1e-3, what + ": nothing moved");
    }

    /** HEAT-001, HEAT-012: a room conducts through one stone layer to the open air on every side. */
    @Test
    void heat_012_single_wall() {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        sim.world.room(X, Y, Z, X, Y, Z);
        add(sim, X, Y, Z, 30, 350);
        sim.step();
        // Six faces of 1 m², each through one block at U 1.7.
        assertStep(sim, X, Y, Z, 6 * STONE, Ambient.STANDARD_AIR.temperature(), "single wall");
    }

    /** HEAT-012: layers in series, 1/U = Σ 1/Uᵢ: stone inside, wood outside. */
    @Test
    void heat_012_layered_wall() {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        sim.world.box(X - 2, Y - 2, Z - 2, X + 2, Y + 2, Z + 2, WOOD);
        sim.world.room(X, Y, Z, X, Y, Z);
        add(sim, X, Y, Z, 30, 350);
        sim.step();
        double u = 1 / (1 / STONE + 1 / 0.15);
        assertEquals(u, HeatMath.series(STONE, 0.15), 1e-15);
        assertStep(sim, X, Y, Z, 6 * u, Ambient.STANDARD_AIR.temperature(), "stone and wood");
    }

    /** HEAT-015: a block with no U uses the configured fallback; a block with one ignores it. */
    @Test
    void heat_015_fallback_transmittance() {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        sim.settings = sim.settings.withHeat(HeatSettings.DEFAULT.withFallbackTransmittance(3.0));
        sim.world.room(X, Y, Z, X, Y, Z);
        sim.world.set(X + 1, Y, Z, WOOD); // one wall with its own U
        add(sim, X, Y, Z, 30, 350);
        sim.step();
        assertStep(sim, X, Y, Z, 5 * 3.0 + 0.15, Ambient.STANDARD_AIR.temperature(), "fallback 3.0");
    }

    /**
     * HEAT-011, far side a cell: two rooms either side of one stone block exchange heat through it,
     * conserving their energy.
     */
    @Test
    void heat_011_far_side_is_a_cell() {
        Sim sim = sim(Ambient.STANDARD_AIR, INSULATOR);
        sim.world.set(X - 1, Y, Z, AIR).set(X, Y, Z, SOLID).set(X + 1, Y, Z, AIR);
        add(sim, X - 1, Y, Z, 30, 400);
        add(sim, X + 1, Y, Z, 10, 250);
        sim.step();
        ZoneView a = sim.zoneAt(X - 1, Y, Z);
        ZoneView b = sim.zoneAt(X + 1, Y, Z);
        double ca = heatCapacity(a);
        double cb = heatCapacity(b);
        sim.step();
        ZoneView a2 = sim.zoneAt(X - 1, Y, Z);
        ZoneView b2 = sim.zoneAt(X + 1, Y, Z);
        double factor = Math.exp(-STONE * (1 / ca + 1 / cb) * dt(sim));
        assertEquals((a.temperature() - b.temperature()) * factor, a2.temperature() - b2.temperature(), 1e-6, "rate");
        assertEquals(
                ca * a.temperature() + cb * b.temperature(),
                ca * a2.temperature() + cb * b2.temperature(),
                1e-6,
                "energy");
    }

    /** HEAT-011, far side a heat source: a room beside a source block moves toward it at its U. */
    @Test
    void heat_011_far_side_is_a_heat_source() {
        Sim sim = sim(Ambient.STANDARD_AIR, INSULATOR);
        sim.world.set(X, Y, Z, AIR).set(X + 1, Y, Z, LAVA);
        add(sim, X, Y, Z, 30, 293.15);
        sim.step();
        // Directly against the source: its own layer only, so U = the fallback.
        assertStep(sim, X, Y, Z, STONE, 1450, "source");
        // Through one stone block: two layers in series.
        Sim walled = sim(Ambient.STANDARD_AIR, INSULATOR);
        walled.world.set(X, Y, Z, AIR).set(X + 1, Y, Z, SOLID).set(X + 2, Y, Z, LAVA);
        add(walled, X, Y, Z, 30, 293.15);
        walled.step();
        assertStep(walled, X, Y, Z, STONE / 2, 1450, "source behind a wall");
    }

    /**
     * HEAT-011, nothing within the wall thickness: each face conducts through the three layers to
     * the ground, at the ambient temperature.
     */
    @Test
    void heat_011_nothing_within_three_blocks_is_the_ground() {
        Ambient cold = Ambient.vacuum(250);
        Sim sim = sim(cold, SOLID);
        sim.world.set(X, Y, Z, AIR);
        add(sim, X, Y, Z, 30, 350);
        sim.step();
        assertStep(sim, X, Y, Z, 6 * STONE / 3, 250, "ground");
        // A thicker search finds nothing either, through more layers.
        Sim deep = sim(cold, SOLID);
        deep.settings = deep.settings.withHeat(HeatSettings.DEFAULT.withMaxThickness(5));
        deep.world.set(X, Y, Z, AIR);
        add(deep, X, Y, Z, 30, 350);
        deep.step();
        assertStep(deep, X, Y, Z, 6 * STONE / 5, 250, "ground at 5");
    }

    /**
     * ENV-006, ENV-017: a wall's conduction to the open air and the ground uses the ambient
     * temperature of the tick, without resolving the zone's links again.
     */
    @Test
    void env_006_conduction_follows_the_ambient_temperature_from_the_next_tick() {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        sim.world.room(X, Y, Z, X, Y, Z);
        add(sim, X, Y, Z, 30, 350);
        sim.step();
        for (double t : new double[] {250, 400, 280.5}) {
            sim.world.ambient = withTemperature(Ambient.STANDARD_AIR, t);
            assertStep(sim, X, Y, Z, 6 * STONE, t, "open air at " + t);
        }
        // To the ground, behind three layers of stone on every side.
        Sim ground = sim(Ambient.vacuum(250), SOLID);
        ground.world.set(X, Y, Z, AIR);
        add(ground, X, Y, Z, 30, 350);
        ground.step();
        for (double t : new double[] {200, 300.5}) {
            ground.world.ambient = Ambient.vacuum(t);
            assertStep(ground, X, Y, Z, 6 * STONE / 3, t, "ground at " + t);
        }
    }

    /** ENV-006: a zone beside a heat source and the ambient moves to the mean of the two, weighted by G. */
    @Test
    void env_006_a_changed_ambient_keeps_a_zones_heat_sources() {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        sim.world.room(X, Y, Z, X, Y, Z);
        sim.world.set(X + 1, Y, Z, LAVA);
        add(sim, X, Y, Z, 30, 350);
        sim.step();
        for (double t : new double[] {250, 400}) {
            sim.world.ambient = withTemperature(Ambient.STANDARD_AIR, t);
            double g = 5 * STONE + STONE;
            assertStep(sim, X, Y, Z, g, (5 * STONE * t + STONE * 1450) / g, "at " + t);
        }
    }

    /**
     * ENV-006: an ambient that loses or gains its gas changes what the walls do: an open-air wall
     * conducts to an ambient with gas and radiates to a vacuum.
     */
    @Test
    void env_006_a_wall_radiates_once_the_ambient_is_a_vacuum_and_conducts_again_after() {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        sim.world.room(X, Y, Z, X, Y, Z);
        add(sim, X, Y, Z, 30, 350);
        sim.step();
        assertStep(sim, X, Y, Z, 6 * STONE, Ambient.STANDARD_AIR.temperature(), "with gas");

        sim.world.ambient = Ambient.vacuum(250);
        ZoneView before = sim.zoneAt(X, Y, Z);
        sim.step();
        double t = before.temperature();
        double flux = HeatMath.radiativeFlux(STONE, t, 250, HeatSettings.DEFAULT.emissivity());
        double g = 6 * flux / (t - 250);
        double expected = 250 + (t - 250) * Math.exp(-g * dt(sim) / heatCapacity(before));
        assertEquals(expected, sim.zoneAt(X, Y, Z).temperature(), 1e-7, "radiating");

        sim.world.ambient = Ambient.STANDARD_AIR;
        assertStep(sim, X, Y, Z, 6 * STONE, Ambient.STANDARD_AIR.temperature(), "with gas again");
    }

    /**
     * ENV-017: an ambient changing every tick resolves no links, which is O(zones + links). Only one
     * that loses or gains all its gas does, since that's what decides whether a wall radiates.
     */
    @Test
    void env_017_a_changing_ambient_resolves_no_links_unless_it_turns_to_vacuum() {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        sim.world.room(X, Y, Z, X, Y, Z);
        add(sim, X, Y, Z, 30, 350);
        sim.steps(3);
        long resolutions = sim.engine.conduction().resolutions();
        for (int tick = 1; tick <= 20; tick++) {
            double scale = 1 + tick * 0.01;
            TreeMap<String, Double> pressures = new TreeMap<>();
            Ambient.STANDARD_AIR.partialPressures().forEach((gas, p) -> pressures.put(gas, p * scale));
            sim.world.ambient = new Ambient(pressures, 293.15 + tick);
            sim.step();
        }
        assertEquals(resolutions, sim.engine.conduction().resolutions(), "with gas throughout");
        for (int tick = 1; tick <= 5; tick++) {
            sim.world.ambient = Ambient.vacuum(100 + tick);
            sim.step();
        }
        assertEquals(resolutions + 1, sim.engine.conduction().resolutions(), "turning to vacuum, then staying one");
        sim.world.ambient = Ambient.STANDARD_AIR;
        sim.step();
        assertEquals(resolutions + 2, sim.engine.conduction().resolutions(), "with gas again");
    }

    /**
     * Four by four rooms, sharing walls of several blocks one and two thick, in chunks that come and go:
     * what the heat phase keeps between ticks equals the same found afresh, whatever changes.
     */
    @Test
    void links_kept_between_ticks_equal_ones_found_afresh() {
        Random random = new Random(11);
        int[] blocks = {AIR, AIR, SOLID, WOOD, INSULATOR, NONE, LAVA, PANE};
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        long away = 0;
        ChunkRecord saved = null;
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                sim.world.room(5 * i, 70, 5 * j, 5 * i + 3, 72, 5 * j + 2);
                add(sim, 5 * i, 70, 5 * j, 50 + random.nextInt(200), 200 + random.nextInt(300));
            }
        }
        sim.steps(2);
        for (int tick = 0; tick < 400; tick++) {
            for (int n = random.nextInt(3); n > 0; n--) {
                int x = random.nextInt(21) - 1;
                int y = 69 + random.nextInt(5);
                int z = random.nextInt(20) - 1;
                sim.world.set(x, y, z, blocks[random.nextInt(blocks.length)]);
            }
            if (tick % 40 == 15) {
                away = SectionKeys.chunk(random.nextInt(2), random.nextInt(2));
                saved = sim.unload(away);
            } else if (tick % 40 == 25) {
                sim.load(away, saved);
            }
            if (tick % 100 == 50) {
                sim.world.ambient = tick % 200 == 50 ? Ambient.VACUUM : Ambient.STANDARD_AIR;
            }
            sim.step();
            HeatCaches.assertFresh(sim, "tick " + tick);
        }
    }

    /** A room that forms beside another, in a tick a chunk elsewhere unloads in, is found through their wall. */
    @Test
    void links_follow_a_zone_that_forms_as_a_chunk_elsewhere_unloads() {
        Sim sim = sim(Ambient.VACUUM, INSULATOR);
        sim.world.set(X - 1, Y, Z, AIR).set(X, Y, Z, SOLID).set(X + 1, Y, Z, AIR);
        sim.world.set(80 + X, Y, Z, AIR); // in chunk (5, 0), so sections of (6, 0) are mirrored too
        add(sim, X - 1, Y, Z, 30, 400);
        add(sim, X + 1, Y, Z, 30, 400);
        add(sim, 80 + X, Y, Z, 30, 400);
        sim.steps(3);
        sim.pipeline.reset(SectionKeys.block(X + 1, Y, Z), -1, "test");
        sim.steps(2);
        assertNull(sim.zoneAt(X + 1, Y, Z), "the room wasn't reset");
        HeatCaches.assertFresh(sim, "after the reset");
        sim.unload(SectionKeys.chunk(6, 0));
        add(sim, X + 1, Y, Z, 30, 400);
        sim.step();
        assertNotNull(sim.zoneAt(X + 1, Y, Z), "the room didn't form again");
        HeatCaches.assertFresh(sim, "after the unload");
    }

    /** A block changing in one of 64 rooms has only the links into its section resolved again. */
    @Test
    void a_change_resolves_only_the_links_of_the_rooms_around_it() {
        Sim sim = sim(Ambient.STANDARD_AIR, SOLID);
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                sim.world.box(8 * i, 70, 8 * j, 8 * i + 6, 72, 8 * j + 6, AIR);
                add(sim, 8 * i, 70, 8 * j, 1000, 250 + 10 * i + j);
            }
        }
        sim.steps(3);
        Conduction heat = sim.engine.conduction();
        long resolutions = heat.resolutions();
        long before = heat.zoneResolutions();
        sim.world.set(19, 71, 19, WOOD); // in a section with 4 rooms, and 12 around them
        sim.step();
        assertEquals(resolutions + 1, heat.resolutions());
        long resolved = heat.zoneResolutions() - before;
        assertTrue(resolved > 0 && resolved <= 16, "rooms resolved: " + resolved);
        HeatCaches.assertFresh(sim, "after the change");
    }

    /** With conduction off, zones that come and go leave nothing behind for the phase that doesn't run. */
    @Test
    void changes_dont_pile_up_while_conduction_is_off() {
        Sim sim = sim(Ambient.VACUUM, AIR).withoutHeat();
        sim.world.room(X, Y, Z, X + 1, Y, Z);
        for (int i = 0; i < 20; i++) {
            add(sim, X, Y, Z, 30, 350);
            sim.step();
            assertNotNull(sim.zoneAt(X, Y, Z), "no zone");
            sim.pipeline.reset(SectionKeys.block(X, Y, Z), -1, "test");
            sim.world.set(X + 1, Y, Z, i % 2 == 0 ? SOLID : AIR);
            sim.step();
            assertNull(sim.zoneAt(X, Y, Z), "the zone wasn't reset");
        }
        assertEquals(0, sim.engine.conduction().pendingChanges());

        sim.settings = sim.settings.withHeat(HeatSettings.DEFAULT);
        add(sim, X, Y, Z, 30, 350);
        sim.step();
        HeatCaches.assertFresh(sim, "turned on again");
    }

    /**
     * Rooms in a vacuum with nothing leading out, their outer walls of U 0: whatever is built and broken
     * between them, the energy of their gas stays what it was, and so does the gas. The walls between
     * them are 2 by 2, or three of their blocks in a row would lead to the ground (HEAT-011).
     */
    @Test
    void energy_is_conserved_among_rooms_nothing_leads_out_of() {
        Random random = new Random(5);
        Sim sim = sim(Ambient.VACUUM, NONE);
        int[] walls = {AIR, SOLID, WOOD, NONE, PANE};
        double gas = 0;
        double energy = 0;
        for (int i = 0; i < 4; i++) {
            sim.world.box(4 * i, 70, 0, 4 * i + 2, 71, 1, AIR).box(4 * i + 3, 70, 0, 4 * i + 3, 71, 1, SOLID);
            double moles = 20 + random.nextInt(400);
            double temperature = 150 + random.nextInt(600);
            add(sim, 4 * i, 70, 0, moles, temperature);
            gas += moles;
            energy += moles * CV_N2 * temperature;
        }
        sim.world.box(15, 70, 0, 15, 71, 1, NONE);
        int least = Integer.MAX_VALUE;
        int most = 0;
        for (int tick = 0; tick < 600; tick++) {
            sim.step();
            if (tick % 3 == 0) {
                // Only between two rooms: a block broken where no room is would leave a hollow with no
                // zone, which walls radiate into as they do into space (HEAT-004).
                int x = 4 * random.nextInt(3) + 3;
                sim.world.set(x, 70 + random.nextInt(2), random.nextInt(2), walls[random.nextInt(walls.length)]);
            }
            double gasNow = 0;
            double energyNow = 0;
            for (ZoneView z : sim.snapshot().zones()) {
                gasNow += z.moles(N2);
                energyNow += heatCapacity(z) * z.temperature();
            }
            least = Math.min(least, sim.snapshot().zoneCount());
            most = Math.max(most, sim.snapshot().zoneCount());
            assertEquals(gas, gasNow, 1e-9 * gas, "the gas at tick " + tick);
            assertEquals(energy, energyNow, 1e-9 * energy, "the energy at tick " + tick);
        }
        assertTrue(least < most, "no room merged or split");
    }

    /**
     * CORE-052: a sealed room matching the air outside ends after its 60 s though its walls conduct
     * all along: with the air outside as it is, and with it going through its day.
     */
    @Test
    void core_052_a_room_at_the_ambient_ends_on_time_while_its_walls_conduct() {
        int without = secondsToEnd(true, 2, 0);
        assertEquals(60, without, 1, "with no conduction");
        assertEquals(without, secondsToEnd(false, 2, 0), "2 K off");
        assertEquals(without, secondsToEnd(false, 0.5, 2.5), "through a day of 1,200 s that swings by 2.5 K");
    }

    /** The seconds a sealed room {@code offset} K off standard air keeps its zone. */
    private static int secondsToEnd(boolean withoutHeat, double offset, double swing) {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        if (withoutHeat) {
            sim.withoutHeat();
        }
        sim.world.room(4, 68, 4, 8, 70, 8);
        // At the ambient, but for a trace that forms the zone.
        sim.add(5, 69, 5, 0, 0.001);
        sim.steps(2);
        heat(sim, 5, 69, 5, true, offset * heatCapacity(sim.zoneAt(5, 69, 5)));
        sim.step();
        double mean = Ambient.STANDARD_AIR.temperature();
        int seconds = 0;
        while (sim.zoneAt(5, 69, 5) != null && seconds < 1000) {
            sim.world.ambient =
                    withTemperature(Ambient.STANDARD_AIR, mean + swing * Math.sin(2 * Math.PI * seconds / 1200));
            sim.step();
            seconds++;
        }
        return seconds;
    }

    /**
     * CORE-052: conduction that takes a room away from the air outside starts its time over, as any
     * other change does.
     */
    @Test
    void core_052_a_room_conduction_takes_from_the_ambient_stays() {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        sim.world.room(X, Y, Z, X, Y, Z);
        sim.world.set(X + 1, Y, Z, LAVA);
        sim.add(X, Y, Z, 0, 0.001);
        sim.steps(200);
        ZoneView room = sim.zoneAt(X, Y, Z);
        assertNotNull(room, "it ended beside the lava");
        assertTrue(room.temperature() > Ambient.STANDARD_AIR.temperature() + 50, "the lava didn't warm it");
    }

    /**
     * HEAT-011: a room behind a wall whose far side is in a chunk that unloads conducts nothing through
     * that wall, whatever was behind it: what is there isn't known, and the room it was isn't open air.
     */
    @Test
    void heat_011_a_wall_into_an_unloaded_chunk_carries_no_heat() {
        Sim sim = sim(Ambient.VACUUM, INSULATOR);
        // Room a in chunk (0, 0), room b in chunk (1, 0), one stone block between them.
        sim.world.set(14, Y, Z, AIR).set(15, Y, Z, SOLID).set(16, Y, Z, AIR);
        add(sim, 14, Y, Z, 30, 400);
        add(sim, 16, Y, Z, 30, 400);
        sim.steps(3);
        assertEquals(400, sim.zoneAt(14, Y, Z).temperature(), 1e-3, "two rooms at one temperature");

        long chunk = SectionKeys.chunk(1, 0);
        ChunkRecord saved = sim.unload(chunk);
        sim.steps(20);
        assertNull(sim.zoneAt(16, Y, Z), "room b is still in memory");
        assertEquals(400, sim.zoneAt(14, Y, Z).temperature(), 1e-3, "room a radiated through the wall");

        // Once the chunk is back the two exchange heat again.
        sim.load(chunk, saved);
        sim.steps(3);
        heat(sim, 16, Y, Z, false, 1e5);
        sim.steps(20);
        assertTrue(sim.zoneAt(14, Y, Z).temperature() < 399, "the wall conducts nothing any more");
    }

    /**
     * HEAT-011: the same with a third room, which the unloaded chunk's border cuts, keeping room b's section
     * in memory. Its cells have no zone there, but that doesn't make them open air.
     */
    @Test
    void heat_011_a_wall_into_an_unloaded_chunk_kept_for_another_zone_carries_no_heat() {
        Sim sim = sim(Ambient.VACUUM, INSULATOR);
        sim.world.set(14, Y, Z, AIR).set(15, Y, Z, SOLID).set(16, Y, Z, AIR);
        sim.world.box(30, Y, Z, 33, Y, Z, AIR); // in chunks (1, 0) and (2, 0)
        add(sim, 14, Y, Z, 30, 400);
        add(sim, 16, Y, Z, 30, 400);
        add(sim, 31, Y, Z, 30, 400);
        sim.steps(3);
        long chunk = SectionKeys.chunk(1, 0);
        ChunkRecord saved = sim.unload(chunk);
        sim.steps(20);
        assertNull(sim.zoneAt(16, Y, Z), "room b is still in memory");
        assertTrue(sim.engine.mirror().contains(SectionKeys.sectionOfBlock(16, Y, Z)), "its section wasn't kept");
        assertEquals(400, sim.zoneAt(14, Y, Z).temperature(), 1e-3, "room a radiated through the wall");

        sim.load(chunk, saved);
        sim.steps(3);
        heat(sim, 16, Y, Z, false, 1e5);
        sim.steps(20);
        assertTrue(sim.zoneAt(14, Y, Z).temperature() < 399, "the wall conducts nothing any more");
    }

    /**
     * ENV-006, HEAT-011: a wall to the open air in an unloaded chunk whose section is kept carries nothing
     * while the chunk is away, and conducts again once it is back, with no zone changing there.
     */
    @Test
    void heat_011_a_wall_to_open_air_conducts_again_once_its_chunk_is_back() {
        Sim sim = sim(Ambient.vacuum(250), INSULATOR);
        sim.world.set(14, Y, Z, AIR).set(15, Y, Z, SOLID).set(16, Y, Z, AIR);
        sim.world.box(30, Y, Z, 33, Y, Z, AIR);
        add(sim, 14, Y, Z, 30, 400);
        add(sim, 31, Y, Z, 30, 400);
        sim.steps(3);
        long chunk = SectionKeys.chunk(1, 0);
        ChunkRecord saved = sim.unload(chunk);
        sim.step();
        double away = sim.zoneAt(14, Y, Z).temperature();
        assertTrue(away < 400 - 1e-3, "the wall radiates");
        sim.steps(20);
        assertEquals(away, sim.zoneAt(14, Y, Z).temperature(), 1e-3, "it radiated while the chunk was away");
        sim.load(chunk, saved);
        sim.steps(20);
        assertTrue(sim.zoneAt(14, Y, Z).temperature() < away - 1e-2, "it doesn't radiate any more");
    }

    private static Ambient withTemperature(Ambient ambient, double temperature) {
        return new Ambient(ambient.partialPressures(), temperature);
    }

    /** HEAT-013: the two halves of a pane, each in its own room, exchange heat at the pane's U. */
    @Test
    void heat_013_pane_partition() {
        Sim sim = sim(Ambient.STANDARD_AIR, INSULATOR);
        sim.world.set(X - 1, Y, Z, AIR).set(X, Y, Z, PANE).set(X + 1, Y, Z, AIR);
        add(sim, X - 1, Y, Z, 30, 400);
        add(sim, X + 1, Y, Z, 30, 250);
        sim.step();
        ZoneView a = sim.zoneAt(X - 1, Y, Z);
        ZoneView b = sim.zoneAt(X + 1, Y, Z);
        assertTrue(a.id() != b.id(), "the pane didn't keep the rooms apart");
        double ca = heatCapacity(a);
        double cb = heatCapacity(b);
        sim.step();
        ZoneView a2 = sim.zoneAt(X - 1, Y, Z);
        ZoneView b2 = sim.zoneAt(X + 1, Y, Z);
        // The pane's two cells face each other across its whole 1 m² cross-section.
        double factor = Math.exp(-5.8 * (1 / ca + 1 / cb) * dt(sim));
        assertEquals((a.temperature() - b.temperature()) * factor, a2.temperature() - b2.temperature(), 1e-6, "rate");
    }

    /** HEAT-008: a zone at 0.5 % of standard density beside lava keeps its temperature. */
    @Test
    void heat_008_near_vacuum_does_not_conduct() {
        Sim sim = sim(Ambient.VACUUM, INSULATOR);
        sim.world.set(X, Y, Z, AIR).set(X + 1, Y, Z, LAVA);
        double moles = 0.005 * HeatSettings.STANDARD_AIR_DENSITY * Geometry.FULL_VOLUME;
        add(sim, X, Y, Z, moles, 293.15);
        sim.steps(5);
        assertEquals(293.15, sim.zoneAt(X, Y, Z).temperature(), 1e-12, "a near-vacuum zone conducted");
        // At 2 % it does.
        add(sim, X, Y, Z, 3 * moles, 293.15);
        sim.steps(2);
        assertTrue(sim.zoneAt(X, Y, Z).temperature() > 293.2, "a 2 % zone didn't conduct");
    }

    /**
     * HEAT-004: a room with stone walls in a vacuum radiates from the walls' outer surfaces, each
     * face carrying U·(T − T_s) with T_s where that equals εσ(T_s⁴ − T_bg⁴).
     */
    @Test
    void heat_004_radiates_to_vacuum() {
        Sim sim = sim(Ambient.VACUUM, AIR);
        sim.world.room(X, Y, Z, X, Y, Z);
        add(sim, X, Y, Z, 30, 293.15);
        sim.step();
        ZoneView before = sim.zoneAt(X, Y, Z);
        double t = before.temperature();
        double bg = Ambient.COSMIC_BACKGROUND;
        double flux = HeatMath.radiativeFlux(STONE, t, bg, HeatSettings.DEFAULT.emissivity());
        assertTrue(flux > 0 && flux < STONE * (t - bg), "the flux isn't limited by radiation");
        // Each face's flux, as a conductance to the background over this tick.
        double g = 6 * flux / (t - bg);
        assertStep(sim, X, Y, Z, g, bg, "radiation");
    }

    /** Steps a few times and checks the zone at the point kept its temperature bit for bit. */
    private static void assertStill(Sim sim, int x, int y, int z, String what) {
        double before = sim.zoneAt(x, y, z).temperature();
        assertTrue(Double.isFinite(before), what + ": " + before + " K");
        sim.steps(5);
        ZoneView after = sim.zoneAt(x, y, z);
        assertEquals(before, after.temperature(), 0.0, what);
        assertTrue(Double.isFinite(after.moles(N2)), what + ": the gas");
    }

    /**
     * HEAT-019: a path with a layer of U 0 carries no heat, next to a path that does. Everything
     * round the room is of U 0; east of it are stone, then lava, and west of it stone, a block of U
     * 0, then lava.
     */
    @Test
    void heat_019_a_path_with_a_layer_of_0_carries_no_heat() {
        Sim sim = sim(Ambient.STANDARD_AIR, NONE);
        sim.world.set(X, Y, Z, AIR).set(X + 1, Y, Z, SOLID).set(X + 2, Y, Z, LAVA);
        sim.world.set(X - 1, Y, Z, SOLID).set(X - 3, Y, Z, LAVA);
        add(sim, X, Y, Z, 30, 293.15);
        sim.step();
        // The east path alone: two layers in series, U = 1.7 / 2.
        assertStep(sim, X, Y, Z, STONE / 2, 1450, "beside a path through U 0");

        // With the east path through U 0 as well, nothing moves.
        Sim none = sim(Ambient.STANDARD_AIR, NONE);
        none.world.set(X, Y, Z, AIR).set(X + 2, Y, Z, LAVA);
        none.world.set(X - 1, Y, Z, SOLID).set(X - 3, Y, Z, LAVA);
        add(none, X, Y, Z, 30, 293.15);
        none.step();
        assertStill(none, X, Y, Z, "every path through U 0");
    }

    /**
     * HEAT-019: rooms either side of a block or a pane of U 0 exchange nothing; rooms either side of
     * stone, next to them, do.
     */
    @Test
    void heat_019_rooms_either_side_of_a_layer_of_0_exchange_nothing() {
        Sim sim = sim(Ambient.STANDARD_AIR, NONE);
        sim.world.set(X - 1, Y, Z, AIR).set(X + 1, Y, Z, AIR); // a block of U 0 between them
        sim.world.set(X - 1, Y + 2, Z, AIR).set(X, Y + 2, Z, PANE_NONE).set(X + 1, Y + 2, Z, AIR);
        sim.world.set(X - 1, Y + 4, Z, AIR).set(X, Y + 4, Z, SOLID).set(X + 1, Y + 4, Z, AIR);
        for (int y : new int[] {Y, Y + 2, Y + 4}) {
            add(sim, X - 1, y, Z, 30, 400);
            add(sim, X + 1, y, Z, 10, 250);
        }
        sim.step();
        assertTrue(
                sim.zoneAt(X - 1, Y + 2, Z).id() != sim.zoneAt(X + 1, Y + 2, Z).id(), "the pane joined them");
        ZoneView a = sim.zoneAt(X - 1, Y + 4, Z);
        ZoneView b = sim.zoneAt(X + 1, Y + 4, Z);
        double[] apart = {
            sim.zoneAt(X - 1, Y, Z).temperature(),
            sim.zoneAt(X + 1, Y, Z).temperature(),
            sim.zoneAt(X - 1, Y + 2, Z).temperature(),
            sim.zoneAt(X + 1, Y + 2, Z).temperature()
        };
        sim.step();
        // Through stone: the pair closes its difference at U 1.7.
        double factor = Math.exp(-STONE * (1 / heatCapacity(a) + 1 / heatCapacity(b)) * dt(sim));
        ZoneView a2 = sim.zoneAt(X - 1, Y + 4, Z);
        ZoneView b2 = sim.zoneAt(X + 1, Y + 4, Z);
        assertEquals((a.temperature() - b.temperature()) * factor, a2.temperature() - b2.temperature(), 1e-6, "stone");
        // Through U 0: nothing, bit for bit.
        assertEquals(apart[0], sim.zoneAt(X - 1, Y, Z).temperature(), 0.0, "a block of U 0, the warm side");
        assertEquals(apart[1], sim.zoneAt(X + 1, Y, Z).temperature(), 0.0, "a block of U 0, the cold side");
        assertEquals(apart[2], sim.zoneAt(X - 1, Y + 2, Z).temperature(), 0.0, "a pane of U 0, the warm side");
        assertEquals(apart[3], sim.zoneAt(X + 1, Y + 2, Z).temperature(), 0.0, "a pane of U 0, the cold side");
    }

    /**
     * HEAT-019: a room walled with U 0 in a vacuum radiates nothing; one stone wall in its place
     * radiates as HEAT-004 says.
     */
    @Test
    void heat_019_a_wall_of_0_radiates_nothing_to_a_vacuum() {
        Sim sim = sim(Ambient.VACUUM, AIR);
        sim.world.box(X - 1, Y - 1, Z - 1, X + 1, Y + 1, Z + 1, NONE).set(X, Y, Z, AIR);
        sim.world.set(X + 1, Y, Z, SOLID);
        add(sim, X, Y, Z, 30, 293.15);
        sim.step();
        double t = sim.zoneAt(X, Y, Z).temperature();
        double bg = Ambient.COSMIC_BACKGROUND;
        double flux = HeatMath.radiativeFlux(STONE, t, bg, HeatSettings.DEFAULT.emissivity());
        assertStep(sim, X, Y, Z, flux / (t - bg), bg, "the stone wall alone");

        Sim none = sim(Ambient.VACUUM, AIR);
        none.world.box(X - 1, Y - 1, Z - 1, X + 1, Y + 1, Z + 1, NONE).set(X, Y, Z, AIR);
        add(none, X, Y, Z, 30, 293.15);
        none.step();
        assertStill(none, X, Y, Z, "walls of U 0 in a vacuum");
    }

    /**
     * HEAT-006: whatever the period, heat capacities and transmittances, two zones never cross
     * each other's temperature, and a zone beside a source never passes it.
     */
    @Test
    void heat_006_never_overshoots_in_the_engine() {
        Random random = new Random(6);
        for (int run = 0; run < 12; run++) {
            int u = BUILDER.intern(Geometry.SOLID.withThermal(Math.pow(10, -2 + 7 * random.nextDouble()), Double.NaN));
            Sim sim = new Sim(new TestWorld(Ambient.STANDARD_AIR, INSULATOR), BUILDER.build());
            sim.settings = sim.settings.withPeriodTicks(2 + random.nextInt(199));
            // Two rooms through the wall; a third, apart, through the wall from lava.
            sim.world.set(X - 1, Y, Z, AIR).set(X, Y, Z, u).set(X + 1, Y, Z, AIR);
            sim.world.set(X, Y + 3, Z, AIR).set(X + 1, Y + 3, Z, u).set(X + 2, Y + 3, Z, LAVA);
            add(sim, X - 1, Y, Z, 0.5 + random.nextDouble() * 100, 200 + random.nextDouble() * 200);
            add(sim, X + 1, Y, Z, 0.5 + random.nextDouble() * 100, 200 + random.nextDouble() * 200);
            add(sim, X, Y + 3, Z, 0.5 + random.nextDouble() * 100, 200 + random.nextDouble() * 200);
            sim.step();
            for (int k = 0; k < 6; k++) {
                ZoneView a = sim.zoneAt(X - 1, Y, Z);
                ZoneView b = sim.zoneAt(X + 1, Y, Z);
                ZoneView c = sim.zoneAt(X, Y + 3, Z);
                sim.step();
                ZoneView a2 = sim.zoneAt(X - 1, Y, Z);
                ZoneView b2 = sim.zoneAt(X + 1, Y, Z);
                ZoneView c2 = sim.zoneAt(X, Y + 3, Z);
                assertTrue(
                        Math.signum(b.temperature() - a.temperature()) * (b2.temperature() - a2.temperature()) >= -1e-9,
                        "run " + run + ": the rooms crossed");
                assertTrue(c2.temperature() >= c.temperature() - 1e-9, "run " + run + ": cooled beside lava");
                assertTrue(c2.temperature() <= 1450 + 1e-9, "run " + run + ": past the lava");
            }
        }
    }

    /**
     * Zones that exchanged heat are one component (architecture §4.8): when a chunk under one
     * unloads mid-tick, both are restored, so no energy is made or lost.
     */
    @Test
    void rejection_restores_both_sides_of_a_heat_link() {
        Sim sim = sim(Ambient.STANDARD_AIR, INSULATOR);
        // Room a in chunk (0, 0), room b in chunk (1, 0), one stone block between them.
        sim.world.set(14, Y, Z, AIR).set(15, Y, Z, SOLID).set(16, Y, Z, AIR);
        add(sim, 14, Y, Z, 30, 400);
        add(sim, 16, Y, Z, 30, 250);
        sim.step();
        ZoneView a = sim.zoneAt(14, Y, Z);
        ZoneView b = sim.zoneAt(16, Y, Z);
        sim.betweenCloseAndApply = s -> {
            s.world.unload(SectionKeys.chunk(0, 0));
            s.pipeline.chunkUnloaded(SectionKeys.chunk(0, 0));
            s.world.load(SectionKeys.chunk(0, 0));
            s.pipeline.chunkLoaded(SectionKeys.chunk(0, 0));
        };
        DimensionPipeline.Applied rejected = sim.step();
        sim.betweenCloseAndApply = s -> {};
        assertTrue(rejected.rejected() >= 1, "nothing was rejected");
        assertEquals(a, sim.zoneAt(14, Y, Z), "room a changed");
        assertEquals(b, sim.zoneAt(16, Y, Z), "room b kept heat its partner gave back");
        sim.step();
        assertTrue(sim.zoneAt(14, Y, Z).temperature() < a.temperature(), "heat didn't flow after the redo");
    }

    // ---- Heat operations (API-013, HEAT-010) --------------------------------------------

    /** Queues heat at a point's largest cell, as the API does. */
    private static long heat(Sim sim, int x, int y, int z, boolean add, double joules) {
        return sim.pipeline.heat(SectionKeys.block(x, y, z), -1, add, joules, true, "test");
    }

    /**
     * API-013: heat added to a zone raises it by ΔE/C; heat removed lowers it, and a removal of more
     * than it holds above the temperature floor delivers only that, leaving it at the floor.
     */
    @Test
    void api_013_heat_in_a_zone() {
        Sim sim = sim(Ambient.VACUUM, AIR).withoutHeat();
        sim.world.room(X, Y, Z, X, Y, Z);
        add(sim, X, Y, Z, 30, 300);
        sim.step();
        ZoneView zone = sim.zoneAt(X, Y, Z);
        double c = heatCapacity(zone);

        long added = heat(sim, X, Y, Z, true, 5000);
        sim.step();
        OpOutcome a = sim.outcomes.get(added);
        assertEquals(OpOutcome.Outcome.ZONE, a.outcome());
        assertEquals(zone.id(), a.zoneId());
        assertEquals(5000, a.energy(), 0, "energy taken");
        assertEquals(300 + 5000 / c, sim.zoneAt(X, Y, Z).temperature(), 1e-9, "added");
        assertEquals(sim.zoneAt(X, Y, Z).temperature(), a.temperature(), 0, "the zone's temperature after");

        long removed = heat(sim, X, Y, Z, false, 2000);
        sim.step();
        assertEquals(2000, sim.outcomes.get(removed).energy(), 0, "energy delivered");
        assertEquals(300 + 3000 / c, sim.zoneAt(X, Y, Z).temperature(), 1e-9, "removed");

        double floor = Sim.CONFIG.temperatureFloor();
        double held = (sim.zoneAt(X, Y, Z).temperature() - floor) * c;
        long drained = heat(sim, X, Y, Z, false, 2 * held);
        sim.step();
        assertEquals(held, sim.outcomes.get(drained).energy(), 1e-6, "more than the zone holds");
        assertEquals(floor, sim.zoneAt(X, Y, Z).temperature(), 1e-9, "below the floor");
    }

    /**
     * HEAT-010: heat added or removed at an open point goes to the ambient: all of it is taken or
     * supplied, the result reports the ambient, and no zone forms.
     */
    @Test
    void heat_010_heat_at_open_air() {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR);
        long added = heat(sim, X, Y, Z, true, 5000);
        long removed = heat(sim, X, Y, Z, false, 7000);
        sim.steps(3);
        OpOutcome a = sim.outcomes.get(added);
        OpOutcome r = sim.outcomes.get(removed);
        assertNotNull(a, "the addition didn't complete");
        assertNotNull(r, "the removal didn't complete");
        assertEquals(OpOutcome.Outcome.AMBIENT, a.outcome());
        assertEquals(OpOutcome.Outcome.AMBIENT, r.outcome());
        assertEquals(5000, a.energy(), 0);
        assertEquals(7000, r.energy(), 0);
        assertEquals(Ambient.STANDARD_AIR.temperature(), r.temperature(), 0, "the ambient's temperature");
        assertEquals(-1, a.component(), "the ambient isn't a component");
        assertNull(sim.zoneAt(X, Y, Z), "a zone formed in the open air");
        assertEquals(0, sim.snapshot().zoneCount(), "a zone formed");
    }

    /** CORE-055: heating an enclosed, unzoned room through the API forms its zone. */
    @Test
    void heat_forms_a_zone_in_an_enclosed_room() {
        Sim sim = sim(Ambient.STANDARD_AIR, AIR).withoutHeat();
        sim.world.room(X, Y, Z, X, Y, Z);
        long added = heat(sim, X, Y, Z, true, 1000);
        sim.steps(3);
        OpOutcome a = sim.outcomes.get(added);
        assertNotNull(a, "the addition didn't complete");
        assertEquals(OpOutcome.Outcome.ZONE, a.outcome());
        assertEquals(1000, a.energy(), 0);
        assertTrue(
                sim.zoneAt(X, Y, Z).temperature() > Ambient.STANDARD_AIR.temperature() + 1,
                "the new zone wasn't heated");
    }

    /**
     * A heat operation in a rejected component is undone with it and runs again in the next tick,
     * once (CORE-070, CORE-074).
     */
    @Test
    void rejected_heat_runs_again_once() {
        Sim sim = sim(Ambient.VACUUM, AIR).withoutHeat();
        sim.world.room(X, Y, Z, X, Y, Z);
        add(sim, X, Y, Z, 30, 300);
        sim.step();
        double c = heatCapacity(sim.zoneAt(X, Y, Z));
        long seq = heat(sim, X, Y, Z, true, 3000);
        sim.betweenCloseAndApply = s -> {
            s.world.unload(SectionKeys.chunk(0, 0));
            s.pipeline.chunkUnloaded(SectionKeys.chunk(0, 0));
            s.world.load(SectionKeys.chunk(0, 0));
            s.pipeline.chunkLoaded(SectionKeys.chunk(0, 0));
        };
        DimensionPipeline.Applied rejected = sim.step();
        sim.betweenCloseAndApply = s -> {};
        assertEquals(1, rejected.rejected(), "the component wasn't rejected");
        assertNull(sim.outcomes.get(seq), "the rejected operation completed");
        assertEquals(300, sim.zoneAt(X, Y, Z).temperature(), 1e-9, "the heat wasn't undone");
        sim.step();
        assertEquals(1, sim.completions.get(seq));
        assertEquals(300 + 3000 / c, sim.zoneAt(X, Y, Z).temperature(), 1e-9, "heat was lost or doubled");
    }

    /** A heat operation keeps its energy and sub-cell, and rejects a negative amount. */
    @Test
    void heat_operations_are_checked() {
        GasOp op = GasOp.heat(1, SectionKeys.block(1, 2, 3), 1, false, 42, true, "test");
        assertEquals(GasOp.Kind.REMOVE_HEAT, op.kind());
        assertTrue(op.kind().isHeat());
        assertEquals(42, op.energy(), 0);
        assertEquals(1, op.sub());
        assertEquals(0, op.gasCount());
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> GasOp.heat(1, SectionKeys.block(1, 2, 3), -1, true, -1, true, "test"));
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> GasOp.heat(1, SectionKeys.block(1, 2, 3), -1, true, Double.NaN, true, "test"));
    }

    /** The same world gives the same temperatures, bit for bit (CORE-044). */
    @Test
    void heat_runs_are_identical() {
        double[] first = run();
        double[] second = run();
        assertEquals(first[0], second[0], 0.0);
        assertEquals(first[1], second[1], 0.0);
    }

    private static double[] run() {
        Sim sim = sim(Ambient.VACUUM, AIR);
        sim.world.room(X - 3, Y, Z, X + 3, Y + 1, Z + 1);
        sim.world
                .set(X, Y, Z, SOLID)
                .set(X, Y + 1, Z, SOLID)
                .set(X, Y, Z + 1, PANE)
                .set(X, Y + 1, Z + 1, LAVA);
        add(sim, X - 2, Y, Z, 40, 300);
        add(sim, X + 2, Y, Z, 20, 260);
        sim.steps(20);
        return new double[] {
            sim.zoneAt(X - 2, Y, Z).temperature(), sim.zoneAt(X + 2, Y, Z).temperature()
        };
    }
}
