package io.github.west3436.zas.compat.kubejs;

import io.github.west3436.zas.api.mutation.HeatMutations;
import io.github.west3436.zas.api.mutation.HeatResult;
import io.github.west3436.zas.api.mutation.SourceId;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * What a server script sees as {@code HeatMutations} (COMPAT-051): the API's {@link HeatMutations},
 * call for call, with answers that report what a script's callback throws ({@link ScriptFuture}).
 */
public final class ScriptHeatMutations {
    static final ScriptHeatMutations INSTANCE = new ScriptHeatMutations();

    private ScriptHeatMutations() {}

    /**
     * {@link HeatMutations#add}.
     *
     * @param level the level
     * @param point where
     * @param joules the heat to add
     * @param source who adds it
     * @return what became of it, once the atmos tick that adds it is applied
     */
    public CompletableFuture<HeatResult> add(ServerLevel level, Vec3 point, double joules, SourceId source) {
        return ScriptFuture.of("HeatMutations.add", source, HeatMutations.add(level, point, joules, source));
    }

    /**
     * {@link HeatMutations#remove}.
     *
     * @param level the level
     * @param point where
     * @param joules the most heat to remove
     * @param source who removes it
     * @return what was removed, once the atmos tick that removes it is applied
     */
    public CompletableFuture<HeatResult> remove(ServerLevel level, Vec3 point, double joules, SourceId source) {
        return ScriptFuture.of("HeatMutations.remove", source, HeatMutations.remove(level, point, joules, source));
    }
}
