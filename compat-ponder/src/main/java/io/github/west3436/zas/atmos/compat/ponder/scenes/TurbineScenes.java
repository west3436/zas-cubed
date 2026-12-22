package io.github.west3436.zas.atmos.compat.ponder.scenes;

import io.github.west3436.ss13.registry.FrameworkItems;
import io.github.west3436.zas.atmos.compat.ponder.scene.Build;
import io.github.west3436.zas.atmos.compat.ponder.scene.Gas;
import io.github.west3436.zas.atmos.compat.ponder.scene.Hand;
import io.github.west3436.zas.atmos.compat.ponder.scene.Say;
import io.github.west3436.zas.atmos.compat.ponder.scene.Stage;
import io.github.west3436.zas.atmos.igniter.IgniterBlock;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import io.github.west3436.zas.atmos.turbine.TurbineControllerBlock;
import io.github.west3436.zas.atmos.turbine.TurbinePartBlock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.createmod.ponder.api.PonderPalette;
import net.createmod.ponder.api.scene.SceneBuilder;
import net.createmod.ponder.api.scene.SceneBuildingUtil;
import net.createmod.ponder.api.scene.Selection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/** The gas turbine: its compressor, its turbine and its controller. */
public final class TurbineScenes {
    private TurbineScenes() {}

    /** A burning chamber between a compressor and a turbine, run by a controller. */
    public static void turbine(SceneBuilder scene, SceneBuildingUtil util) {
        Stage.open(scene, "turbine");

        // The two parts in line, two open blocks between them, their gas going north.
        BlockPos compressor = util.grid().at(5, 1, 5);
        BlockPos igniter = util.grid().at(5, 1, 4);
        BlockPos chamber = util.grid().at(5, 1, 3);
        BlockPos turbine = util.grid().at(5, 1, 2);
        Map<BlockPos, BlockState> parts = new LinkedHashMap<>();
        parts.put(
                compressor,
                AtmosBlocks.COMPRESSOR.get().defaultBlockState().setValue(TurbinePartBlock.FACING, Direction.NORTH));
        parts.put(
                turbine,
                AtmosBlocks.TURBINE.get().defaultBlockState().setValue(TurbinePartBlock.FACING, Direction.NORTH));
        Build.revealAll(scene, util, parts, Direction.DOWN);
        int flowing = Say.LINE + 20;
        Say.over(scene, flowing, util.vector().topOf(compressor), "turbine.facing");
        Gas.flow(scene, flowing, List.of(compressor, igniter, chamber, turbine));
        scene.idle(10);
        scene.overlay().showOutline(PonderPalette.GREEN, "gap", util.select().fromTo(igniter, chamber), Say.LINE);
        Say.at(scene, util.vector().centerOf(chamber), "turbine.gap");

        // An igniter between them, and walls round it: glass toward the viewer.
        Build.drop(scene, util, igniter, AtmosBlocks.IGNITER.get().defaultBlockState());
        BlockState glass = AtmosBlocks.REINFORCED_GLASS_BLOCK.get().defaultBlockState();
        BlockState wall = AtmosBlocks.STATION_WALL.get().defaultBlockState();
        Map<BlockPos, BlockState> walls = new LinkedHashMap<>();
        for (BlockPos inside : List.of(igniter, chamber)) {
            walls.put(inside.east(), wall);
            walls.put(inside.west(), glass);
            walls.put(inside.above(), glass);
        }
        Build.revealAll(scene, util, walls, Direction.DOWN);
        Say.at(scene, util.vector().centerOf(chamber.west()), "turbine.chamber");

        // Pipe at the compressor's back.
        BlockPos feed = compressor.south();
        BlockState pipe = AtmosBlocks.PIPE.get().defaultBlockState();
        Map<BlockPos, BlockState> pipes = new LinkedHashMap<>();
        pipes.put(feed, pipe);
        pipes.put(feed.west(), pipe);
        pipes.put(feed.west(2), PumpScenes.cap(Direction.EAST));
        Build.revealAll(scene, util, pipes, Direction.DOWN);
        scene.overlay().showOutline(PonderPalette.GREEN, "feed", util.select().position(feed), Say.LINE);
        Say.at(scene, util.vector().topOf(feed), "turbine.feed");

        // The multitool links all three to a controller.
        BlockPos controller = util.grid().at(2, 1, 0);
        Build.drop(
                scene,
                util,
                controller,
                AtmosBlocks.TURBINE_CONTROLLER
                        .get()
                        .defaultBlockState()
                        .setValue(TurbineControllerBlock.FACING, Direction.NORTH));
        ItemStack multitool = new ItemStack(FrameworkItems.MULTITOOL.get());
        List<BlockPos> linked = List.of(turbine, compressor, igniter);
        int linking = linked.size() * Hand.SHOW + 20;
        Hand.use(scene, util, controller, Direction.UP, multitool);
        scene.overlay()
                .showOutline(
                        PonderPalette.GREEN, "picked", util.select().position(controller), Say.LINE + 10 + linking);
        Say.at(scene, util.vector().topOf(controller), "multitool.pick");
        Say.over(scene, linking, util.vector().topOf(controller), "turbine.link");
        for (int i = 0; i < linked.size(); i++) {
            BlockPos part = linked.get(i);
            Hand.use(scene, util, part, Direction.UP, multitool);
            scene.overlay()
                    .showOutline(PonderPalette.GREEN, part, util.select().position(part), linking - i * Hand.SHOW);
            scene.idle(Hand.SHOW - Hand.PAUSE);
        }
        scene.idle(30);

        Hand.use(scene, util, controller, Direction.UP, ItemStack.EMPTY);
        Say.at(scene, util.vector().topOf(controller), "turbine.use");

        // The igniter lights the gas, and what it burns to leaves through the turbine, which speeds up.
        Build.change(scene, igniter, s -> s.setValue(IgniterBlock.LIT, true));
        scene.idle(10);
        Build.reveal(scene, util, chamber, FireScenes.gasFire(), Direction.UP);
        Build.change(scene, igniter, s -> s.setValue(IgniterBlock.LIT, false));
        Build.change(scene, controller, s -> s.setValue(TurbineControllerBlock.RUNNING, true));
        Selection blades = util.select().position(compressor).add(util.select().position(turbine));
        int running = TurbinePartBlock.MAX_SPIN * FASTER + Say.LINE;
        Say.over(scene, running, util.vector().topOf(turbine), "turbine.spins");
        Gas.puff(scene, util, turbine, Direction.NORTH, running);
        for (int spin = 1; spin <= TurbinePartBlock.MAX_SPIN; spin++) {
            int now = spin;
            Build.change(scene, blades, s -> s.setValue(TurbinePartBlock.SPIN, now));
            scene.idle(FASTER);
        }
        scene.idle(Say.LINE + 10);

        Say.at(scene, util.vector().topOf(controller), "turbine.power");
        scene.markAsFinished();
    }

    /** The ticks each of the blades' speeds stays as the turbine speeds up. */
    private static final int FASTER = 20;
}
