package com.pkqa.stressbench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StressBenchTest {
    @Test
    void metadataHasAResolvedVersionAndServerDependencies() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/META-INF/neoforge.mods.toml")) {
            assertNotNull(in);
            String toml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertFalse(toml.contains("$" + "{"));
            assertTrue(toml.contains("modId=\"stressbench\""));
            assertTrue(toml.contains("displayTest=\"IGNORE_SERVER_VERSION\""));
            assertTrue(toml.contains("modId=\"bedsheet\""));
            assertEquals(3, toml.lines().filter("side=\"SERVER\""::equals).count());
        }
    }

    @Test
    void configHandlesBomCommentsAndBounds(@TempDir Path temp) throws Exception {
        Path config = temp.resolve("stressbench.toml");
        // 1.2.0 strict validation: out-of-range and start > max conflicts are explicitly rejected
        Files.writeString(config, "\uFEFFdefault_mode = \"idle\" # keep mode\n"
            + "default_start_bots = 900\ndefault_max_bots = 1\n"
            + "default_step_bots = 0\ndefault_hold_seconds = 4\n"
            + "custom_confirm_timeout_seconds = 0\n");
        var bad = StressBenchConfig.loadOrCreateValidated(config);
        assertFalse(bad.isValid());
        assertTrue(bad.issues().size() >= 3);

        // Valid boundary values with BOM and inline comments succeed cleanly
        Files.writeString(config, "\uFEFFdefault_mode = \"idle\" # keep mode\n"
            + "default_start_bots = 500\ndefault_max_bots = 500\n"
            + "default_step_bots = 1\ndefault_hold_seconds = 5\n"
            + "custom_confirm_timeout_seconds = 0\n");
        StressBenchConfig cfg = StressBenchConfig.loadOrCreate(config);
        assertEquals("idle", cfg.defaultMode);
        assertEquals(500, cfg.defaultStartBots);
        assertEquals(500, cfg.defaultMaxBots);
        assertEquals(1, cfg.defaultStepBots);
        assertEquals(5, cfg.defaultHoldSeconds);
        assertEquals(0, cfg.customConfirmTimeoutSeconds);
    }

    @Test
    void stableTpsDoesNotCountIdleTimeAsBetweenTickWork() {
        TierMetrics t = sample(20, 20);
        assertEquals(TierMetrics.Grade.OPTIMAL, t.grade);
        assertTrue(Double.isNaN(t.gapMeanMs));
        assertFalse(t.emergencyOverload);
    }

    @Test
    void overloadBelowStartingTierIsReportedAsAnUpperBound(@TempDir Path temp) throws Exception {
        TierMetrics t = sample(10, 90, trial(1, 10));
        assertEquals(TierMetrics.Grade.OVERLOADED, t.grade);
        assertTrue(t.emergencyOverload);
        assertEquals(10, t.gapMeanMs, 0.001);
        TierMetrics.ReportPaths files = TierMetrics.writeReports(temp, new StressBenchConfig(), true,
            List.of(t), "explore", 10, 10, 20, 5, 4, 8, 6, "test", "旧图强制跑图");
        // 1.2.0: failed starting tier states untested lower range instead of implying an upper bound
        assertTrue(files.verdict.optimalBotText().contains("无达标档位") && files.verdict.optimalBotText().contains("未测"));
        assertTrue(files.verdict.maxBotText().contains("无达标档位") && files.verdict.maxBotText().contains("未测"));
        assertTrue(Files.readString(files.mdPath).contains("旧图强制跑图"));
        List<String> csv = Files.readAllLines(files.csvPath);
        assertEquals(2, csv.size());
        assertTrue(csv.get(0).startsWith("\uFEFF"));
        assertEquals(csv.get(0).split(",").length, csv.get(1).split(",").length);
    }

    @Test
    void reportsDoNotInventRealPlayerCapacity(@TempDir Path temp) throws Exception {
        var out = TierMetrics.writeReports(temp, new StressBenchConfig(), true,
            List.of(sample(20, 20)), "explore", 10, 10, 10, 5, 4, 8, 6, "test", "新图");
        String text = Files.readString(out.mdPath);
        assertFalse(text.contains("折算") || text.contains("约 7 ~ 9 人") || text.contains("0.75"));
        assertTrue(text.contains("10 假人"));
    }

    @Test
    void missingIntervalDoesNotBecomeAnEstimatedTaskDuration(@TempDir Path temp) throws Exception {
        var out = TierMetrics.writeReports(temp, new StressBenchConfig(), true,
            List.of(sample(19.79, 20)), "explore", 10, 10, 10, 5, 4, 8, 6, "test", "新图");
        var csv = Files.readAllLines(out.csvPath);
        assertFalse(csv.get(0).contains("Tick间任务"));
        assertFalse(csv.get(1).contains(",30.53,"));
        assertTrue(csv.get(1).contains(",NA,"));
    }

    @Test
    void configAcceptsMixedAndClusteredGroundScenarios(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("stressbench.toml");
        for (String mode : List.of("mixed", "cluster", "idle", "explore")) {
            Files.writeString(file, "default_mode=\"" + mode + "\"\n");
            assertEquals(mode, StressBenchConfig.loadOrCreate(file).defaultMode);
        }
    }

    @Test
    void incompleteRepeatedTierCannotQualify(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("stressbench.toml");
        Files.writeString(file, "samples_per_tier=3\n");
        var cfg = StressBenchConfig.loadOrCreate(file);
        var out = TierMetrics.writeReports(temp, cfg, true, List.of(sample(20, 20)),
            "explore", 10, 10, 10, 5, 4, 8, 6, "stop", "新图");
        assertEquals(0, out.verdict.maxBots);
    }

    @Test
    void reportsIncludeObservedMovementAndAlerts(@TempDir Path temp) throws Exception {
        var out = TierMetrics.writeReports(temp, new StressBenchConfig(), true,
            List.of(sample(20, 20)), "explore", 10, 10, 10, 5, 4, 8, 6, "test", "新图");
        var head = Files.readAllLines(out.csvPath).getFirst();
        assertTrue(head.contains("飞行告警") && head.contains("AFK") && head.contains("水平位移"));
    }

    @Test
    void tickGapsUseEventPairsRegardlessOfTps() {
        TickWindow window = new TickWindow();
        window.reset(0);
        window.record(1_000_000, 21_000_000);
        assertEquals(0, window.gaps().length);
        window.record(51_000_000, 71_000_000);
        window.record(100_000_000, 120_000_000);
        assertArrayEquals(new double[]{20, 20, 20}, window.durations());
        assertArrayEquals(new double[]{30, 29}, window.gaps());
        for (double tps : new double[]{19.79, 19.8, 20}) {
            TierMetrics metrics = sample(tps, 20, trial(1, window.gaps()));
            assertEquals(29.5, metrics.gapMeanMs);
            assertEquals(30, metrics.gapP95Ms);
        }
        assertTrue(Double.isNaN(window.minimumTps()));
        window.reset(1_000_000_000L);
        window.record(0, 1);
        assertEquals(0, window.count());
        for (long i = 1; i <= 200; i++) {
            long end = 1_000_000_000L + 50_000_000L * i;
            window.record(end - 10_000_000, end);
        }
        assertEquals(199, window.gaps().length);
        assertEquals(20, window.minimumTps());
        window.record(11_020_000_000L, 12_000_000_000L);
        assertEquals(16.2, window.minimumTps());
    }

    @Test
    void mixedAndClusterUseSpawnButDispersedRoutesStayReproducible() {
        var phases = new java.util.HashSet<Integer>();
        for (int i = 1; i <= 20; i++) {
            var route = Scenario.MIXED.route(i, 240, 300);
            assertEquals(i % 2 == 1, route.walking());
            if (route.walking()) assertEquals(Scenario.EXPLORE.route(i, 0, 0), route);
            else assertTrue(Math.hypot(route.x() - 240, route.z() - 300) < 15);
            var clustered = Scenario.CLUSTER.route(i, 240, 300);
            assertTrue(Math.hypot(clustered.x() - 240, clustered.z() - 300) < 18);
            assertFalse(clustered.walking() || Scenario.IDLE.route(i, 0, 0).walking());
            phases.add(route.phase());
        }
        assertEquals(20, phases.size());
    }

    @Test
    void repeatedSamplesUseWorstRoundAndRejectMissingOrStalledBots() {
        var good = sample(20, 10, trial(1));
        var bad = sample(10, 90, trial(2));
        var summary = TierSummary.summarize(List.of(good, bad), 2).getFirst();
        assertTrue(summary.valid());
        assertEquals(TierMetrics.Grade.OVERLOADED, summary.worst());
        assertTrue(summary.quality().contains("波动大"));
        assertTrue(summary.quality().contains("短测"));
        assertTrue(summary.quality().contains("重复不足"));
        assertFalse(TierSummary.summarize(List.of(good, good), 2).getFirst().valid());
        for (var a : List.of(
            new Trial(1, false, 10, 0, 0, 0, 0, 0, 0, 0, new double[0], new AlertMonitor.Counts(0, 0, 0), 0),
            new Trial(1, true, 9, 0, 0, 0, 0, 0, 0, 0, new double[0], new AlertMonitor.Counts(0, 0, 0), 0),
            new Trial(1, true, 10, 5, 0, 0, 0, 0, 0, 0, new double[0], new AlertMonitor.Counts(0, 0, 0), 0))) {
            assertFalse(TierSummary.summarize(List.of(sample(20, 20, a)), 1).getFirst().valid());
        }
    }

    @Test
    void alertCountingIsScopedByLoggerLevelNameAndRound() {
        var warn = org.apache.logging.log4j.Level.WARN;
        var info = org.apache.logging.log4j.Level.INFO;
        String afk = "com.zerog.neoessentials.chat.AfkManager";
        String msg = "[betterguard] sb_bot_1 flagged for fly (VL+8)";
        try (var monitor = new AlertMonitor(true, true)) {
            monitor.attach();
            monitor.begin(java.util.Set.of("sb_bot_1"));
            monitor.observe("betterguard", warn, msg);
            monitor.observe("betterguard", warn, msg);
            monitor.observe("betterguard", info, msg);
            monitor.observe("betterguard", warn, msg.replace("_1", "_11"));
            monitor.observe("chat", warn, msg);
            monitor.observe(afk, info, "Player sb_bot_1 went AFK");
            monitor.observe(afk, info, "Player sb_bot_1 went AFK");
            assertEquals(new AlertMonitor.Counts(2, 1, 1), monitor.end());
            monitor.begin(java.util.Set.of("sb_bot_1"));
            assertEquals(new AlertMonitor.Counts(0, 0, 0), monitor.end());
        }
        try (var monitor = new AlertMonitor(false, false)) {
            monitor.attach();
            assertEquals(new AlertMonitor.Counts(-1, -1, -1), monitor.end());
        }
    }

    @Test
    void roundLimitsAndInterferenceAreVisible(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("stressbench.toml");
        // 1.2.0 strict validation rejects out-of-range samples_per_tier (99 / 0) instead of clamping
        Files.writeString(file, "samples_per_tier=99\n");
        assertFalse(StressBenchConfig.loadOrCreateValidated(file).isValid());
        Files.writeString(file, "samples_per_tier=0\n");
        assertFalse(StressBenchConfig.loadOrCreateValidated(file).isValid());
        Files.writeString(file, "samples_per_tier=5\n");
        assertEquals(5, StressBenchConfig.loadOrCreate(file).samplesPerTier);
        Files.writeString(file, "samples_per_tier=1\n");
        var cfg = StressBenchConfig.loadOrCreate(file);
        assertEquals(1, cfg.samplesPerTier);
        var a = new Trial(1, true, 10, 5, 3, 8.75, 4, 2, 1, 1, new double[]{1, 2}, new AlertMonitor.Counts(2, 1, 3), 4);
        var out = TierMetrics.writeReports(temp, cfg, true, List.of(sample(19.8, 20, a)),
            "mixed", 10, 10, 10, 5, 4, 8, 6, "test", "test");
        var lines = Files.readAllLines(out.csvPath);
        var headers = List.of(lines.getFirst().split(",", -1));
        var fields = lines.get(1).split(",", -1);
        assertEquals(headers.size(), fields.length);
        assertEquals("4", fields[headers.indexOf("飞行告警次数")]);
        assertEquals("2", fields[headers.indexOf("飞行告警人数")]);
        assertEquals("1", fields[headers.indexOf("AFK人数")]);
        assertEquals("3", fields[headers.indexOf("预热AFK人数")]);
        assertEquals("4", fields[headers.indexOf("累计进入过AFK人数")]);
        String issues = fields[headers.indexOf("异常")];
        assertTrue(issues.contains("飞行告警") && issues.contains("挂机"));
        String md = Files.readString(out.mdPath);
        assertTrue(md.contains("有干扰") && md.contains("3/5") && md.contains("4 / 2"));
    }

    @Test
    void preheatEventsStaySeparateAndAfkHistorySurvivesTierChanges() {
        try (var monitor = new AlertMonitor(true, true)) {
            monitor.attach();
            monitor.begin(java.util.Set.of("sb_bot_1"));
            monitor.track("sb_bot_2");
            String source = "com.zerog.neoessentials.chat.AfkManager";
            var info = org.apache.logging.log4j.Level.INFO;
            monitor.observe(source, info, "Player sb_bot_1 went AFK");
            assertEquals(new AlertMonitor.Counts(0, 0, 1), monitor.startHold());
            monitor.observe(source, info, "Player sb_bot_1 went AFK");
            monitor.observe(source, info, "Player sb_bot_2 went AFK");
            assertEquals(new AlertMonitor.Counts(0, 0, 2), monitor.end());
            monitor.begin(java.util.Set.of("sb_bot_1", "sb_bot_2"));
            assertEquals(new AlertMonitor.Counts(0, 0, 0), monitor.startHold());
            assertEquals(new AlertMonitor.Counts(0, 0, 0), monitor.end());
            assertEquals(2, monitor.afkSeen());
        }
    }

    private static Trial trial(int round, double... gaps) {
        return new Trial(round, true, 10, 10, 10, 10, -1, -1, -1, 0, gaps, new AlertMonitor.Counts(-1, -1, -1), -1);
    }

    private static TierMetrics sample(double tps, double mspt) {
        return sample(tps, mspt, trial(1));
    }

    private static TierMetrics sample(double tps, double mspt, Trial trial) {
        return new TierMetrics(new StressBenchConfig(), 1, 10, 10, 0, "explore",
            5, (int) (5 * tps), tps, tps, new double[]{mspt, mspt, mspt}, trial,
            100, 100, 0, 20, 30, 4, 12, 2,
            512, 768, 2048, 0, 0, 20, 25, 30, 35);
    }
}
