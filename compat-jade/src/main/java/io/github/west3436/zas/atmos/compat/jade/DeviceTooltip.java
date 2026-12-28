package io.github.west3436.zas.atmos.compat.jade;

import io.github.west3436.ss13.client.tgui.Ui;
import io.github.west3436.ss13.compat.jade.ReadoutTooltip;
import io.github.west3436.zas.atmos.client.GasParts;
import io.github.west3436.zas.atmos.gas.GasCodecs;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import snownee.jade.api.ITooltip;
import snownee.jade.api.ui.IElement;
import snownee.jade.api.ui.IElementHelper;

/**
 * The readout's client part (COMPAT-030, COMPAT-031). SS13 Framework draws the pressures, the
 * temperatures, the speed and the power; this draws the gases. A single body of gas has a bar of its
 * gases' shares, in the device windows' colours, and a line for each gas listed. There are no words but
 * the gases' names. Client only.
 */
final class DeviceTooltip {
    private DeviceTooltip() {}

    /** The tooltip, to register with Jade. */
    static ReadoutTooltip create() {
        return ReadoutTooltip.builder(DeviceReadout.DATA)
                .lead(GasLead.GAS, row -> new Swatch(GasParts.colour(row.id())))
                // The colours of the two words in the generator's own window.
                .lead(GasLead.HOT, row -> new Swatch(Ui.ORANGE))
                .lead(GasLead.COLD, row -> new Swatch(Ui.BLUE))
                .part(Gases.class, DeviceTooltip::gases)
                .part(GasMade.class, DeviceTooltip::made)
                .build();
    }

    private static void gases(ITooltip tooltip, Gases gases) {
        IElementHelper elements = IElementHelper.get();
        tooltip.add(new ShareBar(gases.shares()));
        for (Gases.Share share : gases.shares()) {
            ResourceLocation gas = ResourceLocation.tryParse(share.gas());
            if (gas == null) {
                continue;
            }
            List<IElement> line = new ArrayList<>(gas(elements, gas));
            line.add(elements.spacer(ReadoutTooltip.WIDE_GAP, ReadoutTooltip.ICON));
            tooltip.add(line);
            Component percent = Component.translatable("gui.zas_atmos.device.percent", share.percent());
            tooltip.append(elements.text(percent).align(IElement.Align.RIGHT));
        }
    }

    private static void made(ITooltip tooltip, GasMade made) {
        ResourceLocation gas = ResourceLocation.tryParse(made.gas());
        if (gas != null) {
            tooltip.add(gas(IElementHelper.get(), gas));
        }
    }

    /** A gas's colour and name. */
    private static List<IElement> gas(IElementHelper elements, ResourceLocation gas) {
        return List.of(
                new Swatch(GasParts.colour(gas.toString())),
                elements.spacer(ReadoutTooltip.GAP, ReadoutTooltip.ICON),
                elements.text(GasCodecs.name(gas)));
    }
}
