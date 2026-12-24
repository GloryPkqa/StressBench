package com.pkqa.stressbench;

import carpet.patches.EntityPlayerMPFake;
import carpet.patches.FakeClientConnection;
import com.mojang.authlib.GameProfile;
import com.sun.management.OperatingSystemMXBean;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

public class StressBenchController {
    public static final String BOT_PREFIX = "sb_bot_";

    private static final TicketType<Integer> PLACEMENT_TICKET =
        TicketType.create("stressbench_placement", Integer::compareTo);
    private static final int TICKET_RADIUS = 2;

    public enum State {
        IDLE("待命"),
        PREPARING("准备假人"),
        WARMUP("预热稳定"),
        HOLD("正式采样"),
        WAITING_CONFIRM("暂停等待确认");

        public final String label;
        State(String label) { this.label = label; }
    }

    private static class PendingExploreStart {
        final boolean isCustomLadder;
        final int startBots;
        final int stepBots;
        final int maxBots;
        final int holdSec;
        final int warmupSec;
        final String dirtyReason;
        final long expiresWallMs;

        PendingExploreStart(boolean isCustomLadder, int startBots, int stepBots, int maxBots,
                            int holdSec, int warmupSec, String dirtyReason, long expiresWallMs) {
            this.isCustomLadder = isCustomLadder;
            this.startBots = startBots;
            this.stepBots = stepBots;
            this.maxBots = maxBots;
            this.holdSec = holdSec;
            this.warmupSec = warmupSec;
            this.dirtyReason = dirtyReason;
            this.expiresWallMs = expiresWallMs;
        }
    }

    private static final String DIRTY_MARKER_FILE = "stressbench_world_dirty.txt";
    private static final long EXPLORE_CONFIRM_TIMEOUT_MS = 60_000L;

    private State state = State.IDLE;
    private Scenario mode = Scenario.EXPLORE;
    private StressBenchConfig config = new StressBenchConfig();
    private boolean configLoaded = false;
    private boolean isCustomLadder = false;
    private boolean sessionWorldTouched = false;
    private PendingExploreStart pendingExploreStart = null;
    private String currentRunMapStatus = "空白新图";

    // Run configuration
    private int cfgStartBots = 10;
    private int cfgStepBots = 10;
    private int cfgMaxBots = 120;
    private int cfgHoldSec = 45;
    private int cfgWarmupSec = 15;

    private int currentTierIndex = 0;
    private int currentTargetBots = 0;
    private long phaseStartMs = 0L;
    private int consecutiveOverloadTiers = 0;
    private final List<TierMetrics> completedTiers = new ArrayList<>();
    private final Map<String, GroundBot> trackedBots = new LinkedHashMap<>();

    // Per-tick live tracking (always active for /stresstest status)
    private long tickStartNano = 0L;
    private final double[] recentTickMs = new double[100];
    private final long[] recentTickWallMs = new long[100];
    private int recentTickIdx = 0;
    private int recentTickCount = 0;

    // Current HOLD tier accumulators
    private final LoadGuard guard = new LoadGuard();
    private PlacementQueue placement;
    private long preparationStart, longestStep;
    private final List<PlacementQueue.Stats> preparations = new ArrayList<>();
    private final TickWindow window = new TickWindow();
    private int sampleRound, minimumBots, externalPeak, realPeak;
    private AlertMonitor alerts;
    private AlertMonitor.Counts warmupAlerts;
    private long lastSampleWallMs = 0L;
    private long lastActionBarWallMs = 0L;
    private long tierStartGcCount = 0L;
    private long tierStartGcTimeMs = 0L;
    private int tierStartChunks = -1;

    private int sampleCount = 0;
    private long sumChunksTotal = 0;
    private long sumChunksOverworld = 0;
    private long sumChunksOther = 0;
    private long sumEntities = 0;
    private long sumMonsters = 0;
    private long sumMobs = 0;
    private long sumItems = 0;
    private long sumHeapUsedMB = 0;
    private long peakHeapUsedMB = 0;
    private double sumProcCpu = 0;
    private double peakProcCpu = 0;
    private double sumSysCpu = 0;
    private double peakSysCpu = 0;

    private final MemoryMXBean memoryBean = ManagementFactory.getMemoryMXBean();
    private final OperatingSystemMXBean osBean =
        (ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean bean) ? bean : null;

    // Async background CPU sampler (avoids blocking MC main thread on Windows PDH calls)
    private volatile double cachedProcCpuPct = 0.0;
    private volatile double cachedSysCpuPct = 0.0;
    private volatile boolean cpuSamplerRunning = false;
    private Thread cpuSamplerThread = null;

    private synchronized void ensureCpuSamplerStarted() {
        if (cpuSamplerRunning || osBean == null) return;
        cpuSamplerRunning = true;
        cpuSamplerThread = new Thread(() -> {
            while (cpuSamplerRunning) {
                try {
                    double pc = osBean.getProcessCpuLoad();
                    double sc = osBean.getCpuLoad();
                    if (pc >= 0.0) cachedProcCpuPct = pc * 100.0;
                    if (sc >= 0.0) cachedSysCpuPct = sc * 100.0;
                    Thread.sleep(1000L);
                } catch (InterruptedException e) {
                    break;
                } catch (Throwable ignored) {
                    try { Thread.sleep(2000L); } catch (InterruptedException e2) { break; }
                }
            }
        }, "stressbench-cpu-sampler");
        cpuSamplerThread.setDaemon(true);
        cpuSamplerThread.start();
    }

    private synchronized void stopCpuSampler() {
        cpuSamplerRunning = false;
        if (cpuSamplerThread != null) {
            cpuSamplerThread.interrupt();
            cpuSamplerThread = null;
        }
    }

    public Scenario getMode() { return mode; }
    public String getStateLabel() { return state.label; }

    public StressBenchConfig getConfig(MinecraftServer server) {
        if (!configLoaded) {
            reloadConfig(server);
        }
        return config;
    }

    public StressBenchConfig reloadConfig(MinecraftServer server) {
        return reloadConfig(server, true);
    }

    public StressBenchConfig reloadConfig(MinecraftServer server, boolean applyDefaultMode) {
        ensureCpuSamplerStarted();
        Path cfgPath = StressBenchConfig.resolveConfigPath(server);
        this.config = StressBenchConfig.loadOrCreate(cfgPath);
        this.configLoaded = true;
        if (applyDefaultMode && state == State.IDLE) {
            this.mode = Scenario.parse(this.config.defaultMode);
        }
        StressBenchMod.LOGGER.info(String.format(Locale.ROOT,
            "[StressBench] 已加载配置 config/stressbench.toml: 默认阶梯 %d → %d (步进 %d, 采样 %ds, 预热 %ds, 默认模式 %s, 当前模式 %s) | 默认连续%d档过载自动停并出表 | 自定义过载暂停确认=%s (超时%ds)",
            config.defaultStartBots, config.defaultMaxBots, config.defaultStepBots,
            config.defaultHoldSeconds, config.defaultWarmupSeconds, config.defaultMode, this.mode.key,
            config.defaultAutoStopConsecutiveOverloads, config.customPauseOnOverload, config.customConfirmTimeoutSeconds));
        return this.config;
    }

