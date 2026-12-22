package io.github.west3436.zas.atmos.gametest;

import static io.github.west3436.zas.atmos.gametest.Area.N2;

import io.github.west3436.ss13.registry.FrameworkItems;
import io.github.west3436.ss13.testkit.ListeningPlayer;
import io.github.west3436.zas.api.gas.GasMixture;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.atmos.ZasAtmosMod;
import io.github.west3436.zas.atmos.canister.CanisterBlockEntity;
import io.github.west3436.zas.atmos.canister.CanisterMenu;
import io.github.west3436.zas.atmos.gas.GasStore;
import io.github.west3436.zas.atmos.heater.HeaterBlock;
import io.github.west3436.zas.atmos.heater.HeaterBlockEntity;
import io.github.west3436.zas.atmos.heater.HeaterMenu;
import io.github.west3436.zas.atmos.registry.AtmosBlocks;
import io.netty.buffer.Unpooled;
import java.util.Map;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.payload.AdvancedContainerSetDataPayload;

/**
 * What a window's numbers are once they reach the client: the server opens a window for a player that
 * keeps its packets, and each value goes through its packet's bytes into the client's menu.
 */
@GameTestHolder(ZasAtmosMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class MenuSyncTests {
    private static final String BATCH = "zas_atmos_menu_sync";

    private MenuSyncTests() {}

    private static ListeningPlayer listener(Area a) {
        return ListeningPlayer.client(a.level, Vec3.atBottomCenterOf(a.abs(2, 1, 3)), false);
    }

    /** Gives a client's menu every value the server has sent, each written to bytes and read back. */
    private static void receive(Area a, ListeningPlayer l, AbstractContainerMenu client) {
        int values = 0;
        for (var sent : l.payloads(AdvancedContainerSetDataPayload.class)) {
            RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), a.level.registryAccess());
            AdvancedContainerSetDataPayload.STREAM_CODEC.encode(buf, sent);
            var packet =
                    AdvancedContainerSetDataPayload.STREAM_CODEC.decode(buf).toVanillaPacket();
            client.setData(packet.getId(), packet.getValue());
            values++;
        }
        a.h.assertTrue(values > 0, "the server sent no values");
    }

    /** A canister at 50,000 kPa reads that in its window, not a short's most, 32,767. */
    @GameTest(template = "empty", batch = BATCH)
    public static void a_canisters_pressure_past_32767_kpa_reaches_the_client(GameTestHelper h) {
        Area a = new Area(h, 7322);
        a.clear(0, 0, 5, 5);
        a.place(2, 1, 2, GasDeviceTests.canister());
        a.tick();
        CanisterBlockEntity canister = a.entity(2, 1, 2);
        GasStore gas = canister.network().gas();
        gas.drain();
        gas.add(new GasParcel(Map.of(N2, 50_000 * gas.volume() / (GasMixture.GAS_CONSTANT * Area.T)), Area.T));
        ListeningPlayer l = listener(a);
        l.player().openMenu(canister);
        CanisterMenu client = new CanisterMenu(1, l.player().getInventory());
        receive(a, l, client);
        h.assertValueEqual(client.value(CanisterMenu.DATA_PRESSURE), 50_000, "the client's pressure");
        a.clear(0, 0, 5, 5);
        h.succeed();
    }

    /** A heater in a room at 5,000 K reads that in its window, where it stopped at 3,276.7 K. */
    @GameTest(template = "empty", batch = BATCH)
    public static void a_room_past_3276_7_k_reaches_a_heaters_window(GameTestHelper h) {
        Area a = new Area(h, 7323);
        a.box(0, 0, 4, 4);
        a.place(2, 1, 2, AtmosBlocks.HEATER.get().defaultBlockState().setValue(HeaterBlock.FACING, Direction.NORTH));
        HeaterBlockEntity heater = a.entity(2, 1, 2);
        BatteryTests.swap(heater.battery(), BatteryTests.charged(FrameworkItems.BATTERY.get(), 2000));
        a.settle(GasMutations.add(a.level, a.point(2, 2, 2), new GasParcel(Map.of(N2, 10_000.0), 5_000), Area.SOURCE));
        a.tick();
        heater.setOn(true);
        a.step();
        double room = heater.roomTemperature();
        h.assertTrue(room > 4_000, "the heater reads its room at " + room + " K");
        ListeningPlayer l = listener(a);
        l.player().openMenu(heater);
        HeaterMenu client = new HeaterMenu(1, l.player().getInventory());
        receive(a, l, client);
        double shown = client.value(HeaterMenu.DATA_ROOM) / 10.0;
        h.assertTrue(Math.abs(shown - room) < 0.051, "the client shows " + shown + " K for " + room + " K");
        h.succeed();
    }
}
