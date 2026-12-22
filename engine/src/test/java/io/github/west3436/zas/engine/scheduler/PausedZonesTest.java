package io.github.west3436.zas.engine.scheduler;

import static io.github.west3436.zas.engine.scheduler.Sim.N2;
import static io.github.west3436.zas.engine.scheduler.Sim.O2;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.west3436.zas.engine.Ambient;
import io.github.west3436.zas.engine.SectionKeys;
import io.github.west3436.zas.engine.conservation.ConservationReport;
import io.github.west3436.zas.engine.conservation.LedgerCategory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Paused zones (GEO-030 to GEO-038, architecture §4.6), driven through the pipeline with chunks
 * unloading and loading as the server would.
 */
class PausedZonesTest {
    private static final double EPS = 1e-9;
    private static final long WEST = SectionKeys.chunk(0, 0);
    private static final long EAST = SectionKeys.chunk(1, 0);

    /** A sealed room from x 12 to 19, across the border of chunks (0, 0) and (1, 0), with gas in it. */
    private static Sim spanningRoom(Ambient ambient) {
        Sim sim = new Sim(ambient).withoutHeat();
        sim.world.room(12, 64, 1, 19, 66, 3);
        sim.add(13, 65, 2, 40, 10);
        sim.step();
        assertNotNull(sim.zoneAt(13, 65, 2));
        assertEquals(sim.zoneAt(13, 65, 2), sim.zoneAt(18, 65, 2));
        return sim;
    }

    private static void assertSameState(ZoneView expected, ZoneView actual) {
        assertEquals(expected.id(), actual.id(), "id");
        assertEquals(expected.cellCount(), actual.cellCount(), "cells");
        assertEquals(expected.volume(), actual.volume(), "volume");
        assertArrayEquals(expected.moles(), actual.moles(), "moles");
        assertEquals(expected.temperature(), actual.temperature(), "temperature");
    }

    /** A zone with a cell in an unloaded chunk pauses as a whole: nothing in it changes (GEO-030). */
    @Test
    void geo_030_zone_in_unloaded_chunk_pauses() {
        Sim sim = spanningRoom(Ambient.VACUUM);
        sim.world.set(11, 65, 2, TestWorld.AIR); // a hole in the west wall: it vents
        sim.step();
        ZoneView venting = sim.zoneAt(13, 65, 2);
        assertTrue(venting.breached());
        assertFalse(venting.paused());

        sim.unload(EAST);
        sim.step();
        ZoneView paused = sim.zoneAt(13, 65, 2);
        assertTrue(paused.paused(), "the zone didn't pause");
        assertSameState(venting, paused);
        for (int i = 0; i < 10; i++) {
            sim.step();
        }
        assertTrue(sim.zoneAt(13, 65, 2).paused());
        assertSameState(venting, sim.zoneAt(13, 65, 2));
    }

    /** A paused zone resumes with its mixture unchanged once its chunks load (GEO-033). */
    @Test
    void geo_033_resumes_unchanged() {
        Sim sim = spanningRoom(Ambient.VACUUM);
        ZoneView before = sim.zoneAt(13, 65, 2);
        ChunkRecord saved = sim.unload(EAST);
        sim.steps(3);
        sim.add(13, 65, 2, 5, 0); // voided
        sim.steps(2);
        sim.load(EAST, saved);
        sim.step();
        ZoneView after = sim.zoneAt(13, 65, 2);
        assertFalse(after.paused(), "the zone didn't resume");
        assertSameState(before, after);
    }

    /** Gas sent into a paused zone is voided, and the checker records it (GEO-036). */
    @Test
    void geo_036_gas_into_paused_zone_is_voided() {
        Sim sim = spanningRoom(Ambient.VACUUM);
        ZoneView before = sim.zoneAt(13, 65, 2);
        sim.unload(EAST);
        sim.step();
        long seq = sim.add(13, 65, 2, 5, 1);
        DimensionPipeline.Applied a = sim.step();
        OpOutcome o = sim.outcomes.get(seq);
        assertEquals(OpOutcome.Outcome.UNRESOLVED, o.outcome());
        assertEquals(before.id(), o.zoneId());
        assertEquals(5, o.moved(N2), EPS);
        assertEquals(1, o.moved(O2), EPS);
        assertSameState(before, sim.zoneAt(13, 65, 2));
        ConservationReport report = a.conservation();
        assertTrue(report.conserved());
        assertEquals(5, report.voided(N2), EPS);
        assertEquals(1, report.voided(O2), EPS);
    }

