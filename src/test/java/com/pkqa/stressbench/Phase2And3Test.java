package com.pkqa.stressbench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive tests for StressBench 1.2.0 Phase 1 edge cases, Phase 2 UX/permissions/presets/status,
 * and Phase 3 diagnostics, standalone HTML reports, history/compare, security, and bilingual i18n.
 */
class Phase2And3Test {

    @Test
    void slotPrecheckPromotionRecheckAndExplicitOverlimitOptIn(@TempDir Path temp) throws Exception {
        FakeServerHarness server = new FakeServerHarness(temp);
        server.maxPlayers = 4;
        FakeServerHarness.FakePlayer real1 = server.addPlayer("PlayerA", false);
        assertNotNull(real1);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        FakeServerHarness.FakeCaller console = server.consoleCaller();
        engine.setMode(console, "cluster");

        // 1 real player online, maxPlayers=4 => 3 remaining slots. Plan 2->4 exceeds remaining slots!
        assertEquals(1, engine.startCustomTest(console, 2, 2, 4, 5, 3));
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());
        assertTrue(engine.hasPendingStart());
        String tok = engine.getPendingStartToken();
        assertEquals(0, server.trackedBotCount());
        assertEquals(0, server.ticketsRequestedTotal);

        // Generic confirm MUST NOT bypass EXCEED_SLOTS!
        assertEquals(0, engine.confirmCommand(console, tok, Set.of()));
        assertTrue(engine.hasPendingStart());

        // Explicit overlimit confirmation launches the plan
        assertEquals(1, engine.confirmCommand(console, tok, Set.of("overlimit")));
        assertEquals(StressBenchEngine.State.PREPARING, engine.getState());
        engine.stopTest(console, "stop");

