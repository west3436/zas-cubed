package io.github.west3436.zas.compat.cosmonautics;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;

/**
 * The client's part of the adapter: it forgets the server's last answer when the client leaves a
 * server, so the next one isn't read with it. Loaded only on a client, as the event it listens to is
 * a client's.
 */
final class ZoneBreathClient {
    private ZoneBreathClient() {}

    /**
     * Registers the listener. Called once, from {@link CosmonauticsCompat#init}, on a client.
     *
     * @param bus the game's event bus
     */
    static void register(IEventBus bus) {
        bus.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> ZoneBreath.clientLeft());
    }
}
