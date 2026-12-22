package io.github.west3436.zas.example.gametest;

import io.github.west3436.zas.api.atmosphere.Atmospheres;
import io.github.west3436.zas.api.atmosphere.ZoneInfo;
import io.github.west3436.zas.api.capability.IGasHandler;
import io.github.west3436.zas.api.gas.GasMixture;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.gas.GasProperties;
import io.github.west3436.zas.api.gas.GasTags;
import io.github.west3436.zas.api.gas.StandardAir;
import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.api.reaction.Reactions;
import io.github.west3436.zas.api.relocation.Destination;
import io.github.west3436.zas.api.relocation.RelocationOutcome;
import io.github.west3436.zas.api.relocation.RelocationResult;
import io.github.west3436.zas.example.AtmosphereAlarm;
import io.github.west3436.zas.example.ExampleAddonMod;
import io.github.west3436.zas.example.ExampleContent;
import io.github.west3436.zas.example.ExampleHazards;
import io.github.west3436.zas.example.ShipMover;
import io.github.west3436.zas.example.ShutterBlockEntity;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.items.IItemHandler;

/**
 * API-047: the example addon's extension points with ZAS³ behind them, on the server of built jars.
 * {@code ExampleAddonTests} asks the same code what it answers without ZAS³.
 *
 * <p>Not here, since this server can't show them: the ambient provider's dimension (a GameTest server
 * has only the vanilla dimensions), the gas tank's pipes (they're in the content mod) and the oxygen
 * tank's internals (they need a player).
 *
 * <p>These wait on real atmos ticks and breath checks, in a chunk that starts ticking in real time, while
 * the test server runs thousands of game ticks a second. So their long timeouts bound a failure only: a
 * test that passes takes a second or two. Each room test has a batch to itself and a height of its own,
 * since the server leaves an earlier batch's blocks standing close by, often in the same chunk.
 */
