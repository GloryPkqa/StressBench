package com.pkqa.stressbench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TDD regression suite for 1.2.1 soak report diagnostics, speed-adjusted deduplication,
 * stationary AFK vs walker blockage vs unavailable alert sources, actual 5s emergency guard
 * trigger window telemetry, and legacy report compatibility.
 */
class SoakDiagnosticsAndGuardTest {

    /**
     * Exact tick-distribution synthesizer matching real round Avg / P50 / P95 / P99 / Max / >50ms%
     * from reports/2026-12-25-StressBench-1.2.1/acceptance/soak/stress_report_20261225_163934_696.md.
     */
    private static double[] synthesizeSamples(
        int count, double targetAvg, double p50, double p95, double p99, double max, double over50Pct
    ) {
        double[] s = new double[count];
        int idx50 = Math.max(0, (int) Math.ceil(0.50 * count) - 1);
        int idx95 = Math.max(idx50 + 1, (int) Math.ceil(0.95 * count) - 1);
        int idx99 = Math.max(idx95 + 1, (int) Math.ceil(0.99 * count) - 1);
        int over50Count = Math.max(1, (int) Math.round(over50Pct * count / 100.0));
        int firstOver50 = Math.max(idx99 + 1, count - over50Count);

        for (int i = idx50; i < idx95; i++) s[i] = p50;
        s[idx95] = p95;
        for (int i = idx95 + 1; i <= idx99 && i < count - 1; i++) s[i] = (p95 + p99) * 0.5;
        if (idx99 < count - 1) s[idx99] = p99;
        for (int i = idx99 + 1; i < firstOver50 && i < count - 1; i++) s[i] = Math.min(49.5, p99);
        for (int i = firstOver50; i < count - 1; i++) s[i] = 55.0;
        s[count - 1] = max;

        double partialSum = 0.0;
        for (int i = idx50; i < count; i++) partialSum += s[i];
        double lowVal = Math.max(0.5, (targetAvg * count - partialSum) / Math.max(1, idx50));
        for (int i = 0; i < idx50; i++) s[i] = Math.min(p50, lowVal);
        return s;
    }

    private static List<TierMetrics> buildSoak163934Fixture(StressBenchConfig cfg) {
        // Round 1/1: 4 bots, 300.0s, 6001 ticks, TPS 20.00 / min5s 19.60, MSPT 11.69 / 10.28 / 18.38 / 23.34 / 115.45, >50ms 0.07%
        // Stationary bots sb_bot_2 and sb_bot_4 triggered AFK in 20261225_163934_696
        Trial t11 = new Trial(1, true, 4, 2, 2, 472.84, 0, 0, 1, 0,
            new double[]{38.31, 41.92}, new AlertMonitor.Counts(0, 0, 0), 1,
            AlertMonitor.AfkKind.STATIONARY_ONLY, AlertMonitor.AfkKind.STATIONARY_ONLY);
        TierMetrics m11 = new TierMetrics(cfg, 1, 4, 4, 0, "mixed", 300.0, 6001, 20.00, 19.60,
            synthesizeSamples(6001, 11.69, 10.28, 18.38, 23.34, 115.45, 0.07), t11,
            1120, 1120, 0, 0, 528, 225, 473, 20, 2191, 3340, 6144, 26, 416, 5.2, 22.3, 21.4, 42.8);

        // Round 1/2: 4 bots, 300.0s, 6000 ticks, TPS 20.00 / min5s 19.80, MSPT 13.03 / 12.33 / 18.80 / 23.73 / 104.16, >50ms 0.07%
        Trial t12 = new Trial(2, true, 4, 2, 2, 609.23, 0, 0, 1, 0,
            new double[]{36.97, 41.64}, new AlertMonitor.Counts(0, 0, 0), 2,
            AlertMonitor.AfkKind.STATIONARY_ONLY, AlertMonitor.AfkKind.STATIONARY_ONLY);
        TierMetrics m12 = new TierMetrics(cfg, 1, 4, 4, 0, "mixed", 300.0, 6000, 20.00, 19.80,
            synthesizeSamples(6000, 13.03, 12.33, 18.80, 23.73, 104.16, 0.07), t12,
            1120, 1120, 0, 0, 499, 225, 430, 20, 2263, 3456, 6144, 27, 425, 5.6, 18.0, 21.2, 52.3);

        // Round 1/3: 4 bots, 300.0s, 6000 ticks, TPS 20.00 / min5s 14.60, MSPT 14.92 / 14.56 / 19.80 / 26.30 / 1363.30, >50ms 0.18%
        Trial t13 = new Trial(3, true, 4, 2, 2, 360.23, 0, 0, 0, 0,
            new double[]{35.08, 48.99}, new AlertMonitor.Counts(0, 0, 0), 2,
            AlertMonitor.AfkKind.NONE, AlertMonitor.AfkKind.STATIONARY_ONLY);
        TierMetrics m13 = new TierMetrics(cfg, 1, 4, 4, 0, "mixed", 300.0, 6000, 20.00, 14.60,
            synthesizeSamples(6000, 14.92, 14.56, 19.80, 26.30, 1363.30, 0.18), t13,
            1112, 1112, 0, 0, 507, 222, 425, 26, 2363, 3496, 6144, 22, 363, 4.8, 25.5, 26.8, 100.0);

        // Round 2/1: 8 bots, 276.1s, 5344 ticks, complete=false (EMERGENCY_GUARD), TPS 19.35 / min5s 0.20, Max 7571.66
        Trial t21 = new Trial(1, false, 8, 4, 4, 388.26, 0, 0, 0, 0,
            new double[]{21.22, 37.61}, new AlertMonitor.Counts(0, 0, 0), 2,
            AlertMonitor.AfkKind.NONE, AlertMonitor.AfkKind.STATIONARY_ONLY);
        TierMetrics m21 = new TierMetrics(cfg, 2, 8, 8, 0, "mixed", 276.1, 5344, 19.35, 0.20,
            synthesizeSamples(5344, 30.45, 28.49, 37.17, 46.37, 7571.66, 0.75), t21,
            1926, 1926, 0, 72, 1062, 393, 813, 144, 2590, 3781, 6144, 51, 881, 9.2, 36.3, 22.1, 100.0);

        return List.of(m11, m12, m13, m21);
    }