    /** Gas drawn from a paused zone is supplied at its last-known state without depleting it (GEO-038). */
    @Test
    void geo_038_paused_zone_supplies_without_depleting() {
        Sim sim = spanningRoom(Ambient.VACUUM);
        ZoneView before = sim.zoneAt(13, 65, 2);
        ChunkRecord saved = sim.unload(EAST);
        sim.step();
        long seq = sim.remove(13, 65, 2, 3, 100);
        DimensionPipeline.Applied a = sim.step();
        OpOutcome o = sim.outcomes.get(seq);
        assertEquals(OpOutcome.Outcome.UNRESOLVED, o.outcome());
        assertEquals(3, o.moved(N2), EPS);
        assertEquals(before.moles(O2), o.moved(O2), EPS, "more than the zone holds");
        assertEquals(before.temperature(), o.temperature(), EPS);
        assertEquals(3, a.conservation().supplied(N2), EPS);
        sim.load(EAST, saved);
        sim.step();
        assertSameState(before, sim.zoneAt(13, 65, 2));
    }

    /**
     * Breaking a wall of a paused zone in its loaded part is held, and applies when the zone
     * resumes (GEO-037).
     */
    @Test
    void geo_037_changes_to_paused_zone_are_held() {
        Sim sim = spanningRoom(Ambient.VACUUM);
        ChunkRecord saved = sim.unload(EAST);
        sim.step();
        sim.world.set(11, 65, 2, TestWorld.AIR);
        sim.step();
        ZoneView held = sim.zoneAt(13, 65, 2);
        assertTrue(held.paused());
        assertFalse(held.breached(), "the change applied while paused");
        assertArrayEquals(new long[] {SectionKeys.block(11, 65, 2)}, sim.pipeline.heldBlocks());
        sim.load(EAST, saved);
        sim.step();
        ZoneView resumed = sim.zoneAt(13, 65, 2);
        assertFalse(resumed.paused());
        assertTrue(resumed.breached(), "the held change didn't apply on resuming");
        assertEquals(0, sim.pipeline.heldBlocks().length);
    }

