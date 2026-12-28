package io.github.west3436.zas.atmos.compat.jade;

import io.github.west3436.ss13.compat.jade.Leads;
import io.github.west3436.ss13.compat.jade.Output;
import io.github.west3436.ss13.compat.jade.Row;
import io.github.west3436.zas.api.atmosphere.Atmospheres;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.api.mutation.MutationResult;
import io.github.west3436.zas.api.mutation.SourceId;
import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.github.west3436.zas.atmos.airlock.AirSensorBlock;
import io.github.west3436.zas.atmos.airlock.AirSensorBlockEntity;
import io.github.west3436.zas.atmos.airlock.AirlockControllerBlock;
import io.github.west3436.zas.atmos.airlock.AirlockControllerBlockEntity;
import io.github.west3436.zas.atmos.airlock.AirlockCycle;
import io.github.west3436.zas.atmos.controller.AreaAirControllerBlock;
import io.github.west3436.zas.atmos.controller.AreaAirControllerBlockEntity;
import io.github.west3436.zas.atmos.heater.ThermoMachineBlockEntity;
import io.github.west3436.zas.atmos.miner.GasMinerBlock;
import io.github.west3436.zas.atmos.miner.GasMinerBlockEntity;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import io.github.west3436.zas.atmos.turbine.CompressorBlockEntity;
import io.github.west3436.zas.atmos.turbine.TurbineBlockEntity;
import io.github.west3436.zas.atmos.turbine.TurbineControllerBlock;
import io.github.west3436.zas.atmos.turbine.TurbineControllerBlockEntity;
import io.github.west3436.zas.atmos.turbine.TurbinePartBlock;
import io.github.west3436.zas.atmos.turbine.TurbineStatus;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * What Jade's server sends for the devices that read a room (COMPAT-030): the pressure or the
 * temperature each last read, never the room's gases (COMPAT-032), and nothing until it has read.
 *
 * <p>These drive the framework's atmos ticks themselves, so they have a batch of their own.
 */
@GameTestHolder(JadeReadoutTests.NAMESPACE)
@PrefixGameTestTemplate(false)
public final class JadeRoomReadoutTests {
    private static final String BATCH = "zas_jade_rooms";

    /** The most atmos ticks a test waits for the air around a new device to be known. */
    private static final int TRIES = 8;

    private JadeRoomReadoutTests() {}

    /** A reading of one row with no gases listed. */
    private static Row only(GameTestHelper h, JadeProbe.Seen reading, String what) {
        h.assertValueEqual(reading.rows().size(), 1, what + "'s rows");
        h.assertTrue(reading.shares().isEmpty(), what + " lists the room's gases");
        Row row = reading.rows().get(0);
        h.assertValueEqual(row.lead(), Leads.BODY, what + "'s lead");
        return row;
    }

    /** An air sensor reads the pressure where it is, and no temperature. */
    @GameTest(template = "empty", batch = BATCH)
    public static void compat_030_an_air_sensor_reads_its_pressure(GameTestHelper h) {
        Spot s = new Spot(h, 20);
        s.clear();
        s.set(1, 1, 0, Spot.STONE);
        AirSensorBlockEntity sensor = s.place(
                1,
                1,
                1,
                AtmosBlocks.AIR_SENSOR.get().defaultBlockState().setValue(AirSensorBlock.FACING, Direction.SOUTH),
                AirSensorBlockEntity.class);
        BlockPos pos = sensor.getBlockPos();
        h.assertTrue(JadeProbe.asks(s.level, pos), "a client wouldn't ask about an air sensor");
        h.assertTrue(JadeProbe.silent(s.level, pos), "a sensor that has read nothing has a reading");
        for (int i = 0; i < TRIES && Double.isNaN(sensor.pressure()); i++) {
            s.tick();
            sensor.step();
        }
        h.assertFalse(Double.isNaN(sensor.pressure()), "the sensor read nothing in " + TRIES + " atmos ticks");
        Row row = only(h, JadeProbe.reading(s.level, pos), "the air sensor");
        h.assertTrue(Spot.close(row.kpa(), sensor.pressure()), "the sensor's kPa: " + row.kpa());
        h.assertFalse(row.hasTemperature(), "the air sensor has a temperature");
        s.clear();
        h.succeed();
    }

