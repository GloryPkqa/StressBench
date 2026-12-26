package com.pkqa.stressbench;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;

import java.util.List;
import java.util.Set;

public class StressBenchController {
    public static final String BOT_PREFIX = StressBenchEngine.BOT_PREFIX;

    private final StressBenchEngine engine = new StressBenchEngine();
    private MinecraftServerAccess cachedMcAccess = null;

    MinecraftServerAccess accessFor(MinecraftServer server) {
        if (cachedMcAccess == null || cachedMcAccess.rawServer() != server) {
            cachedMcAccess = new MinecraftServerAccess(server);
        }
        return cachedMcAccess;
    }

    ServerAccess.Caller callerFor(CommandSourceStack source) {
        return MinecraftServerAccess.callerFrom(source, accessFor(source.getServer()));
    }

    StressBenchEngine engine() {
        return engine;
    }

    public Scenario getMode() { return engine.getMode(); }
    public String getStateLabel() { return engine.getStateLabel(); }
    public List<String> getCachedRunIds() { return engine.getCachedRunIds(); }
    public StressBenchConfig getConfig(MinecraftServer server) { return engine.getConfig(accessFor(server)); }
    public StressBenchConfig reloadConfig(MinecraftServer server) { return engine.reloadConfig(accessFor(server)); }
    public StressBenchConfig reloadConfig(MinecraftServer server, boolean applyDefaultMode) {
        return engine.reloadConfig(accessFor(server), applyDefaultMode);
    }

    public int showMenu(CommandSourceStack source) { return engine.showMenu(callerFor(source)); }
    public int showHelp(CommandSourceStack source) { return engine.showHelp(callerFor(source)); }
    public int reloadConfigCommand(CommandSourceStack source) { return engine.reloadConfigCommand(callerFor(source)); }
    public int setMode(CommandSourceStack source, String modeName) { return engine.setMode(callerFor(source), modeName); }
    public int setLanguage(CommandSourceStack source, String lang) { return engine.setLanguageCommand(callerFor(source), lang); }
    public int setName(CommandSourceStack source, String name) { return engine.setNameCommand(callerFor(source), name); }
    public int monitorCommand(CommandSourceStack source, String action) { return engine.monitorCommand(callerFor(source), action); }

    public int startDefaultTest(CommandSourceStack source) { return engine.startDefaultTest(callerFor(source), false); }
    public int startPreview(CommandSourceStack source, String id) { return engine.startPreview(callerFor(source), id); }
    public int startConfigDefaultTest(CommandSourceStack source) { return engine.startDefaultTest(callerFor(source), true); }
    public int startPreset(CommandSourceStack source, StressBenchEngine.Preset preset, String optionalName) {
        return engine.startPreset(callerFor(source), preset, optionalName);
    }
    public int startCustomTest(CommandSourceStack source, int startBots, int stepBots, int maxBots, int holdSec, int warmupSec) {
        return engine.startCustomTest(callerFor(source), startBots, stepBots, maxBots, holdSec, warmupSec);
    }
    public int startCustomTestOmittedWarmup(CommandSourceStack source, int startBots, int stepBots, int maxBots, int holdSec) {
        return engine.startCustomTestOmittedWarmup(callerFor(source), startBots, stepBots, maxBots, holdSec);
    }

    public int previewDefault(CommandSourceStack source, boolean forceConfigMode) {
        return engine.previewDefault(callerFor(source), forceConfigMode);
    }
    public int previewPreset(CommandSourceStack source, StressBenchEngine.Preset preset) {
        return engine.previewPreset(callerFor(source), preset);
    }
    public int previewCustom(CommandSourceStack source, int startBots, int stepBots, int maxBots, int holdSec, Integer warmupSec) {
        return engine.previewCustom(callerFor(source), startBots, stepBots, maxBots, holdSec, warmupSec);
    }

    public int confirmContinue(CommandSourceStack source) { return engine.confirmContinue(callerFor(source)); }
    public int confirmWithArgs(CommandSourceStack source, String token, Set<String> flags) {
        return engine.confirmCommand(callerFor(source), token, flags);
    }
    public int cancelPendingExplore(CommandSourceStack source) { return engine.cancelCommand(callerFor(source), null); }
    public int cancelWithToken(CommandSourceStack source, String token) { return engine.cancelCommand(callerFor(source), token); }
    public int noCommand(CommandSourceStack source, String token) { return engine.noCommand(callerFor(source), token); }
    public int stopTest(CommandSourceStack source, String reason) { return engine.stopTest(callerFor(source), reason); }
    public int cleanupCommand(CommandSourceStack source) { return engine.cleanupCommand(callerFor(source)); }
    public int printStatus(CommandSourceStack source) { return engine.printStatus(callerFor(source)); }
    public int lastReport(CommandSourceStack source) { return engine.lastReportCommand(callerFor(source)); }
    public int reportDetail(CommandSourceStack source, String runId, int page) {
        return engine.reportDetailCommand(callerFor(source), runId, page);
    }
    public int history(CommandSourceStack source, int limit) { return engine.historyCommand(callerFor(source), limit); }
    public int compare(CommandSourceStack source, String baseId, String candId) {
        return engine.compareCommand(callerFor(source), baseId, candId, null);
    }
    public int compare(CommandSourceStack source, String baseId, String candId, Integer page) {
        return engine.compareCommand(callerFor(source), baseId, candId, page);
    }
    public int killAllBots(MinecraftServer server) { return accessFor(server).killAllBots(); }

    public void onServerStopping(MinecraftServer server) { engine.onServerStopping(accessFor(server)); }
    public void onTickPre(MinecraftServer server) { engine.onTickPre(accessFor(server)); }
    public void onTickPost(MinecraftServer server) { engine.onTickPost(accessFor(server)); }
}
