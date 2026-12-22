package io.github.west3436.zas.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The game ticks a player's client has floated in the air for, which a server without {@code
 * allow-flight} counts to kick a player for flying. {@link io.github.west3436.zas.airflow.Airflow}
 * sets it back to 0 while the server itself has a flow carry the player (FLOW-002).
 */
@Mixin(ServerGamePacketListenerImpl.class)
public interface FloatingTicksAccessor {
    @Accessor("aboveGroundTickCount")
    int zas$floatingTicks();

    @Accessor("aboveGroundTickCount")
    void zas$setFloatingTicks(int ticks);
}
