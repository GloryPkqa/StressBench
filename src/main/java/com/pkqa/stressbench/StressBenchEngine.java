package com.pkqa.stressbench;

import com.sun.management.OperatingSystemMXBean;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Pure-Java StressBench 1.2.0 execution engine.
 * Handles strict config validation, unified ladder/slot checks, multi-admin confirmation tokens,
 * emergency protection during overload pause, permission-isolated telemetry, presets/preview,
 * true 5s live tick tracking, async report generation, history/comparison, and server-side i18n.
 */
final class StressBenchEngine {
    static final String BOT_PREFIX = "sb_bot_";
    private static final String DIRTY_MARKER_FILE = "stressbench_world_dirty.txt";
    private static final long PENDING_CONFIRM_TIMEOUT_MS = 60_000L;

    enum State {
        IDLE("state.idle"),
        PREPARING("state.preparing"),
        WARMUP("state.warmup"),
        HOLD("state.hold"),
        WAITING_CONFIRM("state.waiting_confirm");

        final String i18nKey;
        State(String i18nKey) { this.i18nKey = i18nKey; }

        String label(StressBenchI18n.Lang lang) {
            return StressBenchI18n.t(lang, i18nKey);
        }
    }

    enum PlanRisk {
        DIRTY_WORLD("risk.dirty_world"),
        HEAVY_PRESET("risk.heavy_preset"),
        EXCEED_SLOTS("risk.exceed_slots");

        final String i18nKey;
        PlanRisk(String i18nKey) { this.i18nKey = i18nKey; }

        String label(StressBenchI18n.Lang lang) {
            return StressBenchI18n.t(lang, i18nKey);
        }
    }

    enum Preset {
        QUICK("quick", 2, 2, 6, 30, 10, 1, false),
        NORMAL("normal", 10, 10, 50, 45, 15, -1, false),
        HEAVY("heavy", 20, 20, 120, 60, 15, -1, true);

        final String key;
        final int startBots, stepBots, maxBots, holdSec, warmupSec, fixedRounds;
        final boolean highRisk;

        Preset(String key, int startBots, int stepBots, int maxBots, int holdSec, int warmupSec, int fixedRounds, boolean highRisk) {
            this.key = key;
            this.startBots = startBots;
            this.stepBots = stepBots;
            this.maxBots = maxBots;
            this.holdSec = holdSec;
            this.warmupSec = warmupSec;
            this.fixedRounds = fixedRounds;
            this.highRisk = highRisk;
        }

        static Preset parse(String raw) {
            if (raw == null) return null;
            for (Preset p : values()) {
                if (p.key.equalsIgnoreCase(raw.trim())) return p;
            }
            return null;
        }
    }

    enum StopKind {
        COMPLETED,
        LAST_TIER_OVERLOADED,
        MANUAL_STOP,
        CONFIRM_CANCELLED,
        CONFIRM_TIMEOUT,
        AUTO_OVERLOAD_STOP,
        EMERGENCY_GUARD,
        SERVER_STOPPING,
        PLACEMENT_FAILED,
        POPULATION_SHORTFALL,
        SLOT_LIMIT_PROTECTED
    }

