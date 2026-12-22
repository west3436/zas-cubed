package io.github.west3436.zas.compat.pneumaticcraft;

import io.github.west3436.zas.api.ServerThread;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import me.desht.pneumaticcraft.api.PNCCapabilities;
import me.desht.pneumaticcraft.api.heat.IHeatExchangerAdapter;
import me.desht.pneumaticcraft.api.heat.IHeatExchangerLogic;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import org.jetbrains.annotations.Nullable;

/**
 * The blocks of a level that hold PneumaticCraft's heat, as the heat exchange (COMPAT-013) needs
 * them. They are learned as their chunk loads and as a block with a block entity is set, never by
 * searching the world: a chunk's block entities are looked at once when it loads, and a set block
 * costs one flag read unless it has a block entity, when it and the block entities next to it are
 * looked at. The exchange then visits only the blocks learned.
 *
 * <p>A block is learned through PneumaticCraft's capability, so any block that exposes its heat
 * exchanger ({@code PNCCapabilities.HEAT_EXCHANGER_BLOCK}), on a side or on none, is one, whoever
 * made it. A heat exchanger that is an adapter onto another mod's heat ({@link
 * IHeatExchangerAdapter}), such as the one PneumaticCraft puts on Mekanism's heat blocks, isn't: that
 * mod's heat is that mod's adapter's to exchange, and counting it here would count it twice.
 *
 * <p>Server thread.
 */
public final class PncBlocks {
    private static final Direction[] SIDES = Direction.values();

    /** What is known of each level. */
    private static final Map<ServerLevel, Known> LEVELS = new WeakHashMap<>();

    private PncBlocks() {}

    /** What is known of one level. */
    private static final class Known {
        /** The blocks with heat exchangers of PneumaticCraft's own. */
        final Map<BlockPos, BlockEntity> heat = new LinkedHashMap<>();

        /** Positions whose block entity hasn't been looked at yet. */
        final Set<BlockPos> waiting = new HashSet<>();
    }

    private static Known known(ServerLevel level) {
        return LEVELS.computeIfAbsent(level, l -> new Known());
    }

    /**
     * A chunk has loaded: its block entities are looked at when the blocks are next asked for.
     *
     * @param event the load
     */
    static void chunkLoaded(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level && event.getChunk() instanceof LevelChunk chunk) {
            Map<BlockPos, BlockEntity> entities = chunk.getBlockEntities();
            if (!entities.isEmpty()) {
                known(level).waiting.addAll(entities.keySet());
            }
        }
    }

    /**
     * A block was set: if it has a block entity, it is looked at when the blocks are next asked for.
     * So are the block entities next to it, since what a block exposes can change with its neighbours.
     *
     * @param event the change
     */
    static void blockChanged(BlockEvent.NeighborNotifyEvent event) {
        if (event.getState().hasBlockEntity() && event.getLevel() instanceof ServerLevel level) {
            Set<BlockPos> waiting = known(level).waiting;
            BlockPos pos = event.getPos();
            waiting.add(pos.immutable());
            for (Direction side : SIDES) {
                BlockPos next = pos.relative(side);
                if (level.isLoaded(next) && level.getBlockState(next).hasBlockEntity()) {
                    waiting.add(next);
                }
            }
        }
    }

    /** The server has stopped: nothing is kept for the next one. */
    static void forget() {
        LEVELS.clear();
    }

    /**
     * A level's blocks with heat exchangers of PneumaticCraft's own, once the positions waiting have
     * been looked at.
     *
     * @param level the level
     * @return the blocks' block entities, in the order learned
     */
    @ServerThread
    static List<BlockEntity> heat(ServerLevel level) {
        Known known = LEVELS.get(level);
        if (known == null) {
            return List.of();
        }
        admit(level, known);
        List<BlockEntity> found = new ArrayList<>(known.heat.size());
        Iterator<Map.Entry<BlockPos, BlockEntity>> it = known.heat.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos, BlockEntity> entry = it.next();
            BlockEntity entity = entry.getValue();
            if (entity.isRemoved() || !level.isLoaded(entry.getKey())) {
                it.remove();
            } else {
                found.add(entity);
            }
        }
        return found;
    }

    /**
     * Whether a position is among a level's heat blocks, once the positions waiting have been looked
     * at.
     *
     * @param level the level
     * @param pos the block's position
     * @return true if the block there takes part in the heat exchange
     */
    @ServerThread
    public static boolean knows(ServerLevel level, BlockPos pos) {
        Known known = LEVELS.get(level);
        if (known == null) {
            return false;
        }
        admit(level, known);
        return known.heat.containsKey(pos);
    }

    /** Looks at the positions waiting: those whose block entity exposes heat join the level's blocks. */
    private static void admit(ServerLevel level, Known known) {
        if (known.waiting.isEmpty()) {
            return;
        }
        for (BlockPos pos : known.waiting) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            BlockEntity entity = level.getBlockEntity(pos);
            if (entity == null || entity.isRemoved()) {
                known.heat.remove(pos);
                continue;
            }
            if (exposesHeat(level, pos, entity)) {
                known.heat.put(pos, entity);
            } else {
                known.heat.remove(pos);
            }
        }
        known.waiting.clear();
    }

    /** Whether a block entity exposes a heat exchanger of PneumaticCraft's own, on no side or on any. */
    private static boolean exposesHeat(ServerLevel level, BlockPos pos, BlockEntity entity) {
        BlockState state = entity.getBlockState();
        if (own(level.getCapability(PNCCapabilities.HEAT_EXCHANGER_BLOCK, pos, state, entity, null))) {
            return true;
        }
        for (Direction side : SIDES) {
            if (own(level.getCapability(PNCCapabilities.HEAT_EXCHANGER_BLOCK, pos, state, entity, side))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a heat exchanger is PneumaticCraft's own heat, not an adapter onto another mod's.
     *
     * @param logic the exchanger, or null
     * @return true for one of PneumaticCraft's own
     */
    static boolean own(@Nullable IHeatExchangerLogic logic) {
        return logic != null && !(logic instanceof IHeatExchangerAdapter);
    }
}
