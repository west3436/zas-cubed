package io.github.west3436.zas.atmos.compat.jade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.west3436.ss13.compat.jade.Leads;
import io.github.west3436.ss13.compat.jade.Output;
import io.github.west3436.ss13.compat.jade.Reading;
import io.github.west3436.ss13.compat.jade.Row;
import io.github.west3436.ss13.compat.jade.Rows;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The devices' readings as the bytes Jade carries (COMPAT-030, COMPAT-031). SS13 Framework's own tests
 * cover its rows and outputs; these cover this mod's leads and gases among them.
 */
class DeviceCodecTest {
    private static final Reading PIPE = Reading.of(
            Rows.of(new Row(Leads.BODY, 101.325F, 293.15F)),
            new Gases(Shares.of(Map.of("zas:nitrogen", 79.0, "zas:oxygen", 21.0))));

    private static final Reading FILTER = Reading.of(
            new Row(Leads.IN, 250F, 300F), new Row(Leads.OUT, 0F, Float.NaN), new Row(Leads.SIDE, 12.5F, 280F));

    private static final Reading ELECTROLYZER = Reading.of(
            new Row(GasLead.GAS, "zas:oxygen", 10F, 293.15F), new Row(GasLead.GAS, "zas:hydrogen", 20F, 293.15F));

    private static final Reading HEATER = Reading.of(new Row(Leads.BODY, Float.NaN, 295F));

    private static final Reading MINER =
            Reading.of(Rows.of(new Row(Leads.BODY, 87F, Float.NaN)), new GasMade("zas:nitrogen"));

    private static final Reading TEG = Reading.of(
            Rows.of(new Row(GasLead.HOT, 480F, 650F), new Row(GasLead.COLD, 210F, 250F)),
            new Output(Float.NaN, 231.5F));

    private static final Reading TURBINE = Reading.of(
            Rows.of(new Row(Leads.IN, 900F, 1200F), new Row(Leads.OUT, 101F, Float.NaN)), new Output(3150F, 1800F));

    /** The longest the adapter makes: a tank with the longest id, holding four gases with long ids. */
    private static final Reading LARGEST = Reading.of(
            Rows.of(new Row(Leads.ITEM, "zas_atmos:emergency_oxygen_tank", 1013.25F, 293.15F)),
            new Gases(Shares.of(Map.of(
                    "zas:carbon_dioxide", 1.0,
                    "zas:carbon_monoxide", 1.0,
                    "zas:nitrous_oxide", 1.0,
                    "zas:water_vapor", 1.0))));

    @Test
    void compat_030_every_kind_of_reading_comes_back_as_it_went() {
        for (Reading reading : List.of(PIPE, FILTER, ELECTROLYZER, HEATER, MINER, TEG, TURBINE, LARGEST)) {
            assertEquals(Optional.of(reading), DeviceCodec.CODEC.decode(DeviceCodec.CODEC.encode(reading)));
        }
    }

    @Test
    void compat_030_a_reading_is_a_few_dozen_bytes() {
        assertEquals(48, DeviceCodec.CODEC.encode(PIPE).length);
        assertTrue(DeviceCodec.CODEC.encode(LARGEST).length < 200, "the largest reading");
    }

    @Test
    void compat_031_bytes_that_are_no_reading_decode_to_nothing() {
        byte[] good = DeviceCodec.CODEC.encode(PIPE);
        assertEquals(Optional.empty(), DeviceCodec.CODEC.decode(Arrays.copyOf(good, good.length - 1)), "cut short");
        assertEquals(Optional.empty(), DeviceCodec.CODEC.decode(Arrays.copyOf(good, good.length + 1)), "too long");
        byte[] manyGases = good.clone();
        // A count of parts, the rows' kind, their count, a lead and two floats, and the gases' kind.
        int count = 1 + 1 + 1 + 1 + 8 + 1;
        assertEquals(2, manyGases[count], "the count of gases");
        manyGases[count] = (byte) (Gases.MOST + 1);
        assertEquals(Optional.empty(), DeviceCodec.CODEC.decode(manyGases), "more gases than a reading has");
    }
}
