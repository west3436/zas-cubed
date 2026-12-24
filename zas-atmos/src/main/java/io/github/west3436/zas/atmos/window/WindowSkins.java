package io.github.west3436.zas.atmos.window;

import io.github.west3436.zas.atmos.ZasAtmosMod;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.jetbrains.annotations.Nullable;

/**
 * The {@linkplain WindowSkin window skins}: those the server's datapacks define, and apart from them,
 * because the integrated server runs in the same JVM, those a client got from its server.
 *
 * <p>Holds no client-only classes, so it loads on a dedicated server too.
 */
public final class WindowSkins {
    /** A held gas tank's window, which has no menu to name it. */
    public static final ResourceLocation GAS_TANK = ZasAtmosMod.id("gas_tank");

    /** The file that skins every window of its namespace without one of its own. */
    private static final String DEFAULT = "default";

    private static volatile Map<ResourceLocation, WindowSkin> loaded = Map.of();
    private static volatile Map<ResourceLocation, WindowSkin> received = Map.of();

    private WindowSkins() {}

    /** Registers the loader and the sync to clients. Called once, from the mod constructor. */
    public static void register(IEventBus modBus, IEventBus gameBus) {
        modBus.addListener((RegisterPayloadHandlersEvent e) -> e.registrar("1")
                .playToClient(
                        WindowSkinsPayload.TYPE,
                        WindowSkinsPayload.STREAM_CODEC,
                        (payload, context) -> received = payload.skins()));
        gameBus.addListener((AddReloadListenerEvent e) -> e.addListener(new WindowSkinLoader()));
        gameBus.addListener(WindowSkins::sync);
    }

    static void loaded(Map<ResourceLocation, WindowSkin> skins) {
        loaded = Map.copyOf(skins);
    }

    /** The skins the server's datapacks define, by window. */
    public static Map<ResourceLocation, WindowSkin> loaded() {
        return loaded;
    }

    /** On a client, the skin of a window: its own, or its namespace's default. Null if it has neither. */
    public static @Nullable WindowSkin of(ResourceLocation window) {
        return of(received, window);
    }

    static @Nullable WindowSkin of(Map<ResourceLocation, WindowSkin> skins, ResourceLocation window) {
        WindowSkin own = skins.get(window);
        return own != null ? own : skins.get(window.withPath(DEFAULT));
    }

    /** Fires for a joining player, and for everyone after {@code /reload}. */
    private static void sync(OnDatapackSyncEvent event) {
        WindowSkinsPayload payload = new WindowSkinsPayload(loaded);
        event.getRelevantPlayers().forEach(player -> {
            // GameTest mock players don't have the channel; every real client does.
            if (player.connection.hasChannel(WindowSkinsPayload.TYPE)) {
                player.connection.send(payload);
            }
        });
    }
}
