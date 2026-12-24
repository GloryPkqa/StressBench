package com.pkqa.stressbench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for all 7 operator issues uncovered in the StressBench 1.1.1 review.
 * Confirmed failing 7/7 on 1.1.1 baseline logic before applying 1.2.0 fixes.
 */
class Phase1RegressionTest {

    // Issue 1: Start bots > max bots and slot oversubscription protection
    @Test
    void issue1_startExceedingMaxBotsOrRemainingSlotsIsRejectedWithoutSideEffects(@TempDir Path temp) throws Exception {
        FakeServerHarness server = new FakeServerHarness(temp);
        server.maxPlayers = 2;
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        FakeServerHarness.FakeCaller console = server.consoleCaller();

        int rc = engine.startCustomTest(console, 3, 1, 1, 5, 3);
        assertEquals(0, rc, "startBots (3) > maxBots (1) must be rejected directly");
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());
        assertEquals(0, server.trackedBotCount());
        assertEquals(0, server.ticketsRequestedTotal);
        assertFalse(Files.exists(server.dirtyMarkerPath()), "Invalid start must not mark world dirty");
        assertFalse(console.failures.isEmpty(), "Must explain conflict between startBots=3 and maxBots=1");
        assertTrue(console.allMessages().contains("3") && console.allMessages().contains("1"));
    }

    // Issue 2: Emergency 5-second LoadGuard must stay active during WAITING_CONFIRM even if timeout == 0
    @Test
    void issue2_overloadPauseContinuesEmergencyGuardAndPrioritizesStopAndCleanup(@TempDir Path temp) throws Exception {
        FakeServerHarness server = new FakeServerHarness(temp);
        Files.writeString(server.configPath(),
            "custom_pause_on_overload = true\ncustom_confirm_timeout_seconds = 0\n",
            StandardCharsets.UTF_8);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        FakeServerHarness.FakeCaller console = server.consoleCaller();
        FakeServerHarness.FakePlayer admin = server.addPlayer("AdminOp", true);
        engine.monitorCommand(server.playerCaller(admin), "on");

        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 2, 5, 3));
        server.runTicks(engine, 65, 5.0, 20.0);
        server.runTicks(engine, 80, 8.0, 15.0);
        assertEquals(StressBenchEngine.State.WAITING_CONFIRM, engine.getState());
        assertEquals(1, server.trackedBotCount());

        String joined = String.join("\n", admin.systemMessages);
        int stopIdx = joined.indexOf("停止并清理");
        int contIdx = joined.indexOf("继续下一档");
        assertTrue(stopIdx >= 0 && contIdx > stopIdx,
            "Pause UI must prioritize '停止并清理' button first before continue");
        assertTrue(joined.contains("保留在线假人: 1"), "Pause prompt must display retained bot count");

        // Drop to 5 TPS during WAITING_CONFIRM even with custom_confirm_timeout_seconds = 0
        server.runTicks(engine, 30, 12.0, 5.0);
        assertEquals(StressBenchEngine.State.IDLE, engine.getState(),
            "5s emergency guard must terminate paused run when TPS stays at 5");
        assertEquals(0, server.trackedBotCount(), "Owned bots must be cleaned up on emergency stop");
        assertEquals(0, server.activeTickets, "All chunk tickets must be released");

        // Extra ticks after emergency stop must NOT spawn late bots or duplicate reports
        server.runTicks(engine, 20, 5.0, 20.0);
        assertEquals(0, server.trackedBotCount());

        List<Path> reports;
        try (Stream<Path> s = Files.list(server.serverDirectory().resolve("reports"))) {
            reports = s.filter(p -> p.getFileName().toString().startsWith("stress_report_")
                && p.getFileName().toString().endsWith(".md")).toList();
        }
        assertEquals(1, reports.size(), "Must produce exactly one report without duplicates");
        String md = Files.readString(reports.getFirst(), StandardCharsets.UTF_8);
        assertTrue(md.contains("暂停") && md.contains("紧急熔断"), "Report must record emergency stop during pause phase");

        // Controller must be cleanly reusable after emergency stop
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 5, 3));
        assertEquals(StressBenchEngine.State.PREPARING, engine.getState());
        engine.stopTest(console, "stop");
    }

    // Issue 3: Manually selected mode must be respected by both default start and custom start, and survive reload
    @Test
    void issue3_manualModeSelectionAppliesToParameterlessStartAndSurvivesReload(@TempDir Path temp) throws Exception {
        FakeServerHarness server = new FakeServerHarness(temp);
        server.maxPlayers = 200;
        Files.writeString(server.configPath(),
            "default_start_bots = 2\ndefault_step_bots = 2\ndefault_max_bots = 4\n"
                + "default_hold_seconds = 5\ndefault_warmup_seconds = 3\ndefault_mode = \"explore\"\n",
            StandardCharsets.UTF_8);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        FakeServerHarness.FakeCaller console = server.consoleCaller();

        assertEquals(1, engine.setMode(console, "idle"));
        assertEquals(Scenario.IDLE, engine.getMode());

        assertEquals(1, engine.reloadConfigCommand(console));
        assertEquals(Scenario.IDLE, engine.getMode(), "reload must not silently reset manual mode");

        assertEquals(1, engine.startDefaultTest(console));
        assertEquals(Scenario.IDLE, engine.getMode(), "parameterless start must keep manual mode 'idle'");
        engine.stopTest(console, "stop");

        // Explicit restore to config default mode
        assertEquals(1, engine.setMode(console, "default"));
        assertEquals(Scenario.EXPLORE, engine.getMode());
    }

    // Issue 4: Config typos, invalid enum/bool, out-of-range numbers, duplicates, and conflicts must be reported & block start
    @Test
    void issue4_invalidConfigReportsLineKeyAndSuggestionRetainsLastGoodAndBlocksStart(@TempDir Path temp) throws Exception {
        FakeServerHarness server = new FakeServerHarness(temp);
        Files.writeString(server.configPath(),
            "default_start_bots = 2\ndefault_step_bots = 1\ndefault_max_bots = 4\n"
                + "default_hold_seconds = 10\ndefault_warmup_seconds = 3\ndefault_mode = \"cluster\"\n",
            StandardCharsets.UTF_8);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        FakeServerHarness.FakeCaller console = server.consoleCaller();
        assertEquals(1, engine.reloadConfigCommand(console));
        assertEquals(4, engine.getConfig(server).defaultMaxBots);

        Files.writeString(server.configPath(),
            "[default_ladder]\n"
                + "default_start_bots = 1\n"
                + "default_max_bot = 2\n"
                + "default_mode = \"cluser\"\n",
            StandardCharsets.UTF_8);
        console.clearMessages();
        int reloadRc = engine.reloadConfigCommand(console);
        assertEquals(0, reloadRc, "Reload with typo keys/values must fail instead of reporting success");
        String errText = console.allMessages();
        assertTrue(errText.contains("default_max_bot") && errText.contains("default_max_bots"),
            "Must point out unknown key and suggest default_max_bots");
        assertTrue(errText.contains("cluser") && errText.contains("cluster"),
            "Must point out invalid mode value and suggest cluster");
        assertTrue(errText.contains("3") && errText.contains("4"),
            "Must report 1-based line numbers for both errors");

        assertEquals(4, engine.getConfig(server).defaultMaxBots);
        assertEquals(0, engine.startDefaultTest(console), "Must block starting with broken config");
    }

    // Issue 5: Pending confirm state visibility, no silent plan replacement, and no dirty mark before chunk ticket
    @Test
    void issue5_pendingConfirmIsVisibleBlocksSecondStartAndPreTicketStopDoesNotDirtyWorld(@TempDir Path temp) throws Exception {
        FakeServerHarness server = new FakeServerHarness(temp);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        FakeServerHarness.FakeCaller console = server.consoleCaller();

        engine.setMode(console, "explore");
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 5, 3));
        assertEquals(0, server.ticketsRequestedTotal);
        engine.stopTest(console, "管理员手动停止");
        assertFalse(Files.exists(server.dirtyMarkerPath()),
            "Stopping before requesting any chunk ticket must not write dirty marker");

        Files.writeString(server.dirtyMarkerPath(), "lastRun=2026-12-24 16:00:00 mode=explore maxBots=10\n", StandardCharsets.UTF_8);
        assertEquals(1, engine.startCustomTest(console, 1, 1, 1, 5, 3));

        console.clearMessages();
        engine.printStatus(console);
        String statusText = console.allMessages();
        assertFalse(statusText.contains("待命 (未在压测)"), "Status must not say idle when confirmation is pending");
        assertTrue(statusText.contains("待确认启动"), "Status must clearly display pending confirmation details");

        console.clearMessages();
        int secondRc = engine.startCustomTest(console, 2, 1, 2, 5, 3);
        assertEquals(0, secondRc, "Second start while pending confirmation must be rejected, not overwrite first plan");
        assertEquals(1, engine.confirmContinue(console));
        server.advanceTick(engine, 5.0, 50.0);
        assertEquals(1, server.trackedBotCount(), "Confirm must launch the original 1-bot plan, not 2 bots");
        engine.stopTest(console, "管理员手动停止");
    }

    // Issue 6: First custom start omitting warmup must read updated warmup from single config snapshot without prior reload
    @Test
    void issue6_omittedWarmupUsesFreshSingleConfigSnapshotOnVeryFirstStart(@TempDir Path temp) throws Exception {
        FakeServerHarness server = new FakeServerHarness(temp);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        FakeServerHarness.FakeCaller console = server.consoleCaller();

        engine.reloadConfig(server);
        assertEquals(15, engine.getConfig(server).defaultWarmupSeconds);

        String updated = Files.readString(server.configPath(), StandardCharsets.UTF_8)
            .replace("default_warmup_seconds = 15", "default_warmup_seconds = 3");
        Files.writeString(server.configPath(), updated, StandardCharsets.UTF_8);

        engine.setMode(console, "cluster");
        FakeServerHarness.FakePlayer admin = server.addPlayer("AdminOp", true);
        engine.monitorCommand(server.playerCaller(admin), "on");
        assertEquals(1, engine.startCustomTestOmittedWarmup(console, 1, 1, 1, 5));

        String startBroadcast = String.join("\n", admin.systemMessages);
        assertTrue(startBroadcast.contains("预热 3s"),
            "First start after config edit must immediately use 3s warmup, got: " + startBroadcast);
        engine.stopTest(console, "管理员手动停止");
    }

    // Issue 7: 'no' and 'cancel' only act on confirmation states; truncated sample is not labeled '完成' or '流畅'
    @Test
    void issue7_noAndCancelRejectDuringActiveSamplingAndTruncatedStopHasAccurateLabels(@TempDir Path temp) throws Exception {
        FakeServerHarness server = new FakeServerHarness(temp);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        FakeServerHarness.FakeCaller console = server.consoleCaller();
        FakeServerHarness.FakePlayer admin = server.addPlayer("AdminOp", true);
        engine.monitorCommand(server.playerCaller(admin), "on");

        engine.setMode(console, "idle");
        assertEquals(1, engine.startCustomTest(console, 2, 1, 2, 10, 3));
        server.runTicks(engine, 90, 8.0, 20.0);
        assertEquals(StressBenchEngine.State.HOLD, engine.getState());

        assertEquals(0, engine.noCommand(console), "'no' must be rejected during active sampling");
        assertEquals(0, engine.cancelCommand(console), "'cancel' must be rejected during active sampling");
        assertEquals(StressBenchEngine.State.HOLD, engine.getState(), "Run must still be in HOLD");

        admin.systemMessages.clear();
        assertEquals(1, engine.stopTest(console, "manual"));
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());

        String stopBroadcast = String.join("\n", admin.systemMessages);
        assertFalse(stopBroadcast.contains("过载警告后管理员选择停止"),
            "Manual stop must never say overload warning stop");
        assertTrue(stopBroadcast.contains("采样未完成"),
            "Truncated sample must be explicitly labeled '采样未完成'");
        assertFalse(stopBroadcast.contains("流畅(最佳)"),
            "Truncated sample must not be labeled '流畅(最佳)'");
    }
}
