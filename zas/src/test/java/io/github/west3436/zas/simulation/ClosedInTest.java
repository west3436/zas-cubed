package io.github.west3436.zas.simulation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.west3436.zas.engine.scheduler.Relocation;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.Test;

/** Which blocks of a box go with a hull of which only the blocks are named: {@link ClosedIn}. */
class ClosedInTest {
    private static final BoundingBox BOX = new BoundingBox(0, 0, 0, 9, 4, 4);

    /** A hollow cube's walls, from (0, 0, 0) to (4, 4, 4). */
    private static Set<BlockPos> hull() {
        Set<BlockPos> walls = new HashSet<>();
        for (BlockPos p : BlockPos.betweenClosed(0, 0, 0, 4, 4, 4)) {
            if (p.getX() % 4 == 0 || p.getY() % 4 == 0 || p.getZ() % 4 == 0) {
                walls.add(p.immutable());
            }
        }
        return walls;
    }

    private static ClosedIn closedIn(Set<BlockPos> moving) {
        return new ClosedIn(
                BOX,
                new Relocation.Blocks(
                        moving.stream().mapToLong(BlockPos::asLong).toArray()));
    }

    @Test
    void the_hull_and_the_air_in_it_go_and_the_rest_of_the_box_stays() {
        ClosedIn c = closedIn(hull());
        assertTrue(c.contains(new BlockPos(0, 2, 2)), "a wall");
        assertTrue(c.contains(new BlockPos(2, 2, 2)), "the air inside");
        assertTrue(c.contains(new BlockPos(1, 3, 1)), "the air inside, once it is known");
        assertFalse(c.contains(new BlockPos(7, 2, 2)), "the dock beside it");
        assertFalse(c.contains(new BlockPos(6, 2, 2)), "the dock beside it, once it is known");
    }

    @Test
    void a_hole_in_the_hull_leaves_the_air_behind() {
        Set<BlockPos> holed = hull();
        holed.remove(new BlockPos(4, 2, 2)); // towards the rest of the box
        ClosedIn c = closedIn(holed);
        assertFalse(c.contains(new BlockPos(2, 2, 2)), "the air inside");
        assertFalse(c.contains(new BlockPos(4, 2, 2)), "the hole");
        assertTrue(c.contains(new BlockPos(4, 1, 2)), "the wall below it");
    }
}
