package com.pkqa.stressbench;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Results for one target load. A single good round cannot hide a bad, missing, or spiky one. */
record TierSummary(
    int index,
    int target,
    int rounds,
    int plannedRounds,
    boolean valid,
    TierMetrics.Grade worst,
    double p95Minimum,
    double p95Maximum,
    double tpsMinimum,
    double tpsMaximum,
    double min5sTps,
    double p99Maximum,
    double maxTickMs,
    double maxOver50Pct,
    double minDurationSec,
    boolean anyTruncated,
    boolean mixedLoad,
    boolean unstable,
    boolean shortTest,
    boolean insufficientRepeats,
    boolean hasSevereSpike,
    boolean hasWindowDrop,
    boolean hasTailPressure,
    boolean speedAdjusted,
    boolean repeatVerified,
    String quality
) {
    static List<TierSummary> summarize(List<TierMetrics> samples, int repeats) {
        return summarize(samples, repeats, StressBenchI18n.Lang.ZH_CN, false);
    }

    static List<TierSummary> summarize(List<TierMetrics> samples, int repeats, StressBenchI18n.Lang lang) {
        return summarize(samples, repeats, lang, false);
    }

    static List<TierSummary> summarize(
        List<TierMetrics> samples, int repeats, StressBenchI18n.Lang lang, boolean runSpeedAdjusted
    ) {
        Map<Integer, List<TierMetrics>> groups = new LinkedHashMap<>();
        for (var sample : samples) {
            groups.computeIfAbsent(sample.tierIndex, k -> new ArrayList<>()).add(sample);
        }
        List<TierSummary> results = new ArrayList<>();
        for (var group : groups.values()) {
            var first = group.getFirst();
            var p95 = group.stream().mapToDouble(t -> t.msptP95).summaryStatistics();
            var tps = group.stream().mapToDouble(t -> t.tpsAvg).summaryStatistics();
            boolean valid = group.size() == repeats;
            boolean anyTruncated = false;
            boolean mixedLoad = false;
            boolean shortTest = false;
            boolean tierSpeedAdjusted = runSpeedAdjusted;
            var worst = TierMetrics.Grade.OPTIMAL;

            double min5s = Double.NaN;
            double maxP99 = 0.0;
            double maxTick = 0.0;
            double maxOver50 = 0.0;
            double minDur = Double.POSITIVE_INFINITY;
            boolean severeSpike = false;
            boolean windowDrop = false;
            boolean tailPressure = false;

            for (int i = 0; i < group.size(); i++) {
                var t = group.get(i);
                Trial a = t.trial;
                if (!a.complete()) anyTruncated = true;
                if (t.isSpeedAdjusted()) tierSpeedAdjusted = true;
                valid &= a.complete() && a.round() == i + 1 && t.sampleTicks > 0
                    && first.targetBots == t.targetBots && t.activeBots == t.targetBots
                    && a.minimumBots() == t.targetBots && !a.stationaryRun();
                mixedLoad |= a.contaminated() || a.moved() < a.walkers() || t.realPlayers > 0;
                if (a.complete() && t.durationSec < 30.0) shortTest = true;
                minDur = Math.min(minDur, t.durationSec);

                if (Double.isFinite(t.tpsMin5s)) {
                    min5s = Double.isNaN(min5s) ? t.tpsMin5s : Math.min(min5s, t.tpsMin5s);
                }
                maxP99 = Math.max(maxP99, t.msptP99);
                maxTick = Math.max(maxTick, t.msptMax);
                maxOver50 = Math.max(maxOver50, t.over50Pct);

                if (t.isSevereSpike()) severeSpike = true;
                if (t.isWindowTpsDrop()) windowDrop = true;
                if (t.msptP99 > 50.0 || t.over50Pct >= 2.0) tailPressure = true;

                if (t.severeOverload || t.emergencyOverload || t.grade == TierMetrics.Grade.OVERLOADED) {
                    worst = TierMetrics.Grade.OVERLOADED;
                } else if (t.grade == TierMetrics.Grade.ACCEPTABLE && worst == TierMetrics.Grade.OPTIMAL) {
                    worst = TierMetrics.Grade.ACCEPTABLE;
                }
            }

            boolean unstable = (p95.getAverage() > 0 && (p95.getMax() - p95.getMin() > 0.15 * p95.getAverage()))
                || (tps.getMax() - tps.getMin() > 1.0);
            boolean insufficientRepeats = repeats < 3;
            int unrunRounds = Math.max(0, repeats - group.size());
            boolean repeatVerified = valid
                && !tierSpeedAdjusted
                && !insufficientRepeats
                && !shortTest
                && !mixedLoad
                && !unstable
                && !severeSpike
                && !windowDrop;

            String quality = buildQualityText(
                lang, valid, anyTruncated, tierSpeedAdjusted, mixedLoad, unstable, shortTest, insufficientRepeats,
                severeSpike, windowDrop, tailPressure, maxTick, min5s, minDur, group.size(), unrunRounds
            );

            results.add(new TierSummary(
                first.tierIndex, first.targetBots, group.size(), repeats, valid, worst,
                p95.getMin(), p95.getMax(), tps.getMin(), tps.getMax(),
                min5s, maxP99, maxTick, maxOver50, Double.isFinite(minDur) ? minDur : 0.0,
                anyTruncated, mixedLoad, unstable, shortTest, insufficientRepeats,
                severeSpike, windowDrop, tailPressure, tierSpeedAdjusted, repeatVerified, quality
            ));
        }
        return results;
    }

    static String buildQualityText(
        StressBenchI18n.Lang lang,
        boolean valid,
        boolean anyTruncated,
        boolean speedAdjusted,
        boolean mixedLoad,
        boolean unstable,
        boolean shortTest,
        boolean insufficientRepeats,
        boolean severeSpike,
        boolean windowDrop,
        boolean tailPressure,
        double maxTick,
        double min5s,
        double minDur,
        int rounds
    ) {
        return buildQualityText(
            lang, valid, anyTruncated, speedAdjusted, mixedLoad, unstable, shortTest, insufficientRepeats,
            severeSpike, windowDrop, tailPressure, maxTick, min5s, minDur, rounds, 0
        );
    }

    static String buildQualityText(
        StressBenchI18n.Lang lang,
        boolean valid,
        boolean anyTruncated,
        boolean speedAdjusted,
        boolean mixedLoad,
        boolean unstable,
        boolean shortTest,
        boolean insufficientRepeats,
        boolean severeSpike,
        boolean windowDrop,
        boolean tailPressure,
        double maxTick,
        double min5s,
        double minDur,
        int rounds,
        int unrunRounds
    ) {
        boolean en = (lang == StressBenchI18n.Lang.EN_US);
        var flags = new ArrayList<String>();
        if (speedAdjusted) {
            flags.add(en ? "Speed-adjusted (non-20 TPS)" : "调速实验(非20 TPS)");
        }
        if (!valid) {
            flags.add(anyTruncated
                ? (en ? "Truncated / Excluded" : "采样未完成(无效档)")
                : (en ? "Invalid or incomplete" : "无效或未完成"));
            if (unrunRounds > 0 && !insufficientRepeats) {
                flags.add(en
                    ? (unrunRounds + " planned round(s) unexecuted")
                    : ("余" + unrunRounds + "轮未执行"));
            }
        }
        if (severeSpike) {
            flags.add(en
                ? String.format(Locale.ROOT, "Spike (max %.1fms)", maxTick)
                : String.format(Locale.ROOT, "长尖峰(峰%.1fms)", maxTick));
        }
        if (windowDrop && Double.isFinite(min5s)) {
            flags.add(en
                ? String.format(Locale.ROOT, "5s TPS dip (min %.2f)", min5s)
                : String.format(Locale.ROOT, "5秒窗口掉速(低%.2f)", min5s));
        } else if (tailPressure && !severeSpike) {
            flags.add(en ? "Tail latency >50ms" : "尾延迟偏高");
        }
        if (mixedLoad) flags.add(en ? "Interference (retest)" : "有干扰，需复核");
        if (unstable) flags.add(en ? "High variance" : "波动大");
        if (shortTest) {
            flags.add(en
                ? String.format(Locale.ROOT, "Short test (%.1fs<30s)", minDur)
                : String.format(Locale.ROOT, "短测(%.1fs<30s)", minDur));
        }
        if (insufficientRepeats) {
            flags.add(en
                ? String.format(Locale.ROOT, "Low repeats (%d<3)", rounds)
                : String.format(Locale.ROOT, "重复不足(%d轮)", rounds));
        }
        if (flags.isEmpty()) {
            return en ? "Stable & repeat-verified" : "本档较稳定(已重复验证)";
        }
        return String.join(en ? ", " : "、", flags);
    }

    String gradeDisplay(StressBenchI18n.Lang lang) {
        if (!valid) {
            return anyTruncated
                ? StressBenchI18n.pick(lang, "采样未完成(不计入)", "Incomplete (Excluded)")
                : StressBenchI18n.pick(lang, "不计入", "Excluded");
        }
        if (speedAdjusted) {
            return StressBenchI18n.pick(lang, "调速实验(非标准评级)", "Speed-Adjusted (Non-Standard)");
        }
        boolean stutterRisk = hasSevereSpike || hasWindowDrop;
        return switch (worst) {
            case OPTIMAL -> stutterRisk
                ? StressBenchI18n.t(lang, "grade.optimal_spike")
                : StressBenchI18n.t(lang, "grade.optimal");
            case ACCEPTABLE -> stutterRisk
                ? StressBenchI18n.t(lang, "grade.acceptable_spike")
                : StressBenchI18n.t(lang, "grade.acceptable");
            case OVERLOADED -> StressBenchI18n.t(lang, "grade.overloaded");
        };
    }

    boolean hasStutterRisk() {
        return hasSevereSpike || hasWindowDrop;
    }
}
