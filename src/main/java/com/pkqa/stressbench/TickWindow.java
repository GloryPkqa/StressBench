package com.pkqa.stressbench;

import java.util.ArrayDeque;
import java.util.Arrays;

/** One HOLD window only. The gap includes deliberate sleep and all work outside the event pair. */
final class TickWindow {
    private static final long FIVE_SECONDS = 5_000_000_000L;
    private final ArrayDeque<Long> recentEnds = new ArrayDeque<>();
    private long start, lastEnd;
    private int size;
    private double minimumTps;
    private double[] durations = new double[128], gaps = new double[128];

    void reset(long now) {
        start = lastEnd = now;
        recentEnds.clear();
        size = 0;
        minimumTps = Double.NaN;
    }

    void record(long pre, long post) {
        if (pre < lastEnd || post < pre) return;
        if (size == durations.length) {
            durations = Arrays.copyOf(durations, size * 2);
            gaps = Arrays.copyOf(gaps, size * 2);
        }
        if (size > 0) gaps[size - 1] = (pre - lastEnd) / 1e6;
        durations[size++] = (post - pre) / 1e6;
        lastEnd = post;
        long cutoff = post - FIVE_SECONDS;
        while (!recentEnds.isEmpty() && recentEnds.peekFirst() <= cutoff) recentEnds.removeFirst();
        if (cutoff >= start) {
            // The trailing window ends at this Post, excluding its left boundary.
            // Preserve true observed TPS without silently capping at 20.0 (e.g. for /tick rate 40 experiments).
            double tps = (recentEnds.size() + 1) / 5.0;
            minimumTps = Double.isNaN(minimumTps) ? tps : Math.min(minimumTps, tps);
        }
        recentEnds.addLast(post);
    }

    int count() { return size; }
    double seconds() { return (lastEnd - start) / 1e9; }
    double minimumTps() { return minimumTps; }
    double[] durations() { return Arrays.copyOf(durations, size); }
    double[] gaps() { return Arrays.copyOf(gaps, Math.max(0, size - 1)); }
}
