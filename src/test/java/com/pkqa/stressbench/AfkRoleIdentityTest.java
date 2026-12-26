package com.pkqa.stressbench;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Bilingual automated tests for role-authenticated AFK tracking across AlertMonitor,
 * StressBenchEngine, Trial, TierMetrics, HtmlReportRenderer, and 55-column CSV output.
 */
class AfkRoleIdentityTest {
    private static final String AFK_LOGGER = "com.zerog.neoessentials.chat.AfkManager";
    private static Level savedRootLevel;

    @BeforeAll
    static void enableInfoOnRootLoggerForTest() {
        // JUnit runs Log4j2 DefaultConfiguration (ERROR root level), whereas Minecraft/NeoForge log4j2.xml enables INFO.
        // AlertMonitor intentionally never alters runtime log levels, so we enable INFO on the test root logger here.
        savedRootLevel = LogManager.getRootLogger().getLevel();
        Configurator.setRootLevel(Level.INFO);
    }

    @AfterAll
    static void restoreRootLoggerLevel() {
        if (savedRootLevel != null) {
            Configurator.setRootLevel(savedRootLevel);
        }
    }

    @Test
    void mixedModeLiveEngineClassifiesWalkerVsStationaryAfkByRegisteredRoleAcrossAllSurfaces(@TempDir Path temp) throws Exception {
        for (StressBenchI18n.Lang lang : List.of(StressBenchI18n.Lang.ZH_CN, StressBenchI18n.Lang.EN_US)) {
            boolean en = lang.isEnglish();
            for (int afkBotId : new int[]{1, 2}) {
                Path runDir = temp.resolve(lang.code + "_bot_" + afkBotId);
                FakeServerHarness server = new FakeServerHarness(runDir);
                server.neoEssentialsLoaded = true;
                server.scenarioAwareMotion = true;
                Files.writeString(server.configPath(),
                    "samples_per_tier = 3\nlanguage = \"" + lang.code + "\"\n", StandardCharsets.UTF_8);

                StressBenchEngine engine = new StressBenchEngine();
                engine.setSyncIoForTesting(true);
                var console = server.consoleCaller();
                engine.setMode(console, "mixed");
                assertEquals(1, engine.startCustomTest(console, 4, 4, 4, 30, 3));

                while (engine.getState() != StressBenchEngine.State.HOLD) {
                    server.advanceTick(engine, 10.0, 50.0);
                }
                // Emit real Log4j event on NeoEssentials logger while 2/2 walkers move 120 blocks
                server.botDisplacementOverrides.put("sb_bot_1", 120.0);
                server.botDisplacementOverrides.put("sb_bot_3", 120.0);
                LogManager.getLogger(AFK_LOGGER).log(Level.INFO, "Player sb_bot_" + afkBotId + " went AFK");

                // Finish round 1 HOLD, plus rounds 2 and 3 (testing prior-AFK propagation across rounds too!)
                while (engine.getState() != StressBenchEngine.State.IDLE) {
                    server.advanceTick(engine, 10.0, 50.0);
                }

                Path reportsDir = runDir.resolve("reports");
                String runId = ReportHistory.listRunIds(reportsDir).getFirst();
                String md = Files.readString(reportsDir.resolve("stress_report_" + runId + ".md"), StandardCharsets.UTF_8);
                String html = Files.readString(reportsDir.resolve("stress_report_" + runId + ".html"), StandardCharsets.UTF_8);
                List<String> csvLines = Files.readAllLines(reportsDir.resolve("stress_results_" + runId + ".csv"), StandardCharsets.UTF_8);
                String logs = String.join("\n", server.logs);

                List<String> headers = List.of(csvLines.getFirst().replace("\uFEFF", "").split(",", -1));
                assertEquals(55, headers.size());
                int issueCol = headers.indexOf("异常");
                String r1CsvIssue = csvLines.get(1).split(",", -1)[issueCol];
                String r2CsvIssue = csvLines.get(2).split(",", -1)[issueCol];

                boolean isWalker = Scenario.MIXED.route(afkBotId, 0, 0).walking();
                String expectedHold = isWalker
                    ? (en ? "Walking bot AFK" : "步行假人挂机(AFK)")
                    : (en ? "Stationary bot AFK" : "驻留假人挂机(AFK)");
                String expectedPrior = isWalker
                    ? (en ? "Prior walking bot AFK" : "此前步行假人挂机(AFK)")
                    : (en ? "Prior stationary bot AFK" : "此前驻留假人挂机(AFK)");
                String forbiddenHold = isWalker
                    ? (en ? "Stationary bot AFK" : "驻留假人挂机(AFK)")
                    : (en ? "Walking bot AFK" : "步行假人挂机(AFK)");

                for (String surface : List.of(logs, md, html)) {
                    assertTrue(surface.contains(expectedHold),
                        "Missing '" + expectedHold + "' for sb_bot_" + afkBotId + " (" + lang + "):\n" + surface);
                    assertTrue(surface.contains(expectedPrior),
                        "Missing '" + expectedPrior + "' in subsequent rounds for sb_bot_" + afkBotId + " (" + lang + "):\n" + surface);
                    assertFalse(surface.contains(forbiddenHold),
                        "Forbidden misattribution '" + forbiddenHold + "' for sb_bot_" + afkBotId + " (" + lang + "):\n" + surface);
                    // Individual bot names must never be leaked into generated report files
                    if (surface != logs) {
                        assertFalse(surface.contains("sb_bot_"),
                            "Report must not leak individual bot/player names:\n" + surface);
                    }
                }
                // CSV always preserves stable Chinese issue values without commas
                assertEquals(isWalker ? "步行假人挂机(AFK)" : "驻留假人挂机(AFK)", r1CsvIssue);
                assertEquals(isWalker ? "此前步行假人挂机(AFK)" : "此前驻留假人挂机(AFK)", r2CsvIssue);

                ReportHistory.RunRecord rec = ReportHistory.loadRun(reportsDir, runId);
                assertNotNull(rec);
                assertEquals(0, rec.verifiedOptimalBots(), "Strict AFK contamination rule must never be relaxed");
                assertEquals(0, rec.verifiedAcceptableBots());
            }
        }
    }

