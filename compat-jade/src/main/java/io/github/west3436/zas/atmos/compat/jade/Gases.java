package io.github.west3436.zas.atmos.compat.jade;

import io.github.west3436.ss13.compat.jade.PartKind;
import io.github.west3436.ss13.compat.jade.Reading;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The gases of a single body in a reading (COMPAT-031). A device with several bodies, a room's reading
 * and a vacuum have none.
 *
 * @param shares the gases, at most {@value #MOST}, in the order they are shown
 */
record Gases(List<Share> shares) implements Reading.Part {
    /** The most gases a reading lists. */
    static final int MOST = 4;

    /** How they are sent: a count, then each gas's id and share. */
    static final PartKind<Gases> KIND = PartKind.of(
            Gases.class,
            (gases, out) -> {
                out.writeByte(gases.shares().size());
                for (Share share : gases.shares()) {
                    out.writeUTF(share.gas());
                    out.writeFloat(share.fraction());
                }
            },
            in -> {
                int count = in.readUnsignedByte();
                if (count > MOST) {
                    throw new IOException(count + " gases");
                }
                List<Share> shares = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    shares.add(new Share(in.readUTF(), in.readFloat()));
                }
                return new Gases(shares);
            });

    /**
     * A gas's share of a body.
     *
     * @param gas the gas's id
     * @param fraction its share of the moles, above 0 and at most 1
     */
    record Share(String gas, float fraction) {
        Share {
            Objects.requireNonNull(gas, "gas");
        }

        /**
         * The share as a whole number of percent, without the sign. A gas is only listed from half a
         * percent up, so it never reads 0.
         */
        String percent() {
            return String.valueOf(Math.max(1, Math.round(fraction * 100)));
        }
    }

    Gases {
        shares = List.copyOf(shares);
        if (shares.size() > MOST) {
            throw new IllegalArgumentException(shares.size() + " gases");
        }
    }
}
