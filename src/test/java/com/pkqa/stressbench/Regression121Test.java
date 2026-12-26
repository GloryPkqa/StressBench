package com.pkqa.stressbench;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive StressBench 1.2.1 regression test suite covering all five engineering objectives
 * and edge cases.
 */
class Regression121Test {
    @TempDir Path home;
    FakeServerHarness server;
    FakeServerHarness.FakeCaller console;
    StressBenchEngine engine;

    @BeforeEach
    void init() throws Exception {
        server = new FakeServerHarness(home);
        console = server.consoleCaller();
        engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
    }

    // ---- 1. Cross-phase rolling 5s emergency overload window ----

    @Test
    void crossPhaseOverloadStopsByFivePointTwoSeconds() {
        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 30, 3));
        server.runTicks(engine, 26, 3.0, 5.0); // 26 * 0.2s = 5.2s
        assertEquals(StressBenchEngine.State.IDLE, engine.getState(),
            "Sustained 5 TPS across warmup->hold must trip 5s emergency guard by 5.2s");
        assertEquals(0, server.trackedBotCount());
        assertEquals(0, server.activeTickets);
        List<String> ids = ReportHistory.listRunIds(home.resolve("reports"));
        assertEquals(1, ids.size());
        ReportHistory.RunRecord rec = ReportHistory.loadRun(home.resolve("reports"), ids.getFirst());
        assertNotNull(rec);
        assertEquals("EMERGENCY_GUARD", rec.stopKind());
    }

    @Test
    void healthyControlBriefDipRecoveryAndGuardReuseAfterTrip() {
        engine.setMode(console, "cluster");
        // First: trip emergency guard with external fake present (must preserve external fake)
        server.externalFakes = 2;
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 30, 3));
        server.runTicks(engine, 26, 3.0, 5.0);
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());
        assertEquals(0, server.trackedBotCount());
        assertEquals(2, server.externalFakes, "Emergency cleanup must never remove external fakes");

        // Second: reuse engine for a healthy run with a brief 1.5s dip that recovers to 20 TPS
        server.externalFakes = 0;
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 6, 3));
        server.runTicks(engine, 8, 3.0, 5.0); // 1.6s slow dip
        server.runTicks(engine, 220, 3.0, 20.0); // recovers to 20 TPS and completes
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());
        List<String> ids = ReportHistory.listRunIds(home.resolve("reports"));
        assertEquals(2, ids.size());
        ReportHistory.RunRecord latest = ReportHistory.loadRun(home.resolve("reports"), ids.getFirst());
        assertNotNull(latest);
        assertEquals("COMPLETED", latest.stopKind());
    }

    @Test
    void waitingConfirmWithZeroTimeoutStillTripsRollingGuard() throws Exception {
        Files.writeString(server.configPath(),
            "custom_pause_on_overload = true\ncustom_confirm_timeout_seconds = 0\n",
            StandardCharsets.UTF_8);
        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 2, 5, 3));
        // Run warmup cleanly (3s), then HOLD at 12 TPS (not <10 emergency, but <16.5 OVERLOADED) so tier 1 enters WAITING_CONFIRM
        while (engine.getState() != StressBenchEngine.State.HOLD) {
            server.advanceTick(engine, 3.0, 50.0);
        }
        while (engine.getState() == StressBenchEngine.State.HOLD) {
            server.advanceTick(engine, 30.0, 1000.0 / 12.0); // 12 TPS -> OVERLOADED, enters WAITING_CONFIRM
        }
        assertEquals(StressBenchEngine.State.WAITING_CONFIRM, engine.getState());
        // Now drop to 5 TPS during WAITING_CONFIRM (even with timeout=0) -> rolling 5s guard trips
        server.runTicks(engine, 26, 3.0, 5.0);
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());
        assertEquals(0, server.trackedBotCount());
        ReportHistory.RunRecord rec = ReportHistory.loadRun(home.resolve("reports"),
            ReportHistory.listRunIds(home.resolve("reports")).getFirst());
        assertEquals("EMERGENCY_GUARD", rec.stopKind());
    }

    // ---- 2. Lightweight population/slot reads & short-lived interference ----

    @Test
    void previewMonitorAndCachedStatusAvoidExtraFullSnapshots() {
        var admin = server.addPlayer("AdminOne", true);
        var caller = server.playerCaller(admin);
        engine.setMode(caller, "cluster");

        server.fullSnapshotCalls = 0;
        for (int i = 0; i < 10; i++) {
            assertEquals(1, engine.previewCustom(caller, 1, 1, 1, 30, 3));
        }
        assertEquals(0, server.fullSnapshotCalls, "10 previews must not trigger any full world/entity snapshot");

        // Measure 30s HOLD with monitor OFF
        engine.monitorCommand(caller, "off");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 30, 3));
        while (engine.getState() != StressBenchEngine.State.HOLD) {
            server.advanceTick(engine, 3.0, 50.0);
        }
        server.fullSnapshotCalls = 0;
        while (engine.getState() == StressBenchEngine.State.HOLD) {
            server.advanceTick(engine, 3.0, 50.0);
        }
        int scansMonitorOff = server.fullSnapshotCalls;
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());

        // Measure 30s HOLD with monitor ON + repeated /stresstest status calls
        engine.monitorCommand(caller, "on");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 30, 3));
        while (engine.getState() != StressBenchEngine.State.HOLD) {
            server.advanceTick(engine, 3.0, 50.0);
        }
        server.fullSnapshotCalls = 0;
        int tickInHold = 0;
        while (engine.getState() == StressBenchEngine.State.HOLD) {
            server.advanceTick(engine, 3.0, 50.0);
            tickInHold++;
            if (tickInHold == 40 || tickInHold == 60) {
                caller.clearMessages();
                engine.printStatus(caller);
                assertTrue(caller.allMessages().contains("快照") || caller.allMessages().contains("cached"),
                    "Status during HOLD should reuse cached snapshot with age tag: " + caller.allMessages());
            }
        }
        int scansMonitorOn = server.fullSnapshotCalls;
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());

        assertTrue(scansMonitorOn <= scansMonitorOff,
            "Monitor ON + status during 30s HOLD must not increase full world snapshots (" + scansMonitorOn + " vs " + scansMonitorOff + ")");
    }

    @Test
    void shortLivedExternalFakeCapturedAndDisqualifiesRepeatVerified() throws Exception {
        Files.writeString(server.configPath(), "samples_per_tier = 3\n", StandardCharsets.UTF_8);
        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 30, 3));

        int holdTick = 0;
        int externalTicks = 0;
        while (engine.getState() != StressBenchEngine.State.IDLE) {
            if (engine.getState() == StressBenchEngine.State.HOLD) {
                holdTick++;
                server.externalFakes = (holdTick >= 4 && holdTick <= 9) ? 1 : 0;
                if (server.externalFakes > 0) externalTicks++;
            } else {
                holdTick = 0;
                server.externalFakes = 0;
            }
            server.advanceTick(engine, 3.0, 50.0);
        }
        server.externalFakes = 0;
        assertEquals(18, externalTicks);

        Path reportsDir = home.resolve("reports");
        String id = ReportHistory.listRunIds(reportsDir).getFirst();
        ReportHistory.RunRecord rec = ReportHistory.loadRun(reportsDir, id);
        assertNotNull(rec);
        assertEquals(3, rec.rounds().size());
        for (var r : rec.rounds()) {
            assertFalse("未观察到异常".equals(r.issues()) || "None observed".equalsIgnoreCase(r.issues()),
                "Transient external fake must be recorded in issues, got: " + r.issues());
        }
        String metaJson = Files.readString(reportsDir.resolve("stress_meta_" + id + ".json"), StandardCharsets.UTF_8);
        assertTrue(metaJson.contains("\"verifiedOptimalBots\": 0"),
            "Transient external fake interference must disqualify verifiedOptimalBots: " + metaJson);
    }

    @Test
    void transientRealPlayerJoinAndRoundResetAreTrackedAccurately() throws Exception {
        Files.writeString(server.configPath(), "samples_per_tier = 2\n", StandardCharsets.UTF_8);
        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 5, 3));

        int roundSeen = 0;
        int holdTick = 0;
        StressBenchEngine.State prev = engine.getState();
        FakeServerHarness.FakePlayer visitor = null;
        while (engine.getState() != StressBenchEngine.State.IDLE) {
            if (prev != StressBenchEngine.State.HOLD && engine.getState() == StressBenchEngine.State.HOLD) {
                roundSeen++;
                holdTick = 0;
            }
            prev = engine.getState();
            if (engine.getState() == StressBenchEngine.State.HOLD) {
                holdTick++;
                // Visitor joins for ONLY 2 ticks in round 1, NOT in round 2!
                if (roundSeen == 1 && holdTick == 5) {
                    visitor = server.addPlayer("QuickVisitor", false);
                } else if (roundSeen == 1 && holdTick == 7 && visitor != null) {
                    server.removePlayer(visitor.uuid);
                    visitor = null;
                }
            }
            server.advanceTick(engine, 3.0, 50.0);
        }

        Path reportsDir = home.resolve("reports");
        ReportHistory.RunRecord rec = ReportHistory.loadRun(reportsDir, ReportHistory.listRunIds(reportsDir).getFirst());
        assertNotNull(rec);
        assertEquals(2, rec.rounds().size());
        assertEquals(1, rec.rounds().get(0).realPlayers(), "Round 1 must capture 2-tick transient real player");
        assertEquals(0, rec.rounds().get(1).realPlayers(), "Round 2 must reset cleanly without leaking round 1 real player");
    }

    @Test
    void briefBotShortfallMidHoldIsCaptured() {
        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 2, 1, 2, 5, 3));
        int holdTick = 0;
        while (engine.getState() != StressBenchEngine.State.IDLE) {
            if (engine.getState() == StressBenchEngine.State.HOLD) {
                holdTick++;
                if (holdTick == 6) server.dropBotTemporarily("sb_bot_2");
                if (holdTick == 8) server.restoreBot("sb_bot_2");
            }
            server.advanceTick(engine, 3.0, 50.0);
        }
        ReportHistory.RunRecord rec = ReportHistory.loadRun(home.resolve("reports"),
            ReportHistory.listRunIds(home.resolve("reports")).getFirst());
        assertNotNull(rec);
        assertEquals("POPULATION_SHORTFALL", rec.stopKind());
        assertEquals(1, rec.rounds().getFirst().minimumBots());
    }

    // ---- 3. Speed-adjusted experiments & uncapped real TPS ----

    @Test
    void fortyTpsPreservesUncappedTpsAndIsNotStandardCapacity() throws Exception {
        Files.writeString(server.configPath(), "samples_per_tier = 3\n", StandardCharsets.UTF_8);
        server.targetTickRate = 40.0f;
        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 30, 3));

        while (engine.getState() != StressBenchEngine.State.IDLE) {
            server.advanceTick(engine, 3.0, 25.0);
        }

        Path reportsDir = home.resolve("reports");
        String id = ReportHistory.listRunIds(reportsDir).getFirst();
        ReportHistory.RunRecord rec = ReportHistory.loadRun(reportsDir, id);
        assertNotNull(rec);
        assertEquals(3, rec.rounds().size());
        assertTrue(rec.speedAdjusted());
        ReportHistory.RoundRow r0 = rec.rounds().getFirst();
        assertTrue(r0.tpsAvg() > 39.0 && r0.tpsAvg() < 41.0, "Got tpsAvg=" + r0.tpsAvg());
        assertTrue(Double.isFinite(r0.tpsMin5s()) && r0.tpsMin5s() > 39.0, "Got tpsMin5s=" + r0.tpsMin5s());

        String metaJson = Files.readString(reportsDir.resolve("stress_meta_" + id + ".json"), StandardCharsets.UTF_8);
        assertTrue(metaJson.contains("\"speedAdjusted\": true"));
        assertTrue(metaJson.contains("\"verifiedOptimalBots\": 0"));
        assertTrue(metaJson.contains("\"qualifiedOptimalBots\": 0"));
        String md = Files.readString(reportsDir.resolve("stress_report_" + id + ".md"), StandardCharsets.UTF_8);
        String html = Files.readString(reportsDir.resolve("stress_report_" + id + ".html"), StandardCharsets.UTF_8);
        assertTrue(md.contains("调速实验"));
        assertTrue(html.contains("调速实验") && html.contains("40.00"));
    }

    @Test
    void midRunTickRateChangeAndBriefRestoreDisqualifyStandardCapacity() throws Exception {
        Files.writeString(server.configPath(), "samples_per_tier = 3\ncustom_pause_on_overload = true\n", StandardCharsets.UTF_8);
        // Case A: 15 -> 20 TPS across pause/continue (mirrors real report 20261224_193543_568)
        server.targetTickRate = 15.0f;
        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 2, 30, 3));

        while (engine.getState() != StressBenchEngine.State.WAITING_CONFIRM
            && engine.getState() != StressBenchEngine.State.IDLE) {
            server.advanceTick(engine, 3.0, 1000.0 / 15.0);
        }
        assertEquals(StressBenchEngine.State.WAITING_CONFIRM, engine.getState());
        server.targetTickRate = 20.0f;
        assertEquals(1, engine.confirmContinue(console));
        while (engine.getState() != StressBenchEngine.State.IDLE) {
            server.advanceTick(engine, 3.0, 50.0);
        }

        Path reportsDir = home.resolve("reports");
        String id1520 = ReportHistory.listRunIds(reportsDir).getFirst();
        ReportHistory.RunRecord rec1520 = ReportHistory.loadRun(reportsDir, id1520);
        assertNotNull(rec1520);
        assertTrue(rec1520.rounds().size() >= 4, "15->20 pause/continue run must record tier 1 + 3 rounds of tier 2");
        assertTrue(rec1520.speedAdjusted());
        assertEquals(0, rec1520.verifiedOptimalBots());
        assertEquals(0, rec1520.qualifiedOptimalBots());
        String md1520 = Files.readString(reportsDir.resolve("stress_report_" + id1520 + ".md"), StandardCharsets.UTF_8);
        assertTrue(md1520.contains("调速实验") && md1520.contains("硬件性能不足"));

        // Case B: Brief 25 -> 20 TPS restore during warmup still marks speed-adjusted
        server.targetTickRate = 25.0f;
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 30, 3));
        int ticks = 0;
        while (engine.getState() != StressBenchEngine.State.IDLE) {
            ticks++;
            if (ticks == 10) server.targetTickRate = 20.0f;
            server.advanceTick(engine, 3.0, server.targetTickRate > 20.0f ? 40.0 : 50.0);
        }
        String id2520 = ReportHistory.listRunIds(reportsDir).getFirst();
        ReportHistory.RunRecord rec2520 = ReportHistory.loadRun(reportsDir, id2520);
        assertTrue(rec2520.speedAdjusted());
        assertEquals(0, rec2520.verifiedOptimalBots());

        // Case C: Clean 20 TPS 3x30s control still gets verifiedOptimalBots = 1
        server.targetTickRate = 20.0f;
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 30, 3));
        while (engine.getState() != StressBenchEngine.State.IDLE) {
            server.advanceTick(engine, 3.0, 50.0);
        }
        String idClean = ReportHistory.listRunIds(reportsDir).getFirst();
        ReportHistory.RunRecord recClean = ReportHistory.loadRun(reportsDir, idClean);
        assertFalse(recClean.speedAdjusted());
        assertEquals(1, recClean.verifiedOptimalBots());

        // Compare clean vs speed-adjusted must carry explicit caveat
        var cmp = ReportHistory.compare(recClean, rec1520, StressBenchI18n.Lang.ZH_CN);
        assertTrue(String.join("\n", cmp.qualityCaveats()).contains("调速实验"));
    }

    // ---- 4. Corrupted & incomplete historical report handling ----

    @Test
    void corruptedCsvFieldsAndTruncatedRowNeverProduceNaNAndAreSkipped() throws Exception {
        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 5, 3));
        server.runTicks(engine, 180, 3.0, 20.0);
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());

        Path reportsDir = home.resolve("reports");
        String id = ReportHistory.listRunIds(reportsDir).getFirst();
        ReportHistory.RunRecord clean = ReportHistory.loadRun(reportsDir, id);
        assertNotNull(clean);

        Path csv = reportsDir.resolve("stress_results_" + id + ".csv");
        List<String> origLines = Files.readAllLines(csv, StandardCharsets.UTF_8);
        String header = origLines.getFirst().startsWith("\uFEFF") ? origLines.getFirst().substring(1) : origLines.getFirst();
        List<String> cols = Arrays.asList(header.split(",", -1));

        // Verify valid tpsMin5s = NA is NOT misclassified as corrupted
        String[] naValues = origLines.get(1).split(",", -1);
        naValues[cols.indexOf("最低5秒TPS")] = "NA";
        Files.write(csv, List.of(origLines.getFirst(), String.join(",", naValues)), StandardCharsets.UTF_8);
        ReportHistory.RunRecord withValidNa = ReportHistory.loadRun(reportsDir, id);
        assertNotNull(withValidNa);
        assertFalse(withValidNa.hasCorruptions(), "Legitimate tpsMin5s=NA must not be flagged as corrupted");
        assertEquals(1, ReportHistory.compare(clean, withValidNa, StressBenchI18n.Lang.ZH_CN).matchedTiers().size());

        Map<String, String> corruptions = new LinkedHashMap<>();
        corruptions.put("平均TPS", "oops");
        corruptions.put("MSPT_P95(ms)", "oops");
        corruptions.put("实际假人数", "");
        corruptions.put("测试模式", "explore");
        corruptions.put("最低假人数", "");
        corruptions.put("轮次", "");

        for (var entry : corruptions.entrySet()) {
            String[] values = origLines.get(1).split(",", -1);
            values[cols.indexOf(entry.getKey())] = entry.getValue();
            Files.write(csv, List.of(origLines.getFirst(), String.join(",", values)), StandardCharsets.UTF_8);

            ReportHistory.RunRecord damaged = ReportHistory.loadRun(reportsDir, id);
            assertNotNull(damaged);
            assertTrue(damaged.hasCorruptions(), "Corruption not detected for " + entry.getKey());
            ReportHistory.ComparisonResult cmp = ReportHistory.compare(clean, damaged, StressBenchI18n.Lang.ZH_CN);
            assertTrue(cmp.matchedTiers().isEmpty(),
                "Corrupted field [" + entry.getKey() + "=" + entry.getValue() + "] must not match as a valid tier");
            String rendered = String.join("\n", ReportHistory.formatComparisonLines(cmp, StressBenchI18n.Lang.ZH_CN));
            assertFalse(rendered.contains("NaN"), "Never emit NaN:\n" + rendered);
            assertTrue(rendered.contains("损坏"), "Must explain corruption reason:\n" + rendered);
        }

        // Truncated CSV row (only 10 columns)
        Files.write(csv, List.of(origLines.getFirst(), "1,1,1,0,cluster,5.0,100,20.0,20.0,3.0"), StandardCharsets.UTF_8);
        ReportHistory.RunRecord trunc = ReportHistory.loadRun(reportsDir, id);
        assertNotNull(trunc);
        assertTrue(trunc.hasCorruptions());
        assertTrue(ReportHistory.compare(clean, trunc, StressBenchI18n.Lang.ZH_CN).matchedTiers().isEmpty());
    }

    @Test
    void orphanHtmlHalfWrittenMetaAndMidWriteFailureHandledSafely() throws Exception {
        engine.setMode(console, "cluster");
        for (int run = 0; run < 2; run++) {
            assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 5, 3));
            server.runTicks(engine, 180, 3.0, 20.0);
        }

        Path reportsDir = home.resolve("reports");
        // Write 2 newer orphan HTMLs + 1 newer half-written truncated JSON
        Files.writeString(reportsDir.resolve("stress_report_20990101_000001_000.html"), "<html>orphan1</html>", StandardCharsets.UTF_8);
        Files.writeString(reportsDir.resolve("stress_report_20990101_000002_000.html"), "<html>orphan2</html>", StandardCharsets.UTF_8);
        Files.writeString(reportsDir.resolve("stress_meta_20990101_000003_000.json"), "{\"schemaVersion\":\"1.2.1\",\"runId\":\"2099", StandardCharsets.UTF_8);

        ReportHistory.HistoryScan scan = ReportHistory.scanRecent(reportsDir, 2);
        assertEquals(2, scan.validRuns().size(), "Must skip orphan HTML and half-written JSON to collect 2 valid runs");
        assertEquals(3, scan.skippedEntries().size(), "Must report all 3 skipped invalid/orphan entries");

        console.clearMessages();
        engine.lastReportCommand(console);
        String lastOut = console.allMessages();
        assertTrue(lastOut.contains(scan.validRuns().get(0).runId()));
        assertTrue(lastOut.contains("3"), "last should report skipped count: " + lastOut);

        console.clearMessages();
        engine.compareCommand(console, null, null);
        String cmpOut = console.allMessages();
        assertTrue(cmpOut.contains(scan.validRuns().get(0).runId()) && cmpOut.contains(scan.validRuns().get(1).runId()));

        // Explicitly specifying orphan or corrupted ID must fail clearly (never silently substitute)
        console.clearMessages();
        assertEquals(0, engine.reportDetailCommand(console, "20990101_000001_000", 1));
        assertTrue(console.allMessages().contains("孤立 HTML") || console.allMessages().contains("Orphan HTML"));
        console.clearMessages();
        assertEquals(0, engine.compareCommand(console, "20990101_000003_000", scan.validRuns().get(0).runId()));
        assertTrue(console.allMessages().contains("截断或损坏") || console.allMessages().contains("truncated or corrupted"));

        // Simulated mid-write failure leaves ZERO valid or stray files behind
        int validBefore = ReportHistory.listRunIds(reportsDir).size();
        TierMetrics.failMidWriteForTesting = true;
        try {
            assertThrows(Exception.class, () -> TierMetrics.writeReports(
                home, new StressBenchConfig(), true, List.of(), "cluster", 1, 1, 1, 5, 3, 6, 4, "test", "test"));
        } finally {
            TierMetrics.failMidWriteForTesting = false;
        }
        assertEquals(validBefore, ReportHistory.listRunIds(reportsDir).size(),
            "Mid-write failure must never leave a partial report visible as valid");
    }

    // ---- 5. Compact chat output & ID-bound pagination ----

    @Test
    void largeReportCompactLastAndIdBoundPaginationAcrossNewRunsAndRevokedOp() throws Exception {
        Files.writeString(server.configPath(), "samples_per_tier = 3\n", StandardCharsets.UTF_8);
        var admin = server.addPlayer("PageAdmin", true);
        var caller = server.playerCaller(admin);
        engine.setMode(caller, "cluster");
        server.maxPlayers = 100;

        // Create run A: 25 tiers x 3 rounds = 75 rows
        assertEquals(1, engine.startCustomTest(console, 1, 1, 25, 5, 3));
        while (engine.getState() != StressBenchEngine.State.IDLE) {
            server.advanceTick(engine, 3.0, 50.0);
        }
        String runA = ReportHistory.listRunIds(home.resolve("reports")).getFirst();

        // Default /stresstest last must be <= 12 lines
        caller.clearMessages();
        engine.lastReportCommand(caller);
        assertTrue(caller.successes.size() <= 12,
            "Default /stresstest last on 25 tiers x 3 rounds must be <= 12 lines, got: " + caller.successes.size());
        // Must contain an ID-bound Details button pointing specifically to runA
        String detailCmd = caller.richSuccesses.stream().flatMap(l -> l.parts().stream())
            .filter(p -> p.clickAction() == ServerAccess.ClickAction.RUN_COMMAND && p.clickValue().contains("report " + runA))
            .map(ServerAccess.ChatPart::clickValue).findFirst().orElse(null);
        assertNotNull(detailCmd, "In-game last must expose ID-bound report detail button");
        assertEquals("/stresstest report " + runA + " 1", detailCmd);

        // Open page 1 of runA
        caller.clearMessages();
        assertEquals(1, engine.reportDetailCommand(caller, runA, 1));
        assertTrue(caller.successes.size() <= 12);
        String nextCmd = caller.richSuccesses.stream().flatMap(l -> l.parts().stream())
            .filter(p -> p.clickAction() == ServerAccess.ClickAction.RUN_COMMAND && p.clickValue().equals("/stresstest report " + runA + " 2"))
            .map(ServerAccess.ChatPart::clickValue).findFirst().orElse(null);
        assertNotNull(nextCmd, "Page 1 must provide ID-bound Next button for runA");

        // Now complete a brand-new run B (1 tier x 3 rounds) while admin is paging runA!
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 5, 3));
        while (engine.getState() != StressBenchEngine.State.IDLE) {
            server.advanceTick(engine, 3.0, 50.0);
        }
        String runB = ReportHistory.listRunIds(home.resolve("reports")).getFirst();
        assertNotEquals(runA, runB);

        // Clicking Page 2 of runA STILL renders runA (NEVER jumps to runB!)
        caller.clearMessages();
        assertEquals(1, engine.reportDetailCommand(caller, runA, 2));
        assertTrue(caller.allMessages().contains(runA));
        assertFalse(caller.allMessages().contains(runB));

        // Paginated compare of runA vs runB stays bound to runA & runB even after run C completes
        caller.clearMessages();
        assertEquals(1, engine.compareCommand(caller, runA, runB, 1));
        assertTrue(caller.successes.size() <= 12);
        String cmpNext = caller.richSuccesses.stream().flatMap(l -> l.parts().stream())
            .filter(p -> p.clickAction() == ServerAccess.ClickAction.RUN_COMMAND
                && p.clickValue().equals("/stresstest compare " + runA + " " + runB + " 2"))
            .map(ServerAccess.ChatPart::clickValue).findFirst().orElse(null);
        assertNotNull(cmpNext, "Long compare must provide ID-bound Next button");

        // Complete run C
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 5, 3));
        while (engine.getState() != StressBenchEngine.State.IDLE) {
            server.advanceTick(engine, 3.0, 50.0);
        }
        String runC = ReportHistory.listRunIds(home.resolve("reports")).getFirst();
        assertNotEquals(runB, runC);

        // Page 2 of compare(runA, runB) still compares runA & runB, never jumps to runC
        caller.clearMessages();
        assertEquals(1, engine.compareCommand(caller, runA, runB, 2));
        assertTrue(caller.allMessages().contains(runA) && caller.allMessages().contains(runB));
        assertFalse(caller.allMessages().contains(runC));

        // Out-of-bounds page fails gracefully in zh_cn and en_us
        caller.clearMessages();
        assertEquals(0, engine.reportDetailCommand(caller, runA, 99));
        assertTrue(caller.allMessages().contains("超出范围"));
        engine.setLanguageCommand(caller, "en_us");
        caller.clearMessages();
        assertEquals(0, engine.reportDetailCommand(caller, runA, 99));
        assertTrue(caller.allMessages().contains("out of bounds"));

        // Console gets copyable command without leading slash
        console.clearMessages();
        assertEquals(1, engine.reportDetailCommand(console, runA, 1));
        assertTrue(console.allMessages().contains("stresstest report " + runA + " 2"));

        // Revoking OP immediately blocks stale Next button!
        admin.admin = false;
        caller.clearMessages();
        assertEquals(0, engine.reportDetailCommand(caller, runA, 2));
        assertEquals(0, engine.compareCommand(caller, runA, runB, 2));
        assertTrue(caller.allMessages().contains("Permission denied"));
    }

    @Test
    void emptyReportPageHandledGracefully() throws Exception {
        // Stop immediately during PREPARING so 0 sampling rounds are recorded
        server.instantChunks = false;
        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 2, 1, 2, 5, 3));
        server.runTicks(engine, 2, 3.0, 20.0);
        assertEquals(1, engine.stopTest(console, "stop"));
        String id = ReportHistory.listRunIds(home.resolve("reports")).getFirst();

        console.clearMessages();
        assertEquals(1, engine.reportDetailCommand(console, id, 1));
        assertTrue(console.allMessages().contains("无正式采样轮次"));
        assertEquals(0, engine.reportDetailCommand(console, id, 2));
    }
}