    @Test
    void roleAttributionDoesNotInferFromOddEvenBotNameOrBotCounts() {
        // Deliberately register odd-named sb_bot_1 as STATIONARY and even-named sb_bot_2 as WALKER
        Map<String, AlertMonitor.BotRole> invertedParityRoles = Map.of(
            "sb_bot_1", AlertMonitor.BotRole.STATIONARY,
            "sb_bot_2", AlertMonitor.BotRole.WALKER
        );
        try (var monitor = new AlertMonitor(false, true)) {
            monitor.attach();
            monitor.begin(invertedParityRoles);
            var warmup = monitor.startHold();
            monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_2 went AFK");
            var hold = monitor.end();
            Trial t = new Trial(1, true, 2, 1, 1, 80.0, 0, 0, hold.afkBots(), 0,
                new double[]{40.0}, warmup, monitor.afkSeen(), hold.afkKind(), monitor.everAfkKind());
            assertEquals("Walking bot AFK", t.issues(2, 0, StressBenchI18n.Lang.EN_US));
            assertEquals("步行假人挂机(AFK)", t.issues(2, 0, StressBenchI18n.Lang.ZH_CN));

            monitor.resetRun();
            monitor.begin(invertedParityRoles);
            var w2 = monitor.startHold();
            monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_1 went AFK");
            var h2 = monitor.end();
            Trial t2 = new Trial(1, true, 2, 1, 1, 80.0, 0, 0, h2.afkBots(), 0,
                new double[]{40.0}, w2, monitor.afkSeen(), h2.afkKind(), monitor.everAfkKind());
            assertEquals("Stationary bot AFK", t2.issues(2, 0, StressBenchI18n.Lang.EN_US));
            assertEquals("驻留假人挂机(AFK)", t2.issues(2, 0, StressBenchI18n.Lang.ZH_CN));
        }
    }

