package com.pkqa.stressbench;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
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
 * strict corruption & orphan-file detection, history listing, and tier-matched comparison engine.
 */
final class ReportHistory {
    private static final TypeAdapter<JsonElement> JSON = new Gson().getAdapter(JsonElement.class);
    static final String SCHEMA_VERSION = "1.2.1";
    private static final Pattern RUN_ID_PATTERN = Pattern.compile("^[0-9]{8}_[0-9]{6}(?:_[0-9]{3})?$");
    private static final Pattern FILE_PREFIX_SUFFIX = Pattern.compile(
        "^(?:stress_(?:report|results|meta)_)?([0-9]{8}_[0-9]{6}(?:_[0-9]{3})?)(?:\\.(?:md|csv|html|json))?$"
    );

    record CorruptionNote(String fileName, int targetBots, int rowNumber, String reasonZh, String reasonEn) {
        String format(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            String scope = targetBots > 0
                ? (en ? ("tier " + targetBots + "b row " + rowNumber) : (targetBots + "假人档第" + rowNumber + "行"))
                : (rowNumber > 0 ? (en ? ("row " + rowNumber) : ("第" + rowNumber + "行")) : (en ? "file" : "文件"));
            return fileName + " [" + scope + "]: " + (en ? reasonEn : reasonZh);
        }
    }

    record SkippedEntry(String runId, String reasonZh, String reasonEn, boolean orphanHtmlOnly) {
        String reason(StressBenchI18n.Lang lang) {
            return lang.isEnglish() ? reasonEn : reasonZh;
        }
    }

    record RunLoadResult(RunRecord record, String errorZh, String errorEn, boolean orphanHtmlOnly) {
        boolean isValid() { return record != null; }
        String error(StressBenchI18n.Lang lang) { return lang.isEnglish() ? errorEn : errorZh; }
    }

