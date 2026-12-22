package io.github.west3436.zas.compat.kubejs;

import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.api.mutation.MutationResult;
import io.github.west3436.zas.api.mutation.SourceId;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * What a server script sees as {@code GasMutations} (COMPAT-051): the API's {@link GasMutations},
 * call for call, with answers that report what a script's callback throws ({@link ScriptFuture}).
 */
public final class ScriptGasMutations {
    static final ScriptGasMutations INSTANCE = new ScriptGasMutations();

    private ScriptGasMutations() {}

    /**
     * {@link GasMutations#add}.
     *
     * @param level the level
     * @param point where
     * @param gas the gas to add
     * @param source who adds it
     * @return what became of it, once the atmos tick that adds it is applied
     */
    public CompletableFuture<MutationResult> add(ServerLevel level, Vec3 point, GasParcel gas, SourceId source) {
        return ScriptFuture.of("GasMutations.add", source, GasMutations.add(level, point, gas, source));
    }

    /**
     * {@link GasMutations#remove}.
     *
     * @param level the level
     * @param point where
     * @param moles the most to remove of each gas
     * @param source who removes it
     * @return what was removed, once the atmos tick that removes it is applied
     */
    public CompletableFuture<MutationResult> remove(
            ServerLevel level, Vec3 point, Map<ResourceLocation, Double> moles, SourceId source) {
        return ScriptFuture.of("GasMutations.remove", source, GasMutations.remove(level, point, moles, source));
    }
}
