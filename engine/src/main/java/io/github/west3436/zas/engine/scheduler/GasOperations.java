package io.github.west3436.zas.engine.scheduler;

import io.github.west3436.zas.engine.EngineLog;
import io.github.west3436.zas.engine.SectionKeys;
import io.github.west3436.zas.engine.classify.WorldLimits;
import io.github.west3436.zas.engine.gas.GasConfig;
import io.github.west3436.zas.engine.gas.GasMixture;
import io.github.west3436.zas.engine.gas.GasRegistry;
import io.github.west3436.zas.engine.zone.Zone;
import io.github.west3436.zas.engine.zone.ZoneGraph;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * What a tick does with the batch's {@link GasOp gas operations} (CORE-051 to CORE-058, API-013, API-017,
 * OPS-013): finds each one's target cell, has it classified if it may form a zone there, and applies it.
 * Part of {@link DimensionEngine}, which calls it on its thread in the gas operations phase.
 */
final class GasOperations {
    private final GasRegistry registry;
    private final GasConfig config;
    private final EngineLog log;
    private final SectionMirror mirror;
    private final Classifier classifier;
    private final CellSpace space;
    private final ZoneGraph graph;
    /** The operations waiting for classification, in sequence order. */
    private final List<GasOp> buffered = new ArrayList<>();

    GasOperations(
            GasRegistry registry,
            GasConfig config,
            SectionMirror mirror,
            Classifier classifier,
            CellSpace space,
            ZoneGraph graph) {
        this.registry = registry;
        this.config = config;
        this.log = config.log();
        this.mirror = mirror;
        this.classifier = classifier;
        this.space = space;
        this.graph = graph;
    }

    /** The operations waiting for classification, in sequence order. Not a copy. */
    List<GasOp> buffered() {
        return buffered;
    }

    /** What an operation's target is. */
    enum Route {
        ZONE,
        AMBIENT,
        UNRESOLVED,
        WAIT,
        /** An unpin, which has no target cell. */
        NONE
    }

    /** Where an operation goes: the cell it is at, if any, and what that is. */
    record Target(Route route, long cell) {}

    /**
     * Finds each operation's target, forming a zone where one may and can be formed (CORE-051, CORE-055).
     * Those that wait for sections are kept for the next tick.
     *
     * @param requested the sections to ask for, added to
     */
    Target[] classifyAll(List<GasOp> ops, TreeSet<Long> requested, WorldLimits limits, boolean dimensionPaused) {
        Target[] targets = new Target[ops.size()];
        for (int i = 0; i < ops.size(); i++) {
            GasOp op = ops.get(i);
            if (op.kind() == GasOp.Kind.UNPIN || op.kind() == GasOp.Kind.IGNITE || op.kind() == GasOp.Kind.RESET) {
                // An ignition looks at its position and the neighbours in the hotspot phase, and a
                // reset has already been applied.
                targets[i] = new Target(Route.NONE, CellSpace.NO_CELL);
                continue;
            }
            long cell = space.cellAt(op.block(), op.sub());
            Route route;
            long section = SectionKeys.sectionOfBlockKey(op.block());
            int sy = SectionKeys.y(section);
            if (sy < mirror.minSectionY()
                    || sy > mirror.maxSectionY()
                    || !limits.contains(SectionKeys.blockX(op.block()), SectionKeys.blockZ(op.block()))) {
                route = Route.AMBIENT; // outside the world, which holds no gas (GEO-031)
            } else if (cell == CellSpace.NO_CELL && mirror.section(section) == null) {
                // The target's section isn't mirrored: wait for it, or treat it as unresolved if
                // its chunk isn't loaded (GEO-024) or nothing may be classified (OPS-005).
                if (mirror.isUnloaded(section) || (dimensionPaused && op.triggersZone())) {
                    route = Route.UNRESOLVED;
                } else if (op.triggersZone()) {
                    requested.add(section);
                    route = Route.WAIT;
                } else {
                    route = Route.AMBIENT;
                }
            } else if (cell == CellSpace.NO_CELL) {
                // A position with no cells: the platform resolves a point inside a full block to a
                // neighbour's cell (API-015), so this is a block with no cell next to it, or one
                // that filled in since the call. It holds no gas of its own.
                route = Route.AMBIENT;
            } else if (graph.zoneOf(cell) == null && mirror.isChunkUnloaded(SectionKeys.chunkOf(section))) {
                route = Route.UNRESOLVED; // an unzoned cell in an unloaded chunk (GEO-024)
            } else if (graph.zoneOf(cell) != null) {
                route = Route.ZONE;
            } else if (!op.triggersZone()) {
                route = Route.AMBIENT;
            } else if (dimensionPaused) {
                route = Route.UNRESOLVED; // no zone forms in a paused dimension (OPS-005)
            } else {
                route = classify(op, cell, requested);
            }
            if (route == Route.WAIT) {
                buffered.add(op);
            }
            targets[i] = new Target(route, cell);
        }
        return targets;
    }

