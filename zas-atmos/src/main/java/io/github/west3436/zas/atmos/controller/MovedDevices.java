package io.github.west3436.zas.atmos.controller;

import io.github.west3436.ss13.api.tool.Linkable;
import io.github.west3436.zas.api.event.BlocksMovedEvent;
import io.github.west3436.zas.api.mutation.ZonePins;
import io.github.west3436.zas.api.relocation.Destination;
import io.github.west3436.zas.atmos.airlock.AirlockBlock;
import io.github.west3436.zas.atmos.airlock.AirlockBlockEntity;
import io.github.west3436.zas.atmos.firelock.FirelockLogic;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.neoforged.bus.api.IEventBus;
import org.jetbrains.annotations.Nullable;

/**
 * Devices a mover has moved with their blocks (CONT-156, API-067): each link to a block that moved
 * with it follows that block; a link to one that stayed is kept within a dimension and dropped across
 * dimensions. A turbine controller and its turbine and compressor, which keep each other's places,
 * do the same (CONT-190). Those links follow through SS13 Framework's {@link Linkable#rebaseAll},
 * which asks each moved block's capability ({@link io.github.west3436.zas.atmos.tool.Multitool}). An area air controller gives up its old position's pins, which its zone carried along,
 * and pins again from where it is; it keeps its central controller as the links do, and a central
 * controller keeps the area air controllers it had in the same way. A firelock stays alarmed by a
 * controller that moved with it, and an open airlock closes itself when it would have. Pipes,
 * devices and portable devices keep their gas while they are moved ({@link
 * io.github.west3436.zas.api.relocation.Relocations#isMoving}), since the mover carries it in their
 * data. A part the mover turns faces where it turned it, its pipe faces, a pipe's arms and a side
 * port with it, so it still joins the pipes that moved with it ({@link
 * io.github.west3436.ss13.device.BlockTurns}).
 */
public final class MovedDevices {
    private MovedDevices() {}

    /** Registers the listener. Called once, from the mod constructor. */
    public static void register(IEventBus gameBus) {
        gameBus.addListener(MovedDevices::moved);
    }

    private static void moved(BlocksMovedEvent e) {
        ServerLevel from = e.from();
        Destination d = e.destination();
        ServerLevel to = d.level();
        boolean same = from == to;
        UnaryOperator<@Nullable BlockPos> rebase = p -> e.moved(p) ? e.map(p) : same ? p : null;
        BoundingBox box = d.map(e.box());
        // Every block that keeps multitool links brings them forward through SS13 Framework's
        // Linkable, as any mod's would (CONT-156, Multitool).
        Linkable.rebaseAll(to, box, rebase);
        CentralClaims fromClaims = CentralClaims.of(from);
        Set<BlockPos> claimed = new LinkedHashSet<>();
        for (BlockEntity be : blockEntities(to, box)) {
            // Also one that stood here already: as with links, it follows a controller that moved.
            if (be instanceof FirelockLogic.Holder f) {
                f.firelock().rebase(rebase);
            }
            BlockPos was = unmap(d, be.getBlockPos());
            if (!e.moved(was)) {
                continue; // it stood here already, inside the box around the blocks that came (API-070)
            }
            if (be instanceof AreaAirControllerBlockEntity) {
                ZonePins.unpin(from, AreaAirControllerBlockEntity.owner(was));
                claimed.add(was);
            } else if (be instanceof CentralControllerBlockEntity) {
                CentralChunks.hold(from, was, false);
                claimed.addAll(fromClaims.claimedBy(was));
            } else if (be instanceof AirlockBlockEntity) {
                AirlockBlock.resumeClosing(to, be.getBlockPos());
            }
        }
        // All out before any goes back: after a short move within a level, one controller stands where
        // another did.
        CentralClaims toClaims = CentralClaims.of(to);
        for (CentralClaims.Taken t : fromClaims.take(claimed)) {
            BlockPos controller = rebase.apply(t.controller());
            BlockPos central = rebase.apply(t.central());
            if (controller != null && central != null) {
                toClaims.put(new CentralClaims.Taken(controller, central, t.priority(), t.last()));
            }
        }
    }

    /** The block entities inside a box, as loaded. */
    private static List<BlockEntity> blockEntities(ServerLevel level, BoundingBox box) {
        List<BlockEntity> out = new ArrayList<>();
        for (int cx = box.minX() >> 4; cx <= box.maxX() >> 4; cx++) {
            for (int cz = box.minZ() >> 4; cz <= box.maxZ() >> 4; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    continue;
                }
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (box.isInside(be.getBlockPos())) {
                        out.add(be);
                    }
                }
            }
        }
        return out;
    }

    /** Where a block a move put at {@code pos} was before it. */
    static BlockPos unmap(Destination d, BlockPos pos) {
        Rotation back = switch (d.rotation()) {
            case CLOCKWISE_90 -> Rotation.COUNTERCLOCKWISE_90;
            case COUNTERCLOCKWISE_90 -> Rotation.CLOCKWISE_90;
            default -> d.rotation();
        };
        return d.pivot().offset(pos.subtract(d.target()).rotate(back));
    }
}
