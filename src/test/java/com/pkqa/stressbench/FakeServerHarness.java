package com.pkqa.stressbench;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Pure-Java deterministic server harness for JUnit testing of StressBenchEngine without booting Minecraft.
 */
final class FakeServerHarness implements ServerAccess {
    private final Path serverDir;
    private final Path worldDir;
    int maxPlayers = 20;
    int viewDistance = 6;
    int simulationDistance = 4;
    int tickCount = 0;
    float targetTickRate = 20.0f;
    long wallMs = 1_700_000_000_000L;
    long nano = 1_000_000_000_000L;
    int externalFakes = 0;
    boolean instantChunks = true;
    int ticketsRequestedTotal = 0;
    int activeTickets = 0;
    int fullSnapshotCalls = 0;
    long heapUsedMB = 512;
    long heapMaxMB = 4096;
    long captureMemoryUsedOverride = Long.MIN_VALUE;
    long captureMemoryMaxOverride = Long.MIN_VALUE;
    boolean betterGuardLoaded = false;
    boolean neoEssentialsLoaded = false;
    boolean scenarioAwareMotion = false;
    final Map<String, Double> botDisplacementOverrides = new LinkedHashMap<>();
    final Map<String, AlertMonitor.BotRole> customRoleOverrides = new LinkedHashMap<>();
    final List<String> logs = new ArrayList<>();

    private final Set<String> activeBots = new LinkedHashSet<>();
    private final Map<String, AlertMonitor.BotRole> activeBotRoles = new LinkedHashMap<>();
    private final Map<UUID, FakePlayer> players = new LinkedHashMap<>();

    static final class FakePlayer implements OnlineRecipient {
        final UUID uuid;
        final String name;
        boolean admin;
        final List<String> systemMessages = new ArrayList<>();
        final List<ChatLine> richMessages = new ArrayList<>();
        final List<String> actionBars = new ArrayList<>();

        FakePlayer(String name, boolean admin) {
            this.uuid = UUID.nameUUIDFromBytes(name.getBytes());
            this.name = name;
            this.admin = admin;
        }

        @Override public UUID uuid() { return uuid; }
        @Override public String name() { return name; }
        @Override public boolean hasAdminPermission() { return admin; }
        @Override public void sendChat(ChatLine message) {
            richMessages.add(message);
            systemMessages.add(message.plainText());
        }
        @Override public void sendActionBar(String message) {
            actionBars.add(strip(message));
        }
    }

    static class FakeCaller implements Caller {
        private final ServerAccess server;
        private final String name;
        private final UUID uuid;
        private final boolean console;
        boolean admin;
        final List<String> successes = new ArrayList<>();
        final List<ChatLine> richSuccesses = new ArrayList<>();
        final List<String> failures = new ArrayList<>();

        FakeCaller(ServerAccess server, String name, UUID uuid, boolean console, boolean admin) {
            this.server = server;
            this.name = name;
            this.uuid = uuid;
            this.console = console;
            this.admin = admin;
        }

        @Override public String name() { return name; }
        @Override public UUID uuid() { return uuid; }
        @Override public boolean isConsole() { return console; }
        @Override public boolean hasAdminPermission() { return admin; }
        @Override public ServerAccess server() { return server; }
        @Override public void sendSuccess(ChatLine message) {
            richSuccesses.add(message);
            successes.add(message.plainText());
        }
        @Override public void sendFailure(String message) {
            failures.add(strip(message));
        }

        String allMessages() {
            List<String> all = new ArrayList<>(successes);
            all.addAll(failures);
            return String.join("\n", all);
        }

        void clearMessages() {
            successes.clear();
            richSuccesses.clear();
            failures.clear();
        }
    }

    FakeServerHarness(Path root) throws IOException {
        this.serverDir = root;
        this.worldDir = root.resolve("world_stress");
        Files.createDirectories(serverDir.resolve("config"));
        Files.createDirectories(worldDir);
    }

    static String strip(String s) {
        return s == null ? "" : s.replaceAll("§.", "");
    }

