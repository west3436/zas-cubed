package io.github.west3436.zas.compat.pneumaticcraft.gametest;

import io.github.west3436.zas.api.atmosphere.Atmospheres;
import io.github.west3436.zas.compat.pneumaticcraft.AirUnits;
import io.github.west3436.zas.compat.pneumaticcraft.PncSettings;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import me.desht.pneumaticcraft.api.PNCCapabilities;
import me.desht.pneumaticcraft.api.tileentity.IAirHandlerMachine;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Air that a PneumaticCraft machine leaks into a sealed room fills the room (COMPAT-012). The
 * machine is PneumaticCraft's own Air Compressor, with no fuel, so its air changes by its leak and
 * by what the test gives it alone; the game ticks it, and the adapter counts the leak and sends it
 * as it does in play. Its own batch, since it leaves the game to run for a while.
 */
@GameTestHolder(PncGateTests.NAMESPACE)
@PrefixGameTestTemplate(false)
public final class PncLeakTests {
    private static final String BATCH = "zas_pneumaticcraft_leaks";

    /** The pressure the compressor is set to, in bar: below its danger pressure of 5. */
    private static final float PRESSURE = 4f;

    /** How long the counted leak runs, in game ticks. */
    private static final int LEAKING = 30;

    /** How long the slow leak runs, in game ticks. */
    private static final int LEAKING_SLOWLY = 100;

    /** What the slow leak's compressor is given each tick, in mL: less than an empty tube leaks, 20. */
    private static final int TRICKLE = 10;

    /** How long after the leak stops its air has surely landed: two atmos ticks and a margin. */
    private static int landing() {
        return 2 * Atmospheres.periodTicks() + 10;
    }

    private PncLeakTests() {}

    /** The machine air handler of the block at a cell. */
    private static IAirHandlerMachine air(Area area, int x, int y, int z) {
        BlockPos pos = area.abs(x, y, z);
        IAirHandlerMachine air = area.level.getCapability(PNCCapabilities.AIR_HANDLER_MACHINE, pos, null);
        if (air == null) {
            throw new GameTestAssertException("the block at " + x + ", " + y + ", " + z + " has no air handler");
        }
        return air;
    }

    /**
     * Fills the compressor at (2, 1, 2) of a sealed room to 4 bar, lets it leak for a while, and
     * checks that the room's gas has grown by exactly what the compressor lost.
     *
     * @param ready done to the compressor's air handler as it is given its air
     */
    private static void leaksIntoTheRoom(Area area, Consumer<IAirHandlerMachine> ready) {
        GameTestHelper h = area.h;
        area.form(2, 2, 2);
        area.pin(2, 2, 2);
        area.keepTicking();

        // The air the compressor was given and the room's moles then; when, and when it was stopped.
        double[] start = {Double.NaN, Double.NaN};
        long[] when = {-1, -1};
        int[] airAtStop = {-1};
        h.onEachTick(() -> {
            try {
                IAirHandlerMachine air = air(area, 2, 1, 2);
                long now = area.level.getGameTime();
                if (when[0] < 0 && air.getSideLeaking() != null && h.getTick() >= 3) {
                    // Loaded and ticking: give it its air.
                    air.addAir((int) (PRESSURE * air.getVolume()));
                    h.assertTrue(air.getPressure() > 3.9f, "the compressor's pressure: " + air.getPressure());
                    ready.accept(air);
                    start[0] = air.getAir();
                    start[1] = area.total(2, 2, 2);
                    when[0] = now;
                } else if (when[0] > 0 && when[1] < 0 && now >= when[0] + LEAKING) {
                    // Stop the leak: with no air, the compressor leaks nothing.
                    airAtStop[0] = air.getAir();
                    h.assertTrue(airAtStop[0] > 0, "the compressor ran out of air while leaking");
                    air.addAir(-airAtStop[0]);
                    when[1] = now;
                } else if (when[1] > 0 && now >= when[1] + landing()) {
                    double leaked = start[0] - airAtStop[0];
                    h.assertTrue(leaked > LEAKING * 100, "the compressor leaked only " + leaked + " mL");
                    grownBy(area, start[1], leaked);
                    area.clear();
                    h.succeed();
                }
            } catch (RuntimeException e) {
                area.clear();
                throw e;
            }
        });
    }

    /** Checks that the room holds what it did and so much leaked air more. */
    private static void grownBy(Area area, double moles, double millilitres) {
        double expected = moles + millilitres * PncSettings.molesPerMillilitre();
        double total = area.total(2, 2, 2);
        area.h.assertTrue(
                Math.abs(total - expected) <= 1e-6,
                "the room's moles: expected " + expected + " (" + moles + " and " + millilitres + " mL), got " + total);
    }

