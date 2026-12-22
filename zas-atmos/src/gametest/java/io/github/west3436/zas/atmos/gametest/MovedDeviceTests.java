package io.github.west3436.zas.atmos.gametest;

import static io.github.west3436.zas.atmos.gametest.Area.T;

import io.github.west3436.ss13.device.DeviceTicker;
import io.github.west3436.zas.api.atmosphere.ZoneInfo;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.api.relocation.Destination;
import io.github.west3436.zas.api.relocation.RelocationOutcome;
import io.github.west3436.zas.api.relocation.RelocationResult;
import io.github.west3436.zas.api.relocation.RelocationTicket;
import io.github.west3436.zas.api.relocation.Relocations;
import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.github.west3436.zas.atmos.device.AtmosDevice;
import io.github.west3436.zas.atmos.inline.InlineDeviceEntity;
import io.github.west3436.zas.atmos.inline.PortedBlock;
import io.github.west3436.zas.atmos.pipe.PipeBlock;
import io.github.west3436.zas.atmos.pipe.PipeBlockEntity;
import io.github.west3436.zas.atmos.pipe.PipeCapBlock;
import io.github.west3436.zas.atmos.pipe.PipeNetwork;
import io.github.west3436.zas.atmos.pipe.PipeNodeEntity;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Devices moved with their blocks by another mod through the relocation API (CONT-156): they keep
 * their gas, which the mover carries in the data it copies, instead of handing it back to the world
 * as they are taken away. A move spread over several ticks keeps it too, since a device doesn't step
 * while its block is moving (CONT-157).
 */
