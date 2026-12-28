package io.github.west3436.zas.atmos.compat.jade;

import io.github.west3436.ss13.compat.jade.ReadingCodec;
import java.util.List;

/**
 * How a device's reading is sent: SS13 Framework's rows and outputs, and this mod's leads and gases. A
 * pipe of standard air is 48 bytes, and the largest reading under 200. It names no class of Jade's, so
 * it is tested without Jade.
 */
final class DeviceCodec {
    static final ReadingCodec CODEC = new ReadingCodec(List.of(GasLead.values()), List.of(Gases.KIND, GasMade.KIND));

    private DeviceCodec() {}
}
