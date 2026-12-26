package com.pkqa.stressbench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class PlacementQueueTest {
    final List<Integer> requested = new ArrayList<>(), ready = new ArrayList<>(),
        placed = new ArrayList<>(), released = new ArrayList<>();

    PlacementQueue.Slot request(int id) {
        requested.add(id);
        return new PlacementQueue.Slot() {
            public boolean tryPlace() {
                if (!ready.contains(id)) return false;
                placed.add(id);
                return true;
            }
            public void close() { released.add(id); }
        };
    }

    @Test void boundedRequestsCanFinishOutOfOrderAndPlaceAtMostOnePerTick() {
        try (var queue = new PlacementQueue(5, 8, 2, 100, this::request)) {
            assertTrue(requested.isEmpty());
            for (int i = 0; i < 6; i++) assertFalse(queue.tick(i));
            assertEquals(List.of(6, 7), requested);
            ready.add(7);
            assertFalse(queue.tick(6));
            assertEquals(List.of(7), released);
            ready.addAll(List.of(6, 8));
            assertFalse(queue.tick(7));
            assertEquals(2, placed.size());
            assertTrue(queue.tick(8));
            assertEquals(List.of(7, 6, 8), placed);
            assertEquals(placed, released);
        }
        assertEquals(3, released.size());
    }

    @Test void stopReleasesEachRequestOnceAndNeverPlacesAfterCancellation() {
        var queue = new PlacementQueue(0, 5, 2, 100, this::request);
        queue.tick(0);
        queue.tick(1);
        queue.close();
        ready.addAll(requested);
        assertThrows(IllegalStateException.class, () -> queue.tick(2));
        queue.close();
        assertEquals(List.of(1, 2), released);
        assertTrue(placed.isEmpty());
    }

    @Test void timeoutAndFailedLoginReleaseOutstandingTickets() {
        try (var queue = new PlacementQueue(0, 3, 2, 100, this::request)) {
            queue.tick(0);
            queue.tick(1);
            assertThrows(IllegalStateException.class, () -> queue.tick(100));
        }
        assertEquals(requested, released);
        assertThrows(IllegalArgumentException.class, () -> {
            try (var queue = new PlacementQueue(2, 3, 1, 100, id -> new PlacementQueue.Slot() {
                public boolean tryPlace() { throw new IllegalArgumentException("collision"); }
                public void close() { released.add(id); }
            })) { queue.tick(0); }
        });
        assertEquals(List.of(1, 2, 3), released);
    }

    @Test void guardChecksCompleteWindowsAndDoesNotCarryOverBetweenPhases() {
        // Updated in 1.2.1: LoadGuard now uses a continuous rolling 5s sliding window across phases
        // and only resets on explicit reset() (new run).
        var guard = new LoadGuard();
        guard.reset(0);
        for (int i=1; i<=99; i++) assertFalse(guard.record(i * 50_000_000L, 12));
        assertFalse(guard.record(5_000_000_000L, 180));
        boolean trippedDuring5Tps = false;
        for (int i=1; i<=25; i++) {
            if (guard.record(5_000_000_000L + i * 200_000_000L, 1)) {
                trippedDuring5Tps = true;
                break;
            }
        }
        assertTrue(trippedDuring5Tps, "Rolling 5s guard must trip once trailing 5s TPS drops below 10");
        guard.reset(10_000_000_000L);
        for (int i=1; i<=49; i++) assertFalse(guard.record(10_000_000_000L + i * 100_000_000L, 90));
        assertTrue(guard.record(15_000_000_000L, 90));
    }

    @Test void configDefaultsAndLimits(@TempDir Path dir) throws Exception {
        var path = dir.resolve("stressbench.toml");
        var defaults = StressBenchConfig.loadOrCreate(path);
        assertEquals(2, defaults.preloadConcurrency);
        assertEquals(90, defaults.preloadTimeoutSeconds);
        // 1.2.0 strict validation: out-of-range values are rejected with diagnostics instead of silently clamped
        Files.writeString(path, "preload_concurrency = 99\npreload_timeout_seconds = 0\n");
        var invalid = StressBenchConfig.loadOrCreateValidated(path);
        assertFalse(invalid.isValid());
        assertEquals(2, invalid.issues().size());
        Files.writeString(path, "preload_concurrency = 4\npreload_timeout_seconds = 15\n");
        var valid = StressBenchConfig.loadOrCreateValidated(path);
        assertTrue(valid.isValid());
        assertEquals(4, valid.config().preloadConcurrency);
        assertEquals(15, valid.config().preloadTimeoutSeconds);
    }

    @Test void individualTimeoutStartsWhenTicketIsActuallyRequested() {
        try (var queue = new PlacementQueue(0, 2, 1, 100, this::request)) {
            assertFalse(queue.tick(0));
            ready.add(1);
            assertFalse(queue.tick(99));
            assertEquals(List.of(1), requested);
            assertFalse(queue.tick(120));
            ready.add(2);
            assertTrue(queue.tick(219));
        }
        assertEquals(List.of(1, 2), released);
    }

    @Test void exactEmergencyLimitsAreNotExceeded() {
        assertFalse(LoadGuard.emergency(10, 85, 95));
        assertTrue(LoadGuard.emergency(9.99, 5, 20));
        assertTrue(LoadGuard.emergency(20, 85.01, 20));
        assertTrue(LoadGuard.emergency(20, 12, 95.01));
    }

    @Test void cancelledPreparationHasTimingsButNoSyntheticSamples(@TempDir Path dir) throws Exception {
        var files = TierMetrics.writeReports(dir, new StressBenchConfig(), true, List.of(),
            "explore", 20, 20, 80, 45, 10, 8, 6, "stop", "test",
            List.of(new PlacementQueue.Stats(20, 4, 3.625, 13.75, false)));
        assertEquals(0, files.verdict.maxBots);
        var lines = Files.readAllLines(files.csvPath);
        assertEquals(1, lines.size());
        assertEquals(55, lines.getFirst().split(",", -1).length);
        assertTrue(Files.readString(files.mdPath).contains("| 20 | 4 | 3.63 | 13.75 | 中断 |"));
    }
}
