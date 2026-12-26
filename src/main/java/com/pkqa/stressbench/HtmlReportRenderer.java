package com.pkqa.stressbench;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Generates a self-contained, zero-network, offline-viewable HTML5 report with inline SVG charts
 * at exact recorded granularity (no synthetic interpolation, no CDN or web server needed).
 */
final class HtmlReportRenderer {

    private HtmlReportRenderer() {}

    static String render(
        String runId,
        String generatedAt,
        StressBenchConfig cfg,
        TierMetrics.RunMetadata meta,
        List<TierMetrics> tiers,
        TierMetrics.Verdict verdict,
        List<PlacementQueue.Stats> preparations,
        String csvFileName,
        String mdFileName,
        String metaFileName,
        String osInfo,
        int availProcs,
        String javaInfo,
        long maxHeapMB
    ) {
        StressBenchI18n.Lang lang = meta.language() != null ? meta.language() : StressBenchI18n.Lang.ZH_CN;
        boolean en = lang.isEnglish();

        String titleBase = en ? "StressBench Benchmark Report" : "StressBench 服务端阶梯压测报告";
        String runLabel = (meta.runName() != null && !meta.runName().isBlank()) ? meta.runName() : runId;
        String pageTitle = escapeHtml(titleBase + " · " + runLabel);

        StringBuilder sb = new StringBuilder(16384);
        sb.append("<!doctype html>\n<html lang=\"").append(en ? "en" : "zh-CN").append("\"><head>\n");
        sb.append("<meta charset=\"utf-8\">\n");
        sb.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n");
        sb.append("<title>").append(pageTitle).append("</title>\n");
        sb.append("<style>\n").append(CSS).append("\n</style>\n");
        sb.append("</head><body>\n");

        // Header
        sb.append("<header><div class=\"wrap\">");
        sb.append("<div class=\"meta\">");
        sb.append("<span>STRESSBENCH ").append(escapeHtml(meta.stressBenchVersion())).append(" · MC ")
            .append(escapeHtml(meta.minecraftVersion())).append(" · ")
            .append(escapeHtml(meta.loaderName())).append(' ').append(escapeHtml(meta.loaderVersion())).append("</span>");
        sb.append("<span>ID: ").append(escapeHtml(runId)).append(" · ").append(escapeHtml(generatedAt)).append("</span>");
        sb.append("</div>");
        sb.append("<h1>").append(escapeHtml(runLabel)).append("</h1>");
        sb.append("<p class=\"sub\">")
            .append(escapeHtml(meta.modeDisplay(lang))).append(" · ")
            .append(escapeHtml(meta.ladderLabel(lang))).append(" · ")
            .append(escapeHtml(meta.startBots() + " → " + meta.maxBots()
                + (en ? " bots (step " : " 假人（步进 ") + meta.stepBots()
                + (en ? ", " : "，") + cfg.samplesPerTier
                + (en ? " round/tier, warmup " : " 轮/档，预热 ") + meta.warmupSec()
                + (en ? "s, hold " : "s，采样 ") + meta.holdSec()
                + (en ? "s)" : "s）")))
            .append("</p>");
        sb.append("<div class=\"badges\">");
        sb.append("<span class=\"badge\">").append(escapeHtml(en ? "Stop: " : "结束: "))
            .append(escapeHtml(meta.stopReason())).append("</span>");
        sb.append("<span class=\"badge\">").append(escapeHtml(en ? "Map: " : "地图: "))
            .append(escapeHtml(meta.mapStatus())).append("</span>");
        sb.append("<span class=\"badge\">").append(escapeHtml(String.format(Locale.ROOT,
            "VD=%d / SD=%d / Preload=%d", meta.viewDistance(), meta.simDistance(), cfg.preloadConcurrency)))
            .append("</span>");
        if (verdict.speedAdjusted || meta.tickRateModified()) {
            sb.append("<span class=\"badge warn\">").append(escapeHtml(String.format(Locale.ROOT,
                en ? "Speed-Adjusted Experiment: %.1f-%.1f TPS (Non-20 TPS)" : "调速实验: %.1f–%.1f TPS (非标准 20 TPS)",
                verdict.targetTickRateMin, verdict.targetTickRateMax))).append("</span>");
        }
        if (meta.modpackId() != null && !meta.modpackId().isBlank()) {
            sb.append("<span class=\"badge\">").append(escapeHtml((en ? "Modpack: " : "整合包: ") + meta.modpackId()))
                .append("</span>");
        }
        sb.append("</div></div></header>\n");

        sb.append("<main class=\"wrap\">\n");
        sb.append("<nav class=\"nav\">");
        sb.append("<a href=\"#summary\">").append(en ? "Executive Summary" : "核心结论与质量").append("</a>");
        sb.append("<a href=\"#charts\">").append(en ? "Recorded Trends" : "实测趋势图").append("</a>");
        sb.append("<a href=\"#rounds\">").append(en ? "Per-Round Detail" : "逐轮明细").append("</a>");
        sb.append("<a href=\"#alerts\">").append(en ? "Behavior & Alerts" : "行为与告警").append("</a>");
        sb.append("<a href=\"#prep\">").append(en ? "Preparation Cost" : "准备成本").append("</a>");
        sb.append("<a href=\"#env\">").append(en ? "Environment & Files" : "环境与文件").append("</a>");
        sb.append("</nav>\n");

        // Section 1: Summary Cards & Homepage Table
        sb.append("<section id=\"summary\"><h2>").append(en ? "1. Verdict & Data Quality" : "一、核心结论与数据质量").append("</h2>\n");
        TierMetrics.EmergencySnapshot emerg = meta.resolvedEmergencySnapshot();
        if (emerg != null) {
            sb.append("<div class=\"box\" style=\"border-left:4px solid var(--danger);background:#fff5f5\"><h3>")
                .append(en ? "Emergency Guard Trigger Snapshot" : "紧急保护触发实测")
                .append("</h3><div class=\"kv-grid\">")
                .append(kv(en ? "Active Stage" : "运行阶段", emerg.stageText(lang)))
                .append(kv(en ? "5s Window TPS" : "5 秒窗口 TPS", emerg.windowTpsText(lang)))
                .append(kv(en ? "5s Window Mean MSPT" : "5 秒窗口均值 MSPT", emerg.windowMeanMsptText(lang)))
                .append(kv(en ? "Heap Usage" : "堆占用", emerg.heapText(lang)))
                .append(kv(en ? "Triggered By" : "触发条件", emerg.conditionsText(lang)))
                .append("</div></div>\n");
        }
        sb.append("<div class=\"cards\">");
        sb.append(metricCard(
            en ? "Qualified Optimal (This Run)" : "本次达标 · 流畅最高档",
            verdict.optimalBotText(lang),
            verdict.optimalCaveat(lang),
            verdict.speedAdjusted ? "warn" : (verdict.optimalBots > 0 ? (verdict.hasSpikeRiskInOptimal ? "warn" : "ok") : "muted")
        ));
        sb.append(metricCard(
            en ? "Qualified Acceptable (This Run)" : "本次达标 · 可用最高档",
            verdict.maxBotText(lang),
            verdict.acceptableCaveat(lang),
            verdict.speedAdjusted ? "warn" : (verdict.maxBots > 0 ? (verdict.hasSpikeRiskInAcceptable ? "warn" : "ok") : "muted")
        ));
        sb.append(metricCard(
            en ? "Repeat-Verified Optimal (>=3x, >=30s)" : "已重复验证 · 流畅最高档",
            verdict.verifiedOptimalText(lang),
            verdict.speedAdjusted
                ? (en ? "Disabled for non-20 TPS speed-adjusted runs" : "调速实验不计入标准 20 TPS 重复验证容量")
                : (en ? "Requires >=3 complete rounds, >=30s each, no interference or severe spikes"
                      : "需满足每档 >=3 轮、单轮 >=30s、无干扰且无严重尖峰/掉速"),
            verdict.verifiedOptimalBots > 0 ? "ok" : "warn"
        ));
        sb.append(metricCard(
            en ? "Worst Observed Spike / Min 5s TPS" : "全轮最差尖峰 / 最低5秒TPS",
            verdict.worstTailHeadline(lang),
            en ? "Always inspect tail latency & 5s dips alongside averages"
               : "平均值与 P95 可能掩盖偶发卡顿，需与最长 Tick 同步判断",
            verdict.anySevereSpike || verdict.anyWindowDrop ? "danger" : "ok"
        ));
        sb.append("</div>\n");

        // Diagnostics & Retest Guidance
        sb.append("<div class=\"box diag\"><h3>").append(en ? "Diagnostics & Retest Guidance" : "诊断说明与复测建议").append("</h3><ul>");
        for (String line : verdict.diagnostics(lang, meta)) {
            sb.append("<li>").append(escapeHtml(line)).append("</li>");
        }
        sb.append("</ul><p class=\"note\">")
            .append(escapeHtml(en
                ? "Synthetic fake bots do not simulate client networking, inventory/container interactions, or player-built farms. Do not extrapolate a fixed real-player multiplier."
                : "实测值仅反映本次假人负载，未模拟真实客户端网络、容器操作或基地机器，不按固定比例推算真人上限。区分实测值、阈值评级、数据质量与复测建议。"))
            .append("</p></div>\n");

        // Homepage Summary Table
        sb.append("<div class=\"box\"><h3>").append(en ? "Tier Summary" : "各档汇总（含尾延迟与风险标记）").append("</h3>");
        if (verdict.summaries.isEmpty()) {
            sb.append("<p class=\"empty\">").append(escapeHtml(en
                ? "No sampling rounds were recorded in this run (stopped before entering HOLD sampling). Check the Preparation Cost section below."
                : "本次运行尚未进入正式采样即已停止（无采样行）。请查看下方「假人准备阶段」与「结束原因」。"))
                .append("</p>");
        } else {
            sb.append("<div class=\"tbl-wrap\"><table><thead><tr>");
            sb.append("<th>").append(en ? "Target Bots" : "目标人数").append("</th>");
            sb.append("<th>").append(en ? "Rounds" : "轮数").append("</th>");
            sb.append("<th>").append(en ? "Avg TPS" : "平均 TPS").append("</th>");
            sb.append("<th>").append(en ? "Min 5s TPS" : "最低 5s TPS").append("</th>");
            sb.append("<th>").append(en ? "MSPT P95 (ms)" : "MSPT P95 (ms)").append("</th>");
            sb.append("<th>").append(en ? "MSPT P99 (ms)" : "MSPT P99 (ms)").append("</th>");
            sb.append("<th>").append(en ? "Max Tick (ms)" : "最长 Tick (ms)").append("</th>");
            sb.append("<th>").append(en ? ">50ms Ticks" : "超50ms占比").append("</th>");
            sb.append("<th>").append(en ? "Grade" : "评级").append("</th>");
            sb.append("<th>").append(en ? "Quality & Risks" : "数据质量与风险提示").append("</th>");
            sb.append("</tr></thead><tbody>");
            for (TierSummary s : verdict.summaries) {
                String cls = !s.valid() ? "pill muted"
                    : (s.speedAdjusted() ? "pill warn"
                        : (s.worst() == TierMetrics.Grade.OVERLOADED ? "pill danger"
                            : (s.hasStutterRisk() ? "pill warn"
                                : (s.worst() == TierMetrics.Grade.OPTIMAL ? "pill ok" : "pill warn"))));
                sb.append("<tr>");
                sb.append("<td class=\"num\">").append(s.target()).append("</td>");
                sb.append("<td class=\"num\">").append(s.rounds()).append('/').append(s.plannedRounds()).append("</td>");
                sb.append("<td class=\"num\">").append(rangeText(s.tpsMinimum(), s.tpsMaximum())).append("</td>");
                sb.append("<td class=\"num\">").append(TierMetrics.number(s.min5sTps())).append("</td>");
                sb.append("<td class=\"num\">").append(rangeText(s.p95Minimum(), s.p95Maximum())).append("</td>");
                sb.append("<td class=\"num\">").append(String.format(Locale.ROOT, "%.2f", s.p99Maximum())).append("</td>");
                sb.append("<td class=\"num").append(s.hasSevereSpike() ? " hot" : "").append("\">")
                    .append(String.format(Locale.ROOT, "%.2f", s.maxTickMs())).append("</td>");
                sb.append("<td class=\"num\">").append(String.format(Locale.ROOT, "%.2f%%", s.maxOver50Pct())).append("</td>");
                sb.append("<td><span class=\"").append(cls).append("\">").append(escapeHtml(s.gradeDisplay(lang))).append("</span></td>");
                sb.append("<td>").append(escapeHtml(s.quality())).append("</td>");
                sb.append("</tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</div></section>\n");

        // Section 2: Inline SVG Charts (exact recorded per-round granularity)
        sb.append("<section id=\"charts\"><h2>").append(en ? "2. Recorded Tier & Round Charts" : "二、各档实测趋势图").append("</h2>\n");
        sb.append("<p class=\"note\">").append(escapeHtml(en
            ? "Each point represents an actual recorded sampling round (no interpolated per-second curves). Dashed hollow markers indicate truncated/incomplete rounds."
            : "图中每个数据点对应一次真实记录的采样轮次，不插值伪造逐秒曲线。虚线空心点表示提前截断的未完成轮次。")).append("</p>\n");
        if (tiers.isEmpty()) {
            sb.append("<div class=\"box\"><p class=\"empty\">").append(escapeHtml(en
                ? "No completed or partial sampling rounds to chart."
                : "暂无可绘制的采样轮次数据。")).append("</p></div>\n");
        } else {
            sb.append("<div class=\"chart-grid\">");
            sb.append("<div class=\"box chart-box\"><h3>").append(en ? "TPS (Avg & Min 5s Window)" : "TPS 变化（平均 TPS 与 最低 5 秒 TPS）")
                .append("</h3>").append(buildTpsSvg(tiers, cfg, en)).append("</div>");
            sb.append("<div class=\"box chart-box\"><h3>").append(en ? "MSPT Distribution & Peak Spikes (ms)" : "MSPT 分位数与最长 Tick 尖峰 (ms)")
                .append("</h3>").append(buildMsptSvg(tiers, cfg, en)).append("</div>");
            sb.append("<div class=\"box chart-box wide\"><h3>").append(en ? "Loaded Chunks, Heap Peak % & Process CPU %" : "加载区块、堆峰值占比与进程 CPU")
                .append("</h3>").append(buildResourceSvg(tiers, en)).append("</div>");
            sb.append("</div>\n");
        }
        sb.append("</section>\n");

        // Section 3: Per-Round Details with client-side filter (works statically without JS too)
        sb.append("<section id=\"rounds\"><h2>").append(en ? "3. Per-Round Observations" : "三、逐轮实测明细").append("</h2>\n");
        sb.append("<div class=\"box\">");
        if (!tiers.isEmpty()) {
            sb.append("<div class=\"filters\" role=\"group\">");
            sb.append("<button type=\"button\" class=\"fbtn active\" data-filter=\"all\">").append(en ? "All Rounds" : "全部轮次").append("</button>");
            sb.append("<button type=\"button\" class=\"fbtn\" data-filter=\"complete\">").append(en ? "Complete Only" : "仅完整采样").append("</button>");
            sb.append("<button type=\"button\" class=\"fbtn\" data-filter=\"flagged\">").append(en ? "Spikes / Anomalies" : "仅异常与尖峰").append("</button>");
            sb.append("</div>");
            sb.append("<div class=\"tbl-wrap\"><table id=\"rounds-table\"><thead><tr>");
            sb.append("<th>").append(en ? "Tier/Rd" : "档/轮").append("</th>");
            sb.append("<th>").append(en ? "Bots" : "实际/目标").append("</th>");
            sb.append("<th>").append(en ? "Dur(s)" : "时长(s)").append("</th>");
            sb.append("<th>").append(en ? "Grade" : "本轮状态").append("</th>");
            sb.append("<th>").append(en ? "TPS Avg / Min5s" : "TPS 均 / 低5s").append("</th>");
            sb.append("<th>").append(en ? "MSPT Avg/P50/P95/P99/Max" : "MSPT 均/P50/P95/P99/峰 (ms)").append("</th>");
            sb.append("<th>").append(en ? ">50ms%" : "超50ms%").append("</th>");
            sb.append("<th>").append(en ? "Gap Avg/P95" : "间隔均/P95").append("</th>");
            sb.append("<th>").append(en ? "Chunks (Delta)" : "区块 (净增)").append("</th>");
            sb.append("<th>").append(en ? "Entities" : "实体").append("</th>");
            sb.append("<th>").append(en ? "Heap Peak" : "堆峰值").append("</th>");
            sb.append("<th>").append(en ? "GC" : "GC 次/耗时").append("</th>");
            sb.append("<th>").append(en ? "Proc CPU" : "进程CPU").append("</th>");
            sb.append("</tr></thead><tbody>");
            for (TierMetrics t : tiers) {
                boolean flagged = !t.trial.complete() || t.isSevereSpike() || t.isWindowTpsDrop()
                    || t.trial.contaminated() || t.grade == TierMetrics.Grade.OVERLOADED || t.realPlayers > 0;
                sb.append("<tr data-complete=\"").append(t.trial.complete()).append("\" data-flagged=\"").append(flagged).append("\">");
                sb.append("<td>").append(t.tierIndex).append('/').append(t.trial.round()).append("</td>");
                sb.append("<td class=\"num\">").append(t.activeBots).append('/').append(t.targetBots).append("</td>");
                sb.append("<td class=\"num\">").append(String.format(Locale.ROOT, "%.1f", t.durationSec)).append("</td>");
                sb.append("<td>").append(escapeHtml(t.effectiveGradeLabel(lang, verdict.speedAdjusted))).append("</td>");
                sb.append("<td class=\"num\">").append(String.format(Locale.ROOT, "%.2f / %s", t.tpsAvg, TierMetrics.number(t.tpsMin5s))).append("</td>");
                sb.append("<td class=\"num\">").append(String.format(Locale.ROOT, "%.2f / %.2f / %.2f / %.2f / %.2f",
                    t.msptAvg, t.msptP50, t.msptP95, t.msptP99, t.msptMax)).append("</td>");
                sb.append("<td class=\"num\">").append(String.format(Locale.ROOT, "%.2f%%", t.over50Pct)).append("</td>");
                sb.append("<td class=\"num\">").append(TierMetrics.number(t.gapMeanMs)).append(" / ").append(TierMetrics.number(t.gapP95Ms)).append("</td>");
                sb.append("<td class=\"num\">").append(t.chunksTotalAvg).append(" (").append(String.format(Locale.ROOT, "%+d", t.chunksDelta)).append(")</td>");
                sb.append("<td class=\"num\">").append(t.entitiesTotalAvg).append("</td>");
                sb.append("<td class=\"num\">").append(t.heapUsedPeakMB).append(" MB (").append(String.format(Locale.ROOT, "%.1f%%", t.heapPeakPct)).append(")</td>");
                sb.append("<td class=\"num\">").append(t.gcCount).append(" / ").append(t.gcTimeMs).append("ms</td>");
                sb.append("<td class=\"num\">").append(String.format(Locale.ROOT, "%.1f%%", t.procCpuAvgPct)).append("</td>");
                sb.append("</tr>");
            }
            sb.append("</tbody></table></div>");
        } else {
            sb.append("<p class=\"empty\">").append(escapeHtml(en ? "No per-round rows recorded." : "无逐轮采样明细。")).append("</p>");
        }
        sb.append("</div></section>\n");

        // Section 4: Behavior & Alerts
        sb.append("<section id=\"alerts\"><h2>").append(en ? "4. Bot Behavior & Compatibility Alerts" : "四、假人行为与兼容性告警").append("</h2>\n");
        sb.append("<div class=\"box\">");
        if (tiers.isEmpty()) {
            sb.append("<p class=\"empty\">").append(escapeHtml(en ? "No behavior rows recorded." : "无行为观察记录。")).append("</p>");
        } else {
            sb.append("<div class=\"tbl-wrap\"><table><thead><tr>");
            sb.append("<th>").append(en ? "Tier/Rd" : "档/轮").append("</th>");
            sb.append("<th>").append(en ? "Min Bots" : "最低人数").append("</th>");
            sb.append("<th>").append(en ? "Real Peak" : "真人峰值").append("</th>");
            sb.append("<th>").append(en ? "Walkers Moved" : "位移达标/步行").append("</th>");
            sb.append("<th>").append(en ? "Mean Disp (m)" : "平均水平位移").append("</th>");
            sb.append("<th>").append(en ? "Hold Fly (Ev/Bot)" : "采样飞行(次/人)").append("</th>");
            sb.append("<th>").append(en ? "Hold AFK" : "采样 AFK").append("</th>");
            sb.append("<th>").append(en ? "Warmup Fly/AFK" : "预热飞行/AFK").append("</th>");
            sb.append("<th>").append(en ? "Ever AFK" : "累计AFK").append("</th>");
            sb.append("<th>").append(en ? "Observations" : "异常观察").append("</th>");
            sb.append("</tr></thead><tbody>");
            for (TierMetrics t : tiers) {
                Trial a = t.trial;
                sb.append("<tr>");
                sb.append("<td>").append(t.tierIndex).append('/').append(a.round()).append("</td>");
                sb.append("<td class=\"num\">").append(a.minimumBots()).append("</td>");
                sb.append("<td class=\"num\">").append(t.realPlayers).append("</td>");
                sb.append("<td class=\"num\">").append(a.moved()).append('/').append(a.walkers()).append("</td>");
                sb.append("<td class=\"num\">").append(TierMetrics.number(a.meanDistance())).append("</td>");
                sb.append("<td class=\"num\">").append(countText(a.flyEvents())).append(" / ").append(countText(a.flyBots())).append("</td>");
                sb.append("<td class=\"num\">").append(countText(a.afkBots())).append("</td>");
                sb.append("<td class=\"num\">").append(countText(a.warmup().flyEvents())).append(" / ").append(countText(a.warmup().afkBots())).append("</td>");
                sb.append("<td class=\"num\">").append(countText(a.afkSeen())).append("</td>");
                sb.append("<td>").append(escapeHtml(a.issues(t.targetBots, t.realPlayers, lang))).append("</td>");
                sb.append("</tr>");
            }
            sb.append("</tbody></table></div>");
            sb.append("<p class=\"note\">").append(escapeHtml(en
                ? "Displacement is net start-to-end horizontal distance (>= 1 block counts as moved; < 1 block is low walker displacement and does not by itself prove continuous blockage). AFK alerts are classified by actual registered bot role (stationary, walking, both, or role unknown) and still disqualify repeat-verification under strict AFK rules. NA means the alert source mod is not installed or unavailable (unmonitored, distinct from 0 observed alerts)."
                : "位移指本轮起止点的水平直线距离（>= 1 格为达标，< 1 格记为步行位移不足，首尾净位移小不等于已证实全程受阻）。挂机(AFK)按假人实际注册角色区分驻留、步行、两者都有或角色未知，仍按严格 AFK 干扰规则提示复核。NA 表示对应告警源未安装或不可用（未监控，不等同于 0 次告警）。"))
                .append("</p>");
        }
        sb.append("</div></section>\n");
        sb.append("<section id=\"prep\"><h2>").append(en ? "5. Bot Preparation & Chunk Staging Cost" : "五、假人准备阶段与区块加载成本").append("</h2>\n");
        sb.append("<div class=\"box\">");
        if (preparations.isEmpty()) {
            sb.append("<p class=\"empty\">").append(escapeHtml(en ? "No preparation cost records." : "无准备阶段记录。")).append("</p>");
        } else {
            sb.append("<div class=\"tbl-wrap\"><table><thead><tr>");
            sb.append("<th>").append(en ? "Target Bots" : "目标人数").append("</th>");
            sb.append("<th>").append(en ? "Added" : "本档新增").append("</th>");
            sb.append("<th>").append(en ? "Duration (s)" : "准备耗时 (s)").append("</th>");
            sb.append("<th>").append(en ? "Longest Step (ms)" : "最长单次处理 (ms)").append("</th>");
            sb.append("<th>").append(en ? "Status" : "结果").append("</th>");
            sb.append("</tr></thead><tbody>");
            for (PlacementQueue.Stats p : preparations) {
                sb.append("<tr>");
                sb.append("<td class=\"num\">").append(p.target()).append("</td>");
                sb.append("<td class=\"num\">").append(p.added()).append("</td>");
                sb.append("<td class=\"num\">").append(String.format(Locale.ROOT, "%.2f", p.seconds())).append("</td>");
                sb.append("<td class=\"num\">").append(String.format(Locale.ROOT, "%.2f", p.longestStepMs())).append("</td>");
                sb.append("<td><span class=\"pill ").append(p.complete() ? "ok" : "danger").append("\">")
                    .append(escapeHtml(p.complete() ? (en ? "Completed" : "完成") : (en ? "Interrupted" : "中断")))
                    .append("</span></td>");
                sb.append("</tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</div></section>\n");

        // Section 6: Environment & Files
        sb.append("<section id=\"env\"><h2>").append(en ? "6. Environment & Related Files" : "六、运行环境与关联文件").append("</h2>\n");
        sb.append("<div class=\"box kv-grid\">");
        sb.append(kv(en ? "Run ID" : "运行编号", runId));
        sb.append(kv(en ? "StressBench / Loader / BedSheet" : "版本信息",
            "StressBench " + meta.stressBenchVersion() + " / " + meta.loaderName() + " " + meta.loaderVersion()
                + " / BedSheet " + meta.bedsheetVersion()));
        sb.append(kv(en ? "Modpack / Loaded Mods" : "整合包标识 / 模组数",
            (meta.modpackId() == null || meta.modpackId().isBlank() ? (en ? "(unspecified)" : "(未指定)") : meta.modpackId())
                + (meta.loadedModCount() >= 0 ? " (" + meta.loadedModCount() + " mods)" : "")));
        sb.append(kv(en ? "OS / CPU / JVM / Max Heap" : "硬件与 JVM",
            osInfo + " | Cores: " + availProcs + " | " + javaInfo + " | Max Heap: " + maxHeapMB + " MB"));
        sb.append(kv(en ? "Thresholds" : "评级阈值",
            String.format(Locale.ROOT, "Optimal: P95<=%.1fms & TPS>=%.1f | Acceptable: Avg<=%.1fms & TPS>=%.1f",
                cfg.optimalMaxMsptP95, cfg.optimalMinTps, cfg.acceptableMaxMsptAvg, cfg.acceptableMinTps)));
        sb.append(kv(en ? "Target Tick Rate" : "目标 Tick 速率",
            String.format(Locale.ROOT, "%.1f TPS (min %.1f / max %.1f)",
                meta.targetTickRateStart(), meta.targetTickRateMin(), meta.targetTickRateMax())));
        sb.append(kv(en ? "Companion Files" : "同批次文件",
            csvFileName + " · " + mdFileName + " · " + metaFileName));
        sb.append(kv(en ? "Compare Command" : "对比指令示例",
            "/stresstest compare " + runId + " <otherRunId>"));
        sb.append("</div></section>\n");

        sb.append("<footer><div class=\"wrap\">")
            .append(escapeHtml(en
                ? "Generated offline by StressBench " + meta.stressBenchVersion() + " — zero external network requests."
                : "由 StressBench " + meta.stressBenchVersion() + " 本地离线生成，不包含任何外部网络请求或 CDN 资源。"))
            .append("</div></footer>\n");

        sb.append("<div id=\"svg-tip\" class=\"svg-tip\" hidden></div>\n");
        sb.append("<script>\n").append(JS).append("\n</script>\n");
        sb.append("</body></html>\n");
        return sb.toString();
    }

    private static String metricCard(String label, String value, String sub, String tone) {
        return "<div class=\"card " + tone + "\"><div class=\"card-lbl\">" + escapeHtml(label)
            + "</div><div class=\"card-val\">" + escapeHtml(value)
            + "</div><div class=\"card-sub\">" + escapeHtml(sub) + "</div></div>";
    }

    private static String kv(String k, String v) {
        return "<div class=\"kv\"><div class=\"k\">" + escapeHtml(k) + "</div><div class=\"v\">" + escapeHtml(v) + "</div></div>";
    }

    private static String rangeText(double min, double max) {
        if (Math.abs(max - min) < 0.005) return String.format(Locale.ROOT, "%.2f", min);
        return String.format(Locale.ROOT, "%.2f–%.2f", min, max);
    }

    private static String countText(int value) {
        return value < 0 ? "NA" : Integer.toString(value);
    }

    private static String buildTpsSvg(List<TierMetrics> tiers, StressBenchConfig cfg, boolean en) {
        int w = 520, h = 240, padL = 44, padR = 18, padT = 20, padB = 38;
        int pw = w - padL - padR, ph = h - padT - padB;
        int n = tiers.size();
        double maxObs = 20.0;
        for (TierMetrics t : tiers) {
            if (Double.isFinite(t.tpsAvg)) maxObs = Math.max(maxObs, t.tpsAvg);
            if (Double.isFinite(t.tpsMin5s)) maxObs = Math.max(maxObs, t.tpsMin5s);
        }
        double yMax = maxObs <= 20.5 ? 20.0 : Math.ceil(maxObs / 10.0) * 10.0;

        StringBuilder s = new StringBuilder();
        s.append("<svg class=\"chart\" viewBox=\"0 0 ").append(w).append(' ').append(h).append("\" role=\"img\">");
        for (int i = 0; i <= 4; i++) {
            double tick = yMax * i / 4.0;
            double y = padT + ph * (1.0 - tick / yMax);
            s.append(String.format(Locale.ROOT, "<line x1=\"%d\" y1=\"%.1f\" x2=\"%d\" y2=\"%.1f\" class=\"grid\"/>", padL, y, w - padR, y));
            s.append(String.format(Locale.ROOT, "<text x=\"%d\" y=\"%.1f\" class=\"axis\" text-anchor=\"end\">%.0f</text>", padL - 6, y + 4, tick));
        }
        // Threshold lines (plus 20 TPS standard line when yMax > 20)
        if (yMax > 20.0) {
            double y20 = padT + ph * (1.0 - 20.0 / yMax);
            s.append(String.format(Locale.ROOT, "<line x1=\"%d\" y1=\"%.1f\" x2=\"%d\" y2=\"%.1f\" class=\"ref-ok\"/>", padL, y20, w - padR, y20));
        }
        double yOpt = padT + ph * (1.0 - Math.min(yMax, cfg.optimalMinTps) / yMax);
        double yAcc = padT + ph * (1.0 - Math.min(yMax, cfg.acceptableMinTps) / yMax);
        s.append(String.format(Locale.ROOT, "<line x1=\"%d\" y1=\"%.1f\" x2=\"%d\" y2=\"%.1f\" class=\"ref-ok\"/>", padL, yOpt, w - padR, yOpt));
        s.append(String.format(Locale.ROOT, "<line x1=\"%d\" y1=\"%.1f\" x2=\"%d\" y2=\"%.1f\" class=\"ref-warn\"/>", padL, yAcc, w - padR, yAcc));

        StringBuilder avgPts = new StringBuilder();
        StringBuilder minPts = new StringBuilder();
        for (int i = 0; i < n; i++) {
            TierMetrics t = tiers.get(i);
            double x = pointX(i, n, padL, pw);
            double yAvg = padT + ph * (1.0 - Math.min(yMax, Math.max(0.0, t.tpsAvg)) / yMax);
            avgPts.append(String.format(Locale.ROOT, "%.1f,%.1f ", x, yAvg));
            if (Double.isFinite(t.tpsMin5s)) {
                double yMin = padT + ph * (1.0 - Math.min(yMax, Math.max(0.0, t.tpsMin5s)) / yMax);
                minPts.append(String.format(Locale.ROOT, "%.1f,%.1f ", x, yMin));
            }
            if (shouldDrawXLabel(i, n)) {
                s.append(String.format(Locale.ROOT, "<text x=\"%.1f\" y=\"%d\" class=\"axis\" text-anchor=\"middle\">%s</text>",
                    x, h - 14, escapeHtml(roundXLabel(t))));
            }
        }
        if (n >= 2) {
            s.append("<polyline fill=\"none\" class=\"line-primary\" points=\"").append(avgPts.toString().trim()).append("\"/>");
            if (minPts.length() > 0 && minPts.toString().trim().contains(" ")) {
                s.append("<polyline fill=\"none\" class=\"line-warn\" points=\"").append(minPts.toString().trim()).append("\"/>");
            }
        }
        for (int i = 0; i < n; i++) {
            TierMetrics t = tiers.get(i);
            double x = pointX(i, n, padL, pw);
            double yAvg = padT + ph * (1.0 - Math.min(yMax, Math.max(0.0, t.tpsAvg)) / yMax);
            String tip = String.format(Locale.ROOT, "%s | Avg TPS %.2f | Min5s %s | %s",
                roundXLabel(t), t.tpsAvg, TierMetrics.number(t.tpsMin5s),
                t.trial.complete() ? (en ? "Complete" : "完整") : (en ? "Truncated" : "截断"));
            s.append(String.format(Locale.ROOT, "<circle cx=\"%.1f\" cy=\"%.1f\" r=\"4.5\" class=\"%s\" data-tip=\"%s\"/>",
                x, yAvg, t.trial.complete() ? "pt-primary" : "pt-trunc", escapeHtml(tip)));
            if (Double.isFinite(t.tpsMin5s)) {
                double yMin = padT + ph * (1.0 - Math.min(yMax, Math.max(0.0, t.tpsMin5s)) / yMax);
                s.append(String.format(Locale.ROOT, "<circle cx=\"%.1f\" cy=\"%.1f\" r=\"3.5\" class=\"pt-warn\" data-tip=\"%s\"/>",
                    x, yMin, escapeHtml(tip)));
            }
        }
        s.append("</svg>");
        s.append("<div class=\"legend\"><span><i class=\"sw primary\"></i>").append(en ? "Avg TPS" : "平均 TPS")
            .append("</span><span><i class=\"sw warn\"></i>").append(en ? "Min 5s TPS" : "最低 5s TPS")
            .append("</span><span><i class=\"sw trunc\"></i>").append(en ? "Truncated" : "截断样本").append("</span></div>");
        return s.toString();
    }

    private static String buildMsptSvg(List<TierMetrics> tiers, StressBenchConfig cfg, boolean en) {
        int w = 520, h = 240, padL = 48, padR = 18, padT = 24, padB = 38;
        int pw = w - padL - padR, ph = h - padT - padB;
        int n = tiers.size();

        // Keep core scale readable around P99 / 50ms budget; cap extreme single-tick spikes with callout pills
        double coreMax = Math.max(60.0, cfg.acceptableMaxMsptAvg * 1.25);
        for (TierMetrics t : tiers) {
            coreMax = Math.max(coreMax, t.msptP99 * 1.15);
            if (t.msptMax <= coreMax * 2.0) {
                coreMax = Math.max(coreMax, t.msptMax * 1.1);
            }
        }
        double yMax = Math.ceil(coreMax / 10.0) * 10.0;

        StringBuilder s = new StringBuilder();
        s.append("<svg class=\"chart\" viewBox=\"0 0 ").append(w).append(' ').append(h).append("\" role=\"img\">");
        for (int i = 0; i <= 4; i++) {
            double val = yMax * i / 4.0;
            double y = padT + ph * (1.0 - val / yMax);
            s.append(String.format(Locale.ROOT, "<line x1=\"%d\" y1=\"%.1f\" x2=\"%d\" y2=\"%.1f\" class=\"grid\"/>", padL, y, w - padR, y));
            s.append(String.format(Locale.ROOT, "<text x=\"%d\" y=\"%.1f\" class=\"axis\" text-anchor=\"end\">%.0f</text>", padL - 6, y + 4, val));
        }
        // 50ms tick budget & optimal P95 reference lines
        double y50 = padT + ph * (1.0 - Math.min(yMax, 50.0) / yMax);
        double yOpt = padT + ph * (1.0 - Math.min(yMax, cfg.optimalMaxMsptP95) / yMax);
        s.append(String.format(Locale.ROOT, "<line x1=\"%d\" y1=\"%.1f\" x2=\"%d\" y2=\"%.1f\" class=\"ref-danger\"/>", padL, y50, w - padR, y50));
        s.append(String.format(Locale.ROOT, "<line x1=\"%d\" y1=\"%.1f\" x2=\"%d\" y2=\"%.1f\" class=\"ref-ok\"/>", padL, yOpt, w - padR, yOpt));

        StringBuilder avgPts = new StringBuilder();
        StringBuilder p95Pts = new StringBuilder();
        StringBuilder p99Pts = new StringBuilder();
        for (int i = 0; i < n; i++) {
            TierMetrics t = tiers.get(i);
            double x = pointX(i, n, padL, pw);
            avgPts.append(String.format(Locale.ROOT, "%.1f,%.1f ", x, padT + ph * (1.0 - Math.min(yMax, t.msptAvg) / yMax)));
            p95Pts.append(String.format(Locale.ROOT, "%.1f,%.1f ", x, padT + ph * (1.0 - Math.min(yMax, t.msptP95) / yMax)));
            p99Pts.append(String.format(Locale.ROOT, "%.1f,%.1f ", x, padT + ph * (1.0 - Math.min(yMax, t.msptP99) / yMax)));
            if (shouldDrawXLabel(i, n)) {
                s.append(String.format(Locale.ROOT, "<text x=\"%.1f\" y=\"%d\" class=\"axis\" text-anchor=\"middle\">%s</text>",
                    x, h - 14, escapeHtml(roundXLabel(t))));
            }
        }
        if (n >= 2) {
            s.append("<polyline fill=\"none\" class=\"line-muted\" points=\"").append(avgPts.toString().trim()).append("\"/>");
            s.append("<polyline fill=\"none\" class=\"line-primary\" points=\"").append(p95Pts.toString().trim()).append("\"/>");
            s.append("<polyline fill=\"none\" class=\"line-warn\" points=\"").append(p99Pts.toString().trim()).append("\"/>");
        }
        for (int i = 0; i < n; i++) {
            TierMetrics t = tiers.get(i);
            double x = pointX(i, n, padL, pw);
            double yP95 = padT + ph * (1.0 - Math.min(yMax, t.msptP95) / yMax);
            double yMaxPt = padT + ph * (1.0 - Math.min(yMax, t.msptMax) / yMax);
            String tip = String.format(Locale.ROOT, "%s | Avg %.2f / P95 %.2f / P99 %.2f / Max %.2f ms (>50ms: %.2f%%)",
                roundXLabel(t), t.msptAvg, t.msptP95, t.msptP99, t.msptMax, t.over50Pct);
            s.append(String.format(Locale.ROOT, "<circle cx=\"%.1f\" cy=\"%.1f\" r=\"4\" class=\"%s\" data-tip=\"%s\"/>",
                x, yP95, t.trial.complete() ? "pt-primary" : "pt-trunc", escapeHtml(tip)));
            if (t.msptMax > yMax) {
                s.append(String.format(Locale.ROOT, "<polygon points=\"%.1f,%.1f %.1f,%.1f %.1f,%.1f\" class=\"pt-danger\" data-tip=\"%s\"/>",
                    x, (double) padT - 4, x - 4.5, (double) padT + 4, x + 4.5, (double) padT + 4, escapeHtml(tip)));
                s.append(String.format(Locale.ROOT, "<text x=\"%.1f\" y=\"%d\" class=\"spike-lbl\" text-anchor=\"middle\">▲%.0fms</text>",
                    x, padT - 7, t.msptMax));
            } else if (t.isSevereSpike()) {
                s.append(String.format(Locale.ROOT, "<circle cx=\"%.1f\" cy=\"%.1f\" r=\"3.5\" class=\"pt-danger\" data-tip=\"%s\"/>",
                    x, yMaxPt, escapeHtml(tip)));
            }
        }
        s.append("</svg>");
        s.append("<div class=\"legend\"><span><i class=\"sw muted\"></i>").append(en ? "MSPT Avg" : "均值")
            .append("</span><span><i class=\"sw primary\"></i>P95</span><span><i class=\"sw warn\"></i>P99</span><span><i class=\"sw danger\"></i>")
            .append(en ? "50ms / Spike" : "50ms 线 / 长尖峰").append("</span></div>");
        return s.toString();
    }

    private static String buildResourceSvg(List<TierMetrics> tiers, boolean en) {
        int w = 960, h = 210, padL = 48, padR = 68, padT = 20, padB = 38;
        int pw = w - padL - padR, ph = h - padT - padB;
        int n = tiers.size();
        int maxChunks = 100;
        for (TierMetrics t : tiers) maxChunks = Math.max(maxChunks, t.chunksTotalAvg);
        int chunkScale = ((maxChunks + 499) / 500) * 500;

        StringBuilder s = new StringBuilder();
        s.append("<svg class=\"chart\" viewBox=\"0 0 ").append(w).append(' ').append(h).append("\" role=\"img\">");
        for (int p : new int[] { 0, 25, 50, 75, 100 }) {
            double y = padT + ph * (1.0 - p / 100.0);
            s.append(String.format(Locale.ROOT, "<line x1=\"%d\" y1=\"%.1f\" x2=\"%d\" y2=\"%.1f\" class=\"grid\"/>", padL, y, w - padR, y));
            s.append(String.format(Locale.ROOT, "<text x=\"%d\" y=\"%.1f\" class=\"axis\" text-anchor=\"end\">%d%%</text>", padL - 6, y + 4, p));
            s.append(String.format(Locale.ROOT, "<text x=\"%d\" y=\"%.1f\" class=\"axis\" text-anchor=\"start\">%d</text>", w - padR + 12, y + 4, chunkScale * p / 100));
        }

        StringBuilder heapPts = new StringBuilder();
        StringBuilder cpuPts = new StringBuilder();
        double barW = Math.min(24.0, Math.max(8.0, (pw / Math.max(1.0, n)) * 0.32));
        double plotInset = barW / 2.0 + 4.0;
        double innerPadL = padL + plotInset;
        double innerPw = Math.max(20.0, pw - plotInset * 2.0);
        for (int i = 0; i < n; i++) {
            TierMetrics t = tiers.get(i);
            double x = pointX(i, n, innerPadL, innerPw);
            double chH = ph * (Math.min(chunkScale, t.chunksTotalAvg) / (double) chunkScale);
            double yBar = padT + ph - chH;
            String tip = String.format(Locale.ROOT, "%s | Chunks %d (%+d) | Heap Peak %.1f%% (%dMB) | Proc CPU %.1f%%",
                roundXLabel(t), t.chunksTotalAvg, t.chunksDelta, t.heapPeakPct, t.heapUsedPeakMB, t.procCpuAvgPct);
            s.append(String.format(Locale.ROOT, "<rect x=\"%.1f\" y=\"%.1f\" width=\"%.1f\" height=\"%.1f\" class=\"bar-chunk\" data-tip=\"%s\"/>",
                x - barW / 2.0, yBar, barW, chH, escapeHtml(tip)));
            double yHeap = padT + ph * (1.0 - Math.min(100.0, Math.max(0.0, t.heapPeakPct)) / 100.0);
            double yCpu = padT + ph * (1.0 - Math.min(100.0, Math.max(0.0, t.procCpuAvgPct)) / 100.0);
            heapPts.append(String.format(Locale.ROOT, "%.1f,%.1f ", x, yHeap));
            cpuPts.append(String.format(Locale.ROOT, "%.1f,%.1f ", x, yCpu));
            if (shouldDrawXLabel(i, n)) {
                s.append(String.format(Locale.ROOT, "<text x=\"%.1f\" y=\"%d\" class=\"axis\" text-anchor=\"middle\">%s</text>",
                    x, h - 14, escapeHtml(roundXLabel(t))));
            }
        }
        if (n >= 2) {
            s.append("<polyline fill=\"none\" class=\"line-primary\" points=\"").append(heapPts.toString().trim()).append("\"/>");
            s.append("<polyline fill=\"none\" class=\"line-warn\" points=\"").append(cpuPts.toString().trim()).append("\"/>");
        }
        for (int i = 0; i < n; i++) {
            TierMetrics t = tiers.get(i);
            double x = pointX(i, n, innerPadL, innerPw);
            double yHeap = padT + ph * (1.0 - Math.min(100.0, Math.max(0.0, t.heapPeakPct)) / 100.0);
            double yCpu = padT + ph * (1.0 - Math.min(100.0, Math.max(0.0, t.procCpuAvgPct)) / 100.0);
            String tip = String.format(Locale.ROOT, "%s | Heap %.1f%% | CPU %.1f%% | Chunks %d",
                roundXLabel(t), t.heapPeakPct, t.procCpuAvgPct, t.chunksTotalAvg);
            s.append(String.format(Locale.ROOT, "<circle cx=\"%.1f\" cy=\"%.1f\" r=\"3.5\" class=\"pt-primary\" data-tip=\"%s\"/>", x, yHeap, escapeHtml(tip)));
            s.append(String.format(Locale.ROOT, "<circle cx=\"%.1f\" cy=\"%.1f\" r=\"3.5\" class=\"pt-warn\" data-tip=\"%s\"/>", x, yCpu, escapeHtml(tip)));
        }
        s.append("</svg>");
        s.append("<div class=\"legend\"><span><i class=\"sw bar\"></i>").append(en ? "Loaded Chunks (Right Axis)" : "加载区块均值（右轴）")
            .append("</span><span><i class=\"sw primary\"></i>").append(en ? "Heap Peak % (Left)" : "堆峰值 %（左轴）")
            .append("</span><span><i class=\"sw warn\"></i>").append(en ? "Process CPU % (Left)" : "进程 CPU %（左轴）").append("</span></div>");
        return s.toString();
    }

    private static double pointX(int index, int count, double padL, double pw) {
        if (count <= 1) return padL + pw / 2.0;
        return padL + (pw * index) / (double) (count - 1);
    }

    private static boolean shouldDrawXLabel(int index, int count) {
        if (count <= 10) return true;
        int step = Math.max(1, (int) Math.ceil(count / 8.0));
        return index == 0 || index == count - 1 || index % step == 0;
    }

    private static String roundXLabel(TierMetrics t) {
        return t.trial.round() > 1 ? (t.targetBots + "b#" + t.trial.round()) : (t.targetBots + "b");
    }

    static String escapeHtml(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static final String CSS = """
        *{box-sizing:border-box}
        :root{--deep:#132c31;--ink:#20353a;--muted:#52696f;--green:#006456;--warn:#92401e;--danger:#b42318;--line:#d7e1dc;--paper:#f6f8f6;--card:#ffffff}
        html,body{margin:0;max-width:100%;overflow-x:hidden;background:var(--paper);color:var(--ink);font:15px/1.65 'Segoe UI','Microsoft YaHei UI','Microsoft YaHei',system-ui,sans-serif;overflow-wrap:anywhere}
        .wrap{width:min(100% - 28px,1120px);margin:auto;max-width:100%}
        header{background:var(--deep);color:#fff;border-top:5px solid #72d6b7;padding:30px 0 26px}
        .meta{font:600 12px/1.6 Consolas,monospace;letter-spacing:.05em;color:#a4e7d3;display:flex;justify-content:space-between;flex-wrap:wrap;gap:8px}
        h1{margin:12px 0 8px;font-size:clamp(24px,3.2vw,34px);line-height:1.25}
        .sub{margin:0 0 14px;color:#d6e7e5;font-size:15px}
        .badges{display:flex;flex-wrap:wrap;gap:8px}
        .badge{background:rgba(255,255,255,.11);border:1px solid rgba(255,255,255,.18);padding:3px 10px;border-radius:999px;font-size:12.5px;color:#e8f6f2}
        .badge.warn{background:#92401e;border-color:#f3a776;color:#fff}
        .nav{display:flex;flex-wrap:wrap;gap:10px 22px;border-bottom:1px solid var(--line);padding:14px 0;margin-bottom:22px}
        .nav a{color:var(--green);text-decoration:none;font-weight:600;font-size:14px}
        .nav a:hover{text-decoration:underline;text-underline-offset:4px}
        section{margin:0 0 28px;scroll-margin-top:16px}
        h2{margin:0 0 12px;font-size:20px}
        h3{margin:0 0 10px;font-size:16px}
        .cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(230px,100%),1fr));gap:14px;margin-bottom:16px}
        .card{background:var(--card);border:1px solid var(--line);border-left:4px solid var(--green);border-radius:10px;padding:14px 16px;min-width:0}
        .card.warn{border-left-color:var(--warn)}
        .card.danger{border-left-color:var(--danger)}
        .card.muted{border-left-color:#8aa0a6}
        .card-lbl{font-size:12.5px;color:var(--muted);font-weight:600}
        .card-val{font-size:18px;font-weight:700;margin:4px 0;color:var(--deep)}
        .card-sub{font-size:12.5px;color:var(--muted)}
        .box{background:var(--card);border:1px solid var(--line);border-radius:11px;padding:18px 20px;margin-bottom:14px;min-width:0;max-width:100%}
        .diag ul{margin:6px 0 10px;padding-left:20px}
        .diag li{margin:4px 0}
        .note{font-size:13px;color:var(--muted);margin:6px 0 0}
        .empty{color:var(--muted);font-style:italic;margin:4px 0}
        .tbl-wrap{overflow-x:auto;max-width:100%}
        table{width:100%;border-collapse:collapse;font-size:13.5px}
        th,td{padding:8px 10px;border-bottom:1px solid var(--line);text-align:left;white-space:nowrap}
        th{background:#f1f6f4;font-weight:650;color:var(--deep)}
        td.num{text-align:right;font-family:Consolas,monospace}
        td.hot{color:var(--danger);font-weight:700}
        .pill{display:inline-block;padding:2px 8px;border-radius:999px;font-size:12px;font-weight:600}
        .pill.ok{background:#e3f5ee;color:#005a4b}
        .pill.warn{background:#fdf0e4;color:#8a3c16}
        .pill.danger{background:#fde8e8;color:#a01c14}
        .pill.muted{background:#edf1f0;color:#4a5f64}
        .chart-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:14px}
        .chart-box.wide{grid-column:1 / -1}
        svg.chart{width:100%;height:auto;display:block}
        .grid{stroke:#e4ece8;stroke-width:1}
        .axis{fill:#5a7076;font:11px Consolas,monospace}
        .ref-ok{stroke:#0f8b6d;stroke-dasharray:4 4;stroke-width:1.2}
        .ref-warn{stroke:#c66a22;stroke-dasharray:4 4;stroke-width:1.2}
        .ref-danger{stroke:#b42318;stroke-dasharray:3 3;stroke-width:1.2}
        .line-primary{stroke:#006456;stroke-width:2.2}
        .line-warn{stroke:#c66a22;stroke-width:1.8}
        .line-muted{stroke:#708990;stroke-width:1.6}
        .pt-primary{fill:#006456;stroke:#fff;stroke-width:1.4;cursor:pointer}
        .pt-warn{fill:#c66a22;stroke:#fff;stroke-width:1.2;cursor:pointer}
        .pt-danger{fill:#b42318;cursor:pointer}
        .pt-trunc{fill:#fff;stroke:#b42318;stroke-width:2;stroke-dasharray:2 1;cursor:pointer}
        .bar-chunk{fill:#cfe6df;stroke:#8ebdb0;stroke-width:1;cursor:pointer}
        .spike-lbl{fill:#b42318;font:700 10.5px Consolas,monospace}
        .legend{display:flex;flex-wrap:wrap;gap:14px;font-size:12px;color:var(--muted);margin-top:8px}
        .sw{display:inline-block;width:11px;height:11px;border-radius:3px;vertical-align:-2px;margin-right:5px}
        .sw.primary{background:#006456}.sw.warn{background:#c66a22}.sw.muted{background:#708990}.sw.danger{background:#b42318}
        .sw.bar{background:#cfe6df;border:1px solid #8ebdb0}.sw.trunc{background:#fff;border:2px dashed #b42318}
        .filters{display:flex;gap:8px;margin-bottom:10px;flex-wrap:wrap}
        .fbtn{border:1px solid var(--line);background:#f6f9f8;color:var(--ink);padding:5px 12px;border-radius:7px;cursor:pointer;font-size:13px}
        .fbtn.active{background:var(--deep);color:#fff;border-color:var(--deep)}
        .kv-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(260px,100%),1fr));gap:12px}
        .kv{min-width:0}
        .kv .k{font-size:12px;color:var(--muted);font-weight:600}
        .kv .v{font:13.5px/1.5 Consolas,'Microsoft YaHei UI',monospace;color:var(--deep)}
        footer{border-top:1px solid var(--line);padding:16px 0 36px;color:var(--muted);font-size:13px}
        .svg-tip{position:fixed;pointer-events:none;background:#132c31;color:#fff;padding:6px 10px;border-radius:6px;font:12px/1.4 Consolas,monospace;box-shadow:0 4px 12px rgba(0,0,0,.22);z-index:99}
        @media(max-width:760px){.chart-grid{grid-template-columns:1fr}}
        @media print{.nav,.filters{display:none}header{background:#fff;color:var(--ink);border-bottom:2px solid var(--deep)}.meta,.sub,.badge{color:var(--ink);border-color:var(--line)}}
        """;

    private static final String JS = """
        (function(){
          var btns=document.querySelectorAll('.fbtn');
          var rows=document.querySelectorAll('#rounds-table tbody tr');
          btns.forEach(function(btn){
            btn.addEventListener('click',function(){
              btns.forEach(function(b){b.classList.remove('active');});
              btn.classList.add('active');
              var mode=btn.getAttribute('data-filter');
              rows.forEach(function(tr){
                var ok=mode==='all'||(mode==='complete'&&tr.getAttribute('data-complete')==='true')||(mode==='flagged'&&tr.getAttribute('data-flagged')==='true');
                tr.style.display=ok?'':'none';
              });
            });
          });
          var tip=document.getElementById('svg-tip');
          document.querySelectorAll('[data-tip]').forEach(function(el){
            el.addEventListener('mouseenter',function(e){
              tip.textContent=el.getAttribute('data-tip');
              tip.hidden=false;
              tip.style.left=(e.clientX+12)+'px';
              tip.style.top=(e.clientY+12)+'px';
            });
            el.addEventListener('mousemove',function(e){
              tip.style.left=(e.clientX+12)+'px';
              tip.style.top=(e.clientY+12)+'px';
            });
            el.addEventListener('mouseleave',function(){tip.hidden=true;});
          });
        })();
        """;
}
