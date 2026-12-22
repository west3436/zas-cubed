package io.github.west3436.zas.atmos.gametest;

import io.github.west3436.ss13.testkit.SoundLog;
import io.github.west3436.ss13.testkit.TestPlayers;
import io.github.west3436.zas.api.atmosphere.ZoneId;
import io.github.west3436.zas.api.fire.Fires;
import io.github.west3436.zas.api.fire.Ignition;
import io.github.west3436.zas.api.gas.GasMixture;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.gas.StandardAir;
import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.github.west3436.zas.atmos.particle.GasJet;
import io.github.west3436.zas.atmos.particle.GasJetKind;
import io.github.west3436.zas.atmos.particle.GasJets;
import io.github.west3436.zas.atmos.registry.AtmosItems;
import io.github.west3436.zas.atmos.registry.AtmosSounds;
import io.github.west3436.zas.atmos.tool.FireExtinguisherItem;
import io.github.west3436.zas.config.FireConfig;
import io.github.west3436.zas.engine.scheduler.HotspotSettings;
import java.util.List;
import java.util.Map;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * The fire extinguisher (CONT-037). Each test builds on a stone floor in its own site, places a
 * survival test player holding an extinguisher and aims it, then uses it as a held right click does:
 * {@code use} starts the use and each of the item's use ticks is called as the player's tick would.
 * Everything happens within one game tick, so no fire ticks in between.
 */
