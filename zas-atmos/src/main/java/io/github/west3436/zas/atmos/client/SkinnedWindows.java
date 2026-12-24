package io.github.west3436.zas.atmos.client;

import com.mojang.blaze3d.systems.RenderSystem;
import io.github.west3436.ss13.client.tgui.TguiScreen;
import io.github.west3436.ss13.client.tgui.Ui;
import io.github.west3436.zas.atmos.window.WindowSkin;
import io.github.west3436.zas.atmos.window.WindowSkin.Part;
import io.github.west3436.zas.atmos.window.WindowSkin.Text;
import io.github.west3436.zas.atmos.window.WindowSkins;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * Draws a window's {@linkplain WindowSkin skin} in place of the TGUI look, for {@code UiMixin}, which
 * asks here as SS13 Framework's {@link Ui} draws each part.
 */
public final class SkinnedWindows {
    /** What a piece of text is on, which decides whether the skin colours it. */
    public enum Ground {
        /** The window, or a section of it. */
        WINDOW,
        /** A button drawn with the skin's texture. */
        BUTTON,
        /** A part with a ground of its own that TGUI still draws, so its text keeps TGUI's colour. */
        TGUI
    }

    private static final int RGB = 0xFFFFFF;

    /** The chosen tab's text, which TGUI draws a little off white. */
    private static final int TAB_TEXT = 0xD9E6F2;

    /** How much of a greyed out button's texture shows: as much as of TGUI's own. */
    private static final float DISABLED = 0.5f;

    private SkinnedWindows() {}

    /** The skin of the window on screen; null if no datapack gives it one. */
    public static @Nullable WindowSkin current() {
        Screen screen = Minecraft.getInstance().screen;
        ResourceLocation window = null;
        if (screen instanceof TankScreen) {
            window = WindowSkins.GAS_TANK;
        } else if (screen instanceof TguiScreen<?> device) {
            window = BuiltInRegistries.MENU.getKey(device.getMenu().getType());
        }
        return window == null ? null : WindowSkins.of(window);
    }

    /** Whether a skin has a texture for a part, and the player's resource packs have the image. */
    public static boolean has(@Nullable WindowSkin skin, Part part) {
        ResourceLocation texture = skin == null ? null : skin.textures().get(part);
        return texture != null
                && !Minecraft.getInstance()
                        .getGuiSprites()
                        .getSprite(texture)
                        .contents()
                        .name()
                        .equals(MissingTextureAtlasSprite.getLocation());
    }

    /**
     * Draws a part with the skin's texture.
     *
     * @return whether it did; if not, TGUI draws the part
     */
    public static boolean draw(
            @Nullable WindowSkin skin, Part part, GuiGraphics g, int x, int y, int w, int h, boolean enabled) {
        if (!has(skin, part)) {
            return false;
        }
        RenderSystem.enableBlend();
        g.setColor(1, 1, 1, enabled ? 1 : DISABLED);
        g.blitSprite(skin.textures().get(part), x, y, w, h);
        g.setColor(1, 1, 1, 1);
        RenderSystem.disableBlend();
        return true;
    }

    /** Which part a button is. */
    public static Part button(Ui.Tone tone, boolean hovered) {
        return switch (tone) {
            case DEFAULT -> hovered ? Part.BUTTON_HOVERED : Part.BUTTON;
            case SELECTED -> Part.BUTTON_SELECTED;
            case CAUTION -> Part.BUTTON_CAUTION;
            case DANGER -> Part.BUTTON_DANGER;
        };
    }

    /**
     * The colour a piece of text is drawn in: the skin's for its kind, as opaque as TGUI has it, so
     * dimmed text stays dimmed. A colour that says something, such as a warning's, is kept.
     *
     * @param colour TGUI's colour, ARGB
     */
    public static int textColour(@Nullable WindowSkin skin, int colour, Ui.Face face, Ground ground) {
        if (skin == null || ground == Ground.TGUI) {
            return colour;
        }
        int rgb = colour & RGB;
        Text kind;
        if (rgb == RGB) {
            kind = ground == Ground.BUTTON ? Text.BUTTON : face == Ui.Face.TITLE ? Text.TITLE : Text.TEXT;
        } else if (rgb == (Ui.LABEL & RGB)) {
            kind = Text.LABEL;
        } else if (rgb == TAB_TEXT) {
            kind = Text.TEXT;
        } else {
            return colour;
        }
        Integer own = skin.textColors().get(kind);
        return own == null ? colour : colour & ~RGB | own & RGB;
    }
}