    @Test
    void rolelessMonitorAndLegacyTrialDegradeToNeutralTextWithoutGuessingRole(@TempDir Path temp) throws Exception {
        // Exact AfkIdentityProbe scenario when no role information was supplied
        for (int id : new int[]{1, 2}) {
            try (var monitor = new AlertMonitor(false, true)) {
                monitor.attach();
                monitor.begin(Set.of("sb_bot_1", "sb_bot_2", "sb_bot_3", "sb_bot_4"));
                var warmup = monitor.startHold();
                monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_" + id + " went AFK");
                var alerts = monitor.end();
                Trial trial = new Trial(1, true, 4, 2, 2, 120.0, alerts.flyEvents(), alerts.flyBots(),
                    alerts.afkBots(), 0, new double[]{40.0}, warmup, monitor.afkSeen(),
                    alerts.afkKind(), monitor.everAfkKind());
                assertTrue(trial.contaminated());
                assertEquals("AFK", trial.issues(4, 0, StressBenchI18n.Lang.EN_US));
                assertEquals("挂机(AFK)", trial.issues(4, 0, StressBenchI18n.Lang.ZH_CN));
            }
        }

        // Legacy 13-arg Trial constructor with warmup, hold, and prior AFK counts only -> neutral text in reports
        StressBenchConfig cfg = new StressBenchConfig();
        cfg.samplesPerTier = 2;
        Trial r1 = new Trial(1, true, 4, 2, 2, 90.0, 0, 0, 0, 0,
            new double[]{40.0}, new AlertMonitor.Counts(0, 0, 1), 1);
        Trial r2 = new Trial(2, true, 4, 2, 2, 95.0, 0, 0, 0, 0,
            new double[]{40.0}, new AlertMonitor.Counts(0, 0, 0), 1);
        assertEquals("Warmup AFK", r1.issues(4, 0, StressBenchI18n.Lang.EN_US));
        assertEquals("预热挂机(AFK)", r1.issues(4, 0, StressBenchI18n.Lang.ZH_CN));
        assertEquals("Previously AFK", r2.issues(4, 0, StressBenchI18n.Lang.EN_US));
        assertEquals("此前出现过挂机(AFK)", r2.issues(4, 0, StressBenchI18n.Lang.ZH_CN));

        for (StressBenchI18n.Lang lang : List.of(StressBenchI18n.Lang.ZH_CN, StressBenchI18n.Lang.EN_US)) {
            cfg.language = lang.code;
            List<TierMetrics> tiers = List.of(
                new TierMetrics(cfg, 1, 4, 4, 0, "mixed", 30.0, 600, 20.0, 19.8,
                    new double[]{12.0, 14.0, 16.0}, r1,
                    800, 800, 0, 0, 300, 100, 200, 10, 1200, 1800, 4096, 2, 20, 5.0, 9.0, 18.0, 30.0),
                new TierMetrics(cfg, 1, 4, 4, 0, "mixed", 30.0, 600, 20.0, 19.8,
                    new double[]{12.0, 14.0, 16.0}, r2,
                    800, 800, 0, 0, 300, 100, 200, 10, 1200, 1800, 4096, 2, 20, 5.0, 9.0, 18.0, 30.0)
            );
            var out = TierMetrics.writeReports(temp.resolve("neutral_" + lang.code), cfg, true, tiers,
                "mixed", 4, 4, 4, 30, 5, 6, 4, "done", "fresh");
            String md = Files.readString(out.mdPath, StandardCharsets.UTF_8);
            assertFalse(md.contains("驻留假人挂机") || md.contains("Stationary bot AFK")
                    || md.contains("步行假人挂机") || md.contains("Walking bot AFK"),
                "Roleless report must use neutral AFK text (" + lang + "):\n" + md);
        }
    }

