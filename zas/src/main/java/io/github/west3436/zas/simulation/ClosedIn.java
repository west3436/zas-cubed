package io.github.west3436.zas.simulation;

import io.github.west3436.zas.engine.scheduler.Relocation;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * The blocks that go with a move of only some of a box's blocks: those that move, and those they
 * close in, from which nothing leads out of the box but through them. It is the rule by which the
 * engine picks the rooms that go (GEO-046): blocks that stay don't count, not even as walls.
 *
 * <p>It works out only what it is asked about, and remembers it: each block of the box is looked at
 * once at most, however many are asked about.
 */
final class ClosedIn {
    private final BoundingBox box;
    private final Relocation.Blocks moving;
    private final LongOpenHashSet closed = new LongOpenHashSet();
    private final LongOpenHashSet open = new LongOpenHashSet();

    /**
     * @param box the box
     * @param moving the blocks in it that move
     */
    ClosedIn(BoundingBox box, Relocation.Blocks moving) {
        this.box = box;
        this.moving = moving;
    }

    /** Whether a block of the box moves or is closed in by those that do. */
    boolean contains(BlockPos pos) {
        long start = pos.asLong();
        if (moving.contains(start) || closed.contains(start)) {
            return true;
        }
        if (open.contains(start)) {
            return false;
        }
        LongOpenHashSet seen = new LongOpenHashSet();
        LongArrayFIFOQueue next = new LongArrayFIFOQueue();
        seen.add(start);
        next.enqueue(start);
        while (!next.isEmpty()) {
            long at = next.dequeueLong();
            for (Direction d : Direction.values()) {
                long beside = BlockPos.offset(at, d);
                if (moving.contains(beside)) {
                    continue;
                }
                if (open.contains(beside)
                        || !box.isInside(BlockPos.getX(beside), BlockPos.getY(beside), BlockPos.getZ(beside))) {
                    open.addAll(seen);
                    return false;
                }
                if (seen.add(beside)) {
                    next.enqueue(beside);
                }
            }
        }
        closed.addAll(seen);
        return true;
    }
}
