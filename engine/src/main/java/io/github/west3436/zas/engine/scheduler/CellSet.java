package io.github.west3436.zas.engine.scheduler;

import java.util.Arrays;

/** A sorted, de-duplicated set of cells, built by appending. */
final class CellSet {
    private long[] values = new long[64];
    private int size;

    void add(long cell) {
        if (size == values.length) {
            values = Arrays.copyOf(values, size * 2);
        }
        values[size++] = cell;
    }

    long[] sorted() {
        long[] out = Arrays.copyOf(values, size);
        Arrays.sort(out);
        int n = 0;
        for (int i = 0; i < out.length; i++) {
            if (n == 0 || out[i] != out[n - 1]) {
                out[n++] = out[i];
            }
        }
        return Arrays.copyOf(out, n);
    }
}
