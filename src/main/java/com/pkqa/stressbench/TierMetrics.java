package com.pkqa.stressbench;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class TierMetrics {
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
        this.tpsMin5s = Math.min(20.0, Math.max(0.0, tpsMin5s));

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
        public final int minTestedBots;
        public final List<TierSummary> summaries;
        public final String bottleneckSummary;

        public String optimalBotText() {
            if (optimalBots > 0) return optimalBots + " 假人";
            if (minTestedBots > 0) return "< " + minTestedBots + " 假人 (低于本次起始档)";
            return "无完整数据";
        }

        public String maxBotText() {
            if (maxBots > 0) return maxBots + " 假人";
            if (minTestedBots > 0) return "< " + minTestedBots + " 假人 (低于本次起始档)";
            return "无完整数据";
        }

        public Verdict(List<TierMetrics> tiers, int configuredMaxBots, StressBenchConfig cfg) {
            summaries = TierSummary.summarize(tiers, cfg.samplesPerTier);
            int opt = 0, max = 0, min = Integer.MAX_VALUE;
            for (var s : summaries) {
                if (!s.valid()) continue;
                min = Math.min(min, s.target());
                if (s.worst() == Grade.OPTIMAL) opt = Math.max(opt, s.target());
                if (s.worst() != Grade.OVERLOADED) max = Math.max(max, s.target());
            }
            optimalBots = opt;
            maxBots = max;
            minTestedBots = min == Integer.MAX_VALUE ? 0 : min;
            if (summaries.isEmpty() || minTestedBots == 0) {
                bottleneckSummary = "没有完整有效的档位，请检查人数、行走位移和采样轮次。";
            } else if (summaries.stream().anyMatch(t -> !t.valid())) {
                bottleneckSummary = "存在无效或未完成的档位，已从达标统计中排除。";
            } else if (summaries.stream().anyMatch(t -> t.worst() == Grade.OVERLOADED)) {
                bottleneckSummary = "有档位过载。请按相同场景复测，结合性能剖析定位原因。";
            } else if (max >= configuredMaxBots) {
                bottleneckSummary = "已测最高档达标，尚未测得负载上限。";
            } else {
                bottleneckSummary = "仅统计已完成的有效档位。";
            }
        }
    }

    static String number(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.2f", value) : "NA";
    }

    private static String count(int value) { return value < 0 ? "NA" : Integer.toString(value); }

    public static class ReportPaths {
        public final Path csvPath;
        public final Path mdPath;
        public final Verdict verdict;
        public ReportPaths(Path csvPath, Path mdPath, Verdict verdict) {
            this.csvPath = csvPath;
            this.mdPath = mdPath;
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
        Path reportDir = serverDir.resolve("reports");
        Files.createDirectories(reportDir);

        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS"));
        Path csvPath = reportDir.resolve("stress_results_" + stamp + ".csv");
        Path mdPath = reportDir.resolve("stress_report_" + stamp + ".md");
        Verdict verdict = new Verdict(tiers, maxBots, cfg);

        // 1. Write UTF-8 with BOM CSV (Excel-friendly)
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
                    t.grade.label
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

        // 2. Write Markdown Report
        int availProcs = Runtime.getRuntime().availableProcessors();
        long maxHeapMB = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
        String osInfo = System.getProperty("os.name") + " " + System.getProperty("os.version")
            + " (" + System.getProperty("os.arch") + ")";
        String javaInfo = System.getProperty("java.version") + " (" + System.getProperty("java.vm.name") + ")";
        String ladderType = isCustomLadder ? "自定义阶梯" : "默认阶梯 (config/stressbench.toml)";

        try (BufferedWriter w = new BufferedWriter(
                new OutputStreamWriter(Files.newOutputStream(mdPath), StandardCharsets.UTF_8))) {
            w.write("# StressBench · NeoForge 1.21.1 服务端阶梯压测报告\n\n");
            w.write("- 生成时间：" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")) + "\n");
            w.write("- 阶梯类型：" + ladderType + "\n");
            w.write("- 结束原因：" + stopReason + "\n");
            w.write("- 测试模式：" + modeDesc + "\n");
            w.write("- 地图状态：" + (mapStatus != null ? mapStatus : "未知") + "\n");
            w.write(String.format(Locale.ROOT, "- 阶梯参数：起始 `%d` / 步进 `%d` / 上限 `%d` / 预热 `%ds` / 采样 `%ds`\n",
                startBots, stepBots, maxBots, warmupSec, holdSec));
            w.write(String.format(Locale.ROOT, "- 服务端视距：`view-distance=%d`，`simulation-distance=%d`\n",
                viewDistance, simDistance));
            w.write(String.format(Locale.ROOT, "- 运行环境：%s | 可用逻辑核心：`%d` | JVM：`%s` | 最大堆内存：`%d MB`\n\n",
                osInfo, availProcs, javaInfo, maxHeapMB));

            w.write("## 一、假人负载实测\n\n");
            w.write("- 全轮流畅的最高档位 " + verdict.optimalBotText() + "\n");
            w.write("- 全轮可用的最高档位 " + verdict.maxBotText() + "\n");
            w.write("- " + verdict.bottleneckSummary + "\n\n");
            w.write("结果仅适用于本次假人场景。带干扰标记的档位仍显示实测表现，建议排查后复测。未模拟真实客户端网络、容器操作或基地机器，不能直接预测真人在线上限。\n\n");
            w.write(String.format(Locale.ROOT,
                "流畅档要求 P95 ≤ %.1f ms、TPS ≥ %.1f、GC 耗时占比 < 5%%、堆峰值 < 85%%。可用档要求均值 ≤ %.1f ms、TPS ≥ %.1f、堆峰值 < 92%%。按每档最差一轮汇总。\n\n",
                cfg.optimalMaxMsptP95, cfg.optimalMinTps, cfg.acceptableMaxMsptAvg, cfg.acceptableMinTps));
            w.write("| 目标人数 | 轮数 | TPS 范围 | MSPT P95 范围 (ms) | 最差评级 | 数据质量 |\n");
            w.write("| ---: | ---: | ---: | ---: | --- | --- |\n");
            for (var s : verdict.summaries) {
                w.write(String.format(Locale.ROOT, "| %d | %d/%d | %.2f–%.2f | %.2f–%.2f | %s | %s |\n",
                    s.target(), s.rounds(), cfg.samplesPerTier, s.tpsMinimum(), s.tpsMaximum(),
                    s.p95Minimum(), s.p95Maximum(), s.valid() ? s.worst().label : "不计入", s.quality()));
            }
            w.write("\n各轮复用同一地图，独立预热。中断、轮次不齐、人数不足或所有步行假人位移均不足的档位不计入。"
                + "单轮不足 30 秒为短测，少于 3 轮不能评估稳定性。TPS 极差超过 1 或 P95 极差超过均值的 15% 记为波动大。"
                + "质量标记仅用于复测提示，不提供统计置信区间。\n\n");
            w.write("## 二、逐轮观测\n\n");
            w.write("Tick 内耗时由 Pre 到 Post 直接计时。间隔由本轮前一次 Post 到下一次 Pre 计时，含主动等待、事件外工作和调度，不能单独归因于任务。"
                + "最低 TPS 取本轮完整的 5 秒滑动窗口。真人和其他假人数量按起止及每秒快照取峰值。无可用样本时显示 NA。\n\n");
            w.write("| 档/轮 | 实际人数 | 评级 | TPS 均/低 | MSPT 均/P50/P95/P99/峰 (ms) | 间隔均/P95 (ms) | 加载区块均/净增 | 堆峰值 | GC 次数/耗时 | 进程 CPU 均值 |\n");
            w.write("| --- | ---: | --- | --- | --- | --- | --- | --- | --- | --- |\n");
            for (var t : tiers) {
                w.write(String.format(Locale.ROOT,
                    "| %d/%d | %d | %s | %.2f / %s | %.2f / %.2f / %.2f / %.2f / %.2f | %s / %s | %d / %+d | %d MB | %d / %d ms | %.1f%% |\n",
                    t.tierIndex, t.trial.round(), t.activeBots, t.grade.label, t.tpsAvg, number(t.tpsMin5s),
                    t.msptAvg, t.msptP50, t.msptP95, t.msptP99, t.msptMax, number(t.gapMeanMs), number(t.gapP95Ms),
                    t.chunksTotalAvg, t.chunksDelta, t.heapUsedPeakMB, t.gcCount, t.gcTimeMs, t.procCpuAvgPct));
            }
            w.write("\n## 三、假人行为与兼容性\n\n");
            w.write("| 档/轮 | 最低人数 | 真人峰值 | 位移达标/步行人数 | 平均水平位移 (格) | 采样飞行次数/人数 | 采样 AFK | 其他假人峰值 | 观察 |\n");
            w.write("| --- | ---: | ---: | ---: | ---: | --- | ---: | ---: | --- |\n");
            for (var t : tiers) {
                Trial a = t.trial;
                w.write(String.format(Locale.ROOT, "| %d/%d | %d | %d | %d/%d | %s | %s / %s | %s | %d | %s |\n",
                    t.tierIndex, a.round(), a.minimumBots(), t.realPlayers, a.moved(), a.walkers(), number(a.meanDistance()),
                    count(a.flyEvents()), count(a.flyBots()), count(a.afkBots()), a.externalFakes(), a.issues(t.targetBots, t.realPlayers)));
            }
            w.write("\n| 档/轮 | 预热飞行次数/人数 | 预热 AFK | 本次测试累计进入过 AFK 的人数 |\n");
            w.write("| --- | ---: | ---: | ---: |\n");
            for (var t : tiers) {
                Trial a = t.trial;
                w.write(String.format(Locale.ROOT, "| %d/%d | %s / %s | %s | %s |\n",
                    t.tierIndex, a.round(), count(a.warmup().flyEvents()), count(a.warmup().flyBots()),
                    count(a.warmup().afkBots()), count(a.afkSeen())));
            }
            w.write("\n位移指本轮起止点的水平直线距离，至少 1 格算达标。按本次假人分别统计预热（含放置）和正式采样期的 BetterGuard 飞行 WARN 与 NeoEssentials 进入 AFK 日志。累计 AFK 按本次阶梯内的假人名去重，不代表当前挂机人数。"
                + "NA 表示未安装或未接入，0 表示未观察到匹配日志。日志过滤与版本差异可能影响计数。\n");
            if (!preparations.isEmpty()) {
                w.write("\n## 四、假人准备阶段\n\n");
                w.write("等待区块和放置假人的总时间单列，不计入预热或采样。最长单次处理仅指本模组在一个 Tick 中检查区块和加入假人所用的时间，不含后台生成和其他模组的独立工作。\n\n");
                w.write("| 目标人数 | 本档新增 | 准备秒数 | 最长单次处理 (ms) | 结果 |\n");
                w.write("| ---: | ---: | ---: | ---: | --- |\n");
                for (var p : preparations) {
                    w.write(String.format(Locale.ROOT, "| %d | %d | %.2f | %.2f | %s |\n",
                        p.target(), p.added(), p.seconds(), p.longestStepMs(), p.complete() ? "完成" : "中断"));
                }
            }
            w.write("\n- 完整原始数据（可直接用 Excel 打开绘图）：`" + csvPath.getFileName() + "`\n");
        }

        return new ReportPaths(csvPath, mdPath, verdict);
    }
}