    record RunPlan(
        String ladderKind,
        boolean isCustomLadder,
        Scenario scenario,
        boolean manualModeOverride,
        int startBots,
        int stepBots,
        int maxBots,
        int holdSec,
        int warmupSec,
        int samplesPerTier,
        String runName,
        StressBenchConfig configSnapshot,
        String configHash,
        boolean allowOverlimit
    ) {
        List<Integer> botSequence() {
            List<Integer> seq = new ArrayList<>();
            int cur = startBots;
            while (true) {
                seq.add(cur);
                if (cur >= maxBots) break;
                cur = Math.min(maxBots, cur + stepBots);
            }
            return seq;
        }

        int totalTiers() {
            return botSequence().size();
        }

        long baseDurationSeconds() {
            return (long) totalTiers() * samplesPerTier * (warmupSec + holdSec);
        }

        String sequenceText() {
            List<Integer> seq = botSequence();
            if (seq.size() <= 8) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < seq.size(); i++) {
                    if (i > 0) sb.append(" → ");
                    sb.append(seq.get(i));
                }
                return sb.toString();
            }
            return seq.get(0) + " → " + seq.get(1) + " → ... → " + seq.get(seq.size() - 1)
                + " (+" + stepBots + ")";
        }

        RunPlan withAllowOverlimit(boolean allow) {
            return new RunPlan(ladderKind, isCustomLadder, scenario, manualModeOverride,
                startBots, stepBots, maxBots, holdSec, warmupSec, samplesPerTier,
                runName, configSnapshot, configHash, allow);
        }
    }

    private record PendingStart(
        String token,
        RunPlan plan,
        EnumSet<PlanRisk> risks,
        String dirtyReason,
        String initiatorName,
        UUID initiatorUuid,
        boolean initiatorConsole,
        long expiresWallMs
    ) {
        boolean isInitiator(ServerAccess.Caller caller) {
            if (initiatorConsole) return caller.isConsole();
            return !caller.isConsole() && initiatorUuid != null && initiatorUuid.equals(caller.uuid());
        }

        String requiredConfirmCommand() {
            StringBuilder cmd = new StringBuilder("/stresstest confirm ").append(token);
            if (risks.contains(PlanRisk.HEAVY_PRESET)) cmd.append(" heavy");
            if (risks.contains(PlanRisk.EXCEED_SLOTS)) cmd.append(" overlimit");
            return cmd.toString();
        }

        boolean isHighRisk() {
            return risks.contains(PlanRisk.HEAVY_PRESET) || risks.contains(PlanRisk.EXCEED_SLOTS);
        }
    }

    // Core state
    private State state = State.IDLE;
    private StressBenchConfig config = new StressBenchConfig();
    private String lastValidConfigHash = "";
    private List<StressBenchConfig.ConfigIssue> lastConfigIssues = List.of();
    private boolean configLoaded = false;

    private Scenario manualMode = null;
    private StressBenchI18n.Lang manualLanguage = null;
    private String nextRunName = "";

    private record Preview(String id, RunPlan plan, int remainingSlots, long expiresAt) {}
    private final Map<String, Preview> previews = new HashMap<>();

    private boolean sessionWorldTouched = false;
    private boolean currentRunWorldTouched = false;
    private int tokenSeq = 0;
    private PendingStart pendingStart = null;

    // Active run state (all parameters frozen inside activePlan!)
    private RunPlan activePlan = null;
    private String activePauseToken = null;
    private String activeInitiatorName = "Server";
    private UUID activeInitiatorUuid = null;
    private boolean activeInitiatorConsole = true;
    private String currentRunMapStatusCode = "FRESH";
    private String currentRunMapStatusText = "";
    private double runTickRateStart = 20.0;
    private double runTickRateMin = 20.0;
    private double runTickRateMax = 20.0;

    private int currentTierIndex = 0;
    private int currentTargetBots = 0;
    private long phaseStartMs = 0L;
    private double cumulativePrepSec = 0.0;
    private double cumulativePauseSec = 0.0;
    private int consecutiveOverloadTiers = 0;
    private final List<TierMetrics> completedTiers = new ArrayList<>();

    // Admin monitoring subscriptions (only OP >= 2 players)
    private final Set<UUID> subscribedAdmins = new HashSet<>();
    private final Set<UUID> mutedAdmins = new HashSet<>();

    // Live tick tracker (true 5s monotonic trailing window)
    private long tickStartNano = 0L;
    private final LiveTickTracker liveTicks = new LiveTickTracker();

    // Per-round sampling state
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
    private long sumChunksTotal = 0, sumChunksOverworld = 0, sumChunksOther = 0;
    private long sumEntities = 0, sumMonsters = 0, sumMobs = 0, sumItems = 0;
    private long sumHeapUsedMB = 0, peakHeapUsedMB = 0;
    private double sumProcCpu = 0, peakProcCpu = 0, sumSysCpu = 0, peakSysCpu = 0;

    // Async I/O executor for report generation & history scanning (never blocks server ticks)
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "stressbench-report-io");
        t.setDaemon(true);
        return t;
    });
    private final List<Future<?>> pendingIoTasks = new CopyOnWriteArrayList<>();
    private final List<String> cachedRunIds = new CopyOnWriteArrayList<>();
    private volatile boolean syncIoMode = false;

    private final OperatingSystemMXBean osBean =
        (ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean bean) ? bean : null;
    private volatile double cachedProcCpuPct = 0.0;
    private volatile double cachedSysCpuPct = 0.0;
    private volatile boolean cpuSamplerRunning = false;
    private Thread cpuSamplerThread = null;

    void setSyncIoForTesting(boolean sync) {
        this.syncIoMode = sync;
    }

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

    StressBenchI18n.Lang getLanguage() {
        return manualLanguage != null ? manualLanguage : config.resolvedLanguage();
    }

    Scenario getMode() {
        if (manualMode != null) return manualMode;
        try {
            return Scenario.parse(config.defaultMode);
        } catch (IllegalArgumentException e) {
            return Scenario.EXPLORE;
        }
    }

    boolean isManualModeOverride() {
        return manualMode != null;
    }

    State getState() {
        return state;
    }

    boolean hasPendingStart() {
        return pendingStart != null;
    }

    String getPendingStartToken() {
        return pendingStart != null ? pendingStart.token() : null;
    }

    String getActivePauseToken() {
        return activePauseToken;
    }

    String getStateLabel() {
        return getStateLabel(getLanguage());
    }

    String getStateLabel(StressBenchI18n.Lang lang) {
        if (state == State.IDLE && pendingStart != null) {
            return StressBenchI18n.t(lang, "state.pending_start") + " (#" + pendingStart.token() + ")";
        }
        return state.label(lang);
    }

    List<String> getCachedRunIds() {
        return List.copyOf(cachedRunIds);
    }

    void refreshRunIdCacheAsync(ServerAccess server) {
        Path reportsDir = server.serverDirectory().resolve("reports");
        submitIoTask(() -> {
            List<String> ids = ReportHistory.listRunIds(reportsDir);
            cachedRunIds.clear();
            cachedRunIds.addAll(ids);
        });
    }

    private void submitIoTask(Runnable task) {
        if (syncIoMode) {
            task.run();
            return;
        }
        Future<?> f = ioExecutor.submit(task);
        pendingIoTasks.add(f);
        pendingIoTasks.removeIf(Future::isDone);
    }

    void awaitPendingIo(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        for (Future<?> f : pendingIoTasks) {
            long rem = Math.max(1L, deadline - System.currentTimeMillis());
            try {
                f.get(rem, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
            }
        }
        pendingIoTasks.removeIf(Future::isDone);
    }

    private boolean checkAdmin(ServerAccess.Caller caller) {
        if (caller.isConsole() || caller.hasAdminPermission()) return true;
        caller.sendFailure(StressBenchI18n.t(getLanguage(), "perm.denied"));
        return false;
    }

    private void expirePendingIfNeeded(ServerAccess server) {
        if (pendingStart != null && server.currentTimeMillis() >= pendingStart.expiresWallMs()) {
            PendingStart expired = pendingStart;
            pendingStart = null;
            StressBenchI18n.Lang lang = getLanguage();
            sendToAdmins(server, expired.initiatorUuid(),
                ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "confirm.expired_broadcast",
                    expired.token(), PENDING_CONFIRM_TIMEOUT_MS / 1000L)));
        }
    }

    StressBenchConfig getConfig(ServerAccess server) {
        if (!configLoaded) {
            reloadConfig(server, false);
        }
        return config;
    }

    StressBenchConfig reloadConfig(ServerAccess server) {
        return reloadConfig(server, false);
    }

    StressBenchConfig reloadConfig(ServerAccess server, boolean ignoredApplyDefaultMode) {
        ensureCpuSamplerStarted();
        Path cfgPath = StressBenchConfig.resolveConfigPath(server.serverDirectory());
        StressBenchConfig.ValidationResult res = StressBenchConfig.loadOrCreateValidated(cfgPath);
        this.configLoaded = true;
        if (res.isValid()) {
            this.config = res.config();
            this.lastValidConfigHash = res.contentHash();
            this.lastConfigIssues = List.of();
            StressBenchI18n.Lang lang = getLanguage();
            server.logInfo(String.format(Locale.ROOT,
                "[StressBench] Loaded config/stressbench.toml: ladder %d->%d (step %d, hold %ds, warmup %ds, rounds %d, config mode %s, active mode %s, lang %s)",
                config.defaultStartBots, config.defaultMaxBots, config.defaultStepBots,
                config.defaultHoldSeconds, config.defaultWarmupSeconds, config.samplesPerTier,
                config.defaultMode, getMode().key, lang.code));
        } else {
            this.lastConfigIssues = res.issues();
            StressBenchI18n.Lang lang = getLanguage();
            server.logError(StressBenchI18n.t(lang, "config.failed.header", res.issues().size()).replaceAll("§.", ""), null);
            for (var issue : res.issues()) {
                server.logError(issue.format(lang).replaceAll("§.", ""), null);
            }
        }
        refreshRunIdCacheAsync(server);
        return this.config;
    }

    private StressBenchConfig.ValidationResult validateAndLoadSnapshot(ServerAccess.Caller caller) {
        ensureCpuSamplerStarted();
        Path cfgPath = StressBenchConfig.resolveConfigPath(caller.server().serverDirectory());
        StressBenchConfig.ValidationResult res = StressBenchConfig.loadOrCreateValidated(cfgPath);
        this.configLoaded = true;
        StressBenchI18n.Lang lang = getLanguage();
        if (!res.isValid()) {
            this.lastConfigIssues = res.issues();
            caller.sendFailure(StressBenchI18n.t(lang, "config.failed.header", res.issues().size()));
            for (var issue : res.issues()) {
                caller.sendFailure(issue.format(lang));
            }
            caller.sendFailure(StressBenchI18n.t(lang, "config.failed.hint"));
            return res;
        }
        this.config = res.config();
        this.lastValidConfigHash = res.contentHash();
        this.lastConfigIssues = List.of();
        return res;
    }

    int reloadConfigCommand(ServerAccess.Caller caller) {
        if (!checkAdmin(caller)) return 0;
        expirePendingIfNeeded(caller.server());
        StressBenchI18n.Lang lang = getLanguage();
        if (state != State.IDLE || pendingStart != null) {
            caller.sendFailure(StressBenchI18n.t(lang, "config.busy"));
            return 0;
        }
        StressBenchConfig.ValidationResult res = validateAndLoadSnapshot(caller);
        if (!res.isValid()) return 0;
        StressBenchConfig cfg = res.config();
        lang = getLanguage();
        caller.sendSuccessText(StressBenchI18n.t(lang, "config.reloaded",
            cfg.defaultStartBots, cfg.defaultMaxBots, cfg.defaultStepBots,
            cfg.defaultHoldSeconds, cfg.defaultWarmupSeconds, cfg.samplesPerTier,
            cfg.defaultMode, cfg.language));
        caller.sendSuccessText(StressBenchI18n.t(lang, "config.reloaded.thresholds",
            cfg.optimalMaxMsptP95, cfg.optimalMinTps, cfg.acceptableMaxMsptAvg, cfg.acceptableMinTps,
            cfg.customPauseOnOverload ? StressBenchI18n.pick(lang, "开启", "on") : StressBenchI18n.pick(lang, "关闭", "off"),
            cfg.customConfirmTimeoutSeconds,
            cfg.allowExceedMaxPlayers ? StressBenchI18n.pick(lang, "允许", "yes") : StressBenchI18n.pick(lang, "默认保护", "protected")));
        if (manualMode != null && !manualMode.key.equalsIgnoreCase(cfg.defaultMode)) {
            caller.sendSuccessText(StressBenchI18n.t(lang, "config.reloaded.keep_manual",
                manualMode.displayName(lang), cfg.defaultMode));
        }
        return 1;
    }

    int setMode(ServerAccess.Caller caller, String modeName) {
        if (!checkAdmin(caller)) return 0;
        expirePendingIfNeeded(caller.server());
        StressBenchI18n.Lang lang = getLanguage();
        if (state != State.IDLE) {
            caller.sendFailure(StressBenchI18n.t(lang, "mode.busy"));
            return 0;
        }
        String trimmed = modeName == null ? "" : modeName.trim().toLowerCase(Locale.ROOT);
        if (trimmed.equals("default") || trimmed.equals("config") || trimmed.equals("reset")) {
            this.manualMode = null;
            cancelPendingOnChange(caller);
            caller.sendSuccessText(StressBenchI18n.t(lang, "mode.reset_default", getMode().displayName(lang)));
            return 1;
        }
        try {
            this.manualMode = Scenario.parse(trimmed);
        } catch (IllegalArgumentException e) {
            caller.sendFailure(StressBenchI18n.t(lang, "mode.unknown", modeName));
            return 0;
        }
        cancelPendingOnChange(caller);
        sendToAdmins(caller.server(), caller.uuid(),
            ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "mode.switched", this.manualMode.displayName(lang))));
        return 1;
    }

    private void cancelPendingOnChange(ServerAccess.Caller caller) {
        previews.clear();
        if (pendingStart != null) {
            String tok = pendingStart.token();
            pendingStart = null;
            caller.sendSuccessText(StressBenchI18n.t(getLanguage(), "mode.cancelled_pending", tok));
        }
    }

    int setLanguageCommand(ServerAccess.Caller caller, String rawLang) {
        if (!checkAdmin(caller)) return 0;
        StressBenchI18n.Lang parsed = StressBenchI18n.Lang.parseFlexible(rawLang);
        if (parsed == null) {
            caller.sendFailure(StressBenchI18n.t(getLanguage(), "lang.unknown", rawLang));
            return 0;
        }
        this.manualLanguage = parsed;
        caller.sendSuccessText(StressBenchI18n.t(parsed, "lang.switched", StressBenchI18n.t(parsed, "lang.name")));
        return 1;
    }

    int setNameCommand(ServerAccess.Caller caller, String rawName) {
        if (!checkAdmin(caller)) return 0;
        StressBenchI18n.Lang lang = getLanguage();
        if (rawName == null || rawName.trim().isEmpty()) {
            caller.sendFailure(StressBenchI18n.t(lang, "err.name_empty"));
            return 0;
        }
        String trimmed = rawName.trim();
        previews.clear();
        if (trimmed.equalsIgnoreCase("clear") || trimmed.equalsIgnoreCase("none")) {
            this.nextRunName = "";
            caller.sendSuccessText(StressBenchI18n.t(lang, "name.cleared"));
            return 1;
        }
        if (trimmed.length() > 80) trimmed = trimmed.substring(0, 80);
        this.nextRunName = trimmed;
        caller.sendSuccessText(StressBenchI18n.t(lang, "name.set", this.nextRunName));
        return 1;
    }

    int monitorCommand(ServerAccess.Caller caller, String action) {
        if (!checkAdmin(caller)) return 0;
        StressBenchI18n.Lang lang = getLanguage();
        if (caller.isConsole() || caller.uuid() == null) {
            caller.sendSuccessText(StressBenchI18n.t(lang, "monitor.console_only"));
            return 1;
        }
        String act = (action == null || action.isBlank()) ? "status" : action.trim().toLowerCase(Locale.ROOT);
        UUID id = caller.uuid();
        switch (act) {
            case "on", "enable", "subscribe" -> {
                subscribedAdmins.add(id);
                mutedAdmins.remove(id);
                caller.sendSuccessText(StressBenchI18n.t(lang, "monitor.on"));
                return 1;
            }
            case "off", "disable", "mute", "unsubscribe" -> {
                subscribedAdmins.remove(id);
                mutedAdmins.add(id);
                caller.sendSuccessText(StressBenchI18n.t(lang, "monitor.off"));
                return 1;
            }
            default -> {
                boolean on = subscribedAdmins.contains(id) && !mutedAdmins.contains(id);
                String st = on
                    ? StressBenchI18n.pick(lang, "已订阅 (开)", "Subscribed (ON)")
                    : StressBenchI18n.pick(lang, "未订阅 (关)", "Not subscribed (OFF)");
                caller.sendSuccessText(StressBenchI18n.t(lang, "monitor.status", st));
                return 1;
            }
        }
    }

    // ---- Menu & Help ----

    int showMenu(ServerAccess.Caller caller) {
        if (!checkAdmin(caller)) return 0;
        expirePendingIfNeeded(caller.server());
        StressBenchI18n.Lang lang = getLanguage();
        boolean en = lang.isEnglish();
        LiveTickTracker.Snapshot perf = liveTicks.snapshot(caller.server().nanoTime(), caller.server().targetTickRate());
        String tpsStr = Double.isFinite(perf.tps()) ? String.format(Locale.ROOT, "%.2f", perf.tps()) : "NA";
        String msptStr = Double.isFinite(perf.avgMspt()) ? String.format(Locale.ROOT, "%.1fms", perf.avgMspt()) : "NA";
        String modeSrc = isManualModeOverride()
            ? StressBenchI18n.t(lang, "mode.source.manual")
            : StressBenchI18n.t(lang, "mode.source.config");

        if (caller.isConsole()) {
            caller.sendSuccessText(en ? "=== StressBench 1.2.0 Console Menu ===" : "=== StressBench 1.2.0 控制台菜单 ===");
            caller.sendSuccessText(String.format(Locale.ROOT,
                en ? "Scenario: %s (%s) | State: %s | TPS(%.1fs): %s | MSPT: %s"
                   : "场景: %s (%s) | 状态: %s | TPS(近%.1fs): %s | MSPT: %s",
                getMode().displayName(lang), modeSrc, getStateLabel(lang), perf.windowSeconds(), tpsStr, msptStr));
            if (pendingStart != null) {
                long rem = Math.max(0L, (pendingStart.expiresWallMs() - caller.server().currentTimeMillis()) / 1000L);
                caller.sendSuccessText(String.format(Locale.ROOT,
                    en ? "Pending #%s (%s, %d->%d bots, %ds left): %s | %s"
                       : "待确认 #%s（%s，%d→%d 人，剩余 %ds）: %s | %s",
                    pendingStart.token(), pendingStart.plan().scenario().key,
                    pendingStart.plan().startBots(), pendingStart.plan().maxBots(), rem,
                    pendingStart.requiredConfirmCommand().substring(1),
                    "stresstest cancel " + pendingStart.token()));
            } else if (state == State.WAITING_CONFIRM) {
                caller.sendSuccessText(en
                    ? "Paused on overload: stresstest stop (recommended) | stresstest continue " + activePauseToken
                    : "过载暂停中: stresstest stop（推荐，停止并清理） | stresstest continue " + activePauseToken);
            } else if (state != State.IDLE) {
                caller.sendSuccessText(en
                    ? "Running: stresstest status | stresstest stop"
                    : "运行中: stresstest status（查看进度） | stresstest stop（停止并出表）");
            } else {
                caller.sendSuccessText(en
                    ? "Quick: stresstest preview quick | stresstest quick | stresstest normal | stresstest heavy"
                    : "常用预设: stresstest preview quick | stresstest quick | stresstest normal | stresstest heavy");
                caller.sendSuccessText(en
                    ? "Manage: stresstest mode <explore|idle|cluster|mixed|default> | stresstest last | stresstest history | stresstest compare | stresstest help"
                    : "常用管理: stresstest mode <explore|idle|cluster|mixed|default> | stresstest last | stresstest history | stresstest compare | stresstest help");
            }
            return 1;
        }

        // Rich clickable vanilla chat menu for in-game OP >= 2 players
        StressBenchI18n.Lang otherLang = en ? StressBenchI18n.Lang.ZH_CN : StressBenchI18n.Lang.EN_US;
        boolean monOn = caller.uuid() != null && subscribedAdmins.contains(caller.uuid()) && !mutedAdmins.contains(caller.uuid());
        caller.sendSuccess(ServerAccess.ChatLine.builder()
            .text("§6§l[StressBench 1.2.0] ")
            .runBtn(en ? "[中文]" : "[EN]", ServerAccess.TextColor.AQUA, false,
                "/stresstest lang " + otherLang.code, en ? "Switch to Simplified Chinese" : "切换到英文")
            .text(" ")
            .runBtn(monOn ? (en ? "[Monitor:ON]" : "[监控:开]") : (en ? "[Monitor:OFF]" : "[监控:关]"),
                monOn ? ServerAccess.TextColor.GREEN : ServerAccess.TextColor.GRAY, false,
                "/stresstest monitor " + (monOn ? "off" : "on"),
                en ? "Toggle live telemetry subscription" : "开启/关闭实时进度与动作栏订阅")
            .text(" ")
            .runBtn(en ? "[Help]" : "[帮助]", ServerAccess.TextColor.YELLOW, false, "/stresstest help",
                en ? "Show full command list" : "查看完整命令帮助")
            .build());

        caller.sendSuccessText(String.format(Locale.ROOT,
            en ? "§7Scenario: §b%s §7(%s) | State: §e%s §7| TPS(%.1fs): §a%s §7MSPT: §e%s"
               : "§7场景: §b%s §7(%s) | 状态: §e%s §7| TPS(近%.1fs): §a%s §7MSPT: §e%s",
            getMode().displayName(lang), modeSrc, getStateLabel(lang), perf.windowSeconds(), tpsStr, msptStr));

        if (pendingStart != null) {
            long rem = Math.max(0L, (pendingStart.expiresWallMs() - caller.server().currentTimeMillis()) / 1000L);
            caller.sendSuccessText(String.format(Locale.ROOT,
                en ? "§cPending #%s: %s (%d->%d bots, %s, %ds left)"
                   : "§c待确认计划 #%s: %s（%d→%d 人，%s，剩余 %ds）",
                pendingStart.token(), pendingStart.plan().scenario().key,
                pendingStart.plan().startBots(), pendingStart.plan().maxBots(),
                formatRisks(pendingStart.risks(), lang), rem));
            caller.sendSuccess(ServerAccess.ChatLine.builder()
                .runBtn(StressBenchI18n.t(lang, "btn.cancel_plan"), ServerAccess.TextColor.GREEN, true,
                    "/stresstest cancel " + pendingStart.token(), en ? "Cancel pending plan" : "取消该待确认计划")
                .text("  ")
                .runBtn(pendingStart.isHighRisk()
                        ? StressBenchI18n.t(lang, "btn.confirm_high_risk", pendingStart.token())
                        : StressBenchI18n.t(lang, "btn.confirm_start", pendingStart.token()),
                    ServerAccess.TextColor.RED, true,
                    pendingStart.requiredConfirmCommand(),
                    en ? "Confirm and launch this exact plan" : "确认并按此计划启动")
                .text("  ")
                .runBtn(StressBenchI18n.t(lang, "btn.view_status"), ServerAccess.TextColor.AQUA, false,
                    "/stresstest status", en ? "Inspect pending details" : "查看待确认详情")
                .build());
        } else if (state == State.WAITING_CONFIRM) {
            int nextBots = activePlan == null ? currentTargetBots : Math.min(activePlan.maxBots(), currentTargetBots + activePlan.stepBots());
            caller.sendSuccess(ServerAccess.ChatLine.builder()
                .runBtn(StressBenchI18n.t(lang, "btn.stop_cleanup"), ServerAccess.TextColor.RED, true,
                    "/stresstest stop", en ? "Recommended: stop, clean up bots, export report" : "推荐：立即停止、清理假人并出表")
                .text("  ")
                .runBtn(StressBenchI18n.t(lang, "btn.continue_next", nextBots), ServerAccess.TextColor.YELLOW, false,
                    "/stresstest continue " + activePauseToken, en ? "Proceed to next tier" : "继续升档压测")
                .text("  ")
                .runBtn(StressBenchI18n.t(lang, "btn.view_status"), ServerAccess.TextColor.AQUA, false,
                    "/stresstest status", en ? "View status" : "查看实时状态")
                .build());
        } else if (state != State.IDLE) {
            caller.sendSuccess(ServerAccess.ChatLine.builder()
                .runBtn(StressBenchI18n.t(lang, "btn.view_status"), ServerAccess.TextColor.AQUA, false,
                    "/stresstest status", en ? "Show live progress & ETA" : "查看实时档位、轮次与剩余基础时间")
                .text("  ")
                .runBtn(StressBenchI18n.t(lang, "btn.stop_cleanup"), ServerAccess.TextColor.RED, true,
                    "/stresstest stop", en ? "Stop test and export report" : "立即停止压测、清理假人并出表")
                .build());
        } else {
            // Presets + custom
            caller.sendSuccess(ServerAccess.ChatLine.builder()
                .text(en ? "§fPresets: " : "§f快捷预设: ")
                .runBtn(en ? "[Quick 2-6]" : "[试跑 quick]", ServerAccess.TextColor.GREEN, true,
                    "/stresstest preview quick", en ? "Preview quick trial (2->4->6 bots)" : "预览小规模试跑计划 (2→4→6人)")
                .text(" ")
                .runBtn(en ? "[Normal 10-50]" : "[常规 normal]", ServerAccess.TextColor.AQUA, false,
                    "/stresstest preview normal", en ? "Preview normal assessment (10->50 bots)" : "预览常规容量评估 (10→50人)")
                .text(" ")
                .runBtn(en ? "[Heavy 20-120]" : "[高压 heavy]", ServerAccess.TextColor.RED, false,
                    "/stresstest preview heavy", en ? "Preview heavy stress (requires confirm)" : "预览高压压测 (需明确确认)")
                .text(" ")
                .suggestBtn(en ? "[Custom...]" : "[自定义...]", ServerAccess.TextColor.YELLOW, false,
                    "/stresstest start 4 4 12 30 10", en ? "Fill custom ladder command in chat" : "在聊天栏填入自定义阶梯指令")
                .build());

            // Scenario switcher
            caller.sendSuccess(ServerAccess.ChatLine.builder()
                .text(en ? "§fScenario: " : "§f切换场景: ")
                .runBtn("[explore]", getMode() == Scenario.EXPLORE ? ServerAccess.TextColor.GOLD : ServerAccess.TextColor.GRAY,
                    getMode() == Scenario.EXPLORE, "/stresstest mode explore", Scenario.EXPLORE.displayName(lang))
                .text(" ")
                .runBtn("[idle]", getMode() == Scenario.IDLE ? ServerAccess.TextColor.GOLD : ServerAccess.TextColor.GRAY,
                    getMode() == Scenario.IDLE, "/stresstest mode idle", Scenario.IDLE.displayName(lang))
                .text(" ")
                .runBtn("[cluster]", getMode() == Scenario.CLUSTER ? ServerAccess.TextColor.GOLD : ServerAccess.TextColor.GRAY,
                    getMode() == Scenario.CLUSTER, "/stresstest mode cluster", Scenario.CLUSTER.displayName(lang))
                .text(" ")
                .runBtn("[mixed]", getMode() == Scenario.MIXED ? ServerAccess.TextColor.GOLD : ServerAccess.TextColor.GRAY,
                    getMode() == Scenario.MIXED, "/stresstest mode mixed", Scenario.MIXED.displayName(lang))
                .text(" ")
                .runBtn(en ? "[Default]" : "[恢复默认]", ServerAccess.TextColor.WHITE, false,
                    "/stresstest mode default", en ? "Follow config default_mode" : "恢复跟随配置默认场景")
                .build());

            // History / Compare / Name / Reload
            caller.sendSuccess(ServerAccess.ChatLine.builder()
                .text(en ? "§fReports: " : "§f报告工具: ")
                .runBtn(en ? "[Last]" : "[上次报告]", ServerAccess.TextColor.AQUA, false,
                    "/stresstest last", en ? "Summary of latest run" : "查看最近一次压测摘要")
                .text(" ")
                .runBtn(en ? "[History]" : "[历史列表]", ServerAccess.TextColor.AQUA, false,
                    "/stresstest history", en ? "List recent reports" : "列出历史压测报告")
                .text(" ")
                .suggestBtn(en ? "[Compare...]" : "[对比...]", ServerAccess.TextColor.YELLOW, false,
                    "/stresstest compare ", en ? "Compare two runs by ID" : "按运行编号对比两次测试")
                .text(" ")
                .suggestBtn(en ? "[Name...]" : "[命名...]", ServerAccess.TextColor.GRAY, false,
                    "/stresstest name ", en ? "Set name for next run" : "为下一次测试命名")
                .text(" ")
                .runBtn(en ? "[Reload]" : "[重载配置]", ServerAccess.TextColor.GRAY, false,
                    "/stresstest reload", en ? "Validate and reload stressbench.toml" : "校验并重载 stressbench.toml")
                .build());
        }
        return 1;
    }

    int showHelp(ServerAccess.Caller caller) {
        if (!checkAdmin(caller)) return 0;
        expirePendingIfNeeded(caller.server());
        StressBenchI18n.Lang lang = getLanguage();
        String modeSrc = isManualModeOverride()
            ? StressBenchI18n.t(lang, "mode.source.manual")
            : StressBenchI18n.t(lang, "mode.source.config");
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.header"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.menu"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.presets"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.preview"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.start"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.start_custom"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.mode"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.confirm"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.cancel"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.stop"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.history"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.misc"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "help.footer",
            getMode().displayName(lang), modeSrc, getStateLabel(lang), lang.code));
        return 1;
    }

    // ---- Planning, Preview, Presets, and Launch ----

    int previewDefault(ServerAccess.Caller caller, boolean forceConfigMode) {
        if (!checkAdmin(caller)) return 0;
        StressBenchConfig.ValidationResult res = validateAndLoadSnapshot(caller);
        if (!res.isValid()) return 0;
        StressBenchConfig snap = res.config().copy();
        Scenario sc = forceConfigMode ? Scenario.parse(snap.defaultMode) : getMode();
        boolean manual = !forceConfigMode && manualMode != null;
        RunPlan plan = new RunPlan(
            forceConfigMode ? "default:config" : "default", false, sc, manual,
            snap.defaultStartBots, snap.defaultStepBots, snap.defaultMaxBots,
            snap.defaultHoldSeconds, snap.defaultWarmupSeconds, snap.samplesPerTier,
            nextRunName, snap, res.contentHash(), snap.allowExceedMaxPlayers
        );
        return renderPreview(caller, plan);
    }

    int previewPreset(ServerAccess.Caller caller, Preset preset) {
        if (!checkAdmin(caller)) return 0;
        StressBenchConfig.ValidationResult res = validateAndLoadSnapshot(caller);
        if (!res.isValid()) return 0;
        StressBenchConfig snap = res.config().copy();
        int rounds = preset.fixedRounds > 0 ? preset.fixedRounds : snap.samplesPerTier;
        RunPlan plan = new RunPlan(
            "preset:" + preset.key, true, getMode(), manualMode != null,
            preset.startBots, preset.stepBots, preset.maxBots,
            preset.holdSec, preset.warmupSec, rounds,
            nextRunName, snap, res.contentHash(), snap.allowExceedMaxPlayers
        );
        return renderPreview(caller, plan);
    }

    int previewCustom(ServerAccess.Caller caller, int startBots, int stepBots, int maxBots, int holdSec, Integer warmupOrNull) {
        if (!checkAdmin(caller)) return 0;
        StressBenchConfig.ValidationResult res = validateAndLoadSnapshot(caller);
        if (!res.isValid()) return 0;
        StressBenchConfig snap = res.config().copy();
        int warmupSec = warmupOrNull != null ? warmupOrNull : snap.defaultWarmupSeconds;
        List<String> errs = StressBenchConfig.validateLadderParams(
            startBots, stepBots, maxBots, holdSec, warmupSec, snap.samplesPerTier, getLanguage()
        );
        if (!errs.isEmpty()) {
            for (String e : errs) caller.sendFailure("§c" + e);
            return 0;
        }
        RunPlan plan = new RunPlan(
            "custom", true, getMode(), manualMode != null,
            startBots, stepBots, maxBots, holdSec, warmupSec, snap.samplesPerTier,
            nextRunName, snap, res.contentHash(), snap.allowExceedMaxPlayers
        );
        return renderPreview(caller, plan);
    }

    private static String previewOwner(ServerAccess.Caller caller) {
        return caller.isConsole() ? "console" : "player:" + caller.uuid();
    }

    int startPreview(ServerAccess.Caller caller, String id) {
        if (!checkAdmin(caller) || !checkIdleAndNoPending(caller)) return 0;
        ServerAccess server = caller.server();
        String owner = previewOwner(caller);
        Preview preview = previews.get(owner);
        if (preview != null && preview.id().equals(id)) {
            previews.remove(owner);
            RunPlan plan = preview.plan();
            if (server.currentTimeMillis() < preview.expiresAt()
                    && nextRunName.equals(plan.runName())
                    && preview.remainingSlots() == Math.max(0, server.maxPlayers() - server.otherOnlineCount())) {
                var current = validateAndLoadSnapshot(caller);
                if (!current.isValid()) return 0;
                if (current.contentHash().equals(plan.configHash())) {
                    return submitPlan(caller, plan, "preset:heavy".equals(plan.ladderKind()));
                }
            }
        }
        caller.sendFailure(StressBenchI18n.t(getLanguage(), "err.preview_stale"));
        return 0;
    }

    private int renderPreview(ServerAccess.Caller caller, RunPlan plan) {
        ServerAccess server = caller.server();
        StressBenchI18n.Lang lang = getLanguage();
        boolean en = lang.isEnglish();

        ServerAccess.LiveSnapshot snap = captureLiveSnapshot(server);
        int otherOnline = snap.realPlayers() + snap.externalFakes();
        int maxPlayers = server.maxPlayers();
        int remainingSlots = Math.max(0, maxPlayers - otherOnline);
        long now = server.currentTimeMillis();
        previews.values().removeIf(p -> p.expiresAt() <= now);
        String id = UUID.randomUUID().toString();
        previews.put(previewOwner(caller), new Preview(id, plan, remainingSlots, now + 60_000L));
        String startCmd = "/stresstest start preview " + id;
        int exceed = plan.maxBots() - remainingSlots;

        String slotStatus;
        if (exceed <= 0) {
            slotStatus = StressBenchI18n.t(lang, "plan.preview.slots.ok");
        } else if (plan.configSnapshot().allowExceedMaxPlayers) {
            slotStatus = StressBenchI18n.t(lang, "plan.preview.slots.allowed");
        } else {
            slotStatus = StressBenchI18n.t(lang, "plan.preview.slots.exceed", exceed);
        }

        String mapRisk;
        if (plan.scenario().explores) {
            String dirty = detectDirtyWorldForExplore(server, plan.scenario(), plan.startBots(), plan.maxBots());
            if (dirty != null) {
                mapRisk = (en ? "§cDirty world detected (requires confirm): §e" : "§c检测到旧图（启动前需二次确认）: §e") + dirty;
            } else {
                mapRisk = en ? "§aFresh world (no prior marker or route regions detected)"
                             : "§a空白新图（未检测到旧压测标记或假人路径旧区块）";
            }
        } else {
            mapRisk = plan.scenario() == Scenario.IDLE
                ? (en ? "§aDispersed steady-state idle (loads dispersed chunks around origin)"
                      : "§a分散驻留稳态测试（会加载原点外围分散区块，无需旧图拦截）")
                : (en ? "§aClustered around spawn (minimal new chunk generation)"
                      : "§a出生点附近聚集驻留（新区块生成开销较低）");
        }

        String overloadDesc = (plan.isCustomLadder() && plan.configSnapshot().customPauseOnOverload)
            ? (en ? "Overload pauses walking & awaits confirm (timeout " + plan.configSnapshot().customConfirmTimeoutSeconds + "s)"
                  : "过载暂停步行并等待确认（超时 " + plan.configSnapshot().customConfirmTimeoutSeconds + "s）")
            : (en ? "Auto-stop after " + plan.configSnapshot().defaultAutoStopConsecutiveOverloads + " consecutive overloaded tiers"
                  : "连续 " + plan.configSnapshot().defaultAutoStopConsecutiveOverloads + " 档过载自动停止并出表");

        String modeSrc = plan.manualModeOverride()
            ? StressBenchI18n.t(lang, "mode.source.manual")
            : StressBenchI18n.t(lang, "mode.source.config");
        String displayName = (plan.runName() == null || plan.runName().isBlank())
            ? (en ? "(unnamed)" : "(未命名)") : plan.runName();

        caller.sendSuccessText(StressBenchI18n.t(lang, "plan.preview.header"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "plan.preview.title",
            plan.ladderKind(), plan.scenario().displayName(lang), modeSrc, displayName));
        caller.sendSuccessText(StressBenchI18n.t(lang, "plan.preview.ladder",
            plan.sequenceText(), plan.totalTiers(), plan.samplesPerTier(), plan.warmupSec(), plan.holdSec()));
        caller.sendSuccessText(StressBenchI18n.t(lang, "plan.preview.duration",
            StressBenchI18n.formatDuration(lang, plan.baseDurationSeconds())));
        caller.sendSuccessText(StressBenchI18n.t(lang, "plan.preview.slots",
            otherOnline, snap.realPlayers(), snap.externalFakes(), maxPlayers, remainingSlots, plan.maxBots(), slotStatus));
        caller.sendSuccessText(StressBenchI18n.t(lang, "plan.preview.map", mapRisk));
        caller.sendSuccessText(StressBenchI18n.t(lang, "plan.preview.save_impact"));
        caller.sendSuccessText(StressBenchI18n.t(lang, "plan.preview.overload", overloadDesc));

        if (!caller.isConsole()) {
            caller.sendSuccess(ServerAccess.ChatLine.builder()
                .runBtn(StressBenchI18n.t(lang, "btn.preview_run"), ServerAccess.TextColor.GREEN, true,
                    startCmd, en ? "Run this plan within 60 seconds" : "60 秒内启动本次预览的计划")
                .text("  ")
                .suggestBtn(StressBenchI18n.t(lang, "btn.edit_plan"), ServerAccess.TextColor.YELLOW, false,
                    String.format(Locale.ROOT, "/stresstest start %d %d %d %d %d",
                        plan.startBots(), plan.stepBots(), plan.maxBots(), plan.holdSec(), plan.warmupSec()),
                    en ? "Edit ladder parameters in chat" : "在聊天栏修改阶梯参数")
                .text("  ")
                .runBtn(StressBenchI18n.t(lang, "btn.back_menu"), ServerAccess.TextColor.GRAY, false,
                    "/stresstest", en ? "Return to main menu" : "返回主菜单")
                .build());
        } else {
            caller.sendSuccessText((en ? "To launch within 60 seconds, run: " : "确认无误后请在 60 秒内执行: ") + startCmd.substring(1));
        }
        caller.sendSuccessText(StressBenchI18n.t(lang, "plan.preview.footer"));
        return 1;
    }

    int startDefaultTest(ServerAccess.Caller caller) {
        return startDefaultTest(caller, false);
    }

    int startDefaultTest(ServerAccess.Caller caller, boolean forceConfigMode) {
        if (!checkAdmin(caller)) return 0;
        if (!checkIdleAndNoPending(caller)) return 0;
        StressBenchConfig.ValidationResult res = validateAndLoadSnapshot(caller);
        if (!res.isValid()) return 0;
        StressBenchConfig snap = res.config().copy();
        Scenario sc = forceConfigMode ? Scenario.parse(snap.defaultMode) : getMode();
        boolean manual = !forceConfigMode && manualMode != null;
        RunPlan plan = new RunPlan(
            forceConfigMode ? "default:config" : "default", false, sc, manual,
            snap.defaultStartBots, snap.defaultStepBots, snap.defaultMaxBots,
            snap.defaultHoldSeconds, snap.defaultWarmupSeconds, snap.samplesPerTier,
            nextRunName, snap, res.contentHash(), snap.allowExceedMaxPlayers
        );
        return submitPlan(caller, plan, false);
    }

    int startPreset(ServerAccess.Caller caller, Preset preset, String optionalName) {
        if (!checkAdmin(caller)) return 0;
        if (!checkIdleAndNoPending(caller)) return 0;
        StressBenchConfig.ValidationResult res = validateAndLoadSnapshot(caller);
        if (!res.isValid()) return 0;
        StressBenchConfig snap = res.config().copy();
        int rounds = preset.fixedRounds > 0 ? preset.fixedRounds : snap.samplesPerTier;
        String label = (optionalName != null && !optionalName.isBlank()) ? optionalName.trim() : nextRunName;
        RunPlan plan = new RunPlan(
            "preset:" + preset.key, true, getMode(), manualMode != null,
            preset.startBots, preset.stepBots, preset.maxBots,
            preset.holdSec, preset.warmupSec, rounds,
            label, snap, res.contentHash(), snap.allowExceedMaxPlayers
        );
        return submitPlan(caller, plan, preset.highRisk);
    }

    int startCustomTestOmittedWarmup(ServerAccess.Caller caller, int startBots, int stepBots, int maxBots, int holdSec) {
        return startCustomTestInternal(caller, startBots, stepBots, maxBots, holdSec, null);
    }

    int startCustomTest(ServerAccess.Caller caller, int startBots, int stepBots, int maxBots, int holdSec, int warmupSec) {
        return startCustomTestInternal(caller, startBots, stepBots, maxBots, holdSec, warmupSec);
    }

    private int startCustomTestInternal(
        ServerAccess.Caller caller, int startBots, int stepBots, int maxBots, int holdSec, Integer warmupOrNull
    ) {
        if (!checkAdmin(caller)) return 0;
        if (!checkIdleAndNoPending(caller)) return 0;
        StressBenchConfig.ValidationResult res = validateAndLoadSnapshot(caller);
        if (!res.isValid()) return 0;
        StressBenchConfig snap = res.config().copy();
        int warmupSec = warmupOrNull != null ? warmupOrNull : snap.defaultWarmupSeconds;
        List<String> errs = StressBenchConfig.validateLadderParams(
            startBots, stepBots, maxBots, holdSec, warmupSec, snap.samplesPerTier, getLanguage()
        );
        if (!errs.isEmpty()) {
            for (String e : errs) caller.sendFailure("§c" + e);
            return 0;
        }
        RunPlan plan = new RunPlan(
            "custom", true, getMode(), manualMode != null,
            startBots, stepBots, maxBots, holdSec, warmupSec, snap.samplesPerTier,
            nextRunName, snap, res.contentHash(), snap.allowExceedMaxPlayers
        );
        return submitPlan(caller, plan, false);
    }

    private boolean checkIdleAndNoPending(ServerAccess.Caller caller) {
        expirePendingIfNeeded(caller.server());
        StressBenchI18n.Lang lang = getLanguage();
        if (state != State.IDLE) {
            int totalTiers = activePlan != null ? activePlan.totalTiers() : 1;
            caller.sendFailure(StressBenchI18n.t(lang, "err.running",
                state.label(lang), currentTierIndex, totalTiers, currentTargetBots));
            return false;
        }
        if (pendingStart != null) {
            long rem = Math.max(0L, (pendingStart.expiresWallMs() - caller.server().currentTimeMillis()) / 1000L);
            caller.sendFailure(StressBenchI18n.t(lang, "err.pending_exists",
                pendingStart.token(), formatRisks(pendingStart.risks(), lang),
                pendingStart.plan().scenario().key,
                pendingStart.plan().startBots(), pendingStart.plan().maxBots(),
                pendingStart.initiatorName(), rem,
                pendingStart.token(), pendingStart.token()));
            return false;
        }
        return true;
    }

    private int submitPlan(ServerAccess.Caller caller, RunPlan plan, boolean isHeavyPreset) {
        previews.clear();
        ServerAccess server = caller.server();
        StressBenchI18n.Lang lang = getLanguage();
        List<String> errs = StressBenchConfig.validateLadderParams(
            plan.startBots(), plan.stepBots(), plan.maxBots(),
            plan.holdSec(), plan.warmupSec(), plan.samplesPerTier(), lang
        );
        if (!errs.isEmpty()) {
            for (String e : errs) caller.sendFailure("§c" + e);
            return 0;
        }

        EnumSet<PlanRisk> risks = EnumSet.noneOf(PlanRisk.class);
        if (isHeavyPreset) {
            risks.add(PlanRisk.HEAVY_PRESET);
        }

        // Check max-players remaining slot protection (excluding any StressBench bots, currently 0 when IDLE)
        int otherOnline = server.otherOnlineCount();
        int availableSlots = Math.max(0, server.maxPlayers() - otherOnline);
        if (plan.maxBots() > availableSlots && !plan.configSnapshot().allowExceedMaxPlayers) {
            risks.add(PlanRisk.EXCEED_SLOTS);
        }

        String dirtyReason = null;
        if (plan.scenario().explores) {
            dirtyReason = detectDirtyWorldForExplore(server, plan.scenario(), plan.startBots(), plan.maxBots());
            if (dirtyReason != null) {
                risks.add(PlanRisk.DIRTY_WORLD);
            }
        }

        if (!risks.isEmpty()) {
            String token = "p" + (++tokenSeq);
            this.pendingStart = new PendingStart(
                token, plan, risks, dirtyReason,
                caller.name(), caller.uuid(), caller.isConsole(),
                server.currentTimeMillis() + PENDING_CONFIRM_TIMEOUT_MS
            );
            sendPendingConfirmationPrompt(caller, this.pendingStart, otherOnline, availableSlots);
            return 1;
        }

        return launchPlan(caller, plan, false, null);
    }

    private void sendPendingConfirmationPrompt(
        ServerAccess.Caller caller, PendingStart pending, int otherOnline, int availableSlots
    ) {
        ServerAccess server = caller.server();
        StressBenchI18n.Lang lang = getLanguage();
        boolean en = lang.isEnglish();
        RunPlan plan = pending.plan();

        List<ServerAccess.ChatLine> lines = new ArrayList<>();
        if (pending.risks().contains(PlanRisk.DIRTY_WORLD)) {
            lines.add(ServerAccess.ChatLine.text(en
                ? "§c§l================ [WARNING: World Is Not Fresh!] ================"
                : "§c§l================ [强烈警告：未清空地图！] ================"));
        }
        lines.add(ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "confirm.header", pending.token())));
        lines.add(ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "confirm.risks", formatRisks(pending.risks(), lang))));
        lines.add(ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "plan.preview.ladder",
            plan.sequenceText(), plan.totalTiers(), plan.samplesPerTier(), plan.warmupSec(), plan.holdSec())));
        lines.add(ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "plan.preview.duration",
            StressBenchI18n.formatDuration(lang, plan.baseDurationSeconds()))));

        if (pending.risks().contains(PlanRisk.DIRTY_WORLD)) {
            lines.add(ServerAccess.ChatLine.text((en ? "§cDirty world details: §e" : "§c检测到当前世界不是空白新图：§e") + pending.dirtyReason()));
            lines.add(ServerAccess.ChatLine.text(en
                ? "§fRunning " + plan.scenario().key + " on existing chunks lowers terrain generation load; use a fresh test world."
                : "§f在已有区块上跑 §b" + plan.scenario().key + "§f，地形生成负担可能减轻，成绩偏乐观，建议换空白新图。"));
        }
        if (pending.risks().contains(PlanRisk.EXCEED_SLOTS)) {
            lines.add(ServerAccess.ChatLine.text(String.format(Locale.ROOT, en
                ? "§cSlot protection: planned max %d bots exceeds remaining %d slots (max-players=%d, other online=%d). Dedicated test servers must confirm explicitly with 'overlimit'."
                : "§c名额保护警告：计划最高 %d 假人超过当前剩余名额 %d（max-players=%d，已有其他在线 %d 人）。专用测试服如需超额压测，须由管理员显式确认 overlimit。",
                plan.maxBots(), availableSlots, server.maxPlayers(), otherOnline)));
        }
        if (pending.risks().contains(PlanRisk.HEAVY_PRESET)) {
            lines.add(ServerAccess.ChatLine.text(en
                ? "§cHigh-load preset (heavy): up to " + plan.maxBots() + " bots. Must be confirmed explicitly with 'heavy'."
                : "§c高负载预设 (heavy)：最高将加载至 " + plan.maxBots() + " 假人，须由管理员显式确认 heavy。"));
        }

        lines.add(ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "confirm.initiator",
            pending.initiatorName(), PENDING_CONFIRM_TIMEOUT_MS / 1000L)));
        String confirmCmd = pending.requiredConfirmCommand();
        String cancelCmd = "/stresstest cancel " + pending.token();
        lines.add(ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "confirm.console_cmd", confirmCmd, cancelCmd)));

        for (ServerAccess.ChatLine l : lines) {
            sendToAdmins(server, caller.uuid(), l);
        }

        // Send clickable buttons ONLY to the initiator (if in-game player with OP >= 2);
        // other subscribed admins only get status link so they don't accidentally click without reviewing.
        if (!caller.isConsole()) {
            ServerAccess.ChatLine btnRow = ServerAccess.ChatLine.builder()
                .text("§6[")
                .text(en ? "Actions" : "快捷确认")
                .text("] ")
                .runBtn(StressBenchI18n.t(lang, "btn.cancel_plan"), ServerAccess.TextColor.GREEN, true,
                    cancelCmd, en ? "Cancel this pending start" : "取消本次待确认启动")
                .text("  ")
                .runBtn(pending.isHighRisk()
                        ? StressBenchI18n.t(lang, "btn.confirm_high_risk", pending.token())
                        : StressBenchI18n.t(lang, "btn.confirm_start", pending.token()),
                    ServerAccess.TextColor.RED, true,
                    confirmCmd, en ? "Confirm all listed risks and start plan #" + pending.token()
                                   : "确认上述全部风险并启动计划 #" + pending.token())
                .build();
            caller.sendSuccess(btnRow);
        }
    }

    int confirmContinue(ServerAccess.Caller caller) {
        return confirmCommand(caller, null, Set.of());
    }

    int confirmCommand(ServerAccess.Caller caller, String suppliedToken, Set<String> flags) {
        if (!checkAdmin(caller)) return 0;
        ServerAccess server = caller.server();
        expirePendingIfNeeded(server);
        StressBenchI18n.Lang lang = getLanguage();

        // Case 1: Confirming a PendingStart
        if (state == State.IDLE && pendingStart != null) {
            PendingStart p = pendingStart;
            if (server.currentTimeMillis() >= p.expiresWallMs()) {
                pendingStart = null;
                caller.sendFailure(StressBenchI18n.t(lang, "err.expired", p.token()));
                return 0;
            }
            if (suppliedToken != null && !suppliedToken.isBlank() && !suppliedToken.equalsIgnoreCase(p.token())) {
                caller.sendFailure(StressBenchI18n.t(lang, "err.token_mismatch", suppliedToken, p.token()));
                return 0;
            }
            // Different admin must pass explicit token so bare /stresstest confirm never activates another admin's plan!
            if (!p.isInitiator(caller) && (suppliedToken == null || suppliedToken.isBlank())) {
                caller.sendFailure(StressBenchI18n.t(lang, "err.other_admin_bare",
                    p.token(), p.initiatorName(), p.plan().scenario().key,
                    p.plan().startBots(), p.plan().maxBots(), "confirm", p.token()));
                return 0;
            }
            // High-risk anti-bypass check: heavy & overlimit MUST be explicitly acknowledged!
            List<String> missingRiskFlags = new ArrayList<>();
            if (p.risks().contains(PlanRisk.HEAVY_PRESET) && !flags.contains("heavy")) {
                missingRiskFlags.add(PlanRisk.HEAVY_PRESET.label(lang));
            }
            if (p.risks().contains(PlanRisk.EXCEED_SLOTS) && !flags.contains("overlimit")) {
                missingRiskFlags.add(PlanRisk.EXCEED_SLOTS.label(lang));
            }
            if (!missingRiskFlags.isEmpty()) {
                caller.sendFailure(StressBenchI18n.t(lang, "err.high_risk_bypass",
                    p.token(), String.join(lang.isEnglish() ? ", " : "、", missingRiskFlags),
                    p.requiredConfirmCommand()));
                return 0;
            }

            // Verify config/stressbench.toml did NOT change on disk while awaiting confirmation!
            Path cfgPath = StressBenchConfig.resolveConfigPath(server.serverDirectory());
            StressBenchConfig.ValidationResult currentCfg = StressBenchConfig.loadOrCreateValidated(cfgPath);
            if (!currentCfg.isValid() || !currentCfg.contentHash().equals(p.plan().configHash())) {
                pendingStart = null;
                caller.sendFailure(StressBenchI18n.t(lang, "err.config_changed_pending", p.token()));
                if (!currentCfg.isValid()) {
                    for (var issue : currentCfg.issues()) caller.sendFailure(issue.format(lang));
                }
                return 0;
            }

            pendingStart = null;
            boolean allowOver = p.plan().allowOverlimit() || p.risks().contains(PlanRisk.EXCEED_SLOTS);
            int available = Math.max(0, server.maxPlayers() - server.otherOnlineCount());
            if (!allowOver && p.plan().maxBots() > available) {
                caller.sendFailure(StressBenchI18n.t(lang, "err.slots_changed", p.plan().maxBots(), available));
                return 0;
            }
            RunPlan confirmedPlan = p.plan().withAllowOverlimit(allowOver);
            sendToAdmins(server, caller.uuid(), ServerAccess.ChatLine.text(
                StressBenchI18n.t(lang, "confirm.accepted", caller.name(), p.token(),
                    confirmedPlan.scenario().key, confirmedPlan.startBots(), confirmedPlan.maxBots())));
            return launchPlan(caller, confirmedPlan, p.risks().contains(PlanRisk.DIRTY_WORLD), p.dirtyReason());
        }

        // Case 2: Continuing from WAITING_CONFIRM (overload pause)
        if (state == State.WAITING_CONFIRM) {
            if (suppliedToken != null && !suppliedToken.isBlank() && !suppliedToken.equalsIgnoreCase(activePauseToken)) {
                caller.sendFailure(StressBenchI18n.t(lang, "err.token_mismatch", suppliedToken, activePauseToken));
                return 0;
            }
            boolean isInitiator = activeInitiatorConsole
                ? caller.isConsole()
                : (!caller.isConsole() && activeInitiatorUuid != null && activeInitiatorUuid.equals(caller.uuid()));
            if (!isInitiator && (suppliedToken == null || suppliedToken.isBlank())) {
                caller.sendFailure(StressBenchI18n.t(lang, "err.other_admin_bare",
                    activePauseToken, activeInitiatorName, activePlan.scenario().key,
                    activePlan.startBots(), activePlan.maxBots(), "continue", activePauseToken));
                return 0;
            }

            int nextBots = Math.min(activePlan.maxBots(), currentTargetBots + activePlan.stepBots());
            if (!checkSlotsBeforePlacement(server, nextBots)) {
                return 1; // Halted safely with report due to slot protection
            }

            cumulativePauseSec += Math.max(0.0, (server.currentTimeMillis() - phaseStartMs) / 1000.0);
            activePauseToken = null;
            currentTierIndex++;
            sampleRound = 1;
            currentTargetBots = nextBots;
            sendToAdmins(server, caller.uuid(), ServerAccess.ChatLine.text(String.format(Locale.ROOT,
                lang.isEnglish()
                    ? "§a[StressBench] Confirmed! Advancing to tier #%d/%d: §e%d bots§f..."
                    : "§a[StressBench] 已确认继续压测！§f即将进入第 §b%d/%d §f档：§e%d 假人§f（请注意观察服务器负载）...",
                currentTierIndex, activePlan.totalTiers(), currentTargetBots)));
            beginRound(server);
            return 1;
        }

        caller.sendFailure(StressBenchI18n.t(lang, "err.no_pending"));
        return 0;
    }

    int cancelCommand(ServerAccess.Caller caller) {
        return cancelCommand(caller, null);
    }

    int cancelCommand(ServerAccess.Caller caller, String suppliedToken) {
        if (!checkAdmin(caller)) return 0;
        ServerAccess server = caller.server();
        expirePendingIfNeeded(server);
        StressBenchI18n.Lang lang = getLanguage();

        if (state == State.IDLE && pendingStart != null) {
            PendingStart p = pendingStart;
            if (suppliedToken != null && !suppliedToken.isBlank() && !suppliedToken.equalsIgnoreCase(p.token())) {
                caller.sendFailure(StressBenchI18n.t(lang, "err.token_mismatch", suppliedToken, p.token()));
                return 0;
            }
            if (!p.isInitiator(caller) && (suppliedToken == null || suppliedToken.isBlank())) {
                caller.sendFailure(StressBenchI18n.t(lang, "err.other_admin_bare",
                    p.token(), p.initiatorName(), p.plan().scenario().key,
                    p.plan().startBots(), p.plan().maxBots(), "cancel", p.token()));
                return 0;
            }
            pendingStart = null;
            // Maintain compatibility keyword for smoke_test.ps1 Case 3 while also showing full details
            if (p.risks().contains(PlanRisk.DIRTY_WORLD) && !lang.isEnglish()) {
                sendToAdmins(server, caller.uuid(), ServerAccess.ChatLine.text(
                    "§a[StressBench] 已取消在旧图上启动 " + p.plan().scenario().key
                        + "（计划 #" + p.token() + "，未请求区块，未写入地图标记）。建议换新图再测。"));
            } else {
                sendToAdmins(server, caller.uuid(), ServerAccess.ChatLine.text(
                    StressBenchI18n.t(lang, "confirm.cancelled", p.token(), p.plan().scenario().key,
                        p.plan().startBots(), p.plan().maxBots())));
            }
            return 1;
        }

        if (state == State.WAITING_CONFIRM) {
            if (suppliedToken != null && !suppliedToken.isBlank() && !suppliedToken.equalsIgnoreCase(activePauseToken)) {
                caller.sendFailure(StressBenchI18n.t(lang, "err.token_mismatch", suppliedToken, activePauseToken));
                return 0;
            }
            cumulativePauseSec += Math.max(0.0, (server.currentTimeMillis() - phaseStartMs) / 1000.0);
            finishAndReport(server, StopKind.CONFIRM_CANCELLED, State.WAITING_CONFIRM,
                StressBenchI18n.t(lang, "stop.confirm_cancelled"));
            return 1;
        }

        if (state != State.IDLE) {
            // Issue 7: cancel/no MUST NOT stop active PREPARING / WARMUP / HOLD sampling!
            caller.sendFailure(StressBenchI18n.t(lang, "err.no_confirm_active", state.label(lang)));
            return 0;
        }

        caller.sendFailure(StressBenchI18n.t(lang, "err.no_pending"));
        return 0;
    }

    int noCommand(ServerAccess.Caller caller) {
        return cancelCommand(caller, null);
    }

    int noCommand(ServerAccess.Caller caller, String suppliedToken) {
        return cancelCommand(caller, suppliedToken);
    }

    int stopTest(ServerAccess.Caller caller, String unusedLegacyReason) {
        if (!checkAdmin(caller)) return 0;
        ServerAccess server = caller.server();
        expirePendingIfNeeded(server);
        StressBenchI18n.Lang lang = getLanguage();

        if (state == State.IDLE) {
            if (pendingStart != null) {
                PendingStart p = pendingStart;
                pendingStart = null;
                sendToAdmins(server, caller.uuid(), ServerAccess.ChatLine.text(
                    StressBenchI18n.t(lang, "confirm.cancelled", p.token(), p.plan().scenario().key,
                        p.plan().startBots(), p.plan().maxBots())));
                return 1;
            }
            int removed = server.killAllBots();
            caller.sendSuccessText(lang.isEnglish()
                ? "§e[StressBench] No benchmark is running. Cleaned up residual bots: " + removed
                : "§e[StressBench] 当前没有运行中的压测。已清理残留假人: " + removed);
            return 1;
        }

        State stopStage = state;
        if (state == State.WAITING_CONFIRM) {
            cumulativePauseSec += Math.max(0.0, (server.currentTimeMillis() - phaseStartMs) / 1000.0);
            finishAndReport(server, StopKind.CONFIRM_CANCELLED, stopStage,
                StressBenchI18n.t(lang, "stop.confirm_cancelled"));
            return 1;
        }
        if (state == State.HOLD && window.count() > 0) {
            TierMetrics partial = buildCurrentTierMetrics(server, false);
            completedTiers.add(partial);
            broadcastTierSummary(server, partial, true);
        }
        finishAndReport(server, StopKind.MANUAL_STOP, stopStage,
            StressBenchI18n.t(lang, "stop.manual", stopStage.label(lang)));
        return 1;
    }

    int cleanupCommand(ServerAccess.Caller caller) {
        if (!checkAdmin(caller)) return 0;
        StressBenchI18n.Lang lang = getLanguage();
        if (state != State.IDLE) {
            caller.sendFailure(StressBenchI18n.t(lang, "err.cleanup_busy"));
            return 0;
        }
        int removed = caller.server().killAllBots();
        caller.sendSuccessText(lang.isEnglish()
            ? "§a[StressBench] Cleaned up owned stress bots: " + removed
            : "§a[StressBench] 已清理压测假人数量: " + removed);
        return 1;
    }

    private int launchPlan(ServerAccess.Caller caller, RunPlan plan, boolean dirtyConfirmed, String confirmedDirtyReason) {
        ServerAccess server = caller.server();
        StressBenchI18n.Lang lang = getLanguage();
        boolean en = lang.isEnglish();

        server.killAllBots();
        if (server.trackedBotCount() > 0) {
            caller.sendFailure(en ? "§c[StressBench] Previous bot cleanup incomplete; aborting start."
                                  : "§c[StressBench] 上次假人清理未完成，停止启动。");
            return 0;
        }

        // Determine map status text WITHOUT writing dirty marker yet (Issue 5: only write when first chunk ticket is requested!)
        if (plan.scenario().explores) {
            if (dirtyConfirmed) {
                currentRunMapStatusCode = "DIRTY_CONFIRMED";
                currentRunMapStatusText = en
                    ? "Dirty world confirmed (" + plan.scenario().key + " results may be optimistic; " + confirmedDirtyReason + ")"
                    : "⚠ 旧图强制跑图（" + plan.scenario().key + " 成绩可能偏乐观，" + confirmedDirtyReason + "）";
            } else {
                currentRunMapStatusCode = "FRESH";
                currentRunMapStatusText = en
                    ? "Fresh world (no prior marker or route regions detected)"
                    : "空白新图（未检测到旧压测标记或假人路径旧区块）";
            }
        } else if (plan.scenario() == Scenario.IDLE) {
            currentRunMapStatusCode = "STEADY_IDLE";
            currentRunMapStatusText = en ? "Steady-state dispersed idle" : "稳态定居测试（分散驻留）";
        } else {
            currentRunMapStatusCode = "STEADY_CLUSTER";
            currentRunMapStatusText = en ? "Clustered idle near spawn" : "聚集驻留测试（出生点附近）";
        }

        this.activePlan = plan;
        this.activePauseToken = null;
        this.activeInitiatorName = caller.name();
        this.activeInitiatorUuid = caller.uuid();
        this.activeInitiatorConsole = caller.isConsole();
        this.currentRunWorldTouched = false;
        this.nextRunName = ""; // Consume pending run name for this run only

        float rate = server.targetTickRate();
        this.runTickRateStart = rate;
        this.runTickRateMin = rate;
        this.runTickRateMax = rate;

        this.alerts = new AlertMonitor(server.isModLoaded("betterguard"), server.isModLoaded("neoessentials"));
        this.alerts.attach();

        this.completedTiers.clear();
        this.preparations.clear();
        this.cumulativePrepSec = 0.0;
        this.cumulativePauseSec = 0.0;
        this.consecutiveOverloadTiers = 0;
        this.currentTierIndex = 1;
        this.sampleRound = 1;
        this.currentTargetBots = plan.startBots();

        String ladderLabel = plan.isCustomLadder()
            ? (plan.ladderKind().startsWith("preset:") ? plan.ladderKind() : (en ? "Custom Ladder" : "自定义阶梯"))
            : (en ? "Default Ladder(config/stressbench.toml)" : "默认阶梯(config/stressbench.toml)");
        String nameTag = (plan.runName() != null && !plan.runName().isBlank()) ? (" [" + plan.runName() + "]") : "";

        sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(String.format(Locale.ROOT, en
            ? "§6[StressBench] §aBenchmark started!%s §7[%s] §fScenario: §b%s §f| Ladder: §e%d -> %d (step %d, %d tiers) §f| %d round(s)/tier, warmup %ds + hold %ds"
            : "§6[StressBench] §a压测开始！%s §7[%s] §f模式: §b%s §f| 阶梯: §e%d → %d (步进 %d，共 %d 档) §f| 每档 %d 轮，每轮预热 %ds + 采样 %ds",
            nameTag, ladderLabel, plan.scenario().displayName(lang),
            plan.startBots(), plan.maxBots(), plan.stepBots(), plan.totalTiers(),
            plan.samplesPerTier(), plan.warmupSec(), plan.holdSec())));

        // Brief, non-spammy 1-line public notice for ordinary non-OP players (no buttons, no paths, no numbers)
        notifyPublicPlayers(server, StressBenchI18n.t(lang, "public.started"));

        beginRound(server);
        return 1;
    }

    private boolean checkSlotsBeforePlacement(ServerAccess server, int nextTargetBots) {
        if (activePlan == null || activePlan.allowOverlimit()) return true;
        int otherOnline = server.otherOnlineCount();
        int maxPlayers = server.maxPlayers();
        int availableSlots = Math.max(0, maxPlayers - otherOnline);
        if (nextTargetBots > availableSlots) {
            StressBenchI18n.Lang lang = getLanguage();
            finishAndReport(server, StopKind.SLOT_LIMIT_PROTECTED, state,
                StressBenchI18n.t(lang, "stop.slot_protected", nextTargetBots, availableSlots, maxPlayers, otherOnline));
            return false;
        }
        return true;
    }

    // ---- Status & Progress ----

    int printStatus(ServerAccess.Caller caller) {
        if (!checkAdmin(caller)) return 0;
        ServerAccess server = caller.server();
        expirePendingIfNeeded(server);
        StressBenchI18n.Lang lang = getLanguage();
        boolean en = lang.isEnglish();

        ServerAccess.LiveSnapshot snap = captureLiveSnapshot(server);
        float rate = server.targetTickRate();
        LiveTickTracker.Snapshot perf = liveTicks.snapshot(server.nanoTime(), rate);
        String tpsStr = Double.isFinite(perf.tps()) ? String.format(Locale.ROOT, "%.2f", perf.tps()) : "NA";
        String msptStr = Double.isFinite(perf.avgMspt()) ? String.format(Locale.ROOT, "%.2fms", perf.avgMspt()) : "NA";
        String rateNote = Math.abs(rate - 20.0f) > 0.05f ? (en ? " [non-default]" : " [非默认20]") : "";
        String extNote = snap.externalFakes() > 0 ? (en ? (" + " + snap.externalFakes() + " ext fakes") : (" + " + snap.externalFakes() + "其他假人")) : "";

        if (state == State.IDLE) {
            if (pendingStart != null) {
                long rem = Math.max(0L, (pendingStart.expiresWallMs() - server.currentTimeMillis()) / 1000L);
                caller.sendSuccessText(StressBenchI18n.t(lang, "status.pending",
                    pendingStart.token(), formatRisks(pendingStart.risks(), lang),
                    pendingStart.plan().scenario().displayName(lang),
                    pendingStart.plan().startBots(), pendingStart.plan().maxBots(),
                    pendingStart.initiatorName(), rem));
                caller.sendSuccessText(StressBenchI18n.t(lang, "status.pending.ops",
                    pendingStart.requiredConfirmCommand(), "/stresstest cancel " + pendingStart.token()));
            } else {
                String modeSrc = isManualModeOverride()
                    ? StressBenchI18n.t(lang, "mode.source.manual")
                    : StressBenchI18n.t(lang, "mode.source.config");
                String label = (nextRunName == null || nextRunName.isBlank()) ? (en ? "(unnamed)" : "(未命名)") : nextRunName;
                caller.sendSuccessText(StressBenchI18n.t(lang, "status.idle", getMode().displayName(lang), modeSrc, label));
            }
        } else if (state == State.PREPARING) {
            double prepElapsed = (server.nanoTime() - preparationStart) / 1e9;
            caller.sendSuccessText(StressBenchI18n.t(lang, "status.preparing",
                snap.activeBots(), currentTargetBots, currentTierIndex, activePlan.totalTiers(),
                sampleRound, activePlan.samplesPerTier(), placement != null ? placement.pending() : 0, prepElapsed));
            long etaSec = estimateRemainingBaseSeconds(server);
            caller.sendSuccessText(StressBenchI18n.t(lang, "status.eta",
                StressBenchI18n.formatDuration(lang, etaSec), cumulativePrepSec + prepElapsed, cumulativePauseSec));
        } else if (state == State.WAITING_CONFIRM) {
            long elapsedSec = (server.currentTimeMillis() - phaseStartMs) / 1000L;
            int timeout = activePlan.configSnapshot().customConfirmTimeoutSeconds;
            String timeoutInfo = timeout > 0
                ? (en ? (Math.max(0L, timeout - elapsedSec) + "s left / " + timeout + "s")
                      : ("已等 " + elapsedSec + "s，剩余 " + Math.max(0L, timeout - elapsedSec) + "s 后自动停"))
                : (en ? (elapsedSec + "s elapsed, no auto-timeout") : ("已等 " + elapsedSec + "s，不自动超时"));
            caller.sendSuccessText(StressBenchI18n.t(lang, "status.waiting",
                currentTierIndex, activePlan.totalTiers(), snap.activeBots(), activePauseToken, timeoutInfo));
            long etaSec = estimateRemainingBaseSeconds(server);
            caller.sendSuccessText(StressBenchI18n.t(lang, "status.eta",
                StressBenchI18n.formatDuration(lang, etaSec), cumulativePrepSec, cumulativePauseSec + elapsedSec));
        } else {
            long elapsedSec = (server.currentTimeMillis() - phaseStartMs) / 1000L;
            int totalPhaseSec = (state == State.WARMUP) ? activePlan.warmupSec() : activePlan.holdSec();
            caller.sendSuccessText(StressBenchI18n.t(lang, "status.running",
                currentTierIndex, activePlan.totalTiers(), sampleRound, activePlan.samplesPerTier(),
                currentTargetBots, snap.activeBots(), state.label(lang), elapsedSec, totalPhaseSec, activePlan.scenario().key));
            long etaSec = estimateRemainingBaseSeconds(server);
            caller.sendSuccessText(StressBenchI18n.t(lang, "status.eta",
                StressBenchI18n.formatDuration(lang, etaSec), cumulativePrepSec, cumulativePauseSec));
        }

        caller.sendSuccessText(StressBenchI18n.t(lang, "status.perf",
            perf.windowSeconds(), tpsStr, perf.windowSeconds(), msptStr, rate, rateNote,
            snap.activeBots(), snap.realPlayers(), extNote));
        caller.sendSuccessText(StressBenchI18n.t(lang, "status.world",
            snap.chunksTotal(), snap.chunksOverworld(), snap.chunksOther(),
            snap.entitiesTotal(), snap.monsters(), snap.mobs(), snap.items()));
        caller.sendSuccessText(StressBenchI18n.t(lang, "status.mem",
            snap.heapUsedMB(), snap.heapMaxMB(), (snap.heapUsedMB() * 100.0 / Math.max(1L, snap.heapMaxMB())),
            snap.procCpuPct(), snap.sysCpuPct()));
        return 1;
    }

    private long estimateRemainingBaseSeconds(ServerAccess server) {
        if (activePlan == null || state == State.IDLE) return 0L;
        int totalTiers = activePlan.totalTiers();
        int roundsPerTier = activePlan.samplesPerTier();
        int roundDur = activePlan.warmupSec() + activePlan.holdSec();
        long futureTiersSec = (long) Math.max(0, totalTiers - currentTierIndex) * roundsPerTier * roundDur;
        long futureRoundsCurrentTier = (long) Math.max(0, roundsPerTier - sampleRound) * roundDur;
        long currentPhaseRem = 0L;
        if (state == State.PREPARING) {
            currentPhaseRem = roundDur;
        } else if (state == State.WARMUP) {
            long elapsed = (server.currentTimeMillis() - phaseStartMs) / 1000L;
            currentPhaseRem = Math.max(0L, activePlan.warmupSec() - elapsed) + activePlan.holdSec();
        } else if (state == State.HOLD) {
            long elapsed = (long) Math.floor(window.seconds());
            currentPhaseRem = Math.max(0L, activePlan.holdSec() - elapsed);
        } else if (state == State.WAITING_CONFIRM) {
            futureRoundsCurrentTier = 0L;
            currentPhaseRem = 0L;
        }
        return futureTiersSec + futureRoundsCurrentTier + currentPhaseRem;
    }

    // ---- Tick Loop ----

    void onServerStopping(ServerAccess server) {
        previews.clear();
        if (state != State.IDLE) {
            State stopStage = state;
            server.logInfo("[StressBench] Server stopping; finishing active benchmark and flushing reports...");
            if (state == State.HOLD && window.count() > 0) {
                completedTiers.add(buildCurrentTierMetrics(server, false));
            }
            finishAndReport(server, StopKind.SERVER_STOPPING, stopStage,
                StressBenchI18n.t(getLanguage(), "stop.server_stopping", stopStage.label(getLanguage())));
        } else {
            server.killAllBots();
        }
        awaitPendingIo(15_000L);
        stopCpuSampler();
    }

    void onTickPre(ServerAccess server) {
        tickStartNano = server.nanoTime();
    }

    void onTickPost(ServerAccess server) {
        long nowNano = server.nanoTime();
        long nowWallMs = server.currentTimeMillis();
        double tickMs = (tickStartNano > 0L) ? ((nowNano - tickStartNano) / 1_000_000.0) : 0.0;
        liveTicks.record(nowNano, tickMs);

        if (state == State.IDLE) {
            expirePendingIfNeeded(server);
            return;
        }

        // Track target tick rate changes across the active run
        float rate = server.targetTickRate();
        if (rate < runTickRateMin) runTickRateMin = rate;
        if (rate > runTickRateMax) runTickRateMax = rate;

        server.tickBots(server.tickCount(), state == State.WAITING_CONFIRM || state == State.PREPARING);

        if (nowWallMs - lastActionBarWallMs >= 2000L) {
            lastActionBarWallMs = nowWallMs;
            sendActionBarProgress(server, nowWallMs, nowNano);
        }

        long phaseElapsedMs = nowWallMs - phaseStartMs;
        StressBenchConfig runCfg = activePlan.configSnapshot();
        StressBenchI18n.Lang lang = getLanguage();

        // Issue 2 FIX: Run independent 5s emergency guard during WAITING_CONFIRM too, even when timeout == 0!
        boolean emergency = guard.record(nowNano, tickMs);

        if (state == State.WAITING_CONFIRM) {
            if (emergency) {
                cumulativePauseSec += Math.max(0.0, phaseElapsedMs / 1000.0);
                finishAndReport(server, StopKind.EMERGENCY_GUARD, State.WAITING_CONFIRM,
                    StressBenchI18n.t(lang, "stop.emergency", State.WAITING_CONFIRM.label(lang)));
                return;
            }
            if (runCfg.customConfirmTimeoutSeconds > 0
                && phaseElapsedMs >= runCfg.customConfirmTimeoutSeconds * 1000L) {
                cumulativePauseSec += Math.max(0.0, phaseElapsedMs / 1000.0);
                finishAndReport(server, StopKind.CONFIRM_TIMEOUT, State.WAITING_CONFIRM,
                    StressBenchI18n.t(lang, "stop.confirm_timeout", runCfg.customConfirmTimeoutSeconds));
            }
            return;
        }

        if (state != State.HOLD && emergency) {
            finishAndReport(server, StopKind.EMERGENCY_GUARD, state,
                StressBenchI18n.t(lang, "stop.emergency", state.label(lang)));
            return;
        }
        if (state == State.PREPARING) {
            advancePlacement(server);
            return;
        }
        if (state == State.WARMUP) {
            if (phaseElapsedMs >= activePlan.warmupSec() * 1000L) {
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
            boolean complete = window.seconds() >= activePlan.holdSec();
            if (complete || emergency) {
                TierMetrics metrics = buildCurrentTierMetrics(server, complete);
                completedTiers.add(metrics);
                broadcastTierSummary(server, metrics, !complete);
                if (emergency || metrics.emergencyOverload) {
                    finishAndReport(server, StopKind.EMERGENCY_GUARD, State.HOLD,
                        StressBenchI18n.t(lang, "stop.emergency", State.HOLD.label(lang)));
                    return;
                }
                if (metrics.trial.minimumBots() != currentTargetBots) {
                    finishAndReport(server, StopKind.POPULATION_SHORTFALL, State.HOLD,
                        StressBenchI18n.t(lang, "stop.population_shortfall", currentTargetBots, metrics.trial.minimumBots()));
                    return;
                }

                boolean isOverloaded = metrics.grade == TierMetrics.Grade.OVERLOADED || metrics.severeOverload;
                if (!isOverloaded && sampleRound < activePlan.samplesPerTier()) {
                    sampleRound++;
                    beginRound(server);
                    return;
                }
                if (currentTargetBots >= activePlan.maxBots()) {
                    if (sampleRound < activePlan.samplesPerTier()) {
                        finishAndReport(server, StopKind.LAST_TIER_OVERLOADED, State.HOLD,
                            StressBenchI18n.t(lang, "stop.last_tier_overloaded"));
                    } else {
                        finishAndReport(server, StopKind.COMPLETED, State.HOLD,
                            StressBenchI18n.t(lang, "stop.completed", activePlan.startBots(), activePlan.maxBots()));
                    }
                    return;
                }

                if (activePlan.isCustomLadder() && runCfg.customPauseOnOverload) {
                    if (isOverloaded) {
                        enterWaitingConfirm(server, metrics);
                        return;
                    }
                    consecutiveOverloadTiers = 0;
                    int nextBots = Math.min(activePlan.maxBots(), currentTargetBots + activePlan.stepBots());
                    if (!checkSlotsBeforePlacement(server, nextBots)) return;
                    currentTierIndex++;
                    sampleRound = 1;
                    currentTargetBots = nextBots;
                    beginRound(server);
                    return;
                }

                if (isOverloaded) consecutiveOverloadTiers++;
                else consecutiveOverloadTiers = 0;
                if (consecutiveOverloadTiers >= runCfg.defaultAutoStopConsecutiveOverloads) {
                    finishAndReport(server, StopKind.AUTO_OVERLOAD_STOP, State.HOLD,
                        StressBenchI18n.t(lang, "stop.auto_overload", consecutiveOverloadTiers, metrics.activeBots));
                    return;
                }

                int nextBots = Math.min(activePlan.maxBots(), currentTargetBots + activePlan.stepBots());
                if (!checkSlotsBeforePlacement(server, nextBots)) return;
                currentTierIndex++;
                sampleRound = 1;
                currentTargetBots = nextBots;
                beginRound(server);
            }
        }
    }

    private void enterWaitingConfirm(ServerAccess server, TierMetrics metrics) {
        state = State.WAITING_CONFIRM;
        activePauseToken = "w" + (++tokenSeq);
        server.pauseBots();
        phaseStartMs = server.currentTimeMillis();
        // Issue 2 FIX: Start an independent 5-second emergency LoadGuard window for the pause phase!
        guard.reset(server.nanoTime());

        StressBenchConfig runCfg = activePlan.configSnapshot();
        StressBenchI18n.Lang lang = getLanguage();
        boolean en = lang.isEnglish();
        int nextBots = Math.min(activePlan.maxBots(), currentTargetBots + activePlan.stepBots());
        int retainedBots = captureLiveSnapshot(server).activeBots();

        sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "pause.header", activePauseToken)));
        sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "pause.metrics",
            currentTierIndex, activePlan.totalTiers(), metrics.activeBots,
            metrics.tpsAvg, metrics.msptAvg, metrics.msptP95, metrics.msptMax, metrics.heapPeakPct)));
        sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "pause.retained",
            retainedBots, nextBots)));
        if (runCfg.customConfirmTimeoutSeconds > 0) {
            sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(
                StressBenchI18n.t(lang, "pause.timeout", runCfg.customConfirmTimeoutSeconds)));
        } else {
            sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "pause.no_timeout")));
        }

        server.logInfo(StressBenchI18n.t(lang, "pause.console_hint", activePauseToken, nextBots));

        // Issue 2 FIX: Prioritize "[■ 停止并清理]" FIRST (leftmost, primary), then "[▶ 继续下一档]"!
        ServerAccess.ChatLine btnRow = ServerAccess.ChatLine.builder()
            .text(en ? "§fAction: " : "§f请选择操作: ")
            .runBtn(StressBenchI18n.t(lang, "btn.stop_cleanup"), ServerAccess.TextColor.RED, true,
                "/stresstest stop", en ? "Recommended: stop test, remove bots, export report" : "推荐：立即停止、清理假人并出表")
            .text("   ")
            .runBtn(StressBenchI18n.t(lang, "btn.continue_next", nextBots), ServerAccess.TextColor.GREEN, false,
                "/stresstest continue " + activePauseToken,
                en ? "Click to continue to " + nextBots + " bots" : "点击继续压测到 " + nextBots + " 假人")
            .build();
        sendInteractiveToAuthorizedAdmins(server, activeInitiatorUuid, btnRow);
        sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(StressBenchI18n.t(lang, "pause.footer")));
    }

    private void beginRound(ServerAccess server) {
        lastActionBarWallMs = 0L;
        alerts.begin(server.trackedBotNames());
        if (sampleRound > 1) {
            beginWarmup(server, 0);
            return;
        }
        state = State.PREPARING;
        server.pauseBots();
        phaseStartMs = server.currentTimeMillis();
        preparationStart = server.nanoTime();
        longestStep = 0;
        guard.reset(preparationStart);
        StressBenchConfig runCfg = activePlan.configSnapshot();
        placement = new PlacementQueue(
            server.trackedBotCount(),
            currentTargetBots,
            runCfg.preloadConcurrency,
            runCfg.preloadTimeoutSeconds * 1_000_000_000L,
            id -> server.requestBotSlot(id, activePlan.scenario(), name -> alerts.track(name),
                () -> onFirstChunkTicketRequested(server))
        );
        StressBenchI18n.Lang lang = getLanguage();
        sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(lang.isEnglish()
            ? "§e[StressBench] Preparing bots: target " + currentTargetBots + ", preload concurrency " + runCfg.preloadConcurrency + " (/stresstest stop to cancel)."
            : "§e[StressBench] 正在准备假人，目标 " + currentTargetBots + "，区块并发上限 " + runCfg.preloadConcurrency + "，可用 /stresstest stop 取消。"));
    }

    // Issue 5 FIX: Only mark world dirty once a chunk ticket is ACTUALLY requested!
    private void onFirstChunkTicketRequested(ServerAccess server) {
        if (currentRunWorldTouched) return;
        currentRunWorldTouched = true;
        sessionWorldTouched = true;
        markWorldDirtyFile(server, activePlan.scenario().key, activePlan.maxBots());
    }

    private void advancePlacement(ServerAccess server) {
        if (!checkSlotsBeforePlacement(server, currentTargetBots)) return;
        long started = server.nanoTime();
        boolean done;
        try {
            done = placement.tick(started);
        } catch (Exception | LinkageError e) {
            longestStep = Math.max(longestStep, server.nanoTime() - started);
            server.logWarn("[StressBench] Bot preparation failed", e);
            String detail = e instanceof IllegalStateException ? e.getMessage() : "check server log";
            finishAndReport(server, StopKind.PLACEMENT_FAILED, State.PREPARING,
                StressBenchI18n.t(getLanguage(), "stop.placement_failed", detail));
            return;
        }
        longestStep = Math.max(longestStep, server.nanoTime() - started);
        if (!done) return;
        if (captureLiveSnapshot(server).activeBots() != currentTargetBots) {
            finishAndReport(server, StopKind.POPULATION_SHORTFALL, State.PREPARING,
                StressBenchI18n.t(getLanguage(), "stop.prep_offline"));
            return;
        }
        int added = placement.placed();
        finishPlacement(server, true);
        beginWarmup(server, added);
    }

    private void finishPlacement(ServerAccess server, boolean complete) {
        if (placement == null) return;
        double seconds = (server.nanoTime() - preparationStart) / 1e9;
        cumulativePrepSec += Math.max(0.0, seconds);
        var stats = new PlacementQueue.Stats(currentTargetBots, placement.placed(), seconds, longestStep / 1e6, complete);
        preparations.add(stats);
        try {
            placement.close();
        } catch (RuntimeException e) {
            server.logError("[StressBench] 释放临时区块票失败", e);
        }
        placement = null;
        if (getLanguage().isEnglish()) {
            server.logInfo(String.format(Locale.ROOT,
                "[StressBench] Preparation %s, added %d, elapsed %.2fs, longest step %.2f ms",
                complete ? "completed" : "aborted", stats.added(), seconds, stats.longestStepMs()));
        } else {
            server.logInfo(String.format(Locale.ROOT,
                "[StressBench] 准备%s，新增 %d，耗时 %.2f 秒，最长单次处理 %.2f ms",
                complete ? "完成" : "中止", stats.added(), seconds, stats.longestStepMs()));
        }
    }

    private void beginWarmup(ServerAccess server, int spawned) {
        state = State.WARMUP;
        guard.reset(server.nanoTime());
        if (captureLiveSnapshot(server).activeBots() != currentTargetBots) {
            finishAndReport(server, StopKind.POPULATION_SHORTFALL, State.WARMUP,
                StressBenchI18n.t(getLanguage(), "stop.population_shortfall", currentTargetBots, captureLiveSnapshot(server).activeBots()));
            return;
        }
        phaseStartMs = server.currentTimeMillis();
        StressBenchI18n.Lang lang = getLanguage();
        sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(String.format(Locale.ROOT,
            lang.isEnglish()
                ? "§e[StressBench] §fTier §b%d/%d §fround %d/%d, target §a%d §fbots (+%d added), starting §e%ds §fwarmup..."
                : "§e[StressBench] §f进入第 §b%d/%d §f档第 %d/%d 轮，目标 §a%d §f假人 (本次新增 %d)，开始 §e%d秒 §f预热...",
            currentTierIndex, activePlan.totalTiers(), sampleRound, activePlan.samplesPerTier(),
            currentTargetBots, spawned, activePlan.warmupSec())));
    }

    private void beginTierHold(ServerAccess server) {
        state = State.HOLD;
        phaseStartMs = server.currentTimeMillis();
        lastSampleWallMs = 0L;

        sampleCount = 0;
        sumChunksTotal = sumChunksOverworld = sumChunksOther = 0;
        sumEntities = sumMonsters = sumMobs = sumItems = 0;
        sumHeapUsedMB = peakHeapUsedMB = 0;
        sumProcCpu = peakProcCpu = sumSysCpu = peakSysCpu = 0;

        long[] gc = readGcTotals();
        tierStartGcCount = gc[0];
        tierStartGcTimeMs = gc[1];

        ServerAccess.LiveSnapshot initSnap = captureLiveSnapshot(server);
        tierStartChunks = initSnap.chunksTotal();
        minimumBots = initSnap.activeBots();
        externalPeak = initSnap.externalFakes();
        realPeak = initSnap.realPlayers();
        server.beginBotSample();
        warmupAlerts = alerts.startHold();

        StressBenchI18n.Lang lang = getLanguage();
        sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(String.format(Locale.ROOT,
            lang.isEnglish()
                ? "§a[StressBench] §fTier %d/%d (%d bots) warmup done, starting §b%ds §fsampling..."
                : "§a[StressBench] §f第 %d/%d 档 (%d 假人) 预热完成，开始 §b%d秒 §f正式采样...",
            currentTierIndex, activePlan.totalTiers(), initSnap.activeBots(), activePlan.holdSec())));
        long started = server.nanoTime();
        guard.reset(started);
        window.reset(started);
    }

    private void recordSecondSample(ServerAccess server) {
        ServerAccess.LiveSnapshot snap = captureLiveSnapshot(server);
        sampleCount++;
        sumChunksTotal += snap.chunksTotal();
        sumChunksOverworld += snap.chunksOverworld();
        sumChunksOther += snap.chunksOther();
        minimumBots = Math.min(minimumBots, snap.activeBots());
        externalPeak = Math.max(externalPeak, snap.externalFakes());
        realPeak = Math.max(realPeak, snap.realPlayers());
        sumEntities += snap.entitiesTotal();
        sumMonsters += snap.monsters();
        sumMobs += snap.mobs();
        sumItems += snap.items();
        sumHeapUsedMB += snap.heapUsedMB();
        if (snap.heapUsedMB() > peakHeapUsedMB) peakHeapUsedMB = snap.heapUsedMB();
        if (snap.procCpuPct() >= 0) {
            sumProcCpu += snap.procCpuPct();
            if (snap.procCpuPct() > peakProcCpu) peakProcCpu = snap.procCpuPct();
        }
        if (snap.sysCpuPct() >= 0) {
            sumSysCpu += snap.sysCpuPct();
            if (snap.sysCpuPct() > peakSysCpu) peakSysCpu = snap.sysCpuPct();
        }
    }

    private TierMetrics buildCurrentTierMetrics(ServerAccess server, boolean complete) {
        double durationSec = Math.max(1e-9, window.seconds());
        int ticks = window.count();
        double tpsAvg = ticks / durationSec;
        double[] msArr = window.durations();
        ServerAccess.LiveSnapshot endSnap = captureLiveSnapshot(server);
        minimumBots = Math.min(minimumBots, endSnap.activeBots());
        externalPeak = Math.max(externalPeak, endSnap.externalFakes());
        realPeak = Math.max(realPeak, endSnap.realPlayers());
        var counts = alerts.end();
        ServerAccess.BotMotionSummary motion = server.measureBotMotion();
        Trial trial = new Trial(sampleRound, complete, minimumBots, motion.walkers(), motion.moved(),
            motion.walkers() == 0 ? Double.NaN : motion.totalDistance() / motion.walkers(),
            counts.flyEvents(), counts.flyBots(), counts.afkBots(), externalPeak, window.gaps(), warmupAlerts, alerts.afkSeen());
        if (sampleCount == 0) recordSecondSample(server);
        int sc = Math.max(1, sampleCount);
        long[] gcEnd = readGcTotals();
        return new TierMetrics(
            activePlan.configSnapshot(), currentTierIndex, currentTargetBots, endSnap.activeBots(), realPeak,
            activePlan.scenario().key, durationSec, ticks, tpsAvg, window.minimumTps(), msArr, trial,
            (int) (sumChunksTotal / sc), (int) (sumChunksOverworld / sc), (int) (sumChunksOther / sc),
            endSnap.chunksTotal() - tierStartChunks,
            (int) (sumEntities / sc), (int) (sumMonsters / sc), (int) (sumMobs / sc), (int) (sumItems / sc),
            sumHeapUsedMB / sc, peakHeapUsedMB, endSnap.heapMaxMB(),
            Math.max(0L, gcEnd[0] - tierStartGcCount), Math.max(0L, gcEnd[1] - tierStartGcTimeMs),
            sumProcCpu / sc, peakProcCpu, sumSysCpu / sc, peakSysCpu
        );
    }

    private void finishAndReport(ServerAccess server, StopKind stopKind, State stopStage, String reason) {
        if (state == State.IDLE) return; // Idempotent guard: never emit duplicate reports!
        finishPlacement(server, false);
        state = State.IDLE;
        activePauseToken = null;
        if (alerts != null) {
            alerts.close();
            alerts = null;
        }
        int removed = server.killAllBots();

        // Capture an immutable snapshot on the server thread before offloading report writing to ioExecutor
        RunPlan planSnapshot = activePlan;
        StressBenchConfig cfgSnapshot = planSnapshot.configSnapshot().copy();
        cfgSnapshot.samplesPerTier = planSnapshot.samplesPerTier();
        StressBenchI18n.Lang lang = getLanguage();
        List<TierMetrics> tiersSnapshot = List.copyOf(completedTiers);
        List<PlacementQueue.Stats> prepsSnapshot = List.copyOf(preparations);
        UUID initiatorUuidSnapshot = activeInitiatorUuid;
        Path serverDir = server.serverDirectory();

        TierMetrics.RunMetadata meta = new TierMetrics.RunMetadata(
            planSnapshot.runName(),
            TierMetrics.MOD_VERSION,
            "1.21.1",
            "NeoForge",
            server.loaderVersion(),
            server.bedsheetVersion(),
            cfgSnapshot.modpackId != null ? cfgSnapshot.modpackId : "",
            server.loadedModCount(),
            planSnapshot.scenario().key,
            planSnapshot.scenario().displayName(lang),
            planSnapshot.manualModeOverride(),
            planSnapshot.isCustomLadder(),
            planSnapshot.ladderKind(),
            planSnapshot.startBots(),
            planSnapshot.stepBots(),
            planSnapshot.maxBots(),
            planSnapshot.holdSec(),
            planSnapshot.warmupSec(),
            server.viewDistance(),
            server.simulationDistance(),
            runTickRateStart,
            runTickRateMin,
            runTickRateMax,
            server.maxPlayers(),
            planSnapshot.allowOverlimit(),
            stopKind.name(),
            stopStage.name(),
            reason,
            currentRunMapStatusCode,
            currentRunMapStatusText,
            lang
        );

        activePlan = null;

        // Public 1-line finish notification for ordinary players
        notifyPublicPlayers(server, StressBenchI18n.t(lang, "public.finished"));

        // Offload CSV + Markdown + JSON Sidecar + HTML rendering off the server main thread
        submitIoTask(() -> {
            try {
                TierMetrics.ReportPaths paths = TierMetrics.writeReports(
                    serverDir, cfgSnapshot, meta, tiersSnapshot, prepsSnapshot
                );
                if (!cachedRunIds.contains(paths.runId)) {
                    cachedRunIds.add(0, paths.runId);
                }
                Runnable notify = () -> emitCompletionSummary(server, initiatorUuidSnapshot, lang, reason, removed, paths, tiersSnapshot);
                if (stopKind == StopKind.SERVER_STOPPING || syncIoMode) {
                    notify.run();
                } else {
                    server.executeOnMainThread(notify);
                }
            } catch (Exception e) {
                server.logError("[StressBench] 写入报告失败", e);
                Runnable errNotify = () -> sendToAdmins(server, initiatorUuidSnapshot, ServerAccess.ChatLine.text(
                    lang.isEnglish()
                        ? "§c[StressBench] Test stopped, but failed to write reports: " + e.getMessage()
                        : "§c[StressBench] 压测已停止，但写入报告文件失败: " + e.getMessage()));
                if (stopKind == StopKind.SERVER_STOPPING || syncIoMode) {
                    errNotify.run();
                } else {
                    server.executeOnMainThread(errNotify);
                }
            }
        });
    }

    private void emitCompletionSummary(
        ServerAccess server, UUID initiatorUuid, StressBenchI18n.Lang lang,
        String reason, int removed, TierMetrics.ReportPaths paths, List<TierMetrics> tiersSnapshot
    ) {
        boolean en = lang.isEnglish();
        TierMetrics.Verdict v = paths.verdict;
        sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
            en ? "§6================ StressBench Benchmark Finished ================"
               : "§6================ StressBench 压测完成 ================"));
        sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
            en ? "§fStop Reason: §e" + reason + " §7(cleaned up " + removed + " bot(s))"
               : "§f结束原因: §e" + reason + " §7(已清理 " + removed + " 个假人)"));
        sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
            en ? "§aQualified Optimal (This Run): §l" + v.optimalBotText(lang) + " §7(" + v.optimalCaveat(lang) + ")"
               : "§a本次达标(流畅最高档): §l" + v.optimalBotText(lang) + " §7(" + v.optimalCaveat(lang) + ")"));
        sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
            en ? "§eQualified Acceptable (This Run): §l" + v.maxBotText(lang) + " §7(" + v.acceptableCaveat(lang) + ")"
               : "§e本次达标(可用最高档): §l" + v.maxBotText(lang) + " §7(" + v.acceptableCaveat(lang) + ")"));
        sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
            en ? "§bRepeat-Verified (>=3x,>=30s): §fOptimal " + v.verifiedOptimalText(lang) + " / Acceptable " + v.verifiedAcceptableText(lang)
               : "§b已重复验证(>=3轮且>=30s): §f流畅 " + v.verifiedOptimalText(lang) + " / 可用 " + v.verifiedAcceptableText(lang)));
        if (tiersSnapshot.stream().anyMatch(t -> t.trial.contaminated() || t.realPlayers > 0 || t.trial.moved() < t.trial.walkers())) {
            sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
                en ? "§eSome samples recorded interference; review behavior table and retest."
                   : "§e部分采样存在干扰，请查看报告中的行为记录并复测。"));
        }
        sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
            (en ? "§fSummary: §b" : "§f结果说明: §b") + v.bottleneckSummary));
        sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
            (en ? "§fHTML Report (Offline): §7reports/" : "§f离线可视化报告(HTML): §7reports/") + paths.htmlPath.getFileName()));
        sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
            (en ? "§fMarkdown Report: §7reports/" : "§f报告文件(Markdown): §7reports/") + paths.mdPath.getFileName()));
        sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
            (en ? "§fCSV Data (55 cols): §7reports/" : "§f表格数据(Excel CSV): §7reports/") + paths.csvPath.getFileName()));
        sendToAdmins(server, initiatorUuid, ServerAccess.ChatLine.text(
            "§6======================================================"));
    }

    // ---- History, Last, and Compare (Async Off-Main-Thread I/O) ----

    int lastReportCommand(ServerAccess.Caller caller) {
        if (!checkAdmin(caller)) return 0;
        ServerAccess server = caller.server();
        StressBenchI18n.Lang lang = getLanguage();
        Path reportsDir = server.serverDirectory().resolve("reports");
        submitIoTask(() -> {
            List<ReportHistory.RunRecord> recent = ReportHistory.listRecent(reportsDir, 2);
            Runnable reply = () -> {
                if (recent.isEmpty()) {
                    caller.sendSuccessText(StressBenchI18n.t(lang, "history.empty"));
                    return;
                }
                ReportHistory.RunRecord latest = recent.get(0);
                boolean en = lang.isEnglish();
                caller.sendSuccessText(en ? "§6========== Latest StressBench Report =========="
                                          : "§6========== 最近一次 StressBench 报告 ==========");
                caller.sendSuccessText(String.format(Locale.ROOT, en
                    ? "§fRun: §b%s §7| Time: %s | Mode: §e%s §7| Ladder: %s->%s"
                    : "§f运行: §b%s §7| 时间: %s | 场景: §e%s §7| 阶梯: %s→%s",
                    latest.displayTitle(), safe(latest.generatedAt(), lang), safe(latest.scenario(), lang),
                    safe(latest.startBots(), lang), safe(latest.maxBots(), lang)));
                caller.sendSuccessText((en ? "§fStop Reason: §e" : "§f结束原因: §e") + safe(latest.stopReason(), lang));
                caller.sendSuccessText(String.format(Locale.ROOT, en
                    ? "§7Settings: VD=%s SD=%s Preload=%s | Rounds recorded: %d"
                    : "§7配置: 视距=%s 模拟=%s 并发=%s | 已录轮次: %d",
                    safe(latest.viewDistance(), lang), safe(latest.simDistance(), lang), safe(latest.preloadConcurrency(), lang), latest.rounds().size()));
                for (var r : latest.rounds()) {
                    caller.sendSuccessText(String.format(Locale.ROOT, en
                        ? "§7  Tier %d, round %d/%d (%d bots): %s | TPS %.2f (min5s %s) | P95 %.2fms | Max %.2fms"
                        : "§7  第 %d 档，第 %d/%d 轮 (%d人): %s | TPS %.2f (低5s %s) | P95 %.2fms | 最长 %.2fms",
                        r.tierIndex(), r.round(), r.plannedRounds(), r.targetBots(), r.localizedGrade(lang),
                        r.tpsAvg(), TierMetrics.number(r.tpsMin5s()), r.msptP95(), r.msptMax()));
                }
                caller.sendSuccessText((en ? "§7Files: " : "§7文件: ") + "reports/stress_report_" + latest.runId() + ".md"
                        + (latest.hasHtml() ? (" | stress_report_" + latest.runId() + ".html") : "")
                        + " | stress_results_" + latest.runId() + ".csv");
                if (!caller.isConsole() && recent.size() >= 2) {
                    String prevId = recent.get(1).runId();
                    caller.sendSuccess(ServerAccess.ChatLine.builder()
                        .runBtn(en ? "[Compare with Previous]" : "[与上一次对比]", ServerAccess.TextColor.AQUA, true,
                            "/stresstest compare " + prevId + " " + latest.runId(),
                            en ? "Compare " + prevId + " vs " + latest.runId() : "对比 " + prevId + " 与 " + latest.runId())
                        .text("  ")
                        .runBtn(en ? "[History]" : "[历史列表]", ServerAccess.TextColor.YELLOW, false,
                            "/stresstest history", en ? "View history" : "查看历史列表")
                        .build());
                }
                caller.sendSuccessText("§6================================================");
            };
            if (syncIoMode) reply.run(); else server.executeOnMainThread(reply);
        });
        return 1;
    }

    int historyCommand(ServerAccess.Caller caller, int limit) {
        if (!checkAdmin(caller)) return 0;
        ServerAccess server = caller.server();
        StressBenchI18n.Lang lang = getLanguage();
        Path reportsDir = server.serverDirectory().resolve("reports");
        int capped = Math.max(1, Math.min(30, limit));
        submitIoTask(() -> {
            List<ReportHistory.RunRecord> list = ReportHistory.listRecent(reportsDir, capped);
            cachedRunIds.clear();
            for (var r : list) cachedRunIds.add(r.runId());
            Runnable reply = () -> {
                if (list.isEmpty()) {
                    caller.sendSuccessText(StressBenchI18n.t(lang, "history.empty"));
                    return;
                }
                boolean en = lang.isEnglish();
                caller.sendSuccessText(en
                    ? "§6========== StressBench Report History (Newest First) =========="
                    : "§6========== StressBench 历史压测记录（按时间倒序） ==========");
                String latestId = list.get(0).runId();
                for (int i = 0; i < list.size(); i++) {
                    ReportHistory.RunRecord r = list.get(i);
                    String line = String.format(Locale.ROOT,
                        "§e%d. §b%s §7| %s | %s->%s | %d rd(s) | %s",
                        i + 1, r.displayTitle(), safe(r.scenario(), lang),
                        safe(r.startBots(), lang), safe(r.maxBots(), lang), r.rounds().size(), safe(r.stopReason(), lang));
                    if (!caller.isConsole() && i > 0) {
                        caller.sendSuccess(ServerAccess.ChatLine.builder()
                            .text(line + " ")
                            .runBtn(en ? "[Compare->Latest]" : "[对比最近]", ServerAccess.TextColor.AQUA, false,
                                "/stresstest compare " + r.runId() + " " + latestId,
                                en ? "Compare " + r.runId() + " vs " + latestId : "以本项为基准对比 " + latestId)
                            .build());
                    } else {
                        caller.sendSuccessText(line);
                    }
                }
                caller.sendSuccessText(en
                    ? "§7Compare any two: /stresstest compare <baseId> <candidateId>"
                    : "§7对比任意两次: /stresstest compare <基准ID> <对比ID>");
            };
            if (syncIoMode) reply.run(); else server.executeOnMainThread(reply);
        });
        return 1;
    }

    int compareCommand(ServerAccess.Caller caller, String baseRaw, String candRaw) {
        if (!checkAdmin(caller)) return 0;
        ServerAccess server = caller.server();
        StressBenchI18n.Lang lang = getLanguage();
        Path reportsDir = server.serverDirectory().resolve("reports");

        // Validate user-supplied IDs upfront so traversal attempts fail immediately with return 0
        if (baseRaw != null && ReportHistory.sanitizeRunId(baseRaw) == null) {
            caller.sendFailure(StressBenchI18n.t(lang, "history.invalid_id", baseRaw));
            return 0;
        }
        if (candRaw != null && ReportHistory.sanitizeRunId(candRaw) == null) {
            caller.sendFailure(StressBenchI18n.t(lang, "history.invalid_id", candRaw));
            return 0;
        }

        submitIoTask(() -> {
            String baseId = baseRaw != null ? ReportHistory.sanitizeRunId(baseRaw) : null;
            String candId = candRaw != null ? ReportHistory.sanitizeRunId(candRaw) : null;
            List<String> ids = ReportHistory.listRunIds(reportsDir);
            if (baseId == null && candId == null) {
                if (ids.size() < 2) {
                    Runnable r = () -> caller.sendFailure(StressBenchI18n.t(lang, "history.need_two"));
                    if (syncIoMode) r.run(); else server.executeOnMainThread(r);
                    return;
                }
                candId = ids.get(0);
                baseId = ids.get(1);
            } else if (candId == null) {
                if (ids.isEmpty()) {
                    Runnable r = () -> caller.sendFailure(StressBenchI18n.t(lang, "history.empty"));
                    if (syncIoMode) r.run(); else server.executeOnMainThread(r);
                    return;
                }
                candId = ids.get(0);
            }

            ReportHistory.RunRecord base = ReportHistory.loadRun(reportsDir, baseId);
            if (base == null) {
                String missing = baseId;
                Runnable r = () -> caller.sendFailure(StressBenchI18n.t(lang, "history.not_found", missing));
                if (syncIoMode) r.run(); else server.executeOnMainThread(r);
                return;
            }
            ReportHistory.RunRecord cand = ReportHistory.loadRun(reportsDir, candId);
            if (cand == null) {
                String missing = candId;
                Runnable r = () -> caller.sendFailure(StressBenchI18n.t(lang, "history.not_found", missing));
                if (syncIoMode) r.run(); else server.executeOnMainThread(r);
                return;
            }

            ReportHistory.ComparisonResult result = ReportHistory.compare(base, cand, lang);
            List<String> lines = ReportHistory.formatComparisonLines(result, lang);
            Runnable reply = () -> {
                for (String line : lines) caller.sendSuccessText(line);
            };
            if (syncIoMode) reply.run(); else server.executeOnMainThread(reply);
        });
        return 1;
    }

    // ---- Audience Isolation (Issue 8) ----

    private boolean isAuthorizedRecipient(ServerAccess.OnlineRecipient player, UUID initiatorUuid) {
        if (!player.hasAdminPermission()) return false;
        if (mutedAdmins.contains(player.uuid())) return false;
        return (initiatorUuid != null && initiatorUuid.equals(player.uuid()))
            || subscribedAdmins.contains(player.uuid());
    }

    private void sendToAdmins(ServerAccess server, UUID initiatorUuid, ServerAccess.ChatLine line) {
        server.logInfo(line.plainText());
        for (ServerAccess.OnlineRecipient p : server.onlineRealPlayers()) {
            if (isAuthorizedRecipient(p, initiatorUuid)) {
                p.sendChat(line);
            }
        }
    }

    private void sendInteractiveToAuthorizedAdmins(ServerAccess server, UUID initiatorUuid, ServerAccess.ChatLine line) {
        for (ServerAccess.OnlineRecipient p : server.onlineRealPlayers()) {
            if (isAuthorizedRecipient(p, initiatorUuid)) {
                p.sendChat(line);
            }
        }
    }

    private void notifyPublicPlayers(ServerAccess server, String msg) {
        ServerAccess.ChatLine line = ServerAccess.ChatLine.text(msg);
        for (ServerAccess.OnlineRecipient p : server.onlineRealPlayers()) {
            if (!isAuthorizedRecipient(p, activeInitiatorUuid)) {
                p.sendChat(line);
            }
        }
    }

    private void sendActionBarProgress(ServerAccess server, long nowWallMs, long nowNano) {
        // Issue 8 FIX: Send action bar ONLY to initiator (if OP >= 2 & unmuted) and subscribed OP >= 2 admins!
        List<ServerAccess.OnlineRecipient> targets = new ArrayList<>();
        for (ServerAccess.OnlineRecipient p : server.onlineRealPlayers()) {
            if (isAuthorizedRecipient(p, activeInitiatorUuid)) {
                targets.add(p);
            }
        }
        if (targets.isEmpty()) return;

        long elapsedSec = (nowWallMs - phaseStartMs) / 1000L;
        ServerAccess.LiveSnapshot snap = captureLiveSnapshot(server);
        StressBenchI18n.Lang lang = getLanguage();
        boolean en = lang.isEnglish();
        String bar;
        if (state == State.PREPARING) {
            bar = String.format(Locale.ROOT, en
                ? "§ePreparing %d/%d (T%d/%d) | Pending chunks %d | %ds"
                : "§e准备假人 %d/%d (档%d/%d) | 等待区块 %d | 已用 %ds",
                snap.activeBots(), currentTargetBots, currentTierIndex, activePlan.totalTiers(),
                placement != null ? placement.pending() : 0, elapsedSec);
        } else if (state == State.WAITING_CONFIRM) {
            int timeout = activePlan.configSnapshot().customConfirmTimeoutSeconds;
            String suf = timeout > 0
                ? String.format(Locale.ROOT, en ? " (%ds left)" : " (剩%ds自动停)", Math.max(0L, timeout - elapsedSec))
                : (en ? " (5s guard active)" : " (5s熔断生效中)");
            bar = String.format(Locale.ROOT, en
                ? "§c[OVERLOAD PAUSED] §e%d bots retained! /stresstest stop (rec.) or continue %s%s"
                : "§c[过载暂停] §e保留%d假人！/stresstest stop(推荐) 或 continue %s%s",
                snap.activeBots(), activePauseToken, suf);
        } else {
            int totalSec = (state == State.WARMUP) ? activePlan.warmupSec() : activePlan.holdSec();
            LiveTickTracker.Snapshot perf = liveTicks.snapshot(nowNano, server.targetTickRate());
            String tps = Double.isFinite(perf.tps()) ? String.format(Locale.ROOT, "%.1f", perf.tps()) : "NA";
            String mspt = Double.isFinite(perf.avgMspt()) ? String.format(Locale.ROOT, "%.1fms", perf.avgMspt()) : "NA";
            bar = String.format(Locale.ROOT, en
                ? "§6[T%d/%d R%d/%d] §a%db §7(%s %d/%ds) | TPS:§e%s §fMSPT:§e%s §fHeap:§b%.0f%%"
                : "§6[档%d/%d 轮%d/%d] §a%d人 §7(%s %d/%ds) | TPS:§e%s §fMSPT:§e%s §f堆:§b%.0f%%",
                currentTierIndex, activePlan.totalTiers(), sampleRound, activePlan.samplesPerTier(),
                snap.activeBots(), state.label(lang), elapsedSec, totalSec,
                tps, mspt, (snap.heapUsedMB() * 100.0 / Math.max(1L, snap.heapMaxMB())));
        }
        for (ServerAccess.OnlineRecipient p : targets) {
            p.sendActionBar(bar);
        }
    }

    private void broadcastTierSummary(ServerAccess server, TierMetrics t, boolean partial) {
        StressBenchI18n.Lang lang = getLanguage();
        boolean en = lang.isEnglish();
        String color = partial ? "§e" : switch (t.grade) {
            case OPTIMAL -> t.isSevereSpike() || t.isWindowTpsDrop() ? "§e" : "§a";
            case ACCEPTABLE -> "§e";
            case OVERLOADED -> "§c";
        };
        // Issue 7 FIX: Never label a truncated round as "完成" or "流畅"!
        String statusWord = partial
            ? (en ? "Incomplete" : "采样未完成")
            : (en ? "Done" : "完成");
        String riskTag = t.isSevereSpike()
            ? (en ? " [Spike Risk]" : " [⚠尖峰风险]")
            : (t.isWindowTpsDrop() ? (en ? " [5s TPS Dip]" : " [⚠5s掉速]") : "");
        String gradeLabel = partial
            ? (en ? "Incomplete (Unrated)" : "采样未完成(不计入)")
            : (t.grade.localized(lang) + riskTag);

        String tag = String.format(Locale.ROOT, en ? " Rd %d/%d%s" : " 第%d/%d轮%s",
            t.trial.round(), activePlan.samplesPerTier(),
            partial ? (en ? " (Truncated)" : "(提前截断)") : "");

        sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(String.format(Locale.ROOT, en
            ? "§6[Tier #%d %s%s] §f%d bots -> %s%s §7| §fTPS: %.2f(min5s %s) | MSPT avg/P95/max: %.1f/%.1f/%.1fms(gap %sms) | Chunks:%d(%+d) | Entities:%d | Heap:%dMB(%.0f%%) | GC:%d/%dms | CPU:%.0f%%"
            : "§6[档位 #%d %s%s] §f%d假人 -> %s%s §7| §fTPS: %.2f(低%s) | MSPT均/P95/峰: %.1f/%.1f/%.1fms(Tick间隔含等待 %s ms) | 区块:%d(%+d) | 实体:%d | 堆峰:%dMB(%.0f%%) | GC:%d次/%dms | CPU:%.0f%%",
            t.tierIndex, statusWord, tag, t.activeBots, color, gradeLabel,
            t.tpsAvg, TierMetrics.number(t.tpsMin5s),
            t.msptAvg, t.msptP95, t.msptMax, TierMetrics.number(t.gapMeanMs),
            t.chunksTotalAvg, t.chunksDelta, t.entitiesTotalAvg,
            t.heapUsedPeakMB, t.heapPeakPct, t.gcCount, t.gcTimeMs, t.procCpuAvgPct)));

        if (t.trial.contaminated() || t.trial.moved() < t.trial.walkers()
            || t.trial.minimumBots() < t.targetBots || t.realPlayers > 0) {
            sendToAdmins(server, activeInitiatorUuid, ServerAccess.ChatLine.text(
                (en ? "§e[StressBench] Sample notes: " : "§e[StressBench] 采样提醒 ")
                    + t.trial.issues(t.targetBots, t.realPlayers, lang)));
        }
    }

    // ---- Dirty World Detection (Read-Only) ----

    private String detectDirtyWorldForExplore(ServerAccess server, Scenario sc, int startBots, int maxBots) {
        Path worldRoot = server.worldRoot();
        Path marker = worldRoot.resolve(DIRTY_MARKER_FILE);
        boolean markerExists = Files.exists(marker);
        String markerSummary = null;
        if (markerExists) {
            try {
                List<String> lines = Files.readAllLines(marker, StandardCharsets.UTF_8);
                if (!lines.isEmpty()) markerSummary = lines.get(0).trim();
            } catch (IOException ignored) {}
        }

        Path regionDir = worldRoot.resolve("region");
        int existingBotRegions = 0, checkedBotRegions = 0, totalMcaFiles = 0;
        if (Files.isDirectory(regionDir)) {
            try (Stream<Path> s = Files.list(regionDir)) {
                totalMcaFiles = (int) s.filter(p -> {
                    String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!name.endsWith(".mca")) return false;
                    try { return Files.size(p) > 0L; } catch (IOException e) { return false; }
                }).count();
            } catch (IOException ignored) {}

            int spawnRx = server.overworldSpawnX() >> 9;
            int spawnRz = server.overworldSpawnZ() >> 9;
            int checkBots = Math.max(startBots, Math.min(maxBots, 40));
            Set<String> checkedKeys = new HashSet<>();
            for (int i = 1; i <= checkBots; i++) {
                var route = sc.route(i, server.overworldSpawnX(), server.overworldSpawnZ());
                if (!route.walking()) continue;
                for (double extra : new double[] { 0.0, 160.0 }) {
                    int bx = (int) Math.floor(route.x() + Math.cos(route.angle()) * extra);
                    int bz = (int) Math.floor(route.z() + Math.sin(route.angle()) * extra);
                    int rx = bx >> 9, rz = bz >> 9;
                    if (Math.abs(rx - spawnRx) <= 1 && Math.abs(rz - spawnRz) <= 1) continue;
                    if (!checkedKeys.add(rx + "," + rz)) continue;
                    checkedBotRegions++;
                    Path mca = regionDir.resolve("r." + rx + "." + rz + ".mca");
                    try {
                        if (Files.exists(mca) && Files.size(mca) > 0L) existingBotRegions++;
                    } catch (IOException ignored) {}
                }
            }
        }

        boolean en = getLanguage().isEnglish();
        List<String> reasons = new ArrayList<>();
        if (sessionWorldTouched) {
            reasons.add(en ? "previous run already triggered chunk loading in this server session" : "本次开服周期内已执行过压测");
        }
        if (markerExists) {
            reasons.add(markerSummary != null && !markerSummary.isEmpty()
                ? ((en ? "dirty marker present (" : "存在旧压测标记 (") + markerSummary + ")")
                : (en ? "historical dirty marker file exists" : "存在历史压测标记文件"));
        }
        if (existingBotRegions >= 2) {
            reasons.add(en
                ? (existingBotRegions + "/" + checkedBotRegions + " route region files (.mca) already exist")
                : ("假人固定跑图路径上已有 " + existingBotRegions + "/" + checkedBotRegions + " 个区域文件(.mca)预先生成"));
        } else if (totalMcaFiles >= 16) {
            reasons.add(en
                ? ("overworld region directory already contains " + totalMcaFiles + " .mca files")
                : ("主世界 region 目录已有 " + totalMcaFiles + " 个已生成区域文件(.mca)"));
        }
        return reasons.isEmpty() ? null : String.join(en ? "; " : "；", reasons);
    }

    private void markWorldDirtyFile(ServerAccess server, String modeKey, int maxBots) {
        try {
            Path marker = server.worldRoot().resolve(DIRTY_MARKER_FILE);
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            String content = String.format(Locale.ROOT,
                "lastRun=%s mode=%s maxBots=%d%n# Written by StressBench when chunk loading begins.%n",
                stamp, modeKey, maxBots);
            Files.writeString(marker, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            server.logWarn("[StressBench] 写入世界脏标记失败: " + e.getMessage(), null);
        }
    }

    private String formatRisks(Set<PlanRisk> risks, StressBenchI18n.Lang lang) {
        List<String> names = new ArrayList<>();
        for (PlanRisk r : risks) names.add(r.label(lang));
        return String.join(lang.isEnglish() ? " + " : " + ", names);
    }

    private static String safe(Object o, StressBenchI18n.Lang lang) {
        return o == null ? (lang.isEnglish() ? "Unknown" : "未知") : o.toString();
    }

    private long[] readGcTotals() {
        long count = 0, timeMs = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = gc.getCollectionCount();
            long t = gc.getCollectionTime();
            if (c > 0) count += c;
            if (t > 0) timeMs += t;
        }
        return new long[] { count, timeMs };
    }

    private ServerAccess.LiveSnapshot captureLiveSnapshot(ServerAccess server) {
        ensureCpuSamplerStarted();
        return server.captureLiveSnapshot(cachedProcCpuPct, cachedSysCpuPct);
    }
}