    @Test
    void warmupHoldBoundaryDeduplicationMixedRolesAndCrossRunReset(@TempDir Path temp) throws Exception {
        Map<String, AlertMonitor.BotRole> roles = Map.of(
            "sb_bot_1", AlertMonitor.BotRole.WALKER,
            "sb_bot_2", AlertMonitor.BotRole.STATIONARY,
            "sb_bot_3", AlertMonitor.BotRole.WALKER,
            "sb_bot_4", AlertMonitor.BotRole.STATIONARY
        );
        try (var monitor = new AlertMonitor(false, true)) {
            monitor.attach();

            // Round 1: duplicate warmup AFK for sb_bot_1 (3x), then duplicate hold AFK for sb_bot_1 (2x) + sb_bot_2 (2x)
            monitor.begin(roles);
            monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_1 went AFK");
            monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_1 went AFK");
            monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_1 went AFK");
            var w1 = monitor.startHold();
            assertEquals(1, w1.afkBots());
            assertEquals(AlertMonitor.AfkKind.WALKING_ONLY, w1.afkKind());

            monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_1 went AFK");
            monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_1 went AFK");
            monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_2 went AFK");
            monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_2 went AFK");
            var h1 = monitor.end();
            assertEquals(2, h1.afkBots());
            assertEquals(AlertMonitor.AfkKind.BOTH, h1.afkKind());
            assertEquals(2, monitor.afkSeen(), "Same bot triggering in warmup and hold must count once in cumulative afkSeen");
            assertEquals(AlertMonitor.AfkKind.BOTH, monitor.everAfkKind());

            Trial t1 = new Trial(1, true, 4, 2, 2, 100.0, 0, 0, h1.afkBots(), 0,
                new double[]{40.0}, w1, monitor.afkSeen(), h1.afkKind(), monitor.everAfkKind());
            assertEquals("Walking bot warmup AFK, Walking & stationary bot AFK", t1.issues(4, 0, StressBenchI18n.Lang.EN_US));
            assertEquals("步行假人预热挂机(AFK)、步行与驻留假人挂机(AFK)", t1.issues(4, 0, StressBenchI18n.Lang.ZH_CN));

            // Round 2 (same run, no new AFK events): remembers BOTH prior roles
            monitor.begin(roles);
            var w2 = monitor.startHold();
            var h2 = monitor.end();
            Trial t2 = new Trial(2, true, 4, 2, 2, 100.0, 0, 0, h2.afkBots(), 0,
                new double[]{40.0}, w2, monitor.afkSeen(), h2.afkKind(), monitor.everAfkKind());
            assertEquals("Prior walking & stationary bot AFK", t2.issues(4, 0, StressBenchI18n.Lang.EN_US));
            assertEquals("此前步行与驻留假人挂机(AFK)", t2.issues(4, 0, StressBenchI18n.Lang.ZH_CN));

            // New run reset clears cumulative everAfk completely
            monitor.resetRun();
            monitor.begin(roles);
            var wNew = monitor.startHold();
            var hNew = monitor.end();
            assertEquals(0, wNew.afkBots());
            assertEquals(0, hNew.afkBots());
            assertEquals(0, monitor.afkSeen());
            assertEquals(AlertMonitor.AfkKind.NONE, monitor.everAfkKind());
        }

        // Also verify full cross-run reset on a single StressBenchEngine instance
        FakeServerHarness server = new FakeServerHarness(temp.resolve("cross_run_engine"));
        server.neoEssentialsLoaded = true;
        server.scenarioAwareMotion = true;
        Files.writeString(server.configPath(), "samples_per_tier = 1\n", StandardCharsets.UTF_8);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        var console = server.consoleCaller();
        engine.setMode(console, "mixed");

        assertEquals(1, engine.startCustomTest(console, 4, 4, 4, 10, 3));
        while (engine.getState() != StressBenchEngine.State.HOLD) server.advanceTick(engine, 10.0, 50.0);
        LogManager.getLogger(AFK_LOGGER).log(Level.INFO, "Player sb_bot_1 went AFK");
        while (engine.getState() != StressBenchEngine.State.IDLE) server.advanceTick(engine, 10.0, 50.0);

        String firstRunId = ReportHistory.listRunIds(temp.resolve("cross_run_engine/reports")).getFirst();
        ReportHistory.RunRecord firstRec = ReportHistory.loadRun(temp.resolve("cross_run_engine/reports"), firstRunId);
        assertNotNull(firstRec);
        assertEquals("步行假人挂机(AFK)", firstRec.rounds().getFirst().issues(),
            "First run must record walking bot AFK for sb_bot_1");

        // Second run on the same world (confirm dirty world) without any AFK events
        assertEquals(1, engine.startCustomTest(console, 4, 4, 4, 10, 3));
        if (engine.hasPendingStart()) {
            assertEquals(1, engine.confirmCommand(console, engine.getPendingStartToken(), Set.of()));
        }
        while (engine.getState() != StressBenchEngine.State.IDLE) server.advanceTick(engine, 10.0, 50.0);

        String secondRunId = ReportHistory.listRunIds(temp.resolve("cross_run_engine/reports")).getFirst();
        assertNotEquals(firstRunId, secondRunId);
        ReportHistory.RunRecord secondRec = ReportHistory.loadRun(temp.resolve("cross_run_engine/reports"), secondRunId);
        assertNotNull(secondRec);
        assertEquals("未观察到异常", secondRec.rounds().getFirst().issues(),
            "Second run must not inherit AFK state from first run");
    }

