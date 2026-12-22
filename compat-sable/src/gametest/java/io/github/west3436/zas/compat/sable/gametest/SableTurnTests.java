package io.github.west3436.zas.compat.sable.gametest;

import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import io.github.west3436.ss13.api.label.Labelled;
import io.github.west3436.ss13.device.DeviceTicker;
import io.github.west3436.zas.atmos.controller.AreaAirControllerBlockEntity;
import io.github.west3436.zas.atmos.controller.CentralClaims;
import io.github.west3436.zas.atmos.controller.CentralControllerBlock;
import io.github.west3436.zas.atmos.device.AtmosDevice;
import io.github.west3436.zas.atmos.filter.FilterBlockEntity;
import io.github.west3436.zas.atmos.inline.InlineDeviceBlock;
import io.github.west3436.zas.atmos.inline.InlineDeviceEntity;
import io.github.west3436.zas.atmos.inline.SidePortBlock;
import io.github.west3436.zas.atmos.inline.SidePortEntity;
import io.github.west3436.zas.atmos.pipe.PipeBlock;
import io.github.west3436.zas.atmos.pipe.PipeConnector;
import io.github.west3436.zas.atmos.pipe.PipeNetwork;
import io.github.west3436.zas.atmos.pipe.PipeNodeEntity;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import io.github.west3436.zas.atmos.valve.ValveBlock;
import io.github.west3436.zas.atmos.vent.VentBlockEntity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * A ship's parts come back turned with it (CONT-156, COMPAT-100). A small station of pipes and
 * devices is assembled into a real sub-level, as {@code /sable assemble area} does, and taken apart
 * a quarter, half and three quarters round, as Create Aeronautics takes a ship apart the way it was
 * turned: every part faces where the ship turned it, its pipes still join it, and its networks are
 * whole. Before, a vent came back facing the way it faced on board, away from its pipe.
 */
@GameTestHolder(SableTurnTests.NAMESPACE)
@PrefixGameTestTemplate(false)
public final class SableTurnTests {
    /** The content mod's blocks are built here, so the run with the content off leaves these out (CONT-155). */
    public static final String NAMESPACE = "zas_sable_content";