@GameTestHolder(ZasAtmosMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class MovedDeviceTests {
    private static final SourceId MOVER = SourceId.of("zas_gametest", "mover");
    private static final ResourceLocation CO2 = ResourceLocation.fromNamespaceAndPath("zas", "carbon_dioxide");
    private static final double MOLES = 1_000;

    /** How a mover sets blocks: no neighbour updates, no shape checks, no drops. */
    private static final int QUIET =
            Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_MOVE_BY_PISTON;

    private MovedDeviceTests() {}

    private static BlockState cap(Direction facing) {
        return AtmosBlocks.PIPE_CAP.get().defaultBlockState().setValue(PipeCapBlock.FACING, facing);
    }

    /**
     * Moves a box as a mover mod does: copies each block entity's data, begins, takes the blocks away,
     * sets them at the destination with their data, and completes.
     */
    private static RelocationResult move(Area a, BoundingBox box, Destination d) {
        ServerLevel level = a.level;
        Map<BlockPos, BlockState> states = new LinkedHashMap<>();
        Map<BlockPos, CompoundTag> data = new LinkedHashMap<>();
        for (BlockPos p : BlockPos.betweenClosed(
                new BlockPos(box.minX(), box.minY(), box.minZ()), new BlockPos(box.maxX(), box.maxY(), box.maxZ()))) {
            BlockPos at = p.immutable();
            states.put(at, level.getBlockState(at));
            BlockEntity be = level.getBlockEntity(at);
            if (be != null) {
                data.put(at, be.saveWithoutMetadata(level.registryAccess()));
            }
        }
        RelocationTicket ticket = Relocations.begin(level, box, MOVER);
        for (BlockPos p : states.keySet()) {
            level.setBlockAndUpdate(p, Area.AIR);
        }
        states.forEach((p, state) -> d.level().setBlockAndUpdate(d.map(p), state.rotate(d.rotation())));
        data.forEach((p, tag) -> {
            BlockEntity be = d.level().getBlockEntity(d.map(p));
            if (be != null) {
                be.loadWithComponents(tag, level.registryAccess());
                be.setChanged();
                if (be instanceof AtmosDevice device && !DeviceTicker.isScheduled(device)) {
                    device.onLoad(); // the game would at the start of the next tick
                }
            }
        });
        return a.settle(Relocations.complete(ticket, d));
    }

    /**
     * A sealed room with a capped row of pipes holding 1,000 mol of carbon dioxide, moved 32 blocks:
     * the row holds the same 1,000 mol after the move, and none of it reached the room's air, where it
     * would have gone had the pipes released it as they were taken away (CONT-156).
     */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void cont_156_moved_pipes_keep_their_gas(GameTestHelper h) {
        Area a = new Area(h, 5500);
        a.clear(-1, -1, 42, 5);
        a.box(0, 0, 8, 4); // interior x 1 to 7, z 1 to 3
        a.place(1, 2, 2, cap(Direction.EAST));
        for (int x = 2; x <= 6; x++) {
            a.place(x, 2, 2, GasDeviceTests.pipe());
        }
        a.place(7, 2, 2, cap(Direction.WEST));
        PipeNodeEntity west = a.entity(2, 2, 2);
        west.network().gas().add(new GasParcel(Map.of(CO2, MOLES), T));
        a.fill(4, 1, 1, Map.of(Area.O2, 1.0));
        ZoneInfo room = a.zone(4, 1, 1);
        a.close(room.mixture().moles().getOrDefault(CO2, 0.0), 0, "carbon dioxide in the room before");

        RelocationResult moved = move(
                a,
                BoundingBox.fromCorners(a.abs(0, 0, 0), a.abs(8, 4, 4)),
                Destination.offset(a.level, new Vec3i(32, 0, 0)));
        h.assertValueEqual(moved.outcome(), RelocationOutcome.MOVED, "the move");
        a.tick();

        PipeNodeEntity moved2 = a.entity(34, 2, 2);
        a.close(moved2.network().gas().moles(CO2), MOLES, "carbon dioxide in the moved row");
        ZoneInfo after = a.zone(36, 1, 1);
        h.assertValueEqual(after.id(), room.id(), "the room's zone");
        a.close(after.mixture().moles().getOrDefault(CO2, 0.0), 0, "carbon dioxide in the room after");
        a.close(after.mixture().totalMoles(), room.mixture().totalMoles(), "the room's moles");
        h.assertFalse(Relocations.isMoving(a.level, a.abs(34, 2, 2)), "the moved row is still moving after it arrived");
        h.succeed();
    }

    /**
     * Moves one block as a mover that slices its box does: copies it, takes it away, and sets it down
     * at the destination with its data, telling no neighbour.
     */
    private static void moveOne(ServerLevel level, BlockPos p, Destination d) {
        BlockState state = level.getBlockState(p);
        BlockEntity was = level.getBlockEntity(p);
        CompoundTag tag = was == null ? null : was.saveWithoutMetadata(level.registryAccess());
        level.removeBlockEntity(p);
        level.setBlock(p, Area.AIR, QUIET);
        BlockPos to = d.map(p);
        d.level().setBlock(to, state.rotate(d.rotation()), QUIET);
        BlockEntity be = d.level().getBlockEntity(to);
        if (be != null && tag != null) {
            be.loadWithComponents(tag, level.registryAccess());
            be.setChanged();
            if (be instanceof AtmosDevice device && !DeviceTicker.isScheduled(device)) {
                device.onLoad(); // the game would at the start of the next tick
            }
        }
    }

    /**
     * A capped run of four pipes in the open air, holding 500 mol of carbon dioxide, moved 10 blocks
     * one block at a time, with every device stepping three times between blocks, under a ticket that
     * named its destination (CONT-157, API-069). Halfway, pipes at both ends of the move have air
     * where a neighbour was or is still to come; a pipe that stepped there would drop that arm and
     * vent the run through the open end it made. None does: every pipe keeps both arms, and the run
     * keeps its 500 mol, before the move completes and after.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void cont_157_a_run_moved_a_block_at_a_time_keeps_its_gas(GameTestHelper h) {
        Area a = new Area(h, 5501);
        a.clear(-1, -1, 20, 5);
        a.place(1, 2, 2, cap(Direction.EAST));
        for (int x = 2; x <= 5; x++) {
            a.place(x, 2, 2, GasDeviceTests.pipe());
        }
        a.place(6, 2, 2, cap(Direction.WEST));
        PipeNodeEntity first = a.entity(2, 2, 2);
        first.network().gas().add(new GasParcel(Map.of(CO2, 500.0), T));
        for (int i = 0; i < 3; i++) {
            a.step();
        }
        a.close(first.network().gas().moles(CO2), 500, "carbon dioxide in the run before");

        BoundingBox box = BoundingBox.fromCorners(a.abs(1, 2, 2), a.abs(6, 2, 2));
        Destination d = Destination.offset(a.level, new Vec3i(10, 0, 0));
        RelocationTicket ticket = Relocations.begin(a.level, box, d, MOVER);
        h.assertValueEqual(a.settle(ticket.begun()).outcome(), RelocationOutcome.BEGUN, "the begin");
        for (int x = 1; x <= 6; x++) {
            moveOne(a.level, a.abs(x, 2, 2), d);
            for (int i = 0; i < 3; i++) {
                a.step();
            }
            for (int at = x + 1; at <= 5; at++) {
                arms(h, a, at, "at the source after " + x);
            }
            for (int at = 12; at <= Math.min(x, 5) + 10; at++) {
                arms(h, a, at, "at the destination after " + x);
            }
        }
        double moles = 0;
        for (int x = 11; x <= 16; x++) {
            moles += a.<PipeNodeEntity>entity(x, 2, 2).share().moles(CO2);
        }
        a.close(moles, 500, "carbon dioxide in the run before the complete");

        RelocationResult moved = a.settle(Relocations.complete(ticket, d));
        h.assertValueEqual(moved.outcome(), RelocationOutcome.MOVED, "the move");
        for (int i = 0; i < 5; i++) {
            a.step();
        }
        for (int x = 12; x <= 15; x++) {
            arms(h, a, x, "after the move");
        }
        PipeNodeEntity after = a.entity(12, 2, 2);
        a.close(after.network().gas().moles(CO2), 500, "carbon dioxide in the moved run");
        h.assertValueEqual(after.network().members().size(), 6, "the moved run's nodes");
        h.succeed();
    }

    /**
     * A ship cut out of a base with a device, or the pipe beside it, on the other side of the cut
     * (CONT-156): every block with pipe ports of its own, pumps, filters, mixers, the electrolyzer and
     * the circulator, with a capped pipe on each port and gas in each network, loses the device alone to
     * a mover, or the pipe alone. What moved and what stayed hold what the networks held between them.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void cont_156_a_network_cut_by_a_move_keeps_its_total(GameTestHelper h) {
        Area a = new Area(h, 5502);
        int devices = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            if (block instanceof PortedBlock ported) {
                devices++;
                for (boolean quiet : new boolean[] {true, false}) {
                    cut(a, block, ported, true, quiet);
                    cut(a, block, ported, false, quiet);
                }
            }
        }
        h.assertTrue(devices >= 6, "only " + devices + " blocks have ports");
        h.succeed();
    }

    /** Moves a device out of its networks, or the pipe on its first port, and counts the gas after. */
    private static void cut(Area a, Block block, PortedBlock ported, boolean device, boolean quiet) {
        GameTestHelper h = a.h;
        a.clear(-4, -4, 4, 4);
        a.clear(-4, 11, 4, 19);
        BlockPos centre = a.abs(0, 2, 0);
        a.place(0, 2, 0, block.defaultBlockState());
        List<Direction> faces = ported.portFaces(a.level.getBlockState(centre));
        List<BlockPos> parts = new ArrayList<>();
        parts.add(centre);
        for (Direction d : faces) {
            a.place(d.getStepX(), 2, d.getStepZ(), GasDeviceTests.pipe());
            a.place(2 * d.getStepX(), 2, 2 * d.getStepZ(), cap(d.getOpposite()));
            parts.add(centre.relative(d));
            parts.add(centre.relative(d, 2));
        }
        InlineDeviceEntity entity = a.entity(0, 2, 0);
        double total = 0;
        for (int i = 0; i < faces.size(); i++) {
            PipeNetwork net = entity.port(i).network();
            h.assertValueEqual(net.members().size(), 3, block + "'s port, pipe and cap");
            net.gas().add(new GasParcel(Map.of(CO2, 100.0 * (i + 1)), T));
            total += 100.0 * (i + 1);
        }

        BlockPos moves = device ? centre : parts.get(1);
        Destination d = Destination.offset(a.level, new Vec3i(0, 0, 15));
        BoundingBox box = BoundingBox.fromCorners(moves, moves);
        RelocationResult moved;
        if (quiet) {
            RelocationTicket ticket = Relocations.begin(a.level, box, MOVER);
            moveOne(a.level, moves, d);
            moved = a.settle(Relocations.complete(ticket, d));
        } else {
            moved = move(a, box, d);
        }
        String what = block + (device ? " moved" : "'s pipe moved") + (quiet ? ", neighbours not told" : "");
        h.assertValueEqual(moved.outcome(), RelocationOutcome.MOVED, what);

        Set<PipeNetwork> networks = Collections.newSetFromMap(new IdentityHashMap<>());
        for (BlockPos part : parts) {
            BlockEntity be = a.level.getBlockEntity(part.equals(moves) ? d.map(part) : part);
            if (be instanceof InlineDeviceEntity e) {
                for (int i = 0; i < faces.size(); i++) {
                    networks.add(e.port(i).network());
                }
            } else if (be instanceof PipeNodeEntity node) {
                networks.add(node.network());
            } else {
                h.fail(what + ": no part for " + part);
            }
        }
        double after = 0;
        for (PipeNetwork net : networks) {
            after += net.gas().moles(CO2);
        }
        a.close(after, total, what + ": carbon dioxide on both sides");
    }

    /** Checks the pipe at (x, 2, 2) still joins along x on both sides, and has no open end. */
    private static void arms(GameTestHelper h, Area a, int x, String when) {
        BlockState state = a.get(x, 2, 2);
        h.assertTrue(
                state.getValue(PipeBlock.CONNECTIONS.get(Direction.WEST))
                        && state.getValue(PipeBlock.CONNECTIONS.get(Direction.EAST)),
                "the pipe at x " + x + " lost an arm " + when + ": " + state);
        h.assertFalse(a.<PipeBlockEntity>entity(x, 2, 2).isOpen(), "the pipe at x " + x + " is open " + when);
    }
}
