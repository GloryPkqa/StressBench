package com.pkqa.stressbench;

import carpet.patches.EntityPlayerMPFake;
import carpet.patches.FakeClientConnection;
import com.mojang.authlib.GameProfile;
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
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.ModList;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class MinecraftServerAccess implements ServerAccess {
    private static final TicketType<Integer> PLACEMENT_TICKET =
        TicketType.create("stressbench_placement", Integer::compareTo);
    private static final int TICKET_RADIUS = 2;

    private final MinecraftServer server;
    private final Map<String, GroundBot> trackedBots = new LinkedHashMap<>();
    private final MemoryMXBean memoryBean = ManagementFactory.getMemoryMXBean();

    MinecraftServerAccess(MinecraftServer server) {
        this.server = server;
    }

    MinecraftServer rawServer() {
        return server;
    }

    static Caller callerFrom(CommandSourceStack source, MinecraftServerAccess access) {
        Entity entity = source.getEntity();
        ServerPlayer player = (entity instanceof ServerPlayer sp) ? sp : null;
        UUID uuid = (player != null) ? player.getUUID() : null;
        String name = (player != null) ? player.getGameProfile().getName() : source.getTextName();
        boolean console = (player == null);
        return new Caller() {
            @Override public String name() { return name; }
            @Override public UUID uuid() { return uuid; }
            @Override public boolean isConsole() { return console; }
            @Override public boolean hasAdminPermission() { return source.hasPermission(2); }
            @Override public ServerAccess server() { return access; }
            @Override public void sendSuccess(ChatLine message) {
                Component comp = console ? Component.literal(message.plainText()) : toComponent(message);
                source.sendSuccess(() -> comp, false);
            }
            @Override public void sendFailure(String message) {
                String out = console ? message.replaceAll("§.", "") : message;
                source.sendFailure(Component.literal(out));
            }
        };
    }

    static Component toComponent(ChatLine line) {
        MutableComponent root = Component.empty();
        for (ChatPart part : line.parts()) {
            MutableComponent c = Component.literal(part.text());
            if (part.color() != null || part.bold() || part.clickAction() != ClickAction.NONE || part.hoverText() != null) {
                c.withStyle(style -> {
                    if (part.color() != null) style = style.withColor(toFormatting(part.color()));
                    if (part.bold()) style = style.withBold(true);
                    if (part.clickAction() == ClickAction.RUN_COMMAND && part.clickValue() != null) {
                        style = style.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, part.clickValue()));
                    } else if (part.clickAction() == ClickAction.SUGGEST_COMMAND && part.clickValue() != null) {
                        style = style.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, part.clickValue()));
                    }
                    if (part.hoverText() != null && !part.hoverText().isEmpty()) {
                        style = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(part.hoverText())));
                    }
                    return style;
                });
            }
            root.append(c);
        }
        return root;
    }

    private static ChatFormatting toFormatting(TextColor c) {
        return switch (c) {
            case WHITE -> ChatFormatting.WHITE;
            case GRAY -> ChatFormatting.GRAY;
            case DARK_GRAY -> ChatFormatting.DARK_GRAY;
            case RED -> ChatFormatting.RED;
            case GREEN -> ChatFormatting.GREEN;
            case YELLOW -> ChatFormatting.YELLOW;
            case GOLD -> ChatFormatting.GOLD;
            case AQUA -> ChatFormatting.AQUA;
        };
    }

    @Override public Path serverDirectory() { return server != null ? server.getServerDirectory() : Path.of("."); }
    @Override public Path worldRoot() { return server.getWorldPath(LevelResource.ROOT); }
    @Override public int overworldSpawnX() { return server.overworld().getSharedSpawnPos().getX(); }
    @Override public int overworldSpawnZ() { return server.overworld().getSharedSpawnPos().getZ(); }
    @Override public int maxPlayers() { return server.getMaxPlayers(); }
    @Override public int viewDistance() { return server.getPlayerList().getViewDistance(); }
    @Override public int simulationDistance() { return server.getPlayerList().getSimulationDistance(); }
    @Override public int tickCount() { return server.getTickCount(); }
    @Override public float targetTickRate() { return server.tickRateManager().tickrate(); }

    @Override
    public boolean isModLoaded(String modId) {
        ModList list = ModList.get();
        return list != null && list.isLoaded(modId);
    }

    @Override
    public String loaderVersion() {
        ModList list = ModList.get();
        if (list == null) return "未知";
        return list.getModContainerById("neoforge")
            .map(c -> c.getModInfo().getVersion().toString())
            .orElse("未知");
    }

    @Override
    public String bedsheetVersion() {
        ModList list = ModList.get();
        if (list == null) return "未知";
        return list.getModContainerById("bedsheet")
            .map(c -> c.getModInfo().getVersion().toString())
            .orElse("未知");
    }

    @Override
    public int loadedModCount() {
        ModList list = ModList.get();
        return list != null ? list.size() : -1;
    }

    @Override public long currentTimeMillis() { return System.currentTimeMillis(); }
    @Override public long nanoTime() { return System.nanoTime(); }

    @Override public void logInfo(String msg) { StressBenchMod.LOGGER.info(msg); }
    @Override public void logWarn(String msg, Throwable error) {
        if (error != null) StressBenchMod.LOGGER.warn(msg, error);
        else StressBenchMod.LOGGER.warn(msg);
    }
    @Override public void logError(String msg, Throwable error) {
        if (error != null) StressBenchMod.LOGGER.error(msg, error);
        else StressBenchMod.LOGGER.error(msg);
    }

    @Override public Set<String> trackedBotNames() { return trackedBots.keySet(); }
    @Override
    public Map<String, AlertMonitor.BotRole> trackedBotRoles() {
        Map<String, AlertMonitor.BotRole> map = new LinkedHashMap<>();
        for (var entry : trackedBots.entrySet()) {
            map.put(entry.getKey(), entry.getValue().route.walking()
                ? AlertMonitor.BotRole.WALKER : AlertMonitor.BotRole.STATIONARY);
        }
        return map;
    }
    @Override public int trackedBotCount() { return trackedBots.size(); }

    private boolean isOwnedBot(ServerPlayer player) {
        if (!(player instanceof EntityPlayerMPFake)) return false;
        GroundBot owned = trackedBots.get(player.getGameProfile().getName());
        return owned != null && owned.player == player;
    }

    @Override public int otherOnlineCount() {
        return capturePopulation().otherOnline();
    }

    @Override
    public PopulationSnapshot capturePopulation() {
        int activeBots = 0, externalFakes = 0, realPlayers = 0;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p instanceof EntityPlayerMPFake) {
                if (isOwnedBot(p)) activeBots++;
                else externalFakes++;
            } else {
                realPlayers++;
            }
        }
        return new PopulationSnapshot(activeBots, externalFakes, realPlayers);
    }

    @Override
    public MemorySnapshot captureMemory() {
        long used = memoryBean.getHeapMemoryUsage().getUsed();
        long max = memoryBean.getHeapMemoryUsage().getMax();
        if (max <= 0) max = Runtime.getRuntime().maxMemory();
        return new MemorySnapshot(used / (1024L * 1024L), max / (1024L * 1024L));
    }

    @Override
    public void tickBots(int tickCount, boolean paused) {
        for (GroundBot bot : trackedBots.values()) {
            if (!bot.player.isRemoved()) {
                bot.tick(tickCount, paused);
            }
        }
    }

    @Override public void pauseBots() { trackedBots.values().forEach(GroundBot::pause); }
    @Override public void beginBotSample() { trackedBots.values().forEach(GroundBot::beginSample); }

    @Override
    public BotMotionSummary measureBotMotion() {
        int walkers = 0, moved = 0;
        double total = 0.0;
        for (var entry : trackedBots.entrySet()) {
            GroundBot bot = entry.getValue();
            if (!bot.route.walking() || server.getPlayerList().getPlayerByName(entry.getKey()) != bot.player) {
                continue;
            }
            walkers++;
            double distance = bot.displacement();
            total += distance;
            if (distance >= 1.0) moved++;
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
        String name = StressBenchEngine.BOT_PREFIX + index;
        if (server.getPlayerList().getPlayerByName(name) != null) {
            throw new IllegalStateException(name + " 已被占用");
        }
        ServerLevel level = server.overworld();
        BlockPos spawn = level.getSharedSpawnPos();
        Scenario.Route route = mode.route(index, spawn.getX(), spawn.getZ());
        ChunkPos pos = new ChunkPos(route.x() >> 4, route.z() >> 4);
        var source = level.getChunkSource();
        if (onTicketRequested != null) {
            onTicketRequested.run();
        }
        source.addRegionTicket(PLACEMENT_TICKET, pos, TICKET_RADIUS, index);
        return new PlacementQueue.Slot() {
            @Override
            public boolean tryPlace() {
                LevelChunk chunk = source.getChunkNow(pos.x, pos.z);
                if (chunk == null) return false;
                for (int x = pos.x - 1; x <= pos.x + 1; x++) {
                    for (int z = pos.z - 1; z <= pos.z + 1; z++) {
                        if (source.getChunkNow(x, z) == null) return false;
                    }
                }
                if (server.getPlayerList().getPlayerByName(name) != null) {
                    throw new IllegalStateException(name + " 已被占用");
                }
                placeBot(level, route, name, GroundBot.landing(level, route, chunk), onBotPlaced);
                return true;
            }

            @Override
            public void close() {
                source.removeRegionTicket(PLACEMENT_TICKET, pos, TICKET_RADIUS, index);
            }
        };
    }

    private void placeBot(
        ServerLevel overworld,
        Scenario.Route route,
        String name,
        BlockPos pos,
        BiConsumer<String, AlertMonitor.BotRole> onBotPlaced
    ) {
        EntityPlayerMPFake created = null;
        try {
            double x = pos.getX() + 0.5, y = pos.getY(), z = pos.getZ() + 0.5;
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
            bot.teleportTo(overworld, x, y, z, yaw, 0.0f);
            bot.setHealth(20.0f);
            bot.gameMode.changeGameModeForPlayer(GameType.SURVIVAL);
            GroundBot registered = new GroundBot(bot, route);
            trackedBots.put(name, registered);
            if (onBotPlaced != null) {
                onBotPlaced.accept(name, registered.route.walking()
                    ? AlertMonitor.BotRole.WALKER : AlertMonitor.BotRole.STATIONARY);
            }
        } catch (RuntimeException | LinkageError e) {
            if (created != null) removeOwnedBot(name, created);
            throw e;
        }
    }

    private boolean removeOwnedBot(String name, EntityPlayerMPFake fake) {
        if (server.getPlayerList().getPlayerByName(name) != fake) return false;
        try {
            fake.kill(Component.translatable("multiplayer.disconnect.duplicate_login"));
            return true;
        } catch (Exception e) {
            StressBenchMod.LOGGER.warn("[StressBench] 清理假人 {} 异常", name, e);
            return false;
        }
    }

    @Override
    public int killAllBots() {
        int count = 0;
        var it = trackedBots.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            EntityPlayerMPFake player = entry.getValue().player;
            if (removeOwnedBot(entry.getKey(), player)) {
                count++;
            } else if (server.getPlayerList().getPlayerByName(entry.getKey()) == player) {
                continue;
            }
            it.remove();
        }
        return count;
    }

    @Override
    public LiveSnapshot captureLiveSnapshot(double procCpuPct, double sysCpuPct) {
        PopulationSnapshot pop = capturePopulation();

        int chunksTotal = 0, chunksOverworld = 0, chunksOther = 0;
        int entitiesTotal = 0, monsters = 0, mobs = 0, items = 0;
        ServerLevel overworld = server.overworld();
        for (ServerLevel lvl : server.getAllLevels()) {
            int loaded = lvl.getChunkSource().getLoadedChunksCount();
            chunksTotal += loaded;
            if (lvl == overworld) chunksOverworld += loaded;
            else chunksOther += loaded;
            for (Entity e : lvl.getAllEntities()) {
                entitiesTotal++;
                if (e instanceof Monster) monsters++;
                if (e instanceof Mob) mobs++;
                if (e instanceof ItemEntity) items++;
            }
        }

        MemorySnapshot mem = captureMemory();

        return new LiveSnapshot(
            pop.activeBots(), pop.externalFakes(), pop.realPlayers(),
            chunksTotal, chunksOverworld, chunksOther,
            entitiesTotal, monsters, mobs, items,
            mem.heapUsedMB(), mem.heapMaxMB(),
            procCpuPct, sysCpuPct
        );
    }

    @Override
    public List<OnlineRecipient> onlineRealPlayers() {
        List<OnlineRecipient> list = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p instanceof EntityPlayerMPFake) continue;
            list.add(new OnlineRecipient() {
                @Override public UUID uuid() { return p.getUUID(); }
                @Override public String name() { return p.getGameProfile().getName(); }
                @Override public boolean hasAdminPermission() { return p.hasPermissions(2); }
                @Override public void sendChat(ChatLine message) { p.sendSystemMessage(toComponent(message)); }
                @Override public void sendActionBar(String message) { p.displayClientMessage(Component.literal(message), true); }
            });
        }
        return list;
    }

    @Override
    public void executeOnMainThread(Runnable runnable) {
        server.execute(runnable);
    }
}
