package io.github.west3436.zas.compat.sable;

import com.mojang.logging.LogUtils;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

/**
 * The adapter's hooks into Sable, and whether each applied (COMPAT-100). The adapter supports Sable
 * versions that don't exist yet ({@link SableVersions}), and its mixins aren't required to apply, so
 * that a Sable whose methods have changed still runs. Rooms on board then quietly lose their air,
 * so {@link #warnIfMissing} says so once, at start.
 *
 * <p>The mixin plugin reports each target class as Mixin applies a hook to it. This class names
 * Sable's classes only as text, so loading it never loads Sable.
 */
public final class SableHooks {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** The method {@code MoveBlocksMixin} wraps. */
    public static final String MOVE_BLOCKS = "moveBlocks(Lnet/minecraft/server/level/ServerLevel;"
            + "Ldev/ryanhcode/sable/api/SubLevelAssemblyHelper$AssemblyTransform;Ljava/lang/Iterable;)V";

    /** The method {@code PlotSaveMixin} adds to. */
    public static final String SAVE_PLOT = "save()Lnet/minecraft/nbt/CompoundTag;";

    /** One hook: the class and method it needs, and what players lose without it. */
    enum Hook {
        MOVE(
                "dev.ryanhcode.sable.api.SubLevelAssemblyHelper",
                MOVE_BLOCKS,
                "rooms lose their air when a structure is built, split or taken apart"),
        SAVE(
                "dev.ryanhcode.sable.sublevel.plot.ServerLevelPlot",
                SAVE_PLOT,
                "rooms on a structure lose their air when it unloads or the server restarts");

        final String target;
        final String method;
        final String without;

        Hook(String target, String method, String without) {
            this.target = target;
            this.method = method;
            this.without = without;
        }
    }

    /** The hooks whose target class Mixin found with the method they need. */
    private static final Set<Hook> APPLIED = ConcurrentHashMap.newKeySet();

    private SableHooks() {}

    /**
     * Notes the hook into a class Mixin is about to apply it to, if the class has the method.
     *
     * @param target the class's name, with dots
     * @param hasMethod whether it has a method, by name and descriptor
     */
    public static void applying(String target, Predicate<String> hasMethod) {
        for (Hook hook : Hook.values()) {
            if (hook.target.equals(target) && hasMethod.test(hook.method)) {
                APPLIED.add(hook);
            }
        }
    }

    /** The hooks that didn't apply. Loads the classes they go into, so not before Sable is constructed. */
    static List<Hook> missing() {
        for (Hook hook : Hook.values()) {
            try {
                Class.forName(hook.target, false, SableHooks.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                LOGGER.debug("No {} to hook into", hook.target, e);
            }
        }
        return Arrays.stream(Hook.values())
                .filter(hook -> !APPLIED.contains(hook))
                .toList();
    }

    /** Whether every hook applied. Loads the classes they go into. */
    public static boolean allApplied() {
        return missing().isEmpty();
    }

    /** Logs one warning if a hook didn't apply. */
    static void warnIfMissing() {
        String version = ModList.get()
                .getModContainerById(SableVersions.MOD_ID)
                .map(mod -> mod.getModInfo().getVersion().toString())
                .orElse("?");
        String warning = warning(version, missing());
        if (warning != null) {
            LOGGER.warn(warning);
        }
    }

    /** What to say about missing hooks, or null if there are none. */
    static @Nullable String warning(String version, List<Hook> missing) {
        if (missing.isEmpty()) {
            return null;
        }
        return "Sable " + version + " has changed in a way this version of ZAS doesn't know: "
                + missing.stream().map(hook -> hook.without).collect(Collectors.joining("; "))
                + ". Look for a newer ZAS.";
    }
}
