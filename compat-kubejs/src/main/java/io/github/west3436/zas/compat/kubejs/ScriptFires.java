package io.github.west3436.zas.compat.kubejs;

import io.github.west3436.zas.api.atmosphere.ZoneId;
import io.github.west3436.zas.api.fire.Fires;
import io.github.west3436.zas.api.fire.Ignition;
import io.github.west3436.zas.api.gas.GasMixture;
import io.github.west3436.zas.api.mutation.SourceId;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

/**
 * What a server script sees as {@code Fires} (COMPAT-051): the API's {@link Fires}, call for call,
 * with an answer that reports what a script's callback throws ({@link ScriptFuture}).
 */
public final class ScriptFires {
    /** {@link Fires#MAX_EXTINGUISH_BLOCKS}. */
    public static final int MAX_EXTINGUISH_BLOCKS = Fires.MAX_EXTINGUISH_BLOCKS;

    /** {@link Fires#DEFAULT_OXYGEN_FRACTION}. */
    public static final double DEFAULT_OXYGEN_FRACTION = Fires.DEFAULT_OXYGEN_FRACTION;

    /** {@link Fires#DEFAULT_OXYGEN_PRESSURE}. */
    public static final double DEFAULT_OXYGEN_PRESSURE = Fires.DEFAULT_OXYGEN_PRESSURE;

    static final ScriptFires INSTANCE = new ScriptFires();

    private ScriptFires() {}

    /**
     * {@link Fires#canBurnIn}.
     *
     * @param air the gas
     * @return true if fire can burn in it
     */
    public boolean canBurnIn(GasMixture air) {
        return Fires.canBurnIn(air);
    }

    /**
     * {@link Fires#hotspots}.
     *
     * @param level the level
     * @param zone the zone
     * @return its hotspots
     */
    public List<BlockPos> hotspots(Level level, ZoneId zone) {
        return Fires.hotspots(level, zone);
    }

    /**
     * {@link Fires#isBurning}.
     *
     * @param level the level
     * @param zone the zone
     * @return true if it has a hotspot
     */
    public boolean isBurning(Level level, ZoneId zone) {
        return Fires.isBurning(level, zone);
    }

    /**
     * {@link Fires#isHotspot}.
     *
     * @param level the level
     * @param pos the position
     * @return true if a fire burns gas there
     */
    public boolean isHotspot(Level level, BlockPos pos) {
        return Fires.isHotspot(level, pos);
    }

    /**
     * {@link Fires#ignite}.
     *
     * @param level the level
     * @param pos the ignition source's position
     * @param source what ignites
     * @return what it found, once the atmos tick that applies it is applied
     */
    public CompletableFuture<Ignition> ignite(ServerLevel level, BlockPos pos, SourceId source) {
        return ScriptFuture.of("Fires.ignite", source, Fires.ignite(level, pos, source));
    }

    /**
     * {@link Fires#extinguish}.
     *
     * @param level the level
     * @param from one corner
     * @param to the opposite corner
     * @return how many fire blocks were removed
     */
    public int extinguish(ServerLevel level, BlockPos from, BlockPos to) {
        return Fires.extinguish(level, from, to);
    }
}
