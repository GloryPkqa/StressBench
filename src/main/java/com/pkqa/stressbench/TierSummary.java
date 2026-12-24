package com.pkqa.stressbench;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Results for one target load. A single good round cannot hide a bad or missing one. */
record TierSummary(int index, int target, int rounds, boolean valid, TierMetrics.Grade worst,
                   double p95Minimum, double p95Maximum, double tpsMinimum, double tpsMaximum,
                   String quality) {
    static List<TierSummary> summarize(List<TierMetrics> samples, int repeats) {
        Map<Integer, List<TierMetrics>> groups = new LinkedHashMap<>();
        for (var sample : samples) groups.computeIfAbsent(sample.tierIndex, k -> new ArrayList<>()).add(sample);
        List<TierSummary> results = new ArrayList<>();
        for (var group : groups.values()) {
            var first = group.getFirst();
            var p95 = group.stream().mapToDouble(t -> t.msptP95).summaryStatistics();
            var tps = group.stream().mapToDouble(t -> t.tpsAvg).summaryStatistics();
            boolean valid = group.size() == repeats;
            boolean mixedLoad = false, tooShort = false;
            var worst = TierMetrics.Grade.OPTIMAL;
            for (int i = 0; i < group.size(); i++) {
                var t = group.get(i);
                Trial a = t.trial;
                valid &= a.complete() && a.round() == i + 1 && t.sampleTicks > 0
                    && first.targetBots == t.targetBots && t.activeBots == t.targetBots
                    && a.minimumBots() == t.targetBots && !a.stationaryRun();
                mixedLoad |= a.contaminated() || a.moved() < a.walkers() || t.realPlayers > 0;
                tooShort |= t.durationSec < 30;
                if (t.severeOverload || t.emergencyOverload || t.grade == TierMetrics.Grade.OVERLOADED)
                    worst = TierMetrics.Grade.OVERLOADED;
                else if (t.grade == TierMetrics.Grade.ACCEPTABLE && worst == TierMetrics.Grade.OPTIMAL)
                    worst = TierMetrics.Grade.ACCEPTABLE;
            }
            boolean unstable = p95.getMax() - p95.getMin() > 0.15 * p95.getAverage()
                || tps.getMax() - tps.getMin() > 1.0;
            var flags = new ArrayList<String>();
            if (!valid) flags.add("无效或未完成");
            if (mixedLoad) flags.add("有干扰，需复核");
            if (unstable) flags.add("波动大");
            if (tooShort) flags.add("短测");
            if (group.size() < 3) flags.add("重复不足");
            String quality = flags.isEmpty() ? "本档较稳定" : String.join("、", flags);
            results.add(new TierSummary(first.tierIndex, first.targetBots, group.size(), valid, worst,
                p95.getMin(), p95.getMax(), tps.getMin(), tps.getMax(), quality));
        }
        return results;
    }
}
