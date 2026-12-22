package io.github.west3436.zas.atmos.gametest;

import io.github.west3436.zas.atmos.ZasAtmosMod;
import net.minecraft.gametest.framework.GameTestServer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Makes the GameTest server wait for the disk. Every batch leaves its chunks to be written, and they
 * stay in memory until they are. This server ticks as fast as it can, so it makes them faster than
 * they are written: on a fast disk, 32,000 of them were waiting near the end of a run, most of its 2 GB
 * of live memory, and on a slow one they filled the heap. It writes them all before it exits anyway,
 * so waiting as it goes takes no longer.
 */
@EventBusSubscriber(modid = ZasAtmosMod.MOD_ID)
final class ChunkWrites {
    /** Five seconds of game time: several times in a long batch, so not all its chunks wait at once. */
    private static final int EVERY_TICKS = 100;

    private ChunkWrites() {}

    @SubscribeEvent
    static void onServerTick(ServerTickEvent.Post event) {
        // The dev client and server have the GameTests too, and save as any world does.
        if (event.getServer() instanceof GameTestServer server && server.getTickCount() % EVERY_TICKS == 0) {
            server.getAllLevels()
                    .forEach(level -> level.getChunkSource().chunkMap.flushWorker());
        }
    }
}
