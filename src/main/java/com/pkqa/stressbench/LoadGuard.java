package com.pkqa.stressbench;

/** Limit exposure to a stalled server without waiting for a long configured sampling window. */
final class LoadGuard {
    private long start;
    private int ticks;
    private double totalMs;

    void reset(long now) {
        start = now;
        ticks = 0;
        totalMs = 0;
    }

    boolean record(long now, double tickMs) {
        ticks++;
        totalMs += tickMs;
        long duration = now - start;
        if (duration < 5_000_000_000L) return false;
        boolean stop = emergency(ticks * 1e9 / duration, totalMs / ticks, 0);
        reset(now);
        return stop;
    }

    static boolean emergency(double tps, double meanMs, double heapPct) {
        return tps < 10.0 || meanMs > 85.0 || heapPct > 95.0;
    }
}