    @Test
    void soak300sBy3FixtureDoesNotSuggest30To45sAndExplainsAbortedFirstRound(@TempDir Path temp) throws Exception {
        StressBenchConfig cfg = new StressBenchConfig();
        cfg.samplesPerTier = 3;
        cfg.preloadConcurrency = 2;
        cfg.modpackId = "neoforge-1.21.1-66mods";
        List<TierMetrics> tiers = buildSoak163934Fixture(cfg);
        List<PlacementQueue.Stats> preps = List.of(
            new PlacementQueue.Stats(4, 4, 2.64, 734.38, true),
            new PlacementQueue.Stats(8, 4, 1.53, 76.04, true)
        );

        for (StressBenchI18n.Lang lang : List.of(StressBenchI18n.Lang.ZH_CN, StressBenchI18n.Lang.EN_US)) {
            boolean en = lang.isEnglish();
            cfg.language = lang.code;
            TierMetrics.RunMetadata meta = new TierMetrics.RunMetadata(
                "soak", TierMetrics.MOD_VERSION, "1.21.1", "NeoForge", "21.1.268", "0.2.1+mc1.21.1",
                cfg.modpackId, 96, "mixed", Scenario.MIXED.displayName(lang), true, true, "custom",
                4, 4, 8, 300, 15, 8, 6, 20.0, 20.0, 20.0, 300, false,
                "EMERGENCY_GUARD", "HOLD",
                StressBenchI18n.t(lang, "stop.emergency", StressBenchEngine.State.HOLD.label(lang)),
                "FRESH", en ? "Fresh world" : "空白新图（未检测到旧压测标记或假人路径旧区块）",
                lang
            );

            TierMetrics.ReportPaths out = TierMetrics.writeReports(temp.resolve(lang.code), cfg, meta, tiers, preps);
            String md = Files.readString(out.mdPath, StandardCharsets.UTF_8);
            String html = Files.readString(out.htmlPath, StandardCharsets.UTF_8);
            String summary = out.verdict.bottleneckSummary;
            String diagJoined = String.join("\n", out.verdict.diagnostics(lang, meta));

            // Strict capacity & 55-column CSV rules preserved
            assertEquals(4, out.verdict.optimalBots);
            assertEquals(4, out.verdict.maxBots);
            assertEquals(0, out.verdict.verifiedOptimalBots);
            assertEquals(0, out.verdict.verifiedMaxBots);
            String csvHeader = Files.readAllLines(out.csvPath, StandardCharsets.UTF_8).getFirst();
            assertEquals(55, csvHeader.split(",", -1).length);

            // 300s x 3 rounds MUST NEVER suggest extending hold to 30-45s / >=30s or setting >=3 rounds!
            for (String surface : List.of(summary, diagJoined, md, html)) {
                assertFalse(surface.contains("30–45") || surface.contains("30-45"),
                    "300s run must never suggest extending to 30-45s (" + lang + "):\n" + surface);
                assertFalse(surface.contains("延长单轮采样") || surface.toLowerCase(Locale.ROOT).contains("retest with >=30s")
                        || surface.contains("default_hold_seconds >= 30") || surface.contains("hold_seconds >= 30"),
                    "300s run must never suggest >=30s hold (" + lang + "):\n" + surface);
                assertFalse(surface.contains("提升至 >=3 轮") || surface.contains("设为 >=3 轮")
                        || surface.contains("samples_per_tier >= 3") || surface.contains("重复不足(1轮)")
                        || surface.contains("Low repeats (1<3)"),
                    "samples_per_tier=3 run must never suggest >=3 rounds or blame low configured repeats (" + lang + "):\n" + surface);
            }

            // Tier 2 (8 bots, 1/3 aborted on round 1) must state interruption reason, 2 unrun rounds,
            // prioritize spike investigation, and warn against continuing to add load (across summary, md, html).
            if (en) {
                assertTrue(summary.toLowerCase(Locale.ROOT).contains("2") && summary.toLowerCase(Locale.ROOT).contains("unrun")
                        || summary.toLowerCase(Locale.ROOT).contains("unexecuted"),
                    "English summary must state 2 unrun/unexecuted rounds:\n" + summary);
                assertTrue(summary.toLowerCase(Locale.ROOT).contains("do not") || summary.toLowerCase(Locale.ROOT).contains("avoid increasing"),
                    "English summary must warn against adding load:\n" + summary);
                assertTrue(md.contains("7571.66") && html.contains("7571.66"));
                assertTrue(md.toLowerCase(Locale.ROOT).contains("emergency") && html.toLowerCase(Locale.ROOT).contains("emergency"));
            } else {
                assertTrue(summary.contains("2 轮未执行") || summary.contains("未跑剩余 2 轮") || summary.contains("余 2 轮未执行"),
                    "Chinese summary must state 2 unexecuted rounds:\n" + summary);
                assertTrue(summary.contains("熔断") && (summary.contains("勿继续") || summary.contains("不要继续")),
                    "Chinese summary must explain emergency interruption and warn against continuing to add load:\n" + summary);
                assertTrue(md.contains("7571.66") && html.contains("7571.66"));
                assertTrue(diagJoined.contains("2 轮未执行") || diagJoined.contains("未跑剩余 2 轮"));
            }
        }
    }

