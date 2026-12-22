package io.github.west3436.zas.change;

import java.util.function.LongPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/**
 * Keeps the atmosphere's own block changes at the edge of the loaded area from loading the chunk
 * beyond it (GEO-034): a block that changes updates its neighbours, and reading a neighbour through
 * the level pulls its chunk up.
 */
public final class ChunkEdges {
    private ChunkEdges() {}

    /**
     * Whether a block may change with neighbour updates: its chunk and those of the blocks beside it
     * are at full status, and pass {@code ready}. Server thread.
     *
     * @param ready whether a chunk ({@link ChunkPos#toLong}) is loaded, as the atmosphere sees it
     */
    public static boolean canUpdate(ServerLevel level, LongPredicate ready, BlockPos pos) {
        int x = pos.getX();
        int z = pos.getZ();
        return loaded(level, ready, x, z)
                && loaded(level, ready, x - 1, z)
                && loaded(level, ready, x + 1, z)
                && loaded(level, ready, x, z - 1)
                && loaded(level, ready, x, z + 1);
    }

    private static boolean loaded(ServerLevel level, LongPredicate ready, int x, int z) {
        return ready.test(ChunkPos.asLong(x >> 4, z >> 4))
                && level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null;
    }
}
