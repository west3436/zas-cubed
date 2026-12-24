package io.github.west3436.zas.atmos.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.west3436.ss13.client.tgui.Ui;
import io.github.west3436.ss13.client.tgui.Ui.Face;
import io.github.west3436.ss13.client.tgui.Ui.Tone;
import io.github.west3436.zas.atmos.client.SkinnedWindows.Ground;
import io.github.west3436.zas.atmos.window.WindowSkin;
import io.github.west3436.zas.atmos.window.WindowSkin.Part;
import io.github.west3436.zas.atmos.window.WindowSkin.Text;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Which of a skin's colours a piece of text takes, and which of its textures a button does. */
class SkinnedWindowsTest {
    private static final WindowSkin SKIN = new WindowSkin(
            Map.of(),
            Map.of(Text.TITLE, 0xFF111111, Text.LABEL, 0xFF222222, Text.TEXT, 0xFF333333, Text.BUTTON, 0xFF444444));

    private static int colour(int colour, Face face, Ground ground) {
        return SkinnedWindows.textColour(SKIN, colour, face, ground);
    }

    @Test
    void plain_text_takes_the_skins_colour_and_keeps_its_opacity() {
        assertEquals(0xFF333333, colour(Ui.WHITE, Face.BODY, Ground.WINDOW));
        assertEquals(0x80333333, colour(Ui.DIM, Face.BODY, Ground.WINDOW));
        assertEquals(0xFF222222, colour(Ui.LABEL, Face.BODY, Ground.WINDOW));
        assertEquals(0xBF111111, colour(0xBFFFFFFF, Face.TITLE, Ground.WINDOW));
        assertEquals(0xFF444444, colour(Ui.WHITE, Face.BODY, Ground.BUTTON));
        assertEquals(0x80444444, colour(Ui.DIM, Face.BODY, Ground.BUTTON));
    }

    @Test
    void a_colour_that_says_something_is_kept() {
        for (int colour : new int[] {Ui.GOOD, Ui.AVERAGE, Ui.BAD, Ui.BLUE, Ui.ORANGE, Ui.BLACK}) {
            assertEquals(colour, colour(colour, Face.BODY, Ground.WINDOW));
        }
    }

    @Test
    void text_on_a_ground_tgui_draws_is_kept_and_so_is_all_text_without_a_skin() {
        assertEquals(Ui.WHITE, colour(Ui.WHITE, Face.BODY, Ground.TGUI));
        assertEquals(Ui.WHITE, SkinnedWindows.textColour(null, Ui.WHITE, Face.BODY, Ground.WINDOW));
        WindowSkin textures = new WindowSkin(Map.of(), Map.of());
        assertEquals(Ui.WHITE, SkinnedWindows.textColour(textures, Ui.WHITE, Face.BODY, Ground.WINDOW));
    }

    @Test
    void a_button_has_its_tones_texture_and_a_plain_one_another_under_the_mouse() {
        assertEquals(Part.BUTTON, SkinnedWindows.button(Tone.DEFAULT, false));
        assertEquals(Part.BUTTON_HOVERED, SkinnedWindows.button(Tone.DEFAULT, true));
        assertEquals(Part.BUTTON_SELECTED, SkinnedWindows.button(Tone.SELECTED, true));
        assertEquals(Part.BUTTON_CAUTION, SkinnedWindows.button(Tone.CAUTION, false));
        assertEquals(Part.BUTTON_DANGER, SkinnedWindows.button(Tone.DANGER, false));
    }
}