@GameTestHolder(ZasAtmosMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ExtinguisherTests {
    private static final String BATCH = "zas_atmos_extinguisher";
    private static final BlockState FIRE = Blocks.FIRE.defaultBlockState();
    private static final ResourceLocation GAS_FIRE = ResourceLocation.fromNamespaceAndPath("zas", "gas_fire");
    private static final ResourceLocation H2 = ResourceLocation.fromNamespaceAndPath("zas", "hydrogen");
    private static final ResourceLocation CO2 = ResourceLocation.fromNamespaceAndPath("zas", "carbon_dioxide");
    private static final ResourceLocation H2O = ResourceLocation.fromNamespaceAndPath("zas", "water_vapor");
    private static final ResourceLocation N2 = StandardAir.NITROGEN;
    private static final ResourceLocation O2 = StandardAir.OXYGEN;

    private ExtinguisherTests() {}

    /** Clears the site and lays a stone floor at y = 0 under all of it. */
    private static void floor(Site s) {
        s.clear();
        for (int x = 0; x <= 16; x++) {
            for (int z = 0; z <= 6; z++) {
                s.set(x, 0, z, Site.STONE);
            }
        }
    }

    /** A test player standing in cell (x, 1, z), holding a full extinguisher and aiming at {@code target}. */
    private static FakePlayer holder(Site s, String name, int x, int z, Vec3 target) {
        FakePlayer p = TestPlayers.hurtable(s.level, name);
        p.moveTo(Vec3.atBottomCenterOf(s.abs(x, 1, z)));
        p.lookAt(EntityAnchorArgument.Anchor.EYES, target);
        p.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(AtmosItems.FIRE_EXTINGUISHER.get()));
        return p;
    }

    /** One spray tick of the player's current use. */
    private static void sprayTick(FakePlayer p) {
        p.getUseItem().onUseTick(p.level(), p, p.getUseItemRemainingTicks());
    }

    private static boolean fire(Site s, int x, int y, int z) {
        return s.level.getBlockState(s.abs(x, y, z)).is(Blocks.FIRE);
    }

    /**
     * Held use sprays: the first spray puts out a fire on the floor 3 blocks in front of the player
     * it is aimed at, and uses one charge, while a fire in the same line 7 blocks out, beyond the
     * 5-block reach, keeps burning. In a second lane a glass wall 2 blocks out stops the spray
     * before a fire 4 blocks out.
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_037_extinguisher_puts_out_fire_it_is_aimed_at(GameTestHelper h) {
        Site s = new Site(h, 70);
        try {
            floor(s);
            s.set(4, 1, 2, FIRE);
            s.set(8, 1, 2, FIRE);
            for (int y = 1; y <= 4; y++) {
                for (int z = 4; z <= 6; z++) {
                    s.set(3, y, z, Blocks.GLASS.defaultBlockState());
                }
            }
            s.set(5, 1, 5, FIRE);
            h.assertTrue(fire(s, 4, 1, 2) && fire(s, 8, 1, 2) && fire(s, 5, 1, 5), "the fires didn't light");

            FakePlayer p = holder(s, "zas_cont_037", 1, 2, Vec3.atBottomCenterOf(s.abs(4, 1, 2)));
            ItemStack stack = p.getMainHandItem();
            h.assertValueEqual(
                    FireExtinguisherItem.charges(stack), FireExtinguisherItem.CHARGES, "a new one's charges");
            InteractionResultHolder<ItemStack> result = stack.use(s.level, p, InteractionHand.MAIN_HAND);
            h.assertTrue(result.getResult().consumesAction(), "use didn't start a spray: " + result.getResult());
            h.assertTrue(p.isUsingItem(), "the player isn't using the extinguisher");
            sprayTick(p);
            h.assertFalse(fire(s, 4, 1, 2), "the fire it was aimed at still burns");
            h.assertTrue(fire(s, 8, 1, 2), "the fire beyond its reach went out");
            h.assertValueEqual(
                    FireExtinguisherItem.charges(stack), FireExtinguisherItem.CHARGES - 1, "charges after a spray");

            FakePlayer behind = holder(s, "zas_cont_037_wall", 1, 5, Vec3.atBottomCenterOf(s.abs(5, 1, 5)));
            behind.getMainHandItem().use(s.level, behind, InteractionHand.MAIN_HAND);
            sprayTick(behind);
            h.assertTrue(fire(s, 5, 1, 5), "the spray went through the glass");
            h.succeed();
        } finally {
            s.clear();
        }
    }

    /**
     * Aimed straight at a one-block stone wall 2.5 blocks from the eye, level and due east, the spray
     * stops at the wall: a fire on the floor right behind it keeps burning. The look is exact, so the
     * line meets the wall's face at a sample point, which is the case where a box around the wall's
     * own cell would reach behind it.
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_037_extinguisher_stops_at_a_wall(GameTestHelper h) {
        Site s = new Site(h, 73);
        try {
            floor(s);
            for (int y = 1; y <= 4; y++) {
                for (int z = 0; z <= 6; z++) {
                    s.set(4, y, z, Site.STONE);
                }
            }
            s.set(5, 1, 2, FIRE);
            h.assertTrue(fire(s, 5, 1, 2), "the fire didn't light");

            // Due east and level, set as angles so the look is exactly +x.
            FakePlayer p = holder(s, "zas_cont_037_wall_hit", 1, 2, Vec3.ZERO);
            p.setYRot(-90);
            p.setXRot(0);
            ItemStack stack = p.getMainHandItem();
            stack.use(s.level, p, InteractionHand.MAIN_HAND);
            h.assertTrue(p.isUsingItem(), "the player isn't using the extinguisher");
            sprayTick(p);
            h.assertValueEqual(
                    FireExtinguisherItem.charges(stack), FireExtinguisherItem.CHARGES - 1, "charges after a spray");
            h.assertTrue(fire(s, 5, 1, 2), "the spray reached the fire behind the wall");
            h.succeed();
        } finally {
            s.clear();
        }
    }

    /**
     * A gas fire: in a sealed 3 × 3 × 3 room of 10 % hydrogen in air, an ignition in the middle
     * air cell lights a {@code zas:gas_fire} there, a hotspot. One spray at it from inside the room
     * removes the block at once, and the engine drops the hotspot with the next atmos tick, so the
     * zone no longer burns. Spread is off, so the fire stays in the one cell until the spray.
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_037_extinguisher_puts_out_a_gas_fire_hotspot(GameTestHelper h) {
        Site s = new Site(h, 74);
        FireConfig.overrideHotspotsForTest(new HotspotSettings(0));
        try {
            s.clear();
            s.room(0, 4);
            Vec3 at = s.point(2, 2, 2);
            Map<ResourceLocation, Double> everything = Map.of(N2, 1e6, O2, 1e6, H2, 1e6, CO2, 1e6, H2O, 1e6);
            s.settle(GasMutations.remove(s.level, at, everything, Site.SOURCE));
            double perKpa = s.zone(2, 2, 2).volume() / (GasMixture.GAS_CONSTANT * StandardAir.TEMPERATURE);
            double atm = StandardAir.PRESSURE;
            Map<ResourceLocation, Double> moles =
                    Map.of(H2, 0.10 * atm * perKpa, N2, 0.90 * 0.79 * atm * perKpa, O2, 0.90 * 0.21 * atm * perKpa);
            s.settle(GasMutations.add(s.level, at, new GasParcel(moles, StandardAir.TEMPERATURE), Site.SOURCE));
            ZoneId zone = s.zone(2, 2, 2).id();

            BlockPos middle = s.abs(2, 2, 2);
            Ignition lit = s.settle(Fires.ignite(s.level, middle, Site.SOURCE));
            h.assertTrue(lit.burning(), "the room didn't light: " + lit.outcome());
            h.assertValueEqual(lit.hotspot().orElse(null), middle, "the hotspot");
            h.assertTrue(gasFire(s, middle), "no gas fire block at the hotspot");
            s.tick(); // the hotspot table is published with the atmos tick after the one that lit it
            h.assertTrue(gasFire(s, middle), "the gas fire went out by itself");
            h.assertTrue(Fires.isHotspot(s.level, middle), "the fire isn't a hotspot");

            FakePlayer p = holder(s, "zas_cont_037_gas", 1, 2, Vec3.atCenterOf(middle));
            p.getMainHandItem().use(s.level, p, InteractionHand.MAIN_HAND);
            h.assertTrue(p.isUsingItem(), "the player isn't using the extinguisher");
            sprayTick(p);
            h.assertFalse(gasFire(s, middle), "the gas fire block stayed");
            h.assertTrue(Fires.isBurning(s.level, zone), "the hotspot went before an atmos tick");
            s.tick();
            h.assertFalse(Fires.isHotspot(s.level, middle), "still a hotspot after the atmos tick");
            h.assertFalse(Fires.isBurning(s.level, zone), "the zone still burns after the atmos tick");
            s.settle(GasMutations.remove(s.level, at, everything, Site.SOURCE));
            h.succeed();
        } finally {
            FireConfig.overrideHotspotsForTest(null);
            s.clear();
        }
    }

    private static boolean gasFire(Site s, BlockPos pos) {
        return GAS_FIRE.equals(
                BuiltInRegistries.BLOCK.getKey(s.level.getBlockState(pos).getBlock()));
    }

    /**
     * It sprays every 4 ticks of a held use, a charge each; when the last charge is gone the use
     * stops with the next spray, and using it again does nothing.
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_037_extinguisher_runs_dry(GameTestHelper h) {
        Site s = new Site(h, 71);
        try {
            floor(s);
            FakePlayer p = holder(s, "zas_cont_037_dry", 1, 2, Vec3.atCenterOf(s.abs(6, 2, 2)));
            ItemStack stack = p.getMainHandItem();
            FireExtinguisherItem.setCharges(stack, 2);
            stack.use(s.level, p, InteractionHand.MAIN_HAND);
            int start = p.getUseItemRemainingTicks();
            for (int t = 0; t < FireExtinguisherItem.SPRAY_INTERVAL; t++) {
                p.getUseItem().onUseTick(s.level, p, start - t);
            }
            h.assertValueEqual(FireExtinguisherItem.charges(stack), 1, "charges after one spray interval");
            p.getUseItem().onUseTick(s.level, p, start - FireExtinguisherItem.SPRAY_INTERVAL);
            h.assertValueEqual(FireExtinguisherItem.charges(stack), 0, "charges after two sprays");
            h.assertTrue(p.isUsingItem(), "it stopped before it was dry");
            p.getUseItem().onUseTick(s.level, p, start - 2 * FireExtinguisherItem.SPRAY_INTERVAL);
            h.assertFalse(p.isUsingItem(), "it kept spraying while dry");
            InteractionResultHolder<ItemStack> again = stack.use(s.level, p, InteractionHand.MAIN_HAND);
            h.assertFalse(again.getResult().consumesAction(), "an empty extinguisher started a spray");
            h.assertFalse(p.isUsingItem(), "an empty extinguisher is in use");
            h.succeed();
        } finally {
            s.clear();
        }
    }

    /** In creative it sprays as ever and uses no charge. */
    @GameTest(template = "empty", batch = BATCH)
    public static void a_creative_players_extinguisher_keeps_its_charges(GameTestHelper h) {
        Site s = new Site(h, 7320);
        try {
            floor(s);
            s.set(4, 1, 2, Blocks.FIRE.defaultBlockState());
            FakePlayer p = holder(s, "zas_creative_extinguisher", 1, 2, Vec3.atBottomCenterOf(s.abs(4, 1, 2)));
            p.setGameMode(GameType.CREATIVE);
            ItemStack stack = p.getMainHandItem();
            FireExtinguisherItem.setCharges(stack, 2);
            stack.use(s.level, p, InteractionHand.MAIN_HAND);
            sprayTick(p);
            h.assertFalse(fire(s, 4, 1, 2), "a creative player's spray left the fire burning");
            h.assertValueEqual(FireExtinguisherItem.charges(stack), 2, "charges after a creative player's spray");
            p.setGameMode(GameType.SURVIVAL);
            sprayTick(p);
            h.assertValueEqual(FireExtinguisherItem.charges(stack), 1, "charges after a survival player's spray");
            h.succeed();
        } finally {
            s.clear();
        }
    }

    /** The one jet the server sent around a site, which fails if there are none or more. */
    private static GasJet oneJet(GameTestHelper h, Site s) {
        List<GasJet> jets = JetLog.take(s.point(1, 2, 2));
        h.assertValueEqual(jets.size(), 1, "jets sent");
        return jets.get(0);
    }

    /**
     * What the server sends for a spray in the open: one jet, from near the eye, along the look, as
     * far as the 5-block reach. It reaches a player 31 blocks away, and not one 33 blocks away.
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void client_018_a_spray_sends_a_jet_along_the_look(GameTestHelper h) {
        Site s = new Site(h, 75);
        JetLog.listen();
        try {
            floor(s);
            FakePlayer p = holder(s, "zas_client_018_spray", 1, 2, Vec3.ZERO);
            p.setYRot(-90);
            p.setXRot(0);
            p.getMainHandItem().use(s.level, p, InteractionHand.MAIN_HAND);
            JetLog.take(s.point(1, 2, 2));
            sprayTick(p);

            GasJet jet = oneJet(h, s);
            h.assertValueEqual(jet.kind(), GasJetKind.SPRAY, "the jet's kind");
            h.assertTrue(
                    Math.abs(jet.dx() - 1) < 1e-4 && Math.abs(jet.dy()) < 1e-4 && Math.abs(jet.dz()) < 1e-4,
                    "the jet isn't along the look: " + jet);
            Vec3 from = new Vec3(jet.x(), jet.y(), jet.z());
            h.assertTrue(from.distanceTo(p.getEyePosition()) < 1, "the jet starts away from the user: " + from);
            h.assertTrue(from.x > p.getEyePosition().x, "the jet starts behind the eye: " + from);
            double along = from.x - p.getEyePosition().x + jet.amount();
            h.assertTrue(Math.abs(along - FireExtinguisherItem.REACH) < 1e-4, "the jet's reach is " + along);

            FakePlayer near = holder(s, "zas_client_018_near", 1, 2, Vec3.ZERO);
            near.moveTo(jet.x() + 31, jet.y(), jet.z());
            h.assertTrue(GasJets.reaches(near, jet), "a player 31 blocks away isn't sent it");
            near.moveTo(jet.x() + 33, jet.y(), jet.z());
            h.assertFalse(GasJets.reaches(near, jet), "a player 33 blocks away is sent it");
            h.succeed();
        } finally {
            s.clear();
        }
    }

    /** A wall stops the jet where it stops the spray: at the wall's face, 2.5 blocks from the eye. */
    @GameTest(template = "empty", batch = BATCH)
    public static void client_018_a_spray_stopped_by_a_wall_is_shorter(GameTestHelper h) {
        Site s = new Site(h, 76);
        JetLog.listen();
        try {
            floor(s);
            for (int y = 1; y <= 4; y++) {
                for (int z = 0; z <= 6; z++) {
                    s.set(4, y, z, Site.STONE);
                }
            }
            FakePlayer p = holder(s, "zas_client_018_wall", 1, 2, Vec3.ZERO);
            p.setYRot(-90);
            p.setXRot(0);
            p.getMainHandItem().use(s.level, p, InteractionHand.MAIN_HAND);
            JetLog.take(s.point(1, 2, 2));
            sprayTick(p);

            GasJet jet = oneJet(h, s);
            double along = jet.x() - p.getEyePosition().x + jet.amount();
            h.assertTrue(Math.abs(along - 2.5) < 1e-4, "the jet's reach is " + along + ", not 2.5");
            h.succeed();
        } finally {
            s.clear();
        }
    }

    /**
     * Held, it sends one jet per spray and none between them, and none once it is empty: an empty
     * extinguisher clicks and shows nothing.
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void client_018_only_a_spray_sends_a_jet(GameTestHelper h) {
        Site s = new Site(h, 77);
        JetLog.listen();
        try {
            floor(s);
            FakePlayer p = holder(s, "zas_client_018_dry", 1, 2, Vec3.atCenterOf(s.abs(6, 2, 2)));
            ItemStack stack = p.getMainHandItem();
            FireExtinguisherItem.setCharges(stack, 2);
            stack.use(s.level, p, InteractionHand.MAIN_HAND);
            JetLog.take(s.point(1, 2, 2));
            int start = p.getUseItemRemainingTicks();
            for (int t = 0; t < FireExtinguisherItem.SPRAY_INTERVAL; t++) {
                p.getUseItem().onUseTick(s.level, p, start - t);
            }
            h.assertValueEqual(JetLog.take(s.point(1, 2, 2)).size(), 1, "jets in one spray interval");
            p.getUseItem().onUseTick(s.level, p, start - FireExtinguisherItem.SPRAY_INTERVAL);
            h.assertValueEqual(JetLog.take(s.point(1, 2, 2)).size(), 1, "jets at the last charge");
            p.getUseItem().onUseTick(s.level, p, start - 2 * FireExtinguisherItem.SPRAY_INTERVAL);
            h.assertValueEqual(JetLog.take(s.point(1, 2, 2)).size(), 0, "jets once it is empty");
            h.succeed();
        } finally {
            s.clear();
        }
    }

    /** Used on a water source block, a part-used extinguisher fills to full and the water stays. */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_037_extinguisher_refills_from_water(GameTestHelper h) {
        Site s = new Site(h, 72);
        try {
            floor(s);
            s.set(4, 0, 2, Blocks.WATER.defaultBlockState());
            FakePlayer p =
                    holder(s, "zas_cont_037_refill", 1, 2, s.point(4, 0, 2).add(0, 0.2, 0));
            ItemStack stack = p.getMainHandItem();
            FireExtinguisherItem.setCharges(stack, 3);
            stack.use(s.level, p, InteractionHand.MAIN_HAND);
            h.assertValueEqual(
                    FireExtinguisherItem.charges(stack), FireExtinguisherItem.CHARGES, "charges after a refill");
            h.assertFalse(p.isUsingItem(), "refilling started a spray");
            h.assertTrue(s.level.getFluidState(s.abs(4, 0, 2)).isSource(), "the water source went with the refill");
            h.succeed();
        } finally {
            s.clear();
        }
    }

    /**
     * Held use sprays five times a second, but its sound comes once per 32 game ticks, about as long as
     * the sound is. It plays its click when empty, and its refill at the water (CONT-127).
     */
    @GameTest(template = "empty", batch = BATCH)
    public static void cont_127_an_extinguisher_plays_its_spray_refill_and_click(GameTestHelper h) {
        SoundLog.listen();
        Site s = new Site(h, 807);
        try {
            floor(s);
            s.set(4, 0, 2, Blocks.WATER.defaultBlockState());
            FakePlayer p = holder(s, "zas_cont_127_spray", 1, 2, s.point(12, 3, 2));
            Vec3 feet = p.position();
            Vec3 eye = new Vec3(p.getX(), p.getEyeY(), p.getZ());
            ItemStack stack = p.getMainHandItem();

            stack.use(s.level, p, InteractionHand.MAIN_HAND);
            int start = p.getUseItemRemainingTicks();
            for (int held = 0; held < 2 * FireExtinguisherItem.SPRAY_SOUND_INTERVAL; held++) {
                stack.onUseTick(s.level, p, start - held);
            }
            h.assertValueEqual(FireExtinguisherItem.charges(stack), FireExtinguisherItem.CHARGES - 16, "charges used");
            DeviceSoundTests.heard(
                    h,
                    eye,
                    SoundSource.PLAYERS,
                    "two sounds' length of spraying",
                    AtmosSounds.EXTINGUISHER_SPRAY,
                    AtmosSounds.EXTINGUISHER_SPRAY);
            p.stopUsingItem();

            FireExtinguisherItem.setCharges(stack, 0);
            p.lookAt(EntityAnchorArgument.Anchor.EYES, s.point(12, 3, 2));
            stack.use(s.level, p, InteractionHand.MAIN_HAND);
            DeviceSoundTests.heard(h, feet, SoundSource.PLAYERS, "used empty", AtmosSounds.EXTINGUISHER_EMPTY);

            FireExtinguisherItem.setCharges(stack, 3);
            p.lookAt(EntityAnchorArgument.Anchor.EYES, s.point(4, 0, 2).add(0, 0.2, 0));
            stack.use(s.level, p, InteractionHand.MAIN_HAND);
            h.assertValueEqual(FireExtinguisherItem.charges(stack), FireExtinguisherItem.CHARGES, "after a refill");
            DeviceSoundTests.heard(
                    h,
                    Vec3.atCenterOf(s.abs(4, 0, 2)),
                    SoundSource.PLAYERS,
                    "refilled",
                    AtmosSounds.EXTINGUISHER_REFILL);
            h.succeed();
        } finally {
            s.clear();
        }
    }
}
