package io.github.west3436.zas.compat.kubejs;

import dev.latvian.mods.kubejs.script.ScriptType;
import io.github.west3436.zas.api.ThirdPartyFaults;
import io.github.west3436.zas.api.mutation.SourceId;
import net.minecraft.resources.ResourceLocation;

/**
 * Tells a pack maker that a script's hazard handler, ambient provider or callback threw (COMPAT-051
 * to COMPAT-053, NFR-013).
 *
 * <p>ZAS³ contains a handler's or provider's fault itself, as it does a Java one: it catches what it
 * throws, skips it for that check or that atmos tick, and logs it under the registered id at most
 * once a minute. So the adapter lets the exception through to ZAS³. Before it does, it writes the
 * fault to KubeJS's server console, where pack makers look: KubeJS names the script and
 * the line that threw where it knows them, in the game's log and in its own {@code
 * logs/kubejs/server.log}. That line too is written at most once a minute for each id.
 *
 * <p>What a callback throws never reaches ZAS³: the future it was given to keeps it ({@link
 * ScriptFuture}). So the line here is the only one.
 */
final class ScriptFaults {
    private ScriptFaults() {}

    /**
     * Writes a fault to the server scripts' console, unless it wrote one for the same code within
     * the last minute. Server thread.
     *
     * @param kind what threw: "Hazard handler" or "Ambient provider"
     * @param id the id it was registered under
     * @param skipped what it is skipped for, to finish the sentence "skipped for ..."
     * @param fault what it threw
     */
    static void report(String kind, ResourceLocation id, String skipped, Throwable fault) {
        log(kind + " " + id, "threw; skipped for " + skipped, fault);
    }

    /**
     * Writes to the server scripts' console that what a script gave a change's answer to do failed,
     * unless it wrote so for the same call and source within the last minute. Server thread.
     *
     * @param call the call that answered
     * @param source who the script said makes the change
     * @param fault what the callback threw, or why there was no answer to give it
     */
    static void callback(String call, SourceId source, Throwable fault) {
        log("Callback of " + call + " for " + source.id(), "failed", fault);
    }

    private static void log(String what, String outcome, Throwable fault) {
        if (ThirdPartyFaults.shouldLog("KubeJS " + what)) {
            ScriptType.SERVER.console.error(what + " " + outcome + " (logged at most once a minute)", fault);
        }
    }
}