    @Test
    void shortHoldAndLowConfiguredRepeatsStillRecommendExtendingSamplingAndRounds(@TempDir Path temp) throws Exception {
        // 1. Short hold (10s) AND low configured repeats (1) -> must recommend BOTH >=30s and >=3 rounds
        StressBenchConfig shortCfg = new StressBenchConfig();
        shortCfg.samplesPerTier = 1;
        Trial shortTrial = new Trial(1, true, 4, 2, 2, 45.0, 0, 0, 0, 0,
            new double[]{35.0, 40.0}, new AlertMonitor.Counts(0, 0, 0), 0);
        TierMetrics shortRound = new TierMetrics(shortCfg, 1, 4, 4, 0, "mixed", 10.0, 200, 20.00, 15.00,
            synthesizeSamples(200, 15.0, 14.0, 22.0, 30.0, 420.0, 1.0), shortTrial,
            600, 600, 0, 10, 200, 80, 150, 10, 1024, 1500, 4096, 2, 30, 5.0, 10.0, 20.0, 35.0);

        for (StressBenchI18n.Lang lang : List.of(StressBenchI18n.Lang.ZH_CN, StressBenchI18n.Lang.EN_US)) {
            shortCfg.language = lang.code;
            var out = TierMetrics.writeReports(temp.resolve("short_" + lang.code), shortCfg, true,
                List.of(shortRound), "mixed", 4, 4, 4, 10, 5, 6, 4, "done", "fresh");
            String md = Files.readString(out.mdPath, StandardCharsets.UTF_8);
            assertTrue(md.contains("30") && (md.contains("samples_per_tier >= 3") || md.contains(">=3")),
                "True short 10s x 1 run must still advise >=30s and >=3 rounds (" + lang + "):\n" + md);
        }

        // 2. Long hold (60s) with only 1 configured repeat -> must advise >=3 rounds WITHOUT telling user to extend to 30-45s!
        StressBenchConfig oneRoundLongCfg = new StressBenchConfig();
        oneRoundLongCfg.samplesPerTier = 1;
        TierMetrics longOneRound = new TierMetrics(oneRoundLongCfg, 1, 4, 4, 0, "mixed", 60.0, 1200, 20.00, 15.20,
            synthesizeSamples(1200, 15.0, 14.0, 22.0, 30.0, 420.0, 0.5), shortTrial,
            600, 600, 0, 10, 200, 80, 150, 10, 1024, 1500, 4096, 5, 80, 5.0, 10.0, 20.0, 35.0);
        var out60x1 = TierMetrics.writeReports(temp.resolve("long60x1"), oneRoundLongCfg, true,
            List.of(longOneRound), "mixed", 4, 4, 4, 60, 5, 6, 4, "done", "fresh");
        String md60x1 = Files.readString(out60x1.mdPath, StandardCharsets.UTF_8);
        assertFalse(md60x1.contains("30–45") || md60x1.contains("30-45") || md60x1.contains("default_hold_seconds >= 30"),
            "60s x 1 run must not tell user to extend hold to 30-45s:\n" + md60x1);
        assertTrue(md60x1.contains("samples_per_tier >= 3") || md60x1.contains(">=3 轮"),
            "60s x 1 run must still advise >=3 rounds:\n" + md60x1);
    }

