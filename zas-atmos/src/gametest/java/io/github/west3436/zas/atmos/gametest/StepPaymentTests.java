package io.github.west3436.zas.atmos.gametest;

import static net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;

import io.github.west3436.ss13.api.power.DevicePower;
import io.github.west3436.ss13.api.power.PowerProvider;
import io.github.west3436.ss13.device.DeviceTicks;
import io.github.west3436.ss13.registry.FrameworkItems;
import io.github.west3436.zas.api.atmosphere.Atmospheres;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.github.west3436.zas.atmos.airlock.AirlockControllerBlock;
import io.github.west3436.zas.atmos.airlock.AirlockControllerBlockEntity;
import io.github.west3436.zas.atmos.battery.RechargerBlockEntity;
import io.github.west3436.zas.atmos.config.AtmosServerConfig;
import io.github.west3436.zas.atmos.device.AtmosDevice;
import io.github.west3436.zas.atmos.electrolyzer.ElectrolyzerBlockEntity;
import io.github.west3436.zas.atmos.gas.GasStore;
import io.github.west3436.zas.atmos.pump.VolumePumpBlockEntity;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import io.github.west3436.zas.atmos.scrubber.GasSelection;
import io.github.west3436.zas.atmos.scrubber.ScrubberBlock;
import io.github.west3436.zas.atmos.scrubber.ScrubberBlockEntity;
import io.github.west3436.zas.atmos.scrubber.ScrubberMath;
import io.github.west3436.zas.atmos.scrubber.ScrubberMode;
import io.github.west3436.zas.atmos.vent.VentBlockEntity;
import io.github.west3436.zas.atmos.vent.VentFlow;
import io.github.west3436.zas.atmos.vent.VentSettings;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Each payment for a device buys one atmos tick of its work, though the lease it comes with lasts two
 * (CONT-060, CONT-065). The game steps the devices here in real time: a payment is good for as long as
 * the clock stands still, so a test that drives the steps itself can't see one used twice.
 *
 * <p>They have a batch of their own, as a test that steps every device of the level would step these.
 */
