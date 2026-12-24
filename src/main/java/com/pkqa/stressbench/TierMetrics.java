package com.pkqa.stressbench;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class TierMetrics {
    public static final String MOD_VERSION = "1.2.0";
    private static final Object STAMP_LOCK = new Object();
    private static String lastGeneratedStamp = "";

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
        StressBenchI18n.Lang language
    ) {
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
        this.tierIndex = tierIndex;
        this.targetBots = targetBots;
        this.activeBots = activeBots;
        this.realPlayers = realPlayers;
        this.modeName = modeName;
        this.durationSec = durationSec;
        this.sampleTicks = sampleTicks;
        this.tpsAvg = Math.min(20.0, Math.max(0.0, tpsAvg));
        this.tpsMin5s = Double.isFinite(tpsMin5s) ? Math.min(20.0, Math.max(0.0, tpsMin5s)) : Double.NaN;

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

    /** General metric-driven severe tick spike detector (no hardcoded cases). */
    boolean isSevereSpike() {
        return msptMax >= 250.0
            || (msptMax >= 100.0 && msptMax >= Math.max(3.0 * msptP95, msptP95 + 50.0));
    }

    /** General metric-driven transient 5-second TPS dip detector (distinguished from steady overload). */
    boolean isWindowTpsDrop() {
        if (!Double.isFinite(tpsMin5s)) return false;
        return (tpsAvg - tpsMin5s) >= 2.0 || (grade != Grade.OVERLOADED && tpsMin5s < 18.0);
    }

    String effectiveGradeLabel(StressBenchI18n.Lang lang) {
        if (!trial.complete()) {
            return StressBenchI18n.t(lang, "grade.incomplete");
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
        public final List<TierSummary> summaries;
        public final List<TierMetrics> rawTiers;
        public final String bottleneckSummary;

        public String optimalBotText() {
            return optimalBotText(StressBenchI18n.Lang.ZH_CN);
        }

        public String optimalBotText(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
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
            if (verifiedOptimalBots > 0) return verifiedOptimalBots + (en ? " bots" : " 假人");
            return en ? "Not repeat-verified yet" : "尚未完成重复验证";
        }

        String verifiedAcceptableText(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (verifiedMaxBots > 0) return verifiedMaxBots + (en ? " bots" : " 假人");
            return en ? "Not repeat-verified yet" : "尚未完成重复验证";
        }

        String optimalCaveat(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (optimalBots <= 0) {
                return en ? "Do not treat a failed starting tier as a capacity ceiling."
                          : "不能将首档未通过当成实测上限，请降低起始人数复测。";
            }
            List<String> notes = new ArrayList<>();
            if (hasSpikeRiskInOptimal) notes.add(en ? "has spike/5s-dip risk" : "含尖峰/掉速风险");
            if (verifiedOptimalBots < optimalBots) notes.add(en ? "not repeat-verified" : "未满3轮×30s重复验证");
            if (notes.isEmpty()) return en ? "Repeat-verified & clean" : "已通过重复验证，未见明显尖峰";
            return (en ? "Caution: " : "注意: ") + String.join(en ? ", " : "、", notes);
        }

        String acceptableCaveat(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (maxBots <= 0) {
                return en ? "Lower start bots to measure passing range."
                          : "请降低起始人数或缩短视距后再测。";
            }
            List<String> notes = new ArrayList<>();
            if (hasSpikeRiskInAcceptable) notes.add(en ? "has spike/5s-dip risk" : "含尖峰/掉速风险");
            if (verifiedMaxBots < maxBots) notes.add(en ? "not repeat-verified" : "未满3轮×30s重复验证");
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

        public Verdict(List<TierMetrics> tiers, int configuredMaxBots, StressBenchConfig cfg) {
            this(tiers, configuredMaxBots, cfg, StressBenchI18n.Lang.ZH_CN);
        }

        public Verdict(List<TierMetrics> tiers, int configuredMaxBots, StressBenchConfig cfg, StressBenchI18n.Lang lang) {
            this.rawTiers = List.copyOf(tiers);
            this.configuredMaxBots = configuredMaxBots;
            this.summaries = TierSummary.summarize(tiers, cfg.samplesPerTier, lang);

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

            this.optimalBots = opt;
            this.maxBots = max;
            this.verifiedOptimalBots = vOpt;
            this.verifiedMaxBots = vMax;
            this.minTestedBots = (min == Integer.MAX_VALUE) ? 0 : min;
            this.hasSpikeRiskInOptimal = spikeOpt;
            this.hasSpikeRiskInAcceptable = spikeAcc;
            this.anySevereSpike = anySpike;
            this.anyWindowDrop = anyDrop;
            this.worstMaxTickMs = maxTick;
            this.worstMin5sTps = min5s;
            this.worstSpikeBots = maxTickBots;

            this.bottleneckSummary = buildBottleneckSummary(lang);
        }

        private String buildBottleneckSummary(StressBenchI18n.Lang lang) {
            boolean en = lang.isEnglish();
            if (summaries.isEmpty() || minTestedBots == 0) {
                return en
                    ? "No complete valid tiers recorded. Check active bot count, walker displacement, and sampling completion."
                    : "没有完整有效的档位，请检查人数、行走位移和采样是否提前中断。";
            }
            if (anySevereSpike) {
                return en
                    ? String.format(Locale.ROOT,
                        "Severe tick spike observed (max tick %.2f ms at %d bots, min 5s TPS %s). Averages/P95 alone may mask transient freezes; retest with >=30s hold & >=3 rounds and profile if persistent.",
                        worstMaxTickMs, worstSpikeBots, number(worstMin5sTps))
                    : String.format(Locale.ROOT,
                        "存在明显单 Tick 尖峰风险（%d 人档最长单 Tick 达 %.2f ms，最低 5 秒 TPS %s）。平均 TPS 与 P95 不能排除瞬时卡顿，建议延长单轮采样至 >=30s、提升至 >=3 轮并结合剖析复核。",
                        worstSpikeBots, worstMaxTickMs, number(worstMin5sTps));
            }
            if (anyWindowDrop) {
                return en
                    ? String.format(Locale.ROOT,
                        "Short-term 5s TPS dip observed (min 5s TPS %s) despite acceptable average TPS. Retest with >=30s hold and >=3 rounds.",
                        number(worstMin5sTps))
                    : String.format(Locale.ROOT,
                        "存在短时 5 秒窗口掉速风险（最低 5 秒 TPS %s），建议延长单轮采样至 >=30s 并提高轮次复核。",
                        number(worstMin5sTps));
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

            if (meta != null && meta.tickRateModified()) {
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
                    lines.add(en
                        ? String.format(Locale.ROOT,
                            "Tier %d bots (%d/%d round, min %.1fs): Avg TPS %.2f, Min 5s TPS %s, MSPT P95 %.2f ms, P99 %.2f ms, Max Tick %.2f ms (>50ms: %.2f%%).%s Aggregate metrics alone cannot pinpoint the exact cause of a transient spike; retest with hold >= 30-45s, samples_per_tier >= 3, and run Spark (--only-ticks-over 100) during HOLD.",
                            s.target(), s.rounds(), s.plannedRounds(), s.minDurationSec(),
                            s.tpsMinimum(), number(s.min5sTps()), s.p95Maximum(), s.p99Maximum(), s.maxTickMs(), s.maxOver50Pct(), context)
                        : String.format(Locale.ROOT,
                            "%d 假人档（%d/%d 轮，采样 %.1fs）：平均 TPS %.2f、最低 5 秒 TPS %s、MSPT P95 %.2f ms、P99 %.2f ms、最长 Tick %.2f ms（超 50ms 占 %.2f%%）。%s单靠汇总指标无法确定瞬时尖峰的唯一根因，请将单轮采样延长至 30–45s、每档设为 >=3 轮复测，必要时在采样阶段开启 Spark（--only-ticks-over 100）排查。",
                            s.target(), s.rounds(), s.plannedRounds(), s.minDurationSec(),
                            s.tpsMinimum(), number(s.min5sTps()), s.p95Maximum(), s.p99Maximum(), s.maxTickMs(), s.maxOver50Pct(), context));
                }
            }

            if (summaries.stream().anyMatch(TierSummary::shortTest) || summaries.stream().anyMatch(TierSummary::insufficientRepeats)) {
                lines.add(en
                    ? "Sample quality note: short rounds (<30s) or <3 repeats per tier are flagged as not repeat-verified. Increase hold_seconds >= 30 and samples_per_tier >= 3 before making capacity decisions."
                    : "数据质量提示：存在单轮不足 30 秒或少于 3 轮的档位，尚未达到重复验证标准。正式评估容量前，建议配置 default_hold_seconds >= 30 且 samples_per_tier >= 3。");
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
        Verdict verdict = new Verdict(tiers, meta.maxBots(), cfg, lang);

        // 1. Write UTF-8 with BOM CSV (preserving exact 55 columns, order, and stable Chinese headers)
        try (BufferedWriter w = new BufferedWriter(
                new OutputStreamWriter(Files.newOutputStream(csvPath), StandardCharsets.UTF_8))) {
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
                String csvGrade = a.complete() ? t.grade.label : "采样未完成";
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
                new OutputStreamWriter(Files.newOutputStream(mdPath), StandardCharsets.UTF_8))) {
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

        // 3. Write versioned metadata sidecar JSON
        ReportHistory.writeSidecar(metaPath, stamp, generatedAt, cfg, meta, verdict, preparations, maxHeapMB);

        // 4. Write standalone offline HTML visualization
        String html = HtmlReportRenderer.render(
            stamp, generatedAt, cfg, meta, tiers, verdict, preparations,
            csvPath.getFileName().toString(), mdPath.getFileName().toString(), metaPath.getFileName().toString(),
            osInfo, availProcs, javaInfo, maxHeapMB
        );
        Files.writeString(htmlPath, html, StandardCharsets.UTF_8);

        return new ReportPaths(stamp, csvPath, mdPath, htmlPath, metaPath, verdict);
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
        w.write("- 测试模式：" + meta.modeDisplay(zh) + "\n");
        w.write("- 地图状态：" + meta.mapStatus() + "\n");
        w.write(String.format(Locale.ROOT, "- 阶梯参数：起始 `%d` / 步进 `%d` / 上限 `%d` / 每档 `%d` 轮 / 预热 `%ds` / 采样 `%ds`\n",
            meta.startBots(), meta.stepBots(), meta.maxBots(), cfg.samplesPerTier, meta.warmupSec(), meta.holdSec()));
        w.write(String.format(Locale.ROOT, "- 服务端配置：`view-distance=%d`，`simulation-distance=%d`，`preload_concurrency=%d`，目标 Tick 速率：`%.1f TPS`（范围 `%.1f–%.1f`）\n",
            meta.viewDistance(), meta.simDistance(), cfg.preloadConcurrency,
            meta.targetTickRateStart(), meta.targetTickRateMin(), meta.targetTickRateMax()));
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
                t.tierIndex, t.trial.round(), t.activeBots, t.effectiveGradeLabel(zh), t.tpsAvg, number(t.tpsMin5s),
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
        w.write("\n位移指本轮起止点的水平直线距离，至少 1 格算达标。NA 表示未安装或未接入，0 表示未观察到匹配日志。\n");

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
        w.write("- Scenario: " + meta.modeDisplay(en) + "\n");
        w.write("- Map State: " + meta.mapStatus() + "\n");
        w.write(String.format(Locale.ROOT, "- Ladder: start `%d` / step `%d` / max `%d` / `%d` round(s) per tier / warmup `%ds` / hold `%ds`\n",
            meta.startBots(), meta.stepBots(), meta.maxBots(), cfg.samplesPerTier, meta.warmupSec(), meta.holdSec()));
        w.write(String.format(Locale.ROOT, "- Server Settings: `view-distance=%d`, `simulation-distance=%d`, `preload_concurrency=%d`, Target Tick Rate: `%.1f TPS` (range `%.1f-%.1f`)\n",
            meta.viewDistance(), meta.simDistance(), cfg.preloadConcurrency,
            meta.targetTickRateStart(), meta.targetTickRateMin(), meta.targetTickRateMax()));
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
                t.tierIndex, t.trial.round(), t.activeBots, t.effectiveGradeLabel(en), t.tpsAvg, number(t.tpsMin5s),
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
