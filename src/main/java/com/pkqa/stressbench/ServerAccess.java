package com.pkqa.stressbench;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Pure-Java server bridge and chat message model (no Minecraft dependencies) so all controller
 * logic, buttons, permissions, and state transitions can be tested directly in JUnit.
 */
interface ServerAccess {

    enum TextColor {
        WHITE, GRAY, DARK_GRAY, RED, GREEN, YELLOW, GOLD, AQUA
    }

    enum ClickAction {
        NONE, RUN_COMMAND, SUGGEST_COMMAND
    }

    record ChatPart(
        String text,
        TextColor color,
        boolean bold,
        ClickAction clickAction,
        String clickValue,
        String hoverText
    ) {
        static ChatPart plain(String text) {
            return new ChatPart(text, null, false, ClickAction.NONE, null, null);
        }

        static ChatPart button(String text, TextColor color, boolean bold, ClickAction action, String cmd, String hover) {
            return new ChatPart(text, color, bold, action, cmd, hover);
        }
    }

    record ChatLine(List<ChatPart> parts) {
        static ChatLine text(String raw) {
            return new ChatLine(List.of(ChatPart.plain(raw)));
        }

        static Builder builder() {
            return new Builder();
        }

        String plainText() {
            StringBuilder sb = new StringBuilder();
            for (ChatPart p : parts) {
                if (p.text() != null) sb.append(p.text());
            }
            return sb.toString().replaceAll("§.", "");
        }

        static final class Builder {
            private final List<ChatPart> list = new ArrayList<>();
            Builder text(String s) { list.add(ChatPart.plain(s)); return this; }
            Builder runBtn(String label, TextColor color, boolean bold, String cmd, String hover) {
                list.add(ChatPart.button(label, color, bold, ClickAction.RUN_COMMAND, cmd, hover));
                return this;
            }
            Builder suggestBtn(String label, TextColor color, boolean bold, String cmd, String hover) {
                list.add(ChatPart.button(label, color, bold, ClickAction.SUGGEST_COMMAND, cmd, hover));
                return this;
            }
            ChatLine build() { return new ChatLine(List.copyOf(list)); }
        }
    }

    record PopulationSnapshot(
        int activeBots,
        int externalFakes,
        int realPlayers
    ) {
        int otherOnline() {
            return externalFakes + realPlayers;
        }
    }

    record MemorySnapshot(
        long heapUsedMB,
        long heapMaxMB
    ) {}

    record LiveSnapshot(
        int activeBots,
        int externalFakes,
        int realPlayers,
        int chunksTotal,
        int chunksOverworld,
        int chunksOther,
        int entitiesTotal,
        int monsters,
        int mobs,
        int items,
        long heapUsedMB,
        long heapMaxMB,
        double procCpuPct,
        double sysCpuPct
    ) {}

    record BotMotionSummary(int walkers, int moved, double totalDistance) {}

    interface OnlineRecipient {
        UUID uuid();
        String name();
        boolean hasAdminPermission();
        void sendChat(ChatLine message);
        void sendActionBar(String message);
    }

    interface Caller {
        String name();
        UUID uuid();
        boolean isConsole();
        boolean hasAdminPermission();
        ServerAccess server();
        void sendSuccess(ChatLine message);
        default void sendSuccessText(String message) { sendSuccess(ChatLine.text(message)); }
        void sendFailure(String message);
    }

    Path serverDirectory();
    Path worldRoot();
    int overworldSpawnX();
    int overworldSpawnZ();
    int maxPlayers();
    int viewDistance();
    int simulationDistance();
    int tickCount();
    float targetTickRate();
    boolean isModLoaded(String modId);
    String loaderVersion();
    String bedsheetVersion();
    int loadedModCount();
    long currentTimeMillis();
    long nanoTime();

    void logInfo(String msg);
    void logWarn(String msg, Throwable error);
    void logError(String msg, Throwable error);

    Set<String> trackedBotNames();
    default Map<String, AlertMonitor.BotRole> trackedBotRoles() {
        Map<String, AlertMonitor.BotRole> map = new LinkedHashMap<>();
        for (String name : trackedBotNames()) {
            map.put(name, AlertMonitor.BotRole.UNKNOWN);
        }
        return map;
    }
    int trackedBotCount();
    int otherOnlineCount();
    void tickBots(int tickCount, boolean paused);
    void pauseBots();
    void beginBotSample();
    BotMotionSummary measureBotMotion();
    PlacementQueue.Slot requestBotSlot(
        int index,
        Scenario mode,
        Consumer<String> onBotPlaced,
        Runnable onTicketRequested
    );
    default PlacementQueue.Slot requestBotSlot(
        int index,
        Scenario mode,
        BiConsumer<String, AlertMonitor.BotRole> onBotPlaced,
        Runnable onTicketRequested
    ) {
        AlertMonitor.BotRole role = mode.route(index, overworldSpawnX(), overworldSpawnZ()).walking()
            ? AlertMonitor.BotRole.WALKER : AlertMonitor.BotRole.STATIONARY;
        return requestBotSlot(index, mode,
            name -> { if (onBotPlaced != null) onBotPlaced.accept(name, role); },
            onTicketRequested);
    }
    int killAllBots();

    PopulationSnapshot capturePopulation();
    MemorySnapshot captureMemory();
    LiveSnapshot captureLiveSnapshot(double procCpuPct, double sysCpuPct);
    List<OnlineRecipient> onlineRealPlayers();
    void executeOnMainThread(Runnable runnable);
}
