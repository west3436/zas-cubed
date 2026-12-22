package io.github.west3436.zas.persistence;

import com.mojang.logging.LogUtils;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.slf4j.Logger;

/**
 * The little atmos state that belongs to a whole dimension rather than a chunk (architecture §4.5),
 * saved with the level as {@value #NAME}:
 *
 * <ul>
 *   <li>the zone-id counter, so ids saved in chunks are never issued again (CORE-026). While the
 *       dimension runs, the file holds a number well past it ({@link #reserveZoneIds}), since chunks
 *       are saved more often than this file and a crash leaves whichever was written last;
 *   <li>queued additions whose target chunk wasn't loaded at shutdown (DATA-011), as a level-wide
 *       {@link io.github.west3436.zas.engine.persist.ChunkRecordCodec record};
 *   <li>the owners whose pins were taken off (API-017) and who haven't pinned since: a zone stored
 *       in chunks keeps the pins it was saved with, so when it loads these owners' pins are taken
 *       off it. The list is optional in the file, so older saves read with none;
 *   <li>the {@linkplain DimensionPause pause} of the dimension's simulation, if it has one
 *       (OPS-005). Also optional in the file, so older saves read as running;
 *   <li>the zones a mover is bringing here that have left their own dimension's graph and not yet
 *       arrived (API-065, DATA-020), each as a tag the simulation reads, with their numbering. Also
 *       optional, so older saves read with none.
 * </ul>
 *
 * <p>Versioned (DATA-003), and an older save is brought forward before it is read (DATA-012). A
 * version this code doesn't know keeps what it can read, because losing the counter would reissue
 * ids that chunks have saved. The queued additions carry their own version, which the codec reads.
 * A file that can't be read at all counts as missing, so the world still loads (DATA-004). Server
 * thread.
 */
public final class DimensionData extends SavedData {
    /** The file name, under the dimension's {@code data} folder. */
    public static final String NAME = "zas_atmos";

    private static final Logger LOGGER = LogUtils.getLogger();

    /**
     * What brings a save forward, oldest first: entry {@code i} changes version {@code i + 1}'s tag,
     * in place, into version {@code i + 2}'s. To change the format, add a step here, and the version
     * written follows from the list. A new field that reads as a default when it's missing needs no
     * step, as {@code released_pins} and {@code pause} didn't.
     */
    private static final List<Consumer<CompoundTag>> STEPS = List.of();

    private static final int VERSION = STEPS.size() + 1;
    private static final Factory<DimensionData> FACTORY = new Factory<>(DimensionData::new, DimensionData::load);

    /** How far past the ids issued the file's counter is set, while the dimension runs. */
    private static final long RESERVED_ZONE_IDS = 1_000_000;

    private long nextZoneId = 1;
    /** What the file says the next zone id is while the dimension runs, at least {@link #nextZoneId}; else 0. */
    private long reservedTo;

    private byte[] queued;
    private final TreeSet<String> released = new TreeSet<>();
    private final Set<String> releasedView = Collections.unmodifiableSet(released);
    private DimensionPause pause;
    private long nextArrival = 1;
    private final TreeMap<Long, CompoundTag> arrivals = new TreeMap<>();

