package io.github.west3436.zas.atmos.compat.cc;

import io.github.west3436.zas.api.gas.GasMixture;
import io.github.west3436.zas.api.gas.GasTag;
import io.github.west3436.zas.atmos.gear.GasTankItem;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** How the peripherals write gases for a computer. The rest of what they share is SS13 Framework's {@code Lua}. */
final class GasLua {
    private GasLua() {}

    /** The moles of each gas, keyed by the gas's id. */
    static Map<String, Double> gases(Map<ResourceLocation, Double> moles) {
        Map<String, Double> table = new LinkedHashMap<>();
        moles.forEach((gas, amount) -> table.put(gas.toString(), amount));
        return table;
    }

    /**
     * A gas tank item as a computer reads it: a table of its {@code name} (the item's id), its
     * {@code pressure} in kPa, its {@code temperature} in K, and its {@code contents}, the moles of each
     * gas.
     */
    static Map<String, Object> tank(ItemStack tank) {
        GasMixture gas = GasTankItem.contents(tank);
        Map<String, Object> table = new LinkedHashMap<>();
        table.put("name", BuiltInRegistries.ITEM.getKey(tank.getItem()).toString());
        table.put("pressure", gas.pressure());
        table.put("temperature", gas.temperature());
        table.put("contents", gases(gas.moles()));
        return table;
    }

    /** A gas's or a gas tag's name in a selection: the id, after a {@code #} for a tag. */
    static String option(ResourceLocation id, boolean tag) {
        return tag ? new GasTag(id).toString() : id.toString();
    }
}
