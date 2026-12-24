package io.github.west3436.zas.atmos.window;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.west3436.zas.atmos.window.WindowSkin.Part;
import io.github.west3436.zas.atmos.window.WindowSkin.Text;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

/** The datapack format of a window's textures and text colours, and which skin a window gets. */
class WindowSkinTest {
    private static DataResult<WindowSkin> parse(String json) {
        return WindowSkin.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
    }

    private static String error(String json) {
        return parse(json).error().orElseThrow().message();
    }

    @Test
    void a_file_gives_parts_textures_and_text_colours() {
        WindowSkin skin = parse("""
            {
              "textures": { "window": "mypack:device/window", "button_hovered": "mypack:device/lit" },
              "text_colors": { "title": "#404040", "label": "#123456" }
            }
            """).getOrThrow();
        assertEquals(
                Map.of(
                        Part.WINDOW,
                        ResourceLocation.parse("mypack:device/window"),
                        Part.BUTTON_HOVERED,
                        ResourceLocation.parse("mypack:device/lit")),
                skin.textures());
        assertEquals(Map.of(Text.TITLE, 0xFF404040, Text.LABEL, 0xFF123456), skin.textColors());
    }

    @Test
    void text_colours_can_be_left_out() {
        assertEquals(
                Map.of(),
                parse("{ \"textures\": { \"slot\": \"mypack:slot\" } }")
                        .getOrThrow()
                        .textColors());
    }

    /** OPS-008: the message starts with the field at fault. */
    @Test
    void ops_008_an_error_names_its_field() {
        assertEquals("textures: is required", error("{ \"texture\": {} }"));
        String part = error("{ \"textures\": { \"titlebar\": \"mypack:bar\" } }");
        assertTrue(part.startsWith("textures: ") && part.contains("titlebar"), part);
        String colour = error("{ \"textures\": {}, \"text_colors\": { \"title\": \"#nothex\" } }");
        assertTrue(colour.startsWith("text_colors: ") && colour.contains("nothex"), colour);
    }

    @Test
    void a_window_without_a_skin_of_its_own_has_its_namespaces_default() {
        WindowSkin own = new WindowSkin(Map.of(Part.WINDOW, ResourceLocation.parse("mypack:own")), Map.of());
        WindowSkin standard = new WindowSkin(Map.of(Part.WINDOW, ResourceLocation.parse("mypack:all")), Map.of());
        ResourceLocation canister = ResourceLocation.parse("zas_atmos:canister");
        ResourceLocation vent = ResourceLocation.parse("zas_atmos:vent");
        Map<ResourceLocation, WindowSkin> skins =
                Map.of(canister, own, ResourceLocation.parse("zas_atmos:default"), standard);
        assertSame(own, WindowSkins.of(skins, canister));
        assertSame(standard, WindowSkins.of(skins, vent));
        assertNull(WindowSkins.of(skins, ResourceLocation.parse("othermod:vent")), "another mod's window");
        assertNull(WindowSkins.of(Map.of(), canister));
    }
}
