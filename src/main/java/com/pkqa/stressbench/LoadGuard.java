package com.pkqa.stressbench;

/**
 * Monotonic rolling 5-second emergency guard that spans phase transitions within a run.
 * Only reset when a new benchmark run starts, so sustained overload across PREPARING/WARMUP/HOLD/
 * round switches/WAITING_CONFIRM cannot evade the 5-second protection window.
 */
final class LoadGuard {
    private static final long FIVE_SECONDS = 5_000_000_000L;

    record WindowSnapshot(
        double windowTps,
        double windowMeanMspt,
        int sampleTicks,
        boolean tpsBelowThreshold,
        boolean msptAboveThreshold
    ) {}

    private long start;
    private long[] endNanos = new long[256];
    private double[] tickDurationsMs = new double[256];
    private int head = 0;
    private int size = 0;
    private WindowSnapshot lastSnapshot = null;
    private WindowSnapshot lastTriggeredSnapshot = null;

    void reset(long now) {
        start = now;
        head = 0;
        size = 0;
        lastSnapshot = null;
        lastTriggeredSnapshot = null;
    }

    WindowSnapshot lastSnapshot() {
        return lastSnapshot;
    }

    WindowSnapshot lastTriggeredSnapshot() {
        return lastTriggeredSnapshot;
    }

    boolean record(long now, double tickMs) {
        if (now < start) return false;
        double safeMs = Double.isFinite(tickMs) ? Math.max(0.0, tickMs) : 0.0;
        append(now, safeMs);

        long cutoff = now - FIVE_SECONDS;
        while (size > 0 && endNanos[head] <= cutoff) {
            head = (head + 1) % endNanos.length;
            size--;
        }

        if (now - start < FIVE_SECONDS || size == 0) {
            lastSnapshot = null;
            return false;
        }

        double sumMs = 0.0;
        int cap = endNanos.length;
        for (int i = 0; i < size; i++) {
            sumMs += tickDurationsMs[(head + i) % cap];
        }
        double tps = size / 5.0;
        double meanMs = sumMs / size;
        WindowSnapshot snap = new WindowSnapshot(tps, meanMs, size, tps < 10.0, meanMs > 85.0);
        lastSnapshot = snap;
        boolean tripped = emergency(tps, meanMs, 0.0);
        if (tripped) {
            lastTriggeredSnapshot = snap;
        }
        return tripped;
    }

    private void append(long now, double ms) {
        if (size == endNanos.length) {
            int oldCap = endNanos.length;
            int newCap = oldCap * 2;
            long[] newEnds = new long[newCap];
            double[] newMs = new double[newCap];
            for (int i = 0; i < size; i++) {
                int idx = (head + i) % oldCap;
                newEnds[i] = endNanos[idx];
                newMs[i] = tickDurationsMs[idx];
            }
            endNanos = newEnds;
            tickDurationsMs = newMs;
            head = 0;
        }
        int tail = (head + size) % endNanos.length;
        endNanos[tail] = now;
        tickDurationsMs[tail] = ms;
        size++;
    }

    static boolean emergency(double tps, double meanMs, double heapPct) {
        return tps < 10.0 || meanMs > 85.0 || heapPct > 95.0;
    }
}