    private Route classify(GasOp op, long cell, TreeSet<Long> requested) {
        Classification c = classifier.classify(graph, cell);
        if (c instanceof Classification.Enclosed e) {
            try {
                classifier.zone(graph, e);
                return graph.zoneOf(cell) != null ? Route.ZONE : Route.AMBIENT;
            } catch (IllegalArgumentException ex) {
                log.warn("Classifier returned an enclosure that can't be zoned (" + ex.getMessage() + "); " + op
                        + " goes to the ambient");
                return Route.AMBIENT;
            }
        } else if (c instanceof Classification.Unresolved) {
            return Route.UNRESOLVED;
        } else if (c instanceof Classification.NeedsSections n) {
            for (long k : n.sections()) {
                requested.add(k);
            }
            return Route.WAIT;
        }
        return Route.AMBIENT;
    }

    /**
     * Applies a pin or an unpin (API-017, API-050). A pin at a zoned cell, paused or not, pins that
     * zone, which classification has formed if the cell was enclosed and unzoned; at an open cell,
     * or a cell with no geometry, it pins nothing and reports the ambient; at an unresolved region
     * it pins nothing and reports it unresolved. An unpin takes the owner's pin off every zone in
     * memory. Neither moves gas or belongs to an exchange component.
     *
     * @return the outcome, or null while the pin waits for classification
     */
    OpOutcome applyPin(GasOp op, Target target) {
        double[] none = new double[registry.size()];
        if (op.kind() == GasOp.Kind.UNPIN) {
            graph.unpinEverywhere(op.source());
            return new OpOutcome(op.seq(), OpOutcome.Outcome.AMBIENT, 0, none, 0, -1);
        }
        return switch (target.route()) {
            case WAIT -> null;
            case ZONE -> {
                Zone zone = graph.zoneOf(target.cell());
                graph.pin(zone, op.source());
                yield new OpOutcome(op.seq(), OpOutcome.Outcome.ZONE, zone.id(), none, 0, -1);
            }
            case UNRESOLVED -> new OpOutcome(op.seq(), OpOutcome.Outcome.UNRESOLVED, 0, none, 0, -1);
            case AMBIENT, NONE -> new OpOutcome(op.seq(), OpOutcome.Outcome.AMBIENT, 0, none, 0, -1);
        };
    }

    /**
     * Applies a reset (OPS-013): the zone at the target's cell, whole, reverts to the ambient, and
     * the outcome holds the gas removed. A paused zone keeps its state (GEO-030), so it is left as
     * it was, and reported as paused. Where there is no zone there is nothing to do.
     */
    OpOutcome applyReset(GasOp op) {
        double[] moved = new double[registry.size()];
        long cell = space.cellAt(op.block(), op.sub());
        Zone zone = cell == CellSpace.NO_CELL ? null : graph.zoneOf(cell);
        if (zone == null) {
            return new OpOutcome(
                    op.seq(),
                    OpOutcome.Outcome.AMBIENT,
                    0,
                    moved,
                    graph.ambient().temperature(),
                    -1);
        }
        long id = zone.id();
        double temperature = zone.mixture().temperature();
        if (zone.isPaused()) {
            return new OpOutcome(op.seq(), OpOutcome.Outcome.UNRESOLVED, id, moved, temperature, -1);
        }
        GasMixture gas = graph.reset(zone, op.source());
        for (int i = 0; i < moved.length; i++) {
            moved[i] = gas.moles(i);
        }
        return new OpOutcome(op.seq(), OpOutcome.Outcome.ZONE, id, moved, temperature, -1);
    }