    FakeCaller consoleCaller() {
        return new FakeCaller(this, "Server", null, true, true);
    }

    FakePlayer addPlayer(String name, boolean admin) {
        FakePlayer p = new FakePlayer(name, admin);
        players.put(p.uuid, p);
        return p;
    }

    void removePlayer(UUID uuid) {
        players.remove(uuid);
    }

    void dropBotTemporarily(String name) {
        activeBots.remove(name);
    }

    void restoreBot(String name) {
        activeBots.add(name);
        activeBotRoles.putIfAbsent(name, AlertMonitor.BotRole.WALKER);
    }

    FakeCaller playerCaller(FakePlayer player) {
        return new FakeCaller(this, player.name, player.uuid, false, player.admin) {
            @Override public boolean hasAdminPermission() { return player.admin; }
            @Override public void sendSuccess(ChatLine message) {
                super.sendSuccess(message);
                player.sendChat(message);
            }
            @Override public void sendFailure(String message) {
                super.sendFailure(message);
                player.sendChat(ChatLine.text(message));
            }
        };
    }

    void advanceTick(StressBenchEngine engine, double tickDurationMs, double intervalTotalMs) {
        tickCount++;
        engine.onTickPre(this);
        long durNano = Math.round(tickDurationMs * 1_000_000.0);
        long stepNano = Math.max(durNano, Math.round(intervalTotalMs * 1_000_000.0));
        nano += durNano;
        wallMs += Math.round(tickDurationMs);
        engine.onTickPost(this);
        long restNano = stepNano - durNano;
        if (restNano > 0) {
            nano += restNano;
            wallMs += Math.round(restNano / 1_000_000.0);
        }
    }

    void runTicks(StressBenchEngine engine, int ticks, double tickDurationMs, double tps) {
        double intervalMs = 1000.0 / tps;
        for (int i = 0; i < ticks; i++) {
            advanceTick(engine, tickDurationMs, intervalMs);
        }
    }

    Path dirtyMarkerPath() {
        return worldDir.resolve("stressbench_world_dirty.txt");
    }

    Path configPath() {
        return serverDir.resolve("config").resolve("stressbench.toml");
    }

    @Override public Path serverDirectory() { return serverDir; }
    @Override public Path worldRoot() { return worldDir; }
    @Override public int overworldSpawnX() { return 0; }
    @Override public int overworldSpawnZ() { return 0; }
    @Override public int maxPlayers() { return maxPlayers; }
    @Override public int viewDistance() { return viewDistance; }
    @Override public int simulationDistance() { return simulationDistance; }
    @Override public int tickCount() { return tickCount; }
    @Override public float targetTickRate() { return targetTickRate; }
    @Override
    public boolean isModLoaded(String modId) {
        if ("betterguard".equalsIgnoreCase(modId)) return betterGuardLoaded;
        if ("neoessentials".equalsIgnoreCase(modId)) return neoEssentialsLoaded;
        return false;
    }
    @Override public String loaderVersion() { return "21.1.268"; }
    @Override public String bedsheetVersion() { return "0.2.1"; }
    @Override public int loadedModCount() { return 2; }
    @Override public long currentTimeMillis() { return wallMs; }
    @Override public long nanoTime() { return nano; }

    @Override public void logInfo(String msg) { logs.add(strip(msg)); }
    @Override public void logWarn(String msg, Throwable error) { logs.add("WARN: " + strip(msg)); }
    @Override public void logError(String msg, Throwable error) { logs.add("ERROR: " + strip(msg)); }

    @Override public Set<String> trackedBotNames() { return activeBots; }
    @Override
    public Map<String, AlertMonitor.BotRole> trackedBotRoles() {
        Map<String, AlertMonitor.BotRole> map = new LinkedHashMap<>();
        for (String name : activeBots) {
            map.put(name, activeBotRoles.getOrDefault(name, AlertMonitor.BotRole.WALKER));
        }
        return map;
    }
    @Override public int trackedBotCount() { return activeBots.size(); }
    @Override public int otherOnlineCount() { return capturePopulation().otherOnline(); }

