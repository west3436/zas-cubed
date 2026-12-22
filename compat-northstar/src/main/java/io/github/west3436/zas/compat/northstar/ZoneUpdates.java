package io.github.west3436.zas.compat.northstar;

import com.lightning.northstar.world.oxygen.NorthstarOxygen;
import com.lightning.northstar.world.temperature.NorthstarTemperature;
import io.github.west3436.zas.api.atmosphere.ZoneId;
import io.github.west3436.zas.api.event.ZoneLifecycleEvent;
import io.github.west3436.zas.api.event.ZoneMergedEvent;
import io.github.west3436.zas.api.event.ZoneRelocatedEvent;
import io.github.west3436.zas.api.event.ZoneSplitEvent;
import io.github.west3436.zas.api.gas.StandardAir;
import io.github.west3436.zas.api.life.Breathing;
import io.github.west3436.zas.engine.SectionKeys;
import io.github.west3436.zas.engine.classify.CellIds;
import io.github.west3436.zas.engine.gas.GasConstants;
import io.github.west3436.zas.engine.scheduler.AtmosSnapshot;
import io.github.west3436.zas.engine.scheduler.ZoneShare;
import io.github.west3436.zas.engine.scheduler.ZoneView;
import io.github.west3436.zas.simulation.AtmosService;
import io.github.west3436.zas.simulation.DimensionAtmos;
import it.unimi.dsi.fastutil.longs.Long2BooleanMap;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/**
 * Tells Northstar's blocks when a zone changes, so a torch in a room goes out when the room is
 * breached and a furnace lights again when it is sealed (SPACE-011). Northstar only looks at a
 * block's oxygen and temperature again when told to, through {@code enqueueUpdates}.
 *
 * <p>On each zone lifecycle event but a pause, which changes no gas, the zones it names are compared
 * with those ZAS³ published before. Only blocks that see something else are told: those now in a zone
 * with other air, and those that joined or left one. Two rooms with the same air can so merge and
 * part, as at a door, for nothing. In a dimension with oxygen in the open, no zone changes what a
 * block sees of oxygen.
 *
 * <p>A zone's oxygen can cross the line between breathable and not with no lifecycle event, as a
 * room filled with air after it was sealed does, or one whose air is used up. So once a second every
 * zone is looked at again, and the blocks of each that crossed it are told too. A zone no event has
 * named, such as one loaded with its level, becomes known then. Server thread.
 *
 * <p>Northstar looks at each block it is told of whether or not its chunk is loaded, which loads it,
 * so it is told of none in an unloaded chunk.
 */
final class ZoneUpdates {
    /** How often the zones are looked at for oxygen, in ticks. */
    static final int CHECK_TICKS = 20;

    /** The smallest change of temperature Northstar's blocks are told of, in °C. */
    private static final double TEMPERATURE_STEP = 1;

    /** Oxygen, by the name the engine has for it. */
    private static final String OXYGEN = StandardAir.OXYGEN.toString();

    private static final Map<ResourceKey<Level>, Watched> WATCHED = new HashMap<>();

    /**
     * What Northstar's blocks see in a zone, or in the open.
     *
     * @param oxygen whether there is enough to breathe
     * @param celsius the temperature of the gas; NaN for none, where they see the planet's
     */
    private record Air(boolean oxygen, double celsius) {
        boolean sameTemperature(Air other, double planet) {
            return Math.abs(or(planet) - other.or(planet)) < TEMPERATURE_STEP;
        }

        private double or(double planet) {
            return Double.isNaN(celsius) ? planet : celsius;
        }
    }

    /** One level's zones. */
    private static final class Watched {
        /** What ZAS³ had published before {@link #now}. */
        private AtmosSnapshot before;

        /** What ZAS³ had published when last looked at. */
        private AtmosSnapshot now;

        /** Each zone's air when its blocks were last told of it, or when it was first seen. */
        private final Long2ObjectMap<Air> told = new Long2ObjectOpenHashMap<>();

        private Watched(AtmosSnapshot first) {
            before = AtmosSnapshot.empty(first.registry());
            now = first;
        }
    }

