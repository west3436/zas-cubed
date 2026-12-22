package io.github.west3436.zas.example;

import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.api.relocation.Relocations;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** The block of a {@link GasTankBlockEntity}. */
public final class GasTankBlock extends Block implements EntityBlock {
    /** Who lets a broken tank's gas out. */
    public static final SourceId BROKEN_TANK = SourceId.of(ExampleAddonMod.MOD_ID, "broken_tank");

    public GasTankBlock(Properties properties) {
        super(properties);
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new GasTankBlockEntity(pos, state);
    }

    /**
     * A broken tank lets its gas out where it stood, so none is lost: into the room, or into the open
     * air. One that a mover carries off keeps it, since the mover takes the tank's data along.
     */
    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moved) {
        if (!state.is(newState.getBlock())
                && level instanceof ServerLevel server
                && !Relocations.isMoving(server, pos)
                && server.getBlockEntity(pos) instanceof GasTankBlockEntity tank
                && !tank.gas().isEmpty()) {
            GasMutations.add(server, Vec3.atCenterOf(pos), tank.gas(), BROKEN_TANK);
        }
        super.onRemove(state, level, pos, newState, moved);
    }
}
