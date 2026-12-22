package io.github.west3436.zas.engine.scheduler;

import java.util.Arrays;
import java.util.List;

/** What the parts of {@link DimensionEngine} do with arrays of ids. */
final class LongArrays {
    private LongArrays() {}

    /** One array after the other. */
    static long[] concat(long[] a, long[] b) {
        long[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    /** The distinct values of both, ascending. */
    static long[] union(long[] a, long[] b) {
        return Membership.sortedDistinct(concat(a, b));
    }

    /** A list's values, in its order. */
    static long[] toArray(List<Long> list) {
        long[] out = new long[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = list.get(i);
        }
        return out;
    }
}