    /**
     * An Air Compressor at 4 bar on the floor of a sealed room leaks from its front into the room.
     * Every mL it loses reaches the room as standard air at the server's moles a mL.
     */
    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 400)
    public static void compat_012_a_leak_fills_the_room(GameTestHelper h) {
        Area area = new Area(h, 30);
        area.room();
        area.place(2, 1, 2, "air_compressor");
        leaksIntoTheRoom(area, air -> {
            Direction side = air.getSideLeaking();
            h.assertTrue(side != null && side.getAxis().isHorizontal(), "the compressor leaks to " + side);
        });
    }

    /**
     * What a machine vents for safety, as with a Security Upgrade, fills the room too. PneumaticCraft
     * vents it by a side of its own, here the top, whatever side the machine leaks from: a block is
     * in front of this one.
     */
    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 400)
    public static void compat_012_air_vented_for_safety_fills_the_room(GameTestHelper h) {
        Area area = new Area(h, 31);
        area.room();
        area.place(2, 1, 2, "air_compressor");
        leaksIntoTheRoom(area, air -> {
            BlockPos front = area.abs(2, 1, 2).relative(air.getSideLeaking());
            area.level.setBlockAndUpdate(front, Blocks.STONE.defaultBlockState());
            air.enableSafetyVenting(bar -> bar > 1, Direction.UP);
        });
    }

    /**
     * A leak so slow that the tube's open end is empty at the end of every tick fills the room as
     * well. The compressor stands against the end of one tube, which is open at its other end, and is
     * given less a tick than an empty tube leaks. Whatever the two no longer hold is in the room.
     */
    @GameTest(template = "empty", batch = BATCH, timeoutTicks = 600)
    public static void compat_012_a_slow_leak_at_a_tubes_end_fills_the_room(GameTestHelper h) {
        Area area = new Area(h, 32);
        area.room();
        area.place(2, 1, 3, "air_compressor");
        area.place(2, 1, 2, "pressure_tube");
        area.form(2, 2, 2);
        area.pin(2, 2, 2);
        area.keepTicking();

        double[] before = {Double.NaN};
        long[] when = {-1};
        int[] most = {0};
        ToIntFunction<IAirHandlerMachine> held = handler -> Math.max(0, handler.getAir());
        h.onEachTick(() -> {
            try {
                IAirHandlerMachine compressor = air(area, 2, 1, 3);
                IAirHandlerMachine tube = air(area, 2, 1, 2);
                long now = area.level.getGameTime();
                if (when[0] < 0) {
                    if (tube.getSideLeaking() != Direction.NORTH || h.getTick() < 3) {
                        return; // the two haven't joined yet
                    }
                    before[0] = area.total(2, 2, 2);
                    when[0] = now;
                }
                if (now < when[0] + LEAKING_SLOWLY) {
                    most[0] = Math.max(most[0], held.applyAsInt(tube));
                    compressor.addAir(TRICKLE);
                } else if (now >= when[0] + LEAKING_SLOWLY + landing()) {
                    h.assertValueEqual(most[0], 0, "the most air the tube held between two ticks");
                    double leaked = TRICKLE * LEAKING_SLOWLY - held.applyAsInt(compressor) - held.applyAsInt(tube);
                    h.assertTrue(leaked > LEAKING_SLOWLY, "the tube leaked only " + leaked + " mL");
                    grownBy(area, before[0], leaked);
                    area.clear();
                    h.succeed();
                }
            } catch (RuntimeException e) {
                area.clear();
                throw e;
            }
        });
    }

    /** The moles one mL of PneumaticCraft's air is by default: 1 mL at 1 bar and 293.15 K. */
    @GameTest(template = "empty")
    public static void compat_012_a_millilitre_is_a_millilitre_at_one_bar(GameTestHelper h) {
        double expected = 100.0 * 0.001 / (8.314462618 * 293.15);
        h.assertTrue(
                Math.abs(AirUnits.DEFAULT_MOLES_PER_ML - expected) <= 1e-15,
                "the default moles a mL: " + AirUnits.DEFAULT_MOLES_PER_ML);
        h.assertTrue(
                Math.abs(PncSettings.molesPerMillilitre() - expected) <= 1e-15,
                "the server's moles a mL: " + PncSettings.molesPerMillilitre());
        h.succeed();
    }
}
