package io.github.west3436.zas.hotspot;

import io.github.west3436.zas.change.ChunkEdges;
import io.github.west3436.zas.engine.scheduler.FireIntent;
import io.github.west3436.zas.fire.FireAir;
import java.util.List;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jetbrains.annotations.Nullable;

/**
 * Applies the hotspot phase's world writes on the server thread, with the result (architecture §5,
 * FIRE-018, FIRE-033, FIRE-034). Each is checked against the block as it is now, not against the
 * chunk's block generation: a gas fire is placed only in air and removed only where one is, and a
 * vanilla fire is lit only under vanilla's limits, so an intent the world has moved past does
 * nothing. A placement the world refused shows up in the next atmos tick as a missing block, and the
 * engine drops that hotspot.
 *
 * <p>A change beside a chunk that isn't loaded would pull that chunk up through the neighbour updates
 * (GEO-034, {@link ChunkEdges}). So a fire isn't placed or lit there: the engine asks again while its
 * hotspot burns. A gas fire is removed there all the same, without the updates, since nobody may ask
 * again: once its hotspot is gone the engine lets the section go.
 */
public final class FireIntents {
    /** Shown to clients, with no update of the neighbours. */
    private static final int QUIET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    private FireIntents() {}

    /** The chunk of a block, or null if it isn't at full status or doesn't pass {@code loaded}. Loads nothing. */
    private static @Nullable LevelChunk chunk(ServerLevel level, LongPredicate loaded, BlockPos pos) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk != null && loaded.test(chunk.getPos().toLong()) ? chunk : null;
    }

    /** Removes a fire block, updating its neighbours unless that would load a chunk (GEO-034). */
    private static boolean remove(ServerLevel level, LongPredicate loaded, BlockPos pos) {
        int flags = ChunkEdges.canUpdate(level, loaded, pos) ? Block.UPDATE_ALL : QUIET;
        return level.setBlock(pos, Blocks.AIR.defaultBlockState(), flags);
    }

    /**
     * Puts out every fire block in a box, now (API-057): {@code zas:gas_fire} and vanilla fire, in
     * loaded chunks. A fire beside a chunk that isn't loaded goes out without updating its
     * neighbours, which would load it. The box is assumed small.
     *
     * @param loaded as for {@link #apply(ServerLevel, List, LongPredicate, LongPredicate, Caught)}
     * @param removed told the position ({@link BlockPos#asLong}) of each block removed
     * @return how many blocks were removed
     */
    public static int extinguish(
            ServerLevel level, BlockPos from, BlockPos to, LongPredicate loaded, LongConsumer removed) {
        int n = 0;
        for (BlockPos p : BlockPos.betweenClosed(from, to)) {
            LevelChunk chunk = chunk(level, loaded, p);
            if (chunk == null) {
                continue;
            }
            BlockState here = chunk.getBlockState(p);
            if ((here.is(HotspotBlocks.GAS_FIRE.get()) || here.getBlock() instanceof BaseFireBlock)
                    && remove(level, loaded, p)) {
                removed.accept(p.asLong());
                n++;
            }
        }
        return n;
    }

    /** Told of gas catching fire: its first gas fire, now placed (FIRE-036). */
    @FunctionalInterface
    public interface Caught {
        void at(BlockPos pos, double fuelMoles);
    }

    /** As {@link #apply(ServerLevel, List, LongPredicate, LongPredicate, Caught)}, telling no one. */
    public static int apply(ServerLevel level, List<FireIntent> intents, LongPredicate loaded, LongPredicate blocked) {
        return apply(level, intents, loaded, blocked, (pos, fuelMoles) -> {});
    }

    /**
     * Places and removes gas fires and lights vanilla fires as the intents ask, in their order, in
     * loaded chunks only. An intent in a chunk that isn't at full status does nothing, nor does one
     * that places or lights a fire beside such a chunk: reading its blocks through the level would pull
     * that chunk back up (GEO-034). A gas fire beside one is removed without updating its neighbours.
     *
     * @param loaded whether a chunk ({@link net.minecraft.world.level.ChunkPos#toLong}) is loaded, as
     *     the atmosphere sees it
     * @param blocked whether a fire may not be placed at a position ({@link BlockPos#asLong}): one
     *     put out since the tick's batch closed (API-057)
     * @param caught told of an intent that {@linkplain FireIntent#catches catches}, once its block is
     *     placed, and not if the world refused it
     * @return how many blocks changed
     */
    public static int apply(
            ServerLevel level, List<FireIntent> intents, LongPredicate loaded, LongPredicate blocked, Caught caught) {
        if (intents.isEmpty()) {
            return 0;
        }
        BlockState gasFire = HotspotBlocks.GAS_FIRE.get().defaultBlockState();
        int changed = 0;
        for (FireIntent i : intents) {
            BlockPos pos = BlockPos.of(i.block());
            LevelChunk chunk = chunk(level, loaded, pos);
            if (chunk == null || (i.kind() != FireIntent.Kind.REMOVE && !ChunkEdges.canUpdate(level, loaded, pos))) {
                continue;
            }
            BlockState here = chunk.getBlockState(pos);
            boolean done = switch (i.kind()) {
                case PLACE ->
                    here.isAir() && !blocked.test(i.block()) && level.setBlock(pos, gasFire, Block.UPDATE_ALL);
                case REMOVE -> here.is(HotspotBlocks.GAS_FIRE.get()) && remove(level, loaded, pos);
                case LIGHT -> !blocked.test(i.block()) && light(level, pos, here);
            };
            if (done) {
                changed++;
                if (i.catches()) {
                    caught.at(pos, i.fuelMoles());
                }
            }
        }
        return changed;
    }

    /**
     * Lights a vanilla fire as flint and steel would, in air or in place of a gas fire, whose cell may
     * be the only open one beside the block that caught (FIRE-033, FIRE-034). It keeps the limits on
     * placing fire: the {@code doFireTick} game rule, which may have changed since the batch closed,
     * the block it stands on or burns on, rain, and the O₂ every fire needs (FIRE-030, as M3 checks
     * it for flint and steel). The fire is soul fire on soul sand, as flint and steel would make it.
     */
    private static boolean light(ServerLevel level, BlockPos pos, BlockState here) {
        if (!(here.isAir() || here.is(HotspotBlocks.GAS_FIRE.get()))
                || !level.getGameRules().getBoolean(GameRules.RULE_DOFIRETICK)
                || level.isRainingAt(pos)) {
            return false;
        }
        BlockState fire = BaseFireBlock.getState(level, pos);
        return fire.canSurvive(level, pos)
                && FireAir.sustains(level, pos)
                && level.setBlock(pos, fire, Block.UPDATE_ALL);
    }
}
