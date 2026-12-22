package io.github.west3436.zas.atmos.gametest;

import io.github.west3436.ss13.device.DeviceTicks;
import io.github.west3436.ss13.registry.FrameworkItems;
import io.github.west3436.ss13.testkit.SoundLog;
import io.github.west3436.ss13.tool.MultitoolItem;
import io.github.west3436.zas.api.atmosphere.AtmosphereState;
import io.github.west3436.zas.api.atmosphere.Atmospheres;
import io.github.west3436.zas.api.atmosphere.ZoneId;
import io.github.west3436.zas.api.atmosphere.ZoneInfo;
import io.github.west3436.zas.api.gas.StandardAir;
import io.github.west3436.zas.api.mutation.PinOutcome;
import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.github.west3436.zas.atmos.config.AtmosServerConfig;
import io.github.west3436.zas.atmos.controller.AreaAirControllerBlockEntity;
import io.github.west3436.zas.atmos.controller.ControllerMenu;
import io.github.west3436.zas.atmos.controller.ControllerMode;
import io.github.west3436.zas.atmos.controller.ControllerPreset;
import io.github.west3436.zas.atmos.controller.ControllerStatus;
import io.github.west3436.zas.atmos.controller.ScrubberOrder;
import io.github.west3436.zas.atmos.controller.Thresholds;
import io.github.west3436.zas.atmos.controller.VentOrder;
import io.github.west3436.zas.atmos.device.AtmosDevice;
import io.github.west3436.zas.atmos.power.PoweredPart;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import io.github.west3436.zas.atmos.registry.AtmosSounds;
import io.github.west3436.zas.atmos.scrubber.ScrubberBlock;
import io.github.west3436.zas.atmos.scrubber.ScrubberBlockEntity;
import io.github.west3436.zas.atmos.tool.Multitool;
import io.github.west3436.zas.atmos.vent.VentBlock;
import io.github.west3436.zas.atmos.vent.VentBlockEntity;
import io.github.west3436.zas.atmos.vent.VentMode;
import io.github.west3436.zas.engine.Ambient;
import io.github.west3436.zas.environment.Ambients;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * The area air controller in a real level (CONT-040 to CONT-049, CONT-062 to CONT-069, CONT-074,
 * CONT-110), with the stand-in parts of {@link TestParts}. Each test builds sealed 3 × 3 × 3 stone
 * rooms ({@link Site#room}) with the controller on the north wall, steps the controller itself and
 * drives the atmos ticks, all within one game tick, in a batch of its own so other tests' devices
 * never meet these.
 */
@GameTestHolder(ZasAtmosMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ControllerTests {
    private static final String BATCH = "zas_atmos_controller";
    private static final ResourceLocation CO2 = ControllerPreset.CO2;
    private static final ResourceKey<Level> VACUUM =
            ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("zas_gametest", "vacuum"));

    private ControllerTests() {}

    /** A room with a controller whose wall block is the test FE block, so it always has power. */
    private static AreaAirControllerBlockEntity poweredRoom(Site s, int x0) {
        s.room(x0, x0 + 4);
        s.set(x0 + 2, 2, 0, TestParts.battery().defaultBlockState());
        return s.controller(x0 + 2);
    }

    /** Runs a test's checks, then clears its area even if they fail. */
    private static void run(GameTestHelper h, Site s, Runnable checks) {
        try {
            checks.run();
        } finally {
            s.clear();
        }
        h.succeed();
    }

    // ---- CONT-110 -------------------------------------------------------------------------

    /**
     * Placed in a sealed Overworld room, a controller pins the zone at its cell, forming one holding
     * the ambient air; the pinned zone outlasts its room being opened, which dissolves an unpinned
     * one; and removing the controller unpins it, so it dissolves (CONT-110).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_110_controller_forms_and_pins_its_zone(GameTestHelper h) {
        Site s = new Site(h, 0);
        run(h, s, () -> {
            s.clear();
            s.room(0, 4);
            s.ticks(2);
            h.assertValueEqual(Atmospheres.at(s.level, s.abs(2, 2, 2)).state(), AtmosphereState.AMBIENT, "before");
            AreaAirControllerBlockEntity c = s.controller(2);
            s.cycle(c);
            h.assertValueEqual(c.lastPin(), PinOutcome.ZONE, "the controller's pin");
            ZoneInfo zone = s.zone(2, 2, 2);
            h.assertValueEqual(zone.cellCount(), 27, "cells of the room");
            h.assertValueEqual(s.pins(zone.id()), List.of(c.owner().toString()), "the zone's pins");
            h.assertValueEqual(
                    c.owner().toString(),
                    "zas_atmos:area_air_controller/" + c.getBlockPos().getX() + "_102_"
                            + c.getBlockPos().getZ(),
                    "the owner id");
            s.close(
                    zone.mixture().pressure(),
                    Ambients.ambient(Level.OVERWORLD).pressure(),
                    1e-6,
                    "the room's pressure");

            s.set(2, 4, 2, Site.AIR); // open the roof
            s.cycles(12, c);
            ZoneInfo open = Atmospheres.zone(s.level, zone.id())
                    .orElseThrow(() -> new GameTestAssertException("the pinned zone was dissolved"));
            h.assertTrue(open.breached(), "the opened room isn't breached");

            s.set(2, 2, 1, Site.AIR); // remove the controller
            s.ticks(12);
            h.assertTrue(Atmospheres.zone(s.level, zone.id()).isEmpty(), "the zone outlived its controller");
            h.assertTrue(s.pins(zone.id()).isEmpty(), "pins left after removal");
        });
    }

    /**
     * In an open room no zone forms; once the last block of the room goes in, the controller forms
     * its zone on its next step, with nothing broken and replaced (CONT-110).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_110_no_zone_in_the_open_until_the_room_is_sealed(GameTestHelper h) {
        Site s = new Site(h, 1);
        run(h, s, () -> {
            s.clear();
            s.room(0, 4);
            s.set(2, 4, 2, Site.AIR); // a hole in the roof
            AreaAirControllerBlockEntity c = s.controller(2);
            s.cycles(3, c);
            h.assertValueEqual(c.lastPin(), PinOutcome.OPEN, "the pin in the open room");
            h.assertFalse(s.zoned(2, 2, 2), "a zone formed in the open room");

            s.set(2, 4, 2, Site.STONE); // the last block
            s.tick();
            s.cycle(c);
            h.assertValueEqual(c.lastPin(), PinOutcome.ZONE, "the pin once sealed");
            ZoneInfo zone = s.zone(2, 2, 2);
            h.assertValueEqual(zone.cellCount(), 27, "cells of the sealed room");
            h.assertValueEqual(s.pins(zone.id()), List.of(c.owner().toString()), "the zone's pins");
        });
    }

    /**
     * In a vacuum dimension, a controller in a sealed room forms a zone holding nothing (CONT-110).
     * The GameTest server has no datapack dimensions, so the End borrows the test datapack's vacuum
     * ambient for the test, in a batch of its own.
     */
    @GameTest(template = "empty", batch = "zas_atmos_vacuum")
    public static void cont_110_controller_forms_a_zone_in_a_vacuum(GameTestHelper h) {
        ServerLevel end = h.getLevel().getServer().getLevel(Level.END);
        if (end == null) {
            throw new GameTestAssertException("no End");
        }
        Ambient vacuum = Ambients.ambient(VACUUM);
        h.assertTrue(vacuum.isVacuum(), "zas_gametest:vacuum isn't a vacuum");
        Site s = new Site(h, end, 8);
        Ambients.overrideForTest(Level.END, vacuum);
        try {
            run(h, s, () -> {
                s.clear();
                s.room(0, 4);
                s.ticks(2);
                AreaAirControllerBlockEntity c = s.controller(2);
                s.cycle(c);
                h.assertValueEqual(c.lastPin(), PinOutcome.ZONE, "the pin in the vacuum room");
                ZoneInfo zone = s.zone(2, 2, 2);
                h.assertValueEqual(zone.cellCount(), 27, "cells of the room");
                s.close(zone.mixture().pressure(), 0, 1e-9, "the vacuum room's pressure");
                s.cycles(12, c);
                h.assertTrue(Atmospheres.zone(end, zone.id()).isPresent(), "the vacuum zone was dissolved");
            });
        } finally {
            Ambients.overrideForTest(Level.END, null);
        }
    }

    // ---- CONT-040, CONT-046, CONT-048 -----------------------------------------------------

    /**
     * The controller rates its zone's CO₂ through each band: safe, danger 1 at once, danger 2 at
     * once, and danger 2 still after one lower reading (CONT-040, CONT-046); its panel shows each,
     * and it emits 0, 7 and 15 into the wall behind it (CONT-048).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_040_danger_follows_the_readings(GameTestHelper h) {
        Site s = new Site(h, 2);
        run(h, s, () -> {
            s.clear();
            AreaAirControllerBlockEntity c = poweredRoom(s, 0);
            BlockPos wall = s.abs(2, 2, 0);
            s.cycle(c);
            s.cycle(c);
            h.assertTrue(c.powered(), "the controller has no power");
            check(h, s, c, wall, 0, ControllerStatus.SAFE, 0);

            s.addKpa(2, 2, 2, CO2, 6);
            s.cycle(c);
            check(h, s, c, wall, 1, ControllerStatus.DANGER1, 7);
            s.close(c.values()[4], 6, 1e-6, "the CO2 reading");

            s.addKpa(2, 2, 2, CO2, 5);
            s.cycle(c);
            check(h, s, c, wall, 2, ControllerStatus.DANGER2, 15);

            s.removeGas(2, 2, 2, CO2);
            s.cycle(c);
            h.assertValueEqual(c.ratings()[4], 0, "the CO2 rating once it is gone");
            check(h, s, c, wall, 2, ControllerStatus.DANGER2, 15);
        });
    }

    /**
     * Bounds stepped down in the GUI stop at 0 and stay on. A reading of 0 doesn't trip them: CO₂'s
     * maxima at 0 trip only once there is some CO₂, and O₂'s minima at 0 don't trip with none
     * (CONT-040).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_040_a_reading_of_0_does_not_trip_a_bound_at_0(GameTestHelper h) {
        Site s = new Site(h, 819);
        run(h, s, () -> {
            s.clear();
            AreaAirControllerBlockEntity c = poweredRoom(s, 0);
            s.cycle(c);
            Player player = h.makeMockPlayer(GameType.SURVIVAL);
            ControllerMenu menu = new ControllerMenu(0, player.getInventory(), c);

            stepDown(h, menu, player, 4, 2); // CO2's max1, 5 kPa
            stepDown(h, menu, player, 4, 3); // CO2's max2, 10 kPa
            h.assertValueEqual(c.preset().thresholds(4), Thresholds.max(0, 0), "CO2 stepped down");
            s.cycle(c);
            h.assertValueEqual(c.ratings()[4], 0, "maxima at 0 with no CO2");
            s.addKpa(2, 2, 2, CO2, 0.01);
            s.cycle(c);
            h.assertValueEqual(c.ratings()[4], 2, "maxima at 0 with some CO2");

            h.assertValueEqual(c.preset().gas(2), StandardAir.OXYGEN, "reading 2");
            stepDown(h, menu, player, 2, 0); // O2's min2, 16 kPa
            stepDown(h, menu, player, 2, 1); // O2's min1, 18 kPa
            h.assertValueEqual(c.preset().thresholds(2).min2(), 0.0, "O2's min2 stepped down");
            h.assertValueEqual(c.preset().thresholds(2).min1(), 0.0, "O2's min1 stepped down");
            s.removeGas(2, 2, 2, StandardAir.OXYGEN);
            s.cycle(c);
            s.close(c.values()[2], 0, 1e-9, "the O2 reading");
            h.assertValueEqual(c.ratings()[2], 0, "minima at 0 with no O2");
        });
    }

    /** Selects a bound and presses −10 until it can't go lower than 0. */
    private static void stepDown(GameTestHelper h, ControllerMenu menu, Player player, int reading, int bound) {
        h.assertTrue(
                menu.clickMenuButton(player, ControllerMenu.SELECT_BOUND + reading * 4 + bound), "the bound's cell");
        for (int i = 0; i < 3; i++) {
            h.assertTrue(menu.clickMenuButton(player, ControllerMenu.ADJUST), "-10");
        }
    }

    private static void check(
            GameTestHelper h,
            Site s,
            AreaAirControllerBlockEntity c,
            BlockPos wall,
            int danger,
            ControllerStatus status,
            int signal) {
        h.assertValueEqual(c.danger(), danger, "danger");
        h.assertValueEqual(
                c.getBlockState().getValue(io.github.west3436.zas.atmos.controller.AreaAirControllerBlock.STATUS),
                status,
                "the panel");
        h.assertValueEqual(s.level.getDirectSignalTo(wall), signal, "the signal into the wall");
        h.assertValueEqual(s.level.getSignal(c.getBlockPos(), Direction.EAST), signal, "the signal beside it");
    }

    // ---- CONT-047, CONT-074 ---------------------------------------------------------------

    /**
     * The GUI's buttons, as the server checks them: unknown buttons are refused, a player too far
     * away can't use the menu, edits are clamped to stay in order, an off bound can't be nudged,
     * and an edited preset changes the controller's ratings (CONT-047, CONT-074).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_074_gui_settings_are_checked_and_an_edited_preset_rates(GameTestHelper h) {
        Site s = new Site(h, 3);
        run(h, s, () -> {
            s.clear();
            AreaAirControllerBlockEntity c = poweredRoom(s, 0);
            s.cycle(c);
            Player player = h.makeMockPlayer(GameType.SURVIVAL);
            ControllerMenu menu = new ControllerMenu(0, player.getInventory(), c);
            h.assertFalse(menu.stillValid(player), "a player far away can use the menu");
            player.setPos(s.point(2, 1, 2));
            h.assertTrue(menu.stillValid(player), "a player in the room can't use the menu");

            for (int bad : new int[] {-1, 7, 9, 12, 19, 20, 29, 37, 99, 140, 1000}) {
                h.assertFalse(menu.clickMenuButton(player, bad), "button " + bad + " was accepted");
            }
            h.assertValueEqual(c.preset(), ControllerPreset.HUMAN, "a refused button changed the preset");

            h.assertTrue(menu.clickMenuButton(player, ControllerMode.PANIC.ordinal()), "the Panic button");
            h.assertValueEqual(c.mode(), ControllerMode.PANIC, "mode");

            h.assertValueEqual(menu.bound(), 2, "max1 is selected first");
            h.assertTrue(menu.clickMenuButton(player, ControllerMenu.SELECT_BOUND + 4 * 4 + 2), "CO2's max1 cell");
            h.assertValueEqual(c.preset().gas(menu.reading()), CO2, "the selected reading");
            h.assertValueEqual(menu.bound(), 2, "the selected bound");
            for (int i = 0; i < 3; i++) {
                h.assertTrue(menu.clickMenuButton(player, ControllerMenu.ADJUST + 1), "-1"); // 5 -> 2 kPa
            }
            h.assertValueEqual(c.preset().thresholds(4), Thresholds.max(2, 10), "CO2 after the edit");
            for (int i = 0; i < 5; i++) {
                menu.clickMenuButton(player, ControllerMenu.ADJUST + 5); // +10, clamped at max2
            }
            h.assertValueEqual(c.preset().thresholds(4).max1(), 10.0, "max1 clamped at max2");
            for (int i = 0; i < 8; i++) {
                menu.clickMenuButton(player, ControllerMenu.ADJUST + 1);
            }
            h.assertValueEqual(c.preset().thresholds(4).max1(), 2.0, "CO2 max1 after the edits");
            h.assertTrue(c.preset().edited(), "the preset isn't marked edited");

            s.addKpa(2, 2, 2, CO2, 2.5);
            s.cycle(c);
            h.assertValueEqual(c.danger(), 1, "2.5 kPa of CO2 under the edited preset");
            h.assertValueEqual(ControllerPreset.HUMAN.danger(s.zone(2, 2, 2).mixture()), 0, "under Human");

            h.assertTrue(menu.clickMenuButton(player, ControllerMenu.SELECT_BOUND + 4 * 4 + 1), "CO2's min1 cell, off");
            h.assertFalse(menu.clickMenuButton(player, ControllerMenu.ADJUST + 4), "an off bound was nudged");
            h.assertTrue(menu.clickMenuButton(player, ControllerMenu.TOGGLE_BOUND), "turning min1 on");
            h.assertValueEqual(c.preset().thresholds(4).min1(), 2.0, "min1 turned on starts at its neighbour");

            h.assertTrue(menu.clickMenuButton(player, ControllerMenu.LOAD_PRESET), "loading Human");
            h.assertValueEqual(c.preset(), ControllerPreset.HUMAN, "loading Human discards the edits");
            h.assertTrue(menu.clickMenuButton(player, ControllerMenu.LOAD_PRESET + 1), "loading Vacuum");
            h.assertValueEqual(c.preset(), ControllerPreset.VACUUM, "the Vacuum preset");
            h.assertValueEqual(menu.sync().labels().get(4), CO2.toString(), "the GUI's labels");
            player.discard();
        });
    }

    // ---- CONT-041 -------------------------------------------------------------------------

    /**
     * Each mode's orders reach the vents and scrubbers in the zone, and Cycle and Fill switch on by
     * themselves: Cycle to Fill below 5 % of 1 atm, Fill to Scrubbing at 95 % of the target
     * (CONT-041).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_041_modes_command_vents_and_scrubbers(GameTestHelper h) {
        Site s = new Site(h, 4);
        run(h, s, () -> {
            s.clear();
            AreaAirControllerBlockEntity c = poweredRoom(s, 0);
            TestParts.Vent vent =
                    s.place(1, 1, 3, TestParts.Kind.VENT.block().defaultBlockState(), TestParts.Vent.class);
            TestParts.Scrubber scrubber =
                    s.place(3, 1, 3, TestParts.Kind.SCRUBBER.block().defaultBlockState(), TestParts.Scrubber.class);
            s.cycle(c);
            s.cycle(c);
            ControllerPreset p = ControllerPreset.HUMAN;
            for (ControllerMode m : List.of(
                    ControllerMode.SCRUBBING,
                    ControllerMode.REPLACEMENT,
                    ControllerMode.PANIC,
                    ControllerMode.SIPHON,
                    ControllerMode.OFF)) {
                c.setMode(m);
                s.cycle(c);
                h.assertValueEqual(vent.last(), m.vent(p).from(c.getBlockPos()), m + ": the vent's order");
                h.assertValueEqual(scrubber.last(), m.scrubber(p).from(c.getBlockPos()), m + ": the scrubber's order");
            }
            h.assertValueEqual(ControllerMode.SCRUBBING.vent(p), VentOrder.blow(101), "Scrubbing blows to 101 kPa");
            h.assertValueEqual(ControllerMode.SIPHON.vent(p), VentOrder.siphon(0), "Siphon has no floor");
            h.assertValueEqual(ControllerMode.SIPHON.scrubber(p), ScrubberOrder.SIPHON, "Siphon: the scrubber");

            c.setMode(ControllerMode.CYCLE);
            s.cycle(c);
            h.assertValueEqual(c.mode(), ControllerMode.CYCLE, "Cycle at 101 kPa");
            h.assertValueEqual(vent.last(), VentOrder.OFF.from(c.getBlockPos()), "Cycle: the vent");
            h.assertValueEqual(scrubber.last(), ScrubberOrder.PANIC.from(c.getBlockPos()), "Cycle: the scrubber");

            s.empty(2, 2, 2);
            s.cycle(c);
            h.assertValueEqual(c.mode(), ControllerMode.FILL, "Cycle once the room is empty");
            h.assertValueEqual(vent.last(), VentOrder.blow(101).from(c.getBlockPos()), "Fill: the vent");
            h.assertValueEqual(scrubber.last(), ScrubberOrder.OFF.from(c.getBlockPos()), "Fill: the scrubber");

            s.addKpa(2, 2, 2, StandardAir.NITROGEN, 90);
            s.cycle(c);
            h.assertValueEqual(c.mode(), ControllerMode.FILL, "Fill at 90 kPa");
            s.addKpa(2, 2, 2, StandardAir.OXYGEN, 6);
            s.cycle(c);
            h.assertValueEqual(c.mode(), ControllerMode.SCRUBBING, "Fill at 96 kPa");
            h.assertValueEqual(scrubber.last().mode(), ScrubberOrder.Mode.SCRUB, "Scrubbing: the scrubber");
        });
    }

    // ---- CONT-042, CONT-049, CONT-068, CONT-069 -------------------------------------------

    /**
     * A controller powers and lists the parts in its zone, not those elsewhere; a part in another
     * room linked with the multitool is powered and listed as linked; and a part beside a burning
     * generator with no controller has no power (CONT-042, CONT-049, CONT-068, CONT-069).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_068_controller_powers_its_zone_and_its_links(GameTestHelper h) {
        Site s = new Site(h, 5);
        run(h, s, () -> {
            s.clear();
            AreaAirControllerBlockEntity c = poweredRoom(s, 0);
            TestParts.Vent vent =
                    s.place(2, 1, 3, TestParts.Kind.VENT.block().defaultBlockState(), TestParts.Vent.class);
            s.room(6, 10);
            TestParts.Part pump =
                    s.place(8, 1, 2, TestParts.Kind.PUMP.block().defaultBlockState(), TestParts.Part.class);
            TestParts.Part heater =
                    s.place(8, 3, 2, TestParts.Kind.HEATER.block().defaultBlockState(), TestParts.Part.class);
            s.set(
                    9,
                    1,
                    2,
                    io.github.west3436.zas.atmos.registry.AtmosBlocks.GENERATOR
                            .get()
                            .defaultBlockState());
            var generator = s.entity(9, 1, 2, io.github.west3436.zas.atmos.power.GeneratorBlockEntity.class);
            generator.fuel().insertItem(0, new ItemStack(net.minecraft.world.item.Items.COAL), false);
            generator.serverTick();
            s.cycle(c, vent, pump, heater);
            s.cycle(c, vent, pump, heater);
            h.assertTrue(vent.power().isPowered(), "the vent in the zone has no power");
            h.assertTrue(vent.power().source() == c, "the vent's power isn't the controller's");
            h.assertTrue(vent.poweredSteps > 0, "the vent never ran");
            h.assertFalse(pump.power().isPowered(), "the pump beside a generator, with no controller, has power");
            h.assertValueEqual(pump.poweredSteps, 0, "the pump ran");
            h.assertValueEqual(c.parts().size(), 1, "parts listed");
            h.assertTrue(c.parts().get(0).inZone() && !c.parts().get(0).linked(), "the vent is listed from the zone");

            ItemStack tool = new ItemStack(FrameworkItems.MULTITOOL.get());
            h.assertTrue(MultitoolItem.source(tool, s.level).isEmpty(), "a new multitool has a selection");
            Multitool.link(tool, s.level, pump.getBlockPos());
            h.assertTrue(c.links().isEmpty(), "linked with no controller selected");
            MultitoolItem.store(tool, s.level, c.getBlockPos());
            Multitool.link(tool, s.level, pump.getBlockPos());
            h.assertValueEqual(c.links(), java.util.Set.of(pump.getBlockPos()), "the controller's links");

            s.cycle(c, vent, pump, heater);
            h.assertTrue(pump.power().isPowered(), "the linked pump has no power");
            h.assertFalse(heater.power().isPowered(), "the unlinked heater has power");
            h.assertValueEqual(c.parts().size(), 2, "parts listed");
            AreaAirControllerBlockEntity.Part listed = c.parts().get(1);
            h.assertTrue(
                    !listed.inZone() && listed.linked() && listed.powered(), "the pump is listed as linked: " + listed);
            h.assertValueEqual(
                    listed.block(), ResourceLocation.fromNamespaceAndPath("zas_atmos", "test_pump"), "the pump's id");

            Multitool.link(tool, s.level, pump.getBlockPos());
            h.assertTrue(c.links().isEmpty(), "using the multitool on a linked part again didn't unlink it");
        });
    }

    /**
     * A vent that draws nothing until it is ordered on is paid for on the atmos tick the controller
     * first orders it on, not first on the tick after (CONT-065, CONT-068): the controller gives its
     * orders before it pays its parts.
     *
     * <p>The game clock doesn't move during a GameTest, so a part supplied once counts as supplied
     * for the rest of the test ({@code DevicePower#suppliedThisStep}); the test therefore checks
     * the vent's first covered tick, which is also its switch-on tick.
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_068_a_part_switched_on_is_paid_on_that_tick(GameTestHelper h) {
        Site s = new Site(h, 13);
        run(h, s, () -> {
            s.clear();
            AreaAirControllerBlockEntity c = poweredRoom(s, 0);
            TestParts.Vent vent =
                    s.place(2, 1, 3, TestParts.Kind.VENT.block().defaultBlockState(), TestParts.Vent.class);
            vent.drawsOnlyWhenOn = true;
            h.assertValueEqual(vent.power().draw(), 0, "the vent's draw before any order");
            int own = AtmosServerConfig.get(AtmosServerConfig.CONTROLLER_DRAW) * DeviceTicks.PERIOD;
            int ventCost = TestParts.Kind.VENT.draw * DeviceTicks.PERIOD;
            // The first step pins the zone; the vent is covered, and ordered on, once it has formed.
            for (int i = 0; i < 4 && vent.orders.isEmpty(); i++) {
                s.cycle(c);
            }
            h.assertValueEqual(vent.orders, List.of(VentOrder.blow(101).from(c.getBlockPos())), "the vent's orders");
            h.assertValueEqual(vent.last().sender(), c.getBlockPos(), "the first order's sender");
            h.assertValueEqual(vent.power().draw(), TestParts.Kind.VENT.draw, "the vent's draw once on");
            h.assertTrue(vent.power().source() == c, "the vent wasn't powered on the tick it was switched on");
            h.assertValueEqual(
                    c.buffer().getEnergyStored(), 10_000 - own - ventCost, "the buffer after the switch-on tick");
        });
    }

    /**
     * A controller's parts follow its zone as it changes, and parts as they come and go (CONT-042):
     * two rooms whose controllers pinned their zones merge through a hole in the wall between them
     * and split when it is filled again; a third room with no zone of its own joins one of them
     * through another hole; and a part placed in a room, then broken, comes and goes. At each step
     * the controller lists what asking every loaded part's zone then finds, as it did before parts
     * were indexed by zone. Only the controllers step, so only the index's own triggers can find a
     * part's new zone.
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_042_coverage_follows_its_zone_and_its_parts(GameTestHelper h) {
        Site s = new Site(h, 28);
        run(h, s, () -> {
            s.clear();
            AreaAirControllerBlockEntity west = poweredRoom(s, 0);
            s.room(4, 8);
            s.set(6, 2, 0, TestParts.battery().defaultBlockState());
            AreaAirControllerBlockEntity east = s.controller(6);
            s.room(8, 12);
            TestParts.Part inWest = part(s, 2, 1, 3);
            TestParts.Part inEast = part(s, 6, 1, 3);
            TestParts.Part inThird = part(s, 10, 1, 3);
            stepUntil(h, s, () -> s.zoned(2, 2, 2) && s.zoned(6, 2, 2), "the rooms have no zones", west, east);
            h.assertFalse(s.zoned(10, 2, 2), "the third room has a zone");
            h.assertValueEqual(positions(west), List.of(inWest.getBlockPos()), "the west room's parts");
            h.assertValueEqual(positions(east), List.of(inEast.getBlockPos()), "the east room's parts");

            s.set(4, 2, 2, Site.AIR); // the rooms' zones merge
            stepUntil(h, s, () -> sameZone(s, 2, 6), "the rooms' zones didn't merge", west, east);
            h.assertValueEqual(
                    positions(west), List.of(inWest.getBlockPos(), inEast.getBlockPos()), "the merged zone's parts");

            s.set(4, 2, 2, Site.STONE); // and split
            stepUntil(h, s, () -> !sameZone(s, 2, 6), "the rooms' zones didn't split", west, east);
            h.assertValueEqual(positions(west), List.of(inWest.getBlockPos()), "the west room's parts after the split");
            h.assertValueEqual(positions(east), List.of(inEast.getBlockPos()), "the east room's parts after the split");

            s.set(8, 2, 2, Site.AIR); // the east room's zone takes in the third room, which had none
            stepUntil(h, s, () -> sameZone(s, 6, 10), "the east room's zone didn't reach the third", west, east);
            h.assertValueEqual(
                    positions(east),
                    List.of(inEast.getBlockPos(), inThird.getBlockPos()),
                    "the east zone's parts once it took in the third room");

            TestParts.Part placed = part(s, 1, 1, 3);
            stepAsAsked(h, s, west, east);
            h.assertValueEqual(
                    positions(west), List.of(inWest.getBlockPos(), placed.getBlockPos()), "after a part was placed");
            s.set(1, 1, 3, Site.AIR);
            h.assertTrue(placed.isRemoved(), "the placed part wasn't removed");
            stepAsAsked(h, s, west, east);
            h.assertValueEqual(positions(west), List.of(inWest.getBlockPos()), "after the part was broken");
        });
    }

    private static TestParts.Part part(Site s, int x, int y, int z) {
        return s.place(x, y, z, TestParts.Kind.PUMP.block().defaultBlockState(), TestParts.Part.class);
    }

    /** Whether the cells at (x, 2, 2) for two x are zoned, in one zone. */
    private static boolean sameZone(Site s, int x1, int x2) {
        return s.zoned(x1, 2, 2)
                && s.zoned(x2, 2, 2)
                && s.zone(x1, 2, 2).id().equals(s.zone(x2, 2, 2).id());
    }

    /**
     * Steps the controllers as {@link #stepAsAsked} does until a change shows in the published
     * zones, then once more, so that they have stepped since.
     */
    private static void stepUntil(
            GameTestHelper h, Site s, BooleanSupplier done, String failure, AreaAirControllerBlockEntity... cs) {
        for (int i = 0; i < 4 && !done.getAsBoolean(); i++) {
            stepAsAsked(h, s, cs);
        }
        h.assertTrue(done.getAsBoolean(), failure);
        stepAsAsked(h, s, cs);
    }

    /**
     * Steps each controller, checks it lists what asking every loaded part then finds, and applies
     * the atmos tick.
     */
    private static void stepAsAsked(GameTestHelper h, Site s, AreaAirControllerBlockEntity... controllers) {
        for (AreaAirControllerBlockEntity c : controllers) {
            c.step();
            h.assertValueEqual(positions(c), asked(s, c), "the parts of the controller at " + c.getBlockPos());
        }
        s.tick();
    }

    private static List<BlockPos> positions(AreaAirControllerBlockEntity c) {
        return c.parts().stream().map(AreaAirControllerBlockEntity.Part::pos).toList();
    }

    /** What asking each loaded part's zone now finds a controller covers, in the order they joined. */
    private static List<BlockPos> asked(Site s, AreaAirControllerBlockEntity c) {
        Optional<ZoneId> zone = Atmospheres.at(s.level, c.airPoint()).zone();
        List<BlockPos> out = new ArrayList<>();
        for (AtmosDevice d : AtmosDevice.loaded(s.level)) {
            if (d instanceof PoweredPart p
                    && (c.links().contains(d.getBlockPos())
                            || (zone.isPresent()
                                    && Atmospheres.at(s.level, p.airPoint())
                                            .zone()
                                            .equals(zone)))) {
                out.add(d.getBlockPos());
            }
        }
        return out;
    }

    // ---- CONT-062, CONT-064 ---------------------------------------------------------------

    /**
     * The buffer fills from the test FE block and from a generator next to it, up to 10,000 FE, and
     * pays the controller's own 5 FE/t (CONT-062, CONT-065).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_062_buffer_fills_from_fe_blocks_next_to_it(GameTestHelper h) {
        Site s = new Site(h, 6);
        run(h, s, () -> {
            s.clear();
            AreaAirControllerBlockEntity c = poweredRoom(s, 0);
            TestParts.Battery battery = s.entity(2, 2, 0, TestParts.Battery.class);
            int own = AtmosServerConfig.get(AtmosServerConfig.CONTROLLER_DRAW) * DeviceTicks.PERIOD;
            h.assertValueEqual(own, 100, "the controller's own draw per atmos tick");
            s.cycle(c);
            h.assertValueEqual(c.buffer().getMaxEnergyStored(), 10_000, "the buffer's size");
            h.assertValueEqual(c.buffer().getEnergyStored(), 10_000 - own, "the buffer after one step");
            h.assertValueEqual(
                    battery.store.getEnergyStored(), TestParts.BATTERY_FE - 10_000, "taken from the FE block");
            s.cycle(c);
            h.assertValueEqual(c.buffer().getEnergyStored(), 10_000 - own, "the buffer refills");

            // A generator on the floor below the controller, with no FE block behind it.
            s.room(6, 10);
            AreaAirControllerBlockEntity d = s.controller(8);
            s.set(
                    8,
                    1,
                    1,
                    io.github.west3436.zas.atmos.registry.AtmosBlocks.GENERATOR
                            .get()
                            .defaultBlockState());
            var generator = s.entity(8, 1, 1, io.github.west3436.zas.atmos.power.GeneratorBlockEntity.class);
            generator.energy().set(5_000);
            s.cycle(d);
            h.assertValueEqual(d.buffer().getEnergyStored(), 5_000 - own, "the buffer from the generator");
            h.assertValueEqual(generator.energy().getEnergyStored(), 0, "the generator after the pull");
            h.assertTrue(d.powered(), "powered from the generator");
            s.cycle(d);
            h.assertFalse(d.buffer().getEnergyStored() > 5_000, "made FE from nothing");
            h.assertValueEqual(generator.energy().receiveEnergy(100, false), 0, "the generator takes FE in");
            h.assertValueEqual(c.buffer().extractEnergy(100, false), 0, "the controller gives FE out");
        });
    }

    /**
     * With too little in its buffer, a controller powers its life support first; the gas-handling
     * part that misses out stops, and so does the auxiliary one after it. With nothing for its own
     * draw it is unpowered: no danger, no orders, and its parts lose power (CONT-064).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_064_a_starved_controller_powers_life_support_first(GameTestHelper h) {
        Site s = new Site(h, 7);
        run(h, s, () -> {
            s.clear();
            s.room(0, 4);
            AreaAirControllerBlockEntity c = s.controller(2);
            TestParts.Vent vent =
                    s.place(1, 1, 3, TestParts.Kind.VENT.block().defaultBlockState(), TestParts.Vent.class);
            TestParts.Scrubber scrubber =
                    s.place(3, 1, 3, TestParts.Kind.SCRUBBER.block().defaultBlockState(), TestParts.Scrubber.class);
            TestParts.Part pump =
                    s.place(1, 1, 2, TestParts.Kind.PUMP.block().defaultBlockState(), TestParts.Part.class);
            TestParts.Part heater =
                    s.place(3, 1, 2, TestParts.Kind.HEATER.block().defaultBlockState(), TestParts.Part.class);
            c.buffer().set(100);
            s.cycle(c); // pins the zone; its own draw only
            // own 100 + vent 200 + scrubber 300 + 50: the pump's 400 doesn't fit, nor the heater's 1,200
            c.buffer().set(650);
            s.cycle(c);
            h.assertTrue(c.powered(), "the controller is unpowered");
            h.assertTrue(vent.power().isPowered(), "the vent is starved");
            h.assertTrue(scrubber.power().isPowered(), "the scrubber is starved");
            h.assertFalse(pump.power().isPowered(), "the pump has power");
            h.assertFalse(heater.power().isPowered(), "the heater has power before the pump");
            h.assertValueEqual(c.buffer().getEnergyStored(), 50, "the buffer after paying");
            h.assertValueEqual(c.parts().size(), 4, "parts listed");

            c.buffer().set(0);
            int orders = vent.orders.size();
            s.cycle(c);
            h.assertFalse(c.powered(), "powered with an empty buffer");
            h.assertValueEqual(c.status(), ControllerStatus.UNPOWERED, "the panel");
            h.assertValueEqual(vent.orders.size(), orders, "an unpowered controller gave orders");
        });
    }

    // ---- CONT-127 -------------------------------------------------------------------------

    /**
     * A controller plays its switch as power comes and goes, and its warning and danger as its danger
     * rises, once each. While the danger stays or falls it plays nothing (CONT-127).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_127_a_controller_plays_as_its_power_and_danger_change(GameTestHelper h) {
        SoundLog.listen();
        Site s = new Site(h, 808);
        run(h, s, () -> {
            s.clear();
            AreaAirControllerBlockEntity c = poweredRoom(s, 0);
            BlockPos at = c.getBlockPos();
            s.cycles(2, c);
            h.assertTrue(c.powered(), "the controller has no power");
            DeviceSoundTests.played(h, at, "as it gets power", AtmosSounds.CONTROLLER_ON);

            s.addKpa(2, 2, 2, CO2, 6);
            s.cycles(2, c);
            h.assertValueEqual(c.status(), ControllerStatus.DANGER1, "at 6 kPa of CO2");
            DeviceSoundTests.played(h, at, "rising to danger 1", AtmosSounds.CONTROLLER_WARNING);

            s.addKpa(2, 2, 2, CO2, 5);
            s.cycles(2, c);
            h.assertValueEqual(c.status(), ControllerStatus.DANGER2, "at 11 kPa of CO2");
            DeviceSoundTests.played(h, at, "rising to danger 2", AtmosSounds.CONTROLLER_DANGER);

            s.removeGas(2, 2, 2, CO2);
            s.cycles(12, c);
            h.assertValueEqual(c.status(), ControllerStatus.SAFE, "with the CO2 gone");
            DeviceSoundTests.played(h, at, "falling");

            s.set(2, 2, 0, Site.STONE);
            c.buffer().set(0);
            s.cycle(c);
            h.assertValueEqual(c.status(), ControllerStatus.UNPOWERED, "with no FE");
            DeviceSoundTests.played(h, at, "as it loses power", AtmosSounds.CONTROLLER_OFF);

            s.addKpa(2, 2, 2, CO2, 11);
            s.set(2, 2, 0, TestParts.battery().defaultBlockState());
            s.cycles(2, c);
            h.assertValueEqual(c.status(), ControllerStatus.DANGER2, "powered in danger");
            DeviceSoundTests.played(
                    h, at, "getting power in danger", AtmosSounds.CONTROLLER_ON, AtmosSounds.CONTROLLER_DANGER);
        });
    }

    // ---- Several controllers to a part (CONT-041, CONT-068) ----------------------------------

    /**
     * Two controllers in one room with different modes: the one that holds a part's claim orders it, so
     * the vent and the scrubber don't go back and forth between them, and the other lists them as
     * another's. When that one loses power, or is broken, the other takes over at its next step
     * (CONT-041, CONT-068).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_041_one_controller_at_a_time_orders_a_part(GameTestHelper h) {
        Site s = new Site(h, 6104);
        run(h, s, () -> {
            s.clear();
            s.room(0, 4);
            AreaAirControllerBlockEntity first = s.controller(1);
            AreaAirControllerBlockEntity second = s.controller(3);
            VentBlockEntity vent = s.place(
                    2,
                    1,
                    2,
                    AtmosBlocks.VENT.get().defaultBlockState().setValue(VentBlock.FACING, Direction.UP),
                    VentBlockEntity.class);
            ScrubberBlockEntity scrubber = s.place(
                    3,
                    1,
                    3,
                    AtmosBlocks.SCRUBBER.get().defaultBlockState().setValue(ScrubberBlock.FACING, Direction.UP),
                    ScrubberBlockEntity.class);
            first.setMode(ControllerMode.FILL);
            second.setMode(ControllerMode.OFF);
            first.buffer().set(10_000);
            second.buffer().set(10_000);
            s.cycle(first); // forms the zone
            for (int i = 0; i < 3; i++) {
                s.cycle(first);
                runs(h, vent, scrubber, first, second, VentMode.BLOW);
                s.cycle(second);
                runs(h, vent, scrubber, first, second, VentMode.BLOW);
            }

            first.buffer().set(0);
            s.cycle(first);
            h.assertFalse(first.powered(), "the first controller has power");
            s.cycle(second);
            s.cycle(first);
            runs(h, vent, scrubber, second, first, VentMode.OFF);
            first.buffer().set(10_000);
            s.cycle(first);
            s.cycle(second);
            runs(h, vent, scrubber, second, first, VentMode.OFF); // back, it leaves them with the second

            s.set(3, 2, 1, Site.AIR);
            s.cycle(first);
            h.assertValueEqual(vent.controller(), Optional.of(first.getBlockPos()), "the vent's, the second gone");
            h.assertValueEqual(vent.settings().mode(), VentMode.BLOW, "the vent, the second gone");
        });
    }

    /** Checks that one controller of two runs a vent and a scrubber, and the other lists them as another's. */
    private static void runs(
            GameTestHelper h,
            VentBlockEntity vent,
            ScrubberBlockEntity scrubber,
            AreaAirControllerBlockEntity by,
            AreaAirControllerBlockEntity other,
            VentMode mode) {
        h.assertValueEqual(vent.controller(), Optional.of(by.getBlockPos()), "the vent's controller");
        h.assertValueEqual(scrubber.controller(), Optional.of(by.getBlockPos()), "the scrubber's controller");
        h.assertTrue(vent.power().claimant() == by, "the vent's claim isn't its controller's");
        h.assertValueEqual(vent.settings().mode(), mode, "the vent's mode");
        for (AreaAirControllerBlockEntity.Part p : by.parts()) {
            h.assertFalse(p.byAnother(), "its controller lists a part as another's: " + p);
        }
        for (AreaAirControllerBlockEntity.Part p : other.parts()) {
            h.assertTrue(p.byAnother(), "the other controller lists a part as its own: " + p);
        }
    }

    /**
     * Where a provider that orders nothing holds a vent, as an APC does, the two controllers that cover
     * it still agree on one: it follows the first to order it, and the other once that one is broken
     * (CONT-041).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_041_one_controller_orders_a_part_an_apc_powers(GameTestHelper h) {
        Site s = new Site(h, 6105);
        run(h, s, () -> {
            s.clear();
            s.room(0, 4);
            AreaAirControllerBlockEntity first = s.controller(1);
            AreaAirControllerBlockEntity second = s.controller(3);
            VentBlockEntity vent = s.place(
                    2,
                    1,
                    2,
                    AtmosBlocks.VENT.get().defaultBlockState().setValue(VentBlock.FACING, Direction.UP),
                    VentBlockEntity.class);
            s.set(8, 1, 2, TestApc.block().defaultBlockState());
            TestApc.Apc apc = s.entity(8, 1, 2, TestApc.Apc.class);
            first.setMode(ControllerMode.FILL);
            second.setMode(ControllerMode.OFF);
            first.buffer().set(10_000);
            second.buffer().set(10_000);
            h.assertTrue(vent.power().claim(apc), "the APC's claim");
            s.cycle(first);
            for (int i = 0; i < 3; i++) {
                s.cycle(first);
                s.cycle(second);
                h.assertTrue(vent.power().claimant() == apc, "the APC lost the vent");
                h.assertValueEqual(vent.controller(), Optional.of(first.getBlockPos()), "the vent's controller");
                h.assertValueEqual(vent.settings().mode(), VentMode.BLOW, "the vent");
            }
            s.set(1, 2, 1, Site.AIR);
            s.cycle(second);
            h.assertTrue(vent.power().claimant() == apc, "the APC lost the vent with the first controller");
            h.assertValueEqual(vent.controller(), Optional.of(second.getBlockPos()), "the vent's next controller");
            h.assertValueEqual(vent.settings().mode(), VentMode.OFF, "the vent under it");
            s.set(8, 1, 2, Site.AIR);
        });
    }

    /**
     * A controller whose parts need more in an atmos tick than its buffer's configured 10,000 FE holds
     * enough for all of them, and powers them each step. When they switch off it keeps the FE it has,
     * across a reload too, and its buffer shrinks back as that is spent (CONT-062, CONT-064).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_062_a_buffer_holds_what_its_parts_need_in_a_step(GameTestHelper h) {
        Site s = new Site(h, 6106);
        run(h, s, () -> {
            s.clear();
            AreaAirControllerBlockEntity c = poweredRoom(s, 0);
            TestParts.Battery battery = s.entity(2, 2, 0, TestParts.Battery.class);
            TestParts.Part a = s.place(1, 1, 2, TestParts.Kind.PUMP.block().defaultBlockState(), TestParts.Part.class);
            TestParts.Part b = s.place(3, 1, 2, TestParts.Kind.PUMP.block().defaultBlockState(), TestParts.Part.class);
            a.draw = 400;
            b.draw = 400; // 16,000 FE an atmos tick between them
            s.cycle(c); // forms the zone
            s.cycle(c); // finds what they need
            s.cycle(c);
            h.assertTrue(a.power().isPowered() && b.power().isPowered(), "a part its buffer couldn't pay for");
            int own = AtmosServerConfig.get(AtmosServerConfig.CONTROLLER_DRAW) * DeviceTicks.PERIOD;
            h.assertValueEqual(c.buffer().getMaxEnergyStored(), 16_000 + own, "its buffer's size");

            // Every step here is in one game tick, so both leases still run: it only pays its own draw.
            battery.store.set(0);
            a.draw = 0;
            b.draw = 0;
            c.buffer().set(16_000);
            s.cycle(c);
            h.assertValueEqual(c.buffer().getEnergyStored(), 16_000 - own, "its FE once the parts are off");
            var registries = s.level.registryAccess();
            AreaAirControllerBlockEntity copy = new AreaAirControllerBlockEntity(c.getBlockPos(), c.getBlockState());
            copy.loadWithComponents(c.saveWithoutMetadata(registries), registries);
            h.assertValueEqual(copy.buffer().getEnergyStored(), 16_000 - own, "its FE after a reload");
            battery.store.set(TestParts.BATTERY_FE);
            s.cycle(c);
            h.assertValueEqual(c.buffer().getEnergyStored(), 16_000 - 2 * own, "its FE, over its configured size");
            h.assertValueEqual(
                    battery.store.getEnergyStored(), TestParts.BATTERY_FE, "taken with its buffer over full");
        });
    }
}