    @Test
    void externalBotsUntrackedNamesAndUnavailableSourcesHandledCleanly() {
        Map<String, AlertMonitor.BotRole> roles = Map.of(
            "sb_bot_1", AlertMonitor.BotRole.WALKER,
            "sb_bot_2", AlertMonitor.BotRole.STATIONARY
        );
        try (var monitor = new AlertMonitor(true, true)) {
            monitor.attach();
            monitor.begin(roles);
            var w = monitor.startHold();
            // Untracked bot index, external helper bot, real player, wrong level, wrong logger must all be ignored
            monitor.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_99 went AFK");
            monitor.observe(AFK_LOGGER, Level.INFO, "Player ExternalFake went AFK");
            monitor.observe(AFK_LOGGER, Level.INFO, "Player RealAdmin went AFK");
            monitor.observe(AFK_LOGGER, Level.WARN, "Player sb_bot_1 went AFK");
            monitor.observe("other.Logger", Level.INFO, "Player sb_bot_1 went AFK");
            var h = monitor.end();
            assertEquals(0, w.afkBots());
            assertEquals(0, h.afkBots());
            assertEquals(0, monitor.afkSeen());
            assertEquals(AlertMonitor.AfkKind.NONE, h.afkKind());

            Trial extTrial = new Trial(1, true, 2, 1, 1, 50.0, 0, 0, h.afkBots(), 1,
                new double[]{40.0}, w, monitor.afkSeen(), h.afkKind(), monitor.everAfkKind());
            assertEquals("Other fake bots online", extTrial.issues(2, 0, StressBenchI18n.Lang.EN_US));
            assertEquals("其他假人在线", extTrial.issues(2, 0, StressBenchI18n.Lang.ZH_CN));
        }

        // Unavailable NeoEssentials source
        try (var unavail = new AlertMonitor(false, false)) {
            unavail.attach();
            unavail.begin(roles);
            unavail.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_1 went AFK");
            var w = unavail.startHold();
            unavail.observe(AFK_LOGGER, Level.INFO, "Player sb_bot_2 went AFK");
            var h = unavail.end();
            assertEquals(-1, w.afkBots());
            assertEquals(-1, h.afkBots());
            assertEquals(-1, unavail.afkSeen());
            assertEquals(AlertMonitor.AfkKind.UNAVAILABLE, w.afkKind());
            assertEquals(AlertMonitor.AfkKind.UNAVAILABLE, h.afkKind());
            assertEquals(AlertMonitor.AfkKind.UNAVAILABLE, unavail.everAfkKind());
        }
    }

    @Test
    void afkAndLowWalkerDisplacementCoexistWithoutClaimingProvenBlockage(@TempDir Path temp) throws Exception {
        StressBenchConfig cfg = new StressBenchConfig();
        cfg.samplesPerTier = 1;

        for (StressBenchI18n.Lang lang : List.of(StressBenchI18n.Lang.ZH_CN, StressBenchI18n.Lang.EN_US)) {
            boolean en = lang.isEnglish();
            cfg.language = lang.code;

            // Stationary bot AFK + 1/2 low walker displacement simultaneously
            Trial coTrial = new Trial(
                1, true, 4, 2, 1, 0.35, 0, 0, 1, 0,
                new double[]{40.0}, new AlertMonitor.Counts(0, 0, 0, AlertMonitor.AfkKind.NONE),
                1, AlertMonitor.AfkKind.STATIONARY_ONLY, AlertMonitor.AfkKind.STATIONARY_ONLY
            );
            String issue = coTrial.issues(4, 0, lang);
            if (en) {
                assertEquals("Low walker displacement (1/2 moved), Stationary bot AFK", issue);
            } else {
                assertEquals("步行位移不足(1/2 达标)、驻留假人挂机(AFK)", issue);
            }

            TierMetrics m = new TierMetrics(cfg, 1, 4, 4, 0, "mixed", 30.0, 600, 20.0, 19.8,
                new double[]{12.0, 14.0, 16.0}, coTrial,
                800, 800, 0, 0, 300, 100, 200, 10, 1200, 1800, 4096, 2, 20, 5.0, 9.0, 18.0, 30.0);
            var out = TierMetrics.writeReports(temp.resolve("coexist_" + lang.code), cfg, true, List.of(m),
                "mixed", 4, 4, 4, 30, 5, 6, 4, "done", "fresh");
            String md = Files.readString(out.mdPath, StandardCharsets.UTF_8);
            String html = Files.readString(out.htmlPath, StandardCharsets.UTF_8);
            List<String> csvLines = Files.readAllLines(out.csvPath, StandardCharsets.UTF_8);
            assertEquals(55, csvLines.getFirst().split(",", -1).length);
            assertEquals(55, csvLines.get(1).split(",", -1).length);

            for (String s : List.of(md, html)) {
                assertTrue(s.contains(issue), "Missing combined low-displacement + stationary AFK issue (" + lang + "):\n" + s);
                assertFalse(s.contains("movement blocked") || s.contains("步行受阻"),
                    "Must not equate small net displacement with proven blockage (" + lang + "):\n" + s);
            }
        }
    }
}
