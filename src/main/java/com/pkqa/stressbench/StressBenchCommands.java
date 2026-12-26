package com.pkqa.stressbench;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public class StressBenchCommands {

    private static final SuggestionProvider<CommandSourceStack> RUN_ID_SUGGESTIONS = (ctx, builder) -> {
        String rem = builder.getRemaining().toLowerCase(Locale.ROOT);
        for (String id : StressBenchMod.CONTROLLER.getCachedRunIds()) {
            if (id.toLowerCase(Locale.ROOT).startsWith(rem)) {
                builder.suggest(id);
            }
        }
        return builder.buildFuture();
    };

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
            Commands.literal("stresstest")
                .requires(src -> src.hasPermission(2))
                .executes(ctx -> StressBenchMod.CONTROLLER.showMenu(ctx.getSource()))
                .then(Commands.literal("menu")
                    .executes(ctx -> StressBenchMod.CONTROLLER.showMenu(ctx.getSource())))
                .then(Commands.literal("help")
                    .executes(ctx -> StressBenchMod.CONTROLLER.showHelp(ctx.getSource())))
                .then(Commands.literal("reload")
                    .executes(ctx -> StressBenchMod.CONTROLLER.reloadConfigCommand(ctx.getSource())))
                .then(Commands.literal("quick")
                    .executes(ctx -> StressBenchMod.CONTROLLER.startPreset(ctx.getSource(), StressBenchEngine.Preset.QUICK, null))
                    .then(Commands.argument("name", StringArgumentType.greedyString())
                        .executes(ctx -> StressBenchMod.CONTROLLER.startPreset(
                            ctx.getSource(), StressBenchEngine.Preset.QUICK, StringArgumentType.getString(ctx, "name")))))
                .then(Commands.literal("normal")
                    .executes(ctx -> StressBenchMod.CONTROLLER.startPreset(ctx.getSource(), StressBenchEngine.Preset.NORMAL, null))
                    .then(Commands.argument("name", StringArgumentType.greedyString())
                        .executes(ctx -> StressBenchMod.CONTROLLER.startPreset(
                            ctx.getSource(), StressBenchEngine.Preset.NORMAL, StringArgumentType.getString(ctx, "name")))))
                .then(Commands.literal("heavy")
                    .executes(ctx -> StressBenchMod.CONTROLLER.startPreset(ctx.getSource(), StressBenchEngine.Preset.HEAVY, null))
                    .then(Commands.argument("name", StringArgumentType.greedyString())
                        .executes(ctx -> StressBenchMod.CONTROLLER.startPreset(
                            ctx.getSource(), StressBenchEngine.Preset.HEAVY, StringArgumentType.getString(ctx, "name")))))
                .then(buildPreviewNode())
                .then(Commands.literal("start")
                    .executes(ctx -> StressBenchMod.CONTROLLER.startDefaultTest(ctx.getSource()))
                    .then(Commands.literal("preview")
                        .then(Commands.argument("previewId", StringArgumentType.word())
                            .executes(ctx -> StressBenchMod.CONTROLLER.startPreview(
                                ctx.getSource(), StringArgumentType.getString(ctx, "previewId")))))
                    .then(Commands.literal("config")
                        .executes(ctx -> StressBenchMod.CONTROLLER.startConfigDefaultTest(ctx.getSource())))
                    .then(Commands.literal("default")
                        .executes(ctx -> StressBenchMod.CONTROLLER.startConfigDefaultTest(ctx.getSource())))
                    .then(Commands.argument("startBots", IntegerArgumentType.integer(1, 500))
                        .then(Commands.argument("stepBots", IntegerArgumentType.integer(1, 200))
                            .then(Commands.argument("maxBots", IntegerArgumentType.integer(1, 500))
                                .then(Commands.argument("holdSec", IntegerArgumentType.integer(5, 600))
                                    .executes(ctx -> StressBenchMod.CONTROLLER.startCustomTestOmittedWarmup(
                                        ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "startBots"),
                                        IntegerArgumentType.getInteger(ctx, "stepBots"),
                                        IntegerArgumentType.getInteger(ctx, "maxBots"),
                                        IntegerArgumentType.getInteger(ctx, "holdSec")
                                    ))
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
                .then(buildConfirmNode("confirm"))
                .then(buildConfirmNode("continue"))
                .then(buildConfirmNode("yes"))
                .then(Commands.literal("cancel")
                    .executes(ctx -> StressBenchMod.CONTROLLER.cancelPendingExplore(ctx.getSource()))
                    .then(Commands.argument("token", StringArgumentType.word())
                        .executes(ctx -> StressBenchMod.CONTROLLER.cancelWithToken(
                            ctx.getSource(), StringArgumentType.getString(ctx, "token")))))
                .then(Commands.literal("no")
                    .executes(ctx -> StressBenchMod.CONTROLLER.noCommand(ctx.getSource(), null))
                    .then(Commands.argument("token", StringArgumentType.word())
                        .executes(ctx -> StressBenchMod.CONTROLLER.noCommand(
                            ctx.getSource(), StringArgumentType.getString(ctx, "token")))))
                .then(Commands.literal("stop")
                    .executes(ctx -> StressBenchMod.CONTROLLER.stopTest(ctx.getSource(), "manual")))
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
                            builder.suggest("default");
                            return builder.buildFuture();
                        })
                        .executes(ctx -> StressBenchMod.CONTROLLER.setMode(
                            ctx.getSource(), StringArgumentType.getString(ctx, "modeName")))))
                .then(Commands.literal("lang")
                    .then(Commands.argument("language", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            builder.suggest("zh_cn");
                            builder.suggest("en_us");
                            return builder.buildFuture();
                        })
                        .executes(ctx -> StressBenchMod.CONTROLLER.setLanguage(
                            ctx.getSource(), StringArgumentType.getString(ctx, "language")))))
                .then(Commands.literal("monitor")
                    .executes(ctx -> StressBenchMod.CONTROLLER.monitorCommand(ctx.getSource(), "status"))
                    .then(Commands.argument("action", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            builder.suggest("on");
                            builder.suggest("off");
                            builder.suggest("status");
                            return builder.buildFuture();
                        })
                        .executes(ctx -> StressBenchMod.CONTROLLER.monitorCommand(
                            ctx.getSource(), StringArgumentType.getString(ctx, "action")))))
                .then(Commands.literal("name")
                    .then(Commands.argument("label", StringArgumentType.greedyString())
                        .executes(ctx -> StressBenchMod.CONTROLLER.setName(
                            ctx.getSource(), StringArgumentType.getString(ctx, "label")))))
                .then(Commands.literal("last")
                    .executes(ctx -> StressBenchMod.CONTROLLER.lastReport(ctx.getSource())))
                .then(Commands.literal("report")
                    .then(Commands.argument("runId", StringArgumentType.string())
                        .suggests(RUN_ID_SUGGESTIONS)
                        .executes(ctx -> StressBenchMod.CONTROLLER.reportDetail(
                            ctx.getSource(), StringArgumentType.getString(ctx, "runId"), 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1, 1000))
                            .executes(ctx -> StressBenchMod.CONTROLLER.reportDetail(
                                ctx.getSource(),
                                StringArgumentType.getString(ctx, "runId"),
                                IntegerArgumentType.getInteger(ctx, "page"))))))
                .then(Commands.literal("history")
                    .executes(ctx -> StressBenchMod.CONTROLLER.history(ctx.getSource(), 10))
                    .then(Commands.argument("limit", IntegerArgumentType.integer(1, 30))
                        .executes(ctx -> StressBenchMod.CONTROLLER.history(
                            ctx.getSource(), IntegerArgumentType.getInteger(ctx, "limit")))))
                .then(Commands.literal("compare")
                    .executes(ctx -> StressBenchMod.CONTROLLER.compare(ctx.getSource(), null, null, null))
                    .then(Commands.argument("baseId", StringArgumentType.string())
                        .suggests(RUN_ID_SUGGESTIONS)
                        .executes(ctx -> StressBenchMod.CONTROLLER.compare(
                            ctx.getSource(), StringArgumentType.getString(ctx, "baseId"), null, null))
                        .then(Commands.argument("candidateId", StringArgumentType.string())
                            .suggests(RUN_ID_SUGGESTIONS)
                            .executes(ctx -> StressBenchMod.CONTROLLER.compare(
                                ctx.getSource(),
                                StringArgumentType.getString(ctx, "baseId"),
                                StringArgumentType.getString(ctx, "candidateId"),
                                null))
                            .then(Commands.argument("page", IntegerArgumentType.integer(1, 1000))
                                .executes(ctx -> StressBenchMod.CONTROLLER.compare(
                                    ctx.getSource(),
                                    StringArgumentType.getString(ctx, "baseId"),
                                    StringArgumentType.getString(ctx, "candidateId"),
                                    IntegerArgumentType.getInteger(ctx, "page")))))))
        );
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildPreviewNode() {
        return Commands.literal("preview")
            .executes(ctx -> StressBenchMod.CONTROLLER.previewDefault(ctx.getSource(), false))
            .then(Commands.literal("default")
                .executes(ctx -> StressBenchMod.CONTROLLER.previewDefault(ctx.getSource(), false)))
            .then(Commands.literal("config")
                .executes(ctx -> StressBenchMod.CONTROLLER.previewDefault(ctx.getSource(), true)))
            .then(Commands.literal("quick")
                .executes(ctx -> StressBenchMod.CONTROLLER.previewPreset(ctx.getSource(), StressBenchEngine.Preset.QUICK)))
            .then(Commands.literal("normal")
                .executes(ctx -> StressBenchMod.CONTROLLER.previewPreset(ctx.getSource(), StressBenchEngine.Preset.NORMAL)))
            .then(Commands.literal("heavy")
                .executes(ctx -> StressBenchMod.CONTROLLER.previewPreset(ctx.getSource(), StressBenchEngine.Preset.HEAVY)))
            .then(Commands.argument("startBots", IntegerArgumentType.integer(1, 500))
                .then(Commands.argument("stepBots", IntegerArgumentType.integer(1, 200))
                    .then(Commands.argument("maxBots", IntegerArgumentType.integer(1, 500))
                        .then(Commands.argument("holdSec", IntegerArgumentType.integer(5, 600))
                            .executes(ctx -> StressBenchMod.CONTROLLER.previewCustom(
                                ctx.getSource(),
                                IntegerArgumentType.getInteger(ctx, "startBots"),
                                IntegerArgumentType.getInteger(ctx, "stepBots"),
                                IntegerArgumentType.getInteger(ctx, "maxBots"),
                                IntegerArgumentType.getInteger(ctx, "holdSec"),
                                null
                            ))
                            .then(Commands.argument("warmupSec", IntegerArgumentType.integer(3, 120))
                                .executes(ctx -> StressBenchMod.CONTROLLER.previewCustom(
                                    ctx.getSource(),
                                    IntegerArgumentType.getInteger(ctx, "startBots"),
                                    IntegerArgumentType.getInteger(ctx, "stepBots"),
                                    IntegerArgumentType.getInteger(ctx, "maxBots"),
                                    IntegerArgumentType.getInteger(ctx, "holdSec"),
                                    IntegerArgumentType.getInteger(ctx, "warmupSec")
                                )))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildConfirmNode(String literal) {
        return Commands.literal(literal)
            .executes(ctx -> StressBenchMod.CONTROLLER.confirmContinue(ctx.getSource()))
            .then(Commands.argument("args", StringArgumentType.greedyString())
                .executes(ctx -> {
                    String raw = StringArgumentType.getString(ctx, "args").trim();
                    String token = null;
                    Set<String> flags = new HashSet<>();
                    for (String part : raw.split("\\s+")) {
                        String lower = part.toLowerCase(Locale.ROOT);
                        if (lower.equals("heavy") || lower.equals("overlimit")) {
                            flags.add(lower);
                        } else if (token == null) {
                            token = part;
                        }
                    }
                    return StressBenchMod.CONTROLLER.confirmWithArgs(ctx.getSource(), token, flags);
                }));
    }
}
