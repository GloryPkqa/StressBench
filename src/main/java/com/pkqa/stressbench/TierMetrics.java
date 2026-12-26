package com.pkqa.stressbench;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class TierMetrics {
    public static final String MOD_VERSION = "1.2.1";
    private static final Object STAMP_LOCK = new Object();
    private static String lastGeneratedStamp = "";
    static volatile boolean failMidWriteForTesting = false;

    public final int tierIndex;
    public final int targetBots;
    public final int activeBots;
    public final int realPlayers;
    public final String modeName;
    public final double durationSec;
    public final int sampleTicks;

    public final double tpsAvg;
    public final double tpsMin5s;

    public final double msptAvg;
    public final double msptP50;
    public final double msptP95;
    public final double msptP99;
    public final double msptMax;
    public final double over50Pct;
    public final double gapMeanMs, gapP95Ms;
    public final Trial trial;

    public final int chunksTotalAvg;
    public final int chunksOverworldAvg;
    public final int chunksOtherAvg;
    public final int chunksDelta;
    public final double chunksPerSec;

    public final int entitiesTotalAvg;
    public final int monstersAvg;
    public final int mobsAvg;
    public final int itemsAvg;

    public final long heapUsedAvgMB;
    public final long heapUsedPeakMB;
    public final long heapMaxMB;
    public final double heapPeakPct;

    public final long gcCount;
    public final long gcTimeMs;
    public final double gcOverheadPct;

    public final double procCpuAvgPct;
    public final double procCpuPeakPct;
    public final double sysCpuAvgPct;
    public final double sysCpuPeakPct;

    public final Grade grade;
    public final boolean severeOverload;
    public final boolean emergencyOverload;
    public final double targetTickRateMin;
    public final double targetTickRateMax;

    public enum Grade {
        OPTIMAL("流畅(最佳)"),
        ACCEPTABLE("可用(承压)"),
        OVERLOADED("过载");

        public final String label;
        Grade(String label) { this.label = label; }

        String localized(StressBenchI18n.Lang lang) {
            return switch (this) {
                case OPTIMAL -> StressBenchI18n.t(lang, "grade.optimal");
                case ACCEPTABLE -> StressBenchI18n.t(lang, "grade.acceptable");
                case OVERLOADED -> StressBenchI18n.t(lang, "grade.overloaded");
            };
        }
    }

    record EmergencySnapshot(
        String stageCode,
        Double windowTps,
        Double windowMeanMspt,
        Long heapUsedMB,
        Long heapMaxMB,
        Double heapUsedPct,
        Long samplingHeapPeakMB,
        Double samplingHeapPeakPct,
        List<String> triggerCodes
    ) {
        static final String COND_WINDOW_TPS = "WINDOW_TPS_LT_10";
        static final String COND_WINDOW_MSPT = "WINDOW_MSPT_GT_85";
        static final String COND_HEAP_PEAK = "HEAP_PEAK_GT_95";
        static final String COND_ROUND_TPS = "ROUND_TPS_LT_10";
        static final String COND_ROUND_MSPT = "ROUND_MSPT_GT_85";

        static EmergencySnapshot unknown(String fallbackStageCode) {
            String st = (fallbackStageCode == null || fallbackStageCode.isBlank()
                || "UNKNOWN".equalsIgnoreCase(fallbackStageCode)) ? null : fallbackStageCode;
            return new EmergencySnapshot(st, null, null, null, null, null, null, null, List.of());
        }

        String stageText(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (stageCode == null || stageCode.isBlank() || "UNKNOWN".equalsIgnoreCase(stageCode)) {
                return en ? "Unknown" : "未知";
            }
            try {
                return StressBenchEngine.State.valueOf(stageCode).label(lang);
            } catch (IllegalArgumentException e) {
                return stageCode;
            }
        }

        String windowTpsText(StressBenchI18n.Lang lang) {
            if (windowTps != null && Double.isFinite(windowTps)) {
                return String.format(Locale.ROOT, "%.2f TPS", windowTps);
            }
            return lang.isEnglish() ? "Unknown" : "未知";
        }

        String windowMeanMsptText(StressBenchI18n.Lang lang) {
            if (windowMeanMspt != null && Double.isFinite(windowMeanMspt)) {
                return String.format(Locale.ROOT, "%.2f ms", windowMeanMspt);
            }
            return lang.isEnglish() ? "Unknown" : "未知";
        }

        String heapText(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (heapUsedMB != null && heapMaxMB != null && heapMaxMB > 0L) {
                double pct = (heapUsedPct != null && Double.isFinite(heapUsedPct))
                    ? heapUsedPct : (heapUsedMB * 100.0 / heapMaxMB);
                String base = String.format(Locale.ROOT, "%d / %d MB (%.1f%%)", heapUsedMB, heapMaxMB, pct);
                if (samplingHeapPeakMB != null && samplingHeapPeakPct != null && Double.isFinite(samplingHeapPeakPct)) {
                    return base + String.format(Locale.ROOT,
                        en ? ", sampling peak %d MB (%.1f%%)" : "，采样峰值 %d MB (%.1f%%)",
                        samplingHeapPeakMB, samplingHeapPeakPct);
                }
                return base;
            }
            if (samplingHeapPeakMB != null && heapMaxMB != null && heapMaxMB > 0L
                && samplingHeapPeakPct != null && Double.isFinite(samplingHeapPeakPct)) {
                return String.format(Locale.ROOT,
                    en ? "Sampling peak %d / %d MB (%.1f%%)" : "采样峰值 %d / %d MB (%.1f%%)",
                    samplingHeapPeakMB, heapMaxMB, samplingHeapPeakPct);
            }
            return en ? "Unknown" : "未知";
        }

        String conditionsText(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (triggerCodes == null || triggerCodes.isEmpty()) {
                return en ? "Unknown" : "未知";
            }
            List<String> parts = new ArrayList<>();
            for (String code : triggerCodes) {
                if (code == null) continue;
                switch (code) {
                    case COND_WINDOW_TPS -> parts.add(windowTps != null && Double.isFinite(windowTps)
                        ? String.format(Locale.ROOT, en ? "5s window TPS %.2f < 10.0" : "5 秒窗口 TPS %.2f < 10.0", windowTps)
                        : (en ? "5s window TPS < 10.0" : "5 秒窗口 TPS < 10.0"));
                    case COND_WINDOW_MSPT -> parts.add(windowMeanMspt != null && Double.isFinite(windowMeanMspt)
                        ? String.format(Locale.ROOT, en ? "5s window mean MSPT %.2f ms > 85.0 ms" : "5 秒窗口均值 MSPT %.2f ms > 85.0 ms", windowMeanMspt)
                        : (en ? "5s window mean MSPT > 85.0 ms" : "5 秒窗口均值 MSPT > 85.0 ms"));
                    case COND_HEAP_PEAK -> parts.add(samplingHeapPeakPct != null && Double.isFinite(samplingHeapPeakPct)
                        ? String.format(Locale.ROOT, en ? "Sampling heap peak %.1f%% > 95.0%%" : "采样堆峰值 %.1f%% > 95.0%%", samplingHeapPeakPct)
                        : (en ? "Sampling heap peak > 95.0%" : "采样堆峰值 > 95.0%"));
                    case COND_ROUND_TPS -> parts.add(en
                        ? "Short-round avg TPS < 10.0 (<5s guard window)"
                        : "短轮均值 TPS < 10.0（未满 5 秒保护窗口）");
                    case COND_ROUND_MSPT -> parts.add(en
                        ? "Short-round avg MSPT > 85.0 ms (<5s guard window)"
                        : "短轮均值 MSPT > 85.0 ms（未满 5 秒保护窗口）");
                    default -> parts.add(code);
                }
            }
            if (parts.isEmpty()) return en ? "Unknown" : "未知";
            return String.join(en ? "; " : "、", parts);
        }

        String summaryLine(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            return en
                ? String.format(Locale.ROOT,
                    "Stage: %s | 5s Window TPS: %s | 5s Window Mean MSPT: %s | Heap: %s | Triggered By: %s",
                    stageText(lang), windowTpsText(lang), windowMeanMsptText(lang), heapText(lang), conditionsText(lang))
                : String.format(Locale.ROOT,
                    "运行阶段: %s | 5 秒窗口 TPS: %s | 5 秒窗口均值 MSPT: %s | 堆占用: %s | 触发条件: %s",
                    stageText(lang), windowTpsText(lang), windowMeanMsptText(lang), heapText(lang), conditionsText(lang));
        }

        String markdownLine(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            return en
                ? String.format(Locale.ROOT,
                    "- Emergency Trigger Snapshot: Stage `%s` | 5s Window TPS `%s` | 5s Window Mean MSPT `%s` | Heap `%s` | Triggered By `%s`",
                    stageText(lang), windowTpsText(lang), windowMeanMsptText(lang), heapText(lang), conditionsText(lang))
                : String.format(Locale.ROOT,
                    "- 紧急保护触发实测：运行阶段 `%s` | 5 秒窗口 TPS `%s` | 5 秒窗口均值 MSPT `%s` | 堆占用 `%s` | 触发条件 `%s`",
                    stageText(lang), windowTpsText(lang), windowMeanMsptText(lang), heapText(lang), conditionsText(lang));
        }
    }

    record RunMetadata(
        String runName,
        String stressBenchVersion,
        String minecraftVersion,
        String loaderName,
        String loaderVersion,
        String bedsheetVersion,
        String modpackId,
        int loadedModCount,
        String scenarioKey,
        String modeDesc,
        boolean manualModeOverride,
        boolean isCustomLadder,
        String ladderKind,
        int startBots,
        int stepBots,
        int maxBots,
        int holdSec,
        int warmupSec,
        int viewDistance,
        int simDistance,
        double targetTickRateStart,
        double targetTickRateMin,
        double targetTickRateMax,
        int maxPlayers,
        boolean allowExceedMaxPlayers,
        String stopKind,
        String stopStage,
        String stopReason,
        String mapStatusCode,
        String mapStatus,
        StressBenchI18n.Lang language,
        EmergencySnapshot emergencySnapshot
    ) {
        RunMetadata(
            String runName,
            String stressBenchVersion,
            String minecraftVersion,
            String loaderName,
            String loaderVersion,
            String bedsheetVersion,
            String modpackId,
            int loadedModCount,
            String scenarioKey,
            String modeDesc,
            boolean manualModeOverride,
            boolean isCustomLadder,
            String ladderKind,
            int startBots,
            int stepBots,
            int maxBots,
            int holdSec,
            int warmupSec,
            int viewDistance,
            int simDistance,
            double targetTickRateStart,
            double targetTickRateMin,
            double targetTickRateMax,
            int maxPlayers,
            boolean allowExceedMaxPlayers,
            String stopKind,
            String stopStage,
            String stopReason,
            String mapStatusCode,
            String mapStatus,
            StressBenchI18n.Lang language
        ) {
            this(runName, stressBenchVersion, minecraftVersion, loaderName, loaderVersion, bedsheetVersion,
                modpackId, loadedModCount, scenarioKey, modeDesc, manualModeOverride, isCustomLadder, ladderKind,
                startBots, stepBots, maxBots, holdSec, warmupSec, viewDistance, simDistance,
                targetTickRateStart, targetTickRateMin, targetTickRateMax, maxPlayers, allowExceedMaxPlayers,
                stopKind, stopStage, stopReason, mapStatusCode, mapStatus, language, null);
        }

        boolean isEmergencyStop() {
            if ("EMERGENCY_GUARD".equalsIgnoreCase(stopKind)) return true;
            if (stopReason != null) {
                String lower = stopReason.toLowerCase(Locale.ROOT);
                if (stopReason.contains("紧急熔断") || lower.contains("emergency 5s guard") || lower.contains("emergency guard")) {
                    return true;
                }
            }
            return emergencySnapshot != null;
        }

        EmergencySnapshot resolvedEmergencySnapshot() {
            if (emergencySnapshot != null) return emergencySnapshot;
            if (isEmergencyStop()) return EmergencySnapshot.unknown(stopStage);
            return null;
        }

        boolean tickRateModified() {
            return Math.abs(targetTickRateMin - 20.0) > 0.05 || Math.abs(targetTickRateMax - 20.0) > 0.05;
        }

        String modeDisplay(StressBenchI18n.Lang lang) {
            try {
                return Scenario.parse(scenarioKey).displayName(lang);
            } catch (Exception e) {
                return modeDesc != null ? modeDesc : scenarioKey;
            }
        }

        String ladderLabel(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (ladderKind != null && ladderKind.startsWith("preset:")) {
                String p = ladderKind.substring("preset:".length());
                return en ? ("Preset (" + p + ")") : ("快捷预设 (" + p + ")");
            }
            return isCustomLadder
                ? (en ? "Custom Ladder" : "自定义阶梯")
                : (en ? "Default Ladder (config/stressbench.toml)" : "默认阶梯 (config/stressbench.toml)");
        }

        static RunMetadata basic(
            StressBenchConfig cfg,
            boolean isCustomLadder,
            String modeDesc,
            int startBots, int stepBots, int maxBots, int holdSec, int warmupSec,
            int viewDistance, int simDistance,
            String stopReason, String mapStatus
        ) {
            String key = extractModeKey(modeDesc);
            return new RunMetadata(
                "", MOD_VERSION, "1.21.1", "NeoForge", "未知", "未知",
                cfg.modpackId != null ? cfg.modpackId : "", -1,
                key, modeDesc, false, isCustomLadder,
                isCustomLadder ? "custom" : "default",
                startBots, stepBots, maxBots, holdSec, warmupSec,
                viewDistance, simDistance, 20.0, 20.0, 20.0,
                0, cfg.allowExceedMaxPlayers,
                "UNKNOWN", "UNKNOWN", stopReason != null ? stopReason : "",
                "UNKNOWN", mapStatus != null ? mapStatus : "未知",
                cfg.resolvedLanguage()
            );
        }

        private static String extractModeKey(String desc) {
            if (desc == null) return "explore";
            String lower = desc.toLowerCase(Locale.ROOT);
            for (Scenario sc : Scenario.values()) {
                if (lower.equals(sc.key) || lower.contains("(" + sc.key + ")")) return sc.key;
            }
            return lower;
        }
    }

    public TierMetrics(
        StressBenchConfig cfg,
        int tierIndex, int targetBots, int activeBots, int realPlayers, String modeName,
        double durationSec, int sampleTicks,
        double tpsAvg, double tpsMin5s,
        double[] tickMsSamples, Trial trial,
        int chunksTotalAvg, int chunksOverworldAvg, int chunksOtherAvg, int chunksDelta,
        int entitiesTotalAvg, int monstersAvg, int mobsAvg, int itemsAvg,
        long heapUsedAvgMB, long heapUsedPeakMB, long heapMaxMB,
        long gcCount, long gcTimeMs,
        double procCpuAvgPct, double procCpuPeakPct, double sysCpuAvgPct, double sysCpuPeakPct
    ) {
        this(cfg, tierIndex, targetBots, activeBots, realPlayers, modeName, durationSec, sampleTicks,
            tpsAvg, tpsMin5s, tickMsSamples, trial,
            chunksTotalAvg, chunksOverworldAvg, chunksOtherAvg, chunksDelta,
            entitiesTotalAvg, monstersAvg, mobsAvg, itemsAvg,
            heapUsedAvgMB, heapUsedPeakMB, heapMaxMB, gcCount, gcTimeMs,
            procCpuAvgPct, procCpuPeakPct, sysCpuAvgPct, sysCpuPeakPct, 20.0, 20.0);
    }

    public TierMetrics(
        StressBenchConfig cfg,
        int tierIndex, int targetBots, int activeBots, int realPlayers, String modeName,
        double durationSec, int sampleTicks,
        double tpsAvg, double tpsMin5s,
        double[] tickMsSamples, Trial trial,
        int chunksTotalAvg, int chunksOverworldAvg, int chunksOtherAvg, int chunksDelta,
        int entitiesTotalAvg, int monstersAvg, int mobsAvg, int itemsAvg,
        long heapUsedAvgMB, long heapUsedPeakMB, long heapMaxMB,
        long gcCount, long gcTimeMs,
        double procCpuAvgPct, double procCpuPeakPct, double sysCpuAvgPct, double sysCpuPeakPct,
        double targetTickRateMin, double targetTickRateMax
    ) {
        this.tierIndex = tierIndex;
        this.targetBots = targetBots;
        this.activeBots = activeBots;
        this.realPlayers = realPlayers;
        this.modeName = modeName;
        this.durationSec = durationSec;
        this.sampleTicks = sampleTicks;
        // Preserve real uncapped observed TPS (e.g. 40 TPS speed-adjusted runs).
        this.tpsAvg = Double.isFinite(tpsAvg) ? Math.max(0.0, tpsAvg) : 0.0;
        this.tpsMin5s = Double.isFinite(tpsMin5s) ? Math.max(0.0, tpsMin5s) : Double.NaN;
        this.targetTickRateMin = Double.isFinite(targetTickRateMin) ? targetTickRateMin : 20.0;
        this.targetTickRateMax = Double.isFinite(targetTickRateMax) ? targetTickRateMax : 20.0;

        if (tickMsSamples.length == 0) {
            this.msptAvg = 0;
            this.msptP50 = 0;
            this.msptP95 = 0;
            this.msptP99 = 0;
            this.msptMax = 0;
            this.over50Pct = 0;
        } else {
            double[] sorted = Arrays.copyOf(tickMsSamples, tickMsSamples.length);
            Arrays.sort(sorted);
            double sum = 0;
            int over50 = 0;
            for (double v : sorted) {
                sum += v;
                if (v > 50.0) over50++;
            }
            this.msptAvg = sum / sorted.length;
            this.msptP50 = percentile(sorted, 0.50);
            this.msptP95 = percentile(sorted, 0.95);
            this.msptP99 = percentile(sorted, 0.99);
            this.msptMax = sorted[sorted.length - 1];
            this.over50Pct = (over50 * 100.0) / sorted.length;
        }
        this.trial = trial;
        double[] intervals = trial.gaps().clone();
        Arrays.sort(intervals);
        gapMeanMs = Arrays.stream(intervals).average().orElse(Double.NaN);
        gapP95Ms = intervals.length == 0 ? Double.NaN : percentile(intervals, 0.95);

        this.chunksTotalAvg = chunksTotalAvg;
        this.chunksOverworldAvg = chunksOverworldAvg;
        this.chunksOtherAvg = chunksOtherAvg;
        this.chunksDelta = chunksDelta;
        this.chunksPerSec = durationSec > 0.1 ? (chunksDelta / durationSec) : 0.0;

        this.entitiesTotalAvg = entitiesTotalAvg;
        this.monstersAvg = monstersAvg;
        this.mobsAvg = mobsAvg;
        this.itemsAvg = itemsAvg;

        this.heapUsedAvgMB = heapUsedAvgMB;
        this.heapUsedPeakMB = heapUsedPeakMB;
        this.heapMaxMB = Math.max(1L, heapMaxMB);
        this.heapPeakPct = (heapUsedPeakMB * 100.0) / this.heapMaxMB;

        this.gcCount = gcCount;
        this.gcTimeMs = gcTimeMs;
        this.gcOverheadPct = durationSec > 0.1 ? (gcTimeMs / (durationSec * 1000.0) * 100.0) : 0.0;

        this.procCpuAvgPct = procCpuAvgPct;
        this.procCpuPeakPct = procCpuPeakPct;
        this.sysCpuAvgPct = sysCpuAvgPct;
        this.sysCpuPeakPct = sysCpuPeakPct;

        boolean isOptimal = this.msptP95 <= cfg.optimalMaxMsptP95
            && this.tpsAvg >= cfg.optimalMinTps
            && this.gcOverheadPct < 5.0
            && this.heapPeakPct < 85.0;
        boolean isAcceptable = this.msptAvg <= cfg.acceptableMaxMsptAvg
            && this.tpsAvg >= cfg.acceptableMinTps
            && this.heapPeakPct < 92.0;

        if (isOptimal) {
            this.grade = Grade.OPTIMAL;
        } else if (isAcceptable) {
            this.grade = Grade.ACCEPTABLE;
        } else {
            this.grade = Grade.OVERLOADED;
        }

        this.severeOverload = this.msptAvg > 55.0 || this.tpsAvg < 16.0 || this.heapPeakPct > 92.0;
        this.emergencyOverload = LoadGuard.emergency(this.tpsAvg, this.msptAvg, this.heapPeakPct);
    }

    boolean isSpeedAdjusted() {
        return Math.abs(targetTickRateMin - 20.0) > 0.05 || Math.abs(targetTickRateMax - 20.0) > 0.05;
    }

    /** General metric-driven severe tick spike detector (no hardcoded cases). */
    boolean isSevereSpike() {
        return msptMax >= 250.0
            || (msptMax >= 100.0 && msptMax >= Math.max(3.0 * msptP95, msptP95 + 50.0));
    }

    /** General metric-driven transient 5-second TPS dip detector (distinguished from steady overload). */
    boolean isWindowTpsDrop() {
        if (!Double.isFinite(tpsMin5s)) return false;
        if (isSpeedAdjusted()) return (tpsAvg - tpsMin5s) >= 2.0;
        return (tpsAvg - tpsMin5s) >= 2.0 || (grade != Grade.OVERLOADED && tpsMin5s < 18.0);
    }

    String effectiveGradeLabel(StressBenchI18n.Lang lang) {
        return effectiveGradeLabel(lang, false);
    }

    String effectiveGradeLabel(StressBenchI18n.Lang lang, boolean runSpeedAdjusted) {
        if (!trial.complete()) {
            return StressBenchI18n.t(lang, "grade.incomplete");
        }
        if (isSpeedAdjusted() || runSpeedAdjusted) {
            return StressBenchI18n.t(lang, "grade.speed_adjusted");
        }
        return grade.localized(lang);
    }

    private static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) return 0.0;
        int idx = (int) Math.ceil(p * sorted.length) - 1;
        if (idx < 0) idx = 0;
        if (idx >= sorted.length) idx = sorted.length - 1;
        return sorted[idx];
    }

    public static class Verdict {
        public final int optimalBots;
        public final int maxBots;
        public final int verifiedOptimalBots;
        public final int verifiedMaxBots;
        public final int minTestedBots;
        public final int configuredMaxBots;
        public final boolean hasSpikeRiskInOptimal;
        public final boolean hasSpikeRiskInAcceptable;
        public final boolean anySevereSpike;
        public final boolean anyWindowDrop;
        public final double worstMaxTickMs;
        public final double worstMin5sTps;
        public final int worstSpikeBots;
        public final boolean speedAdjusted;
        public final double targetTickRateMin;
        public final double targetTickRateMax;
        public final List<TierSummary> summaries;
        public final List<TierMetrics> rawTiers;
        public final String bottleneckSummary;

        public String optimalBotText() {
            return optimalBotText(StressBenchI18n.Lang.ZH_CN);
        }

        public String optimalBotText(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (speedAdjusted) {
                return en
                    ? "N/A (speed-adjusted experiment, non-20 TPS)"
                    : "不适用（调速实验，非标准 20 TPS）";
            }
            if (optimalBots > 0) return optimalBots + (en ? " bots" : " 假人");
            if (minTestedBots > 0) {
                return en
                    ? ("None passed (lowest tested " + minTestedBots + " bots failed; 1-" + (minTestedBots - 1) + " untested)")
                    : ("本轮无达标档位（最低已测档 " + minTestedBots + " 假人未通过；"
                        + (minTestedBots > 1 ? "1–" + (minTestedBots - 1) + " 假人范围未测" : "更低负载未测") + "）");
            }
            return en ? "No complete valid data" : "无完整有效数据";
        }

        public String maxBotText() {
            return maxBotText(StressBenchI18n.Lang.ZH_CN);
        }

        public String maxBotText(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (speedAdjusted) {
                return en
                    ? "N/A (speed-adjusted experiment, non-20 TPS)"
                    : "不适用（调速实验，非标准 20 TPS）";
            }
            if (maxBots > 0) return maxBots + (en ? " bots" : " 假人");
            if (minTestedBots > 0) {
                return en
                    ? ("None passed (lowest tested " + minTestedBots + " bots failed; 1-" + (minTestedBots - 1) + " untested)")
                    : ("本轮无达标档位（最低已测档 " + minTestedBots + " 假人未通过；"
                        + (minTestedBots > 1 ? "1–" + (minTestedBots - 1) + " 假人范围未测" : "更低负载未测") + "）");
            }
            return en ? "No complete valid data" : "无完整有效数据";
        }

        String verifiedOptimalText(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (speedAdjusted) return en ? "N/A (speed-adjusted)" : "不适用（调速实验）";
            if (verifiedOptimalBots > 0) return verifiedOptimalBots + (en ? " bots" : " 假人");
            return en ? "Not repeat-verified yet" : "尚未完成重复验证";
        }

        String verifiedAcceptableText(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (speedAdjusted) return en ? "N/A (speed-adjusted)" : "不适用（调速实验）";
            if (verifiedMaxBots > 0) return verifiedMaxBots + (en ? " bots" : " 假人");
            return en ? "Not repeat-verified yet" : "尚未完成重复验证";
        }

        String optimalCaveat(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (speedAdjusted) {
                return en
                    ? String.format(Locale.ROOT, "Target rate %.1f-%.1f TPS", targetTickRateMin, targetTickRateMax)
                    : String.format(Locale.ROOT, "目标速率 %.1f–%.1f TPS", targetTickRateMin, targetTickRateMax);
            }
            if (optimalBots <= 0) {
                return en ? "Do not treat a failed starting tier as a capacity ceiling."
                          : "不能将首档未通过当成实测上限，请降低起始人数复测。";
            }
            List<String> notes = new ArrayList<>();
            if (hasSpikeRiskInOptimal) notes.add(en ? "has spike/5s-dip risk" : "含尖峰/掉速风险");
            if (verifiedOptimalBots < optimalBots) notes.add(verificationReason(optimalBots, lang));
            if (notes.isEmpty()) return en ? "Repeat-verified & clean" : "已通过重复验证，未见明显尖峰";
            return (en ? "Caution: " : "注意: ") + String.join(en ? ", " : "、", notes);
        }

        private String verificationReason(int bots, StressBenchI18n.Lang lang) {
            for (TierSummary tier : summaries) {
                if (tier.target() == bots) return tier.quality();
            }
            return lang.isEnglish() ? "not repeat-verified" : "未通过重复验证";
        }

        String acceptableCaveat(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (speedAdjusted) {
                return en
                    ? "Restore /tick rate 20 before evaluating standard server capacity."
                    : "如需正式评估常规服承载上限，请恢复默认 /tick rate 20 后复测。";
            }
            if (maxBots <= 0) {
                return en ? "Lower start bots to measure passing range."
                          : "请降低起始人数或缩短视距后再测。";
            }
            List<String> notes = new ArrayList<>();
            if (hasSpikeRiskInAcceptable) notes.add(en ? "has spike/5s-dip risk" : "含尖峰/掉速风险");
            if (verifiedMaxBots < maxBots) notes.add(verificationReason(maxBots, lang));
            if (notes.isEmpty()) return en ? "Repeat-verified & clean" : "已通过重复验证";
            return (en ? "Caution: " : "注意: ") + String.join(en ? ", " : "、", notes);
        }

        String worstTailHeadline(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (rawTiers.isEmpty()) return "NA";
            return String.format(Locale.ROOT, en
                ? "Max %.1f ms (@%db) / Min5s %s"
                : "最长 %.1f ms (%d人档) / 低5s %s",
                worstMaxTickMs, worstSpikeBots, number(worstMin5sTps));
        }

        private final int plannedRounds;
        private final double effectiveHoldSec;
        private final boolean needsLongerHold;
        private final boolean needsMoreRepeats;

        public Verdict(List<TierMetrics> tiers, int configuredMaxBots, StressBenchConfig cfg) {
            this(tiers, configuredMaxBots, cfg, StressBenchI18n.Lang.ZH_CN, false, 20.0, 20.0, null);
        }

        public Verdict(List<TierMetrics> tiers, int configuredMaxBots, StressBenchConfig cfg, StressBenchI18n.Lang lang) {
            this(tiers, configuredMaxBots, cfg, lang, false, 20.0, 20.0, null);
        }

        public Verdict(
            List<TierMetrics> tiers, int configuredMaxBots, StressBenchConfig cfg, StressBenchI18n.Lang lang,
            boolean forceSpeedAdjusted, double rateMin, double rateMax
        ) {
            this(tiers, configuredMaxBots, cfg, lang, forceSpeedAdjusted, rateMin, rateMax, null);
        }

        Verdict(
            List<TierMetrics> tiers, int configuredMaxBots, StressBenchConfig cfg, StressBenchI18n.Lang lang,
            boolean forceSpeedAdjusted, double rateMin, double rateMax, RunMetadata meta
        ) {
            this.rawTiers = List.copyOf(tiers);
            this.configuredMaxBots = configuredMaxBots;
            this.plannedRounds = Math.max(1, cfg.samplesPerTier);
            double minCompletedHold = Double.POSITIVE_INFINITY;
            for (TierMetrics t : tiers) {
                if (t.trial.complete()) minCompletedHold = Math.min(minCompletedHold, t.durationSec);
            }
            if (meta != null && meta.holdSec() > 0) {
                this.effectiveHoldSec = meta.holdSec();
            } else if (Double.isFinite(minCompletedHold)) {
                this.effectiveHoldSec = minCompletedHold;
            } else {
                this.effectiveHoldSec = cfg.defaultHoldSeconds;
            }
            double minRate = Double.isFinite(rateMin) ? rateMin : 20.0;
            double maxRate = Double.isFinite(rateMax) ? rateMax : 20.0;
            boolean anyTierSpeedAdjusted = false;
            for (TierMetrics t : tiers) {
                minRate = Math.min(minRate, t.targetTickRateMin);
                maxRate = Math.max(maxRate, t.targetTickRateMax);
                if (t.isSpeedAdjusted()) anyTierSpeedAdjusted = true;
            }
            this.targetTickRateMin = minRate;
            this.targetTickRateMax = maxRate;
            this.speedAdjusted = forceSpeedAdjusted || anyTierSpeedAdjusted
                || Math.abs(minRate - 20.0) > 0.05 || Math.abs(maxRate - 20.0) > 0.05;
            this.summaries = TierSummary.summarize(tiers, cfg.samplesPerTier, lang, this.speedAdjusted);
            this.needsLongerHold = this.effectiveHoldSec < 30.0 || summaries.stream().anyMatch(TierSummary::shortTest);
            this.needsMoreRepeats = this.plannedRounds < 3 || summaries.stream().anyMatch(TierSummary::insufficientRepeats);

            int opt = 0, max = 0, vOpt = 0, vMax = 0, min = Integer.MAX_VALUE;
            boolean spikeOpt = false, spikeAcc = false, anySpike = false, anyDrop = false;
            double maxTick = 0.0, min5s = Double.NaN;
            int maxTickBots = 0;

            for (var s : summaries) {
                if (s.maxTickMs() >= maxTick) {
                    maxTick = s.maxTickMs();
                    maxTickBots = s.target();
                }
                if (Double.isFinite(s.min5sTps())) {
                    min5s = Double.isNaN(min5s) ? s.min5sTps() : Math.min(min5s, s.min5sTps());
                }
                if (s.hasSevereSpike()) anySpike = true;
                if (s.hasWindowDrop()) anyDrop = true;
                if (!s.valid()) continue;

                min = Math.min(min, s.target());
                if (!this.speedAdjusted) {
                    if (s.worst() == Grade.OPTIMAL) {
                        opt = Math.max(opt, s.target());
                        if (s.hasStutterRisk()) spikeOpt = true;
                        if (s.repeatVerified()) vOpt = Math.max(vOpt, s.target());
                    }
                    if (s.worst() != Grade.OVERLOADED) {
                        max = Math.max(max, s.target());
                        if (s.hasStutterRisk()) spikeAcc = true;
                        if (s.repeatVerified()) vMax = Math.max(vMax, s.target());
                    }
                }
            }

            this.optimalBots = this.speedAdjusted ? 0 : opt;
            this.maxBots = this.speedAdjusted ? 0 : max;
            this.verifiedOptimalBots = this.speedAdjusted ? 0 : vOpt;
            this.verifiedMaxBots = this.speedAdjusted ? 0 : vMax;
            this.minTestedBots = (min == Integer.MAX_VALUE) ? 0 : min;
            this.hasSpikeRiskInOptimal = spikeOpt;
            this.hasSpikeRiskInAcceptable = spikeAcc;
            this.anySevereSpike = anySpike;
            this.anyWindowDrop = anyDrop;
            this.worstMaxTickMs = maxTick;
            this.worstMin5sTps = min5s;
            this.worstSpikeBots = maxTickBots;

            this.bottleneckSummary = buildBottleneckSummary(lang, meta);
        }

        private static boolean hasAnyAfk(TierMetrics t) {
            return t.trial.afkBots() > 0 || t.trial.warmup().afkBots() > 0 || t.trial.afkSeen() > 0;
        }

        private record ObservedAfkRoles(boolean sawStationary, boolean sawWalking, boolean sawUnknown) {
            boolean any() {
                return sawStationary || sawWalking || sawUnknown;
            }
            boolean stationaryOnly() {
                return sawStationary && !sawWalking && !sawUnknown;
            }
            boolean walkingOnly() {
                return sawWalking && !sawStationary && !sawUnknown;
            }
            boolean bothKnown() {
                return sawStationary && sawWalking && !sawUnknown;
            }
        }

        private static ObservedAfkRoles collectObservedAfkRoles(List<TierMetrics> tiers) {
            boolean stat = false, walk = false, unk = false;
            for (TierMetrics t : tiers) {
                Trial tr = t.trial;
                List<AlertMonitor.AfkKind> activeKinds = new ArrayList<>(3);
                if (tr.warmup().afkBots() > 0) activeKinds.add(tr.warmup().afkKind());
                if (tr.afkBots() > 0) activeKinds.add(tr.holdAfkKind());
                if (tr.afkSeen() > 0 && tr.afkBots() <= 0 && tr.warmup().afkBots() <= 0) {
                    activeKinds.add(tr.everAfkKind());
                }
                for (AlertMonitor.AfkKind k : activeKinds) {
                    if (k == AlertMonitor.AfkKind.STATIONARY_ONLY) stat = true;
                    else if (k == AlertMonitor.AfkKind.WALKING_ONLY) walk = true;
                    else if (k == AlertMonitor.AfkKind.BOTH) { stat = true; walk = true; }
                    else if (k == AlertMonitor.AfkKind.UNKNOWN_ROLE) unk = true;
                }
            }
            return new ObservedAfkRoles(stat, walk, unk);
        }

        private static String interruptCause(boolean en, RunMetadata meta) {
            if (meta == null) return en ? "early interruption" : "采样提前中断";
            if (meta.isEmergencyStop()) return en ? "emergency guard" : "紧急熔断";
            String kind = meta.stopKind() != null ? meta.stopKind().toUpperCase(Locale.ROOT) : "";
            return switch (kind) {
                case "MANUAL_STOP" -> en ? "manual stop" : "管理员手动停止";
                case "POPULATION_SHORTFALL" -> en ? "bot count shortfall" : "采样人数不足";
                case "SERVER_STOPPING" -> en ? "server shutdown" : "服务器关闭";
                case "LAST_TIER_OVERLOADED" -> en ? "final-tier overload" : "末档过载";
                case "AUTO_OVERLOAD_STOP" -> en ? "consecutive-tier overload stop" : "连续过载自动停止";
                case "SLOT_LIMIT_PROTECTED" -> en ? "player-slot protection" : "名额保护";
                default -> en ? "early interruption" : "采样提前中断";
            };
        }

        private static String retestSamplingAdvice(boolean en, boolean holdShort, boolean repeatsLow) {
            if (holdShort && repeatsLow) {
                return en
                    ? "extend hold_seconds to >= 30-45s, set samples_per_tier >= 3, and profile during HOLD"
                    : "建议将单轮采样延长至 30–45s、每档设为 samples_per_tier >= 3，并结合剖析复核";
            }
            if (holdShort) {
                return en
                    ? "extend hold_seconds to >= 30-45s and profile during HOLD"
                    : "建议将单轮采样延长至 30–45s 并结合剖析复核";
            }
            if (repeatsLow) {
                return en
                    ? "set samples_per_tier >= 3 and profile during HOLD"
                    : "建议将每档轮数设为 samples_per_tier >= 3 并结合剖析复核";
            }
            return en
                ? "capture JFR, safepoint logs, or Spark (--only-ticks-over 100) during HOLD to isolate the stall path"
                : "在正式采样阶段结合 JFR、安全点日志或 Spark（--only-ticks-over 100）定位具体卡顿路径";
        }

        private TierSummary findInterruptedTier() {
            TierSummary found = null;
            for (TierSummary s : summaries) {
                if (!s.valid() && (s.anyTruncated() || s.rounds() < s.plannedRounds())) {
                    found = s;
                }
            }
            return found;
        }

        private String buildBottleneckSummary(StressBenchI18n.Lang lang, RunMetadata meta) {
            boolean en = lang.isEnglish();
            if (speedAdjusted) {
                return en
                    ? String.format(Locale.ROOT,
                        "Speed-adjusted experiment (target tick rate %.1f-%.1f TPS != 20.0). Raw metrics are preserved for reference, excluded from standard 20 TPS capacity verdicts; low TPS under deliberate rate limiting does not indicate hardware exhaustion.",
                        targetTickRateMin, targetTickRateMax)
                    : String.format(Locale.ROOT,
                        "本次为调速实验（目标 Tick 速率 %.1f–%.1f TPS，非默认 20.0 TPS）。原始实测数据已完整保留，不计入标准 20 TPS 流畅/可用容量结论；人为限速造成的低 TPS 不应归因于服务器硬件性能不足。",
                        targetTickRateMin, targetTickRateMax);
            }
            if (summaries.isEmpty()) {
                return en
                    ? "No complete valid tiers recorded. Check active bot count, walker displacement, and sampling completion."
                    : "没有完整有效的档位，请检查人数、行走位移和采样是否提前中断。";
            }
            TierSummary interrupted = findInterruptedTier();
            if (anySevereSpike) {
                String advice = retestSamplingAdvice(en, needsLongerHold, needsMoreRepeats);
                if (interrupted != null) {
                    int unrun = Math.max(0, interrupted.plannedRounds() - interrupted.rounds());
                    int attemptedRound = rawTiers.stream()
                        .filter(t -> t.tierIndex == interrupted.index())
                        .mapToInt(t -> t.trial.round())
                        .max().orElse(interrupted.rounds());
                    String cause = interruptCause(en, meta);
                    if (unrun > 0) {
                        return en
                            ? String.format(Locale.ROOT,
                                "Severe single-tick spike observed (max tick %.2f ms at %d bots, min 5s TPS %s); tier %d bots aborted in round %d/%d due to %s with %d planned round(s) unexecuted. Prioritize profiling (%s) and do not increase bot load until the stall is resolved.",
                                worstMaxTickMs, worstSpikeBots, number(worstMin5sTps),
                                interrupted.target(), attemptedRound, interrupted.plannedRounds(), cause, unrun, advice)
                            : String.format(Locale.ROOT,
                                "存在明显单 Tick 尖峰风险（%d 人档最长单 Tick 达 %.2f ms，最低 5 秒 TPS %s）；%d 人档在第 %d/%d 轮因%s中断，剩余 %d 轮未执行。请优先%s，排查前勿继续提高人数加压。",
                                worstSpikeBots, worstMaxTickMs, number(worstMin5sTps),
                                interrupted.target(), attemptedRound, interrupted.plannedRounds(), cause, unrun, advice);
                    }
                    return en
                        ? String.format(Locale.ROOT,
                            "Severe single-tick spike observed (max tick %.2f ms at %d bots, min 5s TPS %s); tier %d bots aborted in round %d/%d due to %s. Prioritize profiling (%s) and do not increase bot load until the stall is resolved.",
                            worstMaxTickMs, worstSpikeBots, number(worstMin5sTps),
                            interrupted.target(), attemptedRound, interrupted.plannedRounds(), cause, advice)
                        : String.format(Locale.ROOT,
                            "存在明显单 Tick 尖峰风险（%d 人档最长单 Tick 达 %.2f ms，最低 5 秒 TPS %s）；%d 人档在第 %d/%d 轮因%s中断。请优先%s，排查前勿继续提高人数加压。",
                            worstSpikeBots, worstMaxTickMs, number(worstMin5sTps),
                            interrupted.target(), attemptedRound, interrupted.plannedRounds(), cause, advice);
                }
                return en
                    ? String.format(Locale.ROOT,
                        "Severe single-tick spike observed (max tick %.2f ms at %d bots, min 5s TPS %s). Averages/P95 alone cannot rule out transient freezes; %s.",
                        worstMaxTickMs, worstSpikeBots, number(worstMin5sTps), advice)
                    : String.format(Locale.ROOT,
                        "存在明显单 Tick 尖峰风险（%d 人档最长单 Tick 达 %.2f ms，最低 5 秒 TPS %s）。平均 TPS 与 P95 不能排除瞬时卡顿，%s。",
                        worstSpikeBots, worstMaxTickMs, number(worstMin5sTps), advice);
            }
            if (anyWindowDrop) {
                String advice = retestSamplingAdvice(en, needsLongerHold, needsMoreRepeats);
                if (interrupted != null && interrupted.rounds() < interrupted.plannedRounds()) {
                    int unrun = interrupted.plannedRounds() - interrupted.rounds();
                    String cause = interruptCause(en, meta);
                    return en
                        ? String.format(Locale.ROOT,
                            "5s TPS dip observed (min 5s TPS %s); tier %d bots stopped in round %d/%d due to %s (%d planned round(s) unexecuted). Prioritize investigating the drop (%s) and do not push higher load.",
                            number(worstMin5sTps), interrupted.target(), interrupted.rounds(), interrupted.plannedRounds(), cause, unrun, advice)
                        : String.format(Locale.ROOT,
                            "存在 5 秒窗口掉速风险（最低 5 秒 TPS %s）；%d 人档在第 %d/%d 轮因%s中断，剩余 %d 轮未执行。请优先%s，排查前勿继续提高人数加压。",
                            number(worstMin5sTps), interrupted.target(), interrupted.rounds(), interrupted.plannedRounds(), cause, unrun, advice);
                }
                return en
                    ? String.format(Locale.ROOT,
                        "Short-term 5s TPS dip observed (min 5s TPS %s) despite acceptable average TPS; %s.",
                        number(worstMin5sTps), advice)
                    : String.format(Locale.ROOT,
                        "存在短时 5 秒窗口掉速风险（最低 5 秒 TPS %s），%s。",
                        number(worstMin5sTps), advice);
            }
            if (minTestedBots == 0) {
                return en
                    ? "No complete valid tiers recorded. Check active bot count, walker displacement, and sampling completion."
                    : "没有完整有效的档位，请检查人数、行走位移和采样是否提前中断。";
            }
            if (summaries.stream().anyMatch(t -> !t.valid())) {
                return en
                    ? "Some tiers were truncated or invalid and were excluded from passing results."
                    : "存在无效或未完成的档位，已从达标统计中排除。";
            }
            if (summaries.stream().anyMatch(t -> t.worst() == Grade.OVERLOADED)) {
                return en
                    ? "Overload reached on tested tiers. Retest with identical world seed/settings and use a tick profiler (e.g. Spark) before attributing root cause."
                    : "部分档位已触发过载。请按相同场景与种子复测，并结合性能剖析工具定位具体耗时路径，勿凭单项指标断言根因。";
            }
            if (summaries.stream().anyMatch(TierSummary::mixedLoad)) {
                boolean anyLowDisp = rawTiers.stream().anyMatch(t -> t.trial.walkers() > t.trial.moved());
                ObservedAfkRoles afkRoles = collectObservedAfkRoles(rawTiers);
                boolean anyNonAfkInterf = rawTiers.stream().anyMatch(t ->
                    t.realPlayers > 0 || t.trial.externalFakes() > 0 || t.trial.flyEvents() > 0
                        || t.trial.warmup().flyEvents() > 0);
                if (!anyLowDisp && !anyNonAfkInterf && afkRoles.any()) {
                    if (afkRoles.stationaryOnly()) {
                        return en
                            ? "Stationary bot(s) triggered AFK while all walking bots met net displacement; per strict AFK interference rules these tiers are not marked repeat-verified."
                            : "部分档位检测到驻留假人触发挂机(AFK)，同轮步行假人起止位移均已达标；按不放宽 AFK 干扰规则暂不计入重复验证，请核对挂机插件配置后复核。";
                    }
                    if (afkRoles.walkingOnly()) {
                        return en
                            ? "Registered walking bot(s) triggered AFK during the run; per strict AFK interference rules these tiers are not marked repeat-verified."
                            : "部分档位检测到步行假人触发挂机(AFK)；按不放宽 AFK 干扰规则暂不计入重复验证，请排查中途停滞原因后复核。";
                    }
                    if (afkRoles.bothKnown()) {
                        return en
                            ? "Both walking and stationary bots triggered AFK during the run; per strict AFK interference rules these tiers are not marked repeat-verified."
                            : "部分档位同时检测到步行与驻留假人触发挂机(AFK)；按不放宽 AFK 干扰规则暂不计入重复验证。";
                    }
                    return en
                        ? "Bot AFK alerts were recorded on some tiers; per strict AFK interference rules these tiers are not marked repeat-verified."
                        : "部分档位记录到假人挂机(AFK)告警；按不放宽 AFK 干扰规则暂不计入重复验证。";
                }
                if (anyLowDisp && !afkRoles.any() && !anyNonAfkInterf) {
                    return en
                        ? "Low net walker displacement (<1 block start-to-end) observed on some tiers; small net distance alone does not prove continuous blockage—inspect route and retest."
                        : "部分档位检测到步行假人起止水平净位移不足 1 格（首尾位移小不等于已证实全程受阻），请结合出生点与路线核查后复测。";
                }
                if (!anyLowDisp) {
                    return en
                        ? "Some tiers recorded external or alert interference; review the behavior table and retest before estimating capacity."
                        : "部分档位记录到在线干扰或告警，请查看行为表排查后复测再评估容量。";
                }
                return en
                    ? "Some tiers recorded both interference/AFK and low net walker displacement (<1 block start-to-end). Retest before estimating capacity."
                    : "部分档位同时存在干扰/挂机(AFK)与步行假人起止位移不足 1 格，请排查后复测再评估容量。";
            }
            if (maxBots >= configuredMaxBots) {
                return en
                    ? "Highest planned tier passed configured thresholds; upper load ceiling was not reached."
                    : "已测最高档达标，尚未触及服务器负载上限。";
            }
            return en ? "Only complete valid tiers are counted." : "仅统计已完成的有效档位。";
        }

        List<String> diagnostics(StressBenchI18n.Lang lang, RunMetadata meta) {
            boolean en = lang.isEnglish();
            List<String> lines = new ArrayList<>();
            lines.add(bottleneckSummary);

            if (!speedAdjusted && meta != null && meta.tickRateModified()) {
                lines.add(en
                    ? String.format(Locale.ROOT,
                        "Target tick rate was modified during this run (%.1f–%.1f TPS instead of 20.0). Low TPS under deliberate rate limiting does not indicate hardware exhaustion.",
                        meta.targetTickRateMin(), meta.targetTickRateMax())
                    : String.format(Locale.ROOT,
                        "本次测试期间目标 Tick 速率曾被调整（实测 %.1f–%.1f TPS，非默认 20.0 TPS），人为限速造成的低 TPS 不应归因于服务器硬件性能不足。",
                        meta.targetTickRateMin(), meta.targetTickRateMax()));
            }

            for (TierSummary s : summaries) {
                if (s.hasSevereSpike() || s.hasWindowDrop()) {
                    TierMetrics worstRound = rawTiers.stream()
                        .filter(t -> t.tierIndex == s.index())
                        .max((a, b) -> Double.compare(a.msptMax, b.msptMax))
                        .orElse(null);
                    String context = worstRound == null ? "" : (en
                        ? String.format(Locale.ROOT, " Observed alongside GC %d/%dms, chunks %+d, proc CPU %.1f%%.",
                            worstRound.gcCount, worstRound.gcTimeMs, worstRound.chunksDelta, worstRound.procCpuAvgPct)
                        : String.format(Locale.ROOT, " 同期观测：GC %d 次共 %d ms、区块净增 %+d、进程 CPU 均值 %.1f%%。",
                            worstRound.gcCount, worstRound.gcTimeMs, worstRound.chunksDelta, worstRound.procCpuAvgPct));

                    boolean tierInterrupted = !s.valid() && (s.anyTruncated() || s.rounds() < s.plannedRounds());
                    boolean tierShort = s.shortTest() || effectiveHoldSec < 30.0;
                    boolean tierLowRepeats = s.insufficientRepeats() || s.plannedRounds() < 3;
                    String actionAdvice = retestSamplingAdvice(en, tierShort, tierLowRepeats);

                    if (tierInterrupted) {
                        long completedCount = rawTiers.stream()
                            .filter(t -> t.tierIndex == s.index() && t.trial.complete()).count();
                        int attemptedRound = rawTiers.stream()
                            .filter(t -> t.tierIndex == s.index()).mapToInt(t -> t.trial.round()).max().orElse(s.rounds());
                        int unrun = Math.max(0, s.plannedRounds() - s.rounds());
                        String cause = interruptCause(en, meta);
                        String roundDescEn = String.format(Locale.ROOT,
                            "%d/%d complete; round %d/%d interrupted at %.1fs by %s%s",
                            completedCount, s.plannedRounds(), attemptedRound, s.plannedRounds(), s.minDurationSec(), cause,
                            unrun > 0 ? (", " + unrun + " planned round(s) unexecuted") : "");
                        String roundDescZh = String.format(Locale.ROOT,
                            "已完成 %d/%d 轮，第 %d/%d 轮在 %.1fs 因%s中断%s",
                            completedCount, s.plannedRounds(), attemptedRound, s.plannedRounds(), s.minDurationSec(), cause,
                            unrun > 0 ? ("，剩余 " + unrun + " 轮未执行") : "");
                        lines.add(en
                            ? String.format(Locale.ROOT,
                                "Tier %d bots (%s): Avg TPS %.2f, Min 5s TPS %s, MSPT P95 %.2f ms, P99 %.2f ms, Max Tick %.2f ms (>50ms: %.2f%%).%s Priority: %s, and do not push higher bot load before resolving the spike.",
                                s.target(), roundDescEn, s.tpsMinimum(), number(s.min5sTps()),
                                s.p95Maximum(), s.p99Maximum(), s.maxTickMs(), s.maxOver50Pct(), context, actionAdvice)
                            : String.format(Locale.ROOT,
                                "%d 假人档（%s）：平均 TPS %.2f、最低 5 秒 TPS %s、MSPT P95 %.2f ms、P99 %.2f ms、最长 Tick %.2f ms（超 50ms 占 %.2f%%）。%s请优先%s，排查前不要继续提高人数加压。",
                                s.target(), roundDescZh, s.tpsMinimum(), number(s.min5sTps()),
                                s.p95Maximum(), s.p99Maximum(), s.maxTickMs(), s.maxOver50Pct(), context, actionAdvice));
                    } else {
                        lines.add(en
                            ? String.format(Locale.ROOT,
                                "Tier %d bots (%d/%d round, min %.1fs): Avg TPS %.2f, Min 5s TPS %s, MSPT P95 %.2f ms, P99 %.2f ms, Max Tick %.2f ms (>50ms: %.2f%%).%s Aggregate metrics alone cannot pinpoint the exact cause of a transient spike; %s.",
                                s.target(), s.rounds(), s.plannedRounds(), s.minDurationSec(),
                                s.tpsMinimum(), number(s.min5sTps()), s.p95Maximum(), s.p99Maximum(), s.maxTickMs(), s.maxOver50Pct(), context, actionAdvice)
                            : String.format(Locale.ROOT,
                                "%d 假人档（%d/%d 轮，采样 %.1fs）：平均 TPS %.2f、最低 5 秒 TPS %s、MSPT P95 %.2f ms、P99 %.2f ms、最长 Tick %.2f ms（超 50ms 占 %.2f%%）。%s单靠汇总指标无法确定瞬时尖峰的唯一根因，%s。",
                                s.target(), s.rounds(), s.plannedRounds(), s.minDurationSec(),
                                s.tpsMinimum(), number(s.min5sTps()), s.p95Maximum(), s.p99Maximum(), s.maxTickMs(), s.maxOver50Pct(), context, actionAdvice));
                    }
                }
            }

            ObservedAfkRoles afkRoles = collectObservedAfkRoles(rawTiers);
            boolean anyLowDisp = rawTiers.stream().anyMatch(t -> t.trial.walkers() > t.trial.moved());
            if (afkRoles.any()) {
                if (afkRoles.stationaryOnly()) {
                    lines.add(anyLowDisp
                        ? (en
                            ? "Behavior note: registered stationary bot(s) triggered AFK detection (alongside low net walker displacement on walking bots); tiers with AFK remain flagged under strict verification rules."
                            : "行为说明：已注册的驻留假人触发了插件挂机(AFK)记录（同时存在步行假人起止净位移不足 1 格）；按不放宽 AFK 干扰规则相关档位仍需复核。")
                        : (en
                            ? "Behavior distinction: registered stationary bot(s) triggered AFK detection while all walking bots met the >=1 block net displacement threshold; tiers with AFK remain flagged under strict verification rules."
                            : "行为区分：已注册的驻留假人原地停留触发了插件挂机(AFK)记录，同轮步行假人起止水平位移均已达标；按不放宽 AFK 干扰规则相关档位仍需复核。"));
                } else if (afkRoles.walkingOnly()) {
                    lines.add(en
                        ? "Behavior note: registered walking bot(s) triggered AFK detection; even when start-to-end net displacement meets >=1 block, walking bots experienced prolonged inactivity during sampling. Tiers remain flagged under strict verification rules."
                        : "行为提示：已注册的步行假人触发了插件挂机(AFK)记录；即使起止水平净位移达到 1 格，采样期间仍出现长时间停滞，按不放宽 AFK 干扰规则相关档位仍需复核。");
                } else if (afkRoles.bothKnown()) {
                    lines.add(en
                        ? "Behavior note: both registered walking and stationary bots triggered AFK detection during this run; tiers with AFK remain flagged under strict verification rules."
                        : "行为提示：本次运行中已注册的步行假人与驻留假人均触发了插件挂机(AFK)记录；按不放宽 AFK 干扰规则相关档位仍需复核。");
                } else {
                    lines.add(en
                        ? "Behavior note: bot AFK detection was recorded (role attribution unavailable); tiers with AFK remain flagged under strict verification rules."
                        : "行为提示：记录到假人挂机(AFK)告警（未附带具体假人角色归属）；按不放宽 AFK 干扰规则相关档位仍需复核。");
                }
            }
            if (anyLowDisp) {
                lines.add(en
                    ? "Displacement note: one or more walking bots recorded <1 block net start-to-end horizontal displacement; small net distance alone does not prove continuous terrain blockage (detours or knockback can end near start), so inspect route terrain and logs."
                    : "位移提示：存在步行假人起止水平净位移不足 1 格；首尾净位移小不等于已证实全程受阻（绕行折返或水流碰撞也可能回到起点附近），请结合路线地形与日志核查。");
            }
            boolean flyUnavailable = !rawTiers.isEmpty() && rawTiers.stream().anyMatch(t -> t.trial.flyEvents() < 0);
            boolean afkUnavailable = !rawTiers.isEmpty() && rawTiers.stream().anyMatch(t -> t.trial.afkBots() < 0 || t.trial.afkSeen() < 0);
            if (flyUnavailable || afkUnavailable) {
                List<String> missing = new ArrayList<>();
                if (flyUnavailable) missing.add(en ? "BetterGuard flight alerts" : "BetterGuard 飞行告警");
                if (afkUnavailable) missing.add(en ? "NeoEssentials AFK detection" : "NeoEssentials 挂机(AFK)检测");
                String joined = String.join(en ? " & " : "、", missing);
                lines.add(en
                    ? ("Alert source status: " + joined + " not installed or unavailable (shown as NA, meaning unmonitored rather than 0 observed alerts).")
                    : ("告警源状态：" + joined + " 未安装或不可用（表中显示 NA，代表未监控该项，不等同于 0 次告警）。"));
            }

            if (needsLongerHold && needsMoreRepeats) {
                lines.add(en
                    ? "Sample quality note: short rounds (<30s) and <3 configured repeats per tier are flagged as not repeat-verified. Increase hold_seconds >= 30 and samples_per_tier >= 3 before making capacity decisions."
                    : "数据质量提示：存在单轮不足 30 秒且每档配置少于 3 轮的档位，尚未达到重复验证标准。正式评估容量前，建议配置 default_hold_seconds >= 30 且 samples_per_tier >= 3。");
            } else if (needsLongerHold) {
                lines.add(en
                    ? "Sample quality note: short completed rounds (<30s) are flagged as not repeat-verified. Increase hold_seconds >= 30 before making capacity decisions."
                    : "数据质量提示：存在已完成轮次不足 30 秒的短测档位，尚未达到重复验证标准。正式评估容量前，建议配置 default_hold_seconds >= 30。");
            } else if (needsMoreRepeats) {
                lines.add(en
                    ? "Sample quality note: <3 configured repeats per tier cannot be repeat-verified. Configure samples_per_tier >= 3 before making capacity decisions."
                    : "数据质量提示：当前每档配置少于 3 轮，尚未达到重复验证标准。正式评估容量前，建议配置 samples_per_tier >= 3。");
            }
            return lines;
        }
    }

    static String number(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.2f", value) : "NA";
    }

    private static String count(int value) { return value < 0 ? "NA" : Integer.toString(value); }

    private static String nextUniqueStamp() {
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
        synchronized (STAMP_LOCK) {
            String stamp = LocalDateTime.now().format(fmt);
            while (stamp.equals(lastGeneratedStamp)) {
                try { Thread.sleep(2L); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); break; }
                stamp = LocalDateTime.now().format(fmt);
            }
            lastGeneratedStamp = stamp;
            return stamp;
        }
    }

    public static class ReportPaths {
        public final String runId;
        public final Path csvPath;
        public final Path mdPath;
        public final Path htmlPath;
        public final Path metaPath;
        public final Verdict verdict;

        public ReportPaths(Path csvPath, Path mdPath, Verdict verdict) {
            this("", csvPath, mdPath, null, null, verdict);
        }

        public ReportPaths(String runId, Path csvPath, Path mdPath, Path htmlPath, Path metaPath, Verdict verdict) {
            this.runId = runId;
            this.csvPath = csvPath;
            this.mdPath = mdPath;
            this.htmlPath = htmlPath;
            this.metaPath = metaPath;
            this.verdict = verdict;
        }
    }

    public static ReportPaths writeReports(
        Path serverDir,
        StressBenchConfig cfg,
        boolean isCustomLadder,
        List<TierMetrics> tiers,
        String modeDesc,
        int startBots, int stepBots, int maxBots, int holdSec, int warmupSec,
        int viewDistance, int simDistance,
        String stopReason,
        String mapStatus
    ) throws IOException {
        return writeReports(serverDir, cfg, isCustomLadder, tiers, modeDesc, startBots, stepBots, maxBots,
            holdSec, warmupSec, viewDistance, simDistance, stopReason, mapStatus, List.of());
    }

    static ReportPaths writeReports(Path serverDir, StressBenchConfig cfg, boolean isCustomLadder,
        List<TierMetrics> tiers, String modeDesc, int startBots, int stepBots, int maxBots, int holdSec,
        int warmupSec, int viewDistance, int simDistance, String stopReason, String mapStatus,
        List<PlacementQueue.Stats> preparations) throws IOException {
        RunMetadata meta = RunMetadata.basic(
            cfg, isCustomLadder, modeDesc, startBots, stepBots, maxBots, holdSec, warmupSec,
            viewDistance, simDistance, stopReason, mapStatus
        );
        return writeReports(serverDir, cfg, meta, tiers, preparations);
    }

    static ReportPaths writeReports(
        Path serverDir,
        StressBenchConfig cfg,
        RunMetadata meta,
        List<TierMetrics> tiers,
        List<PlacementQueue.Stats> preparations
    ) throws IOException {
        Path reportDir = serverDir.resolve("reports");
        Files.createDirectories(reportDir);

        StressBenchI18n.Lang lang = meta.language() != null ? meta.language() : StressBenchI18n.Lang.ZH_CN;
        boolean en = lang.isEnglish();

        String stamp = nextUniqueStamp();
        String generatedAt = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        Path csvPath = reportDir.resolve("stress_results_" + stamp + ".csv");
        Path mdPath = reportDir.resolve("stress_report_" + stamp + ".md");
        Path htmlPath = reportDir.resolve("stress_report_" + stamp + ".html");
        Path metaPath = reportDir.resolve("stress_meta_" + stamp + ".json");
        Path csvTmp = reportDir.resolve(".stress_results_" + stamp + ".csv.tmp");
        Path mdTmp = reportDir.resolve(".stress_report_" + stamp + ".md.tmp");
        Path htmlTmp = reportDir.resolve(".stress_report_" + stamp + ".html.tmp");
        Path metaTmp = reportDir.resolve(".stress_meta_" + stamp + ".json.tmp");
        Verdict verdict = new Verdict(tiers, meta.maxBots(), cfg, lang,
            meta.tickRateModified(), meta.targetTickRateMin(), meta.targetTickRateMax(), meta);

        try {
            // 1. Write UTF-8 with BOM CSV (preserving exact 55 columns, order, and stable Chinese headers)
            try (BufferedWriter w = new BufferedWriter(
                    new OutputStreamWriter(Files.newOutputStream(csvTmp), StandardCharsets.UTF_8))) {
                w.write('\uFEFF');
                w.write(String.join(",",
                    "档位序号", "目标假人数", "实际假人数", "真人在线峰值", "测试模式", "采样秒数", "采样Tick数",
                    "平均TPS", "最低5秒TPS",
                    "MSPT均值(ms)", "MSPT_P50(ms)", "MSPT_P95(ms)", "MSPT_P99(ms)", "MSPT峰值(ms)", "Tick间隔均值含等待(ms)", "超50ms卡顿帧占比(%)",
                    "总加载区块均值", "主世界区块均值", "其他维度区块均值", "本轮区块净增", "区块净增速率(个/秒)",
                    "总实体均值", "怪物均值", "全部生物均值", "掉落物均值",
                    "堆内存均值(MB)", "堆内存峰值(MB)", "堆内存上限(MB)", "堆峰值占比(%)",
                    "GC次数", "GC累计耗时(ms)", "GC耗时占比(%)",
                    "进程CPU均值(%)", "进程CPU峰值(%)", "整机CPU均值(%)", "整机CPU峰值(%)",
                    "本轮评级", "轮次", "计划轮数", "完整采样", "最低假人数", "Tick间隔P95含等待(ms)", "间隔样本数",
                    "步行假人数", "位移达标人数", "步行平均水平位移(格)", "飞行告警次数", "飞行告警人数", "AFK人数", "其他假人峰值", "异常",
                    "预热飞行告警次数", "预热飞行告警人数", "预热AFK人数", "累计进入过AFK人数"
                ));
                w.newLine();
                for (TierMetrics t : tiers) {
                    Trial a = t.trial;
                    String csvGrade = !a.complete() ? "采样未完成"
                        : ((verdict.speedAdjusted || t.isSpeedAdjusted()) ? "调速实验" : t.grade.label);
                    w.write(String.format(Locale.ROOT,
                        "%d,%d,%d,%d,%s,%.1f,%d,%.2f,%s,%.2f,%.2f,%.2f,%.2f,%.2f,%s,%.2f,%d,%d,%d,%d,%.2f,%d,%d,%d,%d,%d,%d,%d,%.1f,%d,%d,%.2f,%.1f,%.1f,%.1f,%.1f,%s",
                        t.tierIndex, t.targetBots, t.activeBots, t.realPlayers, t.modeName, t.durationSec, t.sampleTicks,
                        t.tpsAvg, number(t.tpsMin5s),
                        t.msptAvg, t.msptP50, t.msptP95, t.msptP99, t.msptMax, number(t.gapMeanMs), t.over50Pct,
                        t.chunksTotalAvg, t.chunksOverworldAvg, t.chunksOtherAvg, t.chunksDelta, t.chunksPerSec,
                        t.entitiesTotalAvg, t.monstersAvg, t.mobsAvg, t.itemsAvg,
                        t.heapUsedAvgMB, t.heapUsedPeakMB, t.heapMaxMB, t.heapPeakPct,
                        t.gcCount, t.gcTimeMs, t.gcOverheadPct,
                        t.procCpuAvgPct, t.procCpuPeakPct, t.sysCpuAvgPct, t.sysCpuPeakPct,
                        csvGrade
                    ));
                    w.write(String.format(Locale.ROOT, ",%d,%d,%s,%d,%s,%d,%d,%d,%s,%s,%s,%s,%d,%s",
                        a.round(), cfg.samplesPerTier, a.complete(), a.minimumBots(), number(t.gapP95Ms),
                        a.gaps().length, a.walkers(), a.moved(), number(a.meanDistance()), count(a.flyEvents()),
                        count(a.flyBots()), count(a.afkBots()), a.externalFakes(), a.issues(t.targetBots, t.realPlayers)));
                    w.write(String.join(",", "", count(a.warmup().flyEvents()), count(a.warmup().flyBots()),
                        count(a.warmup().afkBots()), count(a.afkSeen())));
                    w.newLine();
                }
            }

            // 2. Write Markdown Report (bilingual zh_cn / en_us)
            int availProcs = Runtime.getRuntime().availableProcessors();
            long maxHeapMB = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
            String osInfo = System.getProperty("os.name") + " " + System.getProperty("os.version")
                + " (" + System.getProperty("os.arch") + ")";
            String javaInfo = System.getProperty("java.version") + " (" + System.getProperty("java.vm.name") + ")";

            try (BufferedWriter w = new BufferedWriter(
                    new OutputStreamWriter(Files.newOutputStream(mdTmp), StandardCharsets.UTF_8))) {
                if (en) {
                    writeMarkdownEn(w, stamp, generatedAt, cfg, meta, tiers, verdict, preparations,
                        csvPath.getFileName().toString(), htmlPath.getFileName().toString(), metaPath.getFileName().toString(),
                        osInfo, availProcs, javaInfo, maxHeapMB);
                } else {
                    writeMarkdownZh(w, stamp, generatedAt, cfg, meta, tiers, verdict, preparations,
                        csvPath.getFileName().toString(), htmlPath.getFileName().toString(), metaPath.getFileName().toString(),
                        osInfo, availProcs, javaInfo, maxHeapMB);
                }
            }

            if (failMidWriteForTesting) {
                throw new IOException("Simulated mid-write report failure");
            }

            // 3. Render standalone offline HTML visualization to temp file
            String html = HtmlReportRenderer.render(
                stamp, generatedAt, cfg, meta, tiers, verdict, preparations,
                csvPath.getFileName().toString(), mdPath.getFileName().toString(), metaPath.getFileName().toString(),
                osInfo, availProcs, javaInfo, maxHeapMB
            );
            Files.writeString(htmlTmp, html, StandardCharsets.UTF_8);

            // 4. Write versioned metadata sidecar JSON to temp file
            ReportHistory.writeSidecar(metaTmp, stamp, generatedAt, cfg, meta, verdict, preparations, maxHeapMB);

            // 5. Atomically commit files in order, committing metadata sidecar JSON LAST
            moveSafely(csvTmp, csvPath);
            moveSafely(mdTmp, mdPath);
            moveSafely(htmlTmp, htmlPath);
            moveSafely(metaTmp, metaPath);

            return new ReportPaths(stamp, csvPath, mdPath, htmlPath, metaPath, verdict);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(csvTmp);
            deleteQuietly(mdTmp);
            deleteQuietly(htmlTmp);
            deleteQuietly(metaTmp);
            deleteQuietly(metaPath);
            deleteQuietly(htmlPath);
            deleteQuietly(mdPath);
            deleteQuietly(csvPath);
            throw e;
        }
    }

    private static void moveSafely(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) return;
        try { Files.deleteIfExists(path); } catch (IOException ignored) {}
    }

    private static void writeMarkdownZh(
        BufferedWriter w, String runId, String generatedAt, StressBenchConfig cfg, RunMetadata meta,
        List<TierMetrics> tiers, Verdict verdict, List<PlacementQueue.Stats> preparations,
        String csvName, String htmlName, String metaName,
        String osInfo, int availProcs, String javaInfo, long maxHeapMB
    ) throws IOException {
        StressBenchI18n.Lang zh = StressBenchI18n.Lang.ZH_CN;
        w.write("# StressBench " + meta.stressBenchVersion() + " · NeoForge 1.21.1 服务端阶梯压测报告\n\n");
        w.write("- 运行编号：`" + runId + "`\n");
        if (meta.runName() != null && !meta.runName().isBlank()) {
            w.write("- 测试名称：" + meta.runName() + "\n");
        }
        w.write("- 生成时间：" + generatedAt + "\n");
        w.write("- 模组与加载器：StressBench `" + meta.stressBenchVersion() + "` | " + meta.loaderName() + " `"
            + meta.loaderVersion() + "` | BedSheet `" + meta.bedsheetVersion() + "`"
            + (meta.loadedModCount() >= 0 ? " | 已加载模组数 `" + meta.loadedModCount() + "`" : "") + "\n");
        if (meta.modpackId() != null && !meta.modpackId().isBlank()) {
            w.write("- 整合包标识：`" + meta.modpackId() + "`\n");
        }
        w.write("- 阶梯类型：" + meta.ladderLabel(zh) + "\n");
        w.write("- 结束原因：" + meta.stopReason() + "\n");
        EmergencySnapshot emergZh = meta.resolvedEmergencySnapshot();
        if (emergZh != null) {
            w.write(emergZh.markdownLine(zh) + "\n");
        }
        w.write("- 测试模式：" + meta.modeDisplay(zh) + "\n");
        w.write("- 地图状态：" + meta.mapStatus() + "\n");
        w.write(String.format(Locale.ROOT, "- 阶梯参数：起始 `%d` / 步进 `%d` / 上限 `%d` / 每档 `%d` 轮 / 预热 `%ds` / 采样 `%ds`\n",
            meta.startBots(), meta.stepBots(), meta.maxBots(), cfg.samplesPerTier, meta.warmupSec(), meta.holdSec()));
        w.write(String.format(Locale.ROOT, "- 服务端配置：`view-distance=%d`，`simulation-distance=%d`，`preload_concurrency=%d`，目标 Tick 速率：`%.1f TPS`（范围 `%.1f–%.1f`%s）\n",
            meta.viewDistance(), meta.simDistance(), cfg.preloadConcurrency,
            meta.targetTickRateStart(), meta.targetTickRateMin(), meta.targetTickRateMax(),
            verdict.speedAdjusted ? "，调速实验" : ""));
        w.write(String.format(Locale.ROOT, "- 运行环境：%s | 可用逻辑核心：`%d` | JVM：`%s` | 最大堆内存：`%d MB`\n\n",
            osInfo, availProcs, javaInfo, maxHeapMB));

        w.write("## 一、假人负载实测与数据质量\n\n");
        w.write("- **本次达标（流畅最高档）**：" + verdict.optimalBotText(zh) + "（" + verdict.optimalCaveat(zh) + "）\n");
        w.write("- **本次达标（可用最高档）**：" + verdict.maxBotText(zh) + "（" + verdict.acceptableCaveat(zh) + "）\n");
        w.write("- **已重复验证（≥3轮且≥30s、无干扰、无严重尖峰）**：流畅 `" + verdict.verifiedOptimalText(zh)
            + "` / 可用 `" + verdict.verifiedAcceptableText(zh) + "`\n");
        w.write("- **全轮最差尖峰 / 最低 5 秒 TPS**：" + verdict.worstTailHeadline(zh) + "\n\n");

        w.write("### 诊断说明与复测建议\n\n");
        for (String d : verdict.diagnostics(zh, meta)) {
            w.write("- " + d + "\n");
        }
        w.write("\n结果仅适用于本次假人场景。未模拟真实客户端网络、容器操作或基地机器，不按固定比例推算真人上限。\n\n");
        w.write(String.format(Locale.ROOT,
            "流畅档要求 P95 ≤ %.1f ms、TPS ≥ %.1f、GC 耗时占比 < 5%%、堆峰值 < 85%%。可用档要求均值 ≤ %.1f ms、TPS ≥ %.1f、堆峰值 < 92%%。按每档最差一轮汇总。\n\n",
            cfg.optimalMaxMsptP95, cfg.optimalMinTps, cfg.acceptableMaxMsptAvg, cfg.acceptableMinTps));

        w.write("| 目标人数 | 轮数 | TPS 范围 | 最低 5 秒 TPS | MSPT P95 范围 (ms) | MSPT P99 (ms) | 最长 Tick (ms) | 超 50ms 占比 | 评级 | 数据质量与风险提示 |\n");
        w.write("| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- | --- |\n");
        for (var s : verdict.summaries) {
            w.write(String.format(Locale.ROOT,
                "| %d | %d/%d | %.2f–%.2f | %s | %.2f–%.2f | %.2f | %.2f | %.2f%% | %s | %s |\n",
                s.target(), s.rounds(), s.plannedRounds(), s.tpsMinimum(), s.tpsMaximum(),
                number(s.min5sTps()), s.p95Minimum(), s.p95Maximum(), s.p99Maximum(),
                s.maxTickMs(), s.maxOver50Pct(), s.gradeDisplay(zh), s.quality()));
        }
        w.write("\n各轮复用同一地图，独立预热。中断、轮次不齐、人数不足或所有步行假人位移均不足的档位不计入。"
            + "单轮不足 30 秒为短测，少于 3 轮不能评估稳定性。TPS 极差超过 1 或 P95 极差超过均值的 15% 记为波动大。"
            + "质量与尖峰标记用于复测提醒，不提供统计置信区间。\n\n");

        w.write("## 二、逐轮观测\n\n");
        w.write("Tick 内耗时由 Pre 到 Post 直接计时。间隔由本轮前一次 Post 到下一次 Pre 计时，含主动等待、事件外工作和调度，不能单独归因于任务。"
            + "最低 TPS 取本轮完整的 5 秒滑动窗口。无可用样本时显示 NA。\n\n");
        w.write("| 档/轮 | 实际人数 | 本轮状态 | TPS 均/低 | MSPT 均/P50/P95/P99/峰 (ms) | 超50ms | 间隔均/P95 (ms) | 加载区块均/净增 | 堆峰值 | GC 次数/耗时 | 进程 CPU 均值 |\n");
        w.write("| --- | ---: | --- | --- | --- | ---: | --- | --- | --- | --- | ---: |\n");
        for (var t : tiers) {
            w.write(String.format(Locale.ROOT,
                "| %d/%d | %d | %s | %.2f / %s | %.2f / %.2f / %.2f / %.2f / %.2f | %.2f%% | %s / %s | %d / %+d | %d MB | %d / %d ms | %.1f%% |\n",
                t.tierIndex, t.trial.round(), t.activeBots, t.effectiveGradeLabel(zh, verdict.speedAdjusted), t.tpsAvg, number(t.tpsMin5s),
                t.msptAvg, t.msptP50, t.msptP95, t.msptP99, t.msptMax, t.over50Pct, number(t.gapMeanMs), number(t.gapP95Ms),
                t.chunksTotalAvg, t.chunksDelta, t.heapUsedPeakMB, t.gcCount, t.gcTimeMs, t.procCpuAvgPct));
        }

        w.write("\n## 三、假人行为与兼容性\n\n");
        w.write("| 档/轮 | 最低人数 | 真人峰值 | 位移达标/步行人数 | 平均水平位移 (格) | 采样飞行次数/人数 | 采样 AFK | 其他假人峰值 | 观察 |\n");
        w.write("| --- | ---: | ---: | ---: | ---: | --- | ---: | ---: | --- |\n");
        for (var t : tiers) {
            Trial a = t.trial;
            w.write(String.format(Locale.ROOT, "| %d/%d | %d | %d | %d/%d | %s | %s / %s | %s | %d | %s |\n",
                t.tierIndex, a.round(), a.minimumBots(), t.realPlayers, a.moved(), a.walkers(), number(a.meanDistance()),
                count(a.flyEvents()), count(a.flyBots()), count(a.afkBots()), a.externalFakes(), a.issues(t.targetBots, t.realPlayers, zh)));
        }
        w.write("\n| 档/轮 | 预热飞行次数/人数 | 预热 AFK | 本次测试累计进入过 AFK 的人数 |\n");
        w.write("| --- | ---: | ---: | ---: |\n");
        for (var t : tiers) {
            Trial a = t.trial;
            w.write(String.format(Locale.ROOT, "| %d/%d | %s / %s | %s | %s |\n",
                t.tierIndex, a.round(), count(a.warmup().flyEvents()), count(a.warmup().flyBots()),
                count(a.warmup().afkBots()), count(a.afkSeen())));
        }
        w.write("\n位移指本轮起止点的水平直线距离，至少 1 格算达标；不足 1 格记为步行位移不足（首尾净位移小不等于已证实全程受阻）。"
            + "挂机(AFK)按假人实际注册角色区分驻留、步行、两者都有或角色未知，仍按严格 AFK 干扰规则提示复核。"
            + "NA 表示对应告警源未安装或不可用（未监控，不等同于 0 次告警），0 表示已监控且未观察到匹配日志。\n");

        if (!preparations.isEmpty()) {
            w.write("\n## 四、假人准备阶段\n\n");
            w.write("等待区块和放置假人的总时间单列，不计入预热或采样。最长单次处理仅指本模组在一个 Tick 中检查区块和加入假人所用的时间。\n\n");
            w.write("| 目标人数 | 本档新增 | 准备秒数 | 最长单次处理 (ms) | 结果 |\n");
            w.write("| ---: | ---: | ---: | ---: | --- |\n");
            for (var p : preparations) {
                w.write(String.format(Locale.ROOT, "| %d | %d | %.2f | %.2f | %s |\n",
                    p.target(), p.added(), p.seconds(), p.longestStepMs(), p.complete() ? "完成" : "中断"));
            }
        }
        w.write("\n- 离线可视化报告（双击浏览器直接打开）：`" + htmlName + "`\n");
        w.write("- 完整原始数据（55 列 Excel CSV）：`" + csvName + "`\n");
        w.write("- 结构化元数据旁车文件：`" + metaName + "`\n");
    }

    private static void writeMarkdownEn(
        BufferedWriter w, String runId, String generatedAt, StressBenchConfig cfg, RunMetadata meta,
        List<TierMetrics> tiers, Verdict verdict, List<PlacementQueue.Stats> preparations,
        String csvName, String htmlName, String metaName,
        String osInfo, int availProcs, String javaInfo, long maxHeapMB
    ) throws IOException {
        StressBenchI18n.Lang en = StressBenchI18n.Lang.EN_US;
        w.write("# StressBench " + meta.stressBenchVersion() + " · NeoForge 1.21.1 Server Stress Report\n\n");
        w.write("- Run ID: `" + runId + "`\n");
        if (meta.runName() != null && !meta.runName().isBlank()) {
            w.write("- Run Name: " + meta.runName() + "\n");
        }
        w.write("- Generated At: " + generatedAt + "\n");
        w.write("- Versions: StressBench `" + meta.stressBenchVersion() + "` | " + meta.loaderName() + " `"
            + meta.loaderVersion() + "` | BedSheet `" + meta.bedsheetVersion() + "`"
            + (meta.loadedModCount() >= 0 ? " | Loaded Mods `" + meta.loadedModCount() + "`" : "") + "\n");
        if (meta.modpackId() != null && !meta.modpackId().isBlank()) {
            w.write("- Modpack ID: `" + meta.modpackId() + "`\n");
        }
        w.write("- Ladder Type: " + meta.ladderLabel(en) + "\n");
        w.write("- Stop Reason: " + meta.stopReason() + "\n");
        EmergencySnapshot emergEn = meta.resolvedEmergencySnapshot();
        if (emergEn != null) {
            w.write(emergEn.markdownLine(en) + "\n");
        }
        w.write("- Scenario: " + meta.modeDisplay(en) + "\n");
        w.write("- Map State: " + meta.mapStatus() + "\n");
        w.write(String.format(Locale.ROOT, "- Ladder: start `%d` / step `%d` / max `%d` / `%d` round(s) per tier / warmup `%ds` / hold `%ds`\n",
            meta.startBots(), meta.stepBots(), meta.maxBots(), cfg.samplesPerTier, meta.warmupSec(), meta.holdSec()));
        w.write(String.format(Locale.ROOT, "- Server Settings: `view-distance=%d`, `simulation-distance=%d`, `preload_concurrency=%d`, Target Tick Rate: `%.1f TPS` (range `%.1f-%.1f`%s)\n",
            meta.viewDistance(), meta.simDistance(), cfg.preloadConcurrency,
            meta.targetTickRateStart(), meta.targetTickRateMin(), meta.targetTickRateMax(),
            verdict.speedAdjusted ? ", speed-adjusted experiment" : ""));
        w.write(String.format(Locale.ROOT, "- Environment: %s | Logical Cores: `%d` | JVM: `%s` | Max Heap: `%d MB`\n\n",
            osInfo, availProcs, javaInfo, maxHeapMB));

        w.write("## 1. Verdict & Data Quality\n\n");
        w.write("- **Qualified Optimal (This Run)**: " + verdict.optimalBotText(en) + " (" + verdict.optimalCaveat(en) + ")\n");
        w.write("- **Qualified Acceptable (This Run)**: " + verdict.maxBotText(en) + " (" + verdict.acceptableCaveat(en) + ")\n");
        w.write("- **Repeat-Verified (>=3 rounds, >=30s, clean, no severe spikes)**: Optimal `" + verdict.verifiedOptimalText(en)
            + "` / Acceptable `" + verdict.verifiedAcceptableText(en) + "`\n");
        w.write("- **Worst Spike / Min 5s TPS**: " + verdict.worstTailHeadline(en) + "\n\n");

        w.write("### Diagnostics & Retest Guidance\n\n");
        for (String d : verdict.diagnostics(en, meta)) {
            w.write("- " + d + "\n");
        }
        w.write("\nResults apply only to this synthetic bot workload and do not predict real-player capacity via fixed multipliers.\n\n");
        w.write(String.format(Locale.ROOT,
            "Optimal requires P95 <= %.1f ms, TPS >= %.1f, GC overhead < 5%%, Heap peak < 85%%. Acceptable requires Avg <= %.1f ms, TPS >= %.1f, Heap peak < 92%%.\n\n",
            cfg.optimalMaxMsptP95, cfg.optimalMinTps, cfg.acceptableMaxMsptAvg, cfg.acceptableMinTps));

        w.write("| Target Bots | Rounds | TPS Range | Min 5s TPS | MSPT P95 Range (ms) | MSPT P99 (ms) | Max Tick (ms) | >50ms Ticks | Grade | Quality & Risks |\n");
        w.write("| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- | --- |\n");
        for (var s : verdict.summaries) {
            w.write(String.format(Locale.ROOT,
                "| %d | %d/%d | %.2f–%.2f | %s | %.2f–%.2f | %.2f | %.2f | %.2f%% | %s | %s |\n",
                s.target(), s.rounds(), s.plannedRounds(), s.tpsMinimum(), s.tpsMaximum(),
                number(s.min5sTps()), s.p95Minimum(), s.p95Maximum(), s.p99Maximum(),
                s.maxTickMs(), s.maxOver50Pct(), s.gradeDisplay(en), s.quality()));
        }

        w.write("\n## 2. Per-Round Observations\n\n");
        w.write("| Tier/Rd | Active | Status | TPS Avg/Min5s | MSPT Avg/P50/P95/P99/Max (ms) | >50ms | Gap Avg/P95 (ms) | Chunks Avg/Delta | Heap Peak | GC Cnt/Time | Proc CPU |\n");
        w.write("| --- | ---: | --- | --- | --- | ---: | --- | --- | --- | --- | ---: |\n");
        for (var t : tiers) {
            w.write(String.format(Locale.ROOT,
                "| %d/%d | %d | %s | %.2f / %s | %.2f / %.2f / %.2f / %.2f / %.2f | %.2f%% | %s / %s | %d / %+d | %d MB | %d / %d ms | %.1f%% |\n",
                t.tierIndex, t.trial.round(), t.activeBots, t.effectiveGradeLabel(en, verdict.speedAdjusted), t.tpsAvg, number(t.tpsMin5s),
                t.msptAvg, t.msptP50, t.msptP95, t.msptP99, t.msptMax, t.over50Pct, number(t.gapMeanMs), number(t.gapP95Ms),
                t.chunksTotalAvg, t.chunksDelta, t.heapUsedPeakMB, t.gcCount, t.gcTimeMs, t.procCpuAvgPct));
        }

        w.write("\n## 3. Bot Behavior & Compatibility\n\n");
        w.write("| Tier/Rd | Min Bots | Real Peak | Walkers Moved | Mean Disp (m) | Hold Fly | Hold AFK | External Fakes | Observations |\n");
        w.write("| --- | ---: | ---: | ---: | ---: | --- | ---: | ---: | --- |\n");
        for (var t : tiers) {
            Trial a = t.trial;
            w.write(String.format(Locale.ROOT, "| %d/%d | %d | %d | %d/%d | %s | %s / %s | %s | %d | %s |\n",
                t.tierIndex, a.round(), a.minimumBots(), t.realPlayers, a.moved(), a.walkers(), number(a.meanDistance()),
                count(a.flyEvents()), count(a.flyBots()), count(a.afkBots()), a.externalFakes(), a.issues(t.targetBots, t.realPlayers, en)));
        }
        w.write("\n| Tier/Rd | Warmup Fly (Ev/Bot) | Warmup AFK | Cumulative Ever-AFK Bots |\n");
        w.write("| --- | --- | ---: | ---: |\n");
        for (var t : tiers) {
            Trial a = t.trial;
            w.write(String.format(Locale.ROOT, "| %d/%d | %s / %s | %s | %s |\n",
                t.tierIndex, a.round(), count(a.warmup().flyEvents()), count(a.warmup().flyBots()),
                count(a.warmup().afkBots()), count(a.afkSeen())));
        }
        w.write("\nDisplacement measures net start-to-end horizontal distance (>= 1 block counts as moved; < 1 block is marked as low walker displacement and does not by itself prove continuous blockage). "
            + "AFK alerts are classified by actual registered bot role (stationary, walking, both, or role unknown) and still disqualify repeat-verification under strict AFK rules. "
            + "NA means the alert source mod is not installed or unavailable (unmonitored, distinct from 0 observed alerts).\n");

        if (!preparations.isEmpty()) {
            w.write("\n## 4. Bot Preparation Phase\n\n");
            w.write("| Target Bots | Added | Prep Seconds | Longest Step (ms) | Status |\n");
            w.write("| ---: | ---: | ---: | ---: | --- |\n");
            for (var p : preparations) {
                w.write(String.format(Locale.ROOT, "| %d | %d | %.2f | %.2f | %s |\n",
                    p.target(), p.added(), p.seconds(), p.longestStepMs(), p.complete() ? "Completed" : "Interrupted"));
            }
        }
        w.write("\n- Offline Interactive HTML Report: `" + htmlName + "`\n");
        w.write("- Raw 55-Column CSV (stable machine headers): `" + csvName + "`\n");
        w.write("- Structured Metadata Sidecar: `" + metaName + "`\n");
    }
}
