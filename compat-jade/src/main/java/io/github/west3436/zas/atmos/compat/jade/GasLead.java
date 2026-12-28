package io.github.west3436.zas.atmos.compat.jade;

import io.github.west3436.ss13.compat.jade.Lead;

/** What stands in front of a row about one gas or one stream of it, beside SS13 Framework's own leads. */
enum GasLead implements Lead {
    /** A port that carries one gas, named by the row's id. */
    GAS(true),
    /** The hotter of a generator's two streams, as it comes in. */
    HOT(false),
    /** The colder of a generator's two streams, as it comes in. */
    COLD(false);

    private final boolean named;

    GasLead(boolean named) {
        this.named = named;
    }

    @Override
    public boolean named() {
        return named;
    }
}