    /**
     * An active zone across an edge from a paused one exchanges with the paused zone's last-known
     * state, which doesn't change (GEO-035, GEO-036, GEO-038).
     */
    @Test
    void geo_035_active_zone_sees_paused_zone_last_known_state() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(12, 64, 1, 19, 66, 3); // B, across both chunks
        sim.world.room(4, 64, 1, 10, 66, 3); // A, west only; they share the wall at x = 11
        sim.add(13, 65, 2, 80, 0);
        sim.add(5, 65, 2, 1, 0);
        sim.step();
        sim.world.set(11, 65, 2, TestWorld.AIR);
        sim.step();
        assertTrue(sim.zoneAt(5, 65, 2).zoneEdges() == 1, "no edge between the rooms");
        sim.unload(EAST);
        sim.step();
        ZoneView paused = sim.zoneAt(13, 65, 2);
        assertTrue(paused.paused());
        double a = sim.zoneAt(5, 65, 2).moles(N2);
        DimensionPipeline.Applied step = sim.step();
        assertFalse(sim.zoneAt(5, 65, 2).paused());
        assertTrue(sim.zoneAt(5, 65, 2).moles(N2) > a, "the active zone didn't draw from the paused one");
        assertSameState(paused, sim.zoneAt(13, 65, 2));
        assertTrue(
                step.conservation().recorded(io.github.west3436.zas.engine.conservation.LedgerCategory.PAUSED, N2) > 0);
    }

    /**
     * A zone that opens onto a region reaching an unloaded chunk pauses, and resumes once the
     * region can be classified (GEO-026).
     */
    @Test
    void geo_026_breach_into_unresolved_region_pauses_zone() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(4, 64, 1, 10, 66, 3); // A, in the west chunk
        sim.world.room(12, 64, 1, 19, 66, 3); // B, unzoned, across both chunks
        sim.add(5, 65, 2, 30, 0);
        sim.step();
        ZoneView a = sim.zoneAt(5, 65, 2);
        assertNull(sim.zoneAt(13, 65, 2));
        ChunkRecord saved = sim.unload(EAST);
        assertNull(saved, "the east chunk holds no zone");
        sim.step();
        sim.world.set(11, 65, 2, TestWorld.AIR);
        sim.step();
        assertTrue(sim.zoneAt(5, 65, 2).paused(), "the zone didn't pause at the unresolved breach");
        sim.steps(2);
        assertSameState(a, sim.zoneAt(5, 65, 2));
        sim.load(EAST, null);
        sim.steps(3);
        ZoneView joined = sim.zoneAt(5, 65, 2);
        assertFalse(joined.paused(), "the zone didn't resume");
        assertEquals(joined.id(), sim.zoneAt(18, 65, 2).id(), "the pocket didn't join");
        assertEquals(30, joined.moles(N2), EPS);
    }

    /**
     * A chunk unloads with a change held in it for a zone that's paused (GEO-037). That held change
     * isn't news of the chunk: it stays unloaded, and a zone with cells in it stays paused (GEO-030).
     * This is the case behind seed 3 of the integrity fuzz (NFR-010): zones ran on in the unloaded
     * chunk, so their gas no longer matched its saved shares.
     */
    @Test
    void geo_030_a_chunk_that_unloads_with_a_held_change_stays_unloaded() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(12, 68, 1, 19, 70, 3); // across the west and east chunks
        sim.world.room(-4, 68, 8, 3, 70, 10); // across the west chunk and the one beyond it
        sim.add(13, 69, 2, 30, 0);
        sim.add(1, 69, 9, 10, 0);
        sim.steps(2);
        sim.unload(EAST);
        sim.step();
        sim.world.set(11, 69, 2, TestWorld.AIR); // beside the first room, which is paused: held
        sim.step();
        assertArrayEquals(new long[] {SectionKeys.block(11, 69, 2)}, sim.pipeline.heldBlocks());
        sim.unload(WEST);
        sim.steps(3);
        assertTrue(sim.engine.mirror().isChunkUnloaded(WEST), "the chunk counts as loaded");
        assertTrue(sim.zoneAt(1, 69, 9).paused(), "the zone with cells in the chunk isn't paused");
    }

    /**
     * A, x 4 to 10 in the west chunk, breached at x 11 into B, x 12 to 19 and unzoned, which is long and
     * runs into the unloaded east chunks: A is paused at the breach (GEO-026). Their ceiling is at the
     * bottom of a section neither has cells in.
     */
    private static Sim heldBreach() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(4, 77, 1, 10, 79, 3);
        sim.world.room(12, 77, 1, 19, 79, 40);
        sim.add(5, 78, 2, 30, 0);
        sim.step();
        for (int z = 0; z < 3; z++) {
            sim.unload(SectionKeys.chunk(1, z));
        }
        sim.step();
        sim.world.set(11, 78, 2, TestWorld.AIR);
        sim.steps(6);
        assertTrue(sim.zoneAt(5, 78, 2).paused(), "the zone didn't pause at the breach");
        return sim;
    }

    /** Nothing can change what a held breach's fill finds until a chunk loads, so none runs (GEO-026). */
    @Test
    void geo_026_a_held_breach_is_left_alone_until_its_chunks_load() {
        Sim sim = heldBreach();
        List<Long> fills = new ArrayList<>();
        sim.engine.classifier().onFill(fills::add);
        int captures = sim.world.captures;
        double gas = sim.zoneAt(5, 78, 2).moles(N2);
        sim.steps(20);
        assertEquals(List.of(), fills, "fills while nothing changed");
        assertEquals(captures, sim.world.captures, "sections captured while nothing changed");
        sim.world.set(200, 64, 200, TestWorld.SOLID); // nowhere near
        sim.steps(2);
        assertEquals(List.of(), fills, "fills for a change elsewhere");
        assertTrue(sim.zoneAt(5, 78, 2).paused());

        for (int z = 0; z < 3; z++) {
            sim.load(SectionKeys.chunk(1, z), null);
        }
        sim.steps(4);
        ZoneView joined = sim.zoneAt(5, 78, 2);
        assertFalse(joined.paused(), "the zone didn't resume");
        assertEquals(63 + 1 + 8 * 3 * 40, joined.cellCount(), "the room beyond didn't join");
        assertEquals(gas, joined.moles(N2), EPS);
    }

    /** A wall across the region, far from the zone, leaves a pocket that joins it with no chunk loading. */
    @Test
    void geo_026_a_held_breach_walled_off_from_its_unloaded_chunk_resolves() {
        Sim sim = heldBreach();
        double gas = sim.zoneAt(5, 78, 2).moles(N2);
        sim.world.box(15, 77, 1, 15, 79, 40, TestWorld.SOLID);
        sim.steps(3);
        ZoneView joined = sim.zoneAt(5, 78, 2);
        assertFalse(joined.paused(), "the zone didn't resume");
        assertEquals(63 + 1 + 3 * 3 * 40, joined.cellCount(), "the pocket didn't join");
        assertEquals(gas, joined.moles(N2), EPS);
    }

    /** A hole in the region's ceiling, in a section the fill never reached, lets the zone vent (GEO-025). */
    @Test
    void geo_026_a_held_breach_opened_to_the_sky_vents() {
        Sim sim = heldBreach();
        double gas = sim.zoneAt(5, 78, 2).moles(N2);
        sim.world.set(13, 80, 38, TestWorld.AIR);
        sim.steps(20);
        ZoneView venting = sim.zoneAt(5, 78, 2);
        assertFalse(venting.paused(), "the zone didn't resume");
        assertTrue(venting.breached());
        assertTrue(venting.moles(N2) < gas, "it doesn't vent");
    }

    /**
     * A zone whose chunks have unloaded stays in memory for a loaded zone it exchanges with (GEO-035), and
     * goes once that one does, with no other chunk unloading.
     */
    @Test
    void geo_035_a_zone_kept_for_its_neighbour_goes_after_it() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(4, 64, 1, 14, 66, 3); // A, in the west chunk
        sim.world.room(16, 64, 1, 20, 66, 3); // B, in the east chunk; they share the wall at x = 15
        sim.add(5, 65, 2, 80, 0);
        sim.add(17, 65, 2, 1, 0);
        sim.step();
        long b = sim.zoneAt(17, 65, 2).id();
        sim.world.set(15, 65, 2, TestWorld.AIR);
        sim.step();
        assertEquals(sim.zoneAt(5, 65, 2).id(), sim.zoneAt(15, 65, 2).id(), "the opening isn't A's");
        ChunkRecord saved = sim.unload(EAST);
        sim.steps(3);
        assertTrue(sim.zoneAt(17, 65, 2).paused());
        ZoneView kept = sim.zoneAt(17, 65, 2);

        sim.pipeline.reset(SectionKeys.block(5, 65, 2), -1, "test");
        sim.steps(2);
        assertNull(sim.engine.graph().zone(b), "the zone is still in memory");
        sim.load(EAST, saved);
        sim.steps(3);
        assertEquals(b, sim.zoneAt(17, 65, 2).id());
        assertEquals(kept.moles(N2), sim.zoneAt(17, 65, 2).moles(N2), EPS, "the gas it unloaded with");
    }

    /** The mirror knows which chunks beside a zone are unloaded, and forgets those nothing is near. */
    @Test
    void unloaded_chunks_are_forgotten_once_no_zone_is_near() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(4, 64, 1, 10, 66, 3); // in the west chunk
        sim.world.room(84, 64, 1, 90, 66, 3); // in chunk (5, 0)
        sim.add(5, 65, 2, 30, 0);
        sim.add(85, 65, 2, 30, 0);
        sim.steps(2);
        sim.unload(EAST);
        sim.unload(SectionKeys.chunk(5, 0));
        long seq = sim.add(165, 65, 2, 1, 0);
        sim.unload(SectionKeys.chunk(10, 0));
        sim.steps(3);
        assertEquals(OpOutcome.Outcome.UNRESOLVED, sim.outcomes.get(seq).outcome());
        SectionMirror mirror = sim.engine.mirror();
        assertTrue(mirror.isChunkUnloaded(EAST), "beside a zone");
        assertFalse(mirror.isChunkUnloaded(SectionKeys.chunk(5, 0)), "a chunk whose zone left memory with it");
        assertFalse(mirror.isUnloaded(SectionKeys.sectionOfBlock(165, 65, 2)), "a section only asked for once");

        sim.unload(WEST);
        sim.steps(3);
        assertFalse(mirror.hasUnloadedChunks(), "no zone is left");
    }

    /** A chunk saves again when a change in it comes to be held and when it stops, not all the while (DATA-010). */
    @Test
    void geo_037_a_held_change_marks_its_chunk_once() {
        Sim sim = spanningRoom(Ambient.VACUUM);
        ChunkRecord saved = sim.unload(EAST);
        sim.steps(2);
        sim.world.set(11, 65, 2, TestWorld.AIR);
        assertArrayEquals(new long[] {WEST}, sim.step().changedChunks(), "as the change comes to be held");
        for (int i = 0; i < 5; i++) {
            assertArrayEquals(new long[0], sim.step().changedChunks(), "while it stays held");
        }
        sim.load(EAST, saved);
        DimensionPipeline.Applied resumed = sim.step();
        assertEquals(0, sim.pipeline.heldBlocks().length);
        assertTrue(Arrays.binarySearch(resumed.changedChunks(), WEST) >= 0, "as it stops being held");
    }

    /** An operation that forms no zone is unresolved in an unloaded chunk too, whether or not a zone was ever near. */
    @Test
    void geo_024_an_operation_in_an_unloaded_chunk_is_unresolved_though_it_forms_no_zone() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(84, 64, 1, 90, 66, 3); // in chunk (5, 0)
        sim.add(85, 65, 2, 30, 0);
        sim.steps(2);
        sim.unload(SectionKeys.chunk(5, 0));
        sim.unload(SectionKeys.chunk(10, 0));
        sim.steps(3);
        for (int x : new int[] {85, 165}) {
            long seq = sim.pipeline.add(
                    SectionKeys.block(x, 65, 2), Sim.moles(1, 0), 293.15, LedgerCategory.API, false, "test");
            sim.addSeqs.add(seq);
            sim.steps(2);
            assertEquals(OpOutcome.Outcome.UNRESOLVED, sim.outcomes.get(seq).outcome(), "at x " + x);
        }
    }

    /** A zone-triggering operation in a room that reaches an unloaded chunk is unresolved (GEO-024). */
    @Test
    void geo_024_fill_reaching_unloaded_chunk_is_unresolved() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(12, 64, 1, 19, 66, 3);
        sim.unload(EAST);
        long seq = sim.add(13, 65, 2, 10, 0);
        sim.steps(2);
        assertEquals(OpOutcome.Outcome.UNRESOLVED, sim.outcomes.get(seq).outcome());
        assertNull(sim.zoneAt(13, 65, 2));
        sim.load(EAST, null);
        long again = sim.add(13, 65, 2, 10, 0);
        sim.steps(3);
        assertEquals(OpOutcome.Outcome.ZONE, sim.outcomes.get(again).outcome());
        assertEquals(10, sim.zoneAt(18, 65, 2).moles(N2), EPS);
    }

    /**
     * The same room, with another zone keeping the east chunk's section mirrored. The section being
     * there doesn't make the chunk known: the fill is still unresolved (GEO-024).
     */
    @Test
    void geo_024_a_section_kept_for_another_zone_leaves_a_fill_unresolved() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(12, 68, 1, 19, 70, 3);
        sim.world.room(28, 68, 8, 35, 70, 10);
        sim.add(29, 69, 9, 10, 0);
        sim.steps(2);
        ChunkRecord saved = sim.unload(EAST);
        sim.step();
        assertTrue(sim.engine.mirror().contains(SectionKeys.sectionOfBlock(16, 69, 2)), "the section wasn't kept");
        long seq = sim.add(13, 69, 2, 10, 0);
        sim.steps(3);
        assertEquals(OpOutcome.Outcome.UNRESOLVED, sim.outcomes.get(seq).outcome());
        assertNull(sim.zoneAt(13, 69, 2));
        sim.load(EAST, saved);
        long again = sim.add(13, 69, 2, 10, 0);
        sim.steps(3);
        assertEquals(OpOutcome.Outcome.ZONE, sim.outcomes.get(again).outcome());
        assertEquals(10, sim.zoneAt(18, 69, 2).moles(N2), EPS);
    }

    /**
     * A breach is still being classified when the chunk it's in unloads, and it's mended meanwhile. The
     * seed waits for the chunk without holding the zone back, so the mend applies as the chunk loads, and
     * the room beyond doesn't join (GEO-013).
     */
    @Test
    void geo_013_a_breach_mended_while_unloaded_doesnt_wait_for_its_classification() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(12, 68, 1, 18, 70, 3); // across the west and east chunks
        sim.world.room(20, 68, 1, 24, 70, 63); // unzoned; its far wall is beyond what the first operation fetches
        sim.add(13, 69, 2, 30, 0);
        sim.steps(2);
        sim.world.set(19, 69, 2, TestWorld.AIR);
        sim.step();
        assertNull(sim.zoneAt(22, 69, 2), "the breach didn't wait for the section");
        ChunkRecord saved = sim.unload(EAST);
        sim.steps(2);
        sim.world.set(19, 69, 2, TestWorld.SOLID);
        sim.load(EAST, saved);
        sim.steps(2);
        ZoneView zone = sim.zoneAt(13, 69, 2);
        assertFalse(zone.paused(), "the zone didn't resume");
        assertNull(sim.zoneAt(22, 69, 2), "the room beyond the mended wall joined");
        assertEquals(63, zone.cellCount(), "the zone's cells");
    }

    /**
     * A zone breaks into that room. It pauses, as it would with the section gone, and the room joins it
     * once the east chunk loads; there is no block change there to classify it then (GEO-026).
     */
    @Test
    void geo_026_a_section_kept_for_another_zone_leaves_a_breach_held() {
        Sim sim = new Sim(Ambient.VACUUM).withoutHeat();
        sim.world.room(4, 68, 1, 10, 70, 3); // A, in the west chunk
        sim.world.room(12, 68, 1, 19, 70, 3); // B, unzoned, across both chunks
        sim.world.room(28, 68, 8, 35, 70, 10);
        sim.add(5, 69, 2, 30, 0);
        sim.add(29, 69, 9, 10, 0);
        sim.steps(2);
        ChunkRecord saved = sim.unload(EAST);
        sim.step();
        assertTrue(sim.engine.mirror().contains(SectionKeys.sectionOfBlock(16, 69, 2)), "the section wasn't kept");
        sim.world.set(11, 69, 2, TestWorld.AIR);
        sim.steps(2);
        assertTrue(sim.zoneAt(5, 69, 2).paused(), "the zone didn't pause at the unresolved breach");
        assertNull(sim.zoneAt(18, 69, 2), "the zone took in cells of an unloaded chunk");
        sim.load(EAST, saved);
        sim.steps(3);
        ZoneView joined = sim.zoneAt(5, 69, 2);
        assertFalse(joined.paused(), "the zone didn't resume");
        assertEquals(joined.id(), sim.zoneAt(18, 69, 2).id(), "the room didn't join");
        assertEquals(30, joined.moles(N2), EPS);
    }
}
