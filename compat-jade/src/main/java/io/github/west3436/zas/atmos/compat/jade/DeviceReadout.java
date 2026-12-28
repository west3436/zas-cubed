package io.github.west3436.zas.atmos.compat.jade;

import io.github.west3436.ss13.compat.jade.Reading;
import io.github.west3436.ss13.compat.jade.ReadoutData;
import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.github.west3436.zas.atmos.tank.LargeTankBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;
import snownee.jade.api.BlockAccessor;

/**
 * The readout's server part: what the device looked at reads now, which SS13 Framework puts in Jade's
 * answer to the client as a few bytes. A reading is a handful of field reads, so it costs the same
 * whatever the size of the network or the room.
 */
final class DeviceReadout {
    /** Registered under {@code zas_atmos:readout}, the id Jade's settings list the readout by. */
    static final ReadoutData DATA =
            new ReadoutData(ZasAtmosMod.id("readout"), DeviceCodec.CODEC, new ReadoutData.Source() {
                /** A device with nothing to read asks the server nothing. */
                @Override
                public boolean reads(BlockAccessor accessor) {
                    return DeviceReadings.reads(device(accessor));
                }

                @Override
                public @Nullable Reading read(BlockAccessor accessor) {
                    return DeviceReadings.of(device(accessor));
                }
            });

    private DeviceReadout() {}

    /** The block entity a block reads: its own, or for a large tank's upper half its lower half's. */
    private static @Nullable BlockEntity device(BlockAccessor accessor) {
        BlockEntity be = accessor.getBlockEntity();
        return be != null ? be : LargeTankBlock.entity(accessor.getLevel(), accessor.getPosition());
    }
}
