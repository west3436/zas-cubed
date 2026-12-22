package io.github.west3436.zas.atmos.gas;

import io.github.west3436.ss13.device.DeviceTicks;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.api.relocation.Relocations;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * What becomes of the gas a block holds when the block is removed. A block entity takes its gas out of
 * whatever shares it first, such as its pipe network, and then {@linkplain #settle settles} it here, so
 * the gas is in one place whichever way it goes.
 */
public enum GasFate {
    /** Into the cell (CONT-009), as when a pipe is broken. */
    RELEASED,
    /** Kept, for the item that carries it away, as when a canister is mined (CONT-017). */
    KEPT,
    /** Gone with the block, as when a canister is broken in creative. */
    DESTROYED;

    /**
     * Settles the gas of a block entity that is being removed. If a mover is taking the block, the block
     * entity keeps its gas whatever its fate, since the mover carries it in the data it copies (CONT-156).
     *
     * @param level the level
     * @param pos the block
     * @param gas its gas, in nothing else any more
     * @param keep puts the gas back in the block entity's own store
     * @param point where released gas goes
     * @param source who releases it, for the conservation ledger
     */
    public void settle(
            ServerLevel level, BlockPos pos, GasParcel gas, Consumer<GasParcel> keep, Vec3 point, SourceId source) {
        if (this == KEPT || Relocations.isMoving(level, pos)) {
            keep.accept(gas);
        } else if (this == RELEASED && !gas.isEmpty()) {
            GasMutations.add(level, point, gas, source);
        }
    }

    /**
     * The fate a break decides just before it removes the block. It holds for that game tick only: a mod
     * may ask for a block's drops and then leave it standing, and when it does go later its gas is
     * released as usual.
     */
    public static final class Plan {
        private GasFate fate = RELEASED;
        private long at = Long.MIN_VALUE;

        /** Decides the fate, for a removal in this game tick. */
        public void set(ServerLevel level, GasFate fate) {
            this.fate = fate;
            at = DeviceTicks.now(level);
        }

        /** The fate of a removal now. */
        public GasFate now(ServerLevel level) {
            return at == DeviceTicks.now(level) ? fate : RELEASED;
        }
    }
}
