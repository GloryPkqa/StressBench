package com.pkqa.stressbench;

/**
 * Real monotonic 5-second trailing window tracker for live TPS and MSPT.
 * Avoids mislabeling a fixed 100-tick ring buffer as "last 5s" when server TPS drops below 20.
 */
final class LiveTickTracker {
    private static final long WINDOW_NANOS = 5_000_000_000L;
    private static final int CAPACITY = 512;

    record Snapshot(double tps, double avgMspt, double windowSeconds, int tickCount) {}

    private final long[] endNanos = new long[CAPACITY];
    private final double[] durationsMs = new double[CAPACITY];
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
        endNanos[head] = endNano;
        durationsMs[head] = Math.max(0.0, tickDurationMs);
        head = (head + 1) % CAPACITY;
        if (size < CAPACITY) size++;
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
            int idx = (head - 1 - i + CAPACITY) % CAPACITY;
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
        double rawTps = count / windowSec;
        double cap = targetTickRate > 20.0f ? targetTickRate : 20.0;
        double tps = Math.min(cap, Math.max(0.0, rawTps));
        double avgMspt = count > 0 ? (sumMs / count) : Double.NaN;
        return new Snapshot(tps, avgMspt, windowSec, count);
    }
}
