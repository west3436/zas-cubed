package io.github.west3436.zas.compat.viewer;

import io.github.west3436.ss13.compat.viewer.ViewerNumbers;

/** The numbers only gases and reactions have, written as SS13 Framework's {@link ViewerNumbers} writes the rest. */
final class GasNumbers {
    private GasNumbers() {}

    /** An energy for each mole, given in J/mol, as a number of kJ/mol. */
    static String kilojoules(double joules) {
        return ViewerNumbers.number(Math.abs(joules) / 1000, 2);
    }

    /** A molar mass, given in kg/mol, as a number of g/mol. */
    static String grams(double kilograms) {
        return ViewerNumbers.number(kilograms * 1000, 3);
    }

    /**
     * The share of the reactants a first-order rate constant converts in one second, as a number of
     * percent: 1 − e^(−k).
     */
    static String shareInOneSecond(double perSecond) {
        return ViewerNumbers.significant(-Math.expm1(-perSecond) * 100, 2);
    }
}