    /** An airlock controller reads its chamber's pressure, from the sensor linked for it. */
    @GameTest(template = "empty", batch = BATCH)
    public static void compat_030_an_airlock_controller_reads_its_chamber(GameTestHelper h) {
        Spot s = new Spot(h, 21);
        s.clear();
        s.set(1, 1, 0, Spot.STONE);
        s.set(3, 1, 0, Spot.STONE);
        AirlockControllerBlockEntity controller = s.place(
                1,
                1,
                1,
                AtmosBlocks.AIRLOCK_CONTROLLER
                        .get()
                        .defaultBlockState()
                        .setValue(AirlockControllerBlock.FACING, Direction.SOUTH),
                AirlockControllerBlockEntity.class);
        AirSensorBlockEntity sensor = s.place(
                3,
                1,
                1,
                AtmosBlocks.AIR_SENSOR.get().defaultBlockState().setValue(AirSensorBlock.FACING, Direction.SOUTH),
                AirSensorBlockEntity.class);
        BlockPos pos = controller.getBlockPos();
        h.assertTrue(JadeProbe.asks(s.level, pos), "a client wouldn't ask about an airlock controller");
        controller.step();
        h.assertTrue(JadeProbe.silent(s.level, pos), "a controller with no chamber sensor has a reading");

        controller.arm(AirlockControllerBlockEntity.Slot.sensor(AirlockCycle.CHAMBER));
        controller.toggleLink(s.level, sensor.getBlockPos());
        for (int i = 0; i < TRIES && Double.isNaN(controller.chamberKpa()); i++) {
            s.tick();
            sensor.step();
            controller.step();
        }
        h.assertFalse(Double.isNaN(controller.chamberKpa()), "the controller read no chamber pressure");
        Row row = only(h, JadeProbe.reading(s.level, pos), "the airlock controller");
        h.assertTrue(Spot.close(row.kpa(), controller.chamberKpa()), "the chamber's kPa: " + row.kpa());
        h.assertFalse(row.hasTemperature(), "the airlock controller has a temperature");
        s.clear();
        h.succeed();
    }

    /** An area air controller reads its room's pressure and temperature, but only while it has power. */
    @GameTest(template = "empty", batch = BATCH)
    public static void compat_030_an_area_air_controller_reads_its_room_while_powered(GameTestHelper h) {
        Spot s = new Spot(h, 22);
        s.clear();
        s.set(1, 2, 0, Spot.STONE);
        AreaAirControllerBlockEntity controller = s.place(
                1,
                2,
                1,
                AtmosBlocks.AREA_AIR_CONTROLLER
                        .get()
                        .defaultBlockState()
                        .setValue(AreaAirControllerBlock.FACING, Direction.SOUTH),
                AreaAirControllerBlockEntity.class);
        BlockPos pos = controller.getBlockPos();
        h.assertTrue(JadeProbe.asks(s.level, pos), "a client wouldn't ask about an area air controller");
        s.tick();
        controller.step();
        h.assertFalse(controller.powered(), "the controller has power with an empty buffer");
        h.assertTrue(JadeProbe.silent(s.level, pos), "a controller without power has a reading");

        controller.buffer().fill(1_000_000);
        for (int i = 0; i < TRIES && controller.values().length == 0; i++) {
            s.tick();
            controller.step();
        }
        h.assertTrue(controller.powered(), "the controller has no power with a full buffer");
        double[] values = controller.values();
        h.assertTrue(values.length >= 2, "the powered controller read nothing in " + TRIES + " atmos ticks");
        Row row = only(h, JadeProbe.reading(s.level, pos), "the area air controller");
        h.assertTrue(Spot.close(row.kpa(), values[0]), "the room's kPa: " + row.kpa());
        h.assertTrue(Spot.close(row.kelvin(), values[1]), "the room's K: " + row.kelvin());
        h.assertTrue(row.kpa() > 50 && row.kelvin() > 200, "not the Overworld's air: " + row);
        s.clear();
        h.succeed();
    }

