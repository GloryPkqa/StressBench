package com.pkqa.stressbench;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

import java.util.Locale;

public class StressBenchCommands {

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
            Commands.literal("stresstest")
                .requires(src -> src.hasPermission(2))
                .executes(ctx -> showHelp(ctx.getSource()))
                .then(Commands.literal("help")
                    .executes(ctx -> showHelp(ctx.getSource())))
                .then(Commands.literal("reload")
                    .executes(ctx -> StressBenchMod.CONTROLLER.reloadConfigCommand(ctx.getSource())))
                .then(Commands.literal("start")
                    .executes(ctx -> StressBenchMod.CONTROLLER.startDefaultTest(ctx.getSource()))
                    .then(Commands.argument("startBots", IntegerArgumentType.integer(1, 500))
                        .then(Commands.argument("stepBots", IntegerArgumentType.integer(1, 200))
                            .then(Commands.argument("maxBots", IntegerArgumentType.integer(1, 500))
                                .then(Commands.argument("holdSec", IntegerArgumentType.integer(5, 600))
                                    .executes(ctx -> {
                                        StressBenchConfig cfg = StressBenchMod.CONTROLLER.getConfig(ctx.getSource().getServer());
                                        return StressBenchMod.CONTROLLER.startCustomTest(
                                            ctx.getSource(),
                                            IntegerArgumentType.getInteger(ctx, "startBots"),
                                            IntegerArgumentType.getInteger(ctx, "stepBots"),
                                            IntegerArgumentType.getInteger(ctx, "maxBots"),
                                            IntegerArgumentType.getInteger(ctx, "holdSec"),
                                            cfg.defaultWarmupSeconds
                                        );
                                    })
                                    .then(Commands.argument("warmupSec", IntegerArgumentType.integer(3, 120))
                                        .executes(ctx -> StressBenchMod.CONTROLLER.startCustomTest(
                                            ctx.getSource(),
                                            IntegerArgumentType.getInteger(ctx, "startBots"),
                                            IntegerArgumentType.getInteger(ctx, "stepBots"),
                                            IntegerArgumentType.getInteger(ctx, "maxBots"),
                                            IntegerArgumentType.getInteger(ctx, "holdSec"),
                                            IntegerArgumentType.getInteger(ctx, "warmupSec")
                                        ))
                                    )
                                )
                            )
                        )
                    )
                )
                .then(Commands.literal("continue")
                    .executes(ctx -> StressBenchMod.CONTROLLER.confirmContinue(ctx.getSource())))
                .then(Commands.literal("confirm")
                    .executes(ctx -> StressBenchMod.CONTROLLER.confirmContinue(ctx.getSource())))
                .then(Commands.literal("yes")
                    .executes(ctx -> StressBenchMod.CONTROLLER.confirmContinue(ctx.getSource())))
                .then(Commands.literal("cancel")
                    .executes(ctx -> StressBenchMod.CONTROLLER.cancelPendingExplore(ctx.getSource())))
                .then(Commands.literal("no")
                    .executes(ctx -> StressBenchMod.CONTROLLER.stopTest(ctx.getSource(), "过载警告后管理员选择停止并出表")))
                .then(Commands.literal("stop")
                    .executes(ctx -> StressBenchMod.CONTROLLER.stopTest(ctx.getSource(), "管理员手动停止")))
                .then(Commands.literal("status")
                    .executes(ctx -> StressBenchMod.CONTROLLER.printStatus(ctx.getSource())))
                .then(Commands.literal("cleanup")
                    .executes(ctx -> StressBenchMod.CONTROLLER.cleanupCommand(ctx.getSource())))
                .then(Commands.literal("mode")
                    .then(Commands.argument("modeName", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            builder.suggest("explore");
                            builder.suggest("idle");
                            builder.suggest("cluster");
                            builder.suggest("mixed");
                            return builder.buildFuture();
                        })
                        .executes(ctx -> StressBenchMod.CONTROLLER.setMode(
                            ctx.getSource(),
                            StringArgumentType.getString(ctx, "modeName")
                        ))
                    )
                )
        );
    }

    private static int showHelp(CommandSourceStack source) {
        StressBenchConfig cfg = StressBenchMod.CONTROLLER.getConfig(source.getServer());
        String[] lines = new String[] {
            "§6========== StressBench 服务端压测指令 ==========",
            String.format(Locale.ROOT,
                "§e/stresstest start §7- 按 config/stressbench.toml 默认阶梯压测 (%d→%d人, 步进%d, 采样%ds, 预热%ds)",
                cfg.defaultStartBots, cfg.defaultMaxBots, cfg.defaultStepBots, cfg.defaultHoldSeconds, cfg.defaultWarmupSeconds),
            "§7  (默认阶梯过载后自动停止、清假人并直接出表)",
            "§e/stresstest start <起始> <步进> <上限> <每轮秒数> [预热秒数] §7- 自定义阶梯",
            "§7  (自定义阶梯过载时会暂停警告，等待 /stresstest continue 或 stop)",
            "§e/stresstest confirm §7(别名 §econtinue§7 / §eyes§7) - 二次确认旧图跑图或过载暂停后继续下一档",
            "§e/stresstest cancel §7(别名 §eno§7) - 取消旧图启动或停止过载暂停",
            "§e/stresstest stop §7(别名 §eno§7) - 停止压测、清理假人并立刻生成报告",
            "§e/stresstest reload §7- 重载 config/stressbench.toml 配置文件",
            "§e/stresstest mode explore|idle|cluster|mixed §7- 分散步行 / 分散驻留 / 聚集驻留 / 混合",
            "§e/stresstest status §7- 查看当前实时性能指标 (TPS/MSPT/区块/实体/内存/GC/CPU)",
            "§e/stresstest cleanup §7- 清理残留的压测假人",
            "§7当前模式: §b" + StressBenchMod.CONTROLLER.getMode().displayName()
                + " §7| 当前状态: §a" + StressBenchMod.CONTROLLER.getStateLabel(),
            "§6================================================"
        };
        for (String line : lines) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }
}
