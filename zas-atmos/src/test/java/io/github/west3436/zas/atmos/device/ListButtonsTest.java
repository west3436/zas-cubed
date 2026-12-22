package io.github.west3436.zas.atmos.device;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.west3436.ss13.device.RedstoneControl;
import io.github.west3436.zas.atmos.filter.FilterMenu;
import io.github.west3436.zas.atmos.miner.GasMinerMenu;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The buttons of the lists that grow with the server's gases: the filter's and the gas miner's. */
class ListButtonsTest {
    private static final int ENTRIES = 300;

    /** A pack with more than 94 gases had entries on the redstone setting's buttons. */
    @Test
    void each_entry_has_a_button_of_its_own_that_is_not_the_redstone_settings() {
        for (int first : new int[] {FilterMenu.OPTION, GasMinerMenu.GAS}) {
            Set<Integer> seen = new HashSet<>();
            for (int i = 0; i < ENTRIES; i++) {
                int id = ListButtons.button(first, i);
                assertFalse(RedstoneControl.isButton(id), "entry " + i + " is on the redstone button " + id);
                assertTrue(seen.add(id), "entry " + i + " shares button " + id);
                assertEquals(i, ListButtons.index(first, id), "the entry of button " + id);
            }
        }
    }

    @Test
    void the_filter_and_the_miner_use_them() {
        for (int i = 0; i < ENTRIES; i++) {
            assertEquals(ListButtons.button(FilterMenu.OPTION, i), FilterMenu.optionButton(i));
            assertEquals(ListButtons.button(GasMinerMenu.GAS, i), GasMinerMenu.gasButton(i));
        }
    }

    @Test
    void a_button_of_no_entry_has_no_place() {
        assertEquals(-1, ListButtons.index(FilterMenu.OPTION, FilterMenu.OPTION - 1));
        for (int id = RedstoneControl.FIRST_BUTTON; id <= RedstoneControl.LAST_BUTTON; id++) {
            assertEquals(-1, ListButtons.index(FilterMenu.OPTION, id), "redstone button " + id);
        }
    }
}