    private SableTurnTests() {}

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void cont_156_a_ship_taken_apart_a_quarter_round_keeps_its_pipes(GameTestHelper h) {
        takenApart(h, 12, Rotation.CLOCKWISE_90);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void cont_156_a_ship_taken_apart_half_round_keeps_its_pipes(GameTestHelper h) {
        takenApart(h, 13, Rotation.CLOCKWISE_180);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void cont_156_a_ship_taken_apart_three_quarters_round_keeps_its_pipes(GameTestHelper h) {
        takenApart(h, 14, Rotation.COUNTERCLOCKWISE_90);
    }

    /**
     * A ship whose box reaches round part of the dock, assembled from its blocks alone: its area air
     * controller follows its own vent on board, and keeps its link to the dock's vent and its place
     * under the dock's central controller, which stay where they are (API-070). So do they when the
     * ship is taken apart where it stood.
     */
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void api_070_a_ship_keeps_its_links_to_the_dock(GameTestHelper h) {
        Deck d = new Deck(h, h.getLevel(), 31);
        d.clear();
        // The ship: a floor along the box's north side, an arm along its west side and a mast at its end.
        List<BlockPos> ship = new ArrayList<>();
        for (int i = 0; i <= 4; i++) {
            ship.add(d.abs(i, 0, 0));
            ship.add(d.abs(0, 0, i));
        }
        for (int y = 1; y <= 4; y++) {
            ship.add(d.abs(0, y, 4));
        }
        ship.add(d.abs(1, 1, 0));
        ship.forEach(p -> d.level.setBlockAndUpdate(p, Deck.STONE));
        BlockPos controller = d.abs(1, 1, 1);
        d.level.setBlockAndUpdate(controller, facing(AtmosBlocks.AREA_AIR_CONTROLLER.get(), Direction.SOUTH));
        BlockPos vent = d.abs(4, 1, 0);
        d.level.setBlockAndUpdate(vent, facing(AtmosBlocks.VENT.get(), Direction.UP));
        ship.add(controller);
        ship.add(vent);
        // The dock's, inside the box round the ship and not part of it.
        BlockPos dockVent = d.abs(4, 1, 3);
        d.level.setBlockAndUpdate(dockVent, facing(AtmosBlocks.VENT.get(), Direction.UP));
        BlockPos central = d.abs(2, 1, 3);
        List<BlockPos> console = CentralControllerBlock.parts(central, Direction.SOUTH);
        for (int i = 0; i < console.size(); i++) {
            d.level.setBlockAndUpdate(
                    console.get(i),
                    CentralControllerBlock.part(
                            facing(AtmosBlocks.CENTRAL_ATMOS_CONTROLLER.get(), Direction.SOUTH), i));
        }
        List.of(controller, vent, dockVent, central).forEach(p -> loaded(d.level, p));
        AreaAirControllerBlockEntity c = (AreaAirControllerBlockEntity) d.level.getBlockEntity(controller);
        c.toggleLink(vent);
        c.toggleLink(dockVent);
        CentralClaims claims = CentralClaims.of(d.level);
        h.assertTrue(claims.claim(controller, central), "the dock's central controller doesn't take the ship's");

        ServerSubLevel sub = SubLevelAssemblyHelper.assembleBlocks(
                d.level, d.abs(0, 0, 0), ship, new BoundingBox3i(d.abs(0, 0, 0), d.abs(4, 4, 4)));
        BlockPos aboard = Deck.onBoard(sub, 1, 1, 1);
        BlockPos ventAboard = Deck.onBoard(sub, 4, 1, 0);
        h.assertTrue(d.level.getBlockEntity(dockVent) instanceof VentBlockEntity, "the dock's vent went with the ship");
        h.assertValueEqual(links(d, aboard), Set.of(ventAboard, dockVent), "the links on board");
        h.assertValueEqual(
                claims.centralOf(aboard), Optional.of(central), "the central controller of the one on board");

        // Taken apart where it stood.
        SubLevelAssemblyHelper.AssemblyTransform back = new SubLevelAssemblyHelper.AssemblyTransform(
                Deck.onBoard(sub, 0, 0, 0), d.abs(0, 0, 0), 0, Rotation.NONE, d.level);
        SubLevelAssemblyHelper.moveBlocks(
                d.level,
                back,
                ship.stream()
                        .map(p -> p.subtract(d.origin))
                        .map(p -> Deck.onBoard(sub, p.getX(), p.getY(), p.getZ()))
                        .toList());
        d.container().processSubLevelRemovals();
        h.assertValueEqual(links(d, controller), Set.of(vent, dockVent), "the links back at the dock");
        h.assertValueEqual(
                claims.centralOf(controller), Optional.of(central), "the central controller back at the dock");
        claims.releaseAll(central);
        h.succeed();
    }

    /** What the area air controller at a position links, after a step, at which it forgets what isn't there. */
    private static Set<BlockPos> links(Deck d, BlockPos controller) {
        loaded(d.level, controller);
        AreaAirControllerBlockEntity c = (AreaAirControllerBlockEntity) d.level.getBlockEntity(controller);
        d.tick();
        c.step();
        return c.links();
    }

    private static void takenApart(GameTestHelper h, int index, Rotation rotation) {
        Deck d = new Deck(h, h.getLevel(), index);
        d.clear();
        station().forEach((p, state) -> {
            BlockPos at = d.abs(p.getX(), p.getY(), p.getZ());
            d.level.setBlockAndUpdate(at, Block.updateFromNeighbourShapes(state, d.level, at));
            loaded(d.level, at);
        });
        ((Labelled) d.level.getBlockEntity(d.abs(4, 1, 2))).setLabel("Cabin");
        Station before = Station.read(h, d.level, p -> d.abs(p.getX(), p.getY(), p.getZ()), "before");

        ServerSubLevel sub = d.assemble();
        UnaryOperator<BlockPos> onBoard = p -> Deck.onBoard(sub, p.getX(), p.getY(), p.getZ());
        station().keySet().forEach(p -> loaded(d.level, onBoard.apply(p)));
        d.ticks(3);
        Station.read(h, d.level, onBoard, "on board").sameAs(h, before, Rotation.NONE, "on board");

        // Taken apart as Simulated's assembler does: the transform's angle is its rotation's, the
        // other way round, and the blocks land where the box stood.
        BlockPos plotAnchor = Deck.onBoard(sub, 0, 0, 0);
        int angle = rotation == Rotation.NONE ? 0 : 4 - rotation.ordinal();
        SubLevelAssemblyHelper.AssemblyTransform trial =
                new SubLevelAssemblyHelper.AssemblyTransform(plotAnchor, d.abs(0, 0, 0), angle, rotation, d.level);
        BlockPos min = null;
        for (BlockPos p : BlockPos.betweenClosed(plotAnchor, Deck.onBoard(sub, 4, 4, 4))) {
            BlockPos q = trial.apply(p.immutable());
            min = min == null
                    ? q
                    : new BlockPos(
                            Math.min(min.getX(), q.getX()),
                            Math.min(min.getY(), q.getY()),
                            Math.min(min.getZ(), q.getZ()));
        }
        SubLevelAssemblyHelper.AssemblyTransform back = new SubLevelAssemblyHelper.AssemblyTransform(
                plotAnchor, d.abs(0, 0, 0).subtract(min.subtract(d.abs(0, 0, 0))), angle, rotation, d.level);
        Map<BlockPos, BlockPos> landed = new LinkedHashMap<>();
        for (BlockPos p : station().keySet()) {
            landed.put(p, back.apply(onBoard.apply(p)));
        }
        List<BlockPos> blocks = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(plotAnchor, Deck.onBoard(sub, 4, 4, 4))) {
            if (!d.level.getBlockState(p).isAir()) {
                blocks.add(p.immutable());
            }
        }
        SubLevelAssemblyHelper.moveBlocks(d.level, back, blocks);
        d.container().processSubLevelRemovals();
        landed.values().forEach(p -> loaded(d.level, p));
        d.ticks(3);

        Station after = Station.read(h, d.level, landed::get, rotation + ", back in the world");
        after.sameAs(h, before, rotation, "back in the world " + rotation);
        h.succeed();
    }

    /** A device the game would start at the next tick, started now. */
    private static void loaded(ServerLevel level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof AtmosDevice device && !DeviceTicker.isScheduled(device)) {
            device.onLoad();
        }
    }