    private ZoneUpdates() {}

    /** Forgets every level's zones. */
    static void serverStopped() {
        WATCHED.clear();
    }

    /** Forgets a level's zones. */
    static void unloaded(ServerLevel level) {
        WATCHED.remove(level.dimension());
    }

    /** For each zone lifecycle event but a pause and the end of one. */
    static void changed(ZoneLifecycleEvent e) {
        ServerLevel level = e.level();
        ZoneId zone = e.zone();
        if (e instanceof ZoneMergedEvent merged) {
            changed(level, e.pos(), zone, merged.absorbed());
        } else if (e instanceof ZoneSplitEvent split) {
            changed(level, e.pos(), zone, split.remnant());
        } else if (e instanceof ZoneRelocatedEvent moved) {
            changed(level, e.pos(), zone);
            ServerLevel from = level.getServer().getLevel(moved.fromDimension());
            if (from != null) {
                changed(from, e.pos(), moved.from());
            }
        } else {
            changed(level, e.pos(), zone);
        }
    }

    /** Tells Northstar of the blocks that see other air now that these zones changed. */
    private static void changed(ServerLevel level, BlockPos at, ZoneId... zones) {
        Watched watched = look(level);
        if (watched == null) {
            return;
        }
        boolean open = NorthstarOxygen.getDimension(level).hasOxygen();
        double planet =
                level.isLoaded(at) ? NorthstarTemperature.getDimension(level).getBaseTemperature(at) : Double.NaN;
        // The air of each zone before and now, and whether the zones have the cells they had.
        Long2ObjectMap<Air> before = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Air> now = new Long2ObjectOpenHashMap<>();
        int cells = 0;
        for (ZoneId zone : zones) {
            long id = zone.value();
            ZoneView was = watched.before.zone(id);
            if (was != null) {
                before.put(id, told(watched, was, open));
                cells -= was.cellCount();
            }
            ZoneView is = watched.now.zone(id);
            if (is != null) {
                now.put(id, air(watched.now, is, open));
                cells += is.cellCount();
            }
        }
        List<Air> all = new ArrayList<>(before.values());
        all.addAll(now.values());
        if (cells == 0
                && all.stream()
                        .allMatch(air ->
                                air.oxygen == all.getFirst().oxygen && air.sameTemperature(all.getFirst(), planet))) {
            return;
        }

        LongSet blocks = new LongOpenHashSet();
        for (ZoneId zone : zones) {
            addBlocks(watched.before, zone.value(), blocks);
            addBlocks(watched.now, zone.value(), blocks);
        }
        Air outside = new Air(open, Double.NaN);
        LongSet oxygen = new LongOpenHashSet();
        LongSet temperature = new LongOpenHashSet();
        for (long block : blocks) {
            long key = SectionKeys.block(BlockPos.getX(block), BlockPos.getY(block), BlockPos.getZ(block));
            ZoneView was = watched.before.zoneAt(key);
            Air saw = was == null ? outside : before.computeIfAbsent(was.id(), id -> told(watched, was, open));
            ZoneView is = watched.now.zoneAt(key);
            Air sees = is == null ? outside : now.computeIfAbsent(is.id(), id -> air(watched.now, is, open));
            if (saw.oxygen != sees.oxygen) {
                oxygen.add(block);
            }
            if (!saw.sameTemperature(sees, planet)) {
                temperature.add(block);
            }
        }
        tell(level, oxygen, NorthstarOxygen.getDimension(level)::enqueueUpdates);
        tell(level, temperature, NorthstarTemperature.getDimension(level)::enqueueUpdates);
        for (ZoneId zone : zones) {
            Air is = now.get(zone.value());
            if (is == null) {
                watched.told.remove(zone.value());
            } else {
                watched.told.put(zone.value(), is);
            }
        }
    }

    /**
     * Once every {@link #CHECK_TICKS}, tells Northstar of the blocks of each zone whose oxygen
     * crossed the line between breathable and not. Server thread, each server tick.
     */
    static void tick(ServerLevel level) {
        if (level.getGameTime() % CHECK_TICKS == 0) {
            check(level);
        }
    }

