package io.github.west3436.zas.provider;

import com.google.common.collect.MapMaker;
import io.github.west3436.zas.api.gas.GasMixture;
import io.github.west3436.zas.engine.gas.GasRegistry;
import io.github.west3436.zas.engine.scheduler.ZoneView;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;

/**
 * The mixtures the API gives for published zones (API-010, API-011). A {@link ZoneView} never
 * changes, and every breather, device and readout in its room asks for the same one until the next
 * atmos tick, so each view's mixture is made once and kept for as long as the view is. Any thread.
 */
final class ZoneMixtures {
    /** By identity, and dropped with the view. */
    private static final Map<ZoneView, GasMixture> MIXTURES =
            new MapMaker().weakKeys().makeMap();

    /** Each registry's gas ids, by index. */
    private static final Map<GasRegistry, ResourceLocation[]> IDS =
            new MapMaker().weakKeys().makeMap();

    private ZoneMixtures() {}

    /**
     * A zone's whole mixture.
     *
     * @param registry the registry the view's moles are indexed by, that of the table it is from
     */
    static GasMixture of(ZoneView zone, GasRegistry registry) {
        return MIXTURES.computeIfAbsent(zone, z -> make(z, ids(registry)));
    }

    private static GasMixture make(ZoneView zone, ResourceLocation[] ids) {
        Map<ResourceLocation, Double> moles = new HashMap<>();
        for (int i = 0; i < zone.gasCount(); i++) {
            double n = zone.moles(i);
            if (n > 0) {
                moles.put(ids[i], n);
            }
        }
        return new GasMixture(moles, zone.temperature(), zone.volume());
    }

    private static ResourceLocation[] ids(GasRegistry registry) {
        return IDS.computeIfAbsent(registry, r -> {
            ResourceLocation[] ids = new ResourceLocation[r.size()];
            for (int i = 0; i < ids.length; i++) {
                ids[i] = ResourceLocation.parse(r.definition(i).id());
            }
            return ids;
        });
    }
}
