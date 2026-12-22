package io.github.west3436.zas.atmos.device;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

/**
 * Each level's loaded devices by kind, for {@link AtmosDevice#loaded(ServerLevel, Class)}: a firelock
 * asks for the area air controllers at each of its steps, and going through every device of a large
 * station for each firelock cost more than the firelocks did.
 *
 * <p>A kind's list is made from the schedule when it is first asked for, and kept from then on as
 * devices join and leave the schedule: when one is placed, loads, unloads, is removed or is moved.
 *
 * <p>Server thread only.
 */
final class DeviceIndex {
    private static final Map<ResourceKey<Level>, Map<Class<?>, Set<AtmosDevice>>> LEVELS = new HashMap<>();

    private DeviceIndex() {}

    /** Forgets a level's lists when it unloads, and every list when the server stops. */
    static void register(IEventBus gameBus) {
        gameBus.addListener((ServerStoppedEvent e) -> LEVELS.clear());
        gameBus.addListener((LevelEvent.Unload e) -> {
            if (e.getLevel() instanceof ServerLevel level) {
                LEVELS.remove(level.dimension());
            }
        });
    }

    /** Adds a device that has joined its level's schedule to the lists of its kinds. */
    static void join(ServerLevel level, AtmosDevice device) {
        LEVELS.getOrDefault(level.dimension(), Map.of()).forEach((kind, devices) -> {
            if (kind.isInstance(device)) {
                devices.add(device);
            }
        });
    }

    /** Drops a device that has left its level's schedule. */
    static void leave(ServerLevel level, AtmosDevice device) {
        LEVELS.getOrDefault(level.dimension(), Map.of()).values().forEach(devices -> devices.remove(device));
    }

    /** The loaded devices of a kind, in the order they joined the schedule, as a new list. */
    static <T> List<T> of(ServerLevel level, Class<T> kind) {
        Set<AtmosDevice> devices = LEVELS.computeIfAbsent(level.dimension(), k -> new HashMap<>())
                .computeIfAbsent(kind, k -> {
                    Set<AtmosDevice> found = new LinkedHashSet<>();
                    for (AtmosDevice d : AtmosDevice.loaded(level)) {
                        if (kind.isInstance(d)) {
                            found.add(d);
                        }
                    }
                    return found;
                });
        List<T> out = new ArrayList<>(devices.size());
        for (AtmosDevice d : devices) {
            out.add(kind.cast(d));
        }
        return out;
    }
}
