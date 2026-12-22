package io.github.west3436.zas.engine.scheduler;

import io.github.west3436.zas.engine.gas.GasMixture;
import io.github.west3436.zas.engine.zone.Edge;
import io.github.west3436.zas.engine.zone.Zone;
import io.github.west3436.zas.engine.zone.ZoneGraph;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The state of the zones just before a tick's gas operations, to which a component the server thread
 * rejects goes back (CORE-070, architecture §3.3), and the tick's components, which are what changed
 * since. Part of {@link DimensionEngine}, which keeps it until the next tick.
 */
final class UndoPoint {
    /** The undo point of an engine that hasn't ticked. */
    static final UndoPoint NONE = new UndoPoint(Membership.EMPTY, new GasMixture[0], List.of(), new long[0][]);

    private final Membership zones;
    private final GasMixture[] mixtures;
    private final List<List<String>> pins;
    /** The ids of the zones each zone shared a zone edge with; null once the components are found. */
    private long[][] partners;

    private int[] componentOf = new int[0];
    private List<Component> components = List.of();

    private UndoPoint(Membership zones, GasMixture[] mixtures, List<List<String>> pins, long[][] partners) {
        this.zones = zones;
        this.mixtures = mixtures;
        this.pins = pins;
        this.partners = partners;
    }

    /** Notes the state of every zone now; {@code zones} is their membership now. */
    static UndoPoint of(ZoneGraph graph, Membership zones) {
        if (zones.size() != graph.zoneCount()) {
            throw new IllegalStateException(
                    "zone membership lists " + zones.size() + " zones; the graph has " + graph.zoneCount());
        }
        GasMixture[] copies = new GasMixture[zones.zoneIds.length];
        long[][] partners = new long[zones.zoneIds.length][];
        List<List<String>> pins = new ArrayList<>(zones.zoneIds.length);
        int zi = 0;
        for (Zone z : graph.zones()) {
            if (zones.zoneIds[zi] != z.id()) {
                throw new IllegalStateException("zone membership lists zone " + zones.zoneIds[zi] + " for " + z);
            }
            copies[zi] = z.mixture().copy();
            pins.add(z.pins());
            partners[zi] = partners(z);
            zi++;
        }
        return new UndoPoint(zones, copies, pins, partners);
    }

    /** The components {@link #findComponents} found. */
    List<Component> components() {
        return components;
    }

    /** The component a zone is in, or -1 if it is in none or didn't exist then. */
    int componentOf(long zone) {
        int i = zones.indexOf(zone);
        return i >= 0 ? componentOf[i] : -1;
    }

    /** Puts a component's zones back as they were. */
    void restore(ZoneGraph graph, Component c) {
        // Recreate destroyed zones first: they take their cells back from the zones that absorbed them.
        for (long id : c.zoneIds()) {
            if (graph.zone(id) == null) {
                int i = zones.indexOf(id);
                graph.restoreZone(id, zones.cells(i), mixtures[i], pins.get(i));
            }
        }
        for (long id : c.zoneIds()) {
            int i = zones.indexOf(id);
            graph.restoreMixture(graph.zone(id), mixtures[i]);
            graph.setPins(graph.zone(id), pins.get(i));
        }
    }

    /** The ids of the zones a zone shares a zone edge with, ascending. */
    private static long[] partners(Zone z) {
        long[] out = new long[z.edges().size()];
        int n = 0;
        for (Edge e : z.edges()) {
            Zone other = e.other(z);
            if (other != null) {
                out[n++] = other.id();
            }
        }
        return Arrays.copyOf(out, n);
    }

