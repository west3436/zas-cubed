package io.github.west3436.zas.atmos.compat.ponder.scenes;

import io.github.west3436.zas.atmos.compat.ponder.scene.Build;
import io.github.west3436.zas.atmos.compat.ponder.scene.Gas;
import io.github.west3436.zas.atmos.compat.ponder.scene.Hand;
import io.github.west3436.zas.atmos.compat.ponder.scene.Power;
import io.github.west3436.zas.atmos.compat.ponder.scene.Say;
import io.github.west3436.zas.atmos.compat.ponder.scene.Stage;
import io.github.west3436.zas.atmos.gauge.GaugeBlock;
import io.github.west3436.zas.atmos.gauge.GaugeBlockEntity;
import io.github.west3436.zas.atmos.gauge.GaugeReading;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.createmod.ponder.api.scene.SceneBuilder;
import net.createmod.ponder.api.scene.SceneBuildingUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.RedStoneWireBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** The gauge: a dial on a pipe, a canister or a large gas tank. */
public final class GaugeScenes {
    private GaugeScenes() {}

    /** A gauge on a pipe: its needle, its readings and a comparator on it. Then one on a canister. */
    public static void gauge(SceneBuilder scene, SceneBuildingUtil util) {
        Stage.open(scene, "gauge");

        // A capped run of pipe with a gauge on its side.
        BlockState pipe = AtmosBlocks.PIPE.get().defaultBlockState();
        List<BlockPos> run = List.of(
                util.grid().at(4, 1, 3),
                util.grid().at(3, 1, 3),
                util.grid().at(2, 1, 3),
                util.grid().at(1, 1, 3),
                util.grid().at(0, 1, 3));
        Map<BlockPos, BlockState> pipes = new LinkedHashMap<>();
        run.forEach(pos -> pipes.put(pos, pipe));
        pipes.put(run.getFirst(), PumpScenes.cap(Direction.WEST));
        pipes.put(run.getLast(), PumpScenes.cap(Direction.EAST));
        Build.revealAll(scene, util, pipes, Direction.DOWN);
        BlockPos gauge = run.get(1).north();
        Build.reveal(scene, util, gauge, facing(Direction.NORTH), Direction.SOUTH);
        Vec3 dial = Power.panel(util, gauge, Direction.NORTH);
        Say.at(scene, dial, "gauge.place");

        // Gas comes in, and the needle climbs with it.
        fill(scene, util, gauge, run, dial, "gauge.needle");

        // A use turns the dial to the temperature, room temperature here, and a sneaking use back.
        Hand.use(scene, util, gauge, Direction.NORTH, ItemStack.EMPTY);
        read(scene, gauge, GaugeReading.TEMPERATURE);
        needle(scene, util, gauge, 0.3);
        Say.at(scene, dial, "gauge.use");
        Hand.sneakUse(scene, util, gauge, Direction.NORTH, ItemStack.EMPTY);
        read(scene, gauge, GaugeReading.PRESSURE);
        needle(scene, util, gauge, FULL);
        Say.at(scene, dial, "gauge.back");

        // A comparator beside it reads how far round the needle is, and lights a lamp.
        BlockPos comparator = gauge.west();
        BlockPos wire = comparator.west();
        BlockPos lamp = wire.west();
        Map<BlockPos, BlockState> redstone = new LinkedHashMap<>();
        redstone.put(
                comparator,
                Blocks.COMPARATOR
                        .defaultBlockState()
                        .setValue(ComparatorBlock.FACING, Direction.EAST)
                        .setValue(ComparatorBlock.POWERED, true));
        redstone.put(wire, Blocks.REDSTONE_WIRE.defaultBlockState().setValue(RedStoneWireBlock.POWER, 7));
        redstone.put(lamp, Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true));
        Build.revealAll(scene, util, redstone, Direction.DOWN);
        scene.effects().indicateRedstone(comparator);
        Say.at(scene, util.vector().centerOf(comparator), "gauge.comparator");
        Build.remove(scene, util, comparator, wire, lamp);

        BlockPos canister = util.grid().at(1, 1, 1);
        Build.drop(scene, util, canister, AtmosBlocks.CANISTER.get().defaultBlockState());
        BlockPos second = canister.north();
        Build.reveal(scene, util, second, facing(Direction.NORTH), Direction.SOUTH);
        needle(scene, util, second, 0.6);
        Say.at(scene, Power.panel(util, second, Direction.NORTH), "gauge.others");
        scene.markAsFinished();
    }

    /** Where a needle ends up after {@link #fill}. */
    static final double FULL = 0.45;

    /** The needle's steps as gas comes in, and the ticks each takes: one pass of a flow of five blocks. */
    private static final double[] CLIMB = {0.15, 0.3, FULL};

    private static final int PASS = 30;

    /** Gas running along five blocks, again and again, a gauge's needle climbing with it, under a line. */
    static void fill(
            SceneBuilder scene, SceneBuildingUtil util, BlockPos gauge, List<BlockPos> run, Vec3 at, String key) {
        Say.over(scene, CLIMB.length * PASS, at, key);
        for (double along : CLIMB) {
            needle(scene, util, gauge, along);
            Gas.flow(scene, PASS, run);
        }
        scene.idle(10);
    }

    /** A gauge on the side of a block, its dial facing a way and reading the pressure. */
    static BlockState facing(Direction facing) {
        return AtmosBlocks.GAUGE.get().defaultBlockState().setValue(GaugeBlock.FACING, facing);
    }

    /** Turns a gauge's needle, 0 at rest to 1 at the top. It sweeps there, as in the game. */
    static void needle(SceneBuilder scene, SceneBuildingUtil util, BlockPos gauge, double along) {
        int step = (int) Math.round(along * GaugeBlockEntity.STEPS);
        scene.world()
                .modifyBlockEntityNBT(
                        util.select().position(gauge), GaugeBlockEntity.class, tag -> tag.putInt("Needle", step));
    }

    private static void read(SceneBuilder scene, BlockPos gauge, GaugeReading reading) {
        Build.change(scene, gauge, s -> s.setValue(GaugeReading.PROPERTY, reading));
    }
}
