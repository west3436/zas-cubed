package io.github.west3436.zas.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.west3436.zas.compat.AdapterHooks.Hook;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** COMPAT-002: a mixin that can't apply to a newer target is warned of. */
class AdapterHooksTest {
    private static final Hook BREATHE = new Hook("example", "example.Air", "breathe(I)V", null, "nobody breathes");
    private static final Hook BURN = new Hook("example", "example.Fire", "burn", "smoke()V", "nothing burns");
    private static final Hook GLOW = new Hook("example", "example.Fire", "glow", null, "nothing burns");

    /** A class with one method, which makes one call. */
    private static ClassNode node(String name, String descriptor, String called) {
        MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC, name, descriptor, null, null);
        method.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "example/Other", called, "()V"));
        ClassNode node = new ClassNode();
        node.methods.add(method);
        return node;
    }

    @Test
    void compat_002_a_hook_fits_only_where_its_method_and_call_are_unchanged() {
        assertTrue(AdapterHooks.fits(BREATHE, node("breathe", "(I)V", "smoke")));
        assertFalse(AdapterHooks.fits(BREATHE, node("breathe", "(J)V", "smoke")), "another descriptor");
        assertTrue(AdapterHooks.fits(BURN, node("burn", "(J)V", "smoke")));
        assertFalse(AdapterHooks.fits(BURN, node("burn", "(J)V", "glow")), "the call gone");
        assertFalse(AdapterHooks.fits(BURN, node("flare", "()V", "smoke")), "the method gone");
    }

    @Test
    void compat_002_the_warning_says_once_what_is_lost() {
        assertNull(AdapterHooks.warning("Example 1.0", List.of()));
        String one = AdapterHooks.warning("Example 9.9", List.of(BREATHE));
        assertTrue(one.contains("Example 9.9") && one.contains(BREATHE.without()), one);
        assertFalse(one.contains(BURN.without()), one);
        String both = AdapterHooks.warning("Example 9.9", List.of(BURN, GLOW));
        assertEquals(both.indexOf(BURN.without()), both.lastIndexOf(BURN.without()), both);
    }
}
