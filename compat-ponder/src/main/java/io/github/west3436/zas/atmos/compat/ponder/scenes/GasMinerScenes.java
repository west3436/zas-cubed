package io.github.west3436.zas.atmos.compat.ponder.scenes;

import io.github.west3436.zas.api.gas.StandardAir;
import io.github.west3436.zas.atmos.compat.ponder.scene.Build;
import io.github.west3436.zas.atmos.compat.ponder.scene.Gas;
import io.github.west3436.zas.atmos.compat.ponder.scene.Hand;
import io.github.west3436.zas.atmos.compat.ponder.scene.Say;
import io.github.west3436.zas.atmos.compat.ponder.scene.Stage;
import io.github.west3436.zas.atmos.miner.GasMinerBlock;
import io.github.west3436.zas.atmos.miner.GasMinerBlockEntity;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.createmod.ponder.api.scene.SceneBuilder;
import net.createmod.ponder.api.scene.SceneBuildingUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/** The gas miner, a creative block. */
public final class GasMinerScenes {
    private GasMinerScenes() {}

    /** A miner fills a small glass room to its pressure, then loses its gas to the open air. */
    public static void gasMiner(SceneBuilder scene, SceneBuildingUtil util) {
        Stage.open(scene, "gas_miner");

        BlockPos miner = util.grid().at(3, 1, 3);
        Build.drop(
                scene,
                util,
                miner,
                AtmosBlocks.GAS_MINER.get().defaultBlockState().setValue(GasMinerBlock.FACING, Direction.NORTH));
        Say.at(scene, util.vector().topOf(miner), "gas_miner.creative");

        // Its window sets its gas, whose colour its band takes, and only operators can set it in survival.
        Hand.use(scene, util, miner, Direction.UP, ItemStack.EMPTY);
        scene.world()
                .modifyBlockEntityNBT(
                        util.select().position(miner),
                        GasMinerBlockEntity.class,
                        tag -> tag.putString("Gas", StandardAir.NITROGEN.toString()),
                        true);
        Say.at(scene, util.vector().topOf(miner), "gas_miner.use");
        Say.at(scene, util.vector().topOf(miner), "gas_miner.operators");

        // A sealed room of glass, two blocks long, in front of its face.
        BlockPos near = miner.north();
        BlockPos far = near.north();
        BlockPos end = far.north();
        BlockState glass = AtmosBlocks.REINFORCED_GLASS_BLOCK.get().defaultBlockState();
        Map<BlockPos, BlockState> room = new LinkedHashMap<>();
        room.put(end, glass);
        for (BlockPos inside : List.of(near, far)) {
            room.put(inside.west(), glass);
            room.put(inside.east(), glass);
            room.put(inside.above(), glass);
        }
        Build.revealAll(scene, util, room, Direction.DOWN);

        // Switched on, it fills the room until it is at its pressure.
        Build.change(scene, miner, s -> s.setValue(GasMinerBlock.ON, true));
        double[] kpa = {StandardAir.PRESSURE / 3, StandardAir.PRESSURE * 2 / 3, StandardAir.PRESSURE};
        Gas.puff(scene, util, miner, Direction.NORTH, (Say.LINE + 10 + kpa.length * READING) / 2);
        Say.at(scene, util.vector().topOf(miner), "gas_miner.fills");
        for (double now : kpa) {
            Say.line(scene, READING, "reading.pressure", Gas.pressure(now))
                    .pointAt(util.vector().centerOf(far))
                    .placeNearTarget();
            scene.idle(READING);
        }
        scene.idle(10);
        Say.at(scene, util.vector().topOf(miner), "gas_miner.stops");

        // With the room open, its gas goes out into the open air.
        Build.remove(scene, util, end);
        Gas.puff(scene, util, miner, Direction.NORTH, (Say.LINE + 10) / 2);
        Say.at(scene, util.vector().centerOf(end), "gas_miner.open_air");
        Say.at(scene, util.vector().topOf(miner), "passive_vent.no_power");
        scene.markAsFinished();
    }

    /** How long each of the filling room's readings stays, in ticks. */
    private static final int READING = 30;
}