    /** The dimension's data, created empty if it has none. */
    public static DimensionData of(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, NAME);
    }

    /**
     * Replaces the dimension's data with what it would read back from its file, as a restart does.
     * For tests, which can't restart the server.
     */
    public static void reloadForTest(ServerLevel level) {
        HolderLookup.Provider registries = level.registryAccess();
        CompoundTag written = of(level).save(new CompoundTag(), registries);
        level.getDataStorage().set(NAME, load(written, registries));
    }

    /**
     * Brings a saved tag forward with the given steps, in place (DATA-012). A version no step leads
     * from, either from a newer mod or missing, is left as it is, with a warning, for its fields to
     * be read by name.
     *
     * @param steps entry {@code i} takes version {@code i + 1} to {@code i + 2}
     */
    static void migrate(CompoundTag tag, List<Consumer<CompoundTag>> steps) {
        migrate(NAME, tag, steps);
    }

    /**
     * Brings another saved tag of this mod forward in the same way, with its version at the same key.
     *
     * @param name what the tag is, for the warning
     * @param tag the saved tag
     * @param steps entry {@code i} takes version {@code i + 1} to {@code i + 2}
     */
    public static void migrate(String name, CompoundTag tag, List<Consumer<CompoundTag>> steps) {
        int version = tag.getInt("version");
        int current = steps.size() + 1;
        if (version < 1 || version > current) {
            LOGGER.warn(
                    "{} has version {}, and this version of zas only knows 1 to {}. It reads the fields it recognises,"
                            + " and any others are lost at the next save",
                    name,
                    version,
                    current);
            return;
        }
        for (int v = version; v < current; v++) {
            steps.get(v - 1).accept(tag);
        }
        tag.putInt("version", current);
    }

    static DimensionData load(CompoundTag tag, HolderLookup.Provider registries) {
        migrate(tag, STEPS);
        DimensionData d = new DimensionData();
        d.nextZoneId = Math.max(1, tag.getLong("next_zone_id"));
        if (tag.contains("queued", Tag.TAG_BYTE_ARRAY)) {
            d.queued = tag.getByteArray("queued");
        }
        ListTag owners = tag.getList("released_pins", Tag.TAG_STRING);
        for (int i = 0; i < owners.size(); i++) {
            d.released.add(owners.getString(i));
        }
        if (tag.contains("pause", Tag.TAG_COMPOUND)) {
            CompoundTag pause = tag.getCompound("pause");
            d.pause = new DimensionPause(pause.getString("by"), pause.getString("reason"));
        }
        ListTag arriving = tag.getList("arrivals", Tag.TAG_COMPOUND);
        for (int i = 0; i < arriving.size(); i++) {
            CompoundTag a = arriving.getCompound(i);
            d.arrivals.put(a.getLong("key"), a);
        }
        d.nextArrival = Math.max(tag.getLong("next_arrival"), d.arrivals.isEmpty() ? 1 : d.arrivals.lastKey() + 1);
        return d;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putInt("version", VERSION);
        tag.putLong("next_zone_id", Math.max(nextZoneId, reservedTo));
        if (queued != null) {
            tag.putByteArray("queued", queued);
        }
        if (!released.isEmpty()) {
            ListTag owners = new ListTag();
            for (String owner : released) {
                owners.add(StringTag.valueOf(owner));
            }
            tag.put("released_pins", owners);
        }
        if (pause != null) {
            CompoundTag p = new CompoundTag();
            p.putString("by", pause.by());
            p.putString("reason", pause.reason());
            tag.put("pause", p);
        }
        if (!arrivals.isEmpty()) {
            ListTag arriving = new ListTag();
            arriving.addAll(arrivals.values());
            tag.put("arrivals", arriving);
        }
        if (nextArrival > 1) {
            tag.putLong("next_arrival", nextArrival);
        }
        return tag;
    }

    public long nextZoneId() {
        return nextZoneId;
    }

    /** Raises the counter; never lowers it. */
    public void raiseNextZoneId(long next) {
        if (next > nextZoneId) {
            nextZoneId = next;
            if (reservedTo == 0) {
                setDirty();
            } else {
                reserveZoneIds();
            }
        }
    }

    /**
     * Sets the file's counter well past the ids issued, as the dimension starts. Chunks save the ids
     * they hold as they go, but this file is saved only now and then: after a crash the counter it
     * holds must still be past every id a chunk has saved, or a new zone would get an old zone's id
     * and take in its gas when its chunk loads (CORE-026). So the caller writes the file at once. As
     * ids are issued the reserve moves on by itself, long before it runs out.
     *
     * @return whether the file must be written before a chunk saves an id
     */
    public boolean reserveZoneIds() {
        if (reservedTo >= nextZoneId + RESERVED_ZONE_IDS / 2) {
            return false;
        }
        reservedTo = nextZoneId + RESERVED_ZONE_IDS;
        setDirty();
        return true;
    }

    /** Ends the reserve as the dimension stops, so its next start goes on from the last id issued. */
    public void releaseZoneIds() {
        if (reservedTo != 0) {
            reservedTo = 0;
            setDirty();
        }
    }

    /** Takes the saved queued additions, or null. */
    public byte[] takeQueued() {
        byte[] q = queued;
        if (q != null) {
            queued = null;
            setDirty();
        }
        return q;
    }

    /**
     * The owners whose pins were taken off and who haven't pinned since (API-017), sorted and
     * unmodifiable: their pins come off every zone loaded from a chunk.
     */
    public Set<String> releasedPins() {
        return releasedView;
    }

    /** Records that an owner's pins were taken off (API-017). */
    public void releasePins(String owner) {
        if (released.add(owner)) {
            setDirty();
        }
    }

    /** Records that an owner pins again, so its saved pins load as they are (API-017). */
    public void keepPins(String owner) {
        if (released.remove(owner)) {
            setDirty();
        }
    }

    /** Saves queued additions whose chunk isn't loaded, replacing any; null for none. */
    public void putQueued(byte[] bytes) {
        queued = bytes;
        setDirty();
    }

    /** The pause of the dimension's simulation, or null while it runs (OPS-005). */
    public DimensionPause pause() {
        return pause;
    }

    /** Sets the pause of the dimension's simulation; null for none (OPS-005). */
    public void setPause(DimensionPause pause) {
        this.pause = pause;
        setDirty();
    }

    /** A new number for a zone arriving here (API-065). */
    public long nextArrivalKey() {
        setDirty();
        return nextArrival++;
    }

    /** Keeps a zone arriving here until it has arrived (DATA-020), under its number. */
    public void putArrival(long key, CompoundTag arrival) {
        CompoundTag t = arrival.copy();
        t.putLong("key", key);
        arrivals.put(key, t);
        setDirty();
    }

    /** Forgets an arrival once its zone is here. */
    public void removeArrival(long key) {
        if (arrivals.remove(key) != null) {
            setDirty();
        }
    }

    /** The zones arriving here, by number, as saved. */
    public Map<Long, CompoundTag> arrivals() {
        Map<Long, CompoundTag> out = new TreeMap<>();
        arrivals.forEach((k, v) -> out.put(k, v.copy()));
        return out;
    }
}
