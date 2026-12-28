package io.github.west3436.zas.atmos.compat.cc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

/** How gases are written for a computer (COMPAT-020). SS13 Framework's tests cover its {@code Lua}. */
class GasLuaTest {
    @Test
    void compat_020_a_gas_mix_is_keyed_by_gas_id_and_a_tag_starts_with_a_hash() {
        Map<ResourceLocation, Double> moles = new LinkedHashMap<>();
        moles.put(ResourceLocation.fromNamespaceAndPath("zas", "oxygen"), 21.0);
        moles.put(ResourceLocation.fromNamespaceAndPath("zas", "nitrogen"), 79.0);
        assertEquals(Map.of("zas:oxygen", 21.0, "zas:nitrogen", 79.0), GasLua.gases(moles));
        assertEquals(
                List.of("zas:oxygen", "zas:nitrogen"),
                List.copyOf(GasLua.gases(moles).keySet()));
        ResourceLocation toxic = ResourceLocation.fromNamespaceAndPath("zas", "toxic");
        assertEquals("zas:toxic", GasLua.option(toxic, false));
        assertEquals("#zas:toxic", GasLua.option(toxic, true));
    }
}
