package io.github.west3436.zas.compat.kubejs;

import io.github.west3436.zas.api.mutation.PinResult;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.api.mutation.ZonePins;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * What a server script sees as {@code ZonePins} (COMPAT-051): the API's {@link ZonePins}, call for
 * call, with answers that report what a script's callback throws ({@link ScriptFuture}).
 */
public final class ScriptZonePins {
    static final ScriptZonePins INSTANCE = new ScriptZonePins();

    private ScriptZonePins() {}

    /**
     * {@link ZonePins#pin}.
     *
     * @param level the level
     * @param point where
     * @param owner whose pin it is
     * @return what was pinned, once the atmos tick that pins it is applied
     */
    public CompletableFuture<PinResult> pin(ServerLevel level, Vec3 point, SourceId owner) {
        return ScriptFuture.of("ZonePins.pin", owner, ZonePins.pin(level, point, owner));
    }

    /**
     * {@link ZonePins#unpin}.
     *
     * @param level the level
     * @param owner whose pin it is
     * @return completes once the atmos tick that takes the pin out is applied
     */
    public CompletableFuture<Void> unpin(ServerLevel level, SourceId owner) {
        return ScriptFuture.of("ZonePins.unpin", owner, ZonePins.unpin(level, owner));
    }
}
