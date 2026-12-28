package io.github.west3436.zas.atmos.gametest;

import io.github.west3436.ss13.api.vision.VisionModes;
import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.github.west3436.zas.atmos.pipe.EncasedPipeBlock;
import io.github.west3436.zas.atmos.pipe.PipeBlock;
import io.github.west3436.zas.atmos.pipe.PipeCapBlock;
import io.github.west3436.zas.atmos.pipe.PipeColor;
import io.github.west3436.zas.atmos.radiator.RadiatorAdaptorBlock;
import io.github.west3436.zas.atmos.radiator.RadiatorPipeBlock;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.registries.DeferredHolder;

/**
 * Pipes in SS13 Framework's T-ray view (#543): which of ZAS³'s blocks it shows, and what it draws for
 * each. How it looks is checked in a client.
 */
@GameTestHolder(ZasAtmosMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PipeVisionTests {
    private PipeVisionTests() {}

    /**
     * Every block that is a pipe shows, looked up by its class, so that a new pipe or casing left out
     * of the view fails here.
     */
    @GameTest(template = "empty")
    public static void every_pipe_shows_in_the_t_ray_view(GameTestHelper h) {
        int pipes = 0;
        for (DeferredHolder<Block, ? extends Block> holder : AtmosBlocks.BLOCKS.getEntries()) {
            Block block = holder.get();
            if (block instanceof PipeBlock
                    || block instanceof PipeCapBlock
                    || block instanceof RadiatorPipeBlock
                    || block instanceof RadiatorAdaptorBlock) {
                pipes++;
                h.assertTrue(
                        VisionModes.shows(VisionModes.T_RAY, block.defaultBlockState()),
                        holder.getId() + " doesn't show in the T-ray view");
            }
        }
        h.assertTrue(pipes >= 7, "only " + pipes + " pipe blocks were looked at");
        h.succeed();
    }

    /** A pipe in a casing is drawn as the bare pipe, with its dye and its connections, in every state. */
    @GameTest(template = "empty")
    public static void the_t_ray_view_draws_the_pipe_in_a_casing(GameTestHelper h) {
        BlockPos pos = h.absolutePos(BlockPos.ZERO);
        for (var cased : AtmosBlocks.encasedPipes()) {
            for (BlockState state : cased.get().getStateDefinition().getPossibleStates()) {
                BlockState drawn = VisionModes.shown(VisionModes.T_RAY, h.getLevel(), pos, state);
                h.assertTrue(drawn != null && drawn.is(AtmosBlocks.PIPE.get()), state + " is drawn as " + drawn);
                h.assertTrue(
                        drawn.getValue(PipeColor.PROPERTY) == state.getValue(PipeColor.PROPERTY),
                        state + " is drawn in another colour: " + drawn);
                PipeBlock.CONNECTIONS.forEach((side, connected) -> h.assertTrue(
                        drawn.getValue(connected).equals(state.getValue(connected)),
                        state + " is drawn joined otherwise " + side + ": " + drawn));
            }
        }
        h.succeed();
    }

    /** A bare pipe is drawn as it is, and a casing with no pipe in it doesn't show. */
    @GameTest(template = "empty")
    public static void the_t_ray_view_draws_no_casing(GameTestHelper h) {
        BlockPos pos = h.absolutePos(BlockPos.ZERO);
        BlockState pipe = AtmosBlocks.PIPE.get().defaultBlockState().setValue(PipeColor.PROPERTY, PipeColor.RED);
        h.assertTrue(
                VisionModes.shown(VisionModes.T_RAY, h.getLevel(), pos, pipe) == pipe,
                "a bare pipe is drawn otherwise");
        for (var cased : AtmosBlocks.encasedPipes()) {
            EncasedPipeBlock block = cased.get();
            h.assertFalse(
                    VisionModes.shows(VisionModes.T_RAY, block.shell().defaultBlockState()),
                    block.shell() + " shows with no pipe in it");
        }
        h.succeed();
    }
}