    /** A heater and an air conditioner read their room's temperature while they are on, and no pressure. */
    @GameTest(template = "empty", batch = BATCH)
    public static void compat_030_a_heater_and_an_air_conditioner_read_their_room_while_on(GameTestHelper h) {
        Spot s = new Spot(h, 23);
        s.clear();
        s.room();
        List<Block> blocks = List.of(AtmosBlocks.HEATER.get(), AtmosBlocks.AIR_CONDITIONER.get());
        ThermoMachineBlockEntity[] machines = new ThermoMachineBlockEntity[blocks.size()];
        for (int i = 0; i < machines.length; i++) {
            machines[i] = s.place(1 + 2 * i, 1, 2, blocks.get(i).defaultBlockState(), ThermoMachineBlockEntity.class);
        }
        // A room is a zone once it holds gas of its own.
        CompletableFuture<MutationResult> added = GasMutations.add(
                s.level,
                s.point(2, 2, 2),
                new GasParcel(Map.of(Spot.N2, 80.0, Spot.O2, 20.0), 301),
                SourceId.of(ZasAtmosMod.MOD_ID, "gametest"));
        for (int i = 0; i < TRIES && !added.isDone(); i++) {
            s.tick();
        }
        h.assertTrue(
                added.isDone() && Atmospheres.zoneAt(s.level, s.abs(2, 2, 2)).isPresent(), "the room is no zone");
        double room = Atmospheres.zoneAt(s.level, s.abs(2, 2, 2))
                .orElseThrow()
                .mixture()
                .temperature();

        for (int i = 0; i < machines.length; i++) {
            ThermoMachineBlockEntity machine = machines[i];
            BlockPos pos = machine.getBlockPos();
            String what = "the " + blocks.get(i).getName().getString();
            h.assertTrue(JadeProbe.asks(s.level, pos), "a client wouldn't ask about " + what);
            machine.step();
            h.assertTrue(JadeProbe.silent(s.level, pos), what + " has a reading while it is off");

            machine.setOn(true);
            machine.step();
            h.assertFalse(Double.isNaN(machine.roomTemperature()), what + " read no room");
            Row row = only(h, JadeProbe.reading(s.level, pos), what);
            h.assertFalse(row.hasPressure(), what + " has a pressure");
            h.assertTrue(Spot.close(row.kelvin(), machine.roomTemperature()), what + "'s K: " + row.kelvin());
            h.assertTrue(
                    Math.abs(row.kelvin() - room) < 1, what + " reads " + row.kelvin() + " K in a room at " + room);
            machine.setOn(false);
        }
        s.clear();
        h.succeed();
    }

    /** A gas miner that is on reads the room it fills and names its gas; one that is off reads nothing. */
    @GameTest(template = "empty", batch = BATCH)
    public static void a_gas_miner_reads_its_room_and_its_gas_while_on(GameTestHelper h) {
        Spot s = new Spot(h, 24);
        s.clear();
        s.room();
        GasMinerBlockEntity miner = s.place(
                0,
                2,
                2,
                AtmosBlocks.GAS_MINER.get().defaultBlockState().setValue(GasMinerBlock.FACING, Direction.EAST),
                GasMinerBlockEntity.class);
        BlockPos pos = miner.getBlockPos();
        h.assertTrue(JadeProbe.asks(s.level, pos), "a client wouldn't ask about a gas miner");
        s.tick();
        miner.step();
        h.assertTrue(JadeProbe.silent(s.level, pos), "a miner that is off has a reading");

        miner.setOn(true);
        miner.setGas(Spot.N2);
        JadeProbe.Seen reading = JadeProbe.reading(s.level, pos);
        h.assertTrue(reading.rows().isEmpty(), "a miner that has read no room reads " + reading.rows());
        h.assertValueEqual(reading.made(), new GasMade("zas:nitrogen"), "the miner's gas");
        for (int i = 0; i < TRIES && Double.isNaN(miner.roomPressure()); i++) {
            s.tick();
            miner.step();
        }
        h.assertFalse(Double.isNaN(miner.roomPressure()), "the miner read no room in " + TRIES + " atmos ticks");
        reading = JadeProbe.reading(s.level, pos);
        Row row = only(h, reading, "the gas miner");
        h.assertTrue(Spot.close(row.kpa(), miner.roomPressure()), "the room's kPa: " + row.kpa());
        h.assertFalse(row.hasTemperature(), "the gas miner has a temperature");
        h.assertValueEqual(reading.made(), new GasMade("zas:nitrogen"), "the miner's gas with a room");
        s.clear();
        h.succeed();
    }

