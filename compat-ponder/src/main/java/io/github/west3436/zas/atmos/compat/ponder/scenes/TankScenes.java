package io.github.west3436.zas.atmos.compat.ponder.scenes;

import io.github.west3436.zas.atmos.compat.ponder.scene.Build;
import io.github.west3436.zas.atmos.compat.ponder.scene.Gas;
import io.github.west3436.zas.atmos.compat.ponder.scene.Hand;
import io.github.west3436.zas.atmos.compat.ponder.scene.Power;
import io.github.west3436.zas.atmos.compat.ponder.scene.Say;
import io.github.west3436.zas.atmos.compat.ponder.scene.Stage;
import io.github.west3436.zas.atmos.failure.ContainerFailure;
import io.github.west3436.zas.atmos.pipe.PipeColor;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import io.github.west3436.zas.atmos.tank.LargeTankBlock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.createmod.ponder.api.PonderPalette;
import net.createmod.ponder.api.scene.SceneBuilder;
import net.createmod.ponder.api.scene.SceneBuildingUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/** The large gas tank. */
public final class TankScenes {
    private TankScenes() {}

    /** The pipe under it, a gauge on it as it fills, a dye, and the pressure it bursts at. */
    public static void largeTank(SceneBuilder scene, SceneBuildingUtil util) {
        Stage.open(scene, "large_gas_tank");

        // It stands on the end of a run of pipe, which joins it from below.
        BlockPos below = util.grid().at(3, 1, 2);
        BlockPos lower = below.above();
        BlockPos upper = lower.above();
        List<BlockPos> run = List.of(
                util.grid().at(0, 1, 2), util.grid().at(1, 1, 2), util.grid().at(2, 1, 2), below, lower);
        BlockState pipe = AtmosBlocks.PIPE.get().defaultBlockState();
        Map<BlockPos, BlockState> pipes = new LinkedHashMap<>();
        pipes.put(run.get(0), PumpScenes.cap(Direction.EAST));
        pipes.put(run.get(1), pipe);
        pipes.put(run.get(2), pipe);
        pipes.put(below, pipe);
        Build.revealAll(scene, util, pipes, Direction.DOWN);
        BlockState tank = AtmosBlocks.LARGE_GAS_TANK.get().defaultBlockState();
        Map<BlockPos, BlockState> halves = new LinkedHashMap<>();
        halves.put(lower, tank.setValue(LargeTankBlock.HALF, DoubleBlockHalf.LOWER));
        halves.put(upper, tank.setValue(LargeTankBlock.HALF, DoubleBlockHalf.UPPER));
        Build.revealAll(scene, util, halves, Direction.DOWN);
        scene.overlay().showOutline(PonderPalette.GREEN, "below", util.select().position(below), Say.LINE);
        Say.at(scene, util.vector().centerOf(below), "connector_port.pipe_below");

        // A gauge on it, whose needle climbs as the tank takes gas from its pipes.
        BlockPos gauge = lower.north();
        Build.reveal(scene, util, gauge, GaugeScenes.facing(Direction.NORTH), Direction.SOUTH);
        Say.at(scene, Power.panel(util, gauge, Direction.NORTH), "large_tank.gauge");
        GaugeScenes.fill(scene, util, gauge, run, util.vector().centerOf(upper), "large_tank.fills");

        Hand.use(scene, util, upper, Direction.UP, new ItemStack(Items.BLUE_DYE));
        Build.change(scene, util.select().fromTo(lower, upper), s -> s.setValue(PipeColor.PROPERTY, PipeColor.BLUE));
        Say.at(scene, util.vector().topOf(upper), "canister.dye");

        Say.at(
                scene,
                util.vector().topOf(upper),
                "large_tank.ruptures",
                Gas.pressure(ContainerFailure.CANISTER_RATED_KPA));
        scene.markAsFinished();
    }
}
