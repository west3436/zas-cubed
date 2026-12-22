package io.github.west3436.zas.atmos.compat.ponder.scenes;

import io.github.west3436.zas.atmos.compat.ponder.scene.Build;
import io.github.west3436.zas.atmos.compat.ponder.scene.Gas;
import io.github.west3436.zas.atmos.compat.ponder.scene.Hand;
import io.github.west3436.zas.atmos.compat.ponder.scene.Say;
import io.github.west3436.zas.atmos.compat.ponder.scene.Stage;
import io.github.west3436.zas.atmos.controller.AreaAirControllerBlock;
import io.github.west3436.zas.atmos.controller.ControllerStatus;
import io.github.west3436.zas.atmos.inline.InlineDeviceBlock;
import io.github.west3436.zas.atmos.pipe.PipeColor;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import io.github.west3436.zas.atmos.teg.TegBlock;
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
import net.minecraft.world.phys.Vec3;

/** The thermoelectric generator: its core and its two circulators. */
public final class TegScenes {
    private TegScenes() {}

    /** A core between two circulators, a hot loop through one and a cold loop through the other. */
    public static void generator(SceneBuilder scene, SceneBuildingUtil util) {
        Stage.open(scene, "teg");

        // The core with its front to the viewer, and a circulator on each side, its ends front and back.
        BlockPos core = util.grid().at(3, 1, 3);
        BlockPos hot = core.east();
        BlockPos cold = core.west();
        Vec3 front = util.vector().blockSurface(core, Direction.NORTH);
        Build.drop(
                scene,
                util,
                core,
                AtmosBlocks.TEG.get().defaultBlockState().setValue(TegBlock.FACING, Direction.NORTH));
        BlockState circulator =
                AtmosBlocks.CIRCULATOR.get().defaultBlockState().setValue(InlineDeviceBlock.FACING, Direction.NORTH);
        Map<BlockPos, BlockState> sides = new LinkedHashMap<>();
        sides.put(hot, circulator);
        sides.put(cold, circulator);
        Build.revealAll(scene, util, sides, Direction.DOWN);
        scene.overlay().showOutline(PonderPalette.GREEN, "hot", util.select().position(hot), Say.LINE);
        scene.overlay().showOutline(PonderPalette.GREEN, "cold", util.select().position(cold), Say.LINE);
        Say.at(scene, util.vector().topOf(core), "teg.sides");
        Say.at(scene, util.vector().topOf(hot), "inline.ends");

        // A loop of pipe through each, with a pump in it.
        List<BlockPos> hotLoop = loop(scene, util, hot, Direction.EAST, PipeColor.RED);
        Say.at(scene, util.vector().topOf(hot), "teg.hot");
        List<BlockPos> coldLoop = loop(scene, util, cold, Direction.WEST, PipeColor.BLUE);
        Say.at(scene, util.vector().topOf(cold), "teg.cold");
        Selection running = util.select()
                .position(hot)
                .add(util.select().position(cold))
                .add(util.select().position(hotLoop.getFirst()))
                .add(util.select().position(coldLoop.getFirst()));
        Build.change(scene, running, s -> s.setValue(InlineDeviceBlock.ON, true));
        int flowing = Say.LINE + 40;
        Say.over(scene, flowing, util.vector().topOf(hotLoop.getFirst()), "teg.pumps");
        Gas.flow(scene, flowing, hotLoop, coldLoop);
        scene.idle(10);

        Hand.use(scene, util, core, Direction.NORTH, ItemStack.EMPTY);
        output(scene, core, 1);
        Say.at(scene, front, "teg.use");

        // As the hot loop gets hotter, its front lights more bars.
        Say.over(scene, Say.LINE + 4 * MORE, front, "teg.power");
        for (int bars = 2; bars <= TegBlock.MAX_OUTPUT; bars++) {
            scene.idle(MORE);
            output(scene, core, bars);
        }
        scene.idle(Say.LINE + 10);

        // An area air controller on it takes its power.
        BlockPos controller = core.above();
        Map<BlockPos, BlockState> wall = new LinkedHashMap<>();
        wall.put(core.south(), AtmosBlocks.STATION_WALL.get().defaultBlockState());
        wall.put(controller.south(), AtmosBlocks.STATION_WALL.get().defaultBlockState());
        Build.revealAll(scene, util, wall, Direction.DOWN);
        Build.reveal(
                scene,
                util,
                controller,
                AtmosBlocks.AREA_AIR_CONTROLLER
                        .get()
                        .defaultBlockState()
                        .setValue(AreaAirControllerBlock.FACING, Direction.NORTH)
                        .setValue(AreaAirControllerBlock.STATUS, ControllerStatus.SAFE),
                Direction.SOUTH);
        Say.at(scene, util.vector().blockSurface(controller, Direction.NORTH), "generator.controller");
        scene.markAsFinished();
    }

    /** The ticks between the bars its front lights as it makes more. */
    private static final int MORE = 15;

    private static void output(SceneBuilder scene, BlockPos core, int bars) {
        Build.change(scene, core, s -> s.setValue(TegBlock.OUTPUT, bars));
    }

    /**
     * Shows a loop of dyed pipe through a circulator whose gas goes north, with a pump beside the
     * circulator that sends the gas back south.
     *
     * @param out the way from the circulator to the pump
     * @return the loop's blocks, the way its gas goes, from the pump round to the pump
     */
    private static List<BlockPos> loop(
            SceneBuilder scene, SceneBuildingUtil util, BlockPos circulator, Direction out, PipeColor color) {
        BlockPos pump = circulator.relative(out);
        List<BlockPos> pipes = List.of(pump.south(), circulator.south(), circulator.north(), pump.north());
        BlockState pipe = AtmosBlocks.PIPE.get().defaultBlockState().setValue(PipeColor.PROPERTY, color);
        Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
        pipes.forEach(pos -> blocks.put(pos, pipe));
        blocks.put(
                pump,
                AtmosBlocks.PRESSURE_PUMP
                        .get()
                        .defaultBlockState()
                        .setValue(InlineDeviceBlock.FACING, Direction.SOUTH));
        Build.revealAll(scene, util, blocks, Direction.DOWN);
        return List.of(pump, pipes.get(0), pipes.get(1), circulator, pipes.get(2), pipes.get(3), pump);
    }
}
