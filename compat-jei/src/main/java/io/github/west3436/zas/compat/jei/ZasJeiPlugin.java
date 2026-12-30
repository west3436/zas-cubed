package io.github.west3436.zas.compat.jei;

import io.github.west3436.ss13.compat.PluginGate;
import io.github.west3436.zas.ZasMod;
import io.github.west3436.zas.compat.viewer.GasEntry;
import io.github.west3436.zas.compat.viewer.GasStack;
import io.github.west3436.zas.compat.viewer.ViewerData;
import java.util.List;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.ingredients.subtypes.ISubtypeInterpreter;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.registration.IModIngredientRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.registration.ISubtypeRegistration;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * Shows every gas (COMPAT-061) and every reaction (COMPAT-060) in JEI. A gas is an ingredient of its
 * own type, so asking JEI for a gas's recipes or uses finds the reactions that give or take it.
 * It also has JEI list the filled canisters, tanks and batteries of the creative tabs beside the
 * empty ones ({@link #CONTAINERS}).
 *
 * <p>JEI builds its lists when a client has joined and received the recipes, and again after {@code
 * /reload}. The server sends the gases and reactions just before the recipes both times, so each
 * list is made from what the server runs now.
 *
 * <p>JEI makes one of these on a client that has JEI, and nothing else does. Outside the supported
 * versions it registers nothing (COMPAT-002).
 */
@JeiPlugin
public final class ZasJeiPlugin implements IModPlugin {
    /**
     * The JEI versions the plugin supports: from build 19.21.0.247, which it is compiled against
     * and tested with, up to JEI 20. The range starts at that build and not at 19.21, so that it
     * holds no build older than the one the plugin is known to work with.
     */
    public static final String SUPPORTED = "[19.21.0.247,20)";

    /** JEI's mod id. */
    public static final String JEI = "jei";

    private static final ResourceLocation UID = ResourceLocation.fromNamespaceAndPath(ZasMod.MOD_ID, "viewer");

    /**
     * The items the creative tabs list both empty and full. By id, as Atmospherics may be left out
     * and the batteries are SS13 Framework's.
     */
    public static final List<ResourceLocation> CONTAINERS = List.of(
            ResourceLocation.fromNamespaceAndPath("zas_atmos", "canister"),
            ResourceLocation.fromNamespaceAndPath("zas_atmos", "emergency_oxygen_tank"),
            ResourceLocation.fromNamespaceAndPath("ss13_framework", "battery"),
            ResourceLocation.fromNamespaceAndPath("ss13_framework", "high_capacity_battery"),
            ResourceLocation.fromNamespaceAndPath("ss13_framework", "super_capacity_battery"));

    /**
     * Tells containers apart by what they hold where JEI lists them, and not where it looks for
     * recipes: a full canister is made and used as an empty one is.
     */
    public static final ISubtypeInterpreter<ItemStack> CONTENTS = new ISubtypeInterpreter<>() {
        @Override
        public Object getSubtypeData(ItemStack stack, UidContext context) {
            return context == UidContext.Ingredient && !stack.isComponentsPatchEmpty()
                    ? stack.getComponentsPatch()
                    : null;
        }

        @Override
        public String getLegacyStringSubtypeInfo(ItemStack stack, UidContext context) {
            return ""; // for bookmarks from before JEI 19.9, when these had no subtypes
        }
    };

    /** One gate for the whole game, so its warning is logged once however often JEI reloads. */
    private static final PluginGate INSTALLED = new PluginGate(ZasMod.MOD_ID, JEI, SUPPORTED);

    private final PluginGate gate;

    /** JEI makes the plugin with this. */
    public ZasJeiPlugin() {
        this(INSTALLED);
    }

    /** A plugin behind a gate of the caller's, for tests. */
    public ZasJeiPlugin(PluginGate gate) {
        this.gate = gate;
    }

    @Override
    public ResourceLocation getPluginUid() {
        return UID;
    }

    @Override
    public void registerItemSubtypes(ISubtypeRegistration registration) {
        if (!gate.on()) {
            return;
        }
        for (ResourceLocation id : CONTAINERS) {
            BuiltInRegistries.ITEM
                    .getOptional(id)
                    .ifPresent(item -> registration.registerSubtypeInterpreter(item, CONTENTS));
        }
    }

    @Override
    public void registerIngredients(IModIngredientRegistration registration) {
        List<GasEntry> gases = gases();
        if (gases.isEmpty()) {
            return;
        }
        registration.register(
                GasIngredients.TYPE,
                gases.stream().map(GasStack::of).toList(),
                new GasIngredients.Helper(),
                new GasIngredients.Renderer(),
                GasIngredients.CODEC);
    }

    @Override
    public void registerCategories(IRecipeCategoryRegistration registration) {
        List<GasEntry> gases = gases();
        if (gases.isEmpty()) {
            return;
        }
        registration.addRecipeCategories(
                new GasCategory(registration.getJeiHelpers().getGuiHelper(), gases),
                new ReactionCategory(registration.getJeiHelpers().getGuiHelper()));
    }

    @Override
    public void registerRecipes(IRecipeRegistration registration) {
        List<GasEntry> gases = gases();
        if (gases.isEmpty()) {
            return;
        }
        registration.addRecipes(GasCategory.TYPE, gases);
        registration.addRecipes(ReactionCategory.TYPE, ViewerData.reactions());
    }

    /**
     * The gases to show: none if this JEI is outside the supported versions, and none on a server
     * without ZAS³, which sends no gases. With no gas there is nothing to register at all.
     */
    private List<GasEntry> gases() {
        return gate.on() ? ViewerData.gases() : List.of();
    }
}
