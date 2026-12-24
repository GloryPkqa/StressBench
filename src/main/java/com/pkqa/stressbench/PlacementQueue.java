package com.pkqa.stressbench;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;

/** Driven only by the server thread. No job, callback or entity creation outlives close(). */
final class PlacementQueue implements AutoCloseable {
    interface Slot extends AutoCloseable {
        boolean tryPlace();
        @Override void close();
    }

    record Stats(int target, int added, double seconds, double longestStepMs, boolean complete) {}
    private record Request(int index, long started, Slot slot) {}

    private final List<Request> requests = new ArrayList<>();
    private final IntFunction<Slot> acquire;
    private final int target, limit;
    private final long timeoutNanos;
    private int next, placed;
    private boolean closed;

    PlacementQueue(int existing, int target, int limit, long timeoutNanos, IntFunction<Slot> acquire) {
        if (existing < 0 || existing > target || limit < 1 || timeoutNanos <= 0)
            throw new IllegalArgumentException("Invalid preparation settings");
        this.next = existing + 1;
        this.target = target;
        this.limit = limit;
        this.timeoutNanos = timeoutNanos;
        this.acquire = acquire;
    }

    boolean tick(long now) {
        if (closed) throw new IllegalStateException("Preparation already stopped");
        for (var request : requests) {
            if (now - request.started >= timeoutNanos)
                throw new IllegalStateException("假人 #" + request.index + " 等待起始区块超时");
        }
        // Keep a small number of tickets in flight and bound both admissions and logins per tick.
        if (next <= target && requests.size() < limit) {
            requests.add(new Request(next, now, acquire.apply(next)));
            next++;
        }
        var it = requests.iterator();
        while (it.hasNext()) {
            var request = it.next();
            if (!request.slot.tryPlace()) continue;
            it.remove();
            placed++;
            request.slot.close();
            break;
        }
        return next > target && requests.isEmpty();
    }

    int placed() { return placed; }
    int pending() { return requests.size(); }

    @Override public void close() {
        if (closed) return;
        closed = true;
        RuntimeException failure = null;
        for (var request : requests) {
            try { request.slot.close(); }
            catch (RuntimeException e) {
                if (failure == null) failure = e;
                else failure.addSuppressed(e);
            }
        }
        requests.clear();
        if (failure != null) throw failure;
    }
}
