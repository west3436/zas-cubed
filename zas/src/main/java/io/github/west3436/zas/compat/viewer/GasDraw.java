package io.github.west3436.zas.compat.viewer;

import io.github.west3436.ss13.compat.viewer.ViewerDraw;
import io.github.west3436.ss13.compat.viewer.ViewerLayout;
import io.github.west3436.zas.ZasMod;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * Draws a gas as the viewers show it, so both draw it alike; the rest of a page is SS13 Framework's
 * {@link ViewerDraw}'s. Client only: a plugin calls this from the methods its viewer calls to draw,
 * never while it registers.
 */
public final class GasDraw {
    /** A gas's icon, 16 by 16, white, which is drawn in the gas's colour. */
    public static final ResourceLocation GAS =
            ResourceLocation.fromNamespaceAndPath(ZasMod.MOD_ID, "textures/gui/viewer/gas.png");

    private GasDraw() {}

    /** A reaction's page, measured with the game's font. */
    public static ViewerLayout.Page<GasStack> page(ReactionEntry entry) {
        return GasPages.reaction(entry, ViewerDraw::width);
    }

    /** A gas's page, measured with the game's font. */
    public static ViewerLayout.Page<GasStack> page(GasEntry gas) {
        return GasPages.gas(gas, ViewerDraw::width);
    }

    /** A gas's name. */
    public static Component name(GasEntry gas) {
        return Component.translatable(gas.nameKey());
    }

    /**
     * Draws a gas in a 16 by 16 square: its icon in its colour, and its amount in the corner, as an
     * item's count is, unless there is one of it.
     */
    public static void gas(GuiGraphics graphics, GasStack stack, int x, int y) {
        int colour = stack.gas().colour();
        graphics.setColor((colour >> 16 & 0xFF) / 255f, (colour >> 8 & 0xFF) / 255f, (colour & 0xFF) / 255f, 1f);
        graphics.blit(GAS, x, y, 0, 0, 16, 16, 16, 16);
        graphics.setColor(1f, 1f, 1f, 1f);
        if (stack.amount() != 1) {
            ViewerDraw.amount(graphics, stack.amount(), x, y);
        }
    }

    /** Draws the reactions' icon, a flask, in a 16 by 16 square. */
    public static void reactionsIcon(GuiGraphics graphics, int x, int y) {
        graphics.blit(
                GasIcons.SHEET,
                x,
                y,
                GasIcons.REACTIONS_U,
                GasIcons.REACTIONS_V,
                16,
                16,
                GasIcons.SHEET_WIDTH,
                GasIcons.SHEET_HEIGHT);
    }

    /**
     * What shows when the pointer is over a gas: its name and formula, and its id when the player
     * has advanced tooltips on.
     */
    public static List<Component> tooltip(GasStack stack, boolean advanced) {
        GasEntry gas = stack.gas();
        List<Component> out = new ArrayList<>();
        out.add(name(gas));
        out.add(Component.literal(gas.formula()).withStyle(ChatFormatting.GRAY));
        if (advanced) {
            out.add(Component.literal(gas.id()).withStyle(ChatFormatting.DARK_GRAY));
        }
        return out;
    }
}