    @Test
    void speedAdjustedReportsDoNotEmitDuplicateRiskWarnings(@TempDir Path temp) throws Exception {
        for (StressBenchI18n.Lang lang : List.of(StressBenchI18n.Lang.ZH_CN, StressBenchI18n.Lang.EN_US)) {
            Path dir = temp.resolve("speed_" + lang.code);
            FakeServerHarness server = new FakeServerHarness(dir);
            Files.writeString(server.configPath(), "samples_per_tier = 1\nlanguage = \"" + lang.code + "\"\n", StandardCharsets.UTF_8);
            server.targetTickRate = 40.0f;
            StressBenchEngine engine = new StressBenchEngine();
            engine.setSyncIoForTesting(true);
            var console = server.consoleCaller();
            engine.setMode(console, "cluster");
            assertEquals(1, engine.startCustomTest(console, 2, 2, 2, 6, 3));
            while (engine.getState() != StressBenchEngine.State.IDLE) {
                server.advanceTick(engine, 3.0, 25.0);
            }

            String id = ReportHistory.listRunIds(dir.resolve("reports")).getFirst();
            String md = Files.readString(dir.resolve("reports").resolve("stress_report_" + id + ".md"), StandardCharsets.UTF_8);
            String html = Files.readString(dir.resolve("reports").resolve("stress_report_" + id + ".html"), StandardCharsets.UTF_8);

            String needle = lang.isEnglish() ? "hardware exhaustion" : "硬件性能不足";
            int mdCount = countOccurrences(md, needle);
            int htmlCount = countOccurrences(html, needle);
            assertEquals(1, mdCount, "Markdown diagnostics must not repeat speed-adjusted hardware caveat (" + lang + "):\n" + md);
            assertEquals(1, htmlCount, "HTML diagnostics must not repeat speed-adjusted hardware caveat (" + lang + "):\n" + html);
        }
    }

