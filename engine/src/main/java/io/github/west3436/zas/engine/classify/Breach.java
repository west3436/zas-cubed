package io.github.west3436.zas.engine.classify;

import java.util.Objects;

/**
 * What a breach of zones opens onto: one region of unzoned cells, classified (GEO-023, GEO-025,
 * GEO-026). {@link BreachResolver#classify} plans these; {@link BreachResolver#apply} carries out
 * what the engine does for each.
 *
 * <p>The arrays are owned by the breach and must not be modified.
 */
public sealed interface Breach {
    /** The unzoned cells next to the zones that lie in this region, sorted ascending. */
    long[] seeds();

    /** The ids of the zones that open onto this region, sorted ascending. */
    long[] zones();

    /**
     * The region is an enclosed pocket: it joins the zones, bringing ambient gas (GEO-023).
     *
     * @param region the pocket's cells and volume
     */
    record Pocket(long[] seeds, long[] zones, FillResult.Enclosed region) implements Breach {
        public Pocket {
            Objects.requireNonNull(seeds, "seeds");
            Objects.requireNonNull(zones, "zones");
            Objects.requireNonNull(region, "region");
        }
    }

    /**
     * The region is open: the openings are ambient edges of the zones, and the zones vent through
     * them (GEO-025). The zone graph already counts every opening onto an unzoned cell as an
     * ambient connection, so nothing more needs doing; once the zone is nearly equivalent to the
     * ambient, {@link io.github.west3436.zas.engine.zone.ZoneGraph#exchange()} dissolves it
     * (CORE-076).
     *
     * <p>A vent found without a fill (GEO-021, GEO-027) has seen only its one seed and the zones beside
     * it, so another seed of the region gets a vent of its own. Since a vent changes nothing, that makes
     * no difference.
     *
     * @param reason why the region is open
     */
    record Vent(long[] seeds, long[] zones, FillResult.Open.Reason reason) implements Breach {
        public Vent {
            Objects.requireNonNull(seeds, "seeds");
            Objects.requireNonNull(zones, "zones");
            Objects.requireNonNull(reason, "reason");
        }
    }

    /**
     * The region reaches sections the worker doesn't have (GEO-024). The zones must pause (GEO-030)
     * until the region can be classified (GEO-026): the caller pauses them and classifies the seeds
     * again once the missing sections arrive. While paused they must not exchange across the opening,
     * which the graph counts as an ambient connection.
     *
     * @param missingSections the sections the region reaches that the view doesn't hold, sorted by
     *     {@link io.github.west3436.zas.engine.SectionKeys#compare}; from a hold made with no fill
     *     (GEO-021), only the ones in its one seed's column
     * @param reachedSections the sections of the cells the fill visited, in no useful order; empty if
     *     it visited none, as with a seed in a missing section or a hold made with no fill
     */
    record Hold(long[] seeds, long[] zones, long[] missingSections, long[] reachedSections) implements Breach {
        public Hold {
            Objects.requireNonNull(seeds, "seeds");
            Objects.requireNonNull(zones, "zones");
            Objects.requireNonNull(missingSections, "missingSections");
            Objects.requireNonNull(reachedSections, "reachedSections");
        }
    }
}
