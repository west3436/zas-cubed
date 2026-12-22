package io.github.west3436.zas.engine.scheduler;

import io.github.west3436.zas.engine.SectionKeys;
import io.github.west3436.zas.engine.SectionSnapshot;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.IntPredicate;
import java.util.function.LongPredicate;

/**
 * The worker's decoded copies of the sections it needs (architecture §4.3): sections holding or
 * bordering zoned cells, and sections around operations waiting for classification. An entry is
 * replaced when a newer snapshot of its section arrives and dropped when nothing needs it.
 *
 * <p>Owned by one {@link DimensionEngine}, on the worker. Hash maps are used for lookups only;
 * everything that is listed is sorted first (CORE-072).
 */
public final class SectionMirror implements SectionLookup {
    private final Map<Long, SectionSnapshot> sections = new HashMap<>();
    private final Set<Long> unloadedChunks = new HashSet<>();
    private final Set<Long> unavailable = new HashSet<>();
    /** Whether {@link #forgetDistant} may find anything to forget: something came or went since it last ran. */
    private boolean distant;

    private final int minSectionY;
    private final int maxSectionY;

    /** Which geometry ids {@link #flagged} lists; none until {@link #indexFlagged} is called. */
    private IntPredicate flaggedIds = id -> false;

    /** Per mirrored section with flagged positions, those positions' block keys, ascending. */
    private final TreeMap<Long, long[]> flagged = new TreeMap<>();

    /** Which geometry ids {@link #fragile} lists; null until {@link #indexFragile} is called. */
    private IntPredicate fragileIds;

    /** Per mirrored section with fragile positions (FLOW-007), those positions' block keys, ascending. */
    private final TreeMap<Long, long[]> fragile = new TreeMap<>();

    /** Sections {@link #fragile} doesn't reflect yet: it is brought up to date only when asked for. */
    private final Set<Long> fragileStale = new HashSet<>();

    /**
     * @param minSectionY the dimension's lowest section y
     * @param maxSectionY its highest section y
     */
    public SectionMirror(int minSectionY, int maxSectionY) {
        if (maxSectionY < minSectionY) {
            throw new IllegalArgumentException("maxSectionY " + maxSectionY + " < minSectionY " + minSectionY);
        }
        this.minSectionY = minSectionY;
        this.maxSectionY = maxSectionY;
    }

    @Override
    public SectionSnapshot section(long key) {
        return sections.get(key);
    }

    @Override
    public boolean isUnloaded(long key) {
        return unloadedChunks.contains(SectionKeys.chunkOf(key))
                || (unavailable.contains(key) && !sections.containsKey(key));
    }

    @Override
    public int minSectionY() {
        return minSectionY;
    }

    @Override
    public int maxSectionY() {
        return maxSectionY;
    }

    /**
     * Whether a chunk the mirror holds or held sections of is unloaded: its sections are kept while
     * they hold cells of zones in memory, which are paused (GEO-030).
     */
    public boolean isChunkUnloaded(long chunk) {
        return unloadedChunks.contains(chunk);
    }

    /** Whether any chunk is known to be unloaded. */
    boolean hasUnloadedChunks() {
        return !unloadedChunks.isEmpty();
    }

    /** The number of mirrored sections. */
    public int size() {
        return sections.size();
    }

    /** Whether a section is mirrored. */
    public boolean contains(long key) {
        return sections.containsKey(key);
    }

    /** The mirrored section keys, in {@link SectionKeys#compare} order. */
    public long[] keys() {
        long[] out = new long[sections.size()];
        int i = 0;
        for (long k : sections.keySet()) {
            out[i++] = k;
        }
        sortSections(out);
        return out;
    }

    /** Sorts section keys in {@link SectionKeys#compare} order. */
    static void sortSections(long[] keys) {
        Long[] boxed = new Long[keys.length];
        for (int i = 0; i < keys.length; i++) {
            boxed[i] = keys[i];
        }
        Arrays.sort(boxed, SectionKeys::compare);
        for (int i = 0; i < keys.length; i++) {
            keys[i] = boxed[i];
        }
    }

    /**
     * Keeps an index of the mirrored positions whose geometry id {@code ids} accepts, such as fire
     * blocks and ignition sources (FIRE-019, FIRE-014), so the hotspot phase finds them without
     * scanning sections. Sections already mirrored are indexed now.
     */
    void indexFlagged(IntPredicate ids) {
        flaggedIds = ids;
        flagged.clear();
        for (SectionSnapshot s : sections.values()) {
            index(s, flaggedIds, flagged);
        }
    }

    /**
     * Keeps an index of the mirrored positions of fragile blocks (FLOW-007), apart from {@link
     * #flagged}, which the hotspot phase walks every tick. Fragile blocks are looked at only when a
     * pressure difference could break one, so a section is scanned only then, not each time it arrives.
     */
    void indexFragile(IntPredicate ids) {
        fragileIds = ids;
        fragile.clear();
        fragileStale.addAll(sections.keySet());
    }

    /** Each mirrored section's fragile positions, block keys ascending, in ascending section key order. */
    Iterable<long[]> fragile() {
        for (long key : fragileStale) {
            index(sections.get(key), fragileIds, fragile);
        }
        fragileStale.clear();
        return fragile.values();
    }

