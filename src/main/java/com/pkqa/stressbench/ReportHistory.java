package com.pkqa.stressbench;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Sandboxed report storage, versioned JSON sidecar writer/reader, legacy 1.0.x/1.1.x report loader,
 * history listing, and tier-matched comparison engine.
 */
final class ReportHistory {
    static final String SCHEMA_VERSION = "1.2.0";
    private static final Pattern RUN_ID_PATTERN = Pattern.compile("^[0-9]{8}_[0-9]{6}(?:_[0-9]{3})?$");
    private static final Pattern FILE_PREFIX_SUFFIX = Pattern.compile(
        "^(?:stress_(?:report|results|meta)_)?([0-9]{8}_[0-9]{6}(?:_[0-9]{3})?)(?:\\.(?:md|csv|html|json))?$"
    );

    record RoundRow(
        int tierIndex,
        int targetBots,
        int activeBots,
        int realPlayers,
        String mode,
        double durationSec,
        int sampleTicks,
        double tpsAvg,
        double tpsMin5s,
        double msptAvg,
        double msptP50,
        double msptP95,
        double msptP99,
        double msptMax,
        double over50Pct,
        int chunksTotalAvg,
        int chunksDelta,
        long heapUsedPeakMB,
        double heapPeakPct,
        long gcCount,
        long gcTimeMs,
        double procCpuAvgPct,
        String gradeLabel,
        int round,
        int plannedRounds,
        boolean complete,
        int minimumBots,
        int walkers,
        int moved,
        String issues
    ) {
        String localizedGrade(StressBenchI18n.Lang lang) {
            if (!complete) return StressBenchI18n.t(lang, "grade.incomplete");
            for (var grade : TierMetrics.Grade.values()) {
                if (grade.label.equals(gradeLabel)) return grade.localized(lang);
            }
            return gradeLabel;
        }
    }

    record PrepRow(int target, int added, double seconds, double longestStepMs, boolean complete) {}

    record RunRecord(
        String runId,
        String runName,
        String generatedAt,
        String stressBenchVersion,
        String loaderVersion,
        String bedsheetVersion,
        String modpackId,
        String scenario,
        String mapStatus,
        Integer startBots,
        Integer stepBots,
        Integer maxBots,
        Integer holdSec,
        Integer warmupSec,
        Integer samplesPerTier,
        Integer viewDistance,
        Integer simDistance,
        Integer preloadConcurrency,
        Double targetTickRateMin,
        Double targetTickRateMax,
        String stopReason,
        String stopKind,
        String maxHeapText,
        boolean hasSidecar,
        boolean hasHtml,
        List<RoundRow> rounds,
        List<PrepRow> preparations
    ) {
        String displayTitle() {
            return (runName != null && !runName.isBlank()) ? (runId + " (" + runName + ")") : runId;
        }
    }

    record TierDelta(
        int targetBots,
        int baseRounds,
        int targetRounds,
        double baseTps,
        double targetTps,
        double baseMin5sTps,
        double targetMin5sTps,
        double baseMsptAvg,
        double targetMsptAvg,
        double baseMsptP95,
        double targetMsptP95,
        double baseMsptMax,
        double targetMsptMax,
        double baseOver50Pct,
        double targetOver50Pct,
        Double basePrepSec,
        Double targetPrepSec,
        String baseGrade,
        String targetGrade
    ) {}

    record ComparisonResult(
        RunRecord base,
        RunRecord candidate,
        boolean scenarioComparable,
        List<String> configDiffs,
        List<String> unknownFields,
        List<TierDelta> matchedTiers,
        List<String> skippedTierNotes,
        List<String> qualityCaveats
    ) {}

    private ReportHistory() {}