        // Now test tier promotion re-check: start 2->3 (fits 3 remaining slots), then 1 more real player joins mid-run
        assertEquals(1, engine.startCustomTest(console, 2, 1, 3, 5, 3));
        assertEquals(StressBenchEngine.State.PREPARING, engine.getState());
        server.runTicks(engine, 70, 5.0, 20.0); // finishes prep + enters warmup/hold with 2 owned bots
        assertEquals(2, server.trackedBotCount());
        // Add a second real player -> now 2 real players + maxPlayers=4 => only 2 slots left (next tier 3 > 2!)
        server.addPlayer("PlayerB", false);
        server.runTicks(engine, 115, 5.0, 20.0); // finishes tier 1 hold, attempts promotion to 3 -> halted safely!
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());
        assertEquals(0, server.trackedBotCount());
        assertTrue(String.join("\n", server.logs).contains("名额保护"));
    }

    @Test
    void multiAdminConfirmIsolationStaleTokenAndConfigChangeInvalidation(@TempDir Path temp) throws Exception {
        FakeServerHarness server = new FakeServerHarness(temp);
        Files.writeString(server.dirtyMarkerPath(), "lastRun=2026-12-24 16:00:00 mode=explore maxBots=5\n", StandardCharsets.UTF_8);
        FakeServerHarness.FakePlayer alice = server.addPlayer("AdminAlice", true);
        FakeServerHarness.FakePlayer bob = server.addPlayer("AdminBob", true);
        FakeServerHarness.FakeCaller aliceCaller = server.playerCaller(alice);
        FakeServerHarness.FakeCaller bobCaller = server.playerCaller(bob);

        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        engine.setMode(aliceCaller, "explore");

        // Alice starts dirty explore -> pending plan #p1
        assertEquals(1, engine.startCustomTest(aliceCaller, 2, 1, 2, 5, 3));
        String tok1 = engine.getPendingStartToken();
        assertNotNull(tok1);

        // Bob tries bare confirm -> MUST be rejected!
        assertEquals(0, engine.confirmContinue(bobCaller));
        assertTrue(engine.hasPendingStart());

        // Stale token rejected
        assertEquals(0, engine.confirmCommand(aliceCaller, "p999", Set.of()));
        assertTrue(engine.hasPendingStart());

        // Editing stressbench.toml while awaiting confirmation invalidates pending plan!
        Files.writeString(server.configPath(), "default_warmup_seconds = 9\n", StandardCharsets.UTF_8);
        assertEquals(0, engine.confirmCommand(aliceCaller, tok1, Set.of()));
        assertFalse(engine.hasPendingStart());
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());
    }

    @Test
    void configStrictValidationChecksBooleansDuplicatesAndLegacyCompatibility(@TempDir Path temp) throws Exception {
        // Invalid boolean, duplicate key, and start > max conflict
        String broken = """
            [default_ladder]
            default_start_bots = 20
            default_max_bots = 10
            default_max_bots = 15
            [overload_policy]
            custom_pause_on_overload = maybe
            """;
        var res = StressBenchConfig.parseAndValidate(broken);
        assertFalse(res.isValid());
        String joined = res.issues().stream().map(i -> i.format(StressBenchI18n.Lang.ZH_CN)).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(joined.contains("重复"));
        assertTrue(joined.contains("非法布尔值"));
        assertTrue(joined.contains("起始假人数"));

        // Legacy 1.1.1 config missing 1.2.0 [general] keys loads cleanly with defaults
        Path legacyFile = temp.resolve("legacy.toml");
        Files.writeString(legacyFile, """
            [default_ladder]
            default_start_bots = 4
            default_step_bots = 4
            default_max_bots = 12
            default_mode = "mixed"
            [placement]
            preload_concurrency = 2
            """, StandardCharsets.UTF_8);
        var legacyRes = StressBenchConfig.loadOrCreateValidated(legacyFile);
        assertTrue(legacyRes.isValid());
        assertEquals("zh_cn", legacyRes.config().language);
        assertFalse(legacyRes.config().allowExceedMaxPlayers);
        assertEquals("", legacyRes.config().modpackId);
    }

    @Test
    void permissionIsolationMenuPresetsPreviewAndAntiBypass(@TempDir Path temp) throws Exception {
        FakeServerHarness server = new FakeServerHarness(temp);
        server.maxPlayers = 200;
        Files.writeString(server.dirtyMarkerPath(), "lastRun=2026-12-24 16:00:00 mode=explore maxBots=10\n", StandardCharsets.UTF_8);

        FakeServerHarness.FakePlayer op = server.addPlayer("OwnerOp", true);
        FakeServerHarness.FakePlayer normalPlayer = server.addPlayer("NormalPlayer", false);
        FakeServerHarness.FakeCaller opCaller = server.playerCaller(op);
        FakeServerHarness.FakeCaller normalCaller = server.playerCaller(normalPlayer);

        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);

        // Non-OP rejected at execution time
        assertEquals(0, engine.showMenu(normalCaller));
        assertEquals(0, engine.startPreset(normalCaller, StressBenchEngine.Preset.QUICK, null));

        // Preview is strictly read-only and shows all required fields
        opCaller.clearMessages();
        assertEquals(1, engine.previewPreset(opCaller, StressBenchEngine.Preset.QUICK));
        String previewOut = opCaller.allMessages();
        assertTrue(previewOut.contains("2 → 4 → 6") && previewOut.contains("预计基础时长")
            && previewOut.contains("服务器名额") && previewOut.contains("地图风险")
            && previewOut.contains("存档影响") && previewOut.contains("过载策略"));
        assertEquals(0, server.ticketsRequestedTotal);
        assertFalse(engine.hasPendingStart());

        // Heavy preset on dirty world: BOTH heavy and dirty risks present; plain confirm MUST NOT bypass heavy!
        engine.setMode(opCaller, "explore");
        assertEquals(1, engine.startPreset(opCaller, StressBenchEngine.Preset.HEAVY, "heavy-check"));
        assertTrue(engine.hasPendingStart());
        String heavyTok = engine.getPendingStartToken();
        assertEquals(0, engine.confirmCommand(opCaller, heavyTok, Set.of()), "Plain dirty confirm must not bypass heavy preset");
        assertTrue(engine.hasPendingStart());
        assertEquals(1, engine.cancelCommand(opCaller, heavyTok));

        // Start idle test as OP -> verify NormalPlayer gets ZERO action bars, ZERO buttons, ZERO report paths!
        normalPlayer.systemMessages.clear();
        normalPlayer.actionBars.clear();
        engine.setMode(opCaller, "idle");
        assertEquals(1, engine.startCustomTest(opCaller, 2, 1, 2, 5, 3));
        server.runTicks(engine, 200, 5.0, 20.0);
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());

        assertTrue(normalPlayer.actionBars.isEmpty(), "Ordinary player must never receive action bar spam");
        String normalChat = String.join("\n", normalPlayer.systemMessages);
        assertFalse(normalChat.contains("reports/"), "Ordinary player must never receive report paths");
        assertFalse(normalChat.contains("/stresstest"), "Ordinary player must never receive admin commands");
        assertFalse(op.actionBars.isEmpty(), "Initiator OP must receive action bar updates");

        // De-opping OP revokes execution permission immediately
        op.admin = false;
        assertEquals(0, engine.startCustomTest(opCaller, 2, 1, 2, 5, 3));
    }

    @Test
    void liveTickTrackerMeasuresTrue5SecondWindowUnderLowTps() {
        LiveTickTracker tracker = new LiveTickTracker();
        long t = 1_000_000_000L;
        // 5 seconds at 20 TPS (50ms intervals, 10ms tick work)
        for (int i = 0; i < 100; i++) {
            t += 50_000_000L;
            tracker.record(t, 10.0);
        }
        var snap20 = tracker.snapshot(t, 20.0f);
        assertEquals(20.0, snap20.tps(), 0.2);
        assertEquals(10.0, snap20.avgMspt(), 0.1);
        assertEquals(5.0, snap20.windowSeconds(), 0.1);

        // Now drop to 5 TPS (200ms intervals, 40ms tick work) for 5.2 seconds (26 ticks)
        for (int i = 0; i < 26; i++) {
            t += 200_000_000L;
            tracker.record(t, 40.0);
        }
        var snap5 = tracker.snapshot(t, 5.0f);
        assertEquals(5.0, snap5.tps(), 0.25, "True 5s window must report 5 TPS, not inflated ~8.5 TPS from 100-tick buffer");
        assertEquals(40.0, snap5.avgMspt(), 0.1, "MSPT avg must reflect only the last 5 seconds");
    }

    @Test
    void hundredBotClusterSpikeRegressionFlagsSpikeShortTestAndUnverified(@TempDir Path temp) throws Exception {
        // Exact metrics from docs/examples/stress_report_20261224_160811_345.md Tier 5 (100 bots):
        // 8.1s, 1 round, 161 ticks, avg TPS 20.00, min 5s TPS 15.20, P95 26.94ms, P99 31.36ms, Max 1229.91ms, >50ms 0.62%
        double[] samples = new double[161];
        for (int i = 0; i < 152; i++) samples[i] = 15.56;
        for (int i = 152; i < 159; i++) samples[i] = 26.94;
        samples[159] = 31.36;
        samples[160] = 1229.91;
        Trial tr = new Trial(1, true, 100, 0, 0, Double.NaN, -1, -1, -1, 0,
            new double[] { 25.86, 36.74 }, new AlertMonitor.Counts(-1, -1, -1), -1);
        TierMetrics tier100 = new TierMetrics(
            new StressBenchConfig(), 5, 100, 100, 0, "cluster",
            8.1, 161, 20.00, 15.20, samples, tr,
            1586, 1586, 0, 0, 376, 80, 160, 1,
            1237, 1591, 4096, 1, 11, 3.1, 5.0, 15.9, 21.5
        );

        TierMetrics.ReportPaths out = TierMetrics.writeReports(
            temp, new StressBenchConfig(), true, List.of(tier100),
            "聚集驻留 (cluster)", 20, 20, 200, 8, 4, 4, 4, "已完成全部设定档位", "聚集驻留测试"
        );
        String md = Files.readString(out.mdPath, StandardCharsets.UTF_8);
        String html = Files.readString(out.htmlPath, StandardCharsets.UTF_8);

        assertEquals(100, out.verdict.optimalBots);
        assertEquals(0, out.verdict.verifiedOptimalBots, "Single short spiky round must NOT count as repeat-verified");
        assertTrue(out.verdict.hasSpikeRiskInOptimal);
        assertTrue(md.contains("流畅(有尖峰风险)"), "Summary must flag spike risk alongside optimal grade");
        assertTrue(md.contains("1229.91"), "Homepage summary must surface 1229.91ms max tick");
        assertTrue(md.contains("15.20"), "Homepage summary must surface 15.20 min 5s TPS");
        assertTrue(md.contains("短测") && md.contains("重复不足"), "Summary must flag short test & insufficient repeats");
        assertTrue(md.contains("已重复验证") && md.contains("尚未完成重复验证"), "Must separate qualified vs repeat-verified");
        assertTrue(html.contains("1229.91") && html.contains("<svg"), "HTML report must include SVG charts and spike value");
        assertFalse(html.contains("http://") || html.contains("https://"), "Offline HTML must have zero external URLs");
    }

    @Test
    void htmlReportEscapesDynamicXssAndHandlesEmptyTruncatedData(@TempDir Path temp) throws Exception {
        StressBenchConfig cfg = new StressBenchConfig();
        cfg.modpackId = "<img src=x onerror=alert(1)>";
        TierMetrics.RunMetadata meta = new TierMetrics.RunMetadata(
            "Test <script>alert('xss')</script> & \"quote\"",
            "1.2.0", "1.21.1", "NeoForge", "21.1.268", "0.2.1",
            cfg.modpackId, 66, "idle", "分散驻留 (idle)", false, true, "custom",
            4, 4, 8, 30, 10, 6, 4, 20.0, 20.0, 20.0, 20, false,
            "MANUAL_STOP", "PREPARING", "Stopped <by> admin", "STEADY_IDLE", "稳态", StressBenchI18n.Lang.ZH_CN
        );
        var out = TierMetrics.writeReports(temp, cfg, meta, List.of(),
            List.of(new PlacementQueue.Stats(4, 2, 1.50, 8.20, false)));
        String html = Files.readString(out.htmlPath, StandardCharsets.UTF_8);
        assertFalse(html.contains("<script>alert("), "XSS script tag must be escaped");
        assertFalse(html.contains("<img src=x"), "XSS img tag must be escaped");
        assertTrue(html.contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;"));
        assertTrue(html.contains("尚未进入正式采样"));
        assertTrue(Files.exists(out.metaPath));
    }

    @Test
    void compareRealLegacyModpackReportsSkipsInterrupted40BotTierAndWarnsSingleRound() {
        Path examplesDir = Path.of("docs", "examples");
        assertTrue(Files.isDirectory(examplesDir), "docs/examples must exist in project root");

        ReportHistory.RunRecord runA = ReportHistory.loadRun(examplesDir, "20261224_161227_012");
        ReportHistory.RunRecord runB = ReportHistory.loadRun(examplesDir, "20261224_161516_430");
        assertNotNull(runA, "Must load legacy 1.1.1 report 20261224_161227_012");
        assertNotNull(runB, "Must load legacy 1.1.1 report 20261224_161516_430");
        assertEquals("idle", runA.scenario());
        assertEquals("idle", runB.scenario());
        assertNull(runA.preloadConcurrency(), "Legacy report does not record preload_concurrency -> must be unknown/null");
        assertNull(runA.stressBenchVersion(), "Legacy report does not record version -> must be unknown/null");

        ReportHistory.ComparisonResult cmp = ReportHistory.compare(runA, runB, StressBenchI18n.Lang.ZH_CN);
        assertTrue(cmp.scenarioComparable());
        assertEquals(1, cmp.matchedTiers().size(), "Only the complete 20-bot tier may be compared numerically");
        var d20 = cmp.matchedTiers().getFirst();
        assertEquals(20, d20.targetBots());
        assertEquals(18.93, d20.baseTps(), 0.01);
        assertEquals(16.82, d20.targetTps(), 0.01);

        String skippedText = String.join("\n", cmp.skippedTierNotes());
        assertTrue(skippedText.contains("40") && skippedText.contains("不补零") && skippedText.contains("中断"),
            "40-bot interrupted preparation tier must be noted without zero-filling: " + skippedText);

        String caveatsText = String.join("\n", cmp.qualityCaveats());
        assertTrue(caveatsText.contains("不能证明") && caveatsText.contains("单轮"),
            "Must warn that two single-round results cannot prove which concurrency is better: " + caveatsText);
        assertTrue(String.join("\n", cmp.unknownFields()).contains("未知"));
    }

    @Test
    void pathTraversalIsBlockedInReportHistoryAndCompare(@TempDir Path temp) throws Exception {
        assertNull(ReportHistory.sanitizeRunId("../server.properties"));
        assertNull(ReportHistory.sanitizeRunId("..\\..\\eula.txt"));
        assertNull(ReportHistory.sanitizeRunId("/etc/passwd"));
        assertNull(ReportHistory.sanitizeRunId("C:\\Windows\\win.ini"));
        assertNull(ReportHistory.sanitizeRunId("20261224_161227_012/../foo"));
        assertEquals("20261224_161227_012", ReportHistory.sanitizeRunId("stress_report_20261224_161227_012.md"));

        FakeServerHarness server = new FakeServerHarness(temp);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        FakeServerHarness.FakeCaller console = server.consoleCaller();
        assertEquals(0, engine.compareCommand(console, "../server.properties", "20261224_161227_012"));
    }

    @Test
    void bilingualKeysHaveParityFallbackAndEnglishReportKeepsStableCsvHeaders(@TempDir Path temp) throws Exception {
        Set<String> zhKeys = StressBenchI18n.keys(StressBenchI18n.Lang.ZH_CN);
        Set<String> enKeys = StressBenchI18n.keys(StressBenchI18n.Lang.EN_US);
        assertFalse(zhKeys.isEmpty());
        assertEquals(zhKeys, enKeys, "zh_cn and en_us language tables must have identical key sets");
        assertEquals("nonexistent.sample.key", StressBenchI18n.raw(StressBenchI18n.Lang.EN_US, "nonexistent.sample.key"));

        FakeServerHarness server = new FakeServerHarness(temp);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        FakeServerHarness.FakeCaller console = server.consoleCaller();

        assertEquals(1, engine.setLanguageCommand(console, "en_us"));
        assertEquals(1, engine.setNameCommand(console, "english-baseline"));
        assertEquals(1, engine.setMode(console, "cluster"));
        assertEquals(1, engine.startCustomTest(console, 2, 1, 2, 5, 3));
        server.runTicks(engine, 200, 5.0, 20.0);
        assertEquals(StressBenchEngine.State.IDLE, engine.getState());

        Path reportsDir = server.serverDirectory().resolve("reports");
        List<String> ids = ReportHistory.listRunIds(reportsDir);
        assertEquals(1, ids.size());
        String id = ids.getFirst();
        String md = Files.readString(reportsDir.resolve("stress_report_" + id + ".md"), StandardCharsets.UTF_8);
        String html = Files.readString(reportsDir.resolve("stress_report_" + id + ".html"), StandardCharsets.UTF_8);
        List<String> csv = Files.readAllLines(reportsDir.resolve("stress_results_" + id + ".csv"), StandardCharsets.UTF_8);

        assertTrue(md.contains("Server Stress Report") && md.contains("english-baseline"));
        assertTrue(html.contains("<html lang=\"en\">") && html.contains("english-baseline"));
        // CSV headers MUST stay stable (55 original Chinese headers) even in English mode!
        assertEquals(55, csv.getFirst().split(",", -1).length);
        assertTrue(csv.getFirst().contains("档位序号") && csv.getFirst().contains("累计进入过AFK人数"));
    }
}
