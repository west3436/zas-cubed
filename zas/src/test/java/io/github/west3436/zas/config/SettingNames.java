package io.github.west3436.zas.config;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * What a player would find wrong on a config's settings screen: a setting or section with no name in
 * {@code en_us.json}, which shows as its raw key, or a tooltip that cites a requirement.
 */
public final class SettingNames {
    private static final Pattern REQUIREMENT = Pattern.compile("\\b[A-Z]{3,}-\\d{3}\\b");

    private SettingNames() {}

    /**
     * @param modId the mod the config belongs to
     * @param skip the top-level keys the screen leaves out
     * @return each problem, as {@code section.key: what's wrong}
     */
    public static List<String> problems(String modId, ModConfigSpec spec, Predicate<String> skip) {
        List<String> out = new ArrayList<>();
        walk(modId, spec, language(modId), spec.getSpec(), List.of(), skip, out);
        return out;
    }

    private static void walk(
            String modId,
            ModConfigSpec spec,
            JsonObject language,
            UnmodifiableConfig section,
            List<String> path,
            Predicate<String> skip,
            List<String> out) {
        section.valueMap().forEach((key, value) -> {
            if (path.isEmpty() && skip.test(key)) {
                return;
            }
            List<String> here = new ArrayList<>(path);
            here.add(key);
            String name;
            String comment;
            if (value instanceof ModConfigSpec.ValueSpec setting) {
                name = setting.getTranslationKey();
                comment = setting.getComment();
            } else {
                name = spec.getLevelTranslationKey(here);
                comment = spec.getLevelComment(here);
                walk(modId, spec, language, (UnmodifiableConfig) value, here, skip, out);
            }
            // As NeoForge's screen looks it up.
            String shown = name != null ? name : modId + ".configuration." + key;
            if (!language.has(shown)) {
                out.add(String.join(".", here) + ": no " + shown + " in en_us.json");
            }
            if (comment != null && REQUIREMENT.matcher(comment).find()) {
                out.add(String.join(".", here) + ": its comment, the tooltip, cites a requirement");
            }
        });
    }

    private static JsonObject language(String modId) {
        String file = "/assets/" + modId + "/lang/en_us.json";
        try (InputStream in = SettingNames.class.getResourceAsStream(file)) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
