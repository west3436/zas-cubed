package io.github.west3436.zas.compat.pneumaticcraft;

import io.github.west3436.zas.api.ServerThread;
import io.github.west3436.zas.api.atmosphere.AtmosphereState;
import io.github.west3436.zas.api.atmosphere.Atmospheres;
import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.api.mutation.MutationResult;
import io.github.west3436.zas.api.mutation.SourceId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/**
 * Air that a PneumaticCraft machine or tube leaks into a sealed room fills the room (COMPAT-012),
 * as standard air at 293.15 K, so many moles a mL ({@link PncSettings#molesPerMillilitre}).
 *
 * <ul>
 *   <li><b>Counting.</b> PneumaticCraft has no leak event, and a leak can't be told from outside: at
 *       the open end of a tube with little air in it, what comes in leaks out within the same tick,
 *       so the tube always reads empty. So a hook ({@code LeakMixin}) counts what each leak takes
 *       out of a machine air handler, where PneumaticCraft does it: from an open side, and through a
 *       Security Upgrade or a Safety Tube Module.
 *   <li><b>Sending.</b> Once an atmos tick, what each side of each block leaked goes into the zone of
 *       the cell it faces, in one gas mutation. Into open air, into a solid block or into nothing
 *       loaded it is left to PneumaticCraft, which deletes it, as it does without ZAS³.
 * </ul>
 *
 * <p>A block that doesn't leak costs nothing.
 *
 * <p><b>Not counted.</b> A handler below 0 bar, such as a Vacuum Pump's, leaks air in, which
 * PneumaticCraft makes from nothing; the room is left as it is.
 *
 * <p>Server thread.
 */
public final class PncLeaks {
    /** Who the adapter's leak mutations are made by. */
    public static final SourceId SOURCE = SourceId.of("zas", "pneumaticcraft_leak");

    /** What has leaked in each level since the last atmos tick, in mL. */
    private static final Map<ServerLevel, Map<Opening, Long>> LEVELS = new WeakHashMap<>();

    private PncLeaks() {}

    /** The side of a block that air leaks from. */
    private record Opening(BlockPos pos, Direction side) {}

    /**
     * What one atmos tick sent to a zone from one side of a block.
     *
     * @param from the block that leaked
     * @param millilitres the air, in PneumaticCraft's mL
     * @param result what ZAS³ made of it, complete once the atmos tick that applies it has been
     */
    public record Sent(BlockPos from, long millilitres, CompletableFuture<MutationResult> result) {}

    /**
     * A block's air handler has leaked. {@code LeakMixin} calls it as PneumaticCraft makes the leak.
     *
     * @param owner the block
     * @param side the side the air left by
     * @param millilitres the air it lost, in mL; 0 or less, as on a client, counts for nothing
     */
    public static void leaked(BlockEntity owner, Direction side, int millilitres) {
        if (millilitres > 0
                && owner.getLevel() instanceof ServerLevel level
                && PneumaticCraftCompat.isActive()
                && PncSettings.leaksFillRooms()) {
            LEVELS.computeIfAbsent(level, l -> new LinkedHashMap<>())
                    .merge(new Opening(owner.getBlockPos(), side), (long) millilitres, Long::sum);
        }
    }

    /** After a level has ticked: once an atmos tick, the leaks go to their zones. */
    static void afterTick(LevelTickEvent.Post event) {
        if (event.getLevel() instanceof ServerLevel level) {
            int period = Atmospheres.periodTicks();
            if (period > 0 && level.getGameTime() % period == 0) {
                step(level);
            }
        }
    }

    /** The server has stopped: nothing is kept for the next one. */
    static void forget() {
        LEVELS.clear();
    }

    /**
     * Sends what was leaked to the zones the leaks face. {@link #afterTick} calls it once an atmos
     * tick; GameTests call it directly.
     *
     * @param level the level
     * @return what went to zones, a mutation for each side that leaked into one
     */
    @ServerThread
    public static List<Sent> step(ServerLevel level) {
        Map<Opening, Long> leaks = LEVELS.remove(level);
        double perMl = PncSettings.molesPerMillilitre();
        if (leaks == null || !(perMl > 0)) {
            return List.of();
        }
        List<Sent> sent = new ArrayList<>();
        leaks.forEach((opening, leaked) -> {
            BlockPos into = opening.pos.relative(opening.side);
            if (level.isLoaded(into) && Atmospheres.at(level, into).state() == AtmosphereState.ZONED) {
                Vec3 point = across(opening.pos, opening.side);
                sent.add(new Sent(
                        opening.pos,
                        leaked,
                        GasMutations.add(level, point, AirUnits.standardAir(leaked * perMl), SOURCE)));
            }
        });
        return sent;
    }

    /** A point just across one side of a block: in the cell that touches the middle of that face. */
    static Vec3 across(BlockPos pos, Direction side) {
        double reach = 0.5 + 1.0 / 32;
        return new Vec3(
                pos.getX() + 0.5 + side.getStepX() * reach,
                pos.getY() + 0.5 + side.getStepY() * reach,
                pos.getZ() + 0.5 + side.getStepZ() * reach);
    }
}
