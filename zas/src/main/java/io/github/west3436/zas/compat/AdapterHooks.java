package io.github.west3436.zas.compat;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;

/**
 * What the adapters' mixins need to find in the mods they go into (COMPAT-002). An adapter supports
 * versions of its target that don't exist yet, and its mixins aren't required to apply, so that a
 * target whose methods have changed still runs. What the mixin was for is then quietly lost, so
 * {@link #warn} says so once, at start.
 *
 * <p>It reads the target's class files rather than its classes, so it loads none of them, and names
 * them only as text. Each adapter's GameTests check its hooks here against the real mod.
 */
public final class AdapterHooks {
    private static final Logger LOGGER = LogUtils.getLogger();

    /**
     * What one mixin needs.
     *
     * @param modId the mod whose class it goes into; without that mod it isn't needed
     * @param target the class, by its name with dots
     * @param method the method, by its name, with its descriptor if the class has several
     * @param call a call that has to be in the method, by its name and descriptor, or null
     * @param without what players see without it
     */
    record Hook(
            String modId,
            String target,
            String method,
            @Nullable String call,
            String without) {}

    private static final String MEKANISM_GAS = "gas it dumps or spills disappears instead of entering the air";
    private static final String MEKANISM_HEAT = "its blocks don't exchange heat with the room round them";
    private static final String SHRINK = "shrinkStack(JLmekanism/api/Action;)J";
    private static final String EMPTY = "setEmpty()V";
    private static final String NORTHSTAR_TEMPERATURE =
            "com.lightning.northstar.world.temperature.NorthstarTemperature";
    private static final String NORTHSTAR_AVERAGE = "a temperature regulator changes how warm a room is to its blocks";

    /** The hooks of each adapter that has any, by its target's mod id. */
    private static final Map<String, List<Hook>> HOOKS = Map.of(
            "aeronautics",
            List.of(new Hook(
                    "sable",
                    "dev.ryanhcode.sable.physics.config.dimension_physics.DimensionPhysicsData",
                    "getAirPressure",
                    null,
                    "lift doesn't follow a dimension's air")),
            "mekanism",
            List.of(
                    mekanism("tile.TileEntityChemicalTank", "onUpdateServer", SHRINK, MEKANISM_GAS),
                    mekanism("tile.machine.TileEntityElectrolyticSeparator", "handleTank", SHRINK, MEKANISM_GAS),
                    new Hook(
                            "mekanismgenerators",
                            "mekanism.generators.common.content.turbine.TurbineMultiblockData",
                            "tick",
                            SHRINK,
                            MEKANISM_GAS),
                    mekanism("tile.prefab.TileEntityAdvancedElectricMachine", "dumpChemical", EMPTY, MEKANISM_GAS),
                    mekanism("tile.factory.TileEntityItemStackChemicalToItemStackFactory", "dump", EMPTY, MEKANISM_GAS),
                    mekanism("tile.machine.TileEntityMetallurgicInfuser", "dump", EMPTY, MEKANISM_GAS),
                    mekanism("network.to_server.PacketDropperUse", "handleChemicalTank", EMPTY, MEKANISM_GAS),
                    mekanism(
                            "item.ItemGaugeDropper",
                            "use",
                            "setChemicalInTank(ILmekanism/api/chemical/ChemicalStack;)V",
                            MEKANISM_GAS),
                    mekanism("content.network.ChemicalNetwork", "disperse", null, MEKANISM_GAS),
                    mekanism("capabilities.heat.CachedAmbientTemperature", "getTemperature", null, MEKANISM_HEAT),
                    mekanism(
                            "capabilities.heat.ITileHeatHandler",
                            "simulateEnvironment",
                            "handleHeat(DLnet/minecraft/core/Direction;)V",
                            MEKANISM_HEAT)),
            "northstar",
            List.of(
                    northstar(
                            "com.lightning.northstar.world.oxygen.NorthstarOxygen",
                            "onBreathe",
                            "its own suffocation harms as well as ZAS's"),
                    northstar(NORTHSTAR_TEMPERATURE, "tickEntity", "its own cold and heat harm as well as ZAS's"),
                    northstar(NORTHSTAR_TEMPERATURE, "getTemperature(Lnet/minecraft/core/Vec3i;Z)F", NORTHSTAR_AVERAGE),
                    northstar(
                            NORTHSTAR_TEMPERATURE,
                            "getTemperatureDirect(Lnet/minecraft/world/phys/Vec3;Z)F",
                            NORTHSTAR_AVERAGE)),
            "pneumaticcraft",
            List.of(new Hook(
                    "pneumaticcraft",
                    "me.desht.pneumaticcraft.common.capabilities.MachineAirHandler",
                    "handleAirLeak(Lnet/minecraft/world/level/block/entity/BlockEntity;"
                            + "Lnet/minecraft/core/Direction;)V",
                    null,
                    "air its machines and tubes leak disappears instead of entering the room")));

