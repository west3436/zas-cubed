package io.github.west3436.zas.atmos.gametest;

import static io.github.west3436.zas.atmos.gametest.Area.T;

import io.github.west3436.ss13.device.DeviceTicker;
import io.github.west3436.ss13.device.LoadedBlocks;
import io.github.west3436.zas.api.atmosphere.ZoneInfo;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.api.relocation.Destination;
import io.github.west3436.zas.api.relocation.RelocationOutcome;
import io.github.west3436.zas.api.relocation.RelocationResult;
import io.github.west3436.zas.api.relocation.RelocationTicket;
import io.github.west3436.zas.api.relocation.Relocations;
import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.github.west3436.zas.atmos.airlock.AirlockBlock;
import io.github.west3436.zas.atmos.airlock.AirlockBlockEntity;
import io.github.west3436.zas.atmos.controller.AreaAirControllerBlock;
import io.github.west3436.zas.atmos.controller.AreaAirControllerBlockEntity;
import io.github.west3436.zas.atmos.controller.CentralClaims;
import io.github.west3436.zas.atmos.controller.CentralControllerBlock;
import io.github.west3436.zas.atmos.controller.ControllerPreset;
import io.github.west3436.zas.atmos.controller.ZonePriority;
import io.github.west3436.zas.atmos.device.AtmosDevice;
import io.github.west3436.zas.atmos.firelock.FirelockBlock;
import io.github.west3436.zas.atmos.firelock.FirelockBlockEntity;
import io.github.west3436.zas.atmos.firelock.FirelockLogic;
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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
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
        return move(a, box, d, Block.UPDATE_ALL);
    }

    private static RelocationResult move(Area a, BoundingBox box, Destination d, int flags) {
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
            level.setBlock(p, Area.AIR, flags);
        }
        states.forEach((p, state) -> d.level().setBlock(d.map(p), state.rotate(d.rotation()), flags));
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

    /**
     * A block two high, as an airlock or a firelock is, at (x, 1, 2) on a stone block, its device loaded
     * now, as {@link Area#place} does for a block of one.
     */
    private static void placeDoor(Area a, int x, BlockState lower) {
        a.set(x, 0, 2, Area.STONE);
        a.set(x, 1, 2, lower);
        a.set(x, 2, 2, lower.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
        AtmosDevice device = a.entity(x, 1, 2);
        if (!DeviceTicker.isScheduled(device)) {
            device.onLoad();
        }
    }

    /**
     * An open airlock moved with its blocks closes itself at the time it would have, though the block
     * tick it waited for stayed behind (CONT-135, CONT-156). One held open by a redstone block that
     * moved with it stays open.
     */
    @GameTest(template = "empty", timeoutTicks = Area.CHUNK_WAIT_TICKS)
    public static void cont_156_an_open_airlock_closes_itself_after_a_move(GameTestHelper h) {
        Area a = new Area(h, 5510);
        a.forceLoad(true);
        a.clear(0, 0, 16, 4);
        long[] closeAt = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(
                        LoadedBlocks.ticking(a.level, a.abs(1, 1, 2)) && LoadedBlocks.ticking(a.level, a.abs(9, 1, 2)),
                        "the area doesn't tick yet"))
                .thenExecute(() -> {
                    placeDoor(a, 1, AtmosBlocks.AIRLOCK.get().defaultBlockState());
                    placeDoor(a, 4, AtmosBlocks.AIRLOCK.get().defaultBlockState());
                    a.set(5, 1, 2, Blocks.REDSTONE_BLOCK.defaultBlockState());
                    h.assertTrue(
                            a.get(4, 1, 2).getValue(AirlockBlock.OPEN), "the redstone block didn't open its airlock");
                    AirlockBlock.setOpen(a.level, a.abs(1, 1, 2), true, null);
                    RelocationResult moved = move(
                            a,
                            BoundingBox.fromCorners(a.abs(0, 0, 2), a.abs(6, 2, 2)),
                            Destination.offset(a.level, new Vec3i(8, 0, 0)),
                            QUIET);
                    h.assertValueEqual(moved.outcome(), RelocationOutcome.MOVED, "the move");
                    h.assertTrue(a.get(9, 1, 2).getValue(AirlockBlock.OPEN), "the move closed the airlock");
                    closeAt[0] = a.<AirlockBlockEntity>entity(9, 1, 2).closeAt();
                    h.assertTrue(closeAt[0] >= 0, "the moved airlock isn't waiting to close");
                })
                .thenWaitUntil(() ->
                        h.assertFalse(a.get(9, 1, 2).getValue(AirlockBlock.OPEN), "the moved airlock is still open"))
                .thenExecute(() -> {
                    h.assertTrue(a.level.getGameTime() >= closeAt[0], "the moved airlock closed early");
                    h.assertTrue(
                            a.get(12, 1, 2).getValue(AirlockBlock.OPEN), "the airlock held open by redstone closed");
                    a.clear(0, 0, 16, 4);
                    a.forceLoad(false);
                })
                .thenSucceed();
    }

    /**
     * Three area air controllers in a row and their central controller, moved 2 blocks, so that one
     * lands where another stood: each keeps its own claim, zone power priority and place in the order,
     * as does one that stayed behind (CONT-121, CONT-156).
     */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void cont_156_a_short_move_keeps_each_zones_priority(GameTestHelper h) {
        Area a = new Area(h, 5511);
        a.clear(-1, -1, 16, 6);
        BlockState controller = AtmosBlocks.AREA_AIR_CONTROLLER
                .get()
                .defaultBlockState()
                .setValue(AreaAirControllerBlock.FACING, Direction.SOUTH);
        for (int x = 1; x <= 5; x += 2) {
            a.set(x, 1, 0, Area.STONE);
            a.place(x, 1, 1, controller);
        }
        List<BlockPos> console = CentralControllerBlock.parts(a.abs(8, 1, 1), Direction.SOUTH);
        for (int i = 0; i < console.size(); i++) {
            a.level.setBlockAndUpdate(
                    console.get(i),
                    CentralControllerBlock.part(
                            AtmosBlocks.CENTRAL_ATMOS_CONTROLLER
                                    .get()
                                    .defaultBlockState()
                                    .setValue(CentralControllerBlock.FACING, Direction.SOUTH),
                            i));
        }
        BlockPos central = a.abs(8, 1, 1);
        BlockPos apart = a.abs(40, 1, 1);
        CentralClaims claims = CentralClaims.of(a.level);
        for (BlockPos p : List.of(a.abs(1, 1, 1), a.abs(3, 1, 1), a.abs(5, 1, 1), apart)) {
            h.assertTrue(claims.claim(p, central), "claiming " + p);
        }
        claims.setPriority(a.abs(1, 1, 1), ZonePriority.CRITICAL);
        claims.setPriority(a.abs(3, 1, 1), ZonePriority.LOW);
        claims.setPriority(apart, ZonePriority.CRITICAL);

        RelocationResult moved = move(
                a,
                BoundingBox.fromCorners(a.abs(1, 1, 0), a.abs(10, 2, 1)),
                Destination.offset(a.level, new Vec3i(2, 0, 0)),
                QUIET);
        h.assertValueEqual(moved.outcome(), RelocationOutcome.MOVED, "the move");
        BlockPos centralNow = a.abs(10, 1, 1);
        h.assertValueEqual(
                claims.claimedBy(centralNow),
                List.of(a.abs(3, 1, 1), a.abs(5, 1, 1), a.abs(7, 1, 1), apart),
                "the moved central controller's claims");
        h.assertValueEqual(claims.priority(a.abs(3, 1, 1)), ZonePriority.CRITICAL, "the first zone's priority");
        h.assertValueEqual(claims.priority(a.abs(5, 1, 1)), ZonePriority.LOW, "the second zone's priority");
        h.assertValueEqual(claims.priority(a.abs(7, 1, 1)), ZonePriority.NORMAL, "the third zone's priority");
        h.assertValueEqual(claims.priority(apart), ZonePriority.CRITICAL, "the priority of the zone left behind");
        h.assertTrue(claims.claimedBy(central).isEmpty(), "claims left at the central controller's old place");
        h.assertTrue(claims.centralOf(a.abs(1, 1, 1)).isEmpty(), "a claim left at the first controller's old place");

        claims.releaseAll(centralNow);
        a.clear(-1, -1, 16, 6);
        h.succeed();
    }

    /**
     * A firelock closed by a controller that moves with it stays closed: before the controller's first
     * step where it is now, nothing says the alarm is over (CONT-092, CONT-156).
     */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void cont_156_a_moved_firelock_keeps_its_alarm(GameTestHelper h) {
        Area a = new Area(h, 5512);
        a.clear(-1, -1, 16, 6);
        placeDoor(a, 1, AtmosBlocks.FIRELOCK.get().defaultBlockState().setValue(FirelockBlock.OPEN, true));
        a.set(4, 1, 0, TestParts.battery().defaultBlockState());
        a.place(
                4,
                1,
                1,
                AtmosBlocks.AREA_AIR_CONTROLLER
                        .get()
                        .defaultBlockState()
                        .setValue(AreaAirControllerBlock.FACING, Direction.SOUTH));
        AreaAirControllerBlockEntity c = a.entity(4, 1, 1);
        c.setPreset(ControllerPreset.VACUUM); // so 1 atm of open air is danger 2
        c.toggleLink(a.abs(1, 1, 2));
        a.tick();
        c.step();
        h.assertTrue(c.alarming(), "the controller isn't at danger 2");
        h.assertFalse(a.get(1, 1, 2).getValue(FirelockBlock.OPEN), "the alarm didn't close the firelock");

        RelocationResult moved = move(
                a,
                BoundingBox.fromCorners(a.abs(0, 0, 0), a.abs(5, 2, 2)),
                Destination.offset(a.level, new Vec3i(8, 0, 0)),
                QUIET);
        h.assertValueEqual(moved.outcome(), RelocationOutcome.MOVED, "the move");
        FirelockBlockEntity f = a.entity(9, 1, 2);
        f.step();
        h.assertTrue(f.alarm(), "the moved firelock isn't alarmed");
        h.assertFalse(a.get(9, 1, 2).getValue(FirelockBlock.OPEN), "the moved firelock reopened");

        a.set(12, 1, 1, Area.AIR); // the controller is broken: its alarm ends
        f.step();
        h.assertTrue(a.get(9, 1, 2).getValue(FirelockBlock.OPEN), "the firelock stayed shut with its controller gone");
        a.clear(-1, -1, 16, 6);
        h.succeed();
    }

    /**
     * The devices of a kind loaded in a level, as firelocks and central controllers look them up, are
     * those the schedule has, in its order, as devices are placed, moved, unloaded, loaded again and
     * broken (CONT-092, CONT-156).
     */
    @GameTest(template = "empty", timeoutTicks = Area.CHUNK_WAIT_TICKS)
    public static void cont_156_the_devices_of_a_kind_follow_the_schedule(GameTestHelper h) {
        Area a = new Area(h, 5513);
        a.forceLoad(true);
        a.clear(-1, -1, 16, 6);
        // Fourteen chunks past the last one force-loaded, so no ticket keeps it in memory once its own goes.
        BlockPos far = a.abs(15 * 16 + 4, 1, 1);
        int farX = far.getX() >> 4;
        int farZ = far.getZ() >> 4;
        a.level.setChunkForced(farX, farZ, true);
        sameAsSchedule(h, a, "before anything is placed");
        BlockState controller = AtmosBlocks.AREA_AIR_CONTROLLER
                .get()
                .defaultBlockState()
                .setValue(AreaAirControllerBlock.FACING, Direction.SOUTH);
        a.set(4, 1, 0, Area.STONE);
        a.place(4, 1, 1, controller);
        a.set(15 * 16 + 4, 1, 0, Area.STONE);
        a.place(15 * 16 + 4, 1, 1, controller);
        AtmosDevice there = a.entity(15 * 16 + 4, 1, 1);
        placeDoor(a, 1, AtmosBlocks.FIRELOCK.get().defaultBlockState());
        h.assertTrue(listed(a, a.abs(4, 1, 1)) && listed(a, far), "a placed controller isn't listed");
        sameAsSchedule(h, a, "after placing");

        RelocationResult moved = move(
                a,
                BoundingBox.fromCorners(a.abs(0, 0, 0), a.abs(5, 2, 2)),
                Destination.offset(a.level, new Vec3i(8, 0, 0)),
                QUIET);
        h.assertValueEqual(moved.outcome(), RelocationOutcome.MOVED, "the move");
        h.assertTrue(listed(a, a.abs(12, 1, 1)), "the moved controller isn't listed");
        h.assertFalse(listed(a, a.abs(4, 1, 1)), "a controller is listed where the moved one was");
        sameAsSchedule(h, a, "after the move");
        a.set(12, 1, 1, Area.AIR);
        h.assertFalse(listed(a, a.abs(12, 1, 1)), "a broken controller is listed");
        sameAsSchedule(h, a, "after breaking one");

        a.level.setChunkForced(farX, farZ, false);
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(there.isRemoved(), "the far controller hasn't unloaded"))
                .thenExecute(() -> {
                    h.assertFalse(listed(a, far), "an unloaded controller is listed");
                    sameAsSchedule(h, a, "after an unload");
                    a.level.setChunkForced(farX, farZ, true);
                })
                .thenWaitUntil(() -> h.assertTrue(
                        LoadedBlocks.entity(a.level, far) instanceof AreaAirControllerBlockEntity c
                                && DeviceTicker.isScheduled(c),
                        "the far controller isn't back"))
                .thenExecute(() -> {
                    h.assertTrue(listed(a, far), "a controller loaded again isn't listed");
                    sameAsSchedule(h, a, "after a reload");
                    a.level.setBlockAndUpdate(far, Area.AIR);
                    a.level.setBlockAndUpdate(far.north(), Area.AIR);
                    a.level.setChunkForced(farX, farZ, false);
                    a.clear(-1, -1, 16, 6);
                    a.forceLoad(false);
                })
                .thenSucceed();
    }

    private static boolean listed(Area a, BlockPos controller) {
        return AtmosDevice.loaded(a.level, AreaAirControllerBlockEntity.class).stream()
                .anyMatch(c -> c.getBlockPos().equals(controller));
    }

    /** Checks each kind's list against the whole schedule's. */
    private static void sameAsSchedule(GameTestHelper h, Area a, String when) {
        for (Class<?> kind : List.of(AreaAirControllerBlockEntity.class, FirelockLogic.Holder.class)) {
            h.assertTrue(
                    AtmosDevice.loaded(a.level, kind)
                            .equals(AtmosDevice.loaded(a.level).stream()
                                    .filter(kind::isInstance)
                                    .toList()),
                    "the loaded " + kind.getSimpleName() + "s " + when);
        }
    }
}