    record HistoryScan(List<RunRecord> validRuns, List<SkippedEntry> skippedEntries) {}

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
            if ("调速实验".equals(gradeLabel) || "Speed-Adjusted".equalsIgnoreCase(gradeLabel)) {
                return StressBenchI18n.t(lang, "grade.speed_adjusted");
            }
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
        List<PrepRow> preparations,
        Integer qualifiedOptimalBots,
        Integer qualifiedAcceptableBots,
        Integer verifiedOptimalBots,
        Integer verifiedAcceptableBots,
        Boolean speedAdjustedFlag,
        List<CorruptionNote> corruptions,
        Set<Integer> corruptedTiers,
        TierMetrics.EmergencySnapshot emergencyTrigger
    ) {
        RunRecord(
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
            List<PrepRow> preparations,
            Integer qualifiedOptimalBots,
            Integer qualifiedAcceptableBots,
            Integer verifiedOptimalBots,
            Integer verifiedAcceptableBots,
            Boolean speedAdjustedFlag,
            List<CorruptionNote> corruptions,
            Set<Integer> corruptedTiers
        ) {
            this(runId, runName, generatedAt, stressBenchVersion, loaderVersion, bedsheetVersion, modpackId,
                scenario, mapStatus, startBots, stepBots, maxBots, holdSec, warmupSec, samplesPerTier,
                viewDistance, simDistance, preloadConcurrency, targetTickRateMin, targetTickRateMax,
                stopReason, stopKind, maxHeapText, hasSidecar, hasHtml, rounds, preparations,
                qualifiedOptimalBots, qualifiedAcceptableBots, verifiedOptimalBots, verifiedAcceptableBots,
                speedAdjustedFlag, corruptions, corruptedTiers, null);
        }

        String displayTitle() {
            return (runName != null && !runName.isBlank()) ? (runId + " (" + runName + ")") : runId;
        }

        boolean speedAdjusted() {
            if (Boolean.TRUE.equals(speedAdjustedFlag)) return true;
            if (targetTickRateMin != null && Math.abs(targetTickRateMin - 20.0) > 0.05) return true;
            if (targetTickRateMax != null && Math.abs(targetTickRateMax - 20.0) > 0.05) return true;
            return false;
        }

        boolean hasCorruptions() {
            return corruptions != null && !corruptions.isEmpty();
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

    private record ParsedCsv(
        List<RoundRow> rows,
        List<CorruptionNote> corruptions,
        Set<Integer> corruptedTiers,
        boolean fatalFileCorruption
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

    static List<String> listCandidateRunIds(Path reportsDir) {
        if (reportsDir == null || !Files.isDirectory(reportsDir)) return List.of();
        Set<String> ids = new TreeSet<>(Comparator.reverseOrder());
        try (Stream<Path> s = Files.list(reportsDir)) {
            s.filter(p -> Files.isRegularFile(p) && !Files.isSymbolicLink(p)).forEach(p -> {
                String name = p.getFileName().toString();
                if (name.startsWith(".") || name.endsWith(".tmp")) return;
                String id = sanitizeRunId(name);
                if (id != null) ids.add(id);
            });
        } catch (IOException ignored) {
        }
        return new ArrayList<>(ids);
    }

    static List<String> listRunIds(Path reportsDir) {
        List<String> valid = new ArrayList<>();
        for (String id : listCandidateRunIds(reportsDir)) {
            if (inspectRun(reportsDir, id).isValid()) {
                valid.add(id);
            }
        }
        return valid;
    }

    static HistoryScan scanRecent(Path reportsDir, int limit) {
        int want = Math.max(0, limit);
        List<String> candidates = listCandidateRunIds(reportsDir);
        List<RunRecord> valid = new ArrayList<>(Math.min(want, candidates.size()));
        List<SkippedEntry> skipped = new ArrayList<>();
        for (String id : candidates) {
            if (valid.size() >= want) break;
            RunLoadResult res = inspectRun(reportsDir, id);
            if (res.isValid()) {
                valid.add(res.record());
            } else {
                skipped.add(new SkippedEntry(id, res.errorZh(), res.errorEn(), res.orphanHtmlOnly()));
            }
        }
        return new HistoryScan(valid, skipped);
    }

    static List<RunRecord> listRecent(Path reportsDir, int limit) {
        return scanRecent(reportsDir, limit).validRuns();
    }

    static RunRecord loadRun(Path reportsDir, String rawId) {
        return inspectRun(reportsDir, rawId).record();
    }

    static RunLoadResult inspectRun(Path reportsDir, String rawId) {
        String id = sanitizeRunId(rawId);
        if (id == null || reportsDir == null || !Files.isDirectory(reportsDir)) {
            return new RunLoadResult(null, "无效报告编号或目录不存在", "Invalid report ID or missing directory", false);
        }
        try {
            Path metaPath = resolveSafeFile(reportsDir, "stress_meta_" + id + ".json");
            Path csvPath = resolveSafeFile(reportsDir, "stress_results_" + id + ".csv");
            Path mdPath = resolveSafeFile(reportsDir, "stress_report_" + id + ".md");
            Path htmlPath = resolveSafeFile(reportsDir, "stress_report_" + id + ".html");
            boolean hasMeta = Files.isRegularFile(metaPath);
            boolean hasCsv = Files.isRegularFile(csvPath);
            boolean hasMd = Files.isRegularFile(mdPath);
            boolean hasHtml = Files.isRegularFile(htmlPath);

            if (!hasMeta && !hasCsv && !hasMd) {
                if (hasHtml) {
                    return new RunLoadResult(null,
                        "仅存在孤立 HTML 文件（缺少 JSON 元数据、CSV 与 Markdown）",
                        "Orphan HTML file only (missing JSON metadata, CSV, and Markdown)",
                        true);
                }
                return new RunLoadResult(null, "找不到该编号的报告文件", "Report files not found for ID", false);
            }

            if (hasMeta) {
                JsonObject rawMeta = readMetadata(Files.readString(metaPath, StandardCharsets.UTF_8), id);
                if (rawMeta == null) {
                    return new RunLoadResult(null,
                        "元数据 JSON 已截断或损坏（" + metaPath.getFileName() + "）",
                        "Metadata JSON is truncated or corrupted (" + metaPath.getFileName() + ")",
                        false);
                }
                if (!hasCsv) {
                    return new RunLoadResult(null, "缺少采样文件 " + csvPath.getFileName(),
                        "Missing sample file " + csvPath.getFileName(), false);
                }
                String metaScenario = emptyToNull(jsonString(rawMeta, "scenario"));
                ParsedCsv csv = parseCsv(csvPath, metaScenario);
                if (csv.fatalFileCorruption()) {
                    return new RunLoadResult(null,
                        "CSV 数据文件头损坏或不可读（" + csvPath.getFileName() + "）",
                        "CSV data file header is corrupted or unreadable (" + csvPath.getFileName() + ")",
                        false);
                }
                return new RunLoadResult(parseSidecar(id, rawMeta, csv, hasHtml), null, null, false);
            }

            // Modern writes publish CSV first and commit the sidecar last. A process
            // interruption can leave a valid-looking CSV with no committed metadata.
            if (hasHtml || Files.exists(reportsDir.resolve("." + metaPath.getFileName() + ".tmp"))
                    || (hasMd && describesModernReport(mdPath))) {
                return new RunLoadResult(null, "报告尚未写完或缺少元数据 " + metaPath.getFileName(),
                    "Uncommitted report or missing metadata " + metaPath.getFileName(), false);
            }

            // Legacy report without sidecar JSON (requires valid CSV or Markdown)
            String mdScenario = null;
            if (hasMd) {
                for (String line : Files.readAllLines(mdPath, StandardCharsets.UTF_8)) {
                    if (line.startsWith("- 测试模式：")) {
                        Matcher m = Pattern.compile("\\((explore|idle|cluster|mixed)\\)").matcher(line);
                        if (m.find()) { mdScenario = m.group(1); break; }
                    }
                }
            }
            ParsedCsv csv = hasCsv ? parseCsv(csvPath, mdScenario) : new ParsedCsv(List.of(), List.of(), Set.of(), false);
            if (csv.fatalFileCorruption()) {
                return new RunLoadResult(null,
                    "CSV 数据文件头损坏或不可读（" + csvPath.getFileName() + "）",
                    "CSV data file header is corrupted or unreadable (" + csvPath.getFileName() + ")",
                    false);
            }
            RunRecord legacy = parseLegacyMarkdown(id, hasMd ? mdPath : null, csv, hasHtml);
            if (legacy.scenario() == null && legacy.generatedAt() == null && legacy.rounds().isEmpty() && legacy.preparations().isEmpty()) {
                return new RunLoadResult(null,
                    "报告文件不完整或内容已损坏",
                    "Report files are incomplete or corrupted",
                    false);
            }
            return new RunLoadResult(legacy, null, null, false);
        } catch (Exception e) {
            return new RunLoadResult(null,
                "读取报告异常: " + e.getMessage(),
                "Failed to read report: " + e.getMessage(),
                false);
        }
    }

    // Parse exactly one JSON object. Matching a few text fields also accepted truncated
    // objects and could mistake nested properties for top-level metadata.
    private static JsonObject readMetadata(String raw, String expectedId) {
        try (var reader = new JsonReader(new StringReader(raw))) {
            JsonElement value = JSON.read(reader);
            if (!value.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT) return null;
            JsonObject meta = value.getAsJsonObject();
            String scenario = jsonString(meta, "scenario");
            if (!expectedId.equals(jsonString(meta, "runId")) || scenario == null || scenario.isBlank()
                    || jsonString(meta, "schemaVersion") == null || jsonString(meta, "stopKind") == null
                    || jsonInt(meta, "samplesPerTier") == null) return null;
            return meta;
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    private static boolean describesModernReport(Path md) throws IOException {
        try (var reader = Files.newBufferedReader(md, StandardCharsets.UTF_8)) {
            String title = reader.readLine();
            return title != null && title.replace("\uFEFF", "").startsWith("# StressBench 1.2.");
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
        StringBuilder j = new StringBuilder(1280);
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
        j.append("  \"targetTickRateMin\": ").append(String.format(Locale.ROOT, "%.2f", verdict.targetTickRateMin)).append(",\n");
        j.append("  \"targetTickRateMax\": ").append(String.format(Locale.ROOT, "%.2f", verdict.targetTickRateMax)).append(",\n");
        j.append("  \"speedAdjusted\": ").append(verdict.speedAdjusted).append(",\n");
        j.append("  \"experimentType\": ").append(q(verdict.speedAdjusted ? "SPEED_ADJUSTED" : "STANDARD_20TPS")).append(",\n");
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
        TierMetrics.EmergencySnapshot emerg = meta.resolvedEmergencySnapshot();
        if (emerg != null) {
            j.append("  \"emergencyTrigger\": {\n");
            j.append("    \"stage\": ").append(emerg.stageCode() != null ? q(emerg.stageCode()) : "null").append(",\n");
            j.append("    \"windowTps\": ").append(jsonNum(emerg.windowTps(), "%.2f")).append(",\n");
            j.append("    \"windowMeanMspt\": ").append(jsonNum(emerg.windowMeanMspt(), "%.2f")).append(",\n");
            j.append("    \"heapUsedMB\": ").append(emerg.heapUsedMB() != null ? emerg.heapUsedMB() : "null").append(",\n");
            j.append("    \"heapMaxMB\": ").append(emerg.heapMaxMB() != null ? emerg.heapMaxMB() : "null").append(",\n");
            j.append("    \"heapUsedPct\": ").append(jsonNum(emerg.heapUsedPct(), "%.2f")).append(",\n");
            j.append("    \"samplingHeapPeakMB\": ").append(emerg.samplingHeapPeakMB() != null ? emerg.samplingHeapPeakMB() : "null").append(",\n");
            j.append("    \"samplingHeapPeakPct\": ").append(jsonNum(emerg.samplingHeapPeakPct(), "%.2f")).append(",\n");
            j.append("    \"conditions\": [");
            List<String> codes = emerg.triggerCodes() != null ? emerg.triggerCodes() : List.of();
            for (int i = 0; i < codes.size(); i++) {
                if (i > 0) j.append(',');
                j.append(q(codes.get(i)));
            }
            j.append("]\n  },\n");
        }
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

    private static RunRecord parseSidecar(String id, JsonObject raw, ParsedCsv csv, boolean hasHtml) {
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
        Integer qOpt = jsonInt(raw, "qualifiedOptimalBots");
        Integer qAcc = jsonInt(raw, "qualifiedAcceptableBots");
        Integer vOpt = jsonInt(raw, "verifiedOptimalBots");
        Integer vAcc = jsonInt(raw, "verifiedAcceptableBots");
        Boolean speedAdj = jsonBoolean(raw, "speedAdjusted");
        List<PrepRow> preps = parseSidecarPreps(raw);
        TierMetrics.EmergencySnapshot emerg = parseSidecarEmergency(raw, stopKind);

        return new RunRecord(
            id, emptyToNull(runName), emptyToNull(generatedAt),
            emptyToNull(sbVer), emptyToNull(loaderVer), emptyToNull(bsVer), emptyToNull(modpackId),
            emptyToNull(scenario), emptyToNull(mapStatus),
            startBots, stepBots, maxBots, holdSec, warmupSec, samplesPerTier,
            vd, sd, preload, rateMin, rateMax,
            emptyToNull(stopReason), emptyToNull(stopKind),
            maxHeap != null ? (maxHeap + " MB") : null,
            true, hasHtml, csv.rows(), preps,
            qOpt, qAcc, vOpt, vAcc, speedAdj,
            csv.corruptions(), csv.corruptedTiers(), emerg
        );
    }

    private static RunRecord parseLegacyMarkdown(String id, Path mdPath, ParsedCsv csv, boolean hasHtml) throws IOException {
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
        if (scenario == null && !csv.rows().isEmpty()) scenario = csv.rows().getFirst().mode();
        Integer samplesPerTier = csv.rows().isEmpty() ? null : csv.rows().getFirst().plannedRounds();
        boolean legacyEmergency = stopReason != null && (stopReason.contains("紧急熔断")
            || stopReason.toLowerCase(Locale.ROOT).contains("emergency"));
        String legacyStopKind = legacyEmergency ? "EMERGENCY_GUARD" : null;
        TierMetrics.EmergencySnapshot legacyEmerg = legacyEmergency
            ? TierMetrics.EmergencySnapshot.unknown(null) : null;

        return new RunRecord(
            id, null, generatedAt,
            null, null, null, null,
            scenario, mapKey(null, mapStatus),
            startBots, stepBots, maxBots, holdSec, warmupSec, samplesPerTier,
            vd, sd, null, null, null,
            stopReason, legacyStopKind, maxHeap,
            false, hasHtml, csv.rows(), preps,
            null, null, null, null, null,
            csv.corruptions(), csv.corruptedTiers(), legacyEmerg
        );
    }

    private static ParsedCsv parseCsv(Path csvPath, String expectedScenario) throws IOException {
        String fileName = csvPath.getFileName().toString();
        List<String> lines = Files.readAllLines(csvPath, StandardCharsets.UTF_8);
        if (lines.isEmpty()) {
            return new ParsedCsv(List.of(),
                List.of(new CorruptionNote(fileName, -1, 0, "CSV 为空文件", "CSV file is empty")),
                Set.of(), true);
        }
        String headerLine = lines.get(0);
        if (!headerLine.isEmpty() && headerLine.charAt(0) == '\uFEFF') {
            headerLine = headerLine.substring(1);
        }
        String[] headers = headerLine.split(",", -1);
        Map<String, Integer> idx = new HashMap<>();
        for (int i = 0; i < headers.length; i++) idx.put(headers[i].trim(), i);

        // Verify essential core columns exist
        List<String> requiredHeaders = List.of(
            "档位序号", "目标假人数", "实际假人数", "测试模式", "采样秒数", "采样Tick数",
            "平均TPS", "MSPT均值(ms)", "MSPT_P95(ms)", "MSPT峰值(ms)"
        );
        for (String h : requiredHeaders) {
            if (!idx.containsKey(h)) {
                return new ParsedCsv(List.of(),
                    List.of(new CorruptionNote(fileName, -1, 1,
                        "CSV 表头缺少必需列 " + h, "CSV header missing required column " + h)),
                    Set.of(), true);
            }
        }

        boolean hasExtendedColumns = idx.containsKey("轮次") || idx.containsKey("最低假人数") || idx.containsKey("完整采样");
        List<RoundRow> rows = new ArrayList<>();
        List<CorruptionNote> corruptions = new ArrayList<>();
        Set<Integer> corruptedTiers = new LinkedHashSet<>();

        for (int i = 1; i < lines.size(); i++) {
            String rawLine = lines.get(i);
            if (rawLine.trim().isEmpty()) continue;
            int rowNum = i + 1;
            String[] c = rawLine.split(",", -1);

            Integer targetBotsPeek = strictInt(c, idx, "目标假人数");
            int tierForNote = (targetBotsPeek != null && targetBotsPeek > 0) ? targetBotsPeek : -1;

            if (c.length != headers.length) {
                addCorruption(corruptions, corruptedTiers, fileName, tierForNote, rowNum,
                    "列数不匹配（期望 " + headers.length + " 列，实际 " + c.length + " 列，可能截断）",
                    "Column count mismatch (expected " + headers.length + ", got " + c.length + "; possibly truncated)");
                continue;
            }

            List<String> badZh = new ArrayList<>();
            List<String> badEn = new ArrayList<>();

            Integer tierIndex = strictInt(c, idx, "档位序号");
            if (tierIndex == null || tierIndex < 1) { badZh.add("档位序号非法"); badEn.add("invalid tierIndex"); }
            if (targetBotsPeek == null || targetBotsPeek < 1) { badZh.add("目标假人数非法"); badEn.add("invalid targetBots"); }
            Integer activeBots = strictInt(c, idx, "实际假人数");
            if (activeBots == null || activeBots < 0) { badZh.add("实际假人数缺失或非法"); badEn.add("missing/invalid activeBots"); }

            String realCol = idx.containsKey("真人在线峰值") ? "真人在线峰值" : "在线真人数";
            Integer realPlayers = strictInt(c, idx, realCol);
            if (realPlayers == null || realPlayers < 0) { badZh.add(realCol + "非法"); badEn.add("invalid realPlayers"); }

            String mode = rawCell(c, idx, "测试模式");
            if (mode == null || mode.isBlank()) {
                badZh.add("测试模式为空");
                badEn.add("blank scenario mode");
            } else if (expectedScenario != null && !expectedScenario.isBlank() && !mode.equalsIgnoreCase(expectedScenario)) {
                badZh.add("测试模式(" + mode + ")与元数据(" + expectedScenario + ")不一致");
                badEn.add("CSV mode (" + mode + ") mismatches metadata scenario (" + expectedScenario + ")");
            }

            Double dur = strictFiniteDouble(c, idx, "采样秒数");
            if (dur == null || dur <= 0.0) { badZh.add("采样秒数非法"); badEn.add("invalid durationSec"); }
            Integer ticks = strictInt(c, idx, "采样Tick数");
            if (ticks == null || ticks <= 0) { badZh.add("采样Tick数非法"); badEn.add("invalid sampleTicks"); }

            Double tpsAvg = strictFiniteDouble(c, idx, "平均TPS");
            if (tpsAvg == null || tpsAvg < 0.0) { badZh.add("平均TPS缺失或非数字"); badEn.add("invalid/non-numeric avg TPS"); }

            // tpsMin5s is allowed to be "NA" (e.g. window < 5s) or finite >= 0; garbage like "oops" or "" is rejected!
            double tpsMin5s = Double.NaN;
            if (idx.containsKey("最低5秒TPS")) {
                String min5sRaw = rawCell(c, idx, "最低5秒TPS");
                if (min5sRaw == null || min5sRaw.isBlank()) {
                    badZh.add("最低5秒TPS为空");
                    badEn.add("blank min5s TPS");
                } else if (!min5sRaw.equalsIgnoreCase("NA")) {
                    Double parsedMin5s = parseFiniteDouble(min5sRaw);
                    if (parsedMin5s == null || parsedMin5s < 0.0) {
                        badZh.add("最低5秒TPS非法(" + min5sRaw + ")");
                        badEn.add("invalid min5s TPS (" + min5sRaw + ")");
                    } else {
                        tpsMin5s = parsedMin5s;
                    }
                }
            }

            Double msptAvg = strictFiniteDouble(c, idx, "MSPT均值(ms)");
            if (msptAvg == null || msptAvg < 0.0) { badZh.add("MSPT均值非法"); badEn.add("invalid msptAvg"); }
            Double msptP50 = idx.containsKey("MSPT_P50(ms)") ? strictFiniteDouble(c, idx, "MSPT_P50(ms)") : msptAvg;
            if (msptP50 == null || msptP50 < 0.0) { badZh.add("MSPT_P50非法"); badEn.add("invalid msptP50"); }
            Double msptP95 = strictFiniteDouble(c, idx, "MSPT_P95(ms)");
            if (msptP95 == null || msptP95 < 0.0) { badZh.add("MSPT_P95缺失或非数字"); badEn.add("invalid/non-numeric msptP95"); }
            Double msptP99 = idx.containsKey("MSPT_P99(ms)") ? strictFiniteDouble(c, idx, "MSPT_P99(ms)") : msptP95;
            if (msptP99 == null || msptP99 < 0.0) { badZh.add("MSPT_P99非法"); badEn.add("invalid msptP99"); }
            Double msptMax = strictFiniteDouble(c, idx, "MSPT峰值(ms)");
            if (msptMax == null || msptMax < 0.0) { badZh.add("MSPT峰值非法"); badEn.add("invalid msptMax"); }
            Double over50 = idx.containsKey("超50ms卡顿帧占比(%)") ? strictFiniteDouble(c, idx, "超50ms卡顿帧占比(%)") : 0.0;
            if (over50 == null || over50 < 0.0) { badZh.add("超50ms占比非法"); badEn.add("invalid over50Pct"); }

            Integer round;
            Integer plannedRounds;
            Boolean complete;
            Integer minBots;
            Integer walkers;
            Integer moved;
            if (hasExtendedColumns) {
                round = strictInt(c, idx, "轮次");
                if (round == null || round < 1) { badZh.add("轮次缺失或非法"); badEn.add("missing/invalid round"); }
                plannedRounds = strictInt(c, idx, "计划轮数");
                if (plannedRounds == null || plannedRounds < 1) { badZh.add("计划轮数缺失或非法"); badEn.add("missing/invalid plannedRounds"); }
                complete = strictBool(c, idx, "完整采样");
                if (complete == null) { badZh.add("完整采样标记缺失或非法"); badEn.add("missing/invalid complete flag"); }
                minBots = strictInt(c, idx, "最低假人数");
                if (minBots == null || minBots < 0) { badZh.add("最低假人数缺失或非法"); badEn.add("missing/invalid minimumBots"); }
                walkers = strictInt(c, idx, "步行假人数");
                if (walkers == null || walkers < 0) { badZh.add("步行假人数非法"); badEn.add("invalid walkers"); }
                moved = strictInt(c, idx, "位移达标人数");
                if (moved == null || moved < 0) { badZh.add("位移达标人数非法"); badEn.add("invalid moved"); }
                if (walkers != null && moved != null && (moved > walkers || (targetBotsPeek != null && walkers > targetBotsPeek))) {
                    badZh.add("位移达标人数、步行人数与目标人数不一致");
                    badEn.add("inconsistent moved, walker and target counts");
                }
            } else {
                // Legacy 1.0.3 37-column CSV legitimately lacks these extended columns
                round = 1;
                plannedRounds = 1;
                complete = true;
                minBots = activeBots != null ? activeBots : 0;
                walkers = 0;
                moved = 0;
            }

            if (!badZh.isEmpty()) {
                addCorruption(corruptions, corruptedTiers, fileName, tierForNote, rowNum,
                    String.join("；", badZh), String.join("; ", badEn));
                continue;
            }

            int chunksAvg = csvIntLenient(c, idx, "总加载区块均值", 0);
            int chunksDelta = csvIntLenient(c, idx, idx.containsKey("本轮区块净增") ? "本轮区块净增" : "本档区块净增", 0);
            long heapPeak = (long) csvDoubleLenient(c, idx, "堆内存峰值(MB)", 0.0);
            double heapPct = csvDoubleLenient(c, idx, "堆峰值占比(%)", 0.0);
            long gcCount = (long) csvDoubleLenient(c, idx, "GC次数", 0.0);
            long gcTime = (long) csvDoubleLenient(c, idx, idx.containsKey("GC累计耗时(ms)") ? "GC累计耗时(ms)" : "GC总停顿(ms)", 0.0);
            double procCpu = csvDoubleLenient(c, idx, "进程CPU均值(%)", 0.0);
            String grade = rawCell(c, idx, idx.containsKey("本轮评级") ? "本轮评级" : "档位评级");
            if (grade == null) grade = "";
            String issues = rawCell(c, idx, "异常");
            if (issues == null || issues.isBlank()) issues = "未观察到异常";

            rows.add(new RoundRow(
                tierIndex, targetBotsPeek, activeBots, realPlayers, mode, dur, ticks,
                tpsAvg, tpsMin5s, msptAvg, msptP50, msptP95, msptP99, msptMax, over50,
                chunksAvg, chunksDelta, heapPeak, heapPct, gcCount, gcTime, procCpu,
                grade, round, plannedRounds, complete, minBots, walkers, moved, issues
            ));
        }

        return new ParsedCsv(rows, List.copyOf(corruptions), Set.copyOf(corruptedTiers), false);
    }

    private static void addCorruption(
        List<CorruptionNote> notes, Set<Integer> corruptedTiers,
        String fileName, int targetBots, int rowNum, String reasonZh, String reasonEn
    ) {
        notes.add(new CorruptionNote(fileName, targetBots, rowNum, reasonZh, reasonEn));
        if (targetBots > 0) corruptedTiers.add(targetBots);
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
        if (base.speedAdjusted() || cand.speedAdjusted()) {
            caveats.add(en
                ? "Includes speed-adjusted experiment(s) (target tick rate != 20.0 TPS). Raw metrics are shown for experiment reference only and MUST NOT be treated as standard 20 TPS capacity verdicts."
                : "包含调速实验（目标 Tick 速率偏离 20.0 TPS 或中途改动）。原始差值仅作调速实验参考，不得作为标准 20 TPS 承载容量结论。");
        }
        if (base.mapStatus() != null && cand.mapStatus() != null && !base.mapStatus().equals(cand.mapStatus())) {
            caveats.add(en
                ? "Map states differ; chunk generation overhead may not be comparable."
                : "两次测试的地图状态不同，区块生成负担不对等，差值仅供参考。");
        }

        // Group complete non-corrupted rounds by targetBots
        Map<Integer, List<RoundRow>> baseComplete = groupCompleteByBots(base);
        Map<Integer, List<RoundRow>> candComplete = groupCompleteByBots(cand);
        Map<Integer, PrepRow> basePrep = indexPreps(base.preparations());
        Map<Integer, PrepRow> candPrep = indexPreps(cand.preparations());

        Set<Integer> allTiers = new TreeSet<>();
        for (RoundRow r : base.rounds()) allTiers.add(r.targetBots());
        for (RoundRow r : cand.rounds()) allTiers.add(r.targetBots());
        if (base.corruptedTiers() != null) allTiers.addAll(base.corruptedTiers());
        if (cand.corruptedTiers() != null) allTiers.addAll(cand.corruptedTiers());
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
                double bTps = avg(bList, RoundRow::tpsAvg);
                double cTps = avg(cList, RoundRow::tpsAvg);
                double bAvg = avg(bList, RoundRow::msptAvg);
                double cAvg = avg(cList, RoundRow::msptAvg);
                double bP95 = max(bList, RoundRow::msptP95);
                double cP95 = max(cList, RoundRow::msptP95);
                double bMax = max(bList, RoundRow::msptMax);
                double cMax = max(cList, RoundRow::msptMax);
                double bO50 = max(bList, RoundRow::over50Pct);
                double cO50 = max(cList, RoundRow::over50Pct);
                if (Double.isFinite(bTps) && Double.isFinite(cTps)
                    && Double.isFinite(bAvg) && Double.isFinite(cAvg)
                    && Double.isFinite(bP95) && Double.isFinite(cP95)
                    && Double.isFinite(bMax) && Double.isFinite(cMax)) {
                    matched.add(new TierDelta(
                        bots, bList.size(), cList.size(),
                        bTps, cTps,
                        minFinite(bList, RoundRow::tpsMin5s), minFinite(cList, RoundRow::tpsMin5s),
                        bAvg, cAvg, bP95, cP95, bMax, cMax, bO50, cO50,
                        (bp != null && bp.complete()) ? bp.seconds() : null,
                        (cp != null && cp.complete()) ? cp.seconds() : null,
                        bList.getLast().localizedGrade(lang), cList.getLast().localizedGrade(lang)
                    ));
                    continue;
                }
            }
            String bNote = describeTierState(bots, bOk, base, bpOrNull(basePrep, bots), lang);
            String cNote = describeTierState(bots, cOk, cand, bpOrNull(candPrep, bots), lang);
            skipped.add(en
                ? String.format(Locale.ROOT, "%d bots: skipped (no zero-fill) — Base: %s | Candidate: %s", bots, bNote, cNote)
                : String.format(Locale.ROOT, "%d 假人档：未纳入差值对比（不补零）— 基准: %s | 对比: %s", bots, bNote, cNote));
        }

        // Report any unscoped CSV row corruptions (e.g. broken targetBots column)
        appendCorruptionCaveats(caveats, base, en ? "Base" : "基准", lang);
        appendCorruptionCaveats(caveats, cand, en ? "Candidate" : "对比", lang);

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

    private static void appendCorruptionCaveats(List<String> caveats, RunRecord run, String label, StressBenchI18n.Lang lang) {
        if (run.corruptions() == null || run.corruptions().isEmpty()) return;
        boolean en = lang.isEnglish();
        int shown = Math.min(3, run.corruptions().size());
        List<String> details = new ArrayList<>(shown);
        for (int i = 0; i < shown; i++) {
            details.add(run.corruptions().get(i).format(lang));
        }
        String extra = run.corruptions().size() > shown
            ? (en ? (" (+" + (run.corruptions().size() - shown) + " more)") : ("（另有 " + (run.corruptions().size() - shown) + " 处）"))
            : "";
        caveats.add((en ? (label + " report had corrupted CSV row(s) skipped: ") : (label + "报告存在损坏的 CSV 数据行，已跳过: "))
            + String.join("; ", details) + extra);
    }

    static List<String> formatComparisonLines(ComparisonResult res, StressBenchI18n.Lang lang) {
        boolean en = lang.isEnglish();
        List<String> out = new ArrayList<>();
        out.add(en
            ? "§6========== StressBench Run Comparison =========="
            : "§6========== StressBench 历史测试同档对比 ==========");
        out.add(String.format(Locale.ROOT, en
            ? "§fBase (A): §b%s §7[%s]%s | §fCandidate (B): §e%s §7[%s]%s"
            : "§f基准 (A): §b%s §7[%s]%s | §f对比 (B): §e%s §7[%s]%s",
            res.base().displayTitle(), orUnk(res.base().generatedAt(), "?"),
            res.base().speedAdjusted() ? (en ? " [Speed-Adjusted]" : " [调速实验]") : "",
            res.candidate().displayTitle(), orUnk(res.candidate().generatedAt(), "?"),
            res.candidate().speedAdjusted() ? (en ? " [Speed-Adjusted]" : " [调速实验]") : ""));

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
                out.add(formatTierDeltaPrimaryLine(d, lang));
                if (d.basePrepSec() != null && d.targetPrepSec() != null) {
                    out.add(formatTierDeltaPrepLine(d, lang));
                }
            }
        }
        if (!res.skippedTierNotes().isEmpty()) {
            out.add(en ? "§eUntested / Interrupted / Corrupted Tiers (Excluded, Never Zero-Filled):" : "§e未测、中断或损坏档位（已跳过，不补零）:");
            for (String s : res.skippedTierNotes()) out.add("§7  - " + s);
        }
        if (!res.qualityCaveats().isEmpty()) {
            out.add(en ? "§cValidity & Conclusion Limits:" : "§c结论边界与样本质量提示:");
            for (String c : res.qualityCaveats()) out.add("§e  ! " + c);
        }
        out.add("§6================================================");
        return out;
    }

    static String formatTierDeltaPrimaryLine(TierDelta d, StressBenchI18n.Lang lang) {
        boolean en = lang.isEnglish();
        return String.format(Locale.ROOT, en
            ? "§f  [%d bots] rounds %d vs %d | TPS: %.2f -> %.2f (%+.2f) | Min5s: %s -> %s (%s) | MSPT Avg: %.2f -> %.2f (%+.2fms) | P95: %.2f -> %.2f (%+.2fms) | Max: %.2f -> %.2f (%+.2fms) | >50ms: %.1f%% -> %.1f%% (%+.1f%%)"
            : "§f  [%d 假人] 轮数 %d vs %d | TPS: %.2f → %.2f (%+.2f) | 低5s: %s → %s (%s) | MSPT均: %.2f → %.2f (%+.2fms) | P95: %.2f → %.2f (%+.2fms) | 峰: %.2f → %.2f (%+.2fms) | 超50ms: %.1f%% → %.1f%% (%+.1f%%)",
            d.targetBots(), d.baseRounds(), d.targetRounds(),
            d.baseTps(), d.targetTps(), d.targetTps() - d.baseTps(),
            TierMetrics.number(d.baseMin5sTps()), TierMetrics.number(d.targetMin5sTps()),
            deltaText(d.baseMin5sTps(), d.targetMin5sTps()),
            d.baseMsptAvg(), d.targetMsptAvg(), d.targetMsptAvg() - d.baseMsptAvg(),
            d.baseMsptP95(), d.targetMsptP95(), d.targetMsptP95() - d.baseMsptP95(),
            d.baseMsptMax(), d.targetMsptMax(), d.targetMsptMax() - d.baseMsptMax(),
            d.baseOver50Pct(), d.targetOver50Pct(), d.targetOver50Pct() - d.baseOver50Pct());
    }

    static String formatTierDeltaPrepLine(TierDelta d, StressBenchI18n.Lang lang) {
        boolean en = lang.isEnglish();
        return String.format(Locale.ROOT, en
            ? "§7    Prep time: %.2fs -> %.2fs (%+.2fs) | Grade: %s -> %s"
            : "§7    准备耗时: %.2fs → %.2fs (%+.2fs) | 评级: %s → %s",
            d.basePrepSec(), d.targetPrepSec(), d.targetPrepSec() - d.basePrepSec(),
            d.baseGrade(), d.targetGrade());
    }

    private static String describeTierState(int bots, boolean hasComplete, RunRecord run, PrepRow prep, StressBenchI18n.Lang lang) {
        boolean en = lang.isEnglish();
        if (run.corruptedTiers() != null && run.corruptedTiers().contains(bots)) {
            List<String> reasons = run.corruptions().stream()
                .filter(c -> c.targetBots() == bots)
                .map(c -> c.format(lang))
                .toList();
            return (en ? "corrupted CSV data (" : "CSV 数据损坏（")
                + String.join("; ", reasons)
                + (en ? ")" : "）");
        }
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

    private static boolean completeTier(RunRecord run, int targetBots, List<RoundRow> rows) {
        if (run.corruptedTiers() != null && run.corruptedTiers().contains(targetBots)) return false;
        int planned = plannedRounds(run, rows);
        if (rows.size() != planned) return false;
        for (int i = 0; i < planned; i++) {
            RoundRow r = rows.get(i);
            if (!r.complete() || r.sampleTicks() <= 0 || r.tierIndex() != rows.getFirst().tierIndex()
                    || r.plannedRounds() != planned || r.round() != i + 1
                    || r.activeBots() != r.targetBots() || r.minimumBots() != r.targetBots()
                    || (r.walkers() > 0 && r.moved() == 0)
                    || !Double.isFinite(r.tpsAvg()) || !Double.isFinite(r.msptAvg())
                    || !Double.isFinite(r.msptP95()) || !Double.isFinite(r.msptMax())) {
                return false;
            }
            if (run.scenario() != null && !run.scenario().isBlank() && !run.scenario().equalsIgnoreCase(r.mode())) {
                return false;
            }
        }
        return true;
    }

    private static Map<Integer, List<RoundRow>> groupCompleteByBots(RunRecord run) {
        Map<Integer, List<RoundRow>> map = new LinkedHashMap<>();
        for (RoundRow r : run.rounds()) {
            map.computeIfAbsent(r.targetBots(), k -> new ArrayList<>()).add(r);
        }
        map.entrySet().removeIf(entry -> !completeTier(run, entry.getKey(), entry.getValue()));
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

    private static String rawCell(String[] c, Map<String, Integer> idx, String key) {
        Integer i = idx.get(key);
        if (i == null || i < 0 || i >= c.length) return null;
        return c[i].trim();
    }

    private static Integer strictInt(String[] c, Map<String, Integer> idx, String key) {
        String s = rawCell(c, idx, key);
        if (s == null || s.isBlank()) return null;
        try { return Integer.parseInt(s); } catch (Exception e) { return null; }
    }

    private static Boolean strictBool(String[] c, Map<String, Integer> idx, String key) {
        String s = rawCell(c, idx, key);
        if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
        return null;
    }

    private static Double strictFiniteDouble(String[] c, Map<String, Integer> idx, String key) {
        return parseFiniteDouble(rawCell(c, idx, key));
    }

    private static Double parseFiniteDouble(String s) {
        if (s == null || s.isBlank() || s.equalsIgnoreCase("NA")) return null;
        try {
            double v = Double.parseDouble(s.trim());
            return Double.isFinite(v) ? v : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static int csvIntLenient(String[] c, Map<String, Integer> idx, String key, int def) {
        Integer parsed = strictInt(c, idx, key);
        return parsed != null ? parsed : def;
    }

    private static double csvDoubleLenient(String[] c, Map<String, Integer> idx, String key, double def) {
        Double parsed = strictFiniteDouble(c, idx, key);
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
        return parseFiniteDouble(s);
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

    private static String jsonString(JsonObject json, String key) {
        JsonElement v = json.get(key);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString() ? v.getAsString() : null;
    }

    private static Integer jsonInt(JsonObject json, String key) {
        JsonElement v = json.get(key);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber() ? tryInt(v.getAsString()) : null;
    }

    private static Double jsonDouble(JsonObject json, String key) {
        JsonElement v = json.get(key);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()
            ? parseFiniteDouble(v.getAsString()) : null;
    }

    private static Boolean jsonBoolean(JsonObject json, String key) {
        JsonElement v = json.get(key);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean() ? v.getAsBoolean() : null;
    }

    private static String jsonNum(Double v, String fmt) {
        return (v != null && Double.isFinite(v)) ? String.format(Locale.ROOT, fmt, v) : "null";
    }

    private static Long jsonLong(JsonObject json, String key) {
        JsonElement v = json.get(key);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) return null;
        try { return Long.parseLong(v.getAsString().trim()); } catch (Exception e) { return null; }
    }

    private static TierMetrics.EmergencySnapshot parseSidecarEmergency(JsonObject raw, String stopKind) {
        JsonElement el = raw.get("emergencyTrigger");
        if (el != null && el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            String stage = emptyToNull(jsonString(obj, "stage"));
            if (stage == null) stage = emptyToNull(jsonString(raw, "stopStage"));
            Double winTps = jsonDouble(obj, "windowTps");
            Double winMspt = jsonDouble(obj, "windowMeanMspt");
            Long heapUsed = jsonLong(obj, "heapUsedMB");
            Long heapMax = jsonLong(obj, "heapMaxMB");
            Double heapPct = jsonDouble(obj, "heapUsedPct");
            Long peakMB = jsonLong(obj, "samplingHeapPeakMB");
            Double peakPct = jsonDouble(obj, "samplingHeapPeakPct");
            List<String> conds = new ArrayList<>();
            JsonElement arr = obj.get("conditions");
            if (arr != null && arr.isJsonArray()) {
                for (JsonElement item : arr.getAsJsonArray()) {
                    if (item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                        String s = item.getAsString().trim();
                        if (!s.isEmpty()) conds.add(s);
                    }
                }
            }
            return new TierMetrics.EmergencySnapshot(stage, winTps, winMspt, heapUsed, heapMax, heapPct, peakMB, peakPct, List.copyOf(conds));
        }
        if ("EMERGENCY_GUARD".equalsIgnoreCase(stopKind)) {
            return TierMetrics.EmergencySnapshot.unknown(jsonString(raw, "stopStage"));
        }
        return null;
    }

    private static List<PrepRow> parseSidecarPreps(JsonObject json) {
        List<PrepRow> out = new ArrayList<>();
        JsonElement preps = json.get("preparations");
        if (preps == null || !preps.isJsonArray()) return out;
        for (var element : preps.getAsJsonArray()) {
            if (!element.isJsonObject()) continue;
            var item = element.getAsJsonObject();
            Integer target = jsonInt(item, "target");
            Integer added = jsonInt(item, "added");
            Double sec = jsonDouble(item, "seconds");
            Double step = jsonDouble(item, "longestStepMs");
            Boolean ok = jsonBoolean(item, "complete");
            if (target != null && added != null && sec != null && step != null && ok != null) {
                out.add(new PrepRow(target, added, sec, step, ok));
            }
        }
        return out;
    }
}
