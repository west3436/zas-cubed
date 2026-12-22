package io.github.west3436.zas.gametest;

import com.mojang.authlib.GameProfile;
import io.github.west3436.ss13.testkit.TestPlayers;
import io.github.west3436.zas.ZasMod;
import io.github.west3436.zas.api.atmosphere.ZoneInfo;
import io.github.west3436.zas.api.capability.IInternalSupply;
import io.github.west3436.zas.api.gas.GasMixture;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.gas.StandardAir;
import io.github.west3436.zas.api.life.BreathReason;
import io.github.west3436.zas.api.life.BreathSource;
import io.github.west3436.zas.api.life.Breathability;
import io.github.west3436.zas.api.life.Hazard;
import io.github.west3436.zas.api.life.Protection;
import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.config.BreathingConfig;
import io.github.west3436.zas.hud.AtmosHudPayload;
import io.github.west3436.zas.hud.HudLevels;
import io.github.west3436.zas.life.BreathState;
import io.github.west3436.zas.life.Breathers;
import io.github.west3436.zas.life.BreathingRules;
import io.github.west3436.zas.life.CheckBudget;
import io.github.west3436.zas.life.ClientBreath;
import io.github.west3436.zas.life.Internals;
import io.github.west3436.zas.life.LifeDamage;
import io.github.west3436.zas.life.Respiration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.attachment.AttachmentHolder;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.entity.living.LivingBreatheEvent;
import net.neoforged.neoforge.event.entity.living.LivingDrownEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Internals (LIFE-021, LIFE-028, LIFE-029, LIFE-043 to LIFE-046) with the GameTest tanks of {@link
 * TestLifeSupport}: the test tank item, sealed by the test suit piece, and a zombie's own tank. The
 * content mod's tanks, mask and suit have their own tests there. Each test builds in its own area
 * ({@link Rooms}, areas 270 and up) and runs within one game tick.
 */
