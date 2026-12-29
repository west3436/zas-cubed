package io.github.west3436.zas.client;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import io.github.west3436.zas.config.ZasServerConfig;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.ConfigurationScreen.ConfigurationSectionScreen;

/**
 * The screen the Mods screen's Config button opens: NeoForge's own over {@code zas}'s config files
 * and its adapters', without the settings that have moved to SS13 Framework. A setting's name is the
 * language file's {@code zas.configuration.<key>}, and its tooltip is its comment in the file.
 */
final class SettingsScreen extends ConfigurationSectionScreen {
    private SettingsScreen(Screen parent, ModConfig.Type type, ModConfig config, Component title) {
        super(
                parent,
                type,
                config,
                title,
                (context, key, element) ->
                        context.keylist().isEmpty() && ZasServerConfig.isMoved(key) ? null : element);
    }

    static Screen open(ModContainer container, Screen parent) {
        return new ConfigurationScreen(container, parent, SettingsScreen::new);
    }

    /** A section isn't put through the filter, so a moved one is left out here. */
    @Override
    protected Element createSection(String key, UnmodifiableConfig subconfig, UnmodifiableConfig subsection) {
        return ZasServerConfig.isMoved(key) ? null : super.createSection(key, subconfig, subsection);
    }
}