    /**
     * Applies an addition or removal of gas or heat: to its zone, the open air (CORE-053, CORE-057) or an
     * unresolved region.
     *
     * @param opZone set at {@code index} to the zone it changed, if it did
     * @return the outcome, or null while the operation waits for classification
     */
    OpOutcome apply(GasOp op, Target target, List<OpenAirEvent> events, long[] opZone, int index) {
        if (op.kind().isHeat()) {
            return applyHeat(op, target, opZone, index);
        }
        double[] moved = new double[registry.size()];
        int n = Math.min(op.gasCount(), moved.length);
        switch (target.route()) {
            case WAIT:
                return null;
            case ZONE: {
                Zone zone = graph.zoneOf(target.cell());
                if (zone.isPaused()) {
                    return atPausedZone(op, zone, moved, n);
                }
                opZone[index] = zone.id();
                if (op.kind() == GasOp.Kind.ADD) {
                    GasMixture parcel = new GasMixture(registry, config, 1, op.temperature());
                    for (int i = 0; i < n; i++) {
                        if (op.moles(i) > 0) {
                            parcel.setMoles(i, op.moles(i));
                        }
                    }
                    if (graph.add(zone, parcel, op.category())) {
                        for (int i = 0; i < n; i++) {
                            moved[i] = parcel.moles(i);
                        }
                    }
                    return new OpOutcome(op.seq(), OpOutcome.Outcome.ZONE, zone.id(), moved, op.temperature(), -1);
                }
                double temperature = zone.mixture().temperature();
                for (int i = 0; i < n; i++) {
                    if (op.moles(i) > 0) {
                        moved[i] = zone.mixture().removeGas(i, op.moles(i));
                        graph.ledger().record(op.category(), i, -moved[i]);
                    }
                }
                graph.markChanged(zone);
                return new OpOutcome(op.seq(), OpOutcome.Outcome.ZONE, zone.id(), moved, temperature, -1);
            }
            case UNRESOLVED:
            case AMBIENT: {
                boolean open = target.route() == Route.AMBIENT;
                OpOutcome.Outcome outcome = open ? OpOutcome.Outcome.AMBIENT : OpOutcome.Outcome.UNRESOLVED;
                double temperature;
                if (op.kind() == GasOp.Kind.ADD) {
                    // Released to the open air, or voided at an unresolved region (GEO-036).
                    for (int i = 0; i < n; i++) {
                        moved[i] = op.moles(i);
                        if (!open && moved[i] > 0) {
                            graph.ledger().recordVoided(i, moved[i]);
                        }
                    }
                    temperature = op.temperature();
                } else {
                    // The ambient supplies any gas it holds without depleting (CORE-057, GEO-038).
                    GasMixture air = graph.ambient();
                    for (int i = 0; i < n; i++) {
                        moved[i] = air.moles(i) > 0 ? op.moles(i) : 0;
                        if (!open && moved[i] > 0) {
                            graph.ledger().recordSupplied(i, moved[i]);
                        }
                    }
                    temperature = air.temperature();
                }
                if (open && any(moved)) {
                    events.add(new OpenAirEvent(op.seq(), op.block(), op.kind() == GasOp.Kind.ADD, moved, temperature));
                }
                return new OpOutcome(op.seq(), outcome, 0, moved, temperature, -1);
            }
            default:
                throw new AssertionError(target.route());
        }
    }