    @Test
    void distinguishesStationaryAfkBlockedWalkersAndUnavailableAlertSources(@TempDir Path temp) throws Exception {
        StressBenchConfig cfg = new StressBenchConfig();
        cfg.samplesPerTier = 3;

        // A. Identity-backed stationary AFK in mixed mode (4 bots: registered stationary bots sb_bot_2, sb_bot_4 went AFK)
        java.util.Map<String, AlertMonitor.BotRole> mixedRoles = java.util.Map.of(
            "sb_bot_1", AlertMonitor.BotRole.WALKER,
            "sb_bot_2", AlertMonitor.BotRole.STATIONARY,
            "sb_bot_3", AlertMonitor.BotRole.WALKER,
            "sb_bot_4", AlertMonitor.BotRole.STATIONARY
        );
        Trial statR1, statR2, statR3;
        try (var mon = new AlertMonitor(false, true)) {
            mon.attach();
            mon.begin(mixedRoles);
            var w1 = mon.startHold();
            mon.observe("com.zerog.neoessentials.chat.AfkManager", org.apache.logging.log4j.Level.INFO, "Player sb_bot_2 went AFK");
            var h1 = mon.end();
            statR1 = new Trial(1, true, 4, 2, 2, 120.0, h1.flyEvents(), h1.flyBots(), h1.afkBots(), 0,
                new double[]{38.0}, w1, mon.afkSeen(), h1.afkKind(), mon.everAfkKind());

            mon.begin(mixedRoles);
            var w2 = mon.startHold();
            mon.observe("com.zerog.neoessentials.chat.AfkManager", org.apache.logging.log4j.Level.INFO, "Player sb_bot_4 went AFK");
            var h2 = mon.end();
            statR2 = new Trial(2, true, 4, 2, 2, 125.0, h2.flyEvents(), h2.flyBots(), h2.afkBots(), 0,
                new double[]{38.0}, w2, mon.afkSeen(), h2.afkKind(), mon.everAfkKind());

            mon.begin(mixedRoles);
            var w3 = mon.startHold();
            var h3 = mon.end();
            statR3 = new Trial(3, true, 4, 2, 2, 118.0, h3.flyEvents(), h3.flyBots(), h3.afkBots(), 0,
                new double[]{38.0}, w3, mon.afkSeen(), h3.afkKind(), mon.everAfkKind());
        }

        List<TierMetrics> stationaryAfkTiers = List.of(
            new TierMetrics(cfg, 1, 4, 4, 0, "mixed", 30.0, 600, 20.0, 19.8,
                synthesizeSamples(600, 12.0, 11.0, 18.0, 22.0, 30.0, 0.0), statR1,
                800, 800, 0, 0, 300, 100, 200, 10, 1200, 1800, 4096, 2, 20, 5.0, 9.0, 18.0, 30.0),
            new TierMetrics(cfg, 1, 4, 4, 0, "mixed", 30.0, 600, 20.0, 19.8,
                synthesizeSamples(600, 12.0, 11.0, 18.0, 22.0, 30.0, 0.0), statR2,
                800, 800, 0, 0, 300, 100, 200, 10, 1200, 1800, 4096, 2, 20, 5.0, 9.0, 18.0, 30.0),
            new TierMetrics(cfg, 1, 4, 4, 0, "mixed", 30.0, 600, 20.0, 19.8,
                synthesizeSamples(600, 12.0, 11.0, 18.0, 22.0, 30.0, 0.0), statR3,
                800, 800, 0, 0, 300, 100, 200, 10, 1200, 1800, 4096, 2, 20, 5.0, 9.0, 18.0, 30.0)
        );
        var afkOut = TierMetrics.writeReports(temp.resolve("stationary_afk"), cfg, true, stationaryAfkTiers,
            "混合步行与驻留 (mixed)", 4, 4, 4, 30, 5, 6, 4, "已完成", "空白新图");
        assertEquals(0, afkOut.verdict.verifiedOptimalBots, "Strict AFK rule must NOT be relaxed");
        String afkMd = Files.readString(afkOut.mdPath, StandardCharsets.UTF_8);
        assertTrue(afkMd.contains("驻留假人挂机(AFK)") && afkMd.contains("此前驻留假人挂机(AFK)"),
            "Identity-backed stationary-bot AFK must identify stationary AFK:\n" + afkMd);
        assertFalse(afkOut.verdict.bottleneckSummary.contains("位移不足"),
            "Bottleneck summary must not blame walker displacement when 2/2 walkers moved:\n" + afkOut.verdict.bottleneckSummary);

        // A2. Count-only Trial without role attribution must degrade to neutral AFK text without guessing role
        Trial rolelessTrial = new Trial(1, true, 4, 2, 2, 120.0, 0, 0, 1, 0,
            new double[]{38.0}, new AlertMonitor.Counts(0, 0, 0), 1);
        assertEquals("挂机(AFK)", rolelessTrial.issues(4, 0, StressBenchI18n.Lang.ZH_CN));
        assertEquals("AFK", rolelessTrial.issues(4, 0, StressBenchI18n.Lang.EN_US));

        // B. Low net walker displacement (4 bots mixed: only 1/2 walkers met >=1 block net displacement, 0 AFK)
        List<TierMetrics> lowDispTiers = List.of(
            new TierMetrics(cfg, 1, 4, 4, 0, "mixed", 30.0, 600, 20.0, 19.8,
                synthesizeSamples(600, 12.0, 11.0, 18.0, 22.0, 30.0, 0.0),
                new Trial(1, true, 4, 2, 1, 0.4, 0, 0, 0, 0, new double[]{38.0}, new AlertMonitor.Counts(0, 0, 0), 0),
                800, 800, 0, 0, 300, 100, 200, 10, 1200, 1800, 4096, 2, 20, 5.0, 9.0, 18.0, 30.0)
        );
        StressBenchConfig cfg1 = new StressBenchConfig();
        cfg1.samplesPerTier = 1;
        var lowDispOut = TierMetrics.writeReports(temp.resolve("walker_low_disp"), cfg1, true, lowDispTiers,
            "混合步行与驻留 (mixed)", 4, 4, 4, 30, 5, 6, 4, "已完成", "空白新图");
        String lowDispMd = Files.readString(lowDispOut.mdPath, StandardCharsets.UTF_8);
        assertTrue(lowDispMd.contains("步行位移不足(1/2 达标)"),
            "1/2 walkers moved must report low walker displacement without overclaiming proven blockage:\n" + lowDispMd);
        assertTrue(lowDispMd.contains("不等于已证实全程受阻"),
            "Report must note small net start-to-end displacement does not prove continuous blockage:\n" + lowDispMd);

        // C. Unavailable alert sources (-1 -> NA in both zh_cn and en_us, distinct from 0 alerts)
        cfg1.language = "en_us";
        List<TierMetrics> naAlertTiers = List.of(
            new TierMetrics(cfg1, 1, 4, 4, 0, "explore", 30.0, 600, 20.0, 19.8,
                synthesizeSamples(600, 12.0, 11.0, 18.0, 22.0, 30.0, 0.0),
                new Trial(1, true, 4, 4, 4, 95.0, -1, -1, -1, 0, new double[]{38.0}, new AlertMonitor.Counts(-1, -1, -1), -1),
                800, 800, 0, 0, 300, 100, 200, 10, 1200, 1800, 4096, 2, 20, 5.0, 9.0, 18.0, 30.0)
        );
        var naOutEn = TierMetrics.writeReports(temp.resolve("na_en"), cfg1, true, naAlertTiers,
            "explore", 4, 4, 4, 30, 5, 6, 4, "Completed", "Fresh world");
        String naMdEn = Files.readString(naOutEn.mdPath, StandardCharsets.UTF_8);
        String naHtmlEn = Files.readString(naOutEn.htmlPath, StandardCharsets.UTF_8);
        assertTrue(naMdEn.contains("NA / NA") && naMdEn.toLowerCase(Locale.ROOT).contains("not installed"),
            "English Markdown must explain NA means alert source not installed/unavailable:\n" + naMdEn);
        assertTrue(naHtmlEn.toLowerCase(Locale.ROOT).contains("not installed") || naHtmlEn.toLowerCase(Locale.ROOT).contains("unavailable"),
            "English HTML must explain NA means alert source unavailable:\n" + naHtmlEn);
    }

