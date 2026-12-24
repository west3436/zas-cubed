package io.github.west3436.zas.atmos.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * {@code UiMixin} fits the SS13 Framework that ZAS³ is built with. None of its hooks is required in the
 * game, and no test starts a client, so one that no longer fits would otherwise go unseen: the windows
 * would only stop showing part of a skin.
 *
 * <p>It reads the mixin's own annotations: each method they name is in {@code Ui} once, each call they
 * name is in that method, and each shadowed member exists.
 */
class UiMixinTest {
    private static final String UI = "io/github/west3436/ss13/client/tgui/Ui";
    private static final String MIXIN = "io/github/west3436/zas/atmos/mixin/UiMixin";

    private static ClassNode read(String name) throws IOException {
        try (InputStream in = UiMixinTest.class.getResourceAsStream("/" + name + ".class")) {
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, 0);
            return node;
        }
    }

    private static List<AnnotationNode> annotations(List<AnnotationNode> visible, List<AnnotationNode> invisible) {
        return Stream.of(visible, invisible)
                .filter(list -> list != null)
                .flatMap(List::stream)
                .toList();
    }

    /** An annotation's value by its name, as a list; empty if it isn't given. */
    private static List<?> values(AnnotationNode annotation, String name) {
        for (int i = 0; annotation.values != null && i < annotation.values.size(); i += 2) {
            if (annotation.values.get(i).equals(name)) {
                Object value = annotation.values.get(i + 1);
                return value instanceof List<?> list ? list : List.of(value);
            }
        }
        return List.of();
    }

    /** The one method of {@code Ui} a hook names, by its name or its name and descriptor. */
    private static MethodNode target(ClassNode ui, String named) {
        List<MethodNode> found = ui.methods.stream()
                .filter(m -> named.contains("(") ? named.equals(m.name + m.desc) : named.equals(m.name))
                .toList();
        assertEquals(1, found.size(), "methods of Ui that match " + named);
        return found.getFirst();
    }

    private static long calls(MethodNode method, String named) {
        return Stream.of(method.instructions.toArray())
                .filter(insn -> insn instanceof MethodInsnNode call
                        && named.equals("L" + call.owner + ";" + call.name + call.desc))
                .count();
    }

    @Test
    void every_hook_fits_the_framework_we_build_with() throws IOException {
        ClassNode ui = read(UI);
        List<String> hooked = new ArrayList<>();
        for (MethodNode handler : read(MIXIN).methods) {
            for (AnnotationNode a : annotations(handler.visibleAnnotations, handler.invisibleAnnotations)) {
                for (Object named : values(a, "method")) {
                    MethodNode target = target(ui, (String) named);
                    for (Object at : values(a, "at")) {
                        AnnotationNode point = (AnnotationNode) at;
                        for (Object call : values(point, "target")) {
                            int ordinal = values(point, "ordinal").stream()
                                    .mapToInt(o -> (Integer) o)
                                    .findFirst()
                                    .orElse(0);
                            assertTrue(
                                    calls(target, (String) call) > ordinal,
                                    handler.name + ": " + target.name + " doesn't call " + call);
                        }
                    }
                    hooked.add(target.name);
                }
            }
        }
        assertTrue(
                hooked.containsAll(List.of(
                        "begin",
                        "frame",
                        "section",
                        "slot",
                        "lockedSlot",
                        "button",
                        "draw",
                        "split",
                        "field",
                        "drawTooltip",
                        "notice")),
                "hooked: " + hooked);
    }

    @Test
    void every_shadowed_member_is_there() throws IOException {
        ClassNode ui = read(UI);
        ClassNode mixin = read(MIXIN);
        List<String> shadowed = new ArrayList<>();
        mixin.fields.stream()
                .filter(f -> shadows(annotations(f.visibleAnnotations, f.invisibleAnnotations)))
                .forEach(f -> shadowed.add(f.name + " " + f.desc));
        mixin.methods.stream()
                .filter(m -> shadows(annotations(m.visibleAnnotations, m.invisibleAnnotations)))
                .forEach(m -> shadowed.add(m.name + " " + m.desc));
        assertEquals(2, shadowed.size(), "shadowed: " + shadowed);
        List<String> members = Stream.concat(
                        ui.fields.stream().map(f -> f.name + " " + f.desc),
                        ui.methods.stream().map(m -> m.name + " " + m.desc))
                .toList();
        assertTrue(members.containsAll(shadowed), "not all in Ui: " + shadowed);
    }

    private static boolean shadows(List<AnnotationNode> annotations) {
        return annotations.stream().anyMatch(a -> a.desc.equals("Lorg/spongepowered/asm/mixin/Shadow;"));
    }

    /** The hook that recolours text takes the third whole number {@code draw} is given: its colour. */
    @Test
    void the_colour_is_where_the_text_hook_looks() throws IOException {
        assertEquals(
                "(Lnet/minecraft/util/FormattedCharSequence;FIIIL" + UI + "$Face;)V", target(read(UI), "draw").desc);
    }
}
