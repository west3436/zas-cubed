package io.github.west3436.zas.api.event;

import io.github.west3436.zas.api.ServerThread;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.api.relocation.Destination;
import java.util.Objects;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.neoforged.bus.api.Event;

/**
 * A mover has moved a box of blocks and told ZAS³ so (API-067, {@link
 * io.github.west3436.zas.api.relocation.Relocations#complete}). For a mod whose blocks or saved data
 * refer to other blocks by position: a link from a block that {@link #moved} to another that did now
 * reads {@link #map}ped, as the blocks have kept their places relative to each other. A link to or
 * from a block that stayed is the mod's call; ZAS³'s own devices keep one within a dimension and
 * drop one that would cross dimensions.
 *
 * <p>Some movers take only some of the blocks in the box, as ZAS³'s Sable support does for a ship
 * built around part of its dock: ask {@link #moved}, not {@link #box}, whether a block went
 * (API-070).
 *
 * <p>Fired on {@code NeoForge.EVENT_BUS}, on the server thread, from within {@link
 * io.github.west3436.zas.api.relocation.Relocations#complete}, once the blocks are in place and
 * before the zones follow. Not fired when complete refuses. Not cancellable: the blocks have moved.
 *
 * @since 1.2.0
 */
@ServerThread
public final class BlocksMovedEvent extends Event {
    private final ServerLevel from;
    private final BoundingBox box;
    private final Predicate<BlockPos> blocks;
    private final Destination destination;
    private final SourceId mover;

    /**
     * Creates the event of a move that took every block in the box. Only ZAS³ fires it.
     *
     * <p>Thread: server thread.
     *
     * @param from the level the blocks left
     * @param box the blocks, where they were
     * @param destination where they went
     * @param mover who moved them
     */
    public BlocksMovedEvent(ServerLevel from, BoundingBox box, Destination destination, SourceId mover) {
        this(from, box, pos -> true, destination, mover);
    }

    /**
     * Creates the event of a move that took some of the blocks in the box (API-070). Only ZAS³ fires
     * it.
     *
     * <p>Thread: server thread.
     *
     * @param from the level the blocks left
     * @param box the box around the blocks, where they were
     * @param blocks whether the block that was at a position in the box moved
     * @param destination where they went
     * @param mover who moved them
     * @since 1.4.0
     */
    public BlocksMovedEvent(
            ServerLevel from, BoundingBox box, Predicate<BlockPos> blocks, Destination destination, SourceId mover) {
        this.from = Objects.requireNonNull(from, "from");
        this.box = Objects.requireNonNull(box, "box");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.destination = Objects.requireNonNull(destination, "destination");
        this.mover = Objects.requireNonNull(mover, "mover");
    }

    /**
     * The level the blocks left.
     *
     * <p>Thread: server thread.
     *
     * @return the level
     */
    public ServerLevel from() {
        return from;
    }

    /**
     * The box around the blocks, where they were, both corners inside. Not every block in it need
     * have moved: {@link #moved} says which did.
     *
     * <p>Thread: server thread.
     *
     * @return the box
     */
    public BoundingBox box() {
        return box;
    }

    /**
     * Where the blocks went.
     *
     * <p>Thread: server thread.
     *
     * @return the destination
     */
    public Destination destination() {
        return destination;
    }

    /**
     * Who moved them.
     *
     * <p>Thread: server thread.
     *
     * @return the mover's id
     */
    public SourceId mover() {
        return mover;
    }

    /**
     * Whether a position in {@link #from()} was among the blocks moved. Since 1.4.0 this is false for
     * a block inside {@link #box()} that the mover left behind (API-070).
     *
     * <p>Thread: server thread.
     *
     * @param pos the position before the move
     * @return whether its block moved
     */
    public boolean moved(BlockPos pos) {
        return box.isInside(pos) && blocks.test(pos);
    }

    /**
     * Where a block went.
     *
     * <p>Thread: server thread.
     *
     * @param pos its position before the move
     * @return its position after, in {@link Destination#level()}
     */
    public BlockPos map(BlockPos pos) {
        return destination.map(pos);
    }
}
