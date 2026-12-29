package io.github.west3436.zas.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.util.List;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Every setting on {@code zas}'s settings screen has a name, its adapters' included (CLIENT-007). */
class SettingNamesTest {
    @Test
    void client_007_each_of_the_frameworks_settings_has_a_name() {
        assertEquals(List.of(), SettingNames.problems("zas", ZasServerConfig.SPEC, ZasServerConfig::isMoved));
        assertEquals(List.of(), SettingNames.problems("zas", ZasCommonConfig.SPEC, key -> false));
        assertEquals(List.of(), SettingNames.problems("zas", ZasClientConfig.SPEC, key -> false));
    }

    /** The adapters are on the tests' runtime classpath only, as they are on the game's. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "adastra.AdAstraConfig",
                "ae2.Ae2Settings",
                "aeronautics.AeroSettings",
                "mekanism.MekanismSettings",
                "nuclearcraft.NuclearCraftSettings",
                "pneumaticcraft.PncSettings"
            })
    void client_007_each_of_an_adapters_settings_has_a_name(String settings) throws ReflectiveOperationException {
        Field spec = Class.forName("io.github.west3436.zas.compat." + settings).getDeclaredField("SPEC");
        spec.setAccessible(true);
        assertEquals(List.of(), SettingNames.problems("zas", (ModConfigSpec) spec.get(null), key -> false));
    }
}
