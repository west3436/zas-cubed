package io.github.west3436.zas.atmos.window;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.west3436.ss13.data.DatapackErrors;
import java.util.Map;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.StringRepresentable;

/**
 * The look a datapack gives a device window. Each file skins the window its path names:
 *
 * <pre>data/&lt;namespace&gt;/zas/window/&lt;path&gt;.json   →   the window of the menu &lt;namespace&gt;:&lt;path&gt;</pre>
 *
 * <p>So {@code data/zas_atmos/zas/window/canister.json} skins the canister's window. A held gas tank's
 * window has no menu, and is {@code zas_atmos:gas_tank}. {@code default.json} skins every window of its
 * namespace that has no file of its own.
 *
 * <pre>{
 *   "textures": { "window": "mypack:device/window", "button": "mypack:device/button" },
 *   "text_colors": { "title": "#404040", "text": "#202020" }
 * }</pre>
 *
 * <p>A texture is a GUI sprite, as the game's own buttons are: {@code mypack:device/window} is the
 * resource pack's {@code assets/mypack/textures/gui/sprites/device/window.png}. An {@code .mcmeta}
 * beside it says how it fills its part: stretched, tiled or in nine slices. Whatever a skin leaves
 * out, or a player's resource packs don't have, is drawn as TGUI draws it.
 *
 * @param textures the texture of each part
 * @param textColors the colour of each kind of text, ARGB and opaque
 */
public record WindowSkin(Map<Part, ResourceLocation> textures, Map<Text, Integer> textColors) {
    /** The datapack folder, under {@code data/<namespace>/}. */
    public static final String DIRECTORY = "zas/window";

    /** What a file defines, in log messages. */
    public static final String KIND = "window skin";

    /** A part of a window that can have a texture. */
    public enum Part implements StringRepresentable {
        /** The whole window, its title bar included: the top 16 pixels. */
        WINDOW("window"),
        /** The ground of a group of controls. */
        SECTION("section"),
        /** An item slot's frame, 18 x 18. */
        SLOT("slot"),
        /** The frame of a slot whose item can't be moved, 18 x 18. */
        LOCKED_SLOT("locked_slot"),
        BUTTON("button"),
        /** A plain button under the mouse. */
        BUTTON_HOVERED("button_hovered"),
        /** The button of what is on, or of the current choice. */
        BUTTON_SELECTED("button_selected"),
        BUTTON_CAUTION("button_caution"),
        BUTTON_DANGER("button_danger");

        static final Codec<Part> CODEC = StringRepresentable.fromEnum(Part::values);

        private final String name;

        Part(String name) {
            this.name = name;
        }

        @Override
        public String getSerializedName() {
            return name;
        }
    }

    /** A kind of text that can have a colour. Text whose colour says something, such as a warning's, keeps it. */
    public enum Text implements StringRepresentable {
        /** The window's title. */
        TITLE("title"),
        /** The names of rows. */
        LABEL("label"),
        /** Values, and any other plain text on the window. */
        TEXT("text"),
        /** What a button with a texture says. */
        BUTTON("button");

        static final Codec<Text> CODEC = StringRepresentable.fromEnum(Text::values);

        private final String name;

        Text(String name) {
            this.name = name;
        }

        @Override
        public String getSerializedName() {
            return name;
        }
    }

    private static final Codec<Integer> COLOUR =
            TextColor.CODEC.xmap(colour -> 0xFF000000 | colour.getValue(), argb -> TextColor.fromRgb(argb & 0xFFFFFF));

    /** A file's content. */
    public static final Codec<WindowSkin> CODEC = RecordCodecBuilder.create(i -> i.group(
                    DatapackErrors.field(Codec.unboundedMap(Part.CODEC, ResourceLocation.CODEC), "textures")
                            .forGetter(WindowSkin::textures),
                    DatapackErrors.optionalField(Codec.unboundedMap(Text.CODEC, COLOUR), "text_colors", Map.of())
                            .forGetter(WindowSkin::textColors))
            .apply(i, WindowSkin::new));

    public WindowSkin {
        textures = Map.copyOf(textures);
        textColors = Map.copyOf(textColors);
    }
}