    @Test
    void emergencyGuardRecordsActualTriggerWindowAndNeverSubstitutesRoundAverage(@TempDir Path temp) throws Exception {
        // 1. Live engine HOLD stall: 60s healthy 20 TPS (15ms MSPT), then a single 8000ms stall tick!
        // Whole-round average TPS stays >18.0 and whole-round average MSPT stays <30ms,
        // while the actual 5s protection window has TPS = 0.20 and mean MSPT = 8000.00 ms!
        Path liveDir = temp.resolve("live_hold_stall");
        FakeServerHarness server = new FakeServerHarness(liveDir);
        Files.writeString(server.configPath(), "samples_per_tier = 3\n", StandardCharsets.UTF_8);
        StressBenchEngine engine = new StressBenchEngine();
        engine.setSyncIoForTesting(true);
        var console = server.consoleCaller();
        engine.setMode(console, "cluster");
        assertEquals(1, engine.startCustomTest(console, 4, 4, 4, 300, 5));

        while (engine.getState() != StressBenchEngine.State.HOLD) {
            server.advanceTick(engine, 10.0, 50.0);
        }
        // 1200 healthy ticks = 60.0s in HOLD at 20 TPS, 15ms MSPT
        for (int i = 0; i < 1200; i++) {
            server.advanceTick(engine, 15.0, 50.0);
        }
        assertEquals(StressBenchEngine.State.HOLD, engine.getState());
        // Single 8000ms freeze tick -> 5s rolling window contains only this 1 tick (0.20 TPS, 8000.00 ms mean MSPT)
        server.advanceTick(engine, 8000.0, 8000.0);
        assertEquals(StressBenchEngine.State.IDLE, engine.getState(), "8000ms tick must trip 5s emergency guard");

        Path reportsDir = liveDir.resolve("reports");
        String runId = ReportHistory.listRunIds(reportsDir).getFirst();
        ReportHistory.RunRecord rec = ReportHistory.loadRun(reportsDir, runId);
        assertNotNull(rec);
        assertEquals("EMERGENCY_GUARD", rec.stopKind());
        assertEquals(1, rec.rounds().size());
        ReportHistory.RoundRow row = rec.rounds().getFirst();
        assertTrue(row.tpsAvg() > 17.5, "Whole-round avg TPS is healthy (>17.5), got " + row.tpsAvg());
        assertTrue(row.msptAvg() < 30.0, "Whole-round avg MSPT is healthy (<30ms), got " + row.msptAvg());

        String md = Files.readString(reportsDir.resolve("stress_report_" + runId + ".md"), StandardCharsets.UTF_8);
        String html = Files.readString(reportsDir.resolve("stress_report_" + runId + ".html"), StandardCharsets.UTF_8);
        String metaJson = Files.readString(reportsDir.resolve("stress_meta_" + runId + ".json"), StandardCharsets.UTF_8);
        String allLogs = String.join("\n", server.logs);

        // Actual 5s trigger window (0.20 TPS, 8000.00 ms, 512 / 4096 MB, 正式采样, TPS<10 & MSPT>85) must be recorded across chat, MD, HTML, JSON!
        for (String outText : List.of(allLogs, md, html)) {
            assertTrue(outText.contains("0.20") && outText.contains("8000.00"),
                "Emergency report must show actual trigger window 0.20 TPS and 8000.00 ms, never round avg:\n" + outText);
            assertTrue(outText.contains("512 / 4096 MB") || outText.contains("512/4096 MB"),
                "Emergency report must show trigger-time heap usage:\n" + outText);
            assertTrue(outText.contains("正式采样"),
                "Emergency report must show trigger stage:\n" + outText);
        }
        assertTrue(metaJson.contains("\"emergencyTrigger\"") && metaJson.contains("8000.00"));

        // 2. Unobservable emergency window metrics (synthetic/legacy EMERGENCY_GUARD without live LoadGuard snapshot)
        // MUST mark unobserved window TPS, window mean MSPT, heap, and conditions as 未知 / Unknown — NEVER copy round avg!
        StressBenchConfig synCfg = new StressBenchConfig();
        synCfg.samplesPerTier = 3;
        List<TierMetrics> soakTiers = buildSoak163934Fixture(synCfg);
        TierMetrics.RunMetadata unobsMeta = new TierMetrics.RunMetadata(
            "legacy-like", TierMetrics.MOD_VERSION, "1.21.1", "NeoForge", "21.1.268", "0.2.1",
            "pack", 66, "mixed", "混合步行与驻留 (mixed)", false, true, "custom",
            4, 4, 8, 300, 15, 8, 6, 20.0, 20.0, 20.0, 300, false,
            "EMERGENCY_GUARD", "UNKNOWN", "紧急熔断停止", "FRESH", "空白新图", StressBenchI18n.Lang.ZH_CN
        );
        var unobsOut = TierMetrics.writeReports(temp.resolve("unobserved_guard"), synCfg, unobsMeta, soakTiers, List.of());
        String unobsMd = Files.readString(unobsOut.mdPath, StandardCharsets.UTF_8);
        String unobsHtml = Files.readString(unobsOut.htmlPath, StandardCharsets.UTF_8);
        assertTrue(unobsMd.contains("紧急保护触发") && unobsMd.contains("未知"),
            "Unobservable emergency trigger items must be marked 未知:\n" + unobsMd);
        assertFalse(unobsMd.contains("5 秒窗口均值 MSPT `30.45") || unobsHtml.contains("30.45 ms</"),
            "Must NEVER pass off whole-round average MSPT 30.45 ms as the 5s protection window:\n" + unobsMd);

        // 3. Backward compatibility: removing "emergencyTrigger" from stress_meta_<id>.json (pre-fix 1.2.1 report)
        // and loading legacy 1.1.x Markdown+CSV without sidecar JSON must still load & compare cleanly!
        Path legacySidecarDir = temp.resolve("compat_pre_fix_121").resolve("reports");
        Files.createDirectories(legacySidecarDir);
        for (String prefix : List.of("stress_results_", "stress_report_")) {
            for (String ext : List.of(".csv", ".md", ".html")) {
                Path src = reportsDir.resolve(prefix + runId + ext);
                if (Files.exists(src)) {
                    Files.copy(src, legacySidecarDir.resolve(src.getFileName()));
                }
            }
        }
        String strippedJson = metaJson.replaceAll("(?s),\\s*\"emergencyTrigger\"\\s*:\\s*\\{.*?\\}", "");
        Files.writeString(legacySidecarDir.resolve("stress_meta_" + runId + ".json"), strippedJson, StandardCharsets.UTF_8);
        ReportHistory.RunRecord compatRec = ReportHistory.loadRun(legacySidecarDir, runId);
        assertNotNull(compatRec, "Pre-fix 1.2.1 report without emergencyTrigger field must remain valid");
        assertEquals("EMERGENCY_GUARD", compatRec.stopKind());
        assertNotNull(compatRec.emergencyTrigger());
        assertEquals("正式采样", compatRec.emergencyTrigger().stageText(StressBenchI18n.Lang.ZH_CN));
        assertEquals("未知", compatRec.emergencyTrigger().windowTpsText(StressBenchI18n.Lang.ZH_CN));
        assertEquals("未知", compatRec.emergencyTrigger().windowMeanMsptText(StressBenchI18n.Lang.ZH_CN));
        assertEquals("Unknown", compatRec.emergencyTrigger().windowTpsText(StressBenchI18n.Lang.EN_US));
        assertEquals("Unknown", compatRec.emergencyTrigger().conditionsText(StressBenchI18n.Lang.EN_US));

        // 4. Legacy 1.1.x Markdown + 55-col CSV report without any JSON sidecar
        Path legacy11Dir = temp.resolve("compat_legacy_11x").resolve("reports");
        Files.createDirectories(legacy11Dir);
        String legId = "20261224_120000";
        Files.copy(reportsDir.resolve("stress_results_" + runId + ".csv"),
            legacy11Dir.resolve("stress_results_" + legId + ".csv"));
        Files.writeString(legacy11Dir.resolve("stress_report_" + legId + ".md"),
            "# StressBench 1.1.1 · NeoForge 1.21.1 服务端阶梯压测报告\n\n"
                + "- 生成时间：2026-12-24 12:00:00\n"
                + "- 结束原因：正式采样阶段触发紧急熔断，已自动停止并清理\n"
                + "- 测试模式：聚集驻留 (cluster)\n"
                + "- 地图状态：聚集驻留测试（出生点附近）\n"
                + "- 阶梯参数：起始 `4` / 步进 `4` / 上限 `4` / 预热 `5s` / 采样 `300s`\n",
            StandardCharsets.UTF_8);
        ReportHistory.RunRecord leg11 = ReportHistory.loadRun(legacy11Dir, legId);
        assertNotNull(leg11, "Legacy 1.1.x Markdown+CSV emergency report must load cleanly");
        assertEquals("EMERGENCY_GUARD", leg11.stopKind());
        assertNotNull(leg11.emergencyTrigger());
        assertEquals("未知", leg11.emergencyTrigger().stageText(StressBenchI18n.Lang.ZH_CN));
        assertEquals("未知", leg11.emergencyTrigger().windowTpsText(StressBenchI18n.Lang.ZH_CN));
        assertEquals("未知", leg11.emergencyTrigger().windowMeanMsptText(StressBenchI18n.Lang.ZH_CN));

        // Compare legacy 1.1.x vs new report must never throw or zero-fill incomplete tiers
        ReportHistory.ComparisonResult cmp = ReportHistory.compare(leg11, rec, StressBenchI18n.Lang.ZH_CN);
        assertNotNull(cmp);
        assertTrue(cmp.matchedTiers().isEmpty());
    }

