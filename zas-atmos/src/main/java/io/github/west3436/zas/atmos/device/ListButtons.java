package io.github.west3436.zas.atmos.device;

import io.github.west3436.ss13.device.RedstoneControl;

/**
 * The button ids of a window's list that has an entry for each gas the server defines, however many
 * that is. They run on from the list's first, past those of the redstone setting, which are the same
 * in every window (CONT-170).
 */
public final class ListButtons {
    private static final int REDSTONE_BUTTONS = RedstoneControl.LAST_BUTTON - RedstoneControl.FIRST_BUTTON + 1;

    private ListButtons() {}

    /**
     * The button of an entry.
     *
     * @param first the first entry's button, below the redstone setting's
     * @param index the entry's place in the list
     * @return its button's id
     */
    public static int button(int first, int index) {
        int id = first + index;
        return id < RedstoneControl.FIRST_BUTTON ? id : id + REDSTONE_BUTTONS;
    }

    /**
     * The entry a button stands for.
     *
     * @param first the first entry's button, below the redstone setting's
     * @param id the button's id
     * @return the entry's place in the list, which may be past its end, or -1 for a button of no entry
     */
    public static int index(int first, int id) {
        if (id < first || RedstoneControl.isButton(id)) {
            return -1;
        }
        return id < RedstoneControl.FIRST_BUTTON ? id - first : id - first - REDSTONE_BUTTONS;
    }
}
