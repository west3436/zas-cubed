package io.github.west3436.zas.atmos.window;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import io.github.west3436.ss13.data.DatapackErrors;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import org.slf4j.Logger;

/**
 * Loads the {@linkplain WindowSkin window skins} when the server starts and on {@code /reload}. An
 * invalid file is logged, naming the file and the field at fault, and skipped (OPS-008); a file whose
 * NeoForge conditions fail is left out without a word, which is how a datapack removes another's skin.
 */
final class WindowSkinLoader extends SimpleJsonResourceReloadListener {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Codec<Optional<WindowSkin>> CODEC = ConditionalOps.createConditionalCodec(WindowSkin.CODEC);

    WindowSkinLoader() {
        super(new Gson(), WindowSkin.DIRECTORY);
    }

    @Override
    protected void apply(Map<ResourceLocation, JsonElement> files, ResourceManager resources, ProfilerFiller profiler) {
        ConditionalOps<JsonElement> ops = makeConditionalOps();
        Map<ResourceLocation, WindowSkin> skins = new HashMap<>();
        DatapackErrors.beginLoad(WindowSkin.KIND);
        // Sorted, so errors are logged in the same order every time.
        new TreeMap<>(files)
                .forEach((window, json) -> CODEC.parse(ops, json)
                        .ifSuccess(skin -> skin.ifPresent(s -> skins.put(window, s)))
                        .ifError(e -> DatapackErrors.skip(WindowSkin.KIND, WindowSkin.DIRECTORY, window, e.message())));
        if (!skins.isEmpty()) {
            LOGGER.info("Loaded {} window skins", skins.size());
        }
        WindowSkins.loaded(skins);
    }
}