@GameTestHolder(ExampleAddonMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ExampleWithZasTests {
    private static final int WAIT_TICKS = 60_000;
    private static final SourceId SOURCE = SourceId.of(ExampleAddonMod.MOD_ID, "api_047");
    private static final ResourceLocation CO = ResourceLocation.fromNamespaceAndPath("zas", "carbon_monoxide");
    private static final ResourceLocation CO2 = ResourceLocation.fromNamespaceAndPath("zas", "carbon_dioxide");
    private static final double EPS = 1e-6;

    private ExampleWithZasTests() {}

    /**
     * A sealed stone box 5 × 5 × 5, a 3 × 3 × 3 room inside it, in the test's forced chunk and the given
     * height above its structure block, with a block in place of one wall's middle.
     */
    private record Room(GameTestHelper h, ServerLevel level, BlockPos origin) {
        static Room build(GameTestHelper h, Block inWall, int height) {
            ServerLevel level = h.getLevel();
            BlockPos at = h.absolutePos(BlockPos.ZERO);
            BlockPos origin = new ChunkPos(at).getWorldPosition().atY(at.getY() + height);
            for (BlockPos p : BlockPos.betweenClosed(origin, origin.offset(4, 4, 4))) {
                int x = p.getX() - origin.getX();
                int y = p.getY() - origin.getY();
                int z = p.getZ() - origin.getZ();
                boolean wall = x == 0 || x == 4 || y == 0 || y == 4 || z == 0 || z == 4;
                level.setBlockAndUpdate(p, (wall ? Blocks.STONE : Blocks.AIR).defaultBlockState());
            }
            Room room = new Room(h, level, origin);
            level.setBlockAndUpdate(room.door(), inWall.defaultBlockState());
            return room;
        }

        BlockPos door() {
            return origin.offset(4, 2, 2);
        }

        Vec3 middle() {
            return Vec3.atCenterOf(origin.offset(2, 2, 2));
        }

        void addRadon() {
            GasParcel radon = new GasParcel(Map.of(ExampleHazards.RADON, 100.0), StandardAir.TEMPERATURE);
            GasMutations.add(level, middle(), radon, SOURCE);
        }

        ZoneInfo zone() {
            return Atmospheres.zoneAt(level, middle()).orElseThrow(() -> new GameTestAssertException("no zone yet"));
        }

        Pig pig(int x, ItemStack helmet) {
            Pig pig = EntityType.PIG.create(level);
            h.assertTrue(pig != null, "couldn't create a pig");
            pig.moveTo(Vec3.atBottomCenterOf(origin.offset(x, 1, 2)));
            pig.setNoAi(true);
            pig.setItemSlot(EquipmentSlot.HEAD, helmet);
            level.addFreshEntity(pig);
            return pig;
        }

        void open() {
            ((ShutterBlockEntity) level.getBlockEntity(door())).setOpen(true);
        }

        void assertAlarmHeard() {
            h.assertTrue(
                    AtmosphereAlarm.openZones(level).contains(zone().id()), "the alarm hasn't heard the room open");
        }
    }

    /** ZAS³ loads the addon's gas, tags and reaction, and runs the code type the reaction names (API-020). */
    @GameTest(template = "empty")
    public static void api_047_the_addons_data_loads_and_its_reaction_type_runs(GameTestHelper h) {
        h.assertTrue(
                Math.abs(GasProperties.molarHeatCapacity(ExampleHazards.RADON) - 12.47) < EPS,
                "radon's heat capacity isn't its definition's");
        h.assertTrue(GasTags.contains(ExampleHazards.RADIOACTIVE, ExampleHazards.RADON), "radon isn't radioactive");
        h.assertTrue(GasTags.contains(GasTags.TOXIC, ExampleHazards.RADON), "radon isn't in #zas:toxic");

        GasMixture cold = new GasMixture(Map.of(CO, 1.0, StandardAir.OXYGEN, 1.0), 400, 70);
        h.assertValueEqual(Reactions.applyStandalone(cold, 1, false), cold, "the mixture below min_temperature");

        GasMixture warm = new GasMixture(Map.of(CO, 1.0, StandardAir.OXYGEN, 1.0), 600, 70);
        GasMixture after = Reactions.applyStandalone(warm, 1, false);
        h.assertTrue(Math.abs(after.moles(CO) - 0.2) < EPS, "the CO left: " + after);
        h.assertTrue(Math.abs(after.moles(StandardAir.OXYGEN) - 0.6) < EPS, "the O2 left: " + after);
        h.assertTrue(Math.abs(after.moles(CO2) - 0.8) < EPS, "the CO2 made: " + after);
        h.assertTrue(after.temperature() > warm.temperature(), "the reaction released no heat: " + after);
        h.succeed();
    }

    /**
     * Radon in a sealed room reaches two pigs (LIFE-032). The dose handler harms both. The tag's handler
     * sickens only the bare one: the helmet's filter (API-022) keeps radon, which the addon's data puts
     * in {@code #zas:toxic}, out of its wearer's breath. Then the airlock opens by {@code markDirty}
     * (API-023), and the alarm hears the room is open (API-030).
     */
    @GameTest(template = "empty", batch = "api_047_airlock", timeoutTicks = WAIT_TICKS)
    public static void api_047_radon_harms_and_the_airlock_opens_the_room(GameTestHelper h) {
        Room room = Room.build(h, ExampleContent.AIRLOCK.get(), 2);
        room.addRadon();
        ItemStack helmet = new ItemStack(ExampleContent.PRESSURE_HELMET.get());
        Pig bare = room.pig(1, ItemStack.EMPTY);
        Pig helmeted = room.pig(3, helmet);
        float full = bare.getMaxHealth();
        h.startSequence()
                .thenWaitUntil(() -> {
                    h.assertTrue(bare.getHealth() < full, "the dose hasn't harmed the bare pig");
                    h.assertTrue(helmeted.getHealth() < full, "the dose hasn't harmed the helmeted pig");
                    h.assertTrue(bare.hasEffect(MobEffects.WEAKNESS), "the bare pig isn't sick");
                })
                .thenExecute(() -> {
                    h.assertFalse(helmeted.hasEffect(MobEffects.WEAKNESS), "the helmet's filter let radon through");
                    h.assertFalse(room.zone().breached(), "the room is open with the airlock shut");
                    room.open();
                })
                .thenWaitUntil(room::assertAlarmHeard)
                .thenSucceed();
    }

    /** A shutter has no provider: ZAS³ reads its shape, and {@code markDirty} has it read again (GEO-043). */
    @GameTest(template = "empty", batch = "api_047_shutter", timeoutTicks = WAIT_TICKS)
    public static void api_047_the_shutters_shape_opens_the_room(GameTestHelper h) {
        Room room = Room.build(h, ExampleContent.SHUTTER.get(), 8);
        room.addRadon();
        h.startSequence()
                .thenWaitUntil(() -> h.assertFalse(room.zone().breached(), "the room is open with the shutter shut"))
                .thenExecute(room::open)
                .thenWaitUntil(room::assertAlarmHeard)
                .thenSucceed();
    }

    /** A gas tank broken in a sealed room lets its gas out into the room (API-040). */
    @GameTest(template = "empty", batch = "api_047_tank", timeoutTicks = WAIT_TICKS)
    public static void api_047_a_broken_tank_empties_into_the_room(GameTestHelper h) {
        Room room = Room.build(h, Blocks.STONE, 20);
        BlockPos tank = room.origin().offset(1, 1, 1);
        room.level().setBlockAndUpdate(tank, ExampleContent.GAS_TANK.get().defaultBlockState());
        room.addRadon(); // gas in the room has ZAS³ make it a zone
        h.startSequence()
                .thenWaitUntil(() -> h.assertFalse(room.zone().breached(), "the room isn't sealed yet"))
                .thenExecute(() -> {
                    fill(room.level(), tank);
                    h.assertTrue(room.zone().mixture().moles(CO2) < EPS, "the room holds CO2 before the tank breaks");
                    room.level().destroyBlock(tank, false);
                })
                .thenWaitUntil(() -> {
                    double moles = room.zone().mixture().moles(CO2);
                    h.assertTrue(Math.abs(moles - 40) < EPS, "the room's CO2 is " + moles + " mol, not the tank's 40");
                })
                .thenSucceed();
    }

    /** Puts 40 mol of CO2 in a gas tank. */
    private static void fill(ServerLevel level, BlockPos tank) {
        ((IGasHandler) level.getBlockEntity(tank))
                .fill(new GasParcel(Map.of(CO2, 40.0), StandardAir.TEMPERATURE), IGasHandler.Action.EXECUTE);
    }

    /**
     * The worked mover leaves nothing behind (API-065, CONT-156): a sealed room with a content airlock
     * in its wall, a barrel of diamonds, a generator holding coal, and a torch and both controllers on
     * its walls moves 6 blocks east, with a gas tank and a button that was just pressed. Nothing drops at
     * either site, each item is in its block at the destination once, both of the airlock's blocks stand
     * there, the tank still holds its gas and the room none of it, the button comes out again, and the
     * room arrives with them.
     */
    @GameTest(template = "empty", batch = "api_065_mover", timeoutTicks = WAIT_TICKS)
    public static void api_065_the_mover_leaves_nothing_behind(GameTestHelper h) {
        Room room = Room.build(h, Blocks.STONE, 14);
        ServerLevel level = room.level();
        BlockPos o = room.origin();
        BlockState airlock =
                content("airlock").defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST);
        BlockPos lower = o.offset(4, 1, 2);
        level.setBlockAndUpdate(lower, airlock);
        level.setBlockAndUpdate(
                lower.above(), airlock.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
        BlockPos barrel = o.offset(1, 1, 1);
        level.setBlockAndUpdate(barrel, Blocks.BARREL.defaultBlockState());
        ((Container) level.getBlockEntity(barrel)).setItem(0, new ItemStack(Items.DIAMOND, 5));
        BlockPos generator = o.offset(1, 1, 3);
        level.setBlockAndUpdate(generator, content("generator").defaultBlockState());
        BlockPos torch = o.offset(2, 2, 1); // on the north wall
        level.setBlockAndUpdate(
                torch, Blocks.WALL_TORCH.defaultBlockState().setValue(WallTorchBlock.FACING, Direction.SOUTH));
        // The controllers hang on walls, as in a player's room.
        BlockState areaController = content("area_air_controller")
                .defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH);
        BlockPos onNorthWall = o.offset(3, 2, 1);
        level.setBlockAndUpdate(onNorthWall, areaController);
        BlockState airlockController = content("airlock_controller")
                .defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        BlockPos onSouthWall = o.offset(3, 2, 3);
        level.setBlockAndUpdate(onSouthWall, airlockController);
        BlockPos tank = o.offset(2, 1, 3);
        level.setBlockAndUpdate(tank, ExampleContent.GAS_TANK.get().defaultBlockState());
        fill(level, tank);
        BlockPos button = o.offset(1, 2, 2); // on the west wall
        level.setBlockAndUpdate(
                button,
                Blocks.STONE_BUTTON
                        .defaultBlockState()
                        .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST));
        room.addRadon(); // gas in the room has ZAS³ make it a zone

        BoundingBox box = BoundingBox.fromCorners(o, o.offset(4, 4, 4));
        Vec3i east = new Vec3i(6, 0, 0);
        AABB bothSites = AABB.encapsulatingFullBlocks(o.offset(-2, -2, -2), o.offset(12, 6, 6));
        AtomicReference<CompletableFuture<RelocationResult>> moved = new AtomicReference<>();
        Runnable nothingDropped = () -> h.assertValueEqual(
                level.getEntitiesOfClass(ItemEntity.class, bothSites), List.of(), "items dropped by the move");
        h.startSequence()
                .thenWaitUntil(() -> h.assertFalse(room.zone().breached(), "the room isn't sealed yet"))
                .thenExecute(() -> {
                    // The coal goes in now, or the generator would burn it while the room seals.
                    ItemStack left = fuel(level, generator).insertItem(0, new ItemStack(Items.COAL, 2), false);
                    h.assertTrue(left.isEmpty(), "the generator didn't take the coal");
                    ((ButtonBlock) Blocks.STONE_BUTTON).press(level.getBlockState(button), level, button, null);
                    moved.set(ShipMover.move(level, box, Destination.offset(level, east)));

                    // In the same tick: no block has ticked since the move.
                    nothingDropped.run();
                    for (BlockPos p : BlockPos.betweenClosed(o, o.offset(4, 4, 4))) {
                        h.assertTrue(level.getBlockState(p).isAir(), "the mover left a block at " + p);
                    }
                    h.assertValueEqual(
                            ((Container) level.getBlockEntity(barrel.offset(east))).countItem(Items.DIAMOND),
                            5,
                            "diamonds in the moved barrel");
                    ItemStack coal = fuel(level, generator.offset(east)).getStackInSlot(0);
                    h.assertTrue(coal.is(Items.COAL) && coal.getCount() == 2, "the moved generator's fuel: " + coal);
                    h.assertValueEqual(
                            level.getBlockState(lower.offset(east)), airlock, "the airlock's lower block, moved");
                    h.assertValueEqual(
                            level.getBlockState(lower.above().offset(east)),
                            airlock.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER),
                            "the airlock's upper block, moved");
                    h.assertTrue(
                            level.getBlockState(torch.offset(east)).is(Blocks.WALL_TORCH), "the torch didn't move");
                    h.assertValueEqual(
                            level.getBlockState(onNorthWall.offset(east)), areaController, "the area air controller");
                    h.assertValueEqual(
                            level.getBlockState(onSouthWall.offset(east)), airlockController, "the airlock controller");
                    h.assertTrue(pressed(level, button.offset(east)), "the button came out as it moved");
                    h.assertTrue(
                            level.getBlockEntity(tank.offset(east)) instanceof IGasHandler handler
                                    && Math.abs(handler.contents().moles(CO2) - 40) < EPS,
                            "the moved tank doesn't hold its 40 mol");
                })
                .thenWaitUntil(() -> h.assertTrue(moved.get().isDone(), "the move hasn't completed"))
                .thenExecute(() -> {
                    h.assertValueEqual(moved.get().join().outcome(), RelocationOutcome.MOVED, "the move's outcome");
                    Vec3 middle = room.middle().add(east.getX(), east.getY(), east.getZ());
                    ZoneInfo arrived = Atmospheres.zoneAt(level, middle)
                            .orElseThrow(() -> new GameTestAssertException("no room at the destination"));
                    h.assertFalse(arrived.breached(), "the moved room is open");
                    h.assertTrue(arrived.mixture().moles(CO2) < 20, "the tank let its gas out: " + arrived.mixture());
                    nothingDropped.run();
                })
                .thenWaitUntil(() -> h.assertFalse(pressed(level, button.offset(east)), "the button stays pressed"))
                .thenSucceed();
    }

    private static boolean pressed(ServerLevel level, BlockPos button) {
        BlockState state = level.getBlockState(button);
        return state.is(Blocks.STONE_BUTTON) && state.getValue(BlockStateProperties.POWERED);
    }

    private static Block content(String name) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("zas_atmos", name);
        return BuiltInRegistries.BLOCK
                .getOptional(id)
                .orElseThrow(() -> new GameTestAssertException(id + " isn't registered"));
    }

    private static IItemHandler fuel(ServerLevel level, BlockPos generator) {
        IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, generator, null);
        if (handler == null) {
            throw new GameTestAssertException("no fuel slot at " + generator);
        }
        return handler;
    }
}
