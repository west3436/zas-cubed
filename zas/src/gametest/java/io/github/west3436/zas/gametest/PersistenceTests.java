package io.github.west3436.zas.gametest;

import static io.github.west3436.zas.gametest.Rooms.AIR;
import static io.github.west3436.zas.gametest.Rooms.N2;
import static io.github.west3436.zas.gametest.Rooms.O2;
import static io.github.west3436.zas.gametest.Rooms.oxygen;
import static io.github.west3436.zas.gametest.Rooms.service;
import static io.github.west3436.zas.gametest.Rooms.source;

import io.github.west3436.zas.ZasMod;
import io.github.west3436.zas.api.atmosphere.AtmosphereState;
import io.github.west3436.zas.api.atmosphere.Atmospheres;
import io.github.west3436.zas.api.atmosphere.ZoneInfo;
import io.github.west3436.zas.api.fire.Fires;
import io.github.west3436.zas.api.fire.Ignition;
import io.github.west3436.zas.api.fire.IgnitionOutcome;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.api.mutation.HeatMutations;
import io.github.west3436.zas.api.mutation.HeatResult;
import io.github.west3436.zas.api.mutation.MutationOutcome;
import io.github.west3436.zas.api.mutation.MutationResult;
import io.github.west3436.zas.api.mutation.PinOutcome;
import io.github.west3436.zas.api.mutation.PinResult;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.api.mutation.ZonePins;
import io.github.west3436.zas.config.ZasServerConfig;
import io.github.west3436.zas.engine.SectionKeys;
import io.github.west3436.zas.engine.conservation.ConservationReport;
import io.github.west3436.zas.engine.gas.GasDefinition;
import io.github.west3436.zas.engine.gas.GasRegistry;
import io.github.west3436.zas.engine.persist.ChunkRecordCodec;
import io.github.west3436.zas.engine.scheduler.AtmosSnapshot;
import io.github.west3436.zas.engine.scheduler.ChunkRecord;
import io.github.west3436.zas.engine.scheduler.DimensionPipeline;
import io.github.west3436.zas.engine.scheduler.ZoneShare;
import io.github.west3436.zas.engine.scheduler.ZoneView;
import io.github.west3436.zas.environment.Ambients;
import io.github.west3436.zas.geometry.Geometries;
import io.github.west3436.zas.geometry.GeometryOverride;
import io.github.west3436.zas.persistence.AtmosPersistence;
import io.github.west3436.zas.persistence.DimensionData;
import io.github.west3436.zas.persistence.DimensionPause;
import io.github.west3436.zas.simulation.DimensionAtmos;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.IOUtilities;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Chunk-aligned persistence in a real level (DATA-001 to DATA-004, DATA-008 to DATA-011, DATA-013),
 * and loading gas of a gas that was removed (CORE-013, CORE-016).
 *
 * <p>A GameTest can neither unload chunks on demand nor restart the server, so two stand-ins are
 * used, both going through the real save code and byte format:
 *
 * <ul>
 *   <li><b>Unload and load</b>: {@link DimensionAtmos#simulateUnload} writes a chunk's atmosphere
 *       exactly as at a real unload and treats the chunk as unloaded; {@link
 *       DimensionAtmos#simulateLoad} loads it again from those bytes.
 *   <li><b>Restart</b>: {@code AtmosService#stopForTest} stops one level's atmosphere as a server
 *       stop does and returns what its chunks write in the final save; {@code startForTest} starts
 *       a fresh engine for the level from those bytes. These run in the Nether, in a batch of
 *       their own, so stopping it can't disturb other tests.
 * </ul>
 *
 * <p>The real chunk save and load events run too, whenever the server saves or unloads these
 * areas, and at the test server's shutdown.
 */
@GameTestHolder(ZasMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PersistenceTests {
    private PersistenceTests() {}

    /** A glass pane running north to south: its west half is sub-cell 0, its east half sub-cell 1. */
    private static final BlockState PANE = Blocks.GLASS_PANE
            .defaultBlockState()
            .setValue(IronBarsBlock.NORTH, true)
            .setValue(IronBarsBlock.SOUTH, true);

    /** The batch of the restart tests, apart from tests that leave work pending in other levels. */
    private static final String RESTART = "data_restart";

    /**
     * The batch of the geometry palette test: the palette is the whole server's, so nothing else
     * may run while it is changed.
     */
    private static final String PALETTE = "data_009_palette";

    /**
     * The slow reload test's own batch: it holds the new table back over several server ticks, and any
     * other test that ran an atmos tick then would wait for it.
     */
    private static final String SLOW_RELOAD = "data_009_slow_reload";

    /** The level the restart tests stop and start: the Nether, which only quick tests otherwise use. */
    private static ServerLevel restartLevel(GameTestHelper h) {
        ServerLevel nether = h.getLevel().getServer().getLevel(Level.NETHER);
        if (nether == null) {
            throw new GameTestAssertException("no Nether");
        }
        return nether;
    }

    /** A sealed room from (11, 11) to (20, 20): across the four chunks that meet at (16, 16). */
    private static Rooms fourChunks(GameTestHelper h, ServerLevel level, int index, double o2) {
        Rooms r = new Rooms(h, level, index);
        r.clear(8, 8, 23, 23);
        r.box(10, 10, 21, 21);
        MutationResult m = r.settle(GasMutations.add(r.level, r.point(12, 2, 12), oxygen(o2), source("data")));
        h.assertValueEqual(m.outcome(), MutationOutcome.ZONE, "the room didn't zone");
        return r;
    }

    /**
     * A zone at a far corner of the world, x = z = ±29,999,008 by the world border, forms, saves
     * and reloads from its four chunks, and vents when breached (#105; DATA-002, DATA-008,
     * GEO-025). Cell ids once reached only about 8.4 million blocks out.
     */
    private static void farOut(GameTestHelper h, int sign) {
        // High up, so the breach opens to the sky whatever the terrain there is.
        BlockPos corner = new BlockPos(sign * 29_999_008, 280, sign * 29_999_008);
        h.assertTrue(h.getLevel().getWorldBorder().isWithinBounds(corner.offset(23, 0, 23)), "outside the border");
        Rooms r = new Rooms(h, h.getLevel(), corner);
        r.clear(8, 8, 23, 23);
        r.box(10, 10, 21, 21);
        MutationResult m = r.settle(GasMutations.add(r.level, r.point(12, 2, 12), oxygen(80), source("far_out")));
        h.assertValueEqual(m.outcome(), MutationOutcome.ZONE, "the room didn't zone");
        h.assertTrue(r.zoned(12, 2, 12), "no zone right after it formed: " + m);
        ZoneInfo before = r.zone(12, 2, 12);
        h.assertValueEqual(before.cellCount(), 10 * 10 * 3, "the room's cells");

        DimensionAtmos d = r.dimension();
        Map<ChunkPos, byte[]> saved = new LinkedHashMap<>();
        int cells = 0;
        for (ChunkPos c : chunks(r)) {
            byte[] bytes = d.simulateUnload(c);
            h.assertTrue(bytes != null, "chunk " + c + " saved nothing");
            saved.put(c, bytes);
            cells += decode(h, d, bytes, c).zones().get(0).cellCount();
        }
        h.assertValueEqual(cells, before.cellCount(), "the chunks saved every cell");
        r.tick();
        h.assertFalse(r.zoned(12, 2, 12), "the zone stayed in memory");
        saved.forEach(d::simulateLoad);
        r.ticks(2);
        ZoneInfo after = Atmospheres.zone(r.level, before.id())
                .orElseThrow(() -> new GameTestAssertException("the zone wasn't rebuilt under its id"));
        h.assertFalse(after.paused(), "the rebuilt zone is paused");
        r.same(before, after, "the reloaded zone");

        double sealed = after.mixture().pressure();
        r.set(21, 2, 15, AIR);
        r.tick();
        // A small excess over the ambient can vent away within the tick, which dissolves the zone.
        if (r.zoned(12, 2, 12)) {
            ZoneInfo open = r.zone(12, 2, 12);
            h.assertTrue(open.breached(), "the zone isn't breached");
            h.assertTrue(open.mixture().pressure() < sealed, "the zone didn't vent");
        } else {
            h.assertValueEqual(
                    Atmospheres.at(r.level, r.abs(12, 2, 12)).state(),
                    AtmosphereState.AMBIENT,
                    "the vented room's atmosphere");
        }
        h.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void data_002_zone_near_the_positive_world_border(GameTestHelper h) {
        farOut(h, 1);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void data_002_zone_near_the_negative_world_border(GameTestHelper h) {
        farOut(h, -1);
    }

    private static List<ChunkPos> chunks(Rooms r) {
        return List.of(
                new ChunkPos(r.abs(0, 0, 0)),
                new ChunkPos(r.abs(16, 0, 0)),
                new ChunkPos(r.abs(0, 0, 16)),
                new ChunkPos(r.abs(16, 0, 16)));
    }

    /**
     * Each chunk saves its own cells and share; a zone across four chunks reassembles as they load
     * one at a time, paused until the last, and holds the sum of their shares (DATA-002, DATA-008).
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void data_002_zone_reassembles_chunk_by_chunk(GameTestHelper h) {
        Rooms r = fourChunks(h, h.getLevel(), 20, 80);
        ZoneInfo before = r.zone(12, 2, 12);
        DimensionAtmos d = r.dimension();
        Map<ChunkPos, byte[]> saved = new LinkedHashMap<>();
        double o2Shares = 0;
        int cells = 0;
        for (ChunkPos c : chunks(r)) {
            byte[] bytes = d.simulateUnload(c);
            h.assertTrue(bytes != null, "chunk " + c + " saved nothing");
            saved.put(c, bytes);
            ChunkRecord rec = decode(h, d, bytes, c);
            h.assertValueEqual(rec.zones().size(), 1, "zones in chunk " + c);
            cells += rec.zones().get(0).cellCount();
            o2Shares += rec.zones().get(0).moles(d.registry().indexOf(O2.toString()));
            r.tick();
        }
        h.assertValueEqual(cells, before.cellCount(), "each chunk saved its own cells");
        r.close(o2Shares, before.mixture().moles(O2), "the shares' O2");
        h.assertValueEqual(
                Atmospheres.at(r.level, r.abs(12, 2, 12)).state(), AtmosphereState.UNRESOLVED, "a stored zone's point");
        int loaded = 0;
        for (Map.Entry<ChunkPos, byte[]> e : saved.entrySet()) {
            d.simulateLoad(e.getKey(), e.getValue());
            r.ticks(2);
            loaded++;
            if (loaded < saved.size()) {
                ZoneInfo partial = Atmospheres.zone(r.level, before.id()).orElseThrow();
                h.assertTrue(partial.paused(), "a partly loaded zone isn't paused");
            }
        }
        ZoneInfo after = Atmospheres.zone(r.level, before.id())
                .orElseThrow(() -> new GameTestAssertException("the zone wasn't rebuilt under its id"));
        h.assertFalse(after.paused(), "the rebuilt zone is paused");
        r.same(before, after, "the reassembled zone");
        h.succeed();
    }

    /** A zone rebuilt from its chunks holds the sum of their shares' moles (DATA-008). */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void data_008_reloaded_zone_moles(GameTestHelper h) {
        Rooms r = fourChunks(h, h.getLevel(), 21, 33);
        ZoneInfo before = r.zone(12, 2, 12);
        DimensionAtmos d = r.dimension();
        Map<ChunkPos, byte[]> saved = new LinkedHashMap<>();
        double n2 = 0;
        double o2 = 0;
        for (ChunkPos c : chunks(r)) {
            saved.put(c, d.simulateUnload(c));
            ChunkRecord rec = decode(h, d, saved.get(c), c);
            n2 += rec.zones().get(0).moles(d.registry().indexOf(N2.toString()));
            o2 += rec.zones().get(0).moles(d.registry().indexOf(O2.toString()));
        }
        r.tick();
        saved.forEach(d::simulateLoad);
        r.ticks(2);
        ZoneInfo after = Atmospheres.zone(r.level, before.id()).orElseThrow();
        r.close(after.mixture().moles(N2), n2, "N2");
        r.close(after.mixture().moles(O2), o2, "O2");
        r.close(after.mixture().moles(O2), before.mixture().moles(O2), "O2 kept");
        h.succeed();
    }

    // ---- API-010: a loading chunk is unresolved until its zones are published (#153) ----------

    /** Asserts a point of a reloading room isn't read as the ambient, and returns its state. */
    private static AtmosphereState notAmbient(GameTestHelper h, Rooms r, String when) {
        AtmosphereState s = Atmospheres.at(r.level, r.abs(12, 2, 12)).state();
        h.assertTrue(s != AtmosphereState.AMBIENT, "the reloading room reads as the ambient " + when);
        return s;
    }

    /**
     * A zoned room whose chunks load again is {@code UNRESOLVED} while its saved zones wait for the
     * next batch and while that batch is in flight, and its zone once the result is applied; never
     * the ambient (API-010, #153).
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void api_010_reloading_room_is_unresolved_until_its_zone_returns(GameTestHelper h) {
        Rooms r = fourChunks(h, h.getLevel(), 240, 60);
        ZoneInfo before = r.zone(12, 2, 12);
        DimensionAtmos d = r.dimension();
        Map<ChunkPos, byte[]> saved = new LinkedHashMap<>();
        for (ChunkPos c : chunks(r)) {
            saved.put(c, d.simulateUnload(c));
        }
        r.tick();
        h.assertValueEqual(notAmbient(h, r, "while unloaded"), AtmosphereState.UNRESOLVED, "unloaded");
        saved.forEach(d::simulateLoad);
        for (ChunkPos c : chunks(r)) {
            h.assertTrue(d.isSettling(c.toLong()), "chunk " + c + " isn't settling after its load");
        }
        h.assertValueEqual(notAmbient(h, r, "after its load"), AtmosphereState.UNRESOLVED, "loaded, not sent");
        service().closeNow(r.level);
        h.assertValueEqual(notAmbient(h, r, "in flight"), AtmosphereState.UNRESOLVED, "loaded, in flight");
        service().applyNow(r.level);
        h.assertValueEqual(notAmbient(h, r, "after the apply"), AtmosphereState.ZONED, "after the apply");
        h.assertValueEqual(Atmospheres.at(r.level, r.abs(12, 2, 12)).zone(), Optional.of(before.id()), "its zone");
        for (ChunkPos c : chunks(r)) {
            h.assertFalse(d.isSettling(c.toLong()), "chunk " + c + " is still settling");
        }
        h.succeed();
    }

    /**
     * A rebuilt zone waits only for what its own surface opens onto. Another zone's breach, still
     * fetching sections elsewhere in the dimension, doesn't keep it paused (GEO-033, #209).
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void geo_033_rebuilt_zone_doesnt_wait_for_another_zones_breach(GameTestHelper h) {
        Rooms other = fourChunks(h, h.getLevel(), 243, 60);
        // A sealed shaft above the other room, rising past the sections kept mirrored around a zone.
        // Opening the ceiling into it makes the fill ask for a section it lacks.
        for (int y = 5; y <= 40; y++) {
            for (int x = 14; x <= 16; x++) {
                for (int z = 14; z <= 16; z++) {
                    boolean inside = x == 15 && z == 15 && y < 40;
                    other.set(x, y, z, inside ? Rooms.AIR : Rooms.STONE);
                }
            }
        }
        other.tick();
        Rooms r = fourChunks(h, h.getLevel(), 244, 60);
        ZoneInfo before = r.zone(12, 2, 12);
        DimensionAtmos d = r.dimension();
        Map<ChunkPos, byte[]> saved = new LinkedHashMap<>();
        for (ChunkPos c : chunks(r)) {
            saved.put(c, d.simulateUnload(c));
        }
        r.tick();
        saved.forEach(d::simulateLoad);
        other.set(15, 4, 15, Rooms.AIR);
        r.tick();
        ZoneInfo after = Atmospheres.zone(r.level, before.id())
                .orElseThrow(() -> new GameTestAssertException("the zone wasn't rebuilt under its id"));
        h.assertFalse(after.paused(), "the rebuilt zone is paused");
        h.succeed();
    }

    /**
     * The same with the server's own atmos ticks: from the load until its zone is back, the room is
     * sampled at every game tick and never reads as the ambient (API-010, #153).
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void api_010_reloading_room_never_reads_ambient(GameTestHelper h) {
        // Enough gas not to match the ambient, or it goes after CORE-052's delay: this test spans game
        // ticks, and the atmos ticks other tests drive in that time count towards the delay.
        Rooms r = fourChunks(h, h.getLevel(), 241, 1000);
        // The test runs over several game ticks: without this, the room's chunks really unload two
        // ticks in, and if that comes before the server's next atmos tick the zone never returns.
        r.holdLoaded(chunks(r));
        ZoneInfo before = r.zone(12, 2, 12);
        DimensionAtmos d = r.dimension();
        Map<ChunkPos, byte[]> saved = new LinkedHashMap<>();
        for (ChunkPos c : chunks(r)) {
            saved.put(c, d.simulateUnload(c));
        }
        r.tick();
        saved.forEach(d::simulateLoad);
        List<AtmosphereState> seen = new ArrayList<>();
        seen.add(notAmbient(h, r, "right after its load"));
        h.onEachTick(() -> seen.add(Atmospheres.at(r.level, r.abs(12, 2, 12)).state()));
        h.succeedWhen(() -> {
            h.assertFalse(seen.contains(AtmosphereState.AMBIENT), "read as the ambient while loading: " + seen);
            h.assertValueEqual(Atmospheres.at(r.level, r.abs(12, 2, 12)).zone(), Optional.of(before.id()), "its zone");
        });
    }

    /**
     * After a restart, a room is {@code UNRESOLVED} until the new engine has published its saved
     * zones, including while its saved bytes wait for an engine to read them (API-010, #153).
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = RESTART)
    public static void api_010_restarted_room_is_unresolved_until_its_zone_returns(GameTestHelper h) {
        ServerLevel nether = restartLevel(h);
        Rooms r = fourChunks(h, nether, 242, 60);
        ZoneInfo before = r.zone(12, 2, 12);
        Map<Long, byte[]> saved = service().stopForTest(nether, keys(r));
        // As at a server start: the chunks have loaded with their bytes, and no engine has read them.
        saved.forEach((chunk, bytes) -> AtmosPersistence.restore(nether, chunk, bytes));
        h.assertValueEqual(notAmbient(h, r, "before an engine read it"), AtmosphereState.UNRESOLVED, "no engine");
        service().startForTest(nether, saved);
        h.assertValueEqual(notAmbient(h, r, "once delivered"), AtmosphereState.UNRESOLVED, "delivered, not sent");
        service().closeNow(nether);
        h.assertValueEqual(notAmbient(h, r, "in flight"), AtmosphereState.UNRESOLVED, "first batch in flight");
        service().applyNow(nether);
        h.assertValueEqual(notAmbient(h, r, "after the apply"), AtmosphereState.ZONED, "after the first apply");
        h.assertValueEqual(Atmospheres.at(nether, r.abs(12, 2, 12)).zone(), Optional.of(before.id()), "its zone");
        h.succeed();
    }

    /**
     * Edges aren't saved; they are rebuilt when the zones are, and start awake (DATA-009). Hotspots
     * are {@code HotspotTests.data_009_hotspots_rebuilt_after_reload}.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void data_009_edges_rebuilt(GameTestHelper h) {
        Rooms r = new Rooms(h, 22);
        r.clear(0, 23);
        r.shell(2, 9);
        r.shell(9, 21);
        r.settle(GasMutations.add(r.level, r.point(5, 2, 2), oxygen(600), source("data_009")));
        r.settle(GasMutations.add(r.level, r.point(15, 2, 2), oxygen(5), source("data_009")));
        r.set(9, 2, 2, AIR);
        r.tick();
        ZoneInfo a = r.zone(5, 2, 2);
        ZoneInfo b = r.zone(15, 2, 2);
        h.assertFalse(a.id().equals(b.id()), "merged already");
        h.assertValueEqual(a.edges().zoneEdges(), 1, "the edge before saving");
        DimensionAtmos d = r.dimension();
        byte[] west = d.simulateUnload(r.chunk(0));
        byte[] east = d.simulateUnload(r.chunk(16));
        r.tick();
        h.assertFalse(r.zoned(5, 2, 2), "the zones stayed in memory");
        d.simulateLoad(r.chunk(0), west);
        d.simulateLoad(r.chunk(16), east);
        r.ticks(2);
        ZoneInfo a2 = r.zone(5, 2, 2);
        h.assertValueEqual(a2.id(), a.id(), "zone A's id");
        h.assertValueEqual(r.zone(15, 2, 2).id(), b.id(), "zone B's id");
        h.assertValueEqual(a2.edges().zoneEdges(), 1, "the edge wasn't rebuilt");
        h.succeed();
    }

    /**
     * Corrupt atmos data never stops a chunk loading: its cells revert to unzoned, with one warning
     * naming the dimension and chunk; the rest of the zone is rebuilt (DATA-004, DATA-013).
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void data_004_corrupt_chunk_reverts_to_unzoned(GameTestHelper h) {
        Rooms r = new Rooms(h, 23);
        r.clear(8, 23);
        r.shell(10, 21);
        r.settle(GasMutations.add(r.level, r.point(12, 2, 2), oxygen(90), source("data_004")));
        ZoneInfo before = r.zone(12, 2, 2);
        DimensionAtmos d = r.dimension();
        ChunkPos westPos = r.chunk(0);
        ChunkPos eastPos = r.chunk(16);
        byte[] west = d.simulateUnload(westPos);
        byte[] east = d.simulateUnload(eastPos);
        r.tick();
        double westO2 = decode(h, d, west, westPos)
                .share(before.id().value())
                .moles(d.registry().indexOf(O2.toString()));
        byte[] corrupt = east.clone();
        corrupt[corrupt.length / 2] ^= 0x5A;
        int warnings = AtmosPersistence.corruptionWarnings().size();
        d.simulateLoad(westPos, west);
        d.simulateLoad(eastPos, corrupt);
        List<String> logged = AtmosPersistence.corruptionWarnings();
        h.assertValueEqual(logged.size(), warnings + 1, "corruption warnings");
        String w = logged.get(logged.size() - 1);
        h.assertTrue(
                w.contains(r.level.dimension().location().toString())
                        && w.contains("[" + eastPos.x + ", " + eastPos.z + "]"),
                "the warning doesn't name the dimension and chunk: " + w);
        r.ticks(3);
        ZoneInfo after = r.zone(12, 2, 2);
        h.assertFalse(after.paused(), "paused");
        // The corrupt chunk's 45 cells came back unzoned, holding the ambient, and joined again.
        double ambientO2 = Ambients.ambient(Level.OVERWORLD).moles(O2.toString(), 45_000);
        r.close(after.mixture().moles(O2), westO2 + ambientO2, "O2: the west share plus the east cells' ambient");
        h.succeed();
    }

    /**
     * A restart keeps zone membership and mixtures, applies queued additions once, completes queued
     * removals with nothing moved, and never reissues a zone id (DATA-001, DATA-011, CORE-026).
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = RESTART)
    public static void data_001_restart_preserves_atmosphere(GameTestHelper h) {
        Rooms.withoutHeat(() -> {
            ServerLevel end = restartLevel(h);
            Rooms r = fourChunks(h, end, 24, 50);
            ZoneInfo before = r.zone(12, 2, 12);
            Map<Long, byte[]> saved = service().stopForTest(end, keys(r));
            h.assertValueEqual(saved.size(), 4, "chunks saved at shutdown");
            service().startForTest(end, saved);
            r.ticks(2);
            ZoneInfo after = Atmospheres.zone(end, before.id())
                    .orElseThrow(() -> new GameTestAssertException("the zone didn't survive the restart"));
            h.assertFalse(after.paused(), "paused after the restart");
            r.same(before, after, "after the restart");
            // A new zone gets a new id.
            r.clear(30, 50);
            r.shell(32, 38);
            r.settle(GasMutations.add(end, r.point(35, 2, 2), oxygen(1), source("data_001")));
            h.assertTrue(r.zone(35, 2, 2).id().value() > before.id().value(), "a zone id was reissued");
            h.succeed();
        });
    }

    /**
     * DATA-001's check: one world holding every kind of state the requirement lists, saved and
     * reloaded once, with each compared within a relative error of 1e-9. The smaller tests here go
     * further into each kind. The world has two dimensions, because a paused dimension voids its
     * queued additions: the Nether runs, and the End is paused.
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = RESTART)
    public static void data_001_a_saved_world_keeps_every_kind_of_state(GameTestHelper h) {
        ServerLevel nether = restartLevel(h);
        ServerLevel end = h.getLevel().getServer().getLevel(Level.END);
        if (end == null) {
            throw new GameTestAssertException("no End");
        }
        try {
            // C's hole opens onto the Nether's caves. The chunks this test loads hold more than
            // 65,536 cells of them, but not the default bound's 102,400.
            Rooms.withoutHeat(
                    () -> Rooms.withEnclosureBound(65_536, () -> saveAndReloadEveryKindOfState(h, nether, end)));
        } finally {
            service().dimensionFor(end).resumeSimulation();
        }
        h.succeed();
    }

    private static void saveAndReloadEveryKindOfState(GameTestHelper h, ServerLevel nether, ServerLevel end) {
        SourceId source = source("data_001");
        Rooms n = new Rooms(h, nether, 978);
        n.clear(8, 72);
        // A crosses a chunk border. It shares a wall with B, and a glass pane in that wall has its
        // west half in A and its east half in B (D-44).
        n.shell(10, 21);
        n.shell(21, 30);
        n.set(21, 2, 2, PANE);
        n.shell(42, 53); // C: a block change is held for it
        n.shell(66, 70); // D: its chunk unloads with an addition queued for it
        n.settle(GasMutations.add(nether, n.point(12, 2, 2), new GasParcel(Map.of(O2, 300.0, N2, 900.0), 310), source));
        n.settle(GasMutations.add(nether, n.point(25, 2, 2), new GasParcel(Map.of(O2, 40.0, N2, 120.0), 350), source));
        n.settle(GasMutations.add(nether, n.point(44, 2, 2), oxygen(4000), source));
        n.settle(GasMutations.add(nether, n.point(68, 2, 2), oxygen(60), source));
        SourceId owner = SourceId.of("zas_gametest", "data_001");
        PinResult pin = n.settle(ZonePins.pin(nether, n.point(12, 2, 2), owner));
        h.assertValueEqual(pin.outcome(), PinOutcome.ZONE, "A's pin");

        DimensionAtmos running = n.dimension();
        byte[] eastOfC = running.simulateUnload(n.chunk(48));
        n.tick();
        n.set(42, 2, 2, AIR);
        n.tick();
        ZoneInfo c = n.zone(44, 2, 2);
        h.assertTrue(c.paused(), "C didn't pause with its chunk unloaded");
        h.assertFalse(c.breached(), "the change applied to a paused zone");

        ZoneInfo a = n.zone(12, 2, 2);
        ZoneInfo b = n.zone(25, 2, 2);
        ZoneInfo d = n.zone(68, 2, 2);
        Map<String, Long> cells = membership(n, 10, 30);
        cells.putAll(membership(n, 66, 70));
        h.assertValueEqual(cells.get("21 2 2 0"), a.id().value(), "the pane's west half");
        h.assertValueEqual(cells.get("21 2 2 1"), b.id().value(), "the pane's east half");
        h.assertValueEqual(cells.size(), a.cellCount() + b.cellCount() + d.cellCount(), "cells compared");

        // Queued at the last moment: one saved with its chunk, and one saved with the dimension,
        // since its chunk unloads before the stop (DATA-011). Each is at its zone's temperature.
        GasMutations.add(
                nether,
                n.point(12, 2, 2),
                new GasParcel(Map.of(O2, 4.0), a.mixture().temperature()),
                source);
        GasMutations.add(
                nether,
                n.point(68, 2, 2),
                new GasParcel(Map.of(O2, 3.0), d.mixture().temperature()),
                source);
        byte[] chunkOfD = running.simulateUnload(n.chunk(64));

        Rooms e = new Rooms(h, end, 979);
        e.clear(8, 23);
        e.shell(10, 21);
        e.settle(GasMutations.add(end, e.point(12, 2, 2), new GasParcel(Map.of(O2, 500.0, N2, 100.0), 330), source));
        DimensionPause why = new DimensionPause("zas:gametest", "data_001");
        h.assertTrue(e.dimension().pauseSimulation(why), "pausing the End");
        e.tick();
        ZoneInfo paused = e.zone(12, 2, 2);
        h.assertTrue(paused.paused(), "the End's zone didn't pause");
        Map<String, Long> pausedCells = membership(e, 10, 21);
        // Voided after the restart, since the dimension is paused then too (OPS-005).
        GasMutations.add(end, e.point(12, 2, 2), oxygen(5), source);

        Map<Long, byte[]> savedNether =
                new HashMap<>(service().stopForTest(nether, n.chunkKey(0), n.chunkKey(16), n.chunkKey(32)));
        long[] held =
                decode(h, running, savedNether.get(n.chunkKey(32)), n.chunk(32)).heldBlocks();
        h.assertTrue(Arrays.stream(held).anyMatch(k -> k == blockKey(n, 42, 2, 2)), "the held change wasn't saved");
        savedNether.put(n.chunkKey(48), eastOfC);
        savedNether.put(n.chunkKey(64), chunkOfD);
        Map<Long, byte[]> savedEnd = service().stopForTest(end, e.chunkKey(0), e.chunkKey(16));
        DimensionAtmos reloadedNether = service().startForTest(nether, savedNether);
        DimensionAtmos reloadedEnd = service().startForTest(end, savedEnd);
        // Covers the first atmos tick only, which is the one that voids the End's queued addition.
        CompletableFuture<ConservationReport> firstTick = reloadedEnd.checkConservation();
        n.ticks(3);
        e.ticks(3);

        // Each cell's zone, sub-cells included. C is left out: its held change has applied.
        Map<String, Long> cellsAfter = membership(n, 10, 30);
        cellsAfter.putAll(membership(n, 66, 70));
        h.assertValueEqual(cellsAfter, cells, "each cell's zone");
        h.assertValueEqual(membership(e, 10, 21), pausedCells, "each cell's zone in the End");

        // Each zone's mixture and temperature, and the queued additions, once.
        keptWithin(h, nether, a, Map.of(O2, 4.0), "A");
        keptWithin(h, nether, b, Map.of(), "B");
        keptWithin(h, nether, d, Map.of(O2, 3.0), "D");
        keptWithin(h, end, paused, Map.of(), "the End's zone");

        // Pins.
        h.assertValueEqual(
                reloadedNether.published().zone(a.id().value()).pins(), List.of(owner.toString()), "A's pins");
        h.assertValueEqual(reloadedNether.published().zone(b.id().value()).pins(), List.of(), "B's pins");

        // The held change, now that C's chunks are all back.
        ZoneInfo cAfter = Atmospheres.zoneAt(nether, n.abs(44, 2, 2))
                .orElseThrow(() -> new GameTestAssertException("C didn't come back"));
        h.assertFalse(cAfter.paused(), "C is paused with its chunks back");
        h.assertTrue(
                cAfter.breached() || cAfter.cellCount() > c.cellCount(), "the held change didn't apply: " + cAfter);

        // The pause, and the addition it voided, which the checker records.
        h.assertValueEqual(reloadedEnd.simulationPause(), why, "the End's pause");
        h.assertTrue(e.zone(12, 2, 2).paused(), "the End's zone resumed");
        ConservationReport report = e.settle(firstTick);
        h.assertTrue(report != null && report.conserved(), "the checker reported " + report);
        within(h, report.voided(reloadedEnd.registry().indexOf(O2.toString())), 5, "O2 voided in the End");
    }

    /** The zone of each cell in the rooms between two area x, as "x y z sub" to zone id. */
    private static Map<String, Long> membership(Rooms r, int x0, int x1) {
        AtmosSnapshot table = r.dimension().published();
        Map<String, Long> out = new TreeMap<>();
        for (int x = x0; x <= x1; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    for (int sub = 0; sub <= 1; sub++) {
                        ZoneView zone = table.zoneAt(blockKey(r, x, y, z), sub);
                        if (zone != null) {
                            out.put(x + " " + y + " " + z + " " + sub, zone.id());
                        }
                    }
                }
            }
        }
        return out;
    }

    private static long blockKey(Rooms r, int x, int y, int z) {
        BlockPos p = r.abs(x, y, z);
        return SectionKeys.block(p.getX(), p.getY(), p.getZ());
    }

    /** Checks a zone came back with each gas, plus what was queued for it, and its temperature. */
    private static void keptWithin(
            GameTestHelper h, ServerLevel level, ZoneInfo saved, Map<ResourceLocation, Double> queued, String what) {
        ZoneInfo loaded = Atmospheres.zone(level, saved.id())
                .orElseThrow(() -> new GameTestAssertException(what + " didn't come back"));
        h.assertValueEqual(
                loaded.mixture().moles().keySet(), saved.mixture().moles().keySet(), what + "'s gases");
        saved.mixture()
                .moles()
                .forEach((gas, moles) -> within(
                        h, loaded.mixture().moles(gas), moles + queued.getOrDefault(gas, 0.0), what + ": " + gas));
        within(h, loaded.mixture().temperature(), saved.mixture().temperature(), what + "'s temperature");
    }

    /** DATA-001's relative error, with no allowance near zero. */
    private static void within(GameTestHelper h, double actual, double expected, String what) {
        h.assertTrue(
                Math.abs(actual - expected) <= Rooms.REL * Math.abs(expected),
                what + ": expected " + expected + ", got " + actual);
    }

    /**
     * Queued additions are saved at shutdown and applied after load; queued removals complete with
     * nothing moved (DATA-011).
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = RESTART)
    public static void data_011_queued_operations_at_shutdown(GameTestHelper h) {
        ServerLevel end = restartLevel(h);
        Rooms r = fourChunks(h, end, 25, 50);
        ZoneInfo before = r.zone(12, 2, 12);
        CompletableFuture<MutationResult> add =
                GasMutations.add(end, r.point(13, 2, 13), oxygen(4), source("data_011"));
        CompletableFuture<MutationResult> remove =
                GasMutations.remove(end, r.point(13, 2, 13), Map.of(O2, 3.0), source("data_011"));
        Map<Long, byte[]> saved = service().stopForTest(end, keys(r));
        h.assertTrue(remove.isDone(), "the removal didn't complete at shutdown");
        MutationResult removed = remove.join();
        h.assertValueEqual(removed.outcome(), MutationOutcome.PAUSED, "removal outcome");
        h.assertTrue(removed.moved().isEmpty(), "the removal moved gas");
        try {
            add.join();
            throw new GameTestAssertException("the addition completed as if applied");
        } catch (CancellationException | CompletionException expected) {
            // its gas is saved instead
        }
        service().startForTest(end, saved);
        r.ticks(2);
        ZoneInfo after = Atmospheres.zone(end, before.id()).orElseThrow();
        r.close(after.mixture().moles(O2), before.mixture().moles(O2) + 4, "O2: the addition, once");
        h.succeed();
    }

    /**
     * Everything that waits for an atmos tick ends at a shutdown, an ignition and a pin as well as a
     * removal, saying nothing was done; only an addition is cancelled, as its gas is saved (API-016,
     * DATA-011).
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = RESTART)
    public static void data_011_every_queued_call_ends_at_shutdown(GameTestHelper h) {
        ServerLevel nether = restartLevel(h);
        Rooms r = new Rooms(h, nether, 5600);
        r.clear(0, 14);
        r.shell(2, 6);
        r.settle(GasMutations.add(nether, r.point(4, 2, 2), oxygen(50), source("data_011")));
        Vec3 in = r.point(4, 2, 2);
        SourceId by = source("data_011");
        CompletableFuture<Ignition> ignition = Fires.ignite(nether, r.abs(4, 2, 2), by);
        CompletableFuture<HeatResult> heat = HeatMutations.add(nether, in, 100, by);
        CompletableFuture<PinResult> pin = ZonePins.pin(nether, in, by);
        CompletableFuture<Void> unpin = ZonePins.unpin(nether, by);
        Map<Long, byte[]> saved = service().stopForTest(nether, r.chunkKey(0));
        service().startForTest(nether, saved);
        h.assertTrue(ignition.isDone(), "the ignition still waits");
        h.assertValueEqual(ignition.join().outcome(), IgnitionOutcome.PAUSED, "the ignition's outcome");
        h.assertTrue(heat.isDone(), "the heat still waits");
        h.assertValueEqual(heat.join().outcome(), MutationOutcome.PAUSED, "the heat's outcome");
        h.assertTrue(pin.isDone(), "the pin still waits");
        h.assertValueEqual(pin.join().outcome(), PinOutcome.UNRESOLVED, "the pin's outcome");
        h.assertTrue(unpin.isDone(), "the unpin still waits");
        h.succeed();
    }

    /**
     * Gas asked for in an excluded dimension that then starts being simulated still gets its answer,
     * from the open air it was sent to.
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = RESTART)
    public static void env_007_gas_sent_before_a_dimension_is_simulated_completes(GameTestHelper h) {
        ServerLevel nether = restartLevel(h);
        Rooms r = new Rooms(h, nether, 5601);
        r.clear(0, 6);
        List<? extends String> before = ZasServerConfig.EXCLUDED_DIMENSIONS.get();
        CompletableFuture<MutationResult> sent;
        ZasServerConfig.EXCLUDED_DIMENSIONS.set(
                List.of(nether.dimension().location().toString()));
        try {
            r.tick();
            h.assertTrue(r.dimension().pipeline() == null, "the excluded Nether has an engine");
            sent = GasMutations.add(nether, r.point(3, 2, 2), oxygen(5), source("env_007"));
        } finally {
            ZasServerConfig.EXCLUDED_DIMENSIONS.set(before);
        }
        r.tick();
        h.assertTrue(r.dimension().pipeline() != null, "the Nether has no engine");
        h.assertTrue(sent.isDone(), "the addition still waits");
        h.assertValueEqual(sent.join().outcome(), MutationOutcome.AMBIENT, "the addition's outcome");
        h.succeed();
    }

    /**
     * The dimension's file on disk is ahead of every zone id a chunk may have saved, from the moment the
     * dimension starts: a crash then can't have a new zone take an old one's id (CORE-026).
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = RESTART)
    public static void core_026_the_file_is_ahead_of_every_zone_id(GameTestHelper h) throws IOException {
        ServerLevel nether = restartLevel(h);
        Rooms r = new Rooms(h, nether, 5602);
        DimensionAtmos d = service().startForTest(nether, service().stopForTest(nether, r.chunkKey(0)));
        r.clear(0, 20);
        for (int x = 0; x < 20; x += 5) {
            r.shell(x, x + 4);
            r.settle(GasMutations.add(nether, r.point(x + 2, 2, 2), oxygen(50), source("core_026")));
        }
        IOUtilities.waitUntilIOWorkerComplete();
        long onDisk = nether.getDataStorage()
                .readTagFromDisk(DimensionData.NAME, null, 0)
                .getCompound("data")
                .getLong("next_zone_id");
        long next = d.pipeline().nextZoneId();
        h.assertTrue(r.zone(17, 2, 2).id().value() < next, "the last zone's id isn't below the counter");
        h.assertTrue(onDisk >= next, "the file says " + onDisk + ", and " + next + " is the next id");
        service().startForTest(nether, service().stopForTest(nether, r.chunkKey(0), r.chunkKey(16)));
        h.assertValueEqual(DimensionData.of(nether).nextZoneId(), next, "the counter after a clean restart");
        h.succeed();
    }

    /**
     * Gas an addition brings that the registry doesn't define is dropped with one warning naming it, as
     * gas saved in a chunk is (CORE-016); the rest of the addition arrives.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void core_016_an_addition_of_an_undefined_gas_warns_once(GameTestHelper h) {
        Rooms r = new Rooms(h, 5603);
        r.clear(0, 6);
        r.shell(0, 4);
        ResourceLocation undefined = ResourceLocation.fromNamespaceAndPath("zas_gametest", "never_defined");
        GasParcel gas = new GasParcel(Map.of(O2, 50.0, undefined, 2.5), 293.15);
        for (int i = 0; i < 3; i++) {
            MutationResult m = r.settle(GasMutations.add(r.level, r.point(2, 2, 2), gas, source("core_016")));
            h.assertValueEqual(m.moved().moles().keySet(), Set.of(O2), "the gases added");
        }
        List<String> warnings = AtmosPersistence.droppedGasWarnings().stream()
                .filter(w -> w.contains(undefined.toString()))
                .toList();
        h.assertValueEqual(warnings.size(), 1, "warnings: " + warnings);
        h.assertTrue(
                warnings.get(0).contains("Dropped 2.5 mol")
                        && warnings.get(0).contains(r.abs(2, 2, 2).toShortString())
                        && warnings.get(0).contains(source("core_016").toString()),
                "the warning doesn't name the amount, the place and the source: " + warnings);
        h.succeed();
    }

    /**
     * A queued addition aimed at one half of a real glass pane lands in that half's zone after a
     * restart (API-015, DATA-011, #122). The two halves are equal, so the block's largest cell is the
     * first, the west half: an addition that lost its sub-cell would go into the west room.
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = RESTART)
    public static void data_011_queued_addition_keeps_its_sub_cell_across_a_restart(GameTestHelper h) {
        ServerLevel end = restartLevel(h);
        Rooms r = new Rooms(h, end, 3100);
        r.clear(0, 14);
        r.shell(2, 6);
        r.shell(6, 10);
        r.set(6, 2, 2, PANE);
        r.settle(GasMutations.add(end, r.point(4, 2, 2), oxygen(50), source("data_011")));
        r.settle(GasMutations.add(end, r.point(8, 2, 2), oxygen(30), source("data_011")));
        ZoneInfo west = r.zone(4, 2, 2);
        ZoneInfo east = r.zone(8, 2, 2);
        h.assertFalse(west.id().equals(east.id()), "the pane doesn't divide the rooms");
        GasMutations.add(end, PointResolutionTests.at(r, 6, 2, 2, 0.8, 0.5, 0.5), oxygen(4), source("data_011"));
        Map<Long, byte[]> saved = service().stopForTest(end, r.chunkKey(0));
        service().startForTest(end, saved);
        r.ticks(2);
        r.close(
                Atmospheres.zone(end, east.id()).orElseThrow().mixture().moles(O2),
                east.mixture().moles(O2) + 4,
                "O2 of the east room, which has the half it was aimed at");
        r.close(
                Atmospheres.zone(end, west.id()).orElseThrow().mixture().moles(O2),
                west.mixture().moles(O2),
                "O2 of the west room, which has the block's largest cell");
        h.succeed();
    }

    /**
     * A change held for a paused zone is saved in its chunk and applies when the zone resumes,
     * across a restart (DATA-010).
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = RESTART)
    public static void data_010_held_change_survives_restart(GameTestHelper h) {
        ServerLevel end = restartLevel(h);
        Rooms r = new Rooms(h, end, 26);
        r.clear(8, 23);
        r.shell(10, 21);
        r.settle(GasMutations.add(end, r.point(12, 2, 2), oxygen(300), source("data_010")));
        ZoneInfo before = r.zone(12, 2, 2);
        DimensionAtmos d = r.dimension();
        byte[] east = d.simulateUnload(r.chunk(16));
        r.tick();
        r.set(10, 2, 2, AIR); // held: the zone is paused
        r.tick();
        h.assertFalse(r.zone(12, 2, 2).breached(), "the change applied while paused");
        Map<Long, byte[]> saved = new HashMap<>(service().stopForTest(end, r.chunkKey(0)));
        ChunkRecord west = decode(h, d, saved.get(r.chunkKey(0)), r.chunk(0));
        h.assertTrue(west.heldBlocks().length > 0, "the held change wasn't saved");
        saved.put(r.chunkKey(16), east);
        service().startForTest(end, saved);
        r.ticks(3);
        ZoneInfo after = Atmospheres.zone(end, before.id()).orElseThrow();
        h.assertTrue(after.breached(), "the held change didn't apply after the restart");
        h.succeed();
    }

    /**
     * A world saved while a datapack defined a gas, loaded after that datapack was removed, still
     * loads: the zone comes back under its id with its other gases, the removed gas's moles are
     * dropped, and each chunk that held some logs a warning naming the gas, the amount and where it
     * was (CORE-013, CORE-016). The next save holds no trace of it, and the checker finds nothing
     * else lost.
     *
     * <p>A GameTest can't take a datapack away from a running server, so the test writes what a
     * server that also had the gas would have saved: the zone's own records, re-encoded with a gas
     * set that adds {@code zas_gametest:removed_gas}, 5 mol of it in each chunk's share. The real
     * load path then reads them against the running set, which doesn't define it.
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = RESTART)
    public static void core_013_removed_gas_is_dropped_on_load(GameTestHelper h) {
        Rooms.withoutHeat(() -> {
            ServerLevel nether = restartLevel(h);
            Rooms r = fourChunks(h, nether, 27, 50);
            ZoneInfo before = r.zone(12, 2, 12);
            GasRegistry running = r.dimension().registry();
            Map<Long, byte[]> saved = service().stopForTest(nether, keys(r));
            h.assertValueEqual(saved.size(), 4, "chunks saved at shutdown");

            GasDefinition removed = new GasDefinition(
                    "zas_gametest:removed_gas", "gas.zas_gametest.removed_gas", "Rg", 0.04, 12.5, Optional.empty());
            h.assertTrue(running.find(removed.id()).isEmpty(), "the running gas set defines " + removed.id());
            List<GasDefinition> wider = new ArrayList<>(running.definitions());
            wider.add(removed);
            GasRegistry withRemoved = GasRegistry.of(wider, running.tags());
            Map<Long, byte[]> withGas = new HashMap<>();
            saved.forEach((key, bytes) -> {
                ChunkRecord record = decode(h, running, bytes, new ChunkPos(key));
                h.assertTrue(record.queuedAdditions().isEmpty(), "a queued addition was saved");
                List<ZoneShare> shares = record.zones().stream()
                        .map(s -> new ZoneShare(
                                s.zoneId(),
                                s.cells(),
                                widen(s.moles(), running, withRemoved, removed.id(), 5),
                                s.temperature(),
                                s.zoneChunks(),
                                s.pinned()))
                        .toList();
                withGas.put(
                        key,
                        ChunkRecordCodec.encode(
                                new ChunkRecord(key, shares, record.heldBlocks(), List.of()), withRemoved));
            });

            int warned = AtmosPersistence.droppedGasWarnings().size();
            service().startForTest(nether, withGas);
            r.ticks(2);
            ZoneInfo after = Atmospheres.zone(nether, before.id())
                    .orElseThrow(() -> new GameTestAssertException("the zone didn't survive the load"));
            h.assertFalse(after.paused(), "paused after the load");
            r.same(before, after, "after the load");

            List<String> logged = AtmosPersistence.droppedGasWarnings();
            List<String> warnings = logged.subList(warned, logged.size());
            h.assertValueEqual(warnings.size(), 4, "dropped-gas warnings, one per chunk: " + warnings);
            for (ChunkPos c : chunks(r)) {
                String prefix = "[" + nether.dimension().location() + "] Dropped 5 mol of zas_gametest:removed_gas "
                        + "saved in chunk [" + c.x + ", " + c.z + "]";
                h.assertTrue(
                        warnings.stream()
                                .anyMatch(w -> w.startsWith(prefix)
                                        && w.contains("in zone " + before.id().value())),
                        "no warning names the dimension, gas, amount, chunk " + c + " and zone: " + warnings);
            }

            DimensionAtmos d = r.dimension();
            for (ChunkPos c : chunks(r)) {
                byte[] next = d.simulateSave(c);
                try {
                    ChunkRecordCodec.decode(next, c.toLong(), withRemoved, m -> {
                        throw new GameTestAssertException("the next save of " + c + " still holds the gas: " + m);
                    });
                } catch (ChunkRecordCodec.CorruptRecordException e) {
                    throw new GameTestAssertException("unreadable save of " + c + ": " + e.getMessage());
                }
            }
            CompletableFuture<ConservationReport> check = d.checkConservation();
            r.tick();
            ConservationReport report = check.getNow(null);
            h.assertTrue(report != null && report.conserved(), "the checker reported " + report);
            h.succeed();
        });
    }

    /** Moles in one gas set's order, moved to a wider set's, with an amount of the extra gas. */
    private static double[] widen(double[] moles, GasRegistry from, GasRegistry to, String extra, double amount) {
        double[] out = new double[to.size()];
        for (int i = 0; i < moles.length; i++) {
            out[to.indexOf(from.definition(i).id())] = moles[i];
        }
        out[to.indexOf(extra)] = amount;
        return out;
    }

    /**
     * A geometry palette change rebuilds the zones from the loaded chunks' records, as after a
     * restart (DATA-008, DATA-009, GEO-040, architecture §4.5): zones in loaded chunks come back
     * under their ids with their gas, a block whose geometry changed is classified again, a queued
     * addition applies once, a pinned zone paused at an unloaded chunk keeps its pin and waits for
     * that chunk, whose saved record no save overwrites, and the checker finds nothing lost.
     *
     * <p>The change is a test override that opens glass (a full cube, so solid) into one cell of
     * 1,000 L, applied as a {@code /reload} would; it is undone, and the level rebuilt again, when
     * the test ends.
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = PALETTE)
    public static void data_009_palette_change_rebuilds_zones(GameTestHelper h) {
        Rooms r = new Rooms(h, 30);
        DimensionAtmos d = r.dimension();
        try {
            r.clear(8, 56);
            r.shell(10, 21); // across chunks 0 and 16
            r.set(13, 1, 1, Blocks.GLASS.defaultBlockState()); // solid, inside the room
            r.shell(42, 53); // across chunks 32 and 48
            r.settle(GasMutations.add(r.level, r.point(12, 2, 2), oxygen(200), source("data_009")));
            r.settle(GasMutations.add(r.level, r.point(44, 2, 2), oxygen(150), source("data_009")));
            h.assertFalse(r.zoned(13, 1, 1), "the glass is a cell before the change");
            long pinnedId = r.zone(44, 2, 2).id().value();
            // Nothing in R0 pins a zone, so the test pins it directly, between atmos ticks.
            d.inspect(engine -> {
                        engine.graph().setPinned(engine.graph().zone(pinnedId), true);
                        return true;
                    })
                    .get(5, TimeUnit.SECONDS);
            r.tick();
            h.assertTrue(d.published().zone(pinnedId).pinned(), "the zone isn't pinned");
            byte[] farSaved = d.simulateUnload(r.chunk(48));
            h.assertTrue(farSaved != null, "the unloaded chunk saved nothing");
            r.tick();
            ZoneInfo room = r.zone(12, 2, 2);
            ZoneInfo pinned = r.zone(44, 2, 2);
            h.assertTrue(pinned.paused(), "the zone across the unloaded chunk isn't paused");
            CompletableFuture<MutationResult> queued =
                    GasMutations.add(r.level, r.point(12, 2, 2), oxygen(4), source("data_009"));
            DimensionPipeline oldEngine = d.pipeline();

            Geometries.overrideForTest(List.of(new GeometryOverride(
                    List.of(new GeometryOverride.Target(ResourceLocation.withDefaultNamespace("glass"), false)),
                    Set.of(),
                    1000)));
            MutationResult added = r.settle(queued);
            h.assertTrue(d.pipeline() != oldEngine, "the engine wasn't rebuilt");
            h.assertValueEqual(added.outcome(), MutationOutcome.ZONE, "the queued addition's outcome");
            r.ticks(2);
            CompletableFuture<ConservationReport> check = d.checkConservation();
            r.tick();
            ConservationReport report = check.getNow(null);
            h.assertTrue(report != null && report.conserved(), "the checker reported " + report);

            // The room: rebuilt under its id, the glass now one of its cells, holding the ambient
            // it opened with; the queued addition applied once.
            ZoneInfo after = r.zone(12, 2, 2);
            h.assertValueEqual(after.id(), room.id(), "the room's id");
            h.assertFalse(after.paused(), "the room is paused");
            h.assertValueEqual(r.zone(13, 1, 1).id(), room.id(), "the glass wasn't classified again");
            h.assertValueEqual(after.cellCount(), room.cellCount() + 1, "the room's cells");
            double ambientO2 = Ambients.ambient(Level.OVERWORLD).moles(O2.toString(), 1000);
            double ambientN2 = Ambients.ambient(Level.OVERWORLD).moles(N2.toString(), 1000);
            r.close(after.mixture().moles(O2), room.mixture().moles(O2) + 4 + ambientO2, "the room's O2");
            r.close(after.mixture().moles(N2), room.mixture().moles(N2) + ambientN2, "the room's N2");
            ChunkRecord west = decode(h, d, d.simulateSave(r.chunk(0)), r.chunk(0));
            h.assertTrue(west.share(room.id().value()) != null, "a save of a loaded chunk drops the room");

            // The pinned zone: rebuilt from its loaded chunk, waiting for the unloaded one, whose
            // saved record a save leaves as it was.
            ZoneView waiting = d.published().zone(pinnedId);
            h.assertTrue(waiting != null && waiting.paused(), "the zone across the unloaded chunk: " + waiting);
            h.assertTrue(waiting.pinned(), "the pin was lost in the rebuild");
            ZoneShare near =
                    decode(h, d, d.simulateSave(r.chunk(32)), r.chunk(32)).share(pinnedId);
            h.assertTrue(near != null && near.pinned(), "the loaded chunk's save of the pinned zone: " + near);
            h.assertTrue(
                    Arrays.equals(d.simulateSave(r.chunk(48)), farSaved), "the unloaded chunk's saved record changed");
            d.simulateLoad(r.chunk(48), farSaved);
            r.ticks(2);
            ZoneInfo resumed = Atmospheres.zone(r.level, pinned.id())
                    .orElseThrow(() -> new GameTestAssertException("the pinned zone wasn't rebuilt"));
            h.assertFalse(resumed.paused(), "the pinned zone didn't resume");
            r.same(pinned, resumed, "the pinned zone");
            h.assertTrue(d.published().zone(pinnedId).pinned(), "the pin was lost when the chunk loaded");
        } catch (java.util.concurrent.ExecutionException
                | java.util.concurrent.TimeoutException
                | InterruptedException e) {
            throw new GameTestAssertException("pinning the zone failed: " + e);
        } finally {
            Geometries.overrideForTest(List.of());
            r.tick(); // rebuilds the level with the normal palette before the next batch
        }
        h.succeed();
    }

    /**
     * While a {@code /reload} rebuilds the geometry table, the dimension's atmos ticks wait for it without
     * holding up the server, and a sealed room stays as it is. A block placed and gas added meanwhile
     * take effect in the first atmos tick after, and the room is never open.
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = SLOW_RELOAD)
    public static void data_009_atmos_ticks_wait_for_a_slow_reload(GameTestHelper h) {
        Rooms r = new Rooms(h, 5604);
        r.holdLoaded(List.of(r.chunk(8), r.chunk(24)));
        r.clear(8, 24);
        r.shell(10, 21);
        r.set(12, 4, 2, Blocks.IRON_TRAPDOOR.defaultBlockState());
        r.settle(GasMutations.add(r.level, r.point(12, 2, 2), oxygen(200), source("data_009")));
        r.ticks(2);
        ZoneInfo before = r.zone(12, 2, 2);
        h.assertFalse(before.breached(), "the room isn't sealed");

        // Done by itself after a while, so a server tick that waits for it fails the test and doesn't
        // hang it.
        CompletableFuture<Void> ready = new CompletableFuture<Void>().completeOnTimeout(null, 20, TimeUnit.SECONDS);
        Geometries.overrideForTest(
                List.of(new GeometryOverride(
                        List.of(new GeometryOverride.Target(ResourceLocation.withDefaultNamespace("granite"), false)),
                        Set.of(),
                        321)),
                ready);
        r.set(14, 2, 2, Rooms.STONE);
        CompletableFuture<MutationResult> queued =
                GasMutations.add(r.level, r.point(12, 2, 2), oxygen(4), source("data_009"));
        h.runAfterDelay(2L * Atmospheres.periodTicks() + 5, () -> {
            try {
                h.assertFalse(ready.isDone(), "the server waited for the new table");
                h.assertFalse(queued.isDone(), "an atmos tick ran while the table was rebuilt");
                ZoneInfo meanwhile = r.zone(12, 2, 2);
                h.assertValueEqual(meanwhile.id(), before.id(), "the room's id during the reload");
                h.assertFalse(meanwhile.breached(), "the room is open during the reload");

                ready.complete(null);
                r.tick();
                h.assertTrue(queued.isDone(), "the queued addition was lost");
                ZoneInfo after = r.zone(12, 2, 2);
                h.assertValueEqual(after.id(), before.id(), "the room's id");
                h.assertFalse(after.breached(), "the room is open after the reload");
                h.assertValueEqual(after.cellCount(), before.cellCount() - 1, "the room's cells");
                r.close(after.mixture().moles(O2), before.mixture().moles(O2) + 4, "the room's O2");
                r.close(after.mixture().moles(N2), before.mixture().moles(N2), "the room's N2");
            } finally {
                ready.complete(null);
                Geometries.overrideForTest(List.of());
                r.tick(); // rebuilds the level with the normal palette before the next batch
            }
            h.succeed();
        });
    }

    private static long[] keys(Rooms r) {
        List<ChunkPos> cs = chunks(r);
        long[] out = new long[cs.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = cs.get(i).toLong();
        }
        return out;
    }

    private static ChunkRecord decode(GameTestHelper h, DimensionAtmos d, byte[] bytes, ChunkPos pos) {
        return decode(h, d.registry(), bytes, pos);
    }

    private static ChunkRecord decode(GameTestHelper h, GasRegistry registry, byte[] bytes, ChunkPos pos) {
        try {
            return ChunkRecordCodec.decode(bytes, pos.toLong(), registry, m -> {});
        } catch (ChunkRecordCodec.CorruptRecordException e) {
            throw new GameTestAssertException("unreadable save of " + pos + ": " + e.getMessage());
        }
    }
}
