package io.github.west3436.zas.compat.viewer;

import io.github.west3436.ss13.compat.viewer.Icon;
import io.github.west3436.zas.ZasMod;
import net.minecraft.resources.ResourceLocation;

/**
 * The icons SS13 Framework's sheet has no place for, on a sheet of this mod's: two gas tags', and the
 * reactions' own.
 */
public final class GasIcons {
    /** The sheet. */
    public static final ResourceLocation SHEET =
            ResourceLocation.fromNamespaceAndPath(ZasMod.MOD_ID, "textures/gui/viewer/icons.png");

    /** The sheet's width. */
    public static final int SHEET_WIDTH = 64;

    /** The sheet's height. */
    public static final int SHEET_HEIGHT = 32;

    /** The oxidizer tag. */
    public static final Icon OXIDIZER = new Icon(SHEET, 10, 20, SHEET_WIDTH, SHEET_HEIGHT);

    /** The toxic tag. */
    public static final Icon TOXIC = new Icon(SHEET, 20, 20, SHEET_WIDTH, SHEET_HEIGHT);

    /** Where the reactions' icon, a flask 16 by 16, is on the sheet. */
    public static final int REACTIONS_U = 48;

    public static final int REACTIONS_V = 16;

    private GasIcons() {}
}
