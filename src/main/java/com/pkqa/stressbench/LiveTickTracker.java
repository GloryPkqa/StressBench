package com.pkqa.stressbench;

/**
 * Real monotonic 5-second trailing window tracker for live TPS and MSPT.
 * Avoids mislabeling a fixed 100-tick ring buffer as "last 5s" when server TPS drops below 20.
 */
final class LiveTickTracker {
    private static final long WINDOW_NANOS = 5_000_000_000L;

    record Snapshot(double tps, double avgMspt, double windowSeconds, int tickCount) {}

    private long[] endNanos = new long[128];
    private double[] durationsMs = new double[endNanos.length];
    private int head = 0;
    private int size = 0;
    private long trackingStartNano = Long.MIN_VALUE;

    void reset() {
        head = 0;
        size = 0;
        trackingStartNano = Long.MIN_VALUE;
    }

    void record(long endNano, double tickDurationMs) {
        if (trackingStartNano == Long.MIN_VALUE) {
            trackingStartNano = endNano;
        }
        // Retain a complete time window even at elevated tick rates.
        while (size > 0 && endNanos[index(size - 1)] <= endNano - WINDOW_NANOS) size--;
        if (size == endNanos.length) {
            long[] ends = new long[size * 2];
            double[] durations = new double[ends.length];
            for (int i = 0; i < size; i++) {
                int slot = index(size - 1 - i);
                ends[i] = endNanos[slot];
                durations[i] = durationsMs[slot];
            }
            endNanos = ends;
            durationsMs = durations;
            head = size;
        }
        endNanos[head] = endNano;
        durationsMs[head] = Math.max(0.0, tickDurationMs);
        head = (head + 1) % endNanos.length;
        size++;
    }

    private int index(int age) {
        return (head - 1 - age + endNanos.length) % endNanos.length;
    }

    Snapshot snapshot(long nowNano, float targetTickRate) {
        if (trackingStartNano == Long.MIN_VALUE || size == 0) {
            return new Snapshot(Double.NaN, Double.NaN, 0.0, 0);
        }
        long elapsedSinceStart = Math.max(0L, nowNano - trackingStartNano);
        long windowNanos = Math.min(WINDOW_NANOS, elapsedSinceStart);
        long cutoff = nowNano - WINDOW_NANOS;

        int count = 0;
        double sumMs = 0.0;
        for (int i = 0; i < size; i++) {
            int idx = index(i);
            long ts = endNanos[idx];
            if (ts <= cutoff) break;
            if (ts <= nowNano) {
                count++;
                sumMs += durationsMs[idx];
            }
        }

        double windowSec = windowNanos / 1e9;
        if (windowSec < 0.25) {
            double avg = count > 0 ? sumMs / count : Double.NaN;
            return new Snapshot(Double.NaN, avg, windowSec, count);
        }
        // Avoid fencepost inflation before a full 5s window elapses: count ticks span (count - 1) intervals.
        double effectiveCount = (elapsedSinceStart < WINDOW_NANOS && count > 1) ? (count - 1) : count;
        double tps = Math.max(0.0, effectiveCount / windowSec);
        double avgMspt = count > 0 ? (sumMs / count) : Double.NaN;
        return new Snapshot(tps, avgMspt, windowSec, count);
    }
}