    /** The station's cells, from its corner: a stone floor at y 0 and its parts on it. */
    static Map<BlockPos, BlockState> station() {
        Map<BlockPos, BlockState> s = new LinkedHashMap<>();
        for (int x = 0; x <= 4; x++) {
            for (int z = 0; z <= 4; z++) {
                s.put(new BlockPos(x, 0, z), Deck.STONE);
            }
        }
        s.put(new BlockPos(0, 1, 2), facing(AtmosBlocks.SCRUBBER.get(), Direction.WEST));
        s.put(new BlockPos(1, 1, 2), AtmosBlocks.PIPE.get().defaultBlockState());
        s.put(new BlockPos(2, 1, 2), facing(AtmosBlocks.PRESSURE_PUMP.get(), Direction.EAST));
        s.put(new BlockPos(3, 1, 2), AtmosBlocks.PIPE.get().defaultBlockState());
        s.put(new BlockPos(4, 1, 2), facing(AtmosBlocks.VENT.get(), Direction.EAST));
        s.put(
                new BlockPos(3, 1, 1),
                AtmosBlocks.MANUAL_VALVE.get().defaultBlockState().setValue(ValveBlock.AXIS, Direction.Axis.Z));
        s.put(new BlockPos(3, 1, 0), facing(AtmosBlocks.PIPE_CAP.get(), Direction.SOUTH));
        s.put(new BlockPos(1, 2, 2), facing(AtmosBlocks.FILTER.get(), Direction.UP));
        s.put(new BlockPos(1, 3, 2), facing(AtmosBlocks.PIPE_CAP.get(), Direction.DOWN));
        s.put(new BlockPos(2, 2, 2), facing(AtmosBlocks.PIPE_CAP.get(), Direction.WEST));
        s.put(new BlockPos(1, 1, 3), facing(AtmosBlocks.PASSIVE_VENT.get(), Direction.SOUTH));
        s.put(
                new BlockPos(4, 1, 3),
                AtmosBlocks.GAUGE
                        .get()
                        .defaultBlockState()
                        .setValue(FaceAttachedHorizontalDirectionalBlock.FACE, AttachFace.WALL)
                        .setValue(FaceAttachedHorizontalDirectionalBlock.FACING, Direction.SOUTH));
        s.put(new BlockPos(0, 1, 4), facing(AtmosBlocks.CANISTER.get(), Direction.EAST));
        s.put(new BlockPos(2, 1, 4), facing(AtmosBlocks.PORTABLE_PUMP.get(), Direction.WEST));
        s.put(new BlockPos(4, 1, 4), facing(AtmosBlocks.RECHARGER.get(), Direction.NORTH));
        return s;
    }

    private static BlockState facing(Block block, Direction way) {
        BlockState state = block.defaultBlockState();
        for (Property<?> p : state.getProperties()) {
            if (p instanceof DirectionProperty facing && facing.getName().equals("facing")) {
                return state.setValue(facing, way);
            }
        }
        throw new IllegalArgumentException(block + " has no facing");
    }

