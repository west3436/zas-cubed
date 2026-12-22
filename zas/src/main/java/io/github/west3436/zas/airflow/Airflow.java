package io.github.west3436.zas.airflow;

import io.github.west3436.zas.config.AirflowConfig;
import io.github.west3436.zas.config.HazardConfig;
import io.github.west3436.zas.config.ZasServerConfig;
import io.github.west3436.zas.engine.flow.FlowEdge;
import io.github.west3436.zas.engine.flow.FlowField;
import io.github.west3436.zas.engine.flow.FlowImpact;
import io.github.west3436.zas.engine.flow.FlowSettings;
import io.github.west3436.zas.engine.scheduler.AtmosSnapshot;
import io.github.west3436.zas.engine.scheduler.DimensionPipeline;
import io.github.west3436.zas.engine.scheduler.ZoneView;
import io.github.west3436.zas.life.HazardType;
import io.github.west3436.zas.life.LifeDamage;
import io.github.west3436.zas.life.WornProtection;
import io.github.west3436.zas.mixin.FloatingTicksAccessor;
import io.github.west3436.zas.provider.Frame;
import io.github.west3436.zas.provider.Frames;
import io.github.west3436.zas.provider.PointResolver;
import io.github.west3436.zas.simulation.AtmosService;
import io.github.west3436.zas.simulation.DimensionAtmos;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * Airflow (FLOW-001 to FLOW-006, FLOW-009, FLOW-011 to FLOW-014, FLOW-017 to
 * FLOW-019): pressure differences push entities towards the lower-pressure side of each opening
 * between zones, or between a zone and the open air. Creative players and spectators are never
 * moved ({@link #exempt}, FLOW-018).
 *
 * <p>Each atmos tick the engine exports the edges whose difference reaches the lowest class
 * threshold, with their openings ({@link DimensionPipeline#flows}); here they become a {@link
 * FlowField}, kept until the next atmos tick's. Every game tick, in each dimension where airflow is
 * on:
 *
 * <ul>
 *   <li><b>Entities</b> other than players within range of a 16-block section holding openings
 *       are found with the level's entity lookup, so the cost follows the entities near openings,
 *       not the zones' size (FLOW-006). At most {@code max_entities_per_tick} of them are moved;
 *       beyond that they take turns (FLOW-013). Each is pushed by {@link FlowField#push} at its
 *       class's threshold ({@link AirflowClass}), scaled by (1 − r) for its airflow resistance r
 *       ({@link #resistance}, FLOW-012), unless it is anchored (FLOW-004) or the atmosphere where
 *       it is is unresolved.
 *   <li><b>Players</b> move on their own client, so a server push would rubber-band. Instead, each
 *       atmos tick the server sends each player the openings within reach on edges beside the
 *       player's zone ({@link AirflowSyncPayload}), with the player's resistance, and the client
 *       pushes its own player every game tick with the same code ({@link #apply}, FLOW-017).
 *       When the flow first takes hold
 *       of a player, the server also sends a one-off impulse ({@link AirflowImpulsePayload},
 *       FLOW-009).
 *   <li><b>Crawling</b>: a player the flow carries towards an opening too low to stand in is put
 *       in the swimming pose, so the flow carries it through, and let up once it can stand
 *       ({@link #crawl}, FLOW-019). Both sides do it: the server first, from further off, so it
 *       never refuses the client's move into the opening.
 *   <li><b>Showing the flow</b>: each atmos tick, a player whose nearby airflow changed is sent it
 *       ({@link AirflowEffectsPayload}, {@link VisibleFlows}, DATA-015) for its client's particles
 *       (CLIENT-003). That is separate from the openings that push the player: wider, and sent
 *       to creative players and spectators too.
 *   <li><b>Blocks shown elsewhere</b>: a mod may keep blocks in one place in the level and show them
 *       in another, as Sable keeps a sub-level's blocks in its plot and shows them at the ship's pose
 *       ({@link Frames}, COMPAT-101). Openings are where the blocks sit; entities, players and what
 *       they see and hear are where the world shows them. So the openings near an entity are found
 *       around it and around its point in each frame near it, and a frame's push is turned the way
 *       the frame shows its flow ({@link #pushAt}). The client places the sounds and particles of a
 *       frame's openings where the frame shows them.
 *   <li><b>Impacts</b>: a living entity the flow has carried takes {@link FlowImpact}'s damage when
 *       a block stops it (FLOW-005). A mob's speed is what it had going into the
 *       tick. A player moves on its own client, and a client's numbers aren't trusted (NFR-011), so
 *       its speed is the distance the server saw it cover. Only the tick a side first meets a block
 *       counts, so an entity held against a wall isn't hit again and again.
 *   <li><b>Tumbling</b>: a living entity the flow has carried that has been off the ground for
 *       {@link #LIFT_TICKS} game ticks is flung, until it lands, enters a liquid, takes hold of a
 *       ladder, rides, glides or hangs nearly still out of the flow. The players tracking it, and
 *       itself if it is a player, are told when that starts and ends ({@link TumblePayload}), and so
 *       is a player that starts tracking it while it is flung. Their clients turn its model end over
 *       end ({@link Tumble}, CLIENT-027).
 * </ul>
 */
public final class Airflow {
    /** How far beyond the range a player's openings are sent, for moving between atmos ticks. */
    static final double SYNC_MARGIN = 8;

    /** The atmos tick a field was built from, for a dimension with none yet. */
    private static final long NONE = Long.MIN_VALUE;

    /** The zone of an entity whose atmosphere is unresolved: airflow leaves it alone. */
    private static final long UNRESOLVED = Long.MIN_VALUE + 1;

    /** How far ahead along the flow the server looks for an opening to crawl into, blocks. */
    static final double SERVER_CRAWL_REACH = 1.5;

    /** How far ahead the client looks: less than the server, so the server crawls first. */
    static final double CLIENT_CRAWL_REACH = 1.0;

    /** The step along the flow at which {@link #crawl} looks for an opening, blocks. */
    private static final double CRAWL_STEP = 0.25;

    /**
     * The heights above the player's feet at which it looks for room to crawl: level with them, a
     * slab up, and a block up, for a hole in a wall above the floor.
     */
    private static final double[] CRAWL_RISE = {0, 0.5, 1};

    /** How far along an axis to look for the block that stopped an entity, blocks. */
    private static final double IMPACT_REACH = 0.01;

    /** How much less than its speed an entity must have moved along an axis to have been stopped. */
    private static final double IMPACT_TOLERANCE = 1e-4;

    /** How much each other side of a box shrinks when looking along an axis, to miss what it touches. */
    private static final double IMPACT_MARGIN = 1e-3;

    /** The game ticks a carried entity must be off the ground for to be flung (CLIENT-027). */
    public static final int LIFT_TICKS = 3;

    /** The speed below which a flung entity out of the flow hangs nearly still, blocks per tick. */
    static final double HANG_SPEED = 0.05;

    /** The game ticks a flung entity may hang nearly still out of the flow before it stops tumbling. */
    public static final int HANG_TICKS = 10;

    private static final Map<ResourceKey<Level>, LevelState> STATES = new HashMap<>();

    /** The players the server has put in the swimming pose (FLOW-019). Server thread. */
    private static final Set<UUID> CRAWLING = new HashSet<>();

    /** For GameTests: takes every payload instead of the network; null sends normally. */
    private static volatile BiConsumer<ServerPlayer, CustomPacketPayload> sendHook;

    /** For GameTests: takes every tumble change instead of the entity's trackers; null sends normally. */
    private static volatile BiConsumer<Entity, TumblePayload> tumbleHook;

    /** One dimension's airflow between game ticks. Server thread. */
    private static final class LevelState {
        long tick = NONE;
        FlowField field = FlowField.EMPTY;
        int rotation;
        int processed;
        int inRange;
        final Set<UUID> synced = new HashSet<>();
        final Set<UUID> pushed = new HashSet<>();
        final Map<UUID, Shown> shown = new HashMap<>();
        final Int2ObjectMap<Carried> carried = new Int2ObjectOpenHashMap<>();
        final Int2ObjectMap<Flung> flung = new Int2ObjectOpenHashMap<>();
    }

    /** A living entity the flow has flung off the ground, which tumbles (CLIENT-027). Server thread. */
    private static final class Flung {
        final LivingEntity entity;
        /** Whether the flow acts on it this game tick. */
        boolean inFlow = true;
        /** The game ticks it has hung nearly still out of the flow. */
        int hanging;
        /** Where it was at the last game tick. */
        double x;

        double y;
        double z;

        Flung(LivingEntity entity) {
            this.entity = entity;
            this.x = entity.getX();
            this.y = entity.getY();
            this.z = entity.getZ();
        }
    }

    /**
     * A living entity the flow has carried, watched for hitting a block until it is too slow to be
     * hurt by one (FLOW-005). Server thread.
     */
    private static final class Carried {
        final LivingEntity entity;
        /** Whether this is the game tick it was first carried. */
        boolean fresh = true;
        /** Whether the flow acts on it this game tick. */
        boolean inFlow;
        /** Where it was at the last game tick. */
        double x;

        double z;
        /** The speed it went into this game tick with, in blocks per tick. */
        double vx;

        double vz;
        /** The game ticks it has been off the ground in a row (CLIENT-027). */
        int airborne;
        /** Whether a block holds it along each axis, so that meeting that block again is no blow. */
        boolean heldX;

        boolean heldZ;
        /** For a player, what it moved in the last game tick, if that was a move the flow could make. */
        boolean hasLastMove;

        double lastMoveX;
        double lastMoveZ;

        Carried(LivingEntity entity) {
            this.entity = entity;
            this.x = entity.getX();
            this.z = entity.getZ();
        }
    }

    /** What a player's client was last sent to show, and at which game tick (DATA-015). */
    private record Shown(ServerPlayer player, List<VisibleFlow> flows, long sentAt) {
        boolean stillIn(ServerLevel level) {
            return !player.isRemoved() && player.level() == level;
        }
    }

    private Airflow() {}

    /** Registers the payloads and the tick listeners. Called once, from the mod constructor. */
    public static void register(IEventBus modBus, IEventBus gameBus) {
        modBus.addListener(Airflow::registerPayloads);
        gameBus.addListener((ServerTickEvent.Post e) -> {
            for (ServerLevel level : e.getServer().getAllLevels()) {
                step(level);
            }
        });
        gameBus.addListener((PlayerTickEvent.Pre e) -> {
            Player p = e.getEntity();
            if (p.level().isClientSide() && p.isLocalPlayer()) {
                AirflowReceiver.CLIENT.tick(p);
            }
        });
        gameBus.addListener((PlayerEvent.StartTracking e) -> {
            if (e.getEntity() instanceof ServerPlayer player
                    && e.getTarget().level() instanceof ServerLevel level
                    && flung(level, e.getTarget())) {
                send(player, new TumblePayload(e.getTarget().getId(), true));
            }
        });
        gameBus.addListener((LevelEvent.Unload e) -> {
            if (e.getLevel() instanceof ServerLevel level) {
                STATES.remove(level.dimension()); // it holds the entities it carries, and so the level
            }
        });
        gameBus.addListener((ServerStoppedEvent e) -> {
            STATES.clear();
            CRAWLING.clear();
        });
    }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar("1")
                .playToClient(AirflowSyncPayload.TYPE, AirflowSyncPayload.STREAM_CODEC, AirflowReceiver::handleSync)
                .playToClient(
                        AirflowImpulsePayload.TYPE, AirflowImpulsePayload.STREAM_CODEC, AirflowReceiver::handleImpulse)
                .playToClient(
                        AirflowEffectsPayload.TYPE, AirflowEffectsPayload.STREAM_CODEC, AirflowReceiver::handleEffects)
                .playToClient(TumblePayload.TYPE, TumblePayload.STREAM_CODEC, AirflowReceiver::handleTumble);
    }

    // ---- The push, shared by the server and the client ------------------------------------

    /**
     * Whether airflow never moves an entity, whatever it holds or wears (FLOW-018): a spectator, or
     * a player in creative mode.
     */
    public static boolean exempt(Entity e) {
        return e.isSpectator() || e instanceof Player p && p.isCreative();
    }

    /**
     * Whether airflow leaves an entity where it is (FLOW-004): a leashed mob, a rider (it moves with
     * its vehicle), a player sneaking on the ground, or a spectator.
     */
    public static boolean anchored(Entity e) {
        if (e.isSpectator() || e.isPassenger()) {
            return true;
        }
        if (e instanceof Mob mob && mob.isLeashed()) {
            return true;
        }
        return e instanceof Player p && p.isShiftKeyDown() && p.onGround();
    }

    /**
     * An entity's airflow resistance, 0 to 1 (FLOW-012): from its worn pieces and its own life
     * support ({@link WornProtection#airflowResistance}), 0 for an entity that isn't living. Server
     * thread: protection data is only on the server, so a player's client is sent its resistance.
     */
    public static double resistance(Entity e) {
        return e instanceof LivingEntity living ? WornProtection.airflowResistance(living) : 0;
    }

    /** {@link #apply(Entity, FlowField, long, double, FlowSettings, double)} with no resistance. */
    public static Vec3 apply(Entity e, FlowField field, long zone, double threshold, FlowSettings settings) {
        return apply(e, field, zone, threshold, settings, 0);
    }

    /**
     * Pushes an entity for one game tick: the change of velocity from {@link FlowField#push} at
     * its centre, unless it is anchored. The server calls it for entities, and the client for its
     * own player, with {@link FlowField#ANY_ZONE} (FLOW-017).
     *
     * @param zone the entity's zone, {@link FlowEdge#AMBIENT} or {@link FlowField#ANY_ZONE}
     * @param threshold the least difference that moves it, kPa
     * @param resistance its airflow resistance, 0 to 1, which scales the push by (1 − r) (FLOW-012)
     * @return the change of velocity, or null for none
     */
    public static Vec3 apply(
            Entity e, FlowField field, long zone, double threshold, FlowSettings settings, double resistance) {
        if (field.isEmpty() || exempt(e) || anchored(e)) {
            return null;
        }
        Vec3 c = e.getBoundingBox().getCenter();
        Vec3 v = e.getDeltaMovement();
        double[] d = pushAt(e.level(), field, c, v, zone, threshold, settings, resistance);
        if (d == null) {
            return null;
        }
        Vec3 dv = new Vec3(d[0], d[1], d[2]);
        e.setDeltaMovement(v.add(dv));
        e.hasImpulse = true;
        return dv;
    }

    /**
     * The flow's velocity at an entity's centre, as it would be pushed from rest at once: the
     * direction airflow carries it and the speed it would reach. Null where it isn't carried: it is
     * exempt or anchored, or no opening within range reaches its threshold.
     */
    public static Vec3 flowAt(
            Entity e, FlowField field, long zone, double threshold, FlowSettings settings, double resistance) {
        if (field.isEmpty() || exempt(e) || anchored(e)) {
            return null;
        }
        Vec3 c = e.getBoundingBox().getCenter();
        FlowSettings onset = new FlowSettings(settings.range(), settings.speedAtOneAtm(), settings.maxSpeed(), 1);
        double[] d = pushAt(e.level(), field, c, Vec3.ZERO, zone, threshold, onset, resistance);
        return d == null ? null : new Vec3(d[0], d[1], d[2]);
    }

    /**
     * {@link FlowField#push} at a point as the world shows it: from the openings around it, and from
     * those around its point in each {@link Frame} near it (COMPAT-101). In a frame the velocity is
     * turned into the frame's, and the push turned back the way the frame shows its flow. The
     * strongest push wins.
     *
     * @param c the entity's centre, where the world shows it
     * @param v its velocity
     * @return {dx, dy, dz} to add to its velocity, or null for none
     */
    static double[] pushAt(
            Level level,
            FlowField field,
            Vec3 c,
            Vec3 v,
            long zone,
            double threshold,
            FlowSettings settings,
            double resistance) {
        double[] best = field.push(c.x, c.y, c.z, v.x, v.y, v.z, zone, threshold, settings, resistance);
        if (field.isEmpty() || !Frames.any()) {
            return best;
        }
        for (Frame frame : Frames.near(level, new AABB(c, c).inflate(settings.range()))) {
            double[] p = frame.toLevel(c.x, c.y, c.z);
            double[] u = frame.turnToLevel(v.x, v.y, v.z);
            double[] d = field.push(p[0], p[1], p[2], u[0], u[1], u[2], zone, threshold, settings, resistance);
            if (d != null) {
                d = frame.turnToShown(d[0], d[1], d[2]);
                if (best == null || lengthSquared(d) > lengthSquared(best)) {
                    best = d;
                }
            }
        }
        return best;
    }

    private static double lengthSquared(double[] d) {
        return d[0] * d[0] + d[1] * d[1] + d[2] * d[2];
    }

    /**
     * The openings within a radius of a point as the world shows it, beside a zone and reaching a
     * threshold: around the point, and around its point in each {@link Frame} near it (COMPAT-101).
     */
    static List<FlowField.Opening> near(
            Level level, FlowField field, Vec3 c, double radius, long zone, double threshold) {
        List<Vec3> points = Frames.pointsNear(level, c, radius);
        if (points.size() == 1) {
            return field.near(c.x, c.y, c.z, radius, zone, threshold);
        }
        List<FlowField.Opening> out = new ArrayList<>();
        for (Vec3 p : points) {
            out.addAll(field.near(p.x, p.y, p.z, radius, zone, threshold));
        }
        return out;
    }

    /** An opening's distance to the nearest of the points a point stands for ({@link Frames#pointsNear}). */
    private static double distance(FlowField.Opening o, List<Vec3> points) {
        double best = Double.MAX_VALUE;
        for (Vec3 p : points) {
            best = Math.min(best, o.distance(p.x, p.y, p.z));
        }
        return best;
    }

    /**
     * Where the world shows a 16-block section of the level: the section itself, or for one a
     * {@link Frame} shows elsewhere, the box around its corners where they show.
     */
    private static AABB shownSection(ServerLevel level, int[] sec) {
        double x0 = sec[0] * 16.0;
        double y0 = sec[1] * 16.0;
        double z0 = sec[2] * 16.0;
        AABB box = new AABB(x0, y0, z0, x0 + 16, y0 + 16, z0 + 16);
        Frame frame = Frames.any() ? Frames.at(level, sec[0] * 16, sec[2] * 16) : null;
        if (frame == null) {
            return box;
        }
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            double[] p = frame.toShown(
                    (i & 1) == 0 ? box.minX : box.maxX,
                    (i & 2) == 0 ? box.minY : box.maxY,
                    (i & 4) == 0 ? box.minZ : box.maxZ);
            minX = Math.min(minX, p[0]);
            minY = Math.min(minY, p[1]);
            minZ = Math.min(minZ, p[2]);
            maxX = Math.max(maxX, p[0]);
            maxY = Math.max(maxY, p[1]);
            maxZ = Math.max(maxZ, p[2]);
        }
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * Puts a player in the swimming pose while airflow carries it into an opening too low to stand
     * in, and lets it up once it can stand (FLOW-019). It wants the pose when the flow has a
     * horizontal part and, within {@code reach} ahead along it, the player can't stand but the
     * swimming box fits, level with its feet or up to a block above them (the flow, aimed at the
     * opening, lifts it); once it has the pose, it keeps it while the player can't stand where it
     * is. The pose is forced ({@link Player#setForcedPose}) only when nothing else forces one,
     * and only the pose it forced is let up.
     *
     * @param flow the flow's velocity at the player ({@link #flowAt}), or null for none
     * @param crawling whether this put the player in the pose and hasn't let it up
     * @param reach how far ahead to look, blocks
     * @return whether this has the player in the pose now
     */
    public static boolean crawl(Player player, Vec3 flow, boolean crawling, double reach) {
        Pose forced = player.getForcedPose();
        if (crawling && forced != Pose.SWIMMING) {
            crawling = false;
        }
        boolean want = flow != null && lowOpeningAhead(player, flow, reach);
        if (want || (crawling && !fits(player, Pose.STANDING, player.position()))) {
            if (forced == null) {
                // At once, not at the player's next tick: the server checks the next move with it.
                player.setForcedPose(Pose.SWIMMING);
                player.setPose(Pose.SWIMMING);
                return true;
            }
            return crawling;
        }
        if (crawling) {
            player.setForcedPose(null);
        }
        return false;
    }

    /**
     * Whether, within reach ahead along the flow, there is a place the player can't stand at its
     * own height, but where, at that height or up to a block above, it could crawl and still not
     * stand: a hole level with its feet, or one in the wall above, which the flow lifts it into.
     * A passage two blocks high, or a step up, doesn't count, as it could stand there.
     */
    private static boolean lowOpeningAhead(Player player, Vec3 flow, double reach) {
        double h = Math.sqrt(flow.x * flow.x + flow.z * flow.z);
        if (h < 1e-6) {
            return false;
        }
        double dx = flow.x / h;
        double dz = flow.z / h;
        Vec3 at = player.position();
        for (double t = CRAWL_STEP; t <= reach + 1e-9; t += CRAWL_STEP) {
            Vec3 ahead = at.add(dx * t, 0, dz * t);
            if (fits(player, Pose.STANDING, ahead)) {
                continue;
            }
            for (double rise : CRAWL_RISE) {
                Vec3 p = ahead.add(0, rise, 0);
                if (!fits(player, Pose.STANDING, p) && fits(player, Pose.SWIMMING, p)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether a player's box in a pose fits at a point: nothing in the level, and nothing another mod
     * shows there, such as a Sable ship's hull, whose blocks the level keeps elsewhere ({@link
     * Frames#collides}).
     */
    private static boolean fits(Player player, Pose pose, Vec3 at) {
        AABB box = player.getDimensions(pose).makeBoundingBox(at).deflate(1.0E-7);
        Level level = player.level();
        return level.noCollision(player, box) && !Frames.collides(level, box);
    }

    /**
     * Applies a one-off impulse (FLOW-009): raises the entity's speed along the impulse's direction
     * to the impulse's speed, if it is slower.
     */
    public static void applyImpulse(Entity e, AirflowImpulsePayload impulse) {
        double speed =
                Math.sqrt(impulse.vx() * impulse.vx() + impulse.vy() * impulse.vy() + impulse.vz() * impulse.vz());
        if (speed < 1e-9) {
            return;
        }
        Vec3 dir = new Vec3(impulse.vx() / speed, impulse.vy() / speed, impulse.vz() / speed);
        Vec3 v = e.getDeltaMovement();
        double along = v.dot(dir);
        if (along < speed) {
            e.setDeltaMovement(v.add(dir.scale(speed - along)));
            e.hasImpulse = true;
        }
    }

    // ---- The server ------------------------------------------------------------------------

    /**
     * One game tick of airflow in a level: a new field if an atmos tick was applied since the last,
     * with the players' sync, then the push of the entities near openings. The tick listener calls
     * it for every level; GameTests call it directly. Server thread.
     */
    public static void step(ServerLevel level) {
        AtmosService service = AtmosService.current();
        DimensionAtmos d = service == null ? null : service.dimension(level);
        LevelState st = STATES.get(level.dimension());
        DimensionPipeline p = d == null ? null : d.pipeline();
        if (p == null || !AirflowConfig.enabledIn(level.dimension().location())) {
            if (st != null) {
                end(level, st);
            }
            crawlPlayers(level, null, null, null, FlowField.EMPTY, null);
            return;
        }
        if (st == null) {
            st = new LevelState();
            STATES.put(level.dimension(), st);
        }
        AtmosSnapshot table = p.published();
        FlowSettings settings = AirflowConfig.settings();
        long tick = p.flowsTick();
        if (tick != st.tick) {
            st.tick = tick;
            st.field = FlowField.of(p.flows());
            syncPlayers(level, d, table, st, settings);
            showPlayers(level, st);
        }
        st.processed = 0;
        st.inRange = 0;
        impacts(level, st);
        if (!st.field.isEmpty()) {
            pushEntities(level, d, table, st, settings);
        }
        crawlPlayers(level, d, table, st, st.field, settings);
        rememberCarried(st, settings);
        land(level, st);
    }

    /**
     * Hurts each entity the flow has carried that a block stopped since the last game tick
     * (FLOW-005). A side counts only the tick it first meets the block: an entity the flow holds
     * against it loses nothing more to it until it has moved away. Only blocks count, not other
     * entities.
     */
    private static void impacts(ServerLevel level, LevelState st) {
        for (var it = st.carried.values().iterator(); it.hasNext(); ) {
            Carried c = it.next();
            LivingEntity e = c.entity;
            if (!e.isAlive() || e.level() != level || exempt(e) || anchored(e)) {
                it.remove();
                continue;
            }
            double movedX = e.getX() - c.x;
            double movedZ = e.getZ() - c.z;
            // A mob moved itself, so it knows whether anything stopped it; the server only sees a
            // player's moves, and a client that hit a wall sends a move that stops short of it.
            boolean mayHaveHit = e instanceof Player || e.horizontalCollision;
            boolean stoppedX = mayHaveHit && stoppedBy(e, c.vx, movedX, Direction.Axis.X);
            boolean stoppedZ = mayHaveHit && stoppedBy(e, c.vz, movedZ, Direction.Axis.Z);
            double lost = FlowImpact.speedLost(
                    c.heldX ? 0 : c.vx, c.heldZ ? 0 : c.vz, stoppedX && !c.heldX, stoppedZ && !c.heldZ);
            c.heldX = stoppedX || (c.heldX && Math.abs(movedX) <= IMPACT_TOLERANCE);
            c.heldZ = stoppedZ || (c.heldZ && Math.abs(movedZ) <= IMPACT_TOLERANCE);
            double damage = FlowImpact.damage(lost) * HazardConfig.scale(level.dimension(), HazardType.AIRFLOW_IMPACT);
            LifeDamage.deal(e, HazardType.AIRFLOW_IMPACT, damage);
        }
    }

    /**
     * Whether a block stopped an entity along an axis: it moved less than its speed there, and a
     * block is right beside it on that side. A step it climbed doesn't count, as it kept moving.
     */
    private static boolean stoppedBy(LivingEntity e, double speed, double moved, Direction.Axis axis) {
        return Math.abs(moved) < Math.abs(speed) - IMPACT_TOLERANCE && beside(e, speed, axis);
    }

    /** Whether a block is right beside an entity on the side a speed along an axis takes it towards. */
    private static boolean beside(LivingEntity e, double speed, Direction.Axis axis) {
        boolean alongX = axis == Direction.Axis.X;
        double step = Math.copySign(IMPACT_REACH, speed);
        AABB ahead = e.getBoundingBox()
                .deflate(alongX ? 0 : IMPACT_MARGIN, IMPACT_MARGIN, alongX ? IMPACT_MARGIN : 0)
                .move(alongX ? step : 0, 0, alongX ? 0 : step);
        return !e.level().noBlockCollision(e, ahead);
    }

    /**
     * Notes each carried entity's place and the speed it goes into the next game tick with, and
     * stops watching one the flow has let go of once it is too slow for a block to hurt it. A
     * player's speed is the distance it covered, averaged over two game ticks because its moves can
     * reach the server unevenly. A move too long for any flow to have carried it, such as a
     * teleport, counts as no speed at all. A mob already against a block when the flow takes hold
     * of it is held there, not thrown at it.
     */
    private static void rememberCarried(LevelState st, FlowSettings s) {
        for (var it = st.carried.values().iterator(); it.hasNext(); ) {
            Carried c = it.next();
            LivingEntity e = c.entity;
            if (e instanceof Player) {
                double moveX = e.getX() - c.x;
                double moveZ = e.getZ() - c.z;
                if (c.fresh || Math.hypot(moveX, moveZ) > 2 * s.maxSpeed()) {
                    c.vx = 0;
                    c.vz = 0;
                    c.hasLastMove = false;
                } else {
                    c.vx = c.hasLastMove ? (moveX + c.lastMoveX) / 2 : moveX;
                    c.vz = c.hasLastMove ? (moveZ + c.lastMoveZ) / 2 : moveZ;
                    c.lastMoveX = moveX;
                    c.lastMoveZ = moveZ;
                    c.hasLastMove = true;
                }
            } else {
                Vec3 v = e.getDeltaMovement();
                c.vx = v.x;
                c.vz = v.z;
                if (c.fresh) {
                    c.heldX = beside(e, c.vx, Direction.Axis.X);
                    c.heldZ = beside(e, c.vz, Direction.Axis.Z);
                }
            }
            c.fresh = false;
            c.x = e.getX();
            c.z = e.getZ();
            c.airborne = airborne(e) ? c.airborne + 1 : 0;
            if (c.airborne >= LIFT_TICKS) {
                fling(st, e, c.inFlow);
            }
            if (!c.inFlow && Math.hypot(c.vx, c.vz) <= FlowImpact.LEAST_SPEED_LOST) {
                it.remove();
            }
            c.inFlow = false;
        }
    }

    /**
     * Whether an entity is off the ground in a way a tumble can show (CLIENT-027): not standing,
     * swimming, climbing, riding, gliding, anchored or exempt.
     */
    static boolean airborne(LivingEntity e) {
        return !e.onGround() && !e.isInLiquid() && !e.onClimbable() && !e.isFallFlying() && !exempt(e) && !anchored(e);
    }

    /** Flings a carried entity off the ground, or notes that the flow still acts on one flung. */
    private static void fling(LevelState st, LivingEntity e, boolean inFlow) {
        Flung f = st.flung.get(e.getId());
        if (f == null || f.entity != e) {
            st.flung.put(e.getId(), new Flung(e));
            sendTracking(e, new TumblePayload(e.getId(), true));
        } else if (inFlow) {
            f.inFlow = true;
        }
    }

    /**
     * Ends the tumble of each flung entity that has come down, or has hung nearly still out of the
     * flow for {@link #HANG_TICKS}, as a bat might (CLIENT-027). One that has gone is dropped
     * without a word, as its trackers drop it themselves.
     */
    private static void land(ServerLevel level, LevelState st) {
        for (var it = st.flung.values().iterator(); it.hasNext(); ) {
            Flung f = it.next();
            LivingEntity e = f.entity;
            double moved = Math.sqrt(e.distanceToSqr(f.x, f.y, f.z));
            f.x = e.getX();
            f.y = e.getY();
            f.z = e.getZ();
            f.hanging = f.inFlow || moved >= HANG_SPEED ? 0 : f.hanging + 1;
            f.inFlow = false;
            if (e.isRemoved()) {
                it.remove();
            } else if (!e.isAlive() || e.level() != level || !airborne(e) || f.hanging >= HANG_TICKS) {
                it.remove();
                sendTracking(e, new TumblePayload(e.getId(), false));
            }
        }
    }

    /** Starts watching an entity the flow carries, or goes on watching it (FLOW-005). */
    private static void carry(LevelState st, LivingEntity e) {
        Carried c = st.carried.get(e.getId());
        if (c == null || c.entity != e) {
            c = new Carried(e);
            st.carried.put(e.getId(), c);
        }
        c.inFlow = true;
    }

    /** Puts the level's players carried into low openings in the swimming pose (FLOW-019). */
    private static void crawlPlayers(
            ServerLevel level, DimensionAtmos d, AtmosSnapshot table, LevelState st, FlowField field, FlowSettings s) {
        if (field.isEmpty() && CRAWLING.isEmpty()) {
            return;
        }
        for (ServerPlayer player : level.players()) {
            crawlPlayer(level, d, table, st, field, s, player);
        }
    }

    private static void crawlPlayer(
            ServerLevel level,
            DimensionAtmos d,
            AtmosSnapshot table,
            LevelState st,
            FlowField field,
            FlowSettings s,
            ServerPlayer player) {
        UUID id = player.getUUID();
        Vec3 flow = null;
        AirflowClass cls = AirflowClass.of(player);
        // Most players are far from every opening, and that is cheaper to find out than their zone.
        if (!field.isEmpty()
                && cls != AirflowClass.IMMUNE
                && !exempt(player)
                && nearOpening(level, field, player, s, cls)) {
            long zone = zoneOf(level, d, table, player.getBoundingBox().getCenter());
            if (zone != UNRESOLVED) {
                flow = flowAt(player, field, zone, cls.threshold(), s, resistance(player));
            }
        }
        if (flow != null && st != null) {
            carry(st, player);
            // Without allow-flight, a server kicks a player whose client floats for 4 s, as one held
            // up by a flow does.
            ((FloatingTicksAccessor) player.connection).zas$setFloatingTicks(0);
        }
        boolean was = CRAWLING.contains(id);
        if (flow == null && !was) {
            return;
        }
        if (crawl(player, flow, was, SERVER_CRAWL_REACH)) {
            CRAWLING.add(id);
        } else {
            CRAWLING.remove(id);
        }
    }

    /** Whether an opening strong enough to move a player is within range of it, whatever its zone. */
    private static boolean nearOpening(
            ServerLevel level, FlowField field, ServerPlayer player, FlowSettings s, AirflowClass cls) {
        Vec3 c = player.getBoundingBox().getCenter();
        return !near(level, field, c, s.range(), FlowField.ANY_ZONE, cls.threshold())
                .isEmpty();
    }

    /** Ends airflow in a level: tells the players who had it, and drops the field. */
    private static void end(ServerLevel level, LevelState st) {
        for (UUID id : st.synced) {
            if (level.getPlayerByUUID(id) instanceof ServerPlayer player) {
                send(player, AirflowSyncPayload.none(level.dimension().location()));
            }
        }
        st.synced.clear();
        st.pushed.clear();
        for (Shown shown : st.shown.values()) {
            if (shown.stillIn(level)) {
                send(shown.player(), new AirflowEffectsPayload(List.of()));
            }
        }
        st.shown.clear();
        st.carried.clear();
        for (Flung f : st.flung.values()) {
            if (!f.entity.isRemoved()) {
                sendTracking(f.entity, new TumblePayload(f.entity.getId(), false));
            }
        }
        st.flung.clear();
        st.field = FlowField.EMPTY;
        st.tick = NONE;
        st.processed = 0;
        st.inRange = 0;
    }

    private static void pushEntities(
            ServerLevel level, DimensionAtmos d, AtmosSnapshot table, LevelState st, FlowSettings s) {
        List<Entity> found = new ArrayList<>();
        IntOpenHashSet seen = new IntOpenHashSet();
        double reach = s.range() + 1;
        for (int[] sec : st.field.sections()) {
            AABB box = shownSection(level, sec).inflate(reach);
            for (Entity e : level.getEntities((Entity) null, box, e -> !(e instanceof Player) && e.isAlive())) {
                if (seen.add(e.getId())) {
                    found.add(e);
                }
            }
        }
        int n = found.size();
        st.inRange = n;
        if (n == 0) {
            return;
        }
        found.sort(Comparator.comparingInt(Entity::getId));
        int cap = AirflowConfig.maxEntitiesPerTick();
        int count = Math.min(cap, n);
        int start = n <= cap ? 0 : Math.floorMod(st.rotation, n);
        st.rotation = n <= cap ? 0 : start + count;
        for (int i = 0; i < count; i++) {
            Entity e = found.get((start + i) % n);
            AirflowClass cls = AirflowClass.of(e);
            st.processed++;
            if (cls == AirflowClass.IMMUNE) {
                continue;
            }
            long zone = zoneOf(level, d, table, e.getBoundingBox().getCenter());
            if (zone != UNRESOLVED) {
                Vec3 pushed = apply(e, st.field, zone, cls.threshold(), s, resistance(e));
                if (pushed != null
                        && e instanceof LivingEntity living
                        && (st.carried.size() < cap || st.carried.containsKey(e.getId()))) {
                    carry(st, living);
                }
            }
        }
    }

    /** Sends each player in the level the openings within reach, and the impulse at onset. */
    private static void syncPlayers(
            ServerLevel level, DimensionAtmos d, AtmosSnapshot table, LevelState st, FlowSettings s) {
        for (ServerPlayer player : level.players()) {
            syncPlayer(level, d, table, st, s, player);
        }
    }

    /**
     * Sends a player the openings within reach on edges beside its zone (FLOW-017), or the end of
     * airflow if it had some and now has none; and the impulse, if the flow takes hold of it now
     * and didn't at the last atmos tick (FLOW-009).
     */
    private static void syncPlayer(
            ServerLevel level,
            DimensionAtmos d,
            AtmosSnapshot table,
            LevelState st,
            FlowSettings s,
            ServerPlayer player) {
        UUID id = player.getUUID();
        AirflowClass cls = AirflowClass.of(player);
        Vec3 c = player.getBoundingBox().getCenter();
        long zone = st.field.isEmpty() || cls == AirflowClass.IMMUNE || exempt(player)
                ? UNRESOLVED
                : zoneOf(level, d, table, c);
        List<FlowField.Opening> near = zone == UNRESOLVED
                ? List.of()
                : near(level, st.field, c, s.range() + SYNC_MARGIN, zone, cls.threshold());
        if (near.isEmpty()) {
            if (st.synced.remove(id)) {
                send(player, AirflowSyncPayload.none(level.dimension().location()));
            }
            st.pushed.remove(id);
            return;
        }
        if (near.size() > AirflowSyncPayload.MAX_OPENINGS) {
            List<Vec3> points = Frames.pointsNear(level, c, s.range() + SYNC_MARGIN);
            near = new ArrayList<>(near);
            near.sort(Comparator.comparingDouble(o -> distance(o, points)));
            near = near.subList(0, AirflowSyncPayload.MAX_OPENINGS);
        }
        int valid = ZasServerConfig.scheduler().periodTicks() * 2 + 20;
        double r = resistance(player);
        send(player, new AirflowSyncPayload(level.dimension().location(), s, cls.threshold(), r, valid, near));
        st.synced.add(id);
        FlowSettings onset = new FlowSettings(s.range(), s.speedAtOneAtm(), s.maxSpeed(), 1);
        double[] flow =
                anchored(player) ? null : pushAt(level, st.field, c, Vec3.ZERO, zone, cls.threshold(), onset, r);
        if (flow == null) {
            st.pushed.remove(id);
        } else if (st.pushed.add(id)) {
            send(player, new AirflowImpulsePayload(flow[0], flow[1], flow[2]));
        }
    }

    /** Tells each player in the level about changes in the airflow it should show (DATA-015). */
    private static void showPlayers(ServerLevel level, LevelState st) {
        if (st.field.isEmpty() && st.shown.isEmpty()) {
            return;
        }
        // Whoever comes back later has dropped what it held, so must be sent it again.
        st.shown.values().removeIf(shown -> !shown.stillIn(level));
        long now = level.getGameTime();
        for (ServerPlayer player : level.players()) {
            showPlayer(st, player, now);
        }
    }

    /**
     * Sends a player the airflow it should show (CLIENT-003), if that changed ({@link
     * VisibleFlows#shouldSend}). A respawned or reconnected player is a new {@link ServerPlayer},
     * so it counts as having been sent nothing.
     */
    private static void showPlayer(LevelState st, ServerPlayer player, long now) {
        UUID id = player.getUUID();
        Shown last = st.shown.get(id);
        if (last != null && last.player() != player) {
            last = null;
        }
        Vec3 c = player.getBoundingBox().getCenter();
        List<double[]> points = new ArrayList<>(1);
        for (Vec3 p : Frames.pointsNear(player.level(), c, VisibleFlows.RANGE)) {
            points.add(new double[] {p.x, p.y, p.z});
        }
        List<VisibleFlow> flows = VisibleFlows.near(st.field, points);
        List<VisibleFlow> before = last == null ? List.of() : last.flows();
        if (!VisibleFlows.shouldSend(before, flows, last == null ? 0 : now - last.sentAt())) {
            return;
        }
        send(player, new AirflowEffectsPayload(flows));
        if (flows.isEmpty()) {
            st.shown.remove(id);
        } else {
            st.shown.put(id, new Shown(player, flows, now));
        }
    }

    /**
     * The zone an entity's centre is in, {@link FlowEdge#AMBIENT} in the open air, or {@link
     * #UNRESOLVED} where the atmosphere isn't known: an unloaded or settling chunk, a held region or
     * a paused zone.
     */
    private static long zoneOf(ServerLevel level, DimensionAtmos d, AtmosSnapshot table, Vec3 point) {
        PointResolver.Cell cell = PointResolver.resolve(level, point);
        long block = cell.pos().asLong();
        ZoneView zone = table.zoneAt(block, cell.sub());
        if (zone != null) {
            return zone.paused() ? UNRESOLVED : zone.id();
        }
        long chunk = ChunkPos.asLong(cell.pos().getX() >> 4, cell.pos().getZ() >> 4);
        if (!d.isChunkLoaded(chunk) || d.isSettling(chunk) || table.heldAt(block, cell.sub())) {
            return UNRESOLVED;
        }
        return FlowEdge.AMBIENT;
    }

    private static void send(ServerPlayer player, CustomPacketPayload payload) {
        BiConsumer<ServerPlayer, CustomPacketPayload> hook = sendHook;
        if (hook != null) {
            hook.accept(player, payload);
            return;
        }
        if (!(player instanceof FakePlayer)
                && player.connection != null
                && player.connection.hasChannel(payload.type())) {
            player.connection.send(payload);
        }
    }

    /** Sends a payload to the players tracking an entity, and to the entity if it is a player. */
    private static void sendTracking(Entity e, TumblePayload payload) {
        BiConsumer<Entity, TumblePayload> hook = tumbleHook;
        if (hook != null) {
            hook.accept(e, payload);
            return;
        }
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(e, payload);
    }

    // ---- For GameTests and the profiler ---------------------------------------------------

    /** Whether airflow has flung an entity in a level off the ground, so that it tumbles (CLIENT-027). */
    public static boolean flung(ServerLevel level, Entity e) {
        LevelState st = STATES.get(level.dimension());
        if (st == null) {
            return false;
        }
        Flung f = st.flung.get(e.getId());
        return f != null && f.entity == e;
    }

    /** For GameTests: every tumble change goes to {@code hook} instead of the trackers; null ends it. */
    public static void tumbleHookForTest(BiConsumer<Entity, TumblePayload> hook) {
        tumbleHook = hook;
    }

    /**
     * For GameTests: syncs one player with the level's current field as each atmos tick does, for
     * a player the level doesn't list, such as a {@link FakePlayer}. Server thread.
     */
    public static void syncForTest(ServerLevel level, ServerPlayer player) {
        AtmosService service = AtmosService.current();
        DimensionAtmos d = service == null ? null : service.dimension(level);
        LevelState st = STATES.get(level.dimension());
        if (d == null || d.pipeline() == null || st == null) {
            return;
        }
        syncPlayer(level, d, d.pipeline().published(), st, AirflowConfig.settings(), player);
    }

    /**
     * For GameTests: tells one player about the airflow to show as each atmos tick does, for a
     * player the level doesn't list, as if at game tick {@code now}. Server thread.
     */
    public static void showForTest(ServerLevel level, ServerPlayer player, long now) {
        LevelState st = STATES.get(level.dimension());
        if (st != null) {
            showPlayer(st, player, now);
        }
    }

    /**
     * For GameTests: one game tick of the server's crawl (FLOW-019) for a player the level doesn't
     * list, such as a {@link FakePlayer}, with the level's current field. Server thread.
     *
     * @return whether the server has the player in the swimming pose
     */
    public static boolean crawlForTest(ServerLevel level, ServerPlayer player) {
        AtmosService service = AtmosService.current();
        DimensionAtmos d = service == null ? null : service.dimension(level);
        LevelState st = STATES.get(level.dimension());
        if (d == null || d.pipeline() == null || st == null) {
            return false;
        }
        crawlPlayer(level, d, d.pipeline().published(), st, st.field, AirflowConfig.settings(), player);
        return CRAWLING.contains(player.getUUID());
    }

    /** For GameTests: every payload goes to {@code hook} instead of the network; null ends it. */
    public static void sendHookForTest(BiConsumer<ServerPlayer, CustomPacketPayload> hook) {
        sendHook = hook;
    }

    /** The entities airflow looked at in a level on its last game tick: at most the cap (FLOW-013). */
    public static int processedLastTick(ServerLevel level) {
        LevelState st = STATES.get(level.dimension());
        return st == null ? 0 : st.processed;
    }

    /** The entities near openings in a level on its last game tick, before the cap. */
    public static int inRangeLastTick(ServerLevel level) {
        LevelState st = STATES.get(level.dimension());
        return st == null ? 0 : st.inRange;
    }

    /** A level's current field. */
    public static FlowField field(ServerLevel level) {
        LevelState st = STATES.get(level.dimension());
        return st == null ? FlowField.EMPTY : st.field;
    }
}