    public int reloadConfigCommand(CommandSourceStack source) {
        if (state != State.IDLE || pendingExploreStart != null) {
            source.sendFailure(Component.literal("§c请先结束压测或取消待确认的启动，再重载配置。"));
            return 0;
        }
        StressBenchConfig cfg = reloadConfig(source.getServer());
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
            "§a[StressBench] 已重载 config/stressbench.toml §7| 默认阶梯: §e%d → %d (步进 %d, 采样 %ds, 预热 %ds, 模式 %s)",
            cfg.defaultStartBots, cfg.defaultMaxBots, cfg.defaultStepBots,
            cfg.defaultHoldSeconds, cfg.defaultWarmupSeconds, cfg.defaultMode)), false);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
            "§7评级阈值: 最佳 P95≤%.1fms & TPS≥%.1f | 可用 均值≤%.1fms & TPS≥%.1f | 自定义过载暂停确认: %s (超时 %ds)",
            cfg.optimalMaxMsptP95, cfg.optimalMinTps, cfg.acceptableMaxMsptAvg, cfg.acceptableMinTps,
            cfg.customPauseOnOverload ? "开启" : "关闭", cfg.customConfirmTimeoutSeconds)), false);
        return 1;
    }

    public int setMode(CommandSourceStack source, String modeName) {
        if (state != State.IDLE) {
            source.sendFailure(Component.literal("§c请先结束压测再切换模式。"));
            return 0;
        }
        try {
            this.mode = Scenario.parse(modeName);
            this.pendingExploreStart = null;
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal("§c未知模式，请选 explore、idle、cluster 或 mixed。"));
            return 0;
        }
        broadcastAll(source.getServer(), "§b[StressBench] §f已切换压测模式为: §e" + this.mode.displayName());
        return 1;
    }

    public int startDefaultTest(CommandSourceStack source) {
        if (state != State.IDLE) {
            source.sendFailure(Component.literal("§c压测正在进行中（状态: " + state.label + "，当前档位 " + currentTargetBots + " 人），请先执行 /stresstest stop"));
            return 0;
        }
        StressBenchConfig cfg = reloadConfig(source.getServer());
        this.mode = Scenario.parse(cfg.defaultMode);
        return tryLaunchTest(source.getServer(), false,
            cfg.defaultStartBots, cfg.defaultStepBots, cfg.defaultMaxBots,
            cfg.defaultHoldSeconds, cfg.defaultWarmupSeconds, false, null);
    }

    public int startCustomTest(CommandSourceStack source, int startBots, int stepBots, int maxBots, int holdSec, int warmupSec) {
        if (state != State.IDLE) {
            source.sendFailure(Component.literal("§c压测正在进行中（状态: " + state.label + "，当前档位 " + currentTargetBots + " 人），请先执行 /stresstest stop"));
            return 0;
        }
        // Keep the manually selected scenario when reloading custom ladder settings.
        reloadConfig(source.getServer(), false);
        return tryLaunchTest(source.getServer(), true, startBots, stepBots, maxBots, holdSec, warmupSec, false, null);
    }

    private int tryLaunchTest(MinecraftServer server, boolean customLadder,
                              int startBots, int stepBots, int maxBots, int holdSec, int warmupSec,
                              boolean dirtyConfirmed, String confirmedDirtyReason) {
        if (maxBots < startBots) {
            maxBots = startBots;
        }

        if (mode.explores) {
            if (!dirtyConfirmed) {
                String dirtyReason = detectDirtyWorldForExplore(server, startBots, maxBots);
                if (dirtyReason != null) {
                    this.pendingExploreStart = new PendingExploreStart(
                        customLadder, startBots, stepBots, maxBots, holdSec, warmupSec,
                        dirtyReason, System.currentTimeMillis() + EXPLORE_CONFIRM_TIMEOUT_MS
                    );
                    sendDirtyWorldExploreWarning(server, this.pendingExploreStart);
                    return 1;
                }
                this.currentRunMapStatus = "空白新图（未检测到旧压测标记或假人路径旧区块）";
            } else {
                this.currentRunMapStatus = "⚠ 旧图强制跑图（" + mode.key + " 成绩可能偏乐观，" + confirmedDirtyReason + "）";
            }
        } else {
            this.currentRunMapStatus = mode == Scenario.IDLE ? "稳态定居测试（分散驻留）" : "聚集驻留测试（出生点附近）";
        }

        this.pendingExploreStart = null;
        this.isCustomLadder = customLadder;
        return launchTest(server, startBots, stepBots, maxBots, holdSec, warmupSec);
    }

    private String detectDirtyWorldForExplore(MinecraftServer server, int startBots, int maxBots) {
        Path worldRoot = server.getWorldPath(LevelResource.ROOT);
        Path marker = worldRoot.resolve(DIRTY_MARKER_FILE);
        boolean markerExists = Files.exists(marker);
        String markerSummary = null;
        if (markerExists) {
            try {
                List<String> lines = Files.readAllLines(marker, StandardCharsets.UTF_8);
                if (!lines.isEmpty()) {
                    markerSummary = lines.get(0).trim();
                }
            } catch (IOException ignored) {
            }
        }

        Path regionDir = worldRoot.resolve("region");
        int existingBotRegions = 0;
        int checkedBotRegions = 0;
        int totalMcaFiles = 0;

        if (Files.isDirectory(regionDir)) {
            try (Stream<Path> s = Files.list(regionDir)) {
                totalMcaFiles = (int) s.filter(p -> {
                    String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!name.endsWith(".mca")) return false;
                    try { return Files.size(p) > 0L; } catch (IOException e) { return false; }
                }).count();
            } catch (IOException ignored) {
            }

            BlockPos spawnPos = server.overworld().getSharedSpawnPos();
            int spawnRx = spawnPos.getX() >> 9;
            int spawnRz = spawnPos.getZ() >> 9;

            int checkBots = Math.max(startBots, Math.min(maxBots, 40));
            Set<String> checkedKeys = new HashSet<>();
            for (int i = 1; i <= checkBots; i++) {
                var route = mode.route(i, spawnPos.getX(), spawnPos.getZ());
                if (!route.walking()) continue;
                for (double extra : new double[] { 0.0, 160.0 }) {
                    int bx = (int) Math.floor(route.x() + Math.cos(route.angle()) * extra);
                    int bz = (int) Math.floor(route.z() + Math.sin(route.angle()) * extra);
                    int rx = bx >> 9;
                    int rz = bz >> 9;
                    // Ignore regions immediately around world spawn to avoid false positives on fresh worlds
                    if (Math.abs(rx - spawnRx) <= 1 && Math.abs(rz - spawnRz) <= 1) {
                        continue;
                    }
                    String key = rx + "," + rz;
                    if (!checkedKeys.add(key)) continue;
                    checkedBotRegions++;
                    Path mca = regionDir.resolve("r." + rx + "." + rz + ".mca");
                    try {
                        if (Files.exists(mca) && Files.size(mca) > 0L) {
                            existingBotRegions++;
                        }
                    } catch (IOException ignored) {
                    }
                }
            }
        }

        List<String> reasons = new ArrayList<>();
        if (sessionWorldTouched) {
            reasons.add("本次开服周期内已执行过压测");
        }
        if (markerExists) {
            reasons.add(markerSummary != null && !markerSummary.isEmpty()
                ? ("存在旧压测标记 (" + markerSummary + ")")
                : "存在历史压测标记文件");
        }
        if (existingBotRegions >= 2) {
            reasons.add("假人固定跑图路径上已有 " + existingBotRegions + "/" + checkedBotRegions + " 个区域文件(.mca)预先生成");
        } else if (totalMcaFiles >= 16) {
            reasons.add("主世界 region 目录已有 " + totalMcaFiles + " 个已生成区域文件(.mca)");
        }

        if (reasons.isEmpty()) {
            return null;
        }
        return String.join("；", reasons);
    }

    private void markWorldDirty(MinecraftServer server, int maxBots) {
        this.sessionWorldTouched = true;
        try {
            Path marker = server.getWorldPath(LevelResource.ROOT).resolve(DIRTY_MARKER_FILE);
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            String content = String.format(Locale.ROOT,
                "lastRun=%s mode=%s maxBots=%d%n# Written by StressBench to warn before running explore on a non-fresh map.%n",
                stamp, this.mode.key, maxBots);
            Files.writeString(marker, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            StressBenchMod.LOGGER.warn("[StressBench] 写入世界脏标记失败: {}", e.getMessage());
        }
    }

    private void sendDirtyWorldExploreWarning(MinecraftServer server, PendingExploreStart pending) {
        broadcastAll(server, "§c§l================ [强烈警告：未清空地图！] ================");
        broadcastAll(server, "§c检测到当前世界不是空白新图：§e" + pending.dirtyReason);
        broadcastAll(server, "§f在已有区块上跑 §b" + mode.key + "§f，地形生成负担可能减轻，成绩偏乐观。");
        broadcastAll(server, "§a建议用独立的新世界测试，保留原有存档。");
        broadcastAll(server, "§e若仍要在旧图上跑 " + mode.key + "（" + pending.startBots + " → " + pending.maxBots + " 人），请在 60 秒内二次确认：");
        broadcastAll(server, "§7  后台/聊天输入: §c/stresstest confirm §7（或 continue / yes）强行开始  |  §a/stresstest cancel §7（或 no）取消");

        MutableComponent confirmBtn = Component.literal(" [⚠ 仍要在旧图强行跑 " + mode.key + "] ")
            .withStyle(style -> style
                .withColor(ChatFormatting.RED)
                .withBold(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/stresstest confirm"))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    Component.literal("二次确认，已知旧图跑图结果可能偏乐观"))));

        MutableComponent cancelBtn = Component.literal(" [✓ 取消，换新图] ")
            .withStyle(style -> style
                .withColor(ChatFormatting.GREEN)
                .withBold(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/stresstest cancel"))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    Component.literal("取消本次启动"))));

        MutableComponent btnRow = Component.literal("§6[快捷确认] ").append(confirmBtn).append(Component.literal("  ")).append(cancelBtn);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof EntityPlayerMPFake)) {
                p.sendSystemMessage(btnRow);
            }
        }
        broadcastAll(server, "§c§l=========================================================");
    }

    private int launchTest(MinecraftServer server, int startBots, int stepBots, int maxBots, int holdSec, int warmupSec) {
        if (maxBots < startBots) {
            maxBots = startBots;
        }
        killAllBots(server);
        if (!trackedBots.isEmpty()) {
            broadcastAll(server, "§c[StressBench] 上次假人清理未完成，停止启动。");
            return 0;
        }
        markWorldDirty(server, maxBots);
        var mods = net.neoforged.fml.ModList.get();
        alerts = new AlertMonitor(mods.isLoaded("betterguard"), mods.isLoaded("neoessentials"));
        alerts.attach();

        this.cfgStartBots = startBots;
        this.cfgStepBots = stepBots;
        this.cfgMaxBots = maxBots;
        this.cfgHoldSec = holdSec;
        this.cfgWarmupSec = warmupSec;
        this.completedTiers.clear();
        preparations.clear();
        this.consecutiveOverloadTiers = 0;
        this.currentTierIndex = 1;
        this.sampleRound = 1;
        this.currentTargetBots = startBots;

        String ladderLabel = isCustomLadder ? "自定义阶梯" : "默认阶梯(config/stressbench.toml)";
        broadcastAll(server, String.format(Locale.ROOT,
            "§6[StressBench] §a压测开始！§7[%s] §f模式: §b%s §f| 阶梯: §e%d → %d (步进 %d) §f| 每档 %d 轮，每轮预热 %ds + 采样 %ds",
            ladderLabel, mode.displayName(), startBots, maxBots, stepBots, config.samplesPerTier, warmupSec, holdSec));
        if (isCustomLadder && config.customPauseOnOverload) {
            broadcastAll(server, "§7过载策略：自定义阶梯达到过载时会§e暂停并警告§7，等待输入 §a/stresstest continue §7继续或 §c/stresstest stop §7出表。");
        } else {
            broadcastAll(server, "§7过载策略：连续 " + config.defaultAutoStopConsecutiveOverloads + " 档过载或触发紧急熔断时，将自动停止、清理假人并§a直接出表§7。");
        }

        beginRound(server);
        return 1;
    }

    public int confirmContinue(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        if (state == State.IDLE && pendingExploreStart != null) {
            if (System.currentTimeMillis() >= pendingExploreStart.expiresWallMs) {
                pendingExploreStart = null;
                source.sendFailure(Component.literal("§e旧图二次确认已超时，请重新执行 /stresstest start。"));
                return 0;
            }
            PendingExploreStart p = pendingExploreStart;
            pendingExploreStart = null;
            broadcastAll(server, "§e[StressBench] 已确认在旧图上开始 " + mode.key + " 压测，报告将标注旧图提醒。");
            return tryLaunchTest(server, p.isCustomLadder, p.startBots, p.stepBots, p.maxBots, p.holdSec, p.warmupSec, true, p.dirtyReason);
        }
        if (state != State.WAITING_CONFIRM) {
            source.sendFailure(Component.literal("§e当前没有待确认的过载暂停或旧图启动状态。"));
            return 0;
        }
        currentTierIndex++;
        sampleRound = 1;
        currentTargetBots = Math.min(cfgMaxBots, currentTargetBots + cfgStepBots);
        broadcastAll(server, String.format(Locale.ROOT,
            "§a[StressBench] 已确认继续压测！§f即将进入第 §b%d §f档：§e%d 假人§f（请注意观察服务器负载）...",
            currentTierIndex, currentTargetBots));
        beginRound(server);
        return 1;
    }

    public int cancelPendingExplore(CommandSourceStack source) {
        if (pendingExploreStart != null) {
            pendingExploreStart = null;
            broadcastAll(source.getServer(), "§a[StressBench] 已取消在旧图上启动 " + mode.key + "。建议换新图再测。");
            return 1;
        }
        if (state == State.WAITING_CONFIRM) {
            return stopTest(source, "过载警告后管理员选择取消/停止并出表");
        }
        source.sendFailure(Component.literal("§e当前没有待确认的启动或暂停状态。"));
        return 0;
    }

    public int stopTest(CommandSourceStack source, String reason) {
        if (state == State.IDLE) {
            if (pendingExploreStart != null) {
                return cancelPendingExplore(source);
            }
            int removed = killAllBots(source.getServer());
            source.sendSuccess(() -> Component.literal("§e[StressBench] 当前没有运行中的压测。已清理残留假人: " + removed), false);
            return 1;
        }
        MinecraftServer server = source.getServer();
        // Keep interrupted observations for diagnosis, but exclude them from passing tiers.
        if (state == State.HOLD && window.count() > 0) {
            TierMetrics partial = buildCurrentTierMetrics(server, false);
            completedTiers.add(partial);
            broadcastTierSummary(server, partial, true);
        }
        finishAndReport(server, reason);
        return 1;
    }

    public int cleanupCommand(CommandSourceStack source) {
        if (state != State.IDLE) {
            source.sendFailure(Component.literal("§c压测正在进行中，请使用 /stresstest stop 结束并清理。"));
            return 0;
        }
        int removed = killAllBots(source.getServer());
        source.sendSuccess(() -> Component.literal("§a[StressBench] 已清理压测假人数量: " + removed), false);
        return 1;
    }

    public int printStatus(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        LiveSnapshot snap = captureLiveSnapshot(server);
        double liveMspt = computeRecentAvgMspt();
        double liveTps = computeRecentTps();

        String header;
        if (state == State.IDLE) {
            header = "§6[StressBench 实时状态] §7待命 (未在压测) | 模式: " + mode.displayName();
        } else if (state == State.PREPARING) {
            header = String.format(Locale.ROOT,
                "§6[StressBench 实时状态] §e准备假人 %d/%d，等待区块 %d，已用 %.1f 秒，可用 /stresstest stop 取消",
                snap.activeBots, currentTargetBots, placement.pending(), (System.nanoTime() - preparationStart) / 1e9);
        } else if (state == State.WAITING_CONFIRM) {
            long elapsedSec = (System.currentTimeMillis() - phaseStartMs) / 1000L;
            String timeoutInfo = config.customConfirmTimeoutSeconds > 0
                ? (elapsedSec + "/" + config.customConfirmTimeoutSeconds + "s 后自动停并出表")
                : (elapsedSec + "s, 不超时");
            header = String.format(Locale.ROOT,
                "§c[StressBench 实时状态] §e档位 #%d (%d假人) §7| 阶段: §c暂停等待确认 (%s)",
                currentTierIndex, currentTargetBots, timeoutInfo);
        } else {
            long elapsedSec = (System.currentTimeMillis() - phaseStartMs) / 1000L;
            int totalPhaseSec = (state == State.WARMUP) ? cfgWarmupSec : cfgHoldSec;
            header = String.format(Locale.ROOT,
                "§6[StressBench 实时状态] §e档位 #%d (%d假人) §7| 阶段: §b%s (%d/%ds) §7| 模式: %s",
                currentTierIndex, currentTargetBots, state.label, elapsedSec, totalPhaseSec, mode.key);
        }
        source.sendSuccess(() -> Component.literal(header), false);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
            "§fTPS: §a%.2f §7| §fMSPT(近5s均): §e%.2fms §7| §f在线: §b%d假人 + %d真人",
            liveTps, liveMspt, snap.activeBots, snap.realPlayers)), false);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
            "§f加载区块: §b%d §7(主世界 %d / 其他 %d) | §f实体: §b%d §7(怪物 %d / 生物 %d / 掉落物 %d)",
            snap.chunksTotal, snap.chunksOverworld, snap.chunksOther,
            snap.entitiesTotal, snap.monsters, snap.mobs, snap.items)), false);
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
            "§f堆内存: §b%d / %d MB (%.1f%%) §7| §fCPU: 进程 §e%.1f%% §7/ 整机 §e%.1f%%",
            snap.heapUsedMB, snap.heapMaxMB, (snap.heapUsedMB * 100.0 / Math.max(1L, snap.heapMaxMB)),
            snap.procCpuPct, snap.sysCpuPct)), false);
        return 1;
    }

    public void onServerStopping(MinecraftServer server) {
        if (state != State.IDLE) {
            StressBenchMod.LOGGER.info("[StressBench] 服务器正在关闭，自动结束压测并保存已有数据...");
            if (state == State.HOLD && window.count() > 0) {
                completedTiers.add(buildCurrentTierMetrics(server, false));
            }
            finishAndReport(server, "服务器关闭中断");
        } else {
            killAllBots(server);
        }
        stopCpuSampler();
    }

    public void onTickPre(MinecraftServer server) {
        tickStartNano = System.nanoTime();
    }

    public void onTickPost(MinecraftServer server) {
        long nowNano = System.nanoTime();
        long nowWallMs = System.currentTimeMillis();
        double tickMs = (tickStartNano > 0L) ? ((nowNano - tickStartNano) / 1_000_000.0) : 0.0;

        recentTickMs[recentTickIdx] = tickMs;
        recentTickWallMs[recentTickIdx] = nowWallMs;
        recentTickIdx = (recentTickIdx + 1) % recentTickMs.length;
        if (recentTickCount < recentTickMs.length) recentTickCount++;

        if (state == State.IDLE) {
            if (pendingExploreStart != null && nowWallMs >= pendingExploreStart.expiresWallMs) {
                pendingExploreStart = null;
                broadcastAll(server, "§e[StressBench] 旧图二次确认已超时（60s），已自动取消本次启动。");
            }
            return;
        }

        for (GroundBot bot : trackedBots.values()) {
            if (!bot.player.isRemoved()) bot.tick(server.getTickCount(), state == State.WAITING_CONFIRM || state == State.PREPARING);
        }

        // ActionBar progress update every 2 seconds for real players
        if (nowWallMs - lastActionBarWallMs >= 2000L) {
            lastActionBarWallMs = nowWallMs;
            sendActionBarProgress(server, nowWallMs);
        }

        long phaseElapsedMs = nowWallMs - phaseStartMs;

        if (state == State.WAITING_CONFIRM) {
            if (config.customConfirmTimeoutSeconds > 0 && phaseElapsedMs >= config.customConfirmTimeoutSeconds * 1000L) {
                broadcastAll(server, "§e[StressBench] 等待确认超时 (" + config.customConfirmTimeoutSeconds + "s)，自动停止压测、清理假人并生成报告。");
                finishAndReport(server, "自定义阶梯过载等待确认超时 (" + config.customConfirmTimeoutSeconds + "s)，自动停止并出表");
            }
            return;
        }

        boolean emergency = guard.record(nowNano, tickMs);
        if (state != State.HOLD && emergency) {
            finishAndReport(server, state.label + "阶段触发紧急熔断，5 秒窗口内 TPS 低于 10 或平均 MSPT 超过 85 ms");
            return;
        }
        if (state == State.PREPARING) {
            advancePlacement(server);
            return;
        }
        if (state == State.WARMUP) {
            if (phaseElapsedMs >= cfgWarmupSec * 1000L) {
                beginTierHold(server);
            }
            return;
        }

        if (state == State.HOLD) {
            window.record(tickStartNano, nowNano);

            if (nowWallMs - lastSampleWallMs >= 1000L) {
                lastSampleWallMs = nowWallMs;
                recordSecondSample(server);
            }

            boolean complete = window.seconds() >= cfgHoldSec;
            if (complete || emergency) {
                TierMetrics metrics = buildCurrentTierMetrics(server, complete);
                completedTiers.add(metrics);
                broadcastTierSummary(server, metrics, !complete);
                if (emergency || metrics.emergencyOverload) {
                    finishAndReport(server, "采样阶段触发紧急熔断，停止加压并清理假人");
                    return;
                }
                if (metrics.trial.minimumBots() != currentTargetBots) {
                    finishAndReport(server, "采样人数不足，停止加压");
                    return;
                }

                boolean isOverloaded = metrics.grade == TierMetrics.Grade.OVERLOADED || metrics.severeOverload;
                if (!isOverloaded && sampleRound < config.samplesPerTier) {
                    sampleRound++;
                    beginRound(server);
                    return;
                }
                if (currentTargetBots >= cfgMaxBots) {
                    finishAndReport(server, sampleRound < config.samplesPerTier
                        ? "末档过载，跳过剩余轮次" : "已完成全部设定档位 (" + cfgStartBots + " → " + cfgMaxBots + " 人)");
                    return;
                }

                if (isCustomLadder && config.customPauseOnOverload) {
                    if (isOverloaded) {
                        enterWaitingConfirm(server, metrics);
                        return;
                    }
                    consecutiveOverloadTiers = 0;
                    currentTierIndex++;
                    sampleRound = 1;
                    currentTargetBots = Math.min(cfgMaxBots, currentTargetBots + cfgStepBots);
                    beginRound(server);
                    return;
                }

                // Default ladder (or custom with custom_pause_on_overload=false): auto-stop & report
                if (isOverloaded) {
                    consecutiveOverloadTiers++;
                } else {
                    consecutiveOverloadTiers = 0;
                }
                if (consecutiveOverloadTiers >= config.defaultAutoStopConsecutiveOverloads) {
                    broadcastAll(server, String.format(Locale.ROOT,
                        "§c[StressBench] 连续 %d 档过载，自动停止加压、清理假人并直接输出报告！",
                        consecutiveOverloadTiers));
                    finishAndReport(server, String.format(Locale.ROOT,
                        "默认阶梯连续 %d 档过载，自动停止并出表 (最后档位 %d 人)",
                        consecutiveOverloadTiers, metrics.activeBots));
                    return;
                }

                currentTierIndex++;
                sampleRound = 1;
                currentTargetBots = Math.min(cfgMaxBots, currentTargetBots + cfgStepBots);
                beginRound(server);
            }
        }
    }

    private void enterWaitingConfirm(MinecraftServer server, TierMetrics metrics) {
        state = State.WAITING_CONFIRM;
        trackedBots.values().forEach(GroundBot::pause);
        phaseStartMs = System.currentTimeMillis();
        int nextBots = Math.min(cfgMaxBots, currentTargetBots + cfgStepBots);

        broadcastAll(server, "§c================ [过载警告 — 压测已暂停] ================");
        broadcastAll(server, String.format(Locale.ROOT,
            "§e当前第 %d 档 (%d 假人) 已过载！§fTPS: §c%.2f §f| MSPT均/P95: §c%.1f/%.1fms §f| Tick间隔(含等待): §c%s ms §f| 堆峰值: §c%.1f%%",
            metrics.tierIndex, metrics.activeBots, metrics.tpsAvg, metrics.msptAvg, metrics.msptP95,
            TierMetrics.number(metrics.gapMeanMs), metrics.heapPeakPct));
        broadcastAll(server, String.format(Locale.ROOT,
            "§f已停止步行输入。若推进到下一档 (§e%d 假人§f)，可能导致严重卡顿或崩服。",
            nextBots));
        if (config.customConfirmTimeoutSeconds > 0) {
            broadcastAll(server, "§7请在 §e" + config.customConfirmTimeoutSeconds + " 秒§7内决定（超时将自动停止、清理假人并出表）：");
        } else {
            broadcastAll(server, "§7请选择是否继续压测（当前设为不超时）：");
        }

        // Plain text hint for server console
        StressBenchMod.LOGGER.info("后台可直接输入: stresstest continue (继续下一档) 或 stresstest stop (停止并出表)");

        // Clickable chat buttons for in-game real players
        MutableComponent btnContinue = Component.literal("[▶ 继续下一档 (" + nextBots + "人)]")
            .withStyle(style -> style
                .withColor(ChatFormatting.GREEN)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/stresstest continue"))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("点击执行 /stresstest continue"))));
        MutableComponent btnStop = Component.literal("[■ 停止并出表]")
            .withStyle(style -> style
                .withColor(ChatFormatting.RED)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/stresstest stop"))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("点击执行 /stresstest stop"))));
        MutableComponent row = Component.literal("§f是否继续压测？ ")
            .append(btnContinue)
            .append(Component.literal("   "))
            .append(btnStop)
            .append(Component.literal(" §7(或手动输入 /stresstest continue / stop)"));
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof EntityPlayerMPFake)) {
                p.sendSystemMessage(row);
            }
        }
        broadcastAll(server, "§c=========================================================");
    }

    private void beginRound(MinecraftServer server) {
        lastActionBarWallMs = 0L;
        alerts.begin(trackedBots.keySet());
        if (sampleRound > 1) {
            beginWarmup(server, 0);
            return;
        }
        state = State.PREPARING;
        trackedBots.values().forEach(GroundBot::pause);
        phaseStartMs = System.currentTimeMillis();
        preparationStart = System.nanoTime();
        longestStep = 0;
        guard.reset(preparationStart);
        placement = new PlacementQueue(trackedBots.size(), currentTargetBots, config.preloadConcurrency,
            config.preloadTimeoutSeconds * 1_000_000_000L, id -> requestSlot(server, id));
        broadcastAll(server, "§e[StressBench] 正在准备假人，目标 " + currentTargetBots
            + "，区块并发上限 " + config.preloadConcurrency + "，可用 /stresstest stop 取消。");
    }

    private void advancePlacement(MinecraftServer server) {
        long started = System.nanoTime();
        boolean done;
        try {
            done = placement.tick(started);
        } catch (Exception | LinkageError e) {
            longestStep = Math.max(longestStep, System.nanoTime() - started);
            StressBenchMod.LOGGER.warn("[StressBench] 准备假人失败", e);
            finishAndReport(server, "准备假人失败，" + (e instanceof IllegalStateException ? e.getMessage() : "请检查服务器日志"));
            return;
        }
        longestStep = Math.max(longestStep, System.nanoTime() - started);
        if (!done) return;
        if (captureLiveSnapshot(server).activeBots != currentTargetBots) {
            finishAndReport(server, "准备阶段假人离线，停止加压");
            return;
        }
        int added = placement.placed();
        finishPlacement(true);
        beginWarmup(server, added);
    }

    private void finishPlacement(boolean complete) {
        if (placement == null) return;
        double seconds = (System.nanoTime() - preparationStart) / 1e9;
        var stats = new PlacementQueue.Stats(currentTargetBots, placement.placed(), seconds,
            longestStep / 1e6, complete);
        preparations.add(stats);
        try { placement.close(); }
        catch (RuntimeException e) { StressBenchMod.LOGGER.error("[StressBench] 释放临时区块票失败", e); }
        placement = null;
        StressBenchMod.LOGGER.info(String.format(Locale.ROOT,
            "[StressBench] 准备%s，新增 %d，耗时 %.2f 秒，最长单次处理 %.2f ms",
            complete ? "完成" : "中止", stats.added(), seconds, stats.longestStepMs()));
    }

    private void beginWarmup(MinecraftServer server, int spawned) {
        state = State.WARMUP;
        guard.reset(System.nanoTime());
        if (captureLiveSnapshot(server).activeBots != currentTargetBots) {
            finishAndReport(server, "假人数未达目标 " + currentTargetBots + "，请检查重名、掉线或落点失败");
            return;
        }
        phaseStartMs = System.currentTimeMillis();
        broadcastAll(server, String.format(Locale.ROOT,
            "§e[StressBench] §f进入第 §b%d §f档第 %d/%d 轮，目标 §a%d §f假人 (本次新增 %d)，开始 §e%d秒 §f预热...",
            currentTierIndex, sampleRound, config.samplesPerTier, currentTargetBots, spawned, cfgWarmupSec));
    }

    private void beginTierHold(MinecraftServer server) {
        state = State.HOLD;
        phaseStartMs = System.currentTimeMillis();
        lastSampleWallMs = 0L;

        sampleCount = 0;
        sumChunksTotal = 0;
        sumChunksOverworld = 0;
        sumChunksOther = 0;
        sumEntities = 0;
        sumMonsters = 0;
        sumMobs = 0;
        sumItems = 0;
        sumHeapUsedMB = 0;
        peakHeapUsedMB = 0;
        sumProcCpu = 0;
        peakProcCpu = 0;
        sumSysCpu = 0;
        peakSysCpu = 0;

        long[] gc = readGcTotals();
        tierStartGcCount = gc[0];
        tierStartGcTimeMs = gc[1];

        LiveSnapshot initSnap = captureLiveSnapshot(server);
        tierStartChunks = initSnap.chunksTotal;
        minimumBots = initSnap.activeBots;
        externalPeak = initSnap.externalFakes;
        realPeak = initSnap.realPlayers;
        trackedBots.values().forEach(GroundBot::beginSample);
        warmupAlerts = alerts.startHold();

        broadcastAll(server, String.format(Locale.ROOT,
            "§a[StressBench] §f第 %d 档 (%d 假人) 预热完成，开始 §b%d秒 §f正式采样...",
            currentTierIndex, initSnap.activeBots, cfgHoldSec));
        long started = System.nanoTime();
        guard.reset(started);
        window.reset(started);
    }

    private void recordSecondSample(MinecraftServer server) {
        LiveSnapshot snap = captureLiveSnapshot(server);
        sampleCount++;
        sumChunksTotal += snap.chunksTotal;
        sumChunksOverworld += snap.chunksOverworld;
        sumChunksOther += snap.chunksOther;
        recordPopulation(snap);
        sumEntities += snap.entitiesTotal;
        sumMonsters += snap.monsters;
        sumMobs += snap.mobs;
        sumItems += snap.items;
        sumHeapUsedMB += snap.heapUsedMB;
        if (snap.heapUsedMB > peakHeapUsedMB) peakHeapUsedMB = snap.heapUsedMB;

        if (snap.procCpuPct >= 0) {
            sumProcCpu += snap.procCpuPct;
            if (snap.procCpuPct > peakProcCpu) peakProcCpu = snap.procCpuPct;
        }
        if (snap.sysCpuPct >= 0) {
            sumSysCpu += snap.sysCpuPct;
            if (snap.sysCpuPct > peakSysCpu) peakSysCpu = snap.sysCpuPct;
        }
    }

    private void recordPopulation(LiveSnapshot snap) {
        minimumBots = Math.min(minimumBots, snap.activeBots);
        externalPeak = Math.max(externalPeak, snap.externalFakes);
        realPeak = Math.max(realPeak, snap.realPlayers);
    }

    private Trial finishTrial(MinecraftServer server, boolean complete) {
        var counts = alerts.end();
        int walkers = 0, moved = 0;
        double total = 0;
        for (var entry : trackedBots.entrySet()) {
            var bot = entry.getValue();
            if (!bot.route.walking() || server.getPlayerList().getPlayerByName(entry.getKey()) != bot.player) continue;
            walkers++;
            double distance = bot.displacement();
            total += distance;
            if (distance >= 1) moved++;
        }
        return new Trial(sampleRound, complete, minimumBots, walkers, moved,
            walkers == 0 ? Double.NaN : total / walkers, counts.flyEvents(), counts.flyBots(),
            counts.afkBots(), externalPeak, window.gaps(), warmupAlerts, alerts.afkSeen());
    }

    private TierMetrics buildCurrentTierMetrics(MinecraftServer server, boolean complete) {
        double durationSec = Math.max(1e-9, window.seconds());
        int ticks = window.count();
        double tpsAvg = ticks / durationSec;
        double[] msArr = window.durations();
        LiveSnapshot endSnap = captureLiveSnapshot(server);
        recordPopulation(endSnap);
        Trial trial = finishTrial(server, complete);
        if (sampleCount == 0) {
            recordSecondSample(server);
        }
        int sc = Math.max(1, sampleCount);

        long[] gcEnd = readGcTotals();
        long gcCountDelta = Math.max(0L, gcEnd[0] - tierStartGcCount);
        long gcTimeDelta = Math.max(0L, gcEnd[1] - tierStartGcTimeMs);

        int chunksDelta = endSnap.chunksTotal - tierStartChunks;

        return new TierMetrics(
            config,
            currentTierIndex,
            currentTargetBots,
            endSnap.activeBots,
            realPeak,
            mode.key,
            durationSec,
            ticks,
            tpsAvg,
            window.minimumTps(),
            msArr, trial,
            (int) (sumChunksTotal / sc),
            (int) (sumChunksOverworld / sc),
            (int) (sumChunksOther / sc),
            chunksDelta,
            (int) (sumEntities / sc),
            (int) (sumMonsters / sc),
            (int) (sumMobs / sc),
            (int) (sumItems / sc),
            sumHeapUsedMB / sc,
            peakHeapUsedMB,
            endSnap.heapMaxMB,
            gcCountDelta,
            gcTimeDelta,
            sumProcCpu / sc,
            peakProcCpu,
            sumSysCpu / sc,
            peakSysCpu
        );
    }

    private void finishAndReport(MinecraftServer server, String reason) {
        finishPlacement(false);
        state = State.IDLE;
        if (alerts != null) {
            alerts.close();
            alerts = null;
        }
        int removed = killAllBots(server);

        int viewDist = server.getPlayerList().getViewDistance();
        int simDist = server.getPlayerList().getSimulationDistance();

        try {
            TierMetrics.ReportPaths paths = TierMetrics.writeReports(
                server.getServerDirectory(),
                config,
                isCustomLadder,
                completedTiers,
                mode.displayName(),
                cfgStartBots, cfgStepBots, cfgMaxBots, cfgHoldSec, cfgWarmupSec,
                viewDist, simDist,
                reason,
                currentRunMapStatus, preparations
            );
            TierMetrics.Verdict v = paths.verdict;
            broadcastAll(server, "§6================ StressBench 压测完成 ================");
            broadcastAll(server, "§f结束原因: §e" + reason + " §7(已清理 " + removed + " 个假人)");
            broadcastAll(server, "§a全轮流畅的最高档位 §l" + v.optimalBotText());
            broadcastAll(server, "§e全轮可用的最高档位 §l" + v.maxBotText());
            if (completedTiers.stream().anyMatch(t -> t.trial.contaminated() || t.realPlayers > 0 || t.trial.moved() < t.trial.walkers())) {
                broadcastAll(server, "§e部分采样存在干扰，请查看报告中的行为记录并复测。");
            }
            broadcastAll(server, "§f结果说明 §b" + v.bottleneckSummary);
            broadcastAll(server, "§f报告文件(Markdown): §7reports/" + paths.mdPath.getFileName());
            broadcastAll(server, "§f表格数据(Excel CSV): §7reports/" + paths.csvPath.getFileName());
            broadcastAll(server, "§6======================================================");
        } catch (Exception e) {
            StressBenchMod.LOGGER.error("[StressBench] 写入报告失败", e);
            broadcastAll(server, "§c[StressBench] 压测已停止，但写入报告文件失败: " + e.getMessage());
        }
    }

    private PlacementQueue.Slot requestSlot(MinecraftServer server, int index) {
        String name = BOT_PREFIX + index;
        if (server.getPlayerList().getPlayerByName(name) != null)
            throw new IllegalStateException(name + " 已被占用");
        ServerLevel level = server.overworld();
        var spawn = level.getSharedSpawnPos();
        var route = mode.route(index, spawn.getX(), spawn.getZ());
        var pos = new ChunkPos(route.x() >> 4, route.z() >> 4);
        var source = level.getChunkSource();
        // The ID is part of the ticket key: clustered bots may share a chunk.
        source.addRegionTicket(PLACEMENT_TICKET, pos, TICKET_RADIUS, index);
        return new PlacementQueue.Slot() {
            @Override public boolean tryPlace() {
                LevelChunk chunk = source.getChunkNow(pos.x, pos.z);
                if (chunk == null) return false;
                // Collision queries at the edge can also touch neighbouring chunks.
                for (int x = pos.x - 1; x <= pos.x + 1; x++) {
                    for (int z = pos.z - 1; z <= pos.z + 1; z++) {
                        if (source.getChunkNow(x, z) == null) return false;
                    }
                }
                if (server.getPlayerList().getPlayerByName(name) != null)
                    throw new IllegalStateException(name + " 已被占用");
                placeBot(server, level, route, name, GroundBot.landing(level, route, chunk));
                return true;
            }

            @Override public void close() {
                source.removeRegionTicket(PLACEMENT_TICKET, pos, TICKET_RADIUS, index);
            }
        };
    }

    private void placeBot(MinecraftServer server, ServerLevel overworld, Scenario.Route route,
                          String name, BlockPos pos) {
        EntityPlayerMPFake created = null;
        try {
            double x = pos.getX() + .5, y = pos.getY(), z = pos.getZ() + .5;
            float yaw = route.yaw();
            GameProfile profile = new GameProfile(UUIDUtil.createOfflinePlayerUUID(name), name);
            EntityPlayerMPFake bot = EntityPlayerMPFake.respawnFake(
                server, overworld, profile, ClientInformation.createDefault()
            );
            created = bot;
            bot.fixStartingPosition = () -> bot.moveTo(x, y, z, yaw, 0.0f);
            server.getPlayerList().placeNewPlayer(
                new FakeClientConnection(PacketFlow.SERVERBOUND),
                bot,
                new CommonListenerCookie(profile, 0, bot.clientInformation(), false)
            );
            // Only the initial placement resets a saved fake's position. Movement uses BedSheet inputs.
            bot.teleportTo(overworld, x, y, z, yaw, 0.0f);
            bot.setHealth(20.0f);
            bot.gameMode.changeGameModeForPlayer(GameType.SURVIVAL);
            trackedBots.put(name, new GroundBot(bot, route));
            alerts.track(name);
        } catch (RuntimeException | LinkageError e) {
            if (created != null) removeOwnedBot(server, name, created);
            throw e;
        }
    }

    private boolean removeOwnedBot(MinecraftServer server, String name, EntityPlayerMPFake fake) {
        if (server.getPlayerList().getPlayerByName(name) != fake) return false;
        try {
            fake.kill(Component.translatable("multiplayer.disconnect.duplicate_login"));
            return true;
        } catch (Exception e) {
            StressBenchMod.LOGGER.warn("[StressBench] 清理假人 {} 异常", name, e);
            return false;
        }
    }

    public int killAllBots(MinecraftServer server) {
        int count = 0;
        var it = trackedBots.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            var player = entry.getValue().player;
            if (removeOwnedBot(server, entry.getKey(), player)) count++;
            else if (server.getPlayerList().getPlayerByName(entry.getKey()) == player) continue;
            it.remove();
        }
        return count;
    }

    private boolean hasRealPlayers(MinecraftServer server) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof EntityPlayerMPFake)) {
                return true;
            }
        }
        return false;
    }

    private void sendActionBarProgress(MinecraftServer server, long nowWallMs) {
        // Skip snapshot entirely when testing headless from console with 0 real players online
        if (!hasRealPlayers(server)) return;
        long elapsedSec = (nowWallMs - phaseStartMs) / 1000L;
        LiveSnapshot snap = captureLiveSnapshot(server);
        String bar;
        if (state == State.PREPARING) {
            bar = "§e准备假人 " + snap.activeBots + "/" + currentTargetBots + " | 等待区块 "
                + placement.pending() + " | 已用 " + elapsedSec + "s";
        } else if (state == State.WAITING_CONFIRM) {
            String timeoutSuffix = "";
            if (config.customConfirmTimeoutSeconds > 0) {
                long remain = Math.max(0L, config.customConfirmTimeoutSeconds - elapsedSec);
                timeoutSuffix = " (" + remain + "s后自动停)";
            }
            bar = "§c[压测暂停-过载警告] §e当前" + snap.activeBots + "假人已过载！请输入 /stresstest continue 继续 或 /stresstest stop 出表" + timeoutSuffix;
        } else {
            int totalSec = (state == State.WARMUP) ? cfgWarmupSec : cfgHoldSec;
            double tps = computeRecentTps();
            double mspt = computeRecentAvgMspt();
            bar = String.format(Locale.ROOT,
                "§6[压测 #%d] §a%d假人 §7(%s %d/%ds) | §fTPS:§e%.1f §fMSPT:§e%.1fms §f区块:§b%d §f实体:§b%d §f内存:§b%.0f%% §fCPU:§b%.0f%%",
                currentTierIndex, snap.activeBots, state.label, elapsedSec, totalSec,
                tps, mspt, snap.chunksTotal, snap.entitiesTotal,
                (snap.heapUsedMB * 100.0 / Math.max(1L, snap.heapMaxMB)),
                Math.max(0.0, snap.procCpuPct));
        }
        Component comp = Component.literal(bar);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof EntityPlayerMPFake)) {
                p.displayClientMessage(comp, true);
            }
        }
    }

    private void broadcastTierSummary(MinecraftServer server, TierMetrics t, boolean partial) {
        String color = switch (t.grade) {
            case OPTIMAL -> "§a";
            case ACCEPTABLE -> "§e";
            case OVERLOADED -> "§c";
        };
        String tag = " 第" + t.trial.round() + "/" + config.samplesPerTier + "轮" + (partial ? "(提前截断)" : "");
        broadcastAll(server, String.format(Locale.ROOT,
            "§6[档位 #%d 完成%s] §f%d假人 -> %s%s §7| §fTPS: %.2f(低%s) | MSPT均/P95/峰: %.1f/%.1f/%.1fms(Tick间隔含等待 %s ms) | 区块:%d(%+d) | 实体:%d | 堆峰:%dMB(%.0f%%) | GC:%d次/%dms | CPU:%.0f%%",
            t.tierIndex, tag, t.activeBots, color, t.grade.label,
            t.tpsAvg, TierMetrics.number(t.tpsMin5s),
            t.msptAvg, t.msptP95, t.msptMax, TierMetrics.number(t.gapMeanMs),
            t.chunksTotalAvg, t.chunksDelta,
            t.entitiesTotalAvg,
            t.heapUsedPeakMB, t.heapPeakPct,
            t.gcCount, t.gcTimeMs,
            t.procCpuAvgPct));
        if (t.trial.contaminated() || t.trial.moved() < t.trial.walkers() || t.trial.minimumBots() < t.targetBots || t.realPlayers > 0) {
            broadcastAll(server, "§e[StressBench] 采样提醒 " + t.trial.issues(t.targetBots, t.realPlayers));
        }
    }

    private void broadcastAll(MinecraftServer server, String msg) {
        Component comp = Component.literal(msg);
        StressBenchMod.LOGGER.info(msg.replaceAll("§.", ""));
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof EntityPlayerMPFake)) {
                p.sendSystemMessage(comp);
            }
        }
    }

    private double computeRecentAvgMspt() {
        if (recentTickCount == 0) return 0.0;
        double sum = 0.0;
        for (int i = 0; i < recentTickCount; i++) {
            sum += recentTickMs[i];
        }
        return sum / recentTickCount;
    }

    private double computeRecentTps() {
        if (recentTickCount < 2) return 20.0;
        int newestIdx = (recentTickIdx - 1 + recentTickMs.length) % recentTickMs.length;
        int oldestIdx = (recentTickCount < recentTickMs.length) ? 0 : recentTickIdx;
        long spanMs = recentTickWallMs[newestIdx] - recentTickWallMs[oldestIdx];
        if (spanMs <= 0) return 20.0;
        double tps = ((recentTickCount - 1) * 1000.0) / spanMs;
        return Math.min(20.0, Math.max(0.0, tps));
    }

    private long[] readGcTotals() {
        long count = 0;
        long timeMs = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = gc.getCollectionCount();
            long t = gc.getCollectionTime();
            if (c > 0) count += c;
            if (t > 0) timeMs += t;
        }
        return new long[] { count, timeMs };
    }

    private static class LiveSnapshot {
        int activeBots;
        int externalFakes;
        int realPlayers;
        int chunksTotal;
        int chunksOverworld;
        int chunksOther;
        int entitiesTotal;
        int monsters;
        int mobs;
        int items;
        long heapUsedMB;
        long heapMaxMB;
        double procCpuPct;
        double sysCpuPct;
    }

    private LiveSnapshot captureLiveSnapshot(MinecraftServer server) {
        LiveSnapshot s = new LiveSnapshot();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            String name = p.getGameProfile().getName();
            if (p instanceof EntityPlayerMPFake) {
                var owned = trackedBots.get(name);
                if (owned != null && owned.player == p) s.activeBots++;
                else s.externalFakes++;
            } else {
                s.realPlayers++;
            }
        }

        ServerLevel overworld = server.overworld();
        for (ServerLevel lvl : server.getAllLevels()) {
            int loaded = lvl.getChunkSource().getLoadedChunksCount();
            s.chunksTotal += loaded;
            if (lvl == overworld) {
                s.chunksOverworld += loaded;
            } else {
                s.chunksOther += loaded;
            }
            for (Entity e : lvl.getAllEntities()) {
                s.entitiesTotal++;
                if (e instanceof Monster) s.monsters++;
                if (e instanceof Mob) s.mobs++;
                if (e instanceof ItemEntity) s.items++;
            }
        }

        long used = memoryBean.getHeapMemoryUsage().getUsed();
        long max = memoryBean.getHeapMemoryUsage().getMax();
        if (max <= 0) max = Runtime.getRuntime().maxMemory();
        s.heapUsedMB = used / (1024L * 1024L);
        s.heapMaxMB = max / (1024L * 1024L);

        ensureCpuSamplerStarted();
        s.procCpuPct = cachedProcCpuPct;
        s.sysCpuPct = cachedSysCpuPct;
        return s;
    }
}