    /** The block keys ({@link SectionKeys#block}) of every flagged mirrored position, ascending. */
    long[] flagged() {
        int n = 0;
        for (long[] blocks : flagged.values()) {
            n += blocks.length;
        }
        long[] out = new long[n];
        int i = 0;
        for (long[] blocks : flagged.values()) {
            System.arraycopy(blocks, 0, out, i, blocks.length);
            i += blocks.length;
        }
        Arrays.sort(out);
        return out;
    }

    /** The geometry id at a block position ({@link SectionKeys#block}), or -1 if its section isn't mirrored. */
    int geometryAt(long block) {
        SectionSnapshot s = sections.get(SectionKeys.sectionOfBlockKey(block));
        if (s == null) {
            return -1;
        }
        return s.geometryId(
                SectionKeys.blockX(block) & 15, SectionKeys.blockY(block) & 15, SectionKeys.blockZ(block) & 15);
    }

    private static void index(SectionSnapshot s, IntPredicate ids, TreeMap<Long, long[]> index) {
        long key = s.key();
        if (s.isUniform() && !ids.test(s.geometryId(0))) {
            index.remove(key);
            return;
        }
        long[] found = null;
        int n = 0;
        for (int i = 0; i < SectionSnapshot.SIZE; i++) {
            if (ids.test(s.geometryId(i))) {
                if (found == null) {
                    found = new long[16];
                } else if (n == found.length) {
                    found = Arrays.copyOf(found, n * 2);
                }
                found[n++] = SectionKeys.block(
                        SectionKeys.x(key) * 16 + (i & 15),
                        SectionKeys.y(key) * 16 + (i >> 8),
                        SectionKeys.z(key) * 16 + ((i >> 4) & 15));
            }
        }
        if (n == 0) {
            index.remove(key);
        } else {
            long[] blocks = Arrays.copyOf(found, n);
            Arrays.sort(blocks);
            index.put(key, blocks);
        }
    }

    // ---- Changes (the engine's geometry phase) ----------------------------------

    /** Stores a snapshot, returning the one it replaced or null. */
    SectionSnapshot put(SectionSnapshot snapshot) {
        unavailable.remove(snapshot.key());
        unloadedChunks.remove(SectionKeys.chunkOf(snapshot.key()));
        index(snapshot, flaggedIds, flagged);
        if (fragileIds != null) {
            fragileStale.add(snapshot.key());
        }
        return sections.put(snapshot.key(), snapshot);
    }

    void remove(long key) {
        distant = true;
        sections.remove(key);
        flagged.remove(key);
        fragile.remove(key);
        fragileStale.remove(key);
    }

    void chunkLoaded(long chunk) {
        unloadedChunks.remove(chunk);
        unavailable.removeIf(key -> SectionKeys.chunkOf(key) == chunk);
    }

    /**
     * Notes an unload. Only chunks the mirror holds sections of are remembered, until {@link
     * #forgetDistant} drops them, so exploring doesn't grow the set; a fill reaching any other unloaded
     * chunk finds it missing, asks for it, and learns it is unloaded from the next batch.
     */
    void chunkUnloaded(long chunk) {
        if (!keysIn(chunk).isEmpty()) {
            unloadedChunks.add(chunk);
            distant = true;
        }
    }

    /** The mirrored sections of a chunk, lowest first. */
    List<Long> keysIn(long chunk) {
        List<Long> out = new ArrayList<>();
        for (int y = minSectionY; y <= maxSectionY; y++) {
            long key = SectionKeys.section(SectionKeys.chunkX(chunk), y, SectionKeys.chunkZ(chunk));
            if (sections.containsKey(key)) {
                out.add(key);
            }
        }
        return out;
    }

    void unavailable(long section) {
        if (!sections.containsKey(section)) {
            unavailable.add(section);
            distant = true;
        }
    }

    /**
     * Forgets the unloaded chunks and unavailable sections that nothing asks about any more, or the
     * mirror would remember every chunk that ever unloaded with a zone in or beside it: those with no
     * mirrored section in the chunk or in the four beside it.
     *
     * @param awaited the chunks to go on knowing about all the same
     */
    void forgetDistant(LongPredicate awaited) {
        if (!distant) {
            return;
        }
        distant = false;
        if (unloadedChunks.isEmpty() && unavailable.isEmpty()) {
            return;
        }
        Set<Long> near = new HashSet<>();
        for (long key : sections.keySet()) {
            int x = SectionKeys.x(key);
            int z = SectionKeys.z(key);
            near.add(SectionKeys.chunk(x, z));
            near.add(SectionKeys.chunk(x + 1, z));
            near.add(SectionKeys.chunk(x - 1, z));
            near.add(SectionKeys.chunk(x, z + 1));
            near.add(SectionKeys.chunk(x, z - 1));
        }
        LongPredicate forget = chunk -> !near.contains(chunk) && !awaited.test(chunk);
        unloadedChunks.removeIf(forget::test);
        unavailable.removeIf(key -> forget.test(SectionKeys.chunkOf(key)));
    }
}