    private AdapterHooks() {}

    private static Hook mekanism(String target, String method, @Nullable String call, String without) {
        return new Hook("mekanism", "mekanism.common." + target, method, call, without);
    }

    private static Hook northstar(String target, String method, String without) {
        return new Hook("northstar", target, method, null, without);
    }

    /** Logs one warning for each adapter that is on and has a hook that can't have applied. */
    static void warn() {
        for (String adapter : HOOKS.keySet()) {
            if (ZasAdapters.ADAPTERS.isActive(adapter)) {
                IModInfo mod =
                        ModList.get().getModContainerById(adapter).orElseThrow().getModInfo();
                String warning = warning(mod.getDisplayName() + " " + mod.getVersion(), missingHooks(adapter));
                if (warning != null) {
                    LOGGER.warn(warning);
                }
            }
        }
    }

    /**
     * An adapter's hooks whose target no longer has what they need.
     *
     * @param adapter the mod id of the adapter's row in {@link ZasAdapters}
     * @return each hook's class and method; empty if all is as it should be
     */
    public static List<String> missing(String adapter) {
        return missingHooks(adapter).stream()
                .map(hook -> hook.target + "#" + hook.method)
                .toList();
    }

    private static List<Hook> missingHooks(String adapter) {
        return HOOKS.get(adapter).stream().filter(hook -> !fits(hook)).toList();
    }

    /** Whether the installed target has what a hook needs, or isn't installed. */
    private static boolean fits(Hook hook) {
        IModFileInfo mod = ModList.get().getModFileById(hook.modId);
        if (mod == null) {
            return true;
        }
        Path file = mod.getFile().findResource((hook.target.replace('.', '/') + ".class").split("/"));
        if (!Files.exists(file)) {
            return false;
        }
        ClassNode node = new ClassNode();
        try (InputStream in = Files.newInputStream(file)) {
            new ClassReader(in).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (IOException e) {
            LOGGER.debug("Can't read {}", file, e);
            return false;
        }
        return fits(hook, node);
    }

    /** Whether a class has the method a hook needs, with the call it needs in it. */
    static boolean fits(Hook hook, ClassNode node) {
        return node.methods.stream()
                .filter(m -> hook.method.equals(m.name) || hook.method.equals(m.name + m.desc))
                .anyMatch(m -> hook.call == null || calls(m, hook.call));
    }

    private static boolean calls(MethodNode method, String call) {
        return Arrays.stream(method.instructions.toArray())
                .anyMatch(i -> i instanceof MethodInsnNode made && call.equals(made.name + made.desc));
    }

    /** What to say about missing hooks, or null if there are none. */
    static @Nullable String warning(String mod, List<Hook> missing) {
        if (missing.isEmpty()) {
            return null;
        }
        return mod + " has changed in a way this version of ZAS doesn't know: "
                + missing.stream().map(Hook::without).distinct().collect(Collectors.joining("; "))
                + ". Look for a newer ZAS.";
    }
}