@GameTestHolder(ZasAtmosMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class StepPaymentTests {
    private static final String BATCH = "zas_atmos_step_payment";
    private static final int PERIOD = DeviceTicks.PERIOD;

    private static final PowerProvider PAYER = new PowerProvider() {
        @Override
        public int precedence() {
            return BACKUP;
        }

        @Override
        public boolean providing() {
            return true;
        }
    };

    private StepPaymentTests() {}

    /**
     * A device to pay for.
     *
     * @param device the device
     * @param power its power
     * @param ready whether it would work in its next step if paid for; asked while it is test-powered
     * @param running whether it shows as running
     * @param steps how many steps' work it has done, read from what it moved or made
     */
    private record Rig(
            AtmosDevice device,
            DevicePower power,
            BooleanSupplier ready,
            BooleanSupplier running,
            DoubleSupplier steps) {}

    /** Pays for a device in some of a number of periods, and checks it ran throughout. */
    private static void pay(GameTestSequence seq, GameTestHelper h, Rig rig, int periods, int every) {
        long[] start = new long[1];
        double[] from = new double[1];
        int[] off = new int[1];
        seq.thenExecute(() -> {
                    start[0] = now(h);
                    from[0] = rig.steps.getAsDouble();
                })
                .thenWaitUntil(() -> {
                    long at = now(h) - start[0];
                    if (at % PERIOD == 0 && at / PERIOD < periods && at / PERIOD % every == 0) {
                        rig.power.supply(PAYER);
                    }
                    if (at >= PERIOD && at < (long) periods * PERIOD && !rig.running.getAsBoolean()) {
                        off[0]++;
                    }
                    h.assertTrue(at >= (periods + 3L) * PERIOD, "still paying");
                })
                .thenExecute(() -> {
                    close(h, rig.steps.getAsDouble() - from[0], periods / every, "steps worked, paid every " + every);
                    h.assertValueEqual(off[0], 0, "game ticks off, paid every " + every);
                });
    }

    private static long now(GameTestHelper h) {
        return h.getLevel().getServer().getTickCount();
    }

    private static void close(GameTestHelper h, double actual, double expected, String what) {
        h.assertTrue(Math.abs(actual - expected) < 1e-6, what + ": expected " + expected + ", got " + actual);
    }

    /**
     * One payment works one step and no more. Paid for each step, the device works in each; paid for
     * every other, it works half as often, and shows as running all the while.
     */
    private static void check(GameTestHelper h, int index, Function<Area, Rig> build) {
        Area a = new Area(h, index);
        a.forceLoad(true);
        a.clear(0, 0, 8, 4);
        Rig rig = build.apply(a);
        rig.power.setTestPowered(true);
        GameTestSequence seq = h.startSequence()
                .thenWaitUntil(() ->
                        h.assertTrue(rig.device.stepping() && rig.ready.getAsBoolean(), "the device isn't working yet"))
                .thenExecute(() -> rig.power.setTestPowered(false))
                .thenIdle(3 * PERIOD)
                .thenExecute(() -> h.assertFalse(rig.running.getAsBoolean(), "it runs with no power"));
        double[] before = new double[1];
        seq.thenExecute(() -> {
                    before[0] = rig.steps.getAsDouble();
                    h.assertTrue(rig.power.supply(PAYER), "the payment was refused");
                })
                .thenIdle(4 * PERIOD)
                .thenExecute(() -> close(h, rig.steps.getAsDouble() - before[0], 1, "steps worked on one payment"));
        pay(seq, h, rig, 5, 1);
        pay(seq, h, rig, 8, 2);
        seq.thenExecute(() -> {
                    a.clear(0, 0, 8, 4);
                    a.forceLoad(false);
                })
                .thenSucceed();
    }

    /** A recharger, whose battery gains 28 FE/t for 40 (CONT-113). */
    @GameTest(template = "empty", batch = BATCH, timeoutTicks = Area.CHUNK_WAIT_TICKS)
    public static void cont_113_a_payment_charges_a_battery_for_one_step(GameTestHelper h) {
        check(h, 7310, a -> {
            a.place(2, 1, 2, AtmosBlocks.RECHARGER.get().defaultBlockState());
            RechargerBlockEntity r = a.entity(2, 1, 2);
            BatteryTests.swap(r.battery(), new ItemStack(FrameworkItems.BATTERY.get()));
            double each = AtmosServerConfig.get(AtmosServerConfig.RECHARGER_RATE) * PERIOD;
            return new Rig(
                    r,
                    r.power(),
                    () -> r.energy() > 0,
                    () -> r.status() == RechargerBlockEntity.Status.CHARGING,
                    () -> r.energy() / each);
        });
    }

    /** A volume pump, which moves the same part of its input each step (CONT-012). */
    @GameTest(template = "empty", batch = BATCH, timeoutTicks = Area.CHUNK_WAIT_TICKS)
    public static void cont_012_a_payment_pumps_for_one_step(GameTestHelper h) {
        check(h, 7311, a -> {
            a.place(2, 1, 2, AtmosBlocks.VOLUME_PUMP.get().defaultBlockState());
            VolumePumpBlockEntity pump = a.entity(2, 1, 2);
            double moles = 100;
            pump.input().network().gas().add(new GasParcel(Map.of(Area.N2, moles), Area.T));
            pump.set(10);
            pump.setOn(true);
            GasStore in = pump.input().network().gas();
            double stays = 1 - 10 * DeviceTicks.SECONDS / in.volume();
            return new Rig(
                    pump,
                    pump.power(),
                    () -> pump.running()
                            && pump.input().network().gas().totalMoles() < moles
                            && !pump.output().network().gas().isEmpty(),
                    pump::running,
                    () -> Math.log(pump.input().network().gas().totalMoles() / moles) / Math.log(stays));
        });
    }

    /** An electrolyzer, which makes 2 mol of hydrogen a second (CONT-055). */
    @GameTest(template = "empty", batch = BATCH, timeoutTicks = Area.CHUNK_WAIT_TICKS)
    public static void cont_055_a_payment_splits_water_for_one_step(GameTestHelper h) {
        check(h, 7312, a -> {
            a.place(2, 1, 2, AtmosBlocks.ELECTROLYZER.get().defaultBlockState());
            ElectrolyzerBlockEntity e = a.entity(2, 1, 2);
            e.tank().fill(new FluidStack(Fluids.WATER, 100_000), EXECUTE);
            e.setOn(true);
            return new Rig(
                    e,
                    e.power(),
                    () -> !e.hydrogen().network().gas().isEmpty(),
                    e::running,
                    () -> e.hydrogen().network().gas().totalMoles() / (2 * DeviceTicks.SECONDS));
        });
    }

    /** A vent siphoning the open air, whose cells are alike each step (CONT-014). */
    @GameTest(template = "empty", batch = BATCH, timeoutTicks = Area.CHUNK_WAIT_TICKS)
    public static void cont_014_a_payment_siphons_for_one_step(GameTestHelper h) {
        check(h, 7313, a -> {
            a.place(2, 1, 2, GasDeviceTests.vent(Direction.UP));
            VentBlockEntity vent = a.entity(2, 1, 2);
            vent.command(VentSettings.siphon(0));
            double[] each = new double[1];
            return new Rig(
                    vent,
                    vent.power(),
                    () -> {
                        GasStore net = vent.network().gas();
                        each[0] = VentFlow.siphonCapacity(
                                cellMoles(a), 1000, Area.T, 0, net.volume(), Area.T, VentSettings.siphon(0));
                        return !net.isEmpty();
                    },
                    vent::running,
                    () -> vent.network().gas().totalMoles() / each[0]);
        });
    }

    /** A scrubber siphoning the open air (CONT-015). */
    @GameTest(template = "empty", batch = BATCH, timeoutTicks = Area.CHUNK_WAIT_TICKS)
    public static void cont_015_a_payment_scrubs_for_one_step(GameTestHelper h) {
        check(h, 7314, a -> {
            a.place(
                    2,
                    1,
                    2,
                    AtmosBlocks.SCRUBBER.get().defaultBlockState().setValue(ScrubberBlock.FACING, Direction.UP));
            ScrubberBlockEntity scrubber = a.entity(2, 1, 2);
            scrubber.command(ScrubberMode.SIPHON, GasSelection.DEFAULT);
            return new Rig(
                    scrubber,
                    scrubber.power(),
                    () -> !scrubber.network().gas().isEmpty(),
                    scrubber::running,
                    () -> scrubber.network().gas().totalMoles()
                            / (cellMoles(a)
                                    * ScrubberMath.sampledFraction(
                                            ScrubberMath.SAMPLE_LITRES * DeviceTicks.SECONDS, 1000)));
        });
    }

    /** The moles in a cell of the open air above the device. */
    private static double cellMoles(Area a) {
        return Atmospheres.at(a.level, a.abs(2, 2, 2)).mixture().totalMoles();
    }

    /**
     * An airlock controller passes one payment on to its vents once (CONT-139): a vent it powered for
     * one step loses its power one lease after, not two steps' worth later.
     */
    @GameTest(template = "empty", batch = BATCH, timeoutTicks = Area.CHUNK_WAIT_TICKS)
    public static void cont_139_an_airlock_controller_passes_a_payment_on_once(GameTestHelper h) {
        Area a = new Area(h, 7315);
        a.forceLoad(true);
        a.clear(0, 0, 8, 4);
        a.set(2, 1, 1, Area.STONE);
        a.place(
                2,
                1,
                2,
                AtmosBlocks.AIRLOCK_CONTROLLER
                        .get()
                        .defaultBlockState()
                        .setValue(AirlockControllerBlock.FACING, Direction.SOUTH));
        a.place(5, 1, 2, GasDeviceTests.vent(Direction.UP));
        AirlockControllerBlockEntity lock = a.entity(2, 1, 2);
        VentBlockEntity vent = a.entity(5, 1, 2);
        lock.toggleLink(a.level, vent.getBlockPos());
        long[] from = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(lock.stepping() && vent.stepping(), "the area doesn't tick yet"))
                .thenExecute(() -> h.assertTrue(lock.power().supply(PAYER), "the payment was refused"))
                .thenWaitUntil(() -> h.assertTrue(vent.power().isPowered(), "the vent has no power yet"))
                .thenExecute(() -> from[0] = now(h))
                .thenWaitUntil(() -> h.assertFalse(vent.power().isPowered(), "the vent still has power"))
                .thenExecute(() -> {
                    long lasted = now(h) - from[0];
                    h.assertTrue(
                            lasted <= DevicePower.LEASE_TICKS,
                            "the vent had power for " + lasted + " game ticks on one payment");
                    a.clear(0, 0, 8, 4);
                    a.forceLoad(false);
                })
                .thenSucceed();
    }
}
