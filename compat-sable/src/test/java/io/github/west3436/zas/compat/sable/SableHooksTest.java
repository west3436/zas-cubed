package io.github.west3436.zas.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** COMPAT-100: a hook that doesn't apply to a newer Sable is warned of. Sable isn't here to load. */
class SableHooksTest {
    @Test
    void compat_100_a_hook_applies_only_where_its_method_is_unchanged() {
        assertEquals(List.of(SableHooks.Hook.values()), SableHooks.missing(), "before any class loads");
        String helper = SableHooks.Hook.MOVE.target;
        SableHooks.applying(helper, "moveBlocks(Ljava/lang/Iterable;)V"::equals);
        SableHooks.applying("dev.ryanhcode.sable.SomethingElse", method -> true);
        assertEquals(List.of(SableHooks.Hook.values()), SableHooks.missing(), "with the method changed");
        SableHooks.applying(helper, SableHooks.MOVE_BLOCKS::equals);
        assertEquals(List.of(SableHooks.Hook.SAVE), SableHooks.missing());
        SableHooks.applying(SableHooks.Hook.SAVE.target, SableHooks.SAVE_PLOT::equals);
        assertTrue(SableHooks.allApplied());
    }

    @Test
    void compat_100_the_warning_says_what_is_lost() {
        assertNull(SableHooks.warning("2.0.6", List.of()));
        String one = SableHooks.warning("9.9.9", List.of(SableHooks.Hook.SAVE));
        assertTrue(one.contains("Sable 9.9.9") && one.contains(SableHooks.Hook.SAVE.without), one);
        assertFalse(one.contains(SableHooks.Hook.MOVE.without), one);
        String both = SableHooks.warning("9.9.9", List.of(SableHooks.Hook.values()));
        assertTrue(both.contains(SableHooks.Hook.SAVE.without) && both.contains(SableHooks.Hook.MOVE.without), both);
    }
}