@GameTestHolder(ZasMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class InternalsTests {
    private static final ResourceLocation O2 = StandardAir.OXYGEN;
    private static final ResourceLocation N2 = StandardAir.NITROGEN;
    private static final ResourceLocation CO = ResourceLocation.fromNamespaceAndPath("zas", "carbon_monoxide");

    /** 1 mol of O2 in the test tank's 10 L: about 244 kPa. */
    private static final Map<ResourceLocation, Double> FULL = Map.of(O2, 1.0);

    private InternalsTests() {}

    private static final class Lab implements AutoCloseable {
        final Rooms r;
        final GameTestHelper h;
        final List<Entity> entities = new ArrayList<>();

        Lab(GameTestHelper h, int index) {
            this.h = h;
            this.r = new Rooms(h, index);
            r.clear(0, 16);
        }

        /** A sealed 3 × 3 × 3 room from x0 to x0 + 4 holding these moles at 293.15 K. */
        ZoneInfo room(int x0, Map<ResourceLocation, Double> moles) {
            r.shell(x0, x0 + 4);
            r.settle(GasMutations.remove(
                    r.level, r.point(x0 + 2, 2, 2), Map.of(N2, 1e6, O2, 1e6), Rooms.source("internals")));
            r.settle(GasMutations.add(
                    r.level,
                    r.point(x0 + 2, 2, 2),
                    new GasParcel(moles, StandardAir.TEMPERATURE),
                    Rooms.source("internals")));
            return r.zone(x0 + 2, 2, 2);
        }

        /** A survival fake player standing at (x, 1, 2). */
        FakePlayer player(int x) {
            FakePlayer p = FakePlayerFactory.get(r.level, new GameProfile(UUID.randomUUID(), "zas_internals"));
            p.moveTo(Vec3.atBottomCenterOf(r.abs(x, 1, 2)));
            return p;
        }

        Zombie zombie(int x) {
            Zombie z = EntityType.ZOMBIE.create(r.level);
            h.assertTrue(z != null, "couldn't create a zombie");
            z.moveTo(Vec3.atBottomCenterOf(r.abs(x, 1, 2)));
            z.setNoAi(true);
            r.level.addFreshEntity(z);
            entities.add(z);
            return z;
        }

        @Override
        public void close() {
            entities.forEach(Entity::discard);
        }
    }

    private static void close(GameTestHelper h, double actual, double expected, double tolerance, String what) {
        h.assertTrue(
                Math.abs(actual - expected) <= tolerance,
                what + ": expected " + expected + " ± " + tolerance + ", got " + actual);
    }

    private static void seal(FakePlayer p) {
        p.setItemSlot(EquipmentSlot.HEAD, new ItemStack(TestLifeSupport.item()));
    }

    // ---- LIFE-029 -----------------------------------------------------------------------------

    /** The toggle's handler switches the sender's own internals, and refuses a spectator or a dead sender (NFR-011). */
    @GameTest(template = "empty")
    public static void nfr_011_only_a_living_player_toggles_their_own_internals(GameTestHelper h) {
        FakePlayer sender = TestPlayers.hurtable(h.getLevel(), "zas_toggle_sender");
        FakePlayer other = TestPlayers.hurtable(h.getLevel(), "zas_toggle_other");
        // Both could breathe from a tank, so only who sent it decides whose switch moves.
        for (FakePlayer p : new FakePlayer[] {sender, other}) {
            seal(p);
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
        }
        Internals.handleToggle(Internals.TogglePayload.INSTANCE, TestPlayers.sentBy(sender));
        h.assertTrue(Internals.on(sender), "the toggle didn't reach the sender");
        h.assertFalse(Internals.on(other), "the toggle reached another player");

        sender.setGameMode(GameType.SPECTATOR);
        Internals.handleToggle(Internals.TogglePayload.INSTANCE, TestPlayers.sentBy(sender));
        h.assertTrue(Internals.on(sender), "a spectator toggled");

        sender.setGameMode(GameType.SURVIVAL);
        sender.setHealth(0);
        Internals.handleToggle(Internals.TogglePayload.INSTANCE, TestPlayers.sentBy(sender));
        h.assertTrue(Internals.on(sender), "a dead player toggled");
        h.succeed();
    }

    /**
     * Internals are off until toggled, stay as toggled, and are saved with the entity (LIFE-029).
     * Toggled on with nothing to breathe from (no seal, no tank, an empty tank) they stay off, and
     * the status says why. The keybind sends the toggle; Manual checks it.
     */
    @GameTest(template = "empty")
    public static void life_029_internals_toggle_and_persist(GameTestHelper h) {
        try (Lab lab = new Lab(h, 270)) {
            FakePlayer p = lab.player(2);
            h.assertFalse(Internals.on(p), "a new player's internals are on");

            // Nothing to breathe from: the toggle leaves them off, each time for its own reason.
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
            h.assertFalse(Internals.toggle(p), "switched on with no seal");
            seal(p);
            p.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
            h.assertFalse(Internals.toggle(p), "switched on with no tank");
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(Map.of(), 21.3));
            h.assertFalse(Internals.toggle(p), "switched on with an empty tank");
            h.assertFalse(Internals.on(p), "a refused toggle left them on");
            Internals.set(p, true);
            h.assertValueEqual(
                    Internals.status(p).getString(),
                    Component.translatable("message.zas.internals.empty").getString(),
                    "the status of an empty tank switched on");
            Internals.set(p, false);
            h.assertValueEqual(
                    Internals.status(p).getString(),
                    Component.translatable("message.zas.internals.off").getString(),
                    "the status switched off");

            // A tank in hotbar slot 3 delivers: the status names the slot.
            p.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
            p.getInventory().setItem(2, TestLifeSupport.tank(FULL, 21.3));
            h.assertTrue(Internals.toggle(p), "toggling didn't switch them on");
            h.assertValueEqual(
                    Internals.status(p).getString(),
                    Component.translatable(
                                    "message.zas.internals.on",
                                    Component.translatable("message.zas.internals.place.slot", 3))
                            .getString(),
                    "the status from hotbar slot 3");
            h.assertFalse(Internals.toggle(p), "toggling again didn't switch them off");
            h.assertFalse(Internals.on(p), "they didn't stay off");
            h.assertTrue(Internals.toggle(p), "toggling didn't switch them on");
            h.assertTrue(Internals.on(p), "they didn't stay on");
            h.assertFalse(Internals.toggle(p), "toggling again didn't switch them off");
            h.assertFalse(Internals.on(p), "they didn't stay off");

            Zombie z = lab.zombie(2);
            Internals.set(z, true);
            CompoundTag saved = z.saveWithoutId(new CompoundTag());
            Zombie loaded = EntityType.ZOMBIE.create(lab.r.level);
            h.assertTrue(loaded != null, "couldn't create a zombie");
            loaded.load(saved);
            h.assertTrue(Internals.on(loaded), "internals switched on weren't saved");
            loaded.discard();
        }
        h.succeed();
    }

    /** Copying a player on death keeps the switch, which goes through what saves it (LIFE-029). */
    @GameTest(template = "empty")
    public static void life_029_internals_are_kept_through_death(GameTestHelper h) {
        FakePlayer before = TestPlayers.hurtable(h.getLevel(), "zas_switch_before");
        Internals.set(before, true);
        FakePlayer after = TestPlayers.hurtable(h.getLevel(), "zas_switch_after");
        after.copyAttachmentsFrom(before, true);
        h.assertTrue(Internals.on(after), "internals switched on were lost on death");
        h.succeed();
    }

    /**
     * Internals that are on switch off on their own at the next breath check once there is nothing
     * they could breathe from (LIFE-029, as in vg): the tank taken away, the mask taken off, both
     * gone with the armor, or a zombie with neither. A tank that is still there but empty leaves
     * them on, failing (LIFE-046, CLIENT-009), and they breathe from it again once it is refilled.
     */
    @GameTest(template = "empty")
    public static void life_029_internals_switch_off_when_the_source_is_gone(GameTestHelper h) {
        try (Lab lab = new Lab(h, 281)) {
            long now = lab.r.level.getGameTime();
            FakePlayer p = lab.player(2);
            Runnable[] gone = {
                () -> p.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY),
                () -> p.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY),
                () -> {
                    p.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
                    p.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
                }
            };
            String[] cases = {"the tank taken away", "the mask taken off", "both taken off"};
            for (int i = 0; i < gone.length; i++) {
                seal(p);
                p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
                h.assertTrue(Internals.toggle(p), cases[i] + ": toggling didn't switch them on");
                Breathers.checkAt(p, now + 1);
                h.assertTrue(Internals.on(p), cases[i] + ": a check with the tank switched them off");
                h.assertValueEqual(
                        p.getData(Breathers.STATE).verdict().source(),
                        BreathSource.INTERNALS,
                        cases[i] + ": the breath before");

                gone[i].run();
                h.assertValueEqual(
                        HudLevels.internals(p), AtmosHudPayload.INTERNALS_FAILING, cases[i] + ": before the check");
                Breathers.checkAt(p, now + 2);
                h.assertFalse(Internals.on(p), cases[i] + ": still on after the check");
                h.assertValueEqual(
                        p.getData(Breathers.STATE).verdict().source(),
                        BreathSource.ATMOSPHERE,
                        cases[i] + ": the breath after");
                h.assertValueEqual(HudLevels.internals(p), AtmosHudPayload.INTERNALS_OFF, cases[i] + ": the HUD");
                // Gear back on doesn't switch them on again: that takes the key.
                seal(p);
                p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
                Breathers.checkAt(p, now + 3);
                h.assertFalse(Internals.on(p), cases[i] + ": switched on again by the gear alone");
            }

            // An emptied tank is still found: they stay on, failing, and breathe again once it's refilled.
            seal(p);
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
            h.assertTrue(Internals.toggle(p), "toggling didn't switch them on for the empty tank");
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(Map.of(), 21.3));
            Breathers.checkAt(p, now + 4);
            h.assertTrue(Internals.on(p), "an empty tank switched them off");
            h.assertValueEqual(HudLevels.internals(p), AtmosHudPayload.INTERNALS_FAILING, "the HUD with an empty tank");
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
            Breathers.checkAt(p, now + 5);
            h.assertValueEqual(
                    p.getData(Breathers.STATE).verdict().source(),
                    BreathSource.INTERNALS,
                    "the breath once the tank is refilled");

            // A mob too.
            Zombie z = lab.zombie(6);
            Internals.set(z, true);
            Breathers.checkAt(z, now + 1);
            h.assertFalse(Internals.on(z), "a zombie with no seal or tank kept them on");
        }
        h.succeed();
    }

    /**
     * A player who respawns with nothing to breathe from has internals off, before its first
     * check; one who kept its gear keeps them on (LIFE-029).
     */
    @GameTest(template = "empty")
    public static void life_029_a_respawn_without_gear_switches_internals_off(GameTestHelper h) {
        FakePlayer died = TestPlayers.hurtable(h.getLevel(), "zas_respawn_died");
        seal(died);
        died.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
        h.assertTrue(Internals.toggle(died), "toggling didn't switch them on");

        // Gear dropped on death: the copy has the switch on, and the respawn switches it off.
        FakePlayer bare = TestPlayers.hurtable(h.getLevel(), "zas_respawn_bare");
        bare.copyAttachmentsFrom(died, true);
        h.assertTrue(Internals.on(bare), "the switch wasn't kept through death");
        NeoForge.EVENT_BUS.post(new PlayerEvent.PlayerRespawnEvent(bare, false));
        h.assertFalse(Internals.on(bare), "respawned with nothing to breathe from and still on");

        // Gear kept (keepInventory): they stay on.
        FakePlayer kept = TestPlayers.hurtable(h.getLevel(), "zas_respawn_kept");
        kept.copyAttachmentsFrom(died, true);
        seal(kept);
        kept.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
        NeoForge.EVENT_BUS.post(new PlayerEvent.PlayerRespawnEvent(kept, false));
        h.assertTrue(Internals.on(kept), "respawned with its gear and switched off");
        h.succeed();
    }

    /**
     * Switching internals on or off is checked on the entity's next tick, not at its turn in the
     * check interval (LIFE-029, LIFE-007). In a room with no oxygen, a player with an empty meter
     * and a tick to go before its next hit switches on: the hit never lands, and the meter refills.
     * In a vacuum, switching off drains the meter from the next tick. A mob's such check still waits
     * for room under the per-tick cap, a player's doesn't (LIFE-038), and setting the switch to what
     * it was asks for none.
     */
    @GameTest(template = "empty")
    public static void life_029_switching_internals_is_checked_on_the_next_tick(GameTestHelper h) {
        try (Lab lab = new Lab(h, 280)) {
            double atm = StandardAir.PRESSURE * 27_000 / (GasMixture.GAS_CONSTANT * StandardAir.TEMPERATURE);
            lab.room(0, Map.of(N2, atm));
            FakePlayer p = TestPlayers.hurtable(lab.r.level, "zas_life_029_switch");
            p.moveTo(Vec3.atBottomCenterOf(lab.r.abs(2, 1, 2)));
            seal(p);
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
            float full = p.getHealth();
            int air = p.getMaxAirSupply();

            // Internals off: the meter runs out, the first hit lands, and the next is a tick away.
            ticks(p, air + 20 + 19);
            BreathState state = p.getData(Breathers.STATE);
            h.assertValueEqual(state.verdict().reason(), BreathReason.LOW_OXYGEN, "in nitrogen with internals off");
            close(h, p.getHealth(), full - 2, 1e-4, "health after the first hit");
            h.assertValueEqual(p.getAirSupply(), -19, "the meter a tick before the next hit");

            h.assertTrue(Internals.toggle(p), "toggling didn't switch them on");
            ticks(p, 1);
            h.assertValueEqual(
                    state.verdict().source(), BreathSource.INTERNALS, "the breath a tick after switching on");
            h.assertValueEqual(state.verdict().reason(), BreathReason.BREATHABLE, "a tick after switching on");
            close(h, p.getHealth(), full - 2, 1e-4, "health a tick after switching on");
            h.assertValueEqual(p.getAirSupply(), -15, "the meter a tick after switching on");
            ticks(p, 40);
            close(h, p.getHealth(), full - 2, 1e-4, "health 2 s after switching on");
            h.assertValueEqual(p.getAirSupply(), 145, "the meter 2 s after switching on");

            // A vacuum: breathing from the tank, then switched off.
            lab.r.shell(6, 10);
            lab.r.settle(GasMutations.remove(
                    lab.r.level, lab.r.point(8, 2, 2), Map.of(N2, 1e6, O2, 1e6), Rooms.source("internals")));
            FakePlayer v = TestPlayers.hurtable(lab.r.level, "zas_life_029_vacuum");
            v.moveTo(Vec3.atBottomCenterOf(lab.r.abs(8, 1, 2)));
            seal(v);
            v.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
            Internals.set(v, true);
            ticks(v, 1);
            BreathState inVacuum = v.getData(Breathers.STATE);
            h.assertValueEqual(inVacuum.verdict().source(), BreathSource.INTERNALS, "the breath in the vacuum");
            h.assertValueEqual(v.getAirSupply(), air, "the meter on the tank");

            h.assertFalse(Internals.toggle(v), "toggling didn't switch them off");
            ticks(v, 1);
            h.assertValueEqual(
                    inVacuum.verdict().source(), BreathSource.ATMOSPHERE, "the breath a tick after switching off");
            h.assertValueEqual(inVacuum.verdict().reason(), BreathReason.LOW_OXYGEN, "a tick after switching off");
            h.assertValueEqual(v.getAirSupply(), air - 1, "the meter a tick after switching off");

            // The cap: with no room this tick a mob's check waits, and runs when there is room.
            long now = lab.r.level.getGameTime();
            CheckBudget none = new CheckBudget(() -> 0);
            CheckBudget room = new CheckBudget(() -> 10);
            Zombie z = lab.zombie(8);
            BreathState mob = Breathers.checkAt(z, now);
            Internals.set(z, true);
            Breathers.tickAt(z, now, none);
            h.assertTrue(mob.deferred(), "the zombie's check asked for doesn't wait for room under the cap");
            Breathers.tickAt(z, now, room);
            h.assertFalse(mob.deferred(), "the zombie's check still waits once there is room");
            h.assertValueEqual(room.used(now), 1, "checks once there is room");

            // A player's never waits.
            Internals.toggle(v);
            Breathers.tickAt(v, now, none);
            h.assertFalse(inVacuum.deferred(), "the player's check waits for room under the cap");
            h.assertValueEqual(inVacuum.verdict().source(), BreathSource.INTERNALS, "the breath with the cap spent");

            // The switch set to what it already was asks for nothing.
            Internals.set(v, true);
            Breathers.tickAt(v, now, room);
            h.assertValueEqual(room.used(now), 1, "checks after setting the switch to what it was");
        }
        h.succeed();
    }

    // ---- DATA-012 -----------------------------------------------------------------------------

    /** The switch's key in an entity's saved attachments. */
    private static final String SWITCH = "zas:internals";

    /** Reads a switch saved in a player's tag, or a zombie's, on a new one of the same. */
    private static <E extends LivingEntity> E loaded(Supplier<E> make, Tag savedSwitch) {
        CompoundTag saved = make.get().saveWithoutId(new CompoundTag());
        CompoundTag attachments = new CompoundTag();
        attachments.put(SWITCH, savedSwitch);
        saved.put(AttachmentHolder.ATTACHMENTS_NBT_KEY, attachments);
        E loaded = make.get();
        loaded.load(saved);
        return loaded;
    }

    private static CompoundTag savedSwitch(LivingEntity entity) {
        return entity.saveWithoutId(new CompoundTag())
                .getCompound(AttachmentHolder.ATTACHMENTS_NBT_KEY)
                .getCompound(SWITCH);
    }

    /**
     * A switch saved before versions were added is the boolean alone, and reads as the first format,
     * on a player or any other entity. Saved again, it has a version.
     */
    @GameTest(template = "empty")
    public static void data_012_a_switch_saved_with_no_version_reads_as_the_first_format(GameTestHelper h) {
        List<Supplier<LivingEntity>> kinds = List.of(
                () -> TestPlayers.hurtable(h.getLevel(), "zas_old_switch"),
                () -> EntityType.ZOMBIE.create(h.getLevel()));
        for (Supplier<LivingEntity> kind : kinds) {
            for (boolean on : new boolean[] {true, false}) {
                LivingEntity entity = loaded(kind, ByteTag.valueOf(on));
                h.assertValueEqual(Internals.on(entity), on, "the old switch on a " + entity.getType());
                CompoundTag again = savedSwitch(entity);
                h.assertValueEqual(again.getInt("version"), 1, "the version it saves");
                h.assertValueEqual(again.getBoolean("on"), on, "the switch it saves");
            }
        }
        h.succeed();
    }

    /** A switch saved as current reads back, on a player or any other entity. */
    @GameTest(template = "empty")
    public static void data_012_a_switch_saved_as_current_reads_back(GameTestHelper h) {
        List<Supplier<LivingEntity>> kinds = List.of(
                () -> TestPlayers.hurtable(h.getLevel(), "zas_new_switch"),
                () -> EntityType.ZOMBIE.create(h.getLevel()));
        for (Supplier<LivingEntity> kind : kinds) {
            for (boolean on : new boolean[] {true, false}) {
                LivingEntity entity = kind.get();
                Internals.set(entity, on);
                CompoundTag current = savedSwitch(entity);
                h.assertValueEqual(current.getInt("version"), 1, "the version it saves");
                LivingEntity back = loaded(kind, current);
                h.assertValueEqual(Internals.on(back), on, "the switch on a " + entity.getType());
            }
        }
        h.succeed();
    }

    // ---- LIFE-021 -----------------------------------------------------------------------------

    /**
     * Internals work only with sealed breathing (LIFE-021): with a full tank in the offhand and
     * internals on, a player with nothing on its head breathes the air around it; with the sealed
     * test piece on its head, it breathes the tank's O2 at the distribution pressure, and its verdict
     * says so.
     */
    @GameTest(template = "empty")
    public static void life_021_internals_need_a_seal(GameTestHelper h) {
        try (Lab lab = new Lab(h, 271)) {
            FakePlayer p = lab.player(2);
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
            Internals.set(p, true);
            Breathability open = BreathingRules.assess(p).verdict();
            h.assertValueEqual(open.source(), BreathSource.ATMOSPHERE, "the unsealed player's breath");
            h.assertTrue(Internals.active(p) == null, "internals work without a seal");

            seal(p);
            Internals.Active active = Internals.active(p);
            h.assertTrue(active != null, "internals don't work with a seal");
            BreathingRules.Assessment a = BreathingRules.assess(p);
            h.assertValueEqual(a.verdict().source(), BreathSource.INTERNALS, "the sealed player's breath");
            h.assertValueEqual(a.verdict().reason(), BreathReason.BREATHABLE, "the sealed player's verdict");
            h.assertTrue(a.verdict().protection().contains(Protection.SEALED_BREATHING), "no SEALED_BREATHING");
            GasMixture breath = a.verdict().breath().orElseThrow();
            close(h, breath.pressure(), 21.3, 1e-9, "the breath's pressure (LIFE-044)");
            close(h, breath.partialPressure(O2), 21.3, 1e-9, "the breath's O2");

            Internals.set(p, false);
            h.assertValueEqual(BreathingRules.assess(p).verdict().source(), BreathSource.ATMOSPHERE, "internals off");
        }
        h.succeed();
    }

    // ---- LIFE-028 -----------------------------------------------------------------------------

    /**
     * Internals draw from the first tank found (LIFE-028): an armor slot's (a suit's tank slot),
     * then the offhand, then the hotbar from left to right, then the entity's own; a mob's main hand
     * stands in for the hotbar. The first one found counts even if it can't deliver, and then the
     * entity breathes the air (LIFE-046).
     */
    @GameTest(template = "empty")
    public static void life_028_the_first_tank_found(GameTestHelper h) {
        try (Lab lab = new Lab(h, 272)) {
            FakePlayer p = lab.player(2);
            seal(p);
            p.setItemSlot(EquipmentSlot.CHEST, TestLifeSupport.tank(FULL, 30));
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 40));
            p.getInventory().setItem(0, TestLifeSupport.tank(FULL, 50));
            p.getInventory().setItem(4, TestLifeSupport.tank(FULL, 60));
            p.getInventory().setItem(9, TestLifeSupport.tank(FULL, 70)); // not the hotbar
            double[] expected = {30, 40, 50, 60};
            Runnable[] remove = {
                () -> p.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY),
                () -> p.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY),
                () -> p.getInventory().setItem(0, ItemStack.EMPTY),
                () -> p.getInventory().setItem(4, ItemStack.EMPTY)
            };
            for (int i = 0; i < expected.length; i++) {
                Optional<IInternalSupply> found = Internals.find(p);
                h.assertTrue(found.isPresent(), "no tank found, step " + i);
                close(h, found.get().distributionPressure(), expected[i], 0, "the tank found, step " + i);
                remove[i].run();
            }
            h.assertTrue(Internals.find(p).isEmpty(), "a tank outside the hotbar was found");

            // An empty tank found first stops the search, and the player breathes the air.
            Internals.set(p, true);
            p.setItemSlot(EquipmentSlot.CHEST, TestLifeSupport.tank(Map.of(), 21.3));
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
            h.assertTrue(Internals.active(p) == null, "internals passed over the empty tank found first");
            h.assertValueEqual(
                    BreathingRules.assess(p).verdict().source(), BreathSource.ATMOSPHERE, "behind an empty tank");

            // A mob: its own tank last, after its main hand.
            Zombie z = lab.zombie(4);
            z.addTag(TestLifeSupport.ENTITY_TAG);
            z.addTag(TestLifeSupport.OWN_TANK_TAG);
            close(h, Internals.find(z).orElseThrow().distributionPressure(), 21.3, 0, "the zombie's own tank");
            z.setItemInHand(InteractionHand.MAIN_HAND, TestLifeSupport.tank(FULL, 45));
            close(h, Internals.find(z).orElseThrow().distributionPressure(), 45, 0, "the zombie's main hand");
        }
        h.succeed();
    }

    // ---- API-022: a supply with a switch of its own --------------------------------------------

    /**
     * A supply that is always on needs no internals switch (API-022), as another mod's breathing set
     * with a switch of its own doesn't. With the player's switch off, a sealed player breathes from
     * it: the verdict, the HUD's indicator and tank reading, and the action bar's status say so, and
     * a breath check draws from it. It still needs the seal, and when it can't deliver the player
     * breathes the air with the indicator off. A switched tank found first is passed over while the
     * switch is off, and used when it is on; if that one can't deliver, the always-on one is.
     * A supply an item gives through {@link IInternalSupply#ITEM} is treated the same.
     */
    @GameTest(template = "empty")
    public static void api_022_an_always_on_supply_needs_no_switch(GameTestHelper h) {
        try (Lab lab = new Lab(h, 279)) {
            FakePlayer p = lab.player(10); // in the open air
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.alwaysOnTank(FULL, 21.3));
            h.assertFalse(Internals.on(p), "the switch starts on");
            h.assertTrue(Internals.active(p) == null, "an always-on supply works without a seal");
            h.assertValueEqual(HudLevels.internals(p), AtmosHudPayload.INTERNALS_OFF, "unsealed: the indicator");

            seal(p);
            Internals.Active active = Internals.active(p);
            h.assertTrue(active != null, "an always-on supply waits for the switch");
            Breathability v = BreathingRules.assess(p).verdict();
            h.assertValueEqual(v.source(), BreathSource.INTERNALS, "the breath's source");
            h.assertValueEqual(v.reason(), BreathReason.BREATHABLE, "the verdict");
            h.assertTrue(v.protection().contains(Protection.SEALED_BREATHING), "no SEALED_BREATHING");
            close(h, v.breath().orElseThrow().partialPressure(O2), 21.3, 1e-9, "the breath's O2");
            h.assertValueEqual(HudLevels.internals(p), AtmosHudPayload.INTERNALS_ON, "the indicator");
            double fullKpa = GasMixture.GAS_CONSTANT * StandardAir.TEMPERATURE / TestLifeSupport.TANK_VOLUME;
            close(h, HudLevels.tankPressure(p), fullKpa, 0.01, "the tank reading");
            h.assertValueEqual(
                    Internals.status(p).getString(),
                    Component.translatable(
                                    "message.zas.internals.on",
                                    Component.translatable("message.zas.internals.place.offhand"))
                            .getString(),
                    "the status");

            // A breath check draws from it, 2 s' worth each 2 s.
            long t = lab.r.level.getGameTime();
            Breathers.checkAt(p, t);
            Breathers.checkAt(p, t + 40);
            double drawn = 1 - TestLifeSupport.contents(p.getOffhandItem()).totalMoles();
            close(h, drawn, 2 * Internals.drawRate(21.3, StandardAir.TEMPERATURE), 1e-9, "the moles drawn in 2 s");

            // It can't deliver: the air, and off rather than failing, as nothing is switched on.
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.alwaysOnTank(Map.of(), 21.3));
            h.assertTrue(Internals.active(p) == null, "an empty always-on supply delivered");
            h.assertValueEqual(
                    BreathingRules.assess(p).verdict().source(), BreathSource.ATMOSPHERE, "behind an empty one");
            h.assertValueEqual(HudLevels.internals(p), AtmosHudPayload.INTERNALS_OFF, "empty: the indicator");

            // With a switched tank found first: passed over while the switch is off, used when it is on.
            p.setItemSlot(EquipmentSlot.CHEST, TestLifeSupport.tank(FULL, 30));
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.alwaysOnTank(FULL, 40));
            close(h, Internals.active(p).supply().distributionPressure(), 40, 0, "switch off");
            close(h, HudLevels.tankPressure(p), fullKpa, 0.01, "switch off: the tank reading");
            Internals.set(p, true);
            close(h, Internals.active(p).supply().distributionPressure(), 30, 0, "switch on");
            // The switched tank can't deliver: the always-on one does, where a switched one wouldn't (LIFE-046).
            p.setItemSlot(EquipmentSlot.CHEST, TestLifeSupport.tank(Map.of(), 30));
            close(h, Internals.active(p).supply().distributionPressure(), 40, 0, "behind an empty switched tank");
            h.assertValueEqual(HudLevels.internals(p), AtmosHudPayload.INTERNALS_ON, "behind an empty switched tank");

            // An item that only holds gas (IInternalSupply.ITEM) is treated the same: always on, it
            // supplies with the switch off; not always on, it waits for the switch.
            Internals.set(p, false);
            p.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
            p.setItemInHand(
                    InteractionHand.OFF_HAND, TestLifeSupport.marked(TestLifeSupport.gasHolder(FULL, 50), "Always"));
            Internals.Active held = Internals.active(p);
            h.assertTrue(held != null, "an always-on item supply waits for the switch");
            close(h, held.supply().distributionPressure(), 50, 0, "an always-on item supply");
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.gasHolder(FULL, 50));
            h.assertTrue(Internals.active(p) == null, "an item supply that isn't always on needs no switch");
            Internals.set(p, true);
            close(h, Internals.active(p).supply().distributionPressure(), 50, 0, "an item supply, switched on");
        }
        h.succeed();
    }

    // ---- LIFE-043 -----------------------------------------------------------------------------

    /**
     * Internals draw P_dist × 0.0625 L / (R · T) each second (LIFE-043), whatever the cadence: one
     * hour's draw at once is 1,800 checks' worth, and checks 2 s apart draw 2 s each. At the O2
     * tank's default 21.3 kPa, its 17.5 mol last about 9 hours, as in vg.
     */
    @GameTest(template = "empty")
    public static void life_043_draw_rate(GameTestHelper h) {
        try (Lab lab = new Lab(h, 273)) {
            double rate = 21.3 * 0.0625 / (GasMixture.GAS_CONSTANT * StandardAir.TEMPERATURE);
            close(h, Internals.drawRate(21.3, StandardAir.TEMPERATURE), rate, 1e-15, "the rate");
            close(h, Internals.drawRate(0, StandardAir.TEMPERATURE), 0, 0, "the rate at 0 kPa");
            // 70 L of O2 down from 17.5 mol to the 21.3 kPa it must keep.
            double floor = 21.3 * 70 / (GasMixture.GAS_CONSTANT * StandardAir.TEMPERATURE);
            double hours = (17.5 - floor) / rate / 3600;
            h.assertTrue(hours > 8.5 && hours < 9.5, "an O2 tank lasts " + hours + " h");

            FakePlayer p = lab.player(2); // in the open air: the exhale goes nowhere
            seal(p);
            ItemStack once = TestLifeSupport.tank(Map.of(O2, 5.0), 21.3);
            GasParcel hour = Internals.breathe(lab.r.level, p, supply(once), 3600);
            close(h, 5 - TestLifeSupport.contents(once).totalMoles(), rate * 3600, 1e-12, "an hour's draw");
            close(h, hour.totalMoles(), rate * 3600, 1e-12, "an hour's exhale");

            // Through the checks: internals on, three checks 2 s apart draw 4 s.
            ItemStack tank = TestLifeSupport.tank(FULL, 21.3);
            p.setItemInHand(InteractionHand.OFF_HAND, tank);
            Internals.set(p, true);
            long t0 = lab.r.level.getGameTime();
            for (int k = 0; k < 3; k++) {
                Breathers.checkAt(p, t0 + 40L * k);
            }
            ItemStack held = p.getItemInHand(InteractionHand.OFF_HAND);
            close(h, 1 - TestLifeSupport.contents(held).totalMoles(), rate * 4, 1e-12, "three checks' draw");
            h.assertValueEqual(
                    Breathers.verdict(p).source(), BreathSource.INTERNALS, "the verdict while breathing a tank");
        }
        h.succeed();
    }

    private static IInternalSupply supply(ItemStack tank) {
        return tank.getCapability(io.github.west3436.zas.api.capability.ILifeSupport.ITEM)
                .internalSupply()
                .orElseThrow();
    }

    // ---- LIFE-045 -----------------------------------------------------------------------------

    /**
     * The gas internals draw is exhaled into the zone around the breather, after respiration
     * (LIFE-045): in a room of N2, a player breathing an O2 tank for 60 s puts the O2 drawn into the
     * zone, the 60 s of respiration's O2 turned into CO2, and the zone gains exactly what the tank
     * lost.
     */
    @GameTest(template = "empty")
    public static void life_045_exhaled_gas(GameTestHelper h) {
        try (Lab lab = new Lab(h, 274)) {
            ZoneInfo before = lab.room(0, Map.of(N2, 1000.0));
            FakePlayer p = lab.player(2);
            seal(p);
            ItemStack tank = TestLifeSupport.tank(FULL, 21.3);
            double drawn = Internals.drawRate(21.3, StandardAir.TEMPERATURE) * 60;
            double used = Math.min(drawn, BreathingConfig.respirationMolesPerSecond() * 60);
            GasParcel out = Internals.breathe(lab.r.level, p, supply(tank), 60);
            close(h, out.moles(O2), drawn - used, 1e-12, "the O2 exhaled");
            close(h, out.moles(Respiration.CARBON_DIOXIDE), used, 1e-12, "the CO2 exhaled");
            lab.r.ticks(2);
            ZoneInfo after = lab.r.zone(2, 2, 2);
            h.assertValueEqual(after.id(), before.id(), "the zone");
            close(h, after.mixture().moles(O2), drawn - used, 1e-12, "the zone's O2");
            close(h, after.mixture().moles(Respiration.CARBON_DIOXIDE), used, 1e-12, "the zone's CO2");
            close(
                    h,
                    after.mixture().totalMoles() - before.mixture().totalMoles(),
                    1 - TestLifeSupport.contents(tank).totalMoles(),
                    1e-9,
                    "the zone's gain against the tank's loss");
        }
        h.succeed();
    }

    // ---- LIFE-046 -----------------------------------------------------------------------------

    /**
     * When the tank can't deliver its distribution pressure, the wearer breathes the environment
     * (LIFE-046): a tank set above its own pressure, an emptied tank and one set to 0 kPa each leave
     * a sealed player in the open air breathing it, and in a CO room, breathing the CO. With a full
     * tank, the CO room's toxic gas doesn't reach it.
     */
    @GameTest(template = "empty")
    public static void life_046_empty_tank_fallback(GameTestHelper h) {
        try (Lab lab = new Lab(h, 275)) {
            FakePlayer p = lab.player(10); // in the open air
            seal(p);
            Internals.set(p, true);
            for (ItemStack tank : List.of(
                    TestLifeSupport.tank(FULL, 300), // the tank holds about 244 kPa
                    TestLifeSupport.tank(Map.of(O2, 0.05), 21.3),
                    TestLifeSupport.tank(Map.of(), 21.3),
                    TestLifeSupport.tank(FULL, 0))) {
                p.setItemInHand(InteractionHand.OFF_HAND, tank);
                Breathability v = BreathingRules.assess(p).verdict();
                h.assertValueEqual(v.source(), BreathSource.ATMOSPHERE, "the fallback source");
                h.assertValueEqual(v.reason(), BreathReason.BREATHABLE, "the fallback in air");
            }

            // A room of air with 1 kPa of CO, which is toxic.
            double air = StandardAir.PRESSURE * 27_000 / (GasMixture.GAS_CONSTANT * StandardAir.TEMPERATURE);
            double co = 1.0 * 27_000 / (GasMixture.GAS_CONSTANT * StandardAir.TEMPERATURE);
            lab.room(0, Map.of(N2, air * 0.79, O2, air * 0.21, CO, co));
            FakePlayer in = lab.player(2);
            in.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.CARVED_PUMPKIN)); // seals, and doesn't filter
            Internals.set(in, true);
            in.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
            Breathability safe = BreathingRules.assess(in).verdict();
            h.assertValueEqual(safe.source(), BreathSource.INTERNALS, "in the CO room with a full tank");
            h.assertFalse(safe.hazards().contains(Hazard.TOXIC_GAS), "the CO reached the tank's breath");
            in.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(Map.of(), 21.3));
            Breathability dry = BreathingRules.assess(in).verdict();
            h.assertValueEqual(dry.source(), BreathSource.ATMOSPHERE, "in the CO room with an empty tank");
            h.assertTrue(dry.hazards().contains(Hazard.TOXIC_GAS), "the CO room isn't toxic");
        }
        h.succeed();
    }

    // ---- LIFE-047 -----------------------------------------------------------------------------

    /** A hurtable player under water in a room of air, its head at area (2, 2, 2). */
    private static FakePlayer submerged(Lab lab, String name) {
        double air = StandardAir.PRESSURE * 27_000 / (GasMixture.GAS_CONSTANT * StandardAir.TEMPERATURE);
        lab.room(0, Map.of(N2, air * 0.79, O2, air * 0.21));
        lab.r.set(2, 1, 2, Blocks.WATER.defaultBlockState());
        lab.r.set(2, 2, 2, Blocks.WATER.defaultBlockState());
        FakePlayer p = TestPlayers.hurtable(lab.r.level, name);
        p.moveTo(Vec3.atBottomCenterOf(lab.r.abs(2, 1, 2)));
        return p;
    }

    private static void ticks(LivingEntity e, int n) {
        for (int i = 0; i < n; i++) {
            e.baseTick();
        }
    }

    /**
     * Internals that are on and supplied keep a player under water from drowning (LIFE-047). Its air
     * and health hold for as long as it would take to drown, its meter refills, and it breathes and
     * draws from its tank. With internals off, without the seal or without a tank, it drowns again.
     * With Water Breathing it keeps vanilla's verdict and its tank isn't used.
     */
    @GameTest(template = "empty")
    public static void life_047_internals_keep_a_submerged_player_from_drowning(GameTestHelper h) {
        try (Lab lab = new Lab(h, 276)) {
            FakePlayer p = submerged(lab, "zas_life_047");
            seal(p);
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
            Internals.set(p, true);
            float full = p.getHealth();
            int air = p.getMaxAirSupply();

            ticks(p, air + 20);
            BreathState state = p.getData(Breathers.STATE);
            h.assertValueEqual(state.verdict().reason(), BreathReason.BREATHABLE, "with internals on");
            h.assertValueEqual(state.verdict().source(), BreathSource.INTERNALS, "the breath with internals on");
            h.assertTrue(state.verdict().protection().contains(Protection.SEALED_BREATHING), "no SEALED_BREATHING");
            h.assertValueEqual(p.getAirSupply(), air, "air after it would have drowned");
            h.assertValueEqual(p.getHealth(), full, "health after it would have drowned");

            p.setAirSupply(100);
            ticks(p, 10);
            h.assertValueEqual(p.getAirSupply(), 140, "the meter refills at the vanilla rate");

            // Checks run on the interval, not every tick, though its eyes are in a fluid.
            int interval = BreathingConfig.checkIntervalTicks();
            long t0 = lab.r.level.getGameTime() + interval;
            t0 += Math.floorMod(-(t0 + p.getId()), interval);
            Breathers.checkAt(p, t0);
            Breathers.tickAt(p, t0 + 1);
            h.assertValueEqual(state.lastCheck(), t0, "the last check");

            // It draws from the tank.
            double rate = Internals.drawRate(21.3, StandardAir.TEMPERATURE);
            double before = TestLifeSupport.contents(p.getItemInHand(InteractionHand.OFF_HAND))
                    .totalMoles();
            Breathers.checkAt(p, t0 + interval);
            double after = TestLifeSupport.contents(p.getItemInHand(InteractionHand.OFF_HAND))
                    .totalMoles();
            close(h, before - after, rate * interval / 20.0, 1e-12, "a check's draw");

            // With Water Breathing, vanilla's verdict, and the tank isn't used.
            p.addEffect(new MobEffectInstance(MobEffects.WATER_BREATHING, 200));
            Breathers.checkAt(p, t0 + 2L * interval);
            h.assertValueEqual(state.verdict().reason(), BreathReason.FLUID_BREATHING, "with Water Breathing");
            close(
                    h,
                    TestLifeSupport.contents(p.getItemInHand(InteractionHand.OFF_HAND))
                            .totalMoles(),
                    after,
                    0,
                    "the tank with Water Breathing");
            p.removeAllEffects();

            // Internals off, no seal or no tank: it drowns.
            Runnable[] without = {
                () -> Internals.set(p, false),
                () -> {
                    Internals.set(p, true);
                    p.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
                },
                () -> {
                    // The check before switched them off with the seal gone (LIFE-029).
                    Internals.set(p, true);
                    seal(p);
                    p.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
                }
            };
            String[] cases = {"internals off", "no seal", "no tank"};
            for (int i = 0; i < without.length; i++) {
                without[i].run();
                Breathers.checkAt(p, t0 + (3L + i) * interval);
                h.assertValueEqual(state.verdict().reason(), BreathReason.DROWNING, cases[i]);
                h.assertValueEqual(state.verdict().source(), BreathSource.FLUID, cases[i] + ": the source");
                int was = p.getAirSupply();
                ticks(p, 1);
                h.assertValueEqual(p.getAirSupply(), was - 1, cases[i] + ": air");
            }
        }
        h.succeed();
    }

    /** A tank short of O2 under water is hypoxia, not drowning, as a tank short of O2 is on land (LIFE-047). */
    @GameTest(template = "empty")
    public static void life_047_a_tank_short_of_o2_underwater_is_hypoxia(GameTestHelper h) {
        try (Lab lab = new Lab(h, 277)) {
            FakePlayer p = submerged(lab, "zas_life_047_n2");
            seal(p);
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(Map.of(N2, 1.0), 21.3));
            Internals.set(p, true);
            float full = p.getHealth();
            int air = p.getMaxAirSupply();
            ticks(p, 1);
            BreathState state = p.getData(Breathers.STATE);
            h.assertValueEqual(state.verdict().reason(), BreathReason.LOW_OXYGEN, "breathing N2");
            h.assertValueEqual(state.verdict().source(), BreathSource.INTERNALS, "the breath");
            h.assertValueEqual(p.getAirSupply(), air - 1, "the meter drains");
            ticks(p, air - 1 + 20);
            close(h, p.getHealth(), full - 2, 1e-4, "health once the meter has run out");
            h.assertTrue(p.getLastDamageSource().is(LifeDamage.HYPOXIA), "the damage type");
        }
        h.succeed();
    }

    /**
     * The client follows the server under water (LIFE-047): while the state synced says the player
     * breathes its tank, its eyes in water don't start vanilla's drowning, and the verdict stays the
     * tank's; while that tank is short of O2, the air drains as on land and drowning stays cancelled.
     */
    @GameTest(template = "empty")
    public static void life_047_the_client_breathes_from_its_tank_underwater(GameTestHelper h) {
        try (Lab lab = new Lab(h, 278)) {
            FakePlayer p = submerged(lab, "zas_life_047_client");
            seal(p);
            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(FULL, 21.3));
            Internals.set(p, true);
            ticks(p, 1);
            BreathState state = p.getData(Breathers.STATE);
            ClientBreath client = new ClientBreath();
            client.accept(state.syncState());
            LivingBreatheEvent breathing = new LivingBreatheEvent(p, false, 1, 4);
            h.assertTrue(client.breathe(breathing, true), "the client left the breath to vanilla");
            h.assertTrue(breathing.canBreathe(), "the client's player can't breathe from its tank");
            Breathability verdict = client.verdict(p);
            h.assertValueEqual(verdict.source(), BreathSource.INTERNALS, "the client's verdict under water");
            h.assertValueEqual(verdict.reason(), BreathReason.BREATHABLE, "the client's reason under water");

            p.setItemInHand(InteractionHand.OFF_HAND, TestLifeSupport.tank(Map.of(N2, 1.0), 21.3));
            Breathers.checkAt(p, lab.r.level.getGameTime() + 40);
            client.accept(state.syncState());
            LivingBreatheEvent choking = new LivingBreatheEvent(p, false, 1, 4);
            h.assertTrue(client.breathe(choking, true), "the client left a bad tank to vanilla");
            h.assertFalse(choking.canBreathe(), "the client's player breathes a tank of N2");
            h.assertValueEqual(choking.getConsumeAirAmount(), 1, "the client's drain");
            p.setAirSupply(-20);
            LivingDrownEvent drowning = new LivingDrownEvent(p);
            client.drown(drowning, true);
            h.assertTrue(drowning.isCanceled(), "the client's player drowns while short of O2 from its tank");
        }
        h.succeed();
    }
}
