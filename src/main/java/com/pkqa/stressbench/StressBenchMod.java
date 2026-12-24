package com.pkqa.stressbench;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

@Mod(StressBenchMod.MOD_ID)
public class StressBenchMod {
    public static final String MOD_ID = "stressbench";
    public static final Logger LOGGER = LoggerFactory.getLogger("StressBench");

    public static final StressBenchController CONTROLLER = new StressBenchController();

    public StressBenchMod(IEventBus modEventBus) {
        // 首次启动即确保 config/stressbench.toml 存在
        StressBenchConfig.loadOrCreate(Path.of("config", "stressbench.toml"));
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onServerStarted);
        NeoForge.EVENT_BUS.addListener(this::onServerTickPre);
        NeoForge.EVENT_BUS.addListener(this::onServerTickPost);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        LOGGER.info("[StressBench] 已加载（纯服务端压测 Mod，默认静默待命，配置文件: config/stressbench.toml，进服后使用 /stresstest start 手动开始）");
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        StressBenchCommands.register(event.getDispatcher());
    }

    private void onServerStarted(ServerStartedEvent event) {
        CONTROLLER.reloadConfig(event.getServer());
    }

    private void onServerTickPre(ServerTickEvent.Pre event) {
        CONTROLLER.onTickPre(event.getServer());
    }

    private void onServerTickPost(ServerTickEvent.Post event) {
        CONTROLLER.onTickPost(event.getServer());
    }

    private void onServerStopping(ServerStoppingEvent event) {
        CONTROLLER.onServerStopping(event.getServer());
    }
}
