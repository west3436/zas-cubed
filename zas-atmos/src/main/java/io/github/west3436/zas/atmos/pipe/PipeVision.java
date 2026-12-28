package io.github.west3436.zas.atmos.pipe;

import io.github.west3436.ss13.api.vision.VisionModes;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import net.minecraft.world.level.block.Block;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.registries.DeferredBlock;

/**
 * Pipes in SS13 Framework's T-ray view (#543), which shows the parts under floors and in walls. A pipe,
 * an end cap, a radiator pipe and a radiator adaptor are in the view's block tag, {@code
 * #ss13_framework:shown_in_vision/t_ray}, and show as they are. A pipe in a casing ({@link
 * EncasedPipeBlock}) looks like its casing, so the view draws the bare pipe in its place, with its dye
 * and its connections.
 *
 * <p>No item of ZAS³'s gives the view. An item in {@code #ss13_framework:grants_vision/t_ray} does,
 * from another mod or a data pack.
 */
public final class PipeVision {
    private PipeVision() {}

    /** Registers the listener. Called once, from the mod constructor, with the content on. */
    public static void register(IEventBus modBus) {
        modBus.addListener(PipeVision::setup);
    }

    /** On both sides, though only a client draws it, so a server's GameTests can ask what shows. */
    private static void setup(FMLCommonSetupEvent event) {
        VisionModes.show(
                VisionModes.T_RAY,
                (level, pos, state) -> AtmosBlocks.PIPE.get().withPropertiesOf(state),
                AtmosBlocks.encasedPipes().stream().map(DeferredBlock::get).toArray(Block[]::new));
    }
}