    /**
     * Adds or removes heat (API-013). In a zone, added heat raises its temperature by ΔE/C, and
     * removed heat lowers it, never below the temperature floor, so less may be delivered; a
     * request the mixture rejects (a temperature that would overflow) applies nothing. At an open
     * point the ambient takes or supplies it all, unchanged (HEAT-010); at a paused zone or an
     * unresolved region it is voided or supplied as gas is (GEO-036, GEO-038), up to what a paused
     * zone holds above the floor. Energy has no ledger: only moles are conserved by the checker
     * (CORE-073).
     *
     * @return the outcome, or null while the operation waits for classification
     */
    private OpOutcome applyHeat(GasOp op, Target target, long[] opZone, int index) {
        double[] none = new double[registry.size()];
        boolean add = op.kind() == GasOp.Kind.ADD_HEAT;
        double joules = op.energy();
        switch (target.route()) {
            case WAIT:
                return null;
            case ZONE: {
                Zone zone = graph.zoneOf(target.cell());
                GasMixture m = zone.mixture();
                if (zone.isPaused()) {
                    double supplied = add ? joules : Math.min(joules, heatAboveFloor(m));
                    return new OpOutcome(
                            op.seq(), OpOutcome.Outcome.UNRESOLVED, zone.id(), none, m.temperature(), -1, supplied);
                }
                opZone[index] = zone.id();
                double applied = add ? m.addThermalEnergy(joules) : m.removeThermalEnergy(joules);
                if (applied > 0) {
                    graph.markChanged(zone);
                }
                return new OpOutcome(op.seq(), OpOutcome.Outcome.ZONE, zone.id(), none, m.temperature(), -1, applied);
            }
            case UNRESOLVED:
                return new OpOutcome(op.seq(), OpOutcome.Outcome.UNRESOLVED, 0, none, 0, -1, joules);
            case AMBIENT:
                return new OpOutcome(
                        op.seq(),
                        OpOutcome.Outcome.AMBIENT,
                        0,
                        none,
                        graph.ambient().temperature(),
                        -1,
                        joules);
            default:
                throw new AssertionError(target.route());
        }
    }

    /** The heat a mixture holds above the temperature floor, in J. */
    private double heatAboveFloor(GasMixture m) {
        return Math.max(0, (m.temperature() - config.temperatureFloor()) * m.heatCapacity());
    }

    /**
     * An operation on a paused zone (GEO-036, GEO-038): an addition is voided, and a removal is
     * supplied at the zone's last-known state, up to what it holds, without depleting it. Neither
     * changes the zone; both are kept by the ledger.
     */
    private OpOutcome atPausedZone(GasOp op, Zone zone, double[] moved, int n) {
        double temperature;
        if (op.kind() == GasOp.Kind.ADD) {
            for (int i = 0; i < n; i++) {
                moved[i] = op.moles(i);
                if (moved[i] > 0) {
                    graph.ledger().recordVoided(i, moved[i]);
                }
            }
            temperature = op.temperature();
        } else {
            GasMixture m = zone.mixture();
            for (int i = 0; i < n; i++) {
                moved[i] = Math.min(op.moles(i), m.moles(i));
                if (moved[i] > 0) {
                    graph.ledger().recordSupplied(i, moved[i]);
                }
            }
            temperature = m.temperature();
        }
        return new OpOutcome(op.seq(), OpOutcome.Outcome.UNRESOLVED, zone.id(), moved, temperature, -1);
    }

    private static boolean any(double[] values) {
        for (double v : values) {
            if (v > 0) {
                return true;
            }
        }
        return false;
    }

    /** What three queues hold together, in sequence order. */
    static List<GasOp> mergeBySeq(List<GasOp> a, List<GasOp> b, List<GasOp> c) {
        List<GasOp> all = new ArrayList<>(a.size() + b.size() + c.size());
        all.addAll(a);
        all.addAll(b);
        all.addAll(c);
        all.sort((x, y) -> Long.compare(x.seq(), y.seq()));
        for (int i = 1; i < all.size(); i++) {
            if (all.get(i).seq() == all.get(i - 1).seq()) {
                throw new IllegalStateException("operation " + all.get(i).seq() + " is queued twice");
            }
        }
        return all;
    }

    /** The outcome of an ignition operation (FIRE-014). */
    OpOutcome ignitionOutcome(GasOp op, Hotspots.Ignition found) {
        double[] none = new double[registry.size()];
        long zone = found.zone() == null ? 0 : found.zone().id();
        OpOutcome.Outcome outcome = switch (found.status()) {
            case IGNITED, BURNING, NOT_FLAMMABLE, NO_SPACE -> OpOutcome.Outcome.ZONE;
            case OPEN -> OpOutcome.Outcome.AMBIENT;
            case PAUSED -> OpOutcome.Outcome.UNRESOLVED;
        };
        double temperature = found.zone() == null
                ? graph.ambient().temperature()
                : found.zone().mixture().temperature();
        return new OpOutcome(
                op.seq(),
                outcome,
                zone,
                none,
                temperature,
                -1,
                0,
                new OpOutcome.Ignition(found.status(), found.block()));
    }
}
