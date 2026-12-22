package io.github.west3436.zas.atmos.controller;

import java.util.Optional;
import net.minecraft.core.BlockPos;

/**
 * A device an area air controller commands as a vent (CONT-041, CONT-042). The vent (CONT-014)
 * implements it by mapping the order onto its own settings: {@link VentOrder#OFF} to off, and
 * {@link VentOrder#blow} to blowing with that external bound.
 */
public interface VentControl {
    /**
     * Applies the controller's order. Called once per atmos tick by the controller that runs the
     * device, on the server thread; the same order may come again every tick.
     */
    void ventOrder(VentOrder order);

    /**
     * Where the controller whose orders it follows now is, if it is known: with nobody's claim to go by,
     * as when an APC powers the device, that one goes on ordering it, and others that cover it don't.
     */
    default Optional<BlockPos> controller() {
        return Optional.empty();
    }
}
