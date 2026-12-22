package io.github.west3436.zas.atmos.controller;

import java.util.Optional;
import net.minecraft.core.BlockPos;

/**
 * A device an area air controller commands as a scrubber (CONT-041, CONT-042, CONT-079). The
 * scrubber (CONT-015) implements it by mapping the order onto its own mode and gas selection.
 */
public interface ScrubberControl {
    /**
     * Applies the controller's order. Called once per atmos tick by the controller that runs the
     * device, on the server thread; the same order may come again every tick.
     */
    void scrubberOrder(ScrubberOrder order);

    /** Where the controller whose orders it follows now is, if it is known, as {@link VentControl#controller}. */
    default Optional<BlockPos> controller() {
        return Optional.empty();
    }
}