    @Override
    public PopulationSnapshot capturePopulation() {
        return new PopulationSnapshot(activeBots.size(), externalFakes, players.size());
    }

    @Override
    public MemorySnapshot captureMemory() {
        long used = captureMemoryUsedOverride != Long.MIN_VALUE ? captureMemoryUsedOverride : heapUsedMB;
        long max = captureMemoryMaxOverride != Long.MIN_VALUE ? captureMemoryMaxOverride : heapMaxMB;
        return new MemorySnapshot(used, max);
    }
    @Override public void tickBots(int tickCount, boolean paused) {}
    @Override public void pauseBots() {}
    @Override public void beginBotSample() {}

    @Override
    public BotMotionSummary measureBotMotion() {
        if (!scenarioAwareMotion && botDisplacementOverrides.isEmpty()) {
            int n = activeBots.size();
            return new BotMotionSummary(n, n, n * 12.5);
        }
        int walkers = 0, moved = 0;
        double total = 0.0;
        for (String name : activeBots) {
            AlertMonitor.BotRole role = activeBotRoles.getOrDefault(name, AlertMonitor.BotRole.WALKER);
            if (role == AlertMonitor.BotRole.STATIONARY) continue;
            walkers++;
            double disp = botDisplacementOverrides.getOrDefault(name, 12.5);
            total += disp;
            if (disp >= 1.0) moved++;
        }
        return new BotMotionSummary(walkers, moved, total);
    }

    @Override
    public PlacementQueue.Slot requestBotSlot(
        int index,
        Scenario mode,
        Consumer<String> onBotPlaced,
        Runnable onTicketRequested
    ) {
        return requestBotSlot(index, mode,
            (name, role) -> { if (onBotPlaced != null) onBotPlaced.accept(name); },
            onTicketRequested);
    }

    @Override
    public PlacementQueue.Slot requestBotSlot(
        int index,
        Scenario mode,
        BiConsumer<String, AlertMonitor.BotRole> onBotPlaced,
        Runnable onTicketRequested
    ) {
        if (onTicketRequested != null) onTicketRequested.run();
        ticketsRequestedTotal++;
        activeTickets++;
        String botName = StressBenchEngine.BOT_PREFIX + index;
        AlertMonitor.BotRole computedRole = mode.route(index, overworldSpawnX(), overworldSpawnZ()).walking()
            ? AlertMonitor.BotRole.WALKER : AlertMonitor.BotRole.STATIONARY;
        AlertMonitor.BotRole role = customRoleOverrides.getOrDefault(botName, computedRole);
        return new PlacementQueue.Slot() {
            boolean closed = false;
            @Override
            public boolean tryPlace() {
                if (!instantChunks) return false;
                activeBots.add(botName);
                activeBotRoles.put(botName, role);
                if (onBotPlaced != null) onBotPlaced.accept(botName, role);
                return true;
            }
            @Override
            public void close() {
                if (!closed) {
                    closed = true;
                    activeTickets = Math.max(0, activeTickets - 1);
                }
            }
        };
    }

    @Override
    public int killAllBots() {
        int n = activeBots.size();
        activeBots.clear();
        activeBotRoles.clear();
        return n;
    }

    @Override
    public LiveSnapshot captureLiveSnapshot(double procCpuPct, double sysCpuPct) {
        fullSnapshotCalls++;
        return new LiveSnapshot(
            activeBots.size(), externalFakes, players.size(),
            400 + activeBots.size() * 20, 400 + activeBots.size() * 20, 0,
            50 + activeBots.size() * 2, 10, 30, 5,
            heapUsedMB, heapMaxMB,
            15.0, 25.0
        );
    }

    @Override
    public List<OnlineRecipient> onlineRealPlayers() {
        return new ArrayList<>(players.values());
    }

    @Override
    public void executeOnMainThread(Runnable runnable) {
        runnable.run();
    }
}