    /** Tells Northstar of the blocks of each zone whose oxygen crossed the line, now. */
    static void check(ServerLevel level) {
        Watched watched = look(level);
        if (watched == null) {
            return;
        }
        boolean open = NorthstarOxygen.getDimension(level).hasOxygen();
        LongSet blocks = new LongOpenHashSet();
        for (ZoneView zone : watched.now.zones()) {
            Air is = air(watched.now, zone, open);
            Air told = watched.told.putIfAbsent(zone.id(), is);
            if (told != null && told.oxygen != is.oxygen) {
                watched.told.put(zone.id(), is);
                addBlocks(watched.now, zone.id(), blocks);
            }
        }
        // A zone that ended had an event of its own; one that unloaded is as it was.
        watched.told.keySet().removeIf(id -> watched.now.zone(id) == null);
        tell(level, blocks, NorthstarOxygen.getDimension(level)::enqueueUpdates);
        tell(level, blocks, NorthstarTemperature.getDimension(level)::enqueueUpdates);
    }

    /** A level's zones, brought up to what ZAS³ last published, or null if that is nothing yet. */
    private static @Nullable Watched look(ServerLevel level) {
        AtmosService service = AtmosService.current();
        DimensionAtmos dimension = service == null ? null : service.dimension(level);
        AtmosSnapshot latest = dimension == null ? null : dimension.published();
        if (latest == null) {
            return null;
        }
        Watched watched = WATCHED.computeIfAbsent(level.dimension(), k -> new Watched(latest));
        if (watched.now != latest) {
            watched.before = watched.now;
            watched.now = latest;
        }
        return watched;
    }

    /** The air a zone's blocks were last told of. */
    private static Air told(Watched watched, ZoneView was, boolean open) {
        Air told = watched.told.get(was.id());
        return told != null ? told : air(watched.before, was, open);
    }

    /** What Northstar's blocks see in a zone; {@code open} is whether there is oxygen in the open. */
    private static Air air(AtmosSnapshot snapshot, ZoneView zone, boolean open) {
        int gas = snapshot.registry().indexOf(OXYGEN);
        double oxygen = gas < 0 ? 0 : zone.moles(gas) * GasConstants.R * zone.temperature() / zone.volume();
        return new Air(
                open || oxygen >= Breathing.oxygenMinimum(),
                zone.totalMoles() > 0 ? zone.temperature() - NorthstarPlanets.ZERO_CELSIUS : Double.NaN);
    }

    /** Adds the blocks of a zone, as {@link BlockPos#asLong} longs. */
    private static void addBlocks(AtmosSnapshot snapshot, long zone, LongSet into) {
        for (long chunk : snapshot.zoneChunks(zone)) {
            for (ZoneShare share : snapshot.shares(chunk)) {
                if (share.zoneId() != zone) {
                    continue;
                }
                for (long cell : share.cells()) {
                    into.add(BlockPos.asLong(CellIds.x(cell), CellIds.y(cell), CellIds.z(cell)));
                }
            }
        }
    }

    /**
     * Queues the blocks for Northstar, with the blocks beside them: a furnace or engine in a room's
     * wall is not one of its cells, but answers to it through a face. Leaves out unloaded chunks.
     */
    private static void tell(ServerLevel level, LongSet blocks, Consumer<LongCollection> northstar) {
        if (blocks.isEmpty()) {
            return;
        }
        LongSet all = new LongOpenHashSet(blocks);
        for (long block : blocks) {
            for (Direction d : Direction.values()) {
                all.add(BlockPos.offset(block, d));
            }
        }
        Long2BooleanMap loaded = new Long2BooleanOpenHashMap();
        all.removeIf(block -> !loaded.computeIfAbsent(
                ChunkPos.asLong(BlockPos.getX(block) >> 4, BlockPos.getZ(block) >> 4),
                chunk -> level.hasChunk(ChunkPos.getX(chunk), ChunkPos.getZ(chunk))));
        northstar.accept(all);
    }
}
