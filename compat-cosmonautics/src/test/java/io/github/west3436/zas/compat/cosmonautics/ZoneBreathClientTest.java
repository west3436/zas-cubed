package io.github.west3436.zas.compat.cosmonautics;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.neoforged.bus.api.BusBuilder;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import org.junit.jupiter.api.Test;

/** What the client keeps of the server's answer to whether a room gives the player a breath (SPACE-012). */
class ZoneBreathClientTest {
    @Test
    void space_012_the_servers_answer_is_forgotten_on_leaving_it() {
        IEventBus bus = BusBuilder.builder().build();
        ZoneBreathClient.register(bus);
        ZoneBreath.answered(true);
        assertTrue(ZoneBreath.localGrants(), "the server's answer");

        bus.post(new ClientPlayerNetworkEvent.LoggingOut(null, null, null));
        assertFalse(ZoneBreath.localGrants(), "the last server's answer still holds on the next one");
    }
}
