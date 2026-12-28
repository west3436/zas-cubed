package io.github.west3436.zas.atmos.compat.jade;

import io.github.west3436.ss13.compat.jade.PartKind;
import io.github.west3436.ss13.compat.jade.Reading;
import java.util.Objects;

/**
 * The gas a device makes, such as the one a gas miner is set to.
 *
 * @param gas the gas's id
 */
record GasMade(String gas) implements Reading.Part {
    /** How it is sent: its id. */
    static final PartKind<GasMade> KIND =
            PartKind.of(GasMade.class, (made, out) -> out.writeUTF(made.gas()), in -> new GasMade(in.readUTF()));

    GasMade {
        Objects.requireNonNull(gas, "gas");
    }
}