    /**
     * A gas turbine reads its chamber, its exhaust, its speed and its power, and its controller the
     * same without the exhaust. A turbine with no sealed chamber that is still, and a controller with
     * no turbine linked, read nothing.
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void a_gas_turbine_and_its_controller_read_the_engine(GameTestHelper h) {
        Spot s = new Spot(h, 25);
        s.clear();
        // Two rooms with the compressor in the first one's west wall and the turbine between them.
        for (BlockPos p : BlockPos.betweenClosed(s.abs(0, 0, 0), s.abs(8, 4, 4))) {
            int x = p.getX() - s.origin.getX();
            int y = p.getY() - s.origin.getY();
            int z = p.getZ() - s.origin.getZ();
            boolean wall = x % 4 == 0 || y == 0 || y == 4 || z == 0 || z == 4;
            s.level.setBlockAndUpdate(p, wall ? Spot.STONE : Spot.AIR);
        }
        CompressorBlockEntity compressor = s.place(
                0,
                2,
                2,
                AtmosBlocks.COMPRESSOR.get().defaultBlockState().setValue(TurbinePartBlock.FACING, Direction.EAST),
                CompressorBlockEntity.class);
        TurbineBlockEntity turbine = s.place(
                4,
                2,
                2,
                AtmosBlocks.TURBINE.get().defaultBlockState().setValue(TurbinePartBlock.FACING, Direction.EAST),
                TurbineBlockEntity.class);
        TurbineControllerBlockEntity controller = s.place(
                2,
                5,
                2,
                AtmosBlocks.TURBINE_CONTROLLER
                        .get()
                        .defaultBlockState()
                        .setValue(TurbineControllerBlock.FACING, Direction.SOUTH),
                TurbineControllerBlockEntity.class);
        BlockPos engine = turbine.getBlockPos();
        BlockPos desk = controller.getBlockPos();
        h.assertTrue(JadeProbe.asks(s.level, engine), "a client wouldn't ask about a turbine");
        h.assertTrue(JadeProbe.asks(s.level, desk), "a client wouldn't ask about a turbine controller");
        h.assertTrue(JadeProbe.silent(s.level, engine), "a still turbine with no chamber has a reading");
        h.assertTrue(JadeProbe.silent(s.level, desk), "a controller with no turbine has a reading");

        controller.toggleLink(s.level, engine);
        controller.toggleLink(s.level, compressor.getBlockPos());
        controller.setOn(true);
        for (int x : new int[] {2, 6}) {
            // A chamber at a higher pressure than its exhaust.
            GasMutations.add(
                    s.level,
                    s.point(x, 2, 2),
                    new GasParcel(Map.of(Spot.N2, x == 2 ? 2000.0 : 20.0), 400),
                    SourceId.of(ZasAtmosMod.MOD_ID, "gametest"));
        }
        for (int i = 0; i < TRIES && turbine.status() != TurbineStatus.IDLE; i++) {
            s.tick();
            turbine.step();
            controller.step();
        }
        h.assertValueEqual(turbine.status(), TurbineStatus.IDLE, "the turbine's state between its two rooms");
        // Already turning, as after a while of burning.
        turbine.setShaftEnergy(250_000);
        turbine.step();
        controller.step();
        h.assertTrue(turbine.rpm() > 0 && turbine.powerPerTick() > 0, "the turbine made no power");

        JadeProbe.Seen reading = JadeProbe.reading(s.level, engine);
        h.assertValueEqual(reading.rows().size(), 2, "the turbine's rows");
        Row in = reading.rows().get(0);
        Row out = reading.rows().get(1);
        h.assertValueEqual(in.lead(), Leads.IN, "the chamber's lead");
        h.assertValueEqual(out.lead(), Leads.OUT, "the exhaust's lead");
        h.assertTrue(Spot.close(in.kpa(), turbine.chamberPressure()), "the chamber's kPa: " + in.kpa());
        h.assertTrue(Spot.close(in.kelvin(), turbine.chamberTemperature()), "the chamber's K: " + in.kelvin());
        h.assertTrue(Spot.close(out.kpa(), turbine.exhaustPressure()), "the exhaust's kPa: " + out.kpa());
        h.assertTrue(in.kpa() > out.kpa() && out.kpa() > 0, "chamber " + in.kpa() + ", exhaust " + out.kpa());
        h.assertFalse(out.hasTemperature(), "the exhaust has a temperature");
        Output made = new Output((float) turbine.rpm(), (float) turbine.powerPerTick());
        h.assertValueEqual(reading.output(), made, "the turbine's speed and power");

        JadeProbe.Seen desked = JadeProbe.reading(s.level, desk);
        Row chamber = only(h, desked, "the turbine controller");
        h.assertValueEqual(chamber.kpa(), in.kpa(), "the controller's kPa");
        h.assertValueEqual(chamber.kelvin(), in.kelvin(), "the controller's K");
        h.assertValueEqual(desked.output(), made, "the controller's speed and power");
        s.clear();
        h.succeed();
    }
}
