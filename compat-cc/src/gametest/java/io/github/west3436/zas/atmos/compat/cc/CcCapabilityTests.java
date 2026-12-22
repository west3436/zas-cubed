package io.github.west3436.zas.atmos.compat.cc;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.neoforge.capabilities.BlockCapability;
import net.neoforged.neoforge.capabilities.BlockCapabilityCache;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

/**
 * What another mod's block makes of a ZAS³ block beside it as that block changes. Cables, pipes and CC:
 * Tweaked's modems look a block's capabilities up once and keep the answer, through NeoForge's {@link
 * BlockCapabilityCache}, until the game says they have changed. It says so by itself only when a block
 * entity comes or goes, so a block whose capabilities depend on its state, or on another block, has to.
 */
@GameTestHolder(CcComputerTests.NAMESPACE)
@PrefixGameTestTemplate(false)
public final class CcCapabilityTests {
    private CcCapabilityTests() {}

    /** A capability of a block as another block keeps it. */
    private record Kept<T, C>(
            BlockCapability<T, C> capability,
            BlockPos pos,
            @Nullable C side,
            BlockCapabilityCache<T, C> cache) {
        static <T, C> Kept<T, C> of(
                ServerLevel level, BlockCapability<T, C> capability, BlockPos pos, @Nullable C side) {
            return new Kept<>(capability, pos, side, BlockCapabilityCache.create(capability, level, pos, side));
        }

        /** Whether what is kept is there or not as a new lookup is. It is asked again, and so kept again. */
        boolean right(ServerLevel level) {
            return (cache.getCapability() == null) == (level.getCapability(capability, pos, side) == null);
        }
    }

    /**
     * Every capability of every ZAS³ block, a computer's peripheral among them, kept from each side by a
     * block that looked before the block was placed, is found once it is; is still right after any
     * one of its state's properties changes in place, as when a pump is turned or a firelock is fitted
     * to an airlock; and is gone once the block is. A block of several parts, such as a large gas tank,
     * is watched at each (COMPAT-020, API-021).
     */
    @GameTest(template = "empty", batch = "zas_cc_capabilities")
    public static void compat_020_a_kept_capability_follows_its_block(GameTestHelper h) {
        Spot s = new Spot(h, 38);
        Devices.clear(s);
        for (BlockPos p : BlockPos.betweenClosed(s.abs(1, 1, 0), s.abs(7, 1, 6))) {
            s.level.setBlockAndUpdate(p, Spot.STONE); // for the blocks that need a floor
        }
        List<String> wrong = new ArrayList<>();
        int found = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            if (BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals("zas_atmos")) {
                found += follow(s, block, wrong) ? 1 : 0;
            }
        }
        Devices.clear(s);
        h.assertTrue(found > 20, "only " + found + " blocks have a capability");
        h.assertTrue(wrong.isEmpty(), "kept capabilities that are out of date: " + String.join("; ", wrong));
        h.succeed();
    }

    /** Watches one block through its changes, and says whether it had any capability. */
    private static boolean follow(Spot s, Block block, List<String> wrong) {
        BlockPos at = s.abs(4, 2, 3);
        BlockState state = block.defaultBlockState();
        place(s, at, state);
        List<BlockPos> parts = parts(s, at, block);
        remove(s, parts);
        if (parts.isEmpty()) {
            return false;
        }
        List<Kept<?, ?>> kept = keep(s, parts);
        place(s, at, state);
        boolean any = kept.stream().anyMatch(k -> k.cache().getCapability() != null);
        kept = check(s, parts, kept, block + " once placed", wrong);
        List<BlockState> states = parts.stream().map(s.level::getBlockState).toList();
        for (Property<?> property : state.getProperties()) {
            if (states.stream().map(st -> st.getValue(property)).distinct().count() > 1) {
                continue; // it says which part a block is, so it never changes in place
            }
            if (parts.size() > 1 && property instanceof DirectionProperty) {
                continue; // a block of several parts is only ever turned by placing it anew
            }
            for (List<BlockState> next = cycle(states, property); !next.equals(states); next = cycle(next, property)) {
                change(s, parts, next);
                String to = block + " with " + property.getName() + " "
                        + next.get(0).getValue(property);
                kept = check(s, parts, kept, to, wrong);
            }
            change(s, parts, states);
            kept = check(s, parts, kept, block + " with its " + property.getName() + " put back", wrong);
        }
        remove(s, parts);
        check(s, parts, kept, block + " once removed", wrong);
        return any;
    }

    private static List<BlockState> cycle(List<BlockState> states, Property<?> property) {
        return states.stream().map(state -> state.cycle(property)).toList();
    }

    /** Changes every part of a block in place, with no update to break it off its neighbours. */
    private static void change(Spot s, List<BlockPos> parts, List<BlockState> states) {
        for (int i = 0; i < parts.size(); i++) {
            s.level.setBlock(parts.get(i), states.get(i), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
    }

    /** Places a block with its other parts, if it has any. */
    private static void place(Spot s, BlockPos at, BlockState state) {
        s.level.setBlock(at, state, Block.UPDATE_ALL);
        state.getBlock().setPlacedBy(s.level, at, state, null, new ItemStack(state.getBlock()));
    }

    private static List<BlockPos> parts(Spot s, BlockPos at, Block block) {
        List<BlockPos> parts = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(at.offset(-2, -2, -2), at.offset(2, 2, 2))) {
            if (s.level.getBlockState(p).is(block)) {
                parts.add(p.immutable());
            }
        }
        return parts;
    }

    private static void remove(Spot s, List<BlockPos> parts) {
        for (BlockPos p : parts) {
            s.level.setBlock(p, Spot.AIR, Block.UPDATE_ALL);
        }
    }

    /** Every capability at each position, from every side and from none, looked up now and kept. */
    @SuppressWarnings("unchecked")
    private static List<Kept<?, ?>> keep(Spot s, List<BlockPos> parts) {
        List<Kept<?, ?>> kept = new ArrayList<>();
        for (BlockCapability<?, ?> capability : BlockCapability.getAll()) {
            for (BlockPos p : parts) {
                if (capability.contextClass() == Direction.class) {
                    BlockCapability<?, Direction> sided = (BlockCapability<?, Direction>) capability;
                    for (Direction side : Direction.values()) {
                        kept.add(Kept.of(s.level, sided, p, side));
                    }
                }
                kept.add(Kept.of(s.level, capability, p, null));
            }
        }
        kept.forEach(k -> k.cache().getCapability());
        return kept;
    }

    /** Notes what is kept wrongly after a change, and returns what to go on with: looked up again if any was. */
    private static List<Kept<?, ?>> check(
            Spot s, List<BlockPos> parts, List<Kept<?, ?>> kept, String change, List<String> wrong) {
        boolean right = true;
        for (Kept<?, ?> k : kept) {
            if (!k.right(s.level)) {
                if (right) { // one for each change says enough
                    wrong.add(change + ": " + k.capability().name() + " from " + k.side());
                }
                right = false;
            }
        }
        return right ? kept : keep(s, parts);
    }
}