    /** What a station's parts face and join, read from the level. */
    record Station(Map<BlockPos, BlockState> states, List<String> joins, Map<String, Boolean> together, String label) {
        /** Reads the station, each of its cells where {@code at} puts it. */
        static Station read(GameTestHelper h, ServerLevel level, UnaryOperator<BlockPos> at, String when) {
            Map<BlockPos, BlockState> want = station();
            Map<BlockPos, BlockState> states = new LinkedHashMap<>();
            for (BlockPos p : want.keySet()) {
                states.put(p, level.getBlockState(at.apply(p)));
                h.assertTrue(
                        states.get(p).getBlock() == want.get(p).getBlock(),
                        when + ": " + p.toShortString() + " is " + states.get(p));
            }
            // Which neighbours offer each other a pipe connection, by the station's own cells.
            List<String> joins = new ArrayList<>();
            for (BlockPos p : states.keySet()) {
                for (Direction face : Direction.values()) {
                    if (PipeConnector.connected(
                            states.get(p), face, level.getBlockState(at.apply(p).relative(face)))) {
                        joins.add(p.toShortString() + " to the " + face);
                    }
                }
            }
            Map<String, Boolean> together = new LinkedHashMap<>();
            PipeNetwork left = node(level, at.apply(new BlockPos(1, 1, 2)));
            PipeNetwork right = node(level, at.apply(new BlockPos(3, 1, 2)));
            InlineDeviceEntity pump = (InlineDeviceEntity) level.getBlockEntity(at.apply(new BlockPos(2, 1, 2)));
            FilterBlockEntity filter = (FilterBlockEntity) level.getBlockEntity(at.apply(new BlockPos(1, 2, 2)));
            together.put("the vent and its pipe", node(level, at.apply(new BlockPos(4, 1, 2))) == right);
            together.put("the scrubber and its pipe", node(level, at.apply(new BlockPos(0, 1, 2))) == left);
            together.put("the passive vent and its pipe", node(level, at.apply(new BlockPos(1, 1, 3))) == left);
            together.put("the pump's inlet and its pipe", pump.port(0).network() == left);
            together.put("the pump's outlet and its pipe", pump.port(1).network() == right);
            together.put("the filter's inlet and its pipe", filter.port(0).network() == left);
            together.put(
                    "the filter's outlet and its cap",
                    filter.port(1).network() == node(level, at.apply(new BlockPos(1, 3, 2))));
            together.put(
                    "the filter's side port and its cap",
                    filter.port(SidePortEntity.SIDE).network() == node(level, at.apply(new BlockPos(2, 2, 2))));
            String label = ((Labelled) level.getBlockEntity(at.apply(new BlockPos(4, 1, 2)))).label();
            return new Station(states, joins, together, label);
        }

        private static PipeNetwork node(ServerLevel level, BlockPos pos) {
            return ((PipeNodeEntity) level.getBlockEntity(pos)).network();
        }

        /** Checks this station faces and joins as {@code before} did, turned {@code r} round. */
        void sameAs(GameTestHelper h, Station before, Rotation r, String when) {
            before.together.forEach((what, was) -> h.assertTrue(was, "before, " + what + " aren't joined"));
            h.assertTrue(before.joins.size() >= 16, "before, only " + before.joins + " join");
            together.forEach((what, is) -> h.assertTrue(is, when + ": " + what + " aren't joined"));
            List<String> want = new ArrayList<>();
            for (String j : before.joins) {
                String[] parts = j.split(" to the ");
                want.add(parts[0] + " to the " + r.rotate(Direction.byName(parts[1])));
            }
            h.assertValueEqual(
                    joins.stream().sorted().toList(), want.stream().sorted().toList(), when + ": the pipe connections");
            before.states.forEach((p, was) -> {
                BlockState is = states.get(p);
                for (Property<?> prop : was.getProperties()) {
                    if (prop instanceof DirectionProperty facing) {
                        h.assertValueEqual(
                                is.getValue(facing),
                                r.rotate(was.getValue(facing)),
                                when + ": " + is.getBlock().getName().getString() + "'s " + prop.getName());
                    }
                }
                if (is.getBlock() instanceof SidePortBlock) {
                    h.assertValueEqual(
                            SidePortBlock.sideFace(is),
                            r.rotate(SidePortBlock.sideFace(was)),
                            when + ": the filter's side port");
                    h.assertValueEqual(
                            is.getValue(SidePortBlock.MIRRORED),
                            was.getValue(SidePortBlock.MIRRORED),
                            when + ": the filter's hand");
                    h.assertValueEqual(is.getValue(InlineDeviceBlock.FACING), Direction.UP, when + ": the filter");
                }
                if (is.getBlock() instanceof PipeBlock) {
                    for (Direction arm : Direction.values()) {
                        h.assertValueEqual(
                                is.getValue(PipeBlock.CONNECTIONS.get(r.rotate(arm))),
                                was.getValue(PipeBlock.CONNECTIONS.get(arm)),
                                when + ": the arm of the pipe at " + p.toShortString() + " that went " + arm);
                    }
                }
            });
            h.assertValueEqual(label, before.label, when + ": the vent's label");
        }
    }
}
