package com.pkqa.stressbench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class Acceptance121Test {
    @TempDir Path home;

    @Test void fastTicksKeepTheWholeFiveSecondWindowAndExpire() {
        LiveTickTracker tracker = new LiveTickTracker();
        for (int i = 0; i <= 1200; i++) tracker.record(i * 5_000_000L, 2.0);
        var s = tracker.snapshot(6_000_000_000L, 200);
        assertEquals(1000, s.tickCount());
        assertEquals(200, s.tps(), 0.001);
        assertEquals(2.0, s.avgMspt(), 0.001);
        for (int i = 1; i <= 100; i++) tracker.record(6_000_000_000L + i * 50_000_000L, 3.0);
        assertEquals(20.0, tracker.snapshot(11_000_000_000L, 20).tps(), 0.001);
    }

    private Path reports() { return home.resolve("reports"); }

    private String makeReport() throws Exception {
        var engine = new StressBenchEngine();
        var server = new FakeServerHarness(home);
        engine.setSyncIoForTesting(true);
        try {
            var caller = server.consoleCaller();
            engine.setMode(caller, "cluster");
            engine.startCustomTest(caller, 1, 1, 1, 5, 3);
            server.runTicks(engine, 180, 3, 20);
        } finally {
            engine.onServerStopping(server);
        }
        return ReportHistory.listRunIds(reports()).getFirst();
    }

    @Test void unfinishedModernReportMustNotBecomeLegacy() throws Exception {
        String id = makeReport();
        Path meta = reports().resolve("stress_meta_" + id + ".json");
        Path tmp = reports().resolve("." + meta.getFileName() + ".tmp");
        Files.move(meta, tmp);
        assertFalse(ReportHistory.inspectRun(reports(), id).isValid());
        assertTrue(ReportHistory.listRecent(reports(), 2).isEmpty());
        Files.delete(tmp);
        assertFalse(ReportHistory.inspectRun(reports(), id).isValid());
    }

    @Test void malformedJsonWithBalancedBracesMustNotPass() throws Exception {
        String id = makeReport();
        Path meta = reports().resolve("stress_meta_" + id + ".json");
        Files.writeString(meta, Files.readString(meta).replace("\"scenario\":", "\"bad\":, \"scenario\":"));
        assertFalse(ReportHistory.inspectRun(reports(), id).isValid());
    }

    @Test void unbackedMetadataCannotClaimCapacity() throws Exception {
        String id = makeReport();
        Files.delete(reports().resolve("stress_results_" + id + ".csv"));
        assertFalse(ReportHistory.inspectRun(reports(), id).isValid());
    }

    @Test void longRunsWithInterferenceDoNotBlameShortDuration() throws Exception {
        var engine = new StressBenchEngine();
        var server = new FakeServerHarness(home);
        engine.setSyncIoForTesting(true);
        try {
            var caller = server.consoleCaller();
            engine.setMode(caller, "cluster");
            Files.writeString(server.configPath(), "samples_per_tier=3\n");
            server.externalFakes = 1;
            engine.startCustomTest(caller, 1, 1, 1, 30, 3);
            server.runTicks(engine, 2050, 3, 20);
        } finally {
            engine.onServerStopping(server);
        }
        String id = ReportHistory.listRunIds(reports()).getFirst();
        String md = Files.readString(reports().resolve("stress_report_" + id + ".md"));
        assertFalse(md.contains("未满3轮"));
        assertTrue(md.contains("干扰"));
    }

    @Test void impossibleWalkerCountsCannotEnterComparison() throws Exception {
        String id = makeReport();
        var original = ReportHistory.loadRun(reports(), id);
        Path csv = reports().resolve("stress_results_" + id + ".csv");
        var lines = Files.readAllLines(csv);
        var cells = lines.get(1).split(",", -1);
        var headers = Arrays.asList(lines.getFirst().split(","));
        cells[headers.indexOf("步行假人数")] = "1";
        cells[headers.indexOf("位移达标人数")] = "2";
        Files.write(csv,List.of(lines.getFirst(),String.join(",",cells)));
        var bad = ReportHistory.loadRun(reports(), id);
        assertTrue(bad.hasCorruptions());
        assertTrue(ReportHistory.compare(original, bad, StressBenchI18n.Lang.ZH_CN).matchedTiers().isEmpty());
    }
}
