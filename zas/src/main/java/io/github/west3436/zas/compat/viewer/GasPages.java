package io.github.west3436.zas.compat.viewer;

import io.github.west3436.ss13.compat.viewer.Line;
import io.github.west3436.ss13.compat.viewer.ViewerLayout;
import java.util.function.ToIntFunction;

/**
 * The two kinds of page, as SS13 Framework lays them out. A reaction's reads left to right: what it
 * takes, an arrow, what it gives, with catalysts under the arrow and the conditions, rate and heat in
 * rows of chips below. A gas's has the gas, its name and formula, then its properties as chips.
 *
 * <p>Text is measured with a function, so this needs no font and a test can lay a page out.
 */
public final class GasPages {
    private GasPages() {}

    /**
     * Lays out a reaction.
     *
     * @param textWidth the width of a line of text in pixels
     */
    public static ViewerLayout.Page<GasStack> reaction(ReactionEntry entry, ToIntFunction<Line> textWidth) {
        return ViewerLayout.process(entry.reactants(), entry.catalysts(), entry.products(), entry.chips(), textWidth);
    }

    /**
     * Lays out a gas.
     *
     * @param textWidth the width of a line of text in pixels
     */
    public static ViewerLayout.Page<GasStack> gas(GasEntry gas, ToIntFunction<Line> textWidth) {
        return ViewerLayout.entry(
                GasStack.of(gas),
                Line.keyOr(gas.nameKey(), ""),
                Line.plain(gas.formula()),
                ViewerEntries.properties(gas),
                textWidth);
    }
}