    @Test
    void warmupEmergencyAndSubFiveSecondHeapEmergencyNeverFabricateWindowMetrics(@TempDir Path temp) throws Exception {
        // A. Emergency tripped during WARMUP (5.0 TPS, 3.0 ms MSPT): only TPS < 10 trips, NOT MSPT > 85!
        Path warmupDir = temp.resolve("warmup_guard");
        FakeServerHarness warmupServer = new FakeServerHarness(warmupDir);
        Files.writeString(warmupServer.configPath(), "samples_per_tier = 3\nlanguage = \"en_us\"\n", StandardCharsets.UTF_8);
        StressBenchEngine warmupEngine = new StressBenchEngine();
        warmupEngine.setSyncIoForTesting(true);
        var console = warmupServer.consoleCaller();
        warmupEngine.setMode(console, "cluster");
        assertEquals(1, warmupEngine.startCustomTest(console, 2, 2, 2, 300, 15));
        warmupServer.runTicks(warmupEngine, 26, 3.0, 5.0); // 5.2s inside 15s warmup
        assertEquals(StressBenchEngine.State.IDLE, warmupEngine.getState());

        Path wReports = warmupDir.resolve("reports");
        String wId = ReportHistory.listRunIds(wReports).getFirst();
        String wMd = Files.readString(wReports.resolve("stress_report_" + wId + ".md"), StandardCharsets.UTF_8);
        String wHtml = Files.readString(wReports.resolve("stress_report_" + wId + ".html"), StandardCharsets.UTF_8);
        assertTrue(wMd.contains("Stage `Warmup`") && wMd.contains("5.00 TPS") && wMd.contains("3.00 ms"),
            "Warmup emergency must record Warmup stage, 5.00 TPS, and 3.00 ms window mean MSPT:\n" + wMd);
        assertTrue(wMd.contains("5s window TPS 5.00 < 10.0") && !wMd.contains("MSPT 3.00 ms > 85.0"),
            "Warmup emergency must list only the condition that actually tripped:\n" + wMd);
        assertTrue(wHtml.contains("Warmup") && wHtml.contains("5.00 TPS"));

        // Also verify /stresstest last surfaces the emergency trigger snapshot in chat/console
        console.clearMessages();
        warmupEngine.lastReportCommand(console);
        assertTrue(console.allMessages().contains("Emergency Trigger:") && console.allMessages().contains("5.00 TPS"),
            "/stresstest last must surface emergency trigger snapshot:\n" + console.allMessages());

        // B1. Heap-peak-only emergency (healthy 20 TPS / 12ms ticks, but sampling heap peak 96.4% > 95%,
        // while live captureMemory() at finish is unobservable (-1, 0)):
        Path heapGuardDir = temp.resolve("heap_peak_guard");
        FakeServerHarness sub5Server = new FakeServerHarness(heapGuardDir);
        sub5Server.heapUsedMB = 3950; // 96.4% sampling heap peak > 95%!
        sub5Server.heapMaxMB = 4096;
        sub5Server.captureMemoryUsedOverride = -1L; // simulate unobservable live memory call at finish
        sub5Server.captureMemoryMaxOverride = 0L;
        Files.writeString(sub5Server.configPath(), "samples_per_tier = 3\n", StandardCharsets.UTF_8);
        StressBenchEngine sub5Engine = new StressBenchEngine();
        sub5Engine.setSyncIoForTesting(true);
        var sub5Console = sub5Server.consoleCaller();
        sub5Engine.setMode(sub5Console, "cluster");
        assertEquals(1, sub5Engine.startCustomTest(sub5Console, 2, 2, 2, 5, 3));
        while (sub5Engine.getState() != StressBenchEngine.State.IDLE) {
            sub5Server.advanceTick(sub5Engine, 12.0, 50.0);
        }
        Path s5Reports = heapGuardDir.resolve("reports");
        String s5Id = ReportHistory.listRunIds(s5Reports).getFirst();
        String s5Md = Files.readString(s5Reports.resolve("stress_report_" + s5Id + ".md"), StandardCharsets.UTF_8);
        assertTrue(s5Md.contains("96.4% > 95.0%") && !s5Md.contains("< 10.0") && !s5Md.contains("> 85.0"),
            "Heap-only emergency must report only sampling heap peak > 95% trigger:\n" + s5Md);
        assertTrue(s5Md.contains("采样峰值 3950 / 4096 MB (96.4%)"),
            "When live heap is unobservable, must clearly label sampling peak without faking live heap:\n" + s5Md);

        // B2. Sub-5s LoadGuard window (<5s elapsed) returns null snapshot and marks 5s window TPS/MSPT as 未知
        LoadGuard sub5Guard = new LoadGuard();
        sub5Guard.reset(1_000_000_000L);
        assertFalse(sub5Guard.record(3_000_000_000L, 200.0));
        assertNull(sub5Guard.lastSnapshot(), "LoadGuard must not expose a 5s window before 5 seconds have elapsed");
        assertNull(sub5Guard.lastTriggeredSnapshot());
        TierMetrics.EmergencySnapshot partialSnap = new TierMetrics.EmergencySnapshot(
            "HOLD", null, null, null, null, null, 3950L, 96.4,
            List.of(TierMetrics.EmergencySnapshot.COND_HEAP_PEAK)
        );
        String partialLineZh = partialSnap.markdownLine(StressBenchI18n.Lang.ZH_CN);
        String partialLineEn = partialSnap.markdownLine(StressBenchI18n.Lang.EN_US);
        assertTrue(partialLineZh.contains("5 秒窗口 TPS `未知`")
            && partialLineZh.contains("5 秒窗口均值 MSPT `未知`")
            && partialLineZh.contains("堆占用 `未知`")
            && partialLineZh.contains("96.4% > 95.0%"), partialLineZh);
        assertTrue(partialLineEn.contains("5s Window TPS `Unknown`")
            && partialLineEn.contains("5s Window Mean MSPT `Unknown`")
            && partialLineEn.contains("Heap `Unknown`")
            && partialLineEn.contains("96.4% > 95.0%"), partialLineEn);
    }

    private static int countOccurrences(String text, String sub) {
        int count = 0, idx = 0;
        while ((idx = text.indexOf(sub, idx)) >= 0) {
            count++;
            idx += sub.length();
        }
        return count;
    }
}