    /**
     * Strictly validates and extracts a canonical runId, rejecting any path traversal or unsafe path characters.
     */
    static String sanitizeRunId(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 80) return null;
        if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..") || trimmed.contains(":") || trimmed.indexOf('\0') >= 0) {
            return null;
        }
        Matcher m = FILE_PREFIX_SUFFIX.matcher(trimmed);
        if (!m.matches()) return null;
        String id = m.group(1);
        return RUN_ID_PATTERN.matcher(id).matches() ? id : null;
    }

    static Path resolveSafeFile(Path reportsDir, String fileName) throws IOException {
        if (fileName == null || fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
            throw new IOException("Unsafe report filename: " + fileName);
        }
        Path root = reportsDir.toAbsolutePath().normalize();
        Path resolved = root.resolve(fileName).normalize();
        if (!resolved.startsWith(root)) {
            throw new IOException("Path escapes reports directory: " + fileName);
        }
        if (Files.exists(resolved) && Files.isSymbolicLink(resolved)) {
            throw new IOException("Symlinks are not allowed in reports directory: " + fileName);
        }
        return resolved;
    }

    static List<String> listRunIds(Path reportsDir) {
        if (reportsDir == null || !Files.isDirectory(reportsDir)) return List.of();
        Set<String> ids = new TreeSet<>(Comparator.reverseOrder());
        try (Stream<Path> s = Files.list(reportsDir)) {
            s.filter(p -> Files.isRegularFile(p) && !Files.isSymbolicLink(p)).forEach(p -> {
                String id = sanitizeRunId(p.getFileName().toString());
                if (id != null) ids.add(id);
            });
        } catch (IOException ignored) {
        }
        return new ArrayList<>(ids);
    }

    static List<RunRecord> listRecent(Path reportsDir, int limit) {
        List<String> ids = listRunIds(reportsDir);
        int take = Math.max(0, Math.min(limit, ids.size()));
        List<RunRecord> out = new ArrayList<>(take);
        for (int i = 0; i < take; i++) {
            RunRecord rec = loadRun(reportsDir, ids.get(i));
            if (rec != null) out.add(rec);
        }
        return out;
    }

    static RunRecord loadRun(Path reportsDir, String rawId) {
        String id = sanitizeRunId(rawId);
        if (id == null || reportsDir == null || !Files.isDirectory(reportsDir)) return null;
        try {
            Path metaPath = resolveSafeFile(reportsDir, "stress_meta_" + id + ".json");
            Path csvPath = resolveSafeFile(reportsDir, "stress_results_" + id + ".csv");
            Path mdPath = resolveSafeFile(reportsDir, "stress_report_" + id + ".md");
            Path htmlPath = resolveSafeFile(reportsDir, "stress_report_" + id + ".html");
            boolean hasMeta = Files.isRegularFile(metaPath);
            boolean hasCsv = Files.isRegularFile(csvPath);
            boolean hasMd = Files.isRegularFile(mdPath);
            if (!hasMeta && !hasCsv && !hasMd) return null;

            List<RoundRow> rounds = hasCsv ? parseCsv(csvPath) : List.of();
            if (hasMeta) {
                return parseSidecar(id, metaPath, rounds, Files.isRegularFile(htmlPath));
            }
            return parseLegacyMarkdown(id, hasMd ? mdPath : null, rounds, Files.isRegularFile(htmlPath));
        } catch (Exception e) {
            return null;
        }
    }

    static void writeSidecar(
        Path metaPath,
        String runId,
        String generatedAt,
        StressBenchConfig cfg,
        TierMetrics.RunMetadata meta,
        TierMetrics.Verdict verdict,
        List<PlacementQueue.Stats> preparations,
        long maxHeapMB
    ) throws IOException {
        StringBuilder j = new StringBuilder(1024);
        j.append("{\n");
        j.append("  \"schemaVersion\": ").append(q(SCHEMA_VERSION)).append(",\n");
        j.append("  \"runId\": ").append(q(runId)).append(",\n");
        j.append("  \"runName\": ").append(q(meta.runName() != null ? meta.runName() : "")).append(",\n");
        j.append("  \"generatedAt\": ").append(q(generatedAt)).append(",\n");
        j.append("  \"language\": ").append(q(meta.language().code)).append(",\n");
        j.append("  \"stressBenchVersion\": ").append(q(meta.stressBenchVersion())).append(",\n");
        j.append("  \"minecraftVersion\": ").append(q(meta.minecraftVersion())).append(",\n");
        j.append("  \"loaderName\": ").append(q(meta.loaderName())).append(",\n");
        j.append("  \"loaderVersion\": ").append(q(meta.loaderVersion())).append(",\n");
        j.append("  \"bedsheetVersion\": ").append(q(meta.bedsheetVersion())).append(",\n");
        j.append("  \"modpackId\": ").append(q(meta.modpackId() != null ? meta.modpackId() : "")).append(",\n");
        j.append("  \"loadedModCount\": ").append(meta.loadedModCount()).append(",\n");
        j.append("  \"scenario\": ").append(q(meta.scenarioKey())).append(",\n");
        j.append("  \"manualModeOverride\": ").append(meta.manualModeOverride()).append(",\n");
        j.append("  \"ladderKind\": ").append(q(meta.ladderKind())).append(",\n");
        j.append("  \"mapStatusCode\": ").append(q(meta.mapStatusCode())).append(",\n");
        j.append("  \"mapStatus\": ").append(q(meta.mapStatus())).append(",\n");
        j.append("  \"startBots\": ").append(meta.startBots()).append(",\n");
        j.append("  \"stepBots\": ").append(meta.stepBots()).append(",\n");
        j.append("  \"maxBots\": ").append(meta.maxBots()).append(",\n");
        j.append("  \"holdSec\": ").append(meta.holdSec()).append(",\n");
        j.append("  \"warmupSec\": ").append(meta.warmupSec()).append(",\n");
        j.append("  \"samplesPerTier\": ").append(cfg.samplesPerTier).append(",\n");
        j.append("  \"viewDistance\": ").append(meta.viewDistance()).append(",\n");
        j.append("  \"simulationDistance\": ").append(meta.simDistance()).append(",\n");
        j.append("  \"preloadConcurrency\": ").append(cfg.preloadConcurrency).append(",\n");
        j.append("  \"preloadTimeoutSeconds\": ").append(cfg.preloadTimeoutSeconds).append(",\n");
        j.append("  \"targetTickRateStart\": ").append(String.format(Locale.ROOT, "%.2f", meta.targetTickRateStart())).append(",\n");
        j.append("  \"targetTickRateMin\": ").append(String.format(Locale.ROOT, "%.2f", meta.targetTickRateMin())).append(",\n");
        j.append("  \"targetTickRateMax\": ").append(String.format(Locale.ROOT, "%.2f", meta.targetTickRateMax())).append(",\n");
        j.append("  \"maxPlayers\": ").append(meta.maxPlayers()).append(",\n");
        j.append("  \"allowExceedMaxPlayers\": ").append(meta.allowExceedMaxPlayers()).append(",\n");
        j.append("  \"maxHeapMB\": ").append(maxHeapMB).append(",\n");
        j.append("  \"stopKind\": ").append(q(meta.stopKind())).append(",\n");
        j.append("  \"stopStage\": ").append(q(meta.stopStage())).append(",\n");
        j.append("  \"stopReason\": ").append(q(meta.stopReason())).append(",\n");
        j.append("  \"qualifiedOptimalBots\": ").append(verdict.optimalBots).append(",\n");
        j.append("  \"qualifiedAcceptableBots\": ").append(verdict.maxBots).append(",\n");
        j.append("  \"verifiedOptimalBots\": ").append(verdict.verifiedOptimalBots).append(",\n");
        j.append("  \"verifiedAcceptableBots\": ").append(verdict.verifiedMaxBots).append(",\n");
        j.append("  \"preparations\": [");
        for (int i = 0; i < preparations.size(); i++) {
            PlacementQueue.Stats p = preparations.get(i);
            if (i > 0) j.append(',');
            j.append(String.format(Locale.ROOT,
                "{\"target\":%d,\"added\":%d,\"seconds\":%.2f,\"longestStepMs\":%.2f,\"complete\":%s}",
                p.target(), p.added(), p.seconds(), p.longestStepMs(), p.complete()));
        }
        j.append("]\n}\n");
        Files.writeString(metaPath, j.toString(), StandardCharsets.UTF_8);
    }

    // Legacy Markdown lacks a machine-readable code. Ignore translated details such as route names.
    private static String mapKey(String code, String label) {
        if (code != null && !code.isBlank()) return code;
        if (label == null) return null;
        if (label.startsWith("聚集驻留测试") || label.startsWith("Clustered idle")) return "STEADY_CLUSTER";
        if (label.startsWith("稳态定居测试") || label.startsWith("Steady-state dispersed idle")) return "STEADY_IDLE";
        if (label.startsWith("空白新图") || label.startsWith("Fresh world")) return "FRESH";
        if (label.contains("旧图强制跑图") || label.startsWith("Dirty world confirmed")) return "DIRTY_CONFIRMED";
        return null;
    }

    private static RunRecord parseSidecar(String id, Path metaPath, List<RoundRow> rounds, boolean hasHtml) throws IOException {
        String raw = Files.readString(metaPath, StandardCharsets.UTF_8);
        String runName = jsonString(raw, "runName");
        String generatedAt = jsonString(raw, "generatedAt");
        String sbVer = jsonString(raw, "stressBenchVersion");
        String loaderVer = jsonString(raw, "loaderVersion");
        String bsVer = jsonString(raw, "bedsheetVersion");
        String modpackId = jsonString(raw, "modpackId");
        String scenario = jsonString(raw, "scenario");
        String mapStatus = mapKey(jsonString(raw, "mapStatusCode"), jsonString(raw, "mapStatus"));
        Integer startBots = jsonInt(raw, "startBots");
        Integer stepBots = jsonInt(raw, "stepBots");
        Integer maxBots = jsonInt(raw, "maxBots");
        Integer holdSec = jsonInt(raw, "holdSec");
        Integer warmupSec = jsonInt(raw, "warmupSec");
        Integer samplesPerTier = jsonInt(raw, "samplesPerTier");
        Integer vd = jsonInt(raw, "viewDistance");
        Integer sd = jsonInt(raw, "simulationDistance");
        Integer preload = jsonInt(raw, "preloadConcurrency");
        Double rateMin = jsonDouble(raw, "targetTickRateMin");
        Double rateMax = jsonDouble(raw, "targetTickRateMax");
        String stopReason = jsonString(raw, "stopReason");
        String stopKind = jsonString(raw, "stopKind");
        Integer maxHeap = jsonInt(raw, "maxHeapMB");
        List<PrepRow> preps = parseSidecarPreps(raw);

        return new RunRecord(
            id, emptyToNull(runName), emptyToNull(generatedAt),
            emptyToNull(sbVer), emptyToNull(loaderVer), emptyToNull(bsVer), emptyToNull(modpackId),
            emptyToNull(scenario), emptyToNull(mapStatus),
            startBots, stepBots, maxBots, holdSec, warmupSec, samplesPerTier,
            vd, sd, preload, rateMin, rateMax,
            emptyToNull(stopReason), emptyToNull(stopKind),
            maxHeap != null ? (maxHeap + " MB") : null,
            true, hasHtml, rounds, preps
        );
    }

    private static RunRecord parseLegacyMarkdown(String id, Path mdPath, List<RoundRow> rounds, boolean hasHtml) throws IOException {
        String generatedAt = null, scenario = null, mapStatus = null, stopReason = null, maxHeap = null;
        Integer startBots = null, stepBots = null, maxBots = null, holdSec = null, warmupSec = null;
        Integer vd = null, sd = null;
        List<PrepRow> preps = new ArrayList<>();

        if (mdPath != null && Files.isRegularFile(mdPath)) {
            List<String> lines = Files.readAllLines(mdPath, StandardCharsets.UTF_8);
            boolean inPrepTable = false;
            for (String line : lines) {
                if (line.startsWith("- 生成时间：")) generatedAt = line.substring("- 生成时间：".length()).trim();
                else if (line.startsWith("- 结束原因：")) stopReason = line.substring("- 结束原因：".length()).trim();
                else if (line.startsWith("- 地图状态：")) mapStatus = line.substring("- 地图状态：".length()).trim();
                else if (line.startsWith("- 测试模式：")) {
                    Matcher m = Pattern.compile("\\((explore|idle|cluster|mixed)\\)").matcher(line);
                    if (m.find()) scenario = m.group(1);
                } else if (line.startsWith("- 阶梯参数：")) {
                    startBots = matchInt(line, "起始\\s*`(\\d+)`");
                    stepBots = matchInt(line, "步进\\s*`(\\d+)`");
                    maxBots = matchInt(line, "上限\\s*`(\\d+)`");
                    warmupSec = matchInt(line, "预热\\s*`(\\d+)s`");
                    holdSec = matchInt(line, "采样\\s*`(\\d+)s`");
                } else if (line.startsWith("- 服务端视距：")) {
                    vd = matchInt(line, "view-distance=(\\d+)");
                    sd = matchInt(line, "simulation-distance=(\\d+)");
                } else if (line.startsWith("- 运行环境：")) {
                    Matcher hm = Pattern.compile("最大堆内存：`([^`]+)`").matcher(line);
                    if (hm.find()) maxHeap = hm.group(1);
                } else if (line.startsWith("## 四、假人准备阶段") || line.startsWith("## 五、假人准备阶段")) {
                    inPrepTable = true;
                } else if (inPrepTable && line.startsWith("## ")) {
                    inPrepTable = false;
                } else if (inPrepTable && line.startsWith("|")) {
                    String[] cols = line.split("\\|");
                    if (cols.length >= 6) {
                        Integer target = tryInt(cols[1].trim());
                        Integer added = tryInt(cols[2].trim());
                        Double sec = tryDouble(cols[3].trim());
                        Double step = tryDouble(cols[4].trim());
                        String st = cols[5].trim();
                        if (target != null && added != null && sec != null && step != null) {
                            boolean ok = st.contains("完成") || st.equalsIgnoreCase("completed");
                            preps.add(new PrepRow(target, added, sec, step, ok));
                        }
                    }
                }
            }
        }
        if (scenario == null && !rounds.isEmpty()) scenario = rounds.getFirst().mode();
        Integer samplesPerTier = rounds.isEmpty() ? null : rounds.getFirst().plannedRounds();

        return new RunRecord(
            id, null, generatedAt,
            null, null, null, null, // StressBench version, loader, bedsheet, modpack unknown in legacy reports!
            scenario, mapKey(null, mapStatus),
            startBots, stepBots, maxBots, holdSec, warmupSec, samplesPerTier,
            vd, sd, null, null, null, // preloadConcurrency & targetTickRate unknown in legacy reports!
            stopReason, null, maxHeap,
            false, hasHtml, rounds, preps
        );
    }

    private static List<RoundRow> parseCsv(Path csvPath) throws IOException {
        List<String> lines = Files.readAllLines(csvPath, StandardCharsets.UTF_8);
        if (lines.size() <= 1) return List.of();
        String headerLine = lines.get(0);
        if (!headerLine.isEmpty() && headerLine.charAt(0) == '\uFEFF') {
            headerLine = headerLine.substring(1);
        }
        String[] headers = headerLine.split(",", -1);
        Map<String, Integer> idx = new HashMap<>();
        for (int i = 0; i < headers.length; i++) idx.put(headers[i].trim(), i);

        List<RoundRow> rows = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) continue;
            String[] c = line.split(",", -1);
            int tierIndex = csvInt(c, idx, "档位序号", i);
            int targetBots = csvInt(c, idx, "目标假人数", 0);
            int activeBots = csvInt(c, idx, "实际假人数", targetBots);
            int realPlayers = csvInt(c, idx, idx.containsKey("真人在线峰值") ? "真人在线峰值" : "在线真人数", 0);
            String mode = csvStr(c, idx, "测试模式", "");
            double dur = csvDouble(c, idx, "采样秒数", 0.0);
            int ticks = csvInt(c, idx, "采样Tick数", 0);
            double tpsAvg = csvDouble(c, idx, "平均TPS", Double.NaN);
            double tpsMin5s = csvDouble(c, idx, "最低5秒TPS", Double.NaN);
            double msptAvg = csvDouble(c, idx, "MSPT均值(ms)", Double.NaN);
            double msptP50 = csvDouble(c, idx, "MSPT_P50(ms)", Double.NaN);
            double msptP95 = csvDouble(c, idx, "MSPT_P95(ms)", Double.NaN);
            double msptP99 = csvDouble(c, idx, "MSPT_P99(ms)", Double.NaN);
            double msptMax = csvDouble(c, idx, "MSPT峰值(ms)", Double.NaN);
            double over50 = csvDouble(c, idx, "超50ms卡顿帧占比(%)", 0.0);
            int chunksAvg = csvInt(c, idx, "总加载区块均值", 0);
            int chunksDelta = csvInt(c, idx, idx.containsKey("本轮区块净增") ? "本轮区块净增" : "本档区块净增", 0);
            long heapPeak = (long) csvDouble(c, idx, "堆内存峰值(MB)", 0);
            double heapPct = csvDouble(c, idx, "堆峰值占比(%)", 0.0);
            long gcCount = (long) csvDouble(c, idx, "GC次数", 0);
            long gcTime = (long) csvDouble(c, idx, idx.containsKey("GC累计耗时(ms)") ? "GC累计耗时(ms)" : "GC总停顿(ms)", 0);
            double procCpu = csvDouble(c, idx, "进程CPU均值(%)", 0.0);
            String grade = csvStr(c, idx, idx.containsKey("本轮评级") ? "本轮评级" : "档位评级", "");
            int round = csvInt(c, idx, "轮次", 1);
            int plannedRounds = csvInt(c, idx, "计划轮数", 1);
            boolean complete = idx.containsKey("完整采样") ? "true".equalsIgnoreCase(csvStr(c, idx, "完整采样", "true")) : true;
            int minBots = csvInt(c, idx, "最低假人数", activeBots);
            int walkers = csvInt(c, idx, "步行假人数", 0);
            int moved = csvInt(c, idx, "位移达标人数", 0);
            String issues = csvStr(c, idx, "异常", "未观察到异常");

            rows.add(new RoundRow(
                tierIndex, targetBots, activeBots, realPlayers, mode, dur, ticks,
                tpsAvg, tpsMin5s, msptAvg, msptP50, msptP95, msptP99, msptMax, over50,
                chunksAvg, chunksDelta, heapPeak, heapPct, gcCount, gcTime, procCpu,
                grade, round, plannedRounds, complete, minBots, walkers, moved, issues
            ));
        }
        return rows;
    }

    static ComparisonResult compare(RunRecord base, RunRecord cand, StressBenchI18n.Lang lang) {
        boolean en = lang.isEnglish();
        String unk = en ? "Unknown" : "未知";
        List<String> diffs = new ArrayList<>();
        List<String> unknowns = new ArrayList<>();
        List<String> caveats = new ArrayList<>();

        compareField(diffs, unknowns, en ? "StressBench Version" : "StressBench 版本", base.stressBenchVersion(), cand.stressBenchVersion(), unk);
        compareField(diffs, unknowns, en ? "Loader Version" : "加载器版本", base.loaderVersion(), cand.loaderVersion(), unk);
        compareField(diffs, unknowns, en ? "Modpack ID" : "整合包标识", base.modpackId(), cand.modpackId(), unk);
        compareField(diffs, unknowns, en ? "Scenario" : "测试场景", base.scenario(), cand.scenario(), unk);
        compareField(diffs, unknowns, en ? "Map Status" : "地图状态", base.mapStatus(), cand.mapStatus(), unk);
        compareField(diffs, unknowns, "view-distance", str(base.viewDistance()), str(cand.viewDistance()), unk);
        compareField(diffs, unknowns, "simulation-distance", str(base.simDistance()), str(cand.simDistance()), unk);
        compareField(diffs, unknowns, "preload_concurrency", str(base.preloadConcurrency()), str(cand.preloadConcurrency()), unk);
        compareField(diffs, unknowns, en ? "Target Tick Rate" : "目标 Tick 速率",
            rateText(base.targetTickRateMin(), base.targetTickRateMax()),
            rateText(cand.targetTickRateMin(), cand.targetTickRateMax()), unk);
        compareField(diffs, unknowns, en ? "Hold / Warmup (s)" : "采样 / 预热 (s)",
            pairStr(base.holdSec(), base.warmupSec()), pairStr(cand.holdSec(), cand.warmupSec()), unk);
        compareField(diffs, unknowns, en ? "Rounds per Tier" : "每档轮数", str(base.samplesPerTier()), str(cand.samplesPerTier()), unk);
        compareField(diffs, unknowns, en ? "Max Heap" : "最大堆内存", base.maxHeapText(), cand.maxHeapText(), unk);

        boolean scenarioComparable = base.scenario() != null && base.scenario().equalsIgnoreCase(cand.scenario());
        if (!scenarioComparable) {
            caveats.add(en
                ? "Scenarios differ (" + orUnk(base.scenario(), unk) + " vs " + orUnk(cand.scenario(), unk) + "); tier deltas are NOT comparable across different workload models."
                : "两次测试场景不同（" + orUnk(base.scenario(), unk) + " vs " + orUnk(cand.scenario(), unk) + "），负载模型不一致，不可据此判定优化有效。");
        }
        if (base.mapStatus() != null && cand.mapStatus() != null && !base.mapStatus().equals(cand.mapStatus())) {
            caveats.add(en
                ? "Map states differ; chunk generation overhead may not be comparable."
                : "两次测试的地图状态不同，区块生成负担不对等，差值仅供参考。");
        }

        // Group complete rounds by targetBots
        Map<Integer, List<RoundRow>> baseComplete = groupCompleteByBots(base);
        Map<Integer, List<RoundRow>> candComplete = groupCompleteByBots(cand);
        Map<Integer, PrepRow> basePrep = indexPreps(base.preparations());
        Map<Integer, PrepRow> candPrep = indexPreps(cand.preparations());

        Set<Integer> allTiers = new TreeSet<>();
        for (RoundRow r : base.rounds()) allTiers.add(r.targetBots());
        for (RoundRow r : cand.rounds()) allTiers.add(r.targetBots());
        for (PrepRow p : base.preparations()) allTiers.add(p.target());
        for (PrepRow p : cand.preparations()) allTiers.add(p.target());

        List<TierDelta> matched = new ArrayList<>();
        List<String> skipped = new ArrayList<>();

        for (int bots : allTiers) {
            List<RoundRow> bList = baseComplete.get(bots);
            List<RoundRow> cList = candComplete.get(bots);
            boolean bOk = bList != null && !bList.isEmpty();
            boolean cOk = cList != null && !cList.isEmpty();

            if (scenarioComparable && bOk && cOk) {
                PrepRow bp = basePrep.get(bots);
                PrepRow cp = candPrep.get(bots);
                matched.add(new TierDelta(
                    bots, bList.size(), cList.size(),
                    avg(bList, RoundRow::tpsAvg), avg(cList, RoundRow::tpsAvg),
                    minFinite(bList, RoundRow::tpsMin5s), minFinite(cList, RoundRow::tpsMin5s),
                    avg(bList, RoundRow::msptAvg), avg(cList, RoundRow::msptAvg),
                    max(bList, RoundRow::msptP95), max(cList, RoundRow::msptP95),
                    max(bList, RoundRow::msptMax), max(cList, RoundRow::msptMax),
                    max(bList, RoundRow::over50Pct), max(cList, RoundRow::over50Pct),
                    (bp != null && bp.complete()) ? bp.seconds() : null,
                    (cp != null && cp.complete()) ? cp.seconds() : null,
                    bList.getLast().localizedGrade(lang), cList.getLast().localizedGrade(lang)
                ));
            } else {
                String bNote = describeTierState(bots, bOk, base, bpOrNull(basePrep, bots), en);
                String cNote = describeTierState(bots, cOk, cand, bpOrNull(candPrep, bots), en);
                skipped.add(en
                    ? String.format(Locale.ROOT, "%d bots: skipped (no zero-fill) — Base: %s | Candidate: %s", bots, bNote, cNote)
                    : String.format(Locale.ROOT, "%d 假人档：未纳入差值对比（不补零）— 基准: %s | 对比: %s", bots, bNote, cNote));
            }
        }

        // Statistical & methodological quality caveats
        boolean lowRepeats = matched.stream().anyMatch(d -> d.baseRounds() < 3 || d.targetRounds() < 3);
        boolean shortHold = base.rounds().stream().anyMatch(r -> r.durationSec() < 30.0)
            || cand.rounds().stream().anyMatch(r -> r.durationSec() < 30.0);
        boolean contaminated = base.rounds().stream().anyMatch(r -> r.realPlayers() > 0 || !isCleanIssues(r.issues()))
            || cand.rounds().stream().anyMatch(r -> r.realPlayers() > 0 || !isCleanIssues(r.issues()));

        if (matched.isEmpty()) {
            caveats.add(en
                ? "No comparable complete tiers exist between these two runs."
                : "两次运行之间没有同时完成完整采样的可比档位。");
        }
        if (lowRepeats) {
            caveats.add(en
                ? "Low repeat count (<3 rounds per tier): single-round differences cannot prove one configuration or concurrency is superior. Retest on identical seeds with samples_per_tier >= 3."
                : "重复轮次不足（含单轮或少于 3 轮）：单轮结果受世界生成与 GC 波动影响较大，不能证明哪种配置或并发更优；请固定同一种子新图并设置 samples_per_tier >= 3 复测。");
        }
        if (shortHold) {
            caveats.add(en
                ? "Includes short sampling windows (<30s); extend hold_seconds >= 30–45s before concluding."
                : "包含短测档位（单轮不足 30 秒），建议将采样时长提高到 30–45 秒后复核。");
        }
        if (contaminated) {
            caveats.add(en
                ? "One or both runs recorded interference (real players, alerts, or shortfall); verify conditions before concluding."
                : "至少一次测试存在干扰记录（真人在线、告警或人数不足等），请排查干扰后复测。");
        }
        if (!unknowns.isEmpty()) {
            caveats.add(en
                ? "Legacy report metadata is incomplete (marked Unknown above); verify whether unlisted settings (e.g. preload_concurrency, mod list, tick rate) also changed."
                : "包含未记录完整元数据的旧版报告（已标为「未知」），请自行核对并发数、模组列表与目标 Tick 速率等未记录项是否一致。");
        }

        return new ComparisonResult(base, cand, scenarioComparable, diffs, unknowns, matched, skipped, caveats);
    }

    static List<String> formatComparisonLines(ComparisonResult res, StressBenchI18n.Lang lang) {
        boolean en = lang.isEnglish();
        List<String> out = new ArrayList<>();
        out.add(en
            ? "§6========== StressBench Run Comparison =========="
            : "§6========== StressBench 历史测试同档对比 ==========");
        out.add(String.format(Locale.ROOT, en
            ? "§fBase (A): §b%s §7[%s] | §fCandidate (B): §e%s §7[%s]"
            : "§f基准 (A): §b%s §7[%s] | §f对比 (B): §e%s §7[%s]",
            res.base().displayTitle(), orUnk(res.base().generatedAt(), "?"),
            res.candidate().displayTitle(), orUnk(res.candidate().generatedAt(), "?")));

        if (!res.configDiffs().isEmpty()) {
            out.add(en ? "§eObserved Config / Env Differences:" : "§e观测到的配置/环境变化:");
            for (String d : res.configDiffs()) out.add("§7  - " + d);
        } else {
            out.add(en ? "§aNo differences detected among recorded environment fields." : "§a已记录的环境与配置参数未见差异。");
        }
        if (!res.unknownFields().isEmpty()) {
            out.add((en ? "§7Unrecorded / Unknown fields: " : "§7未记录（未知）字段: ")
                + String.join(en ? ", " : "、", res.unknownFields()));
        }

        if (!res.matchedTiers().isEmpty()) {
            out.add(en ? "§aMatched Complete Tiers (B - A):" : "§a同人数完整档位差值（B - A）:");
            for (TierDelta d : res.matchedTiers()) {
                out.add(String.format(Locale.ROOT, en
                    ? "§f  [%d bots] rounds %d vs %d | TPS: %.2f -> %.2f (%+.2f) | Min5s: %s -> %s (%s) | MSPT Avg: %.2f -> %.2f (%+.2fms) | P95: %.2f -> %.2f (%+.2fms) | Max: %.2f -> %.2f (%+.2fms) | >50ms: %.1f%% -> %.1f%% (%+.1f%%)"
                    : "§f  [%d 假人] 轮数 %d vs %d | TPS: %.2f → %.2f (%+.2f) | 低5s: %s → %s (%s) | MSPT均: %.2f → %.2f (%+.2fms) | P95: %.2f → %.2f (%+.2fms) | 峰: %.2f → %.2f (%+.2fms) | 超50ms: %.1f%% → %.1f%% (%+.1f%%)",
                    d.targetBots(), d.baseRounds(), d.targetRounds(),
                    d.baseTps(), d.targetTps(), d.targetTps() - d.baseTps(),
                    TierMetrics.number(d.baseMin5sTps()), TierMetrics.number(d.targetMin5sTps()),
                    deltaText(d.baseMin5sTps(), d.targetMin5sTps()),
                    d.baseMsptAvg(), d.targetMsptAvg(), d.targetMsptAvg() - d.baseMsptAvg(),
                    d.baseMsptP95(), d.targetMsptP95(), d.targetMsptP95() - d.baseMsptP95(),
                    d.baseMsptMax(), d.targetMsptMax(), d.targetMsptMax() - d.baseMsptMax(),
                    d.baseOver50Pct(), d.targetOver50Pct(), d.targetOver50Pct() - d.baseOver50Pct()));
                if (d.basePrepSec() != null && d.targetPrepSec() != null) {
                    out.add(String.format(Locale.ROOT, en
                        ? "§7    Prep time: %.2fs -> %.2fs (%+.2fs) | Grade: %s -> %s"
                        : "§7    准备耗时: %.2fs → %.2fs (%+.2fs) | 评级: %s → %s",
                        d.basePrepSec(), d.targetPrepSec(), d.targetPrepSec() - d.basePrepSec(),
                        d.baseGrade(), d.targetGrade()));
                }
            }
        }
        if (!res.skippedTierNotes().isEmpty()) {
            out.add(en ? "§eUntested / Interrupted Tiers (Excluded, Never Zero-Filled):" : "§e未测或中断档位（已跳过，不补零）:");
            for (String s : res.skippedTierNotes()) out.add("§7  - " + s);
        }
        if (!res.qualityCaveats().isEmpty()) {
            out.add(en ? "§cValidity & Conclusion Limits:" : "§c结论边界与样本质量提示:");
            for (String c : res.qualityCaveats()) out.add("§e  ! " + c);
        }
        out.add("§6================================================");
        return out;
    }

    private static String describeTierState(int bots, boolean hasComplete, RunRecord run, PrepRow prep, boolean en) {
        if (hasComplete) return en ? "complete sample available" : "已完成采样";
        var rows = run.rounds().stream().filter(r -> r.targetBots() == bots).toList();
        if (!rows.isEmpty()) {
            int planned = plannedRounds(run, rows);
            long completed = rows.stream().filter(RoundRow::complete).count();
            return String.format(Locale.ROOT, en ? "incomplete or invalid tier (%d/%d rounds complete)"
                    : "档位不完整或无效（完成 %d/%d 轮）", completed, planned);
        }
        if (prep != null && !prep.complete()) {
            return en
                ? String.format(Locale.ROOT, "interrupted during preparation (%d/%d bots, %.2fs)", prep.added(), prep.target(), prep.seconds())
                : String.format(Locale.ROOT, "准备阶段中断（新增 %d/%d 人，耗时 %.2fs）", prep.added(), prep.target(), prep.seconds());
        }
        return en ? "not reached / untested" : "未测到该档";
    }

    private static PrepRow bpOrNull(Map<Integer, PrepRow> map, int bots) {
        return map.get(bots);
    }

    private static int plannedRounds(RunRecord run, List<RoundRow> rows) {
        return run.samplesPerTier() == null ? rows.getFirst().plannedRounds() : run.samplesPerTier();
    }

    private static boolean completeTier(RunRecord run, List<RoundRow> rows) {
        int planned = plannedRounds(run, rows);
        if (rows.size() != planned) return false;
        for (int i = 0; i < planned; i++) {
            RoundRow r = rows.get(i);
            if (!r.complete() || r.sampleTicks() <= 0 || r.tierIndex() != rows.getFirst().tierIndex()
                    || r.plannedRounds() != planned || r.round() != i + 1
                    || r.activeBots() != r.targetBots() || r.minimumBots() != r.targetBots()
                    || (r.walkers() > 0 && r.moved() == 0)) return false;
        }
        return true;
    }

    private static Map<Integer, List<RoundRow>> groupCompleteByBots(RunRecord run) {
        Map<Integer, List<RoundRow>> map = new LinkedHashMap<>();
        for (RoundRow r : run.rounds()) {
            map.computeIfAbsent(r.targetBots(), k -> new ArrayList<>()).add(r);
        }
        // Never select just the successful rows of a partially completed tier.
        map.values().removeIf(rows -> !completeTier(run, rows));
        return map;
    }

    private static Map<Integer, PrepRow> indexPreps(List<PrepRow> preps) {
        Map<Integer, PrepRow> map = new LinkedHashMap<>();
        for (PrepRow p : preps) map.put(p.target(), p);
        return map;
    }

    private static double avg(List<RoundRow> list, java.util.function.ToDoubleFunction<RoundRow> fn) {
        return list.stream().mapToDouble(fn).average().orElse(Double.NaN);
    }

    private static double max(List<RoundRow> list, java.util.function.ToDoubleFunction<RoundRow> fn) {
        return list.stream().mapToDouble(fn).max().orElse(Double.NaN);
    }

    private static double minFinite(List<RoundRow> list, java.util.function.ToDoubleFunction<RoundRow> fn) {
        double best = Double.NaN;
        for (RoundRow r : list) {
            double v = fn.applyAsDouble(r);
            if (Double.isFinite(v)) best = Double.isNaN(best) ? v : Math.min(best, v);
        }
        return best;
    }

    private static String deltaText(double a, double b) {
        if (!Double.isFinite(a) || !Double.isFinite(b)) return "NA";
        return String.format(Locale.ROOT, "%+.2f", b - a);
    }

    private static boolean isCleanIssues(String s) {
        return s == null || s.isBlank() || s.equals("未观察到异常") || s.equalsIgnoreCase("None observed");
    }

    private static void compareField(List<String> diffs, List<String> unknowns, String name, String a, String b, String unk) {
        boolean aUnk = (a == null || a.isBlank());
        boolean bUnk = (b == null || b.isBlank());
        if (aUnk && bUnk) {
            unknowns.add(name + "=" + unk);
            return;
        }
        String sa = aUnk ? unk : a;
        String sb = bUnk ? unk : b;
        if (!sa.equals(sb)) {
            diffs.add(name + ": " + sa + " → " + sb);
        }
    }

    private static String rateText(Double min, Double max) {
        if (min == null || max == null) return null;
        if (Math.abs(max - min) < 0.05) return String.format(Locale.ROOT, "%.1f TPS", min);
        return String.format(Locale.ROOT, "%.1f–%.1f TPS", min, max);
    }

    private static String str(Integer v) { return v == null ? null : v.toString(); }
    private static String pairStr(Integer a, Integer b) { return (a == null || b == null) ? null : (a + "s / " + b + "s"); }
    private static String orUnk(String s, String unk) { return (s == null || s.isBlank()) ? unk : s; }
    private static String emptyToNull(String s) { return (s == null || s.isBlank()) ? null : s; }

    private static String csvStr(String[] c, Map<String, Integer> idx, String key, String def) {
        Integer i = idx.get(key);
        if (i == null || i < 0 || i >= c.length) return def;
        return c[i].trim();
    }

    private static int csvInt(String[] c, Map<String, Integer> idx, String key, int def) {
        Integer parsed = tryInt(csvStr(c, idx, key, ""));
        return parsed != null ? parsed : def;
    }

    private static double csvDouble(String[] c, Map<String, Integer> idx, String key, double def) {
        Double parsed = tryDouble(csvStr(c, idx, key, ""));
        return parsed != null ? parsed : def;
    }

    private static Integer matchInt(String line, String regex) {
        Matcher m = Pattern.compile(regex).matcher(line);
        return m.find() ? tryInt(m.group(1)) : null;
    }

    private static Integer tryInt(String s) {
        if (s == null || s.isBlank() || s.equalsIgnoreCase("NA")) return null;
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return null; }
    }

    private static Double tryDouble(String s) {
        if (s == null || s.isBlank() || s.equalsIgnoreCase("NA")) return null;
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return null; }
    }

    private static String q(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String jsonString(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        if (!m.find()) return null;
        String raw = m.group(1);
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char n = raw.charAt(++i);
                switch (n) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (i + 4 < raw.length()) {
                            out.append((char) Integer.parseInt(raw.substring(i + 1, i + 5), 16));
                            i += 4;
                        }
                    }
                    default -> out.append(n);
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static Integer jsonInt(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?\\d+)").matcher(json);
        return m.find() ? tryInt(m.group(1)) : null;
    }

    private static Double jsonDouble(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").matcher(json);
        return m.find() ? tryDouble(m.group(1)) : null;
    }

    private static List<PrepRow> parseSidecarPreps(String json) {
        List<PrepRow> out = new ArrayList<>();
        Matcher arr = Pattern.compile("\"preparations\"\\s*:\\s*\\[(.*?)\\]", Pattern.DOTALL).matcher(json);
        if (!arr.find()) return out;
        Matcher obj = Pattern.compile("\\{([^}]+)\\}").matcher(arr.group(1));
        while (obj.find()) {
            String item = obj.group(1);
            Integer target = jsonInt(item, "target");
            Integer added = jsonInt(item, "added");
            Double sec = jsonDouble(item, "seconds");
            Double step = jsonDouble(item, "longestStepMs");
            boolean ok = item.contains("\"complete\":true") || item.contains("\"complete\": true");
            if (target != null && added != null && sec != null && step != null) {
                out.add(new PrepRow(target, added, sec, step, ok));
            }
        }
        return out;
    }
}