    /**
     * Groups the zones changed since the undo point: zones whose mixture differs, or that were
     * destroyed (merged or dissolved), linked when they shared a zone edge at the undo point or
     * exchanged heat through a wall this tick.
     * Merges need such an edge, and a zone that absorbs another inherits its edges, so every
     * chain of exchange stays inside one component.
     *
     * @param opZone the zone each operation changed, or 0
     * @param together the zones each move took away, which stay in one component
     * @param exchanged the pairs of zones that exchanged heat through a wall
     */
    List<Component> findComponents(
            ZoneGraph graph, List<GasOp> ops, long[] opZone, List<long[]> together, List<long[]> exchanged) {
        int n = zones.zoneIds.length;
        boolean[] changed = new boolean[n];
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            Zone z = graph.zone(zones.zoneIds[i]);
            changed[i] = z == null || !sameState(z.mixture(), mixtures[i]);
        }
        for (int i = 0; i < n; i++) {
            if (!changed[i]) {
                continue;
            }
            for (long other : partners[i]) {
                int j = zones.indexOf(other);
                if (j >= 0 && changed[j]) {
                    union(parent, i, j);
                }
            }
        }
        // The zones one move carried are linked, so a rejection puts them all back (API-065).
        for (long[] ids : together) {
            int first = zones.indexOf(ids[0]);
            for (long id : ids) {
                int j = zones.indexOf(id);
                if (first >= 0 && j >= 0 && changed[first] && changed[j]) {
                    union(parent, first, j);
                }
            }
        }
        // Zones that exchanged heat through a wall are linked too, so a rejection restores both
        // and energy stays conserved (HEAT-001, architecture §4.8).
        for (long[] pair : exchanged) {
            int i = zones.indexOf(pair[0]);
            int j = zones.indexOf(pair[1]);
            if (i >= 0 && j >= 0 && changed[i] && changed[j]) {
                union(parent, i, j);
            }
        }
        partners = null;
        componentOf = new int[n];
        Arrays.fill(componentOf, -1);
        List<List<Integer>> groups = new ArrayList<>();
        int[] groupOfRoot = new int[n];
        Arrays.fill(groupOfRoot, -1);
        for (int i = 0; i < n; i++) {
            if (!changed[i]) {
                continue;
            }
            int r = find(parent, i);
            if (groupOfRoot[r] < 0) {
                groupOfRoot[r] = groups.size();
                groups.add(new ArrayList<>());
            }
            groups.get(groupOfRoot[r]).add(i);
            componentOf[i] = groupOfRoot[r];
        }
        // Each component's operations, in one pass over them: with heat, every zone in a vacuum
        // changes each tick, so there can be as many components as zones.
        List<List<Long>> seqsOf = new ArrayList<>(groups.size());
        for (int g = 0; g < groups.size(); g++) {
            seqsOf.add(new ArrayList<>());
        }
        for (int i = 0; i < ops.size(); i++) {
            if (opZone[i] != 0) {
                int idx = zones.indexOf(opZone[i]);
                if (idx >= 0 && componentOf[idx] >= 0) {
                    seqsOf.get(componentOf[idx]).add(ops.get(i).seq());
                }
            }
        }
        List<Component> out = new ArrayList<>(groups.size());
        for (int g = 0; g < groups.size(); g++) {
            List<Integer> members = groups.get(g);
            long[] ids = new long[members.size()];
            Set<Long> chunks = new HashSet<>();
            for (int k = 0; k < members.size(); k++) {
                int i = members.get(k);
                ids[k] = zones.zoneIds[i];
                zones.addChunks(i, chunks);
            }
            out.add(new Component(g, ids, sortedArray(chunks), LongArrays.toArray(seqsOf.get(g))));
        }
        components = out;
        return out;
    }

    private static boolean sameState(GasMixture a, GasMixture b) {
        if (Double.compare(a.temperature(), b.temperature()) != 0 || Double.compare(a.volume(), b.volume()) != 0) {
            return false;
        }
        for (int i = 0; i < a.registry().size(); i++) {
            if (Double.compare(a.moles(i), b.moles(i)) != 0) {
                return false;
            }
        }
        return true;
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra != rb) {
            parent[Math.max(ra, rb)] = Math.min(ra, rb);
        }
    }

    private static long[] sortedArray(Set<Long> set) {
        long[] out = new long[set.size()];
        int i = 0;
        for (long v : set) {
            out[i++] = v;
        }
        Arrays.sort(out);
        return out;
    }
}
