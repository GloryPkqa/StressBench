package com.pkqa.stressbench;

import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

public class StressBenchConfig {
    // 默认阶梯参数（/stresstest start 不带参数时使用）
    public int defaultStartBots = 10;
    public int defaultStepBots = 10;
    public int defaultMaxBots = 120;
    public int defaultHoldSeconds = 45;
    public int defaultWarmupSeconds = 15;
    public String defaultMode = "explore";
    public int samplesPerTier = 1;

    public int preloadConcurrency = 2;
    public int preloadTimeoutSeconds = 90;

    // 评级阈值
    public double optimalMaxMsptP95 = 32.0;
    public double optimalMinTps = 19.5;
    public double acceptableMaxMsptAvg = 48.0;
    public double acceptableMinTps = 18.0;

    // 过载保护策略
    public int defaultAutoStopConsecutiveOverloads = 2;
    public boolean customPauseOnOverload = true;
    public int customConfirmTimeoutSeconds = 90;

    public static Path resolveConfigPath(MinecraftServer server) {
        Path base = (server != null) ? server.getServerDirectory() : Path.of(".");
        return base.resolve("config").resolve("stressbench.toml");
    }

    public static StressBenchConfig loadOrCreate(Path file) {
        StressBenchConfig cfg = new StressBenchConfig();
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            if (!Files.exists(file)) {
                writeDefaultFile(file);
                return cfg;
            }
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String raw = lines.get(i);
                if (i == 0 && !raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
                    raw = raw.substring(1);
                }
                String line = stripComment(raw).trim();
                if (line.isEmpty() || line.startsWith("[")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = line.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                String val = line.substring(eq + 1).trim();
                if ((val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2)
                    || (val.startsWith("'") && val.endsWith("'") && val.length() >= 2)) {
                    val = val.substring(1, val.length() - 1).trim();
                }
                cfg.applyEntry(key, val);
            }
            cfg.clamp();
        } catch (Exception e) {
            StressBenchMod.LOGGER.warn("[StressBench] 读取配置文件 {} 失败，已回退默认值: {}", file, e.getMessage());
            cfg = new StressBenchConfig();
        }
        return cfg;
    }

    private void applyEntry(String key, String val) {
        try {
            switch (key) {
                case "default_start_bots" -> defaultStartBots = Integer.parseInt(val);
                case "default_step_bots" -> defaultStepBots = Integer.parseInt(val);
                case "default_max_bots" -> defaultMaxBots = Integer.parseInt(val);
                case "default_hold_seconds" -> defaultHoldSeconds = Integer.parseInt(val);
                case "default_warmup_seconds" -> defaultWarmupSeconds = Integer.parseInt(val);
                case "preload_concurrency" -> preloadConcurrency = Integer.parseInt(val);
                case "preload_timeout_seconds" -> preloadTimeoutSeconds = Integer.parseInt(val);
                case "samples_per_tier" -> samplesPerTier = Integer.parseInt(val);
                case "default_mode" -> defaultMode = val.toLowerCase(Locale.ROOT);
                case "optimal_max_mspt_p95" -> optimalMaxMsptP95 = Double.parseDouble(val);
                case "optimal_min_tps" -> optimalMinTps = Double.parseDouble(val);
                case "acceptable_max_mspt_avg" -> acceptableMaxMsptAvg = Double.parseDouble(val);
                case "acceptable_min_tps" -> acceptableMinTps = Double.parseDouble(val);
                case "default_auto_stop_consecutive_overloads" -> defaultAutoStopConsecutiveOverloads = Integer.parseInt(val);
                case "custom_pause_on_overload" -> customPauseOnOverload = parseBooleanStrict(val, customPauseOnOverload);
                case "custom_confirm_timeout_seconds" -> customConfirmTimeoutSeconds = Integer.parseInt(val);
                default -> { /* ignore unknown keys */ }
            }
        } catch (Exception e) {
            StressBenchMod.LOGGER.warn("[StressBench] 配置项 {}={} 格式无效，保留默认值", key, val);
        }
    }

    private static boolean parseBooleanStrict(String val, boolean fallback) {
        if ("true".equalsIgnoreCase(val) || "1".equals(val) || "yes".equalsIgnoreCase(val)) return true;
        if ("false".equalsIgnoreCase(val) || "0".equals(val) || "no".equalsIgnoreCase(val)) return false;
        return fallback;
    }

    private void clamp() {
        defaultStartBots = clampInt(defaultStartBots, 1, 500);
        defaultStepBots = clampInt(defaultStepBots, 1, 200);
        defaultMaxBots = clampInt(defaultMaxBots, 1, 500);
        if (defaultMaxBots < defaultStartBots) {
            defaultMaxBots = defaultStartBots;
        }
        defaultHoldSeconds = clampInt(defaultHoldSeconds, 5, 600);
        defaultWarmupSeconds = clampInt(defaultWarmupSeconds, 3, 120);
        preloadConcurrency = clampInt(preloadConcurrency, 1, 4);
        preloadTimeoutSeconds = clampInt(preloadTimeoutSeconds, 15, 300);
        samplesPerTier = clampInt(samplesPerTier, 1, 5);
        if (!List.of("idle", "explore", "cluster", "mixed").contains(defaultMode)) {
            defaultMode = "explore";
        }
        optimalMaxMsptP95 = clampDouble(optimalMaxMsptP95, 5.0, 100.0);
        optimalMinTps = clampDouble(optimalMinTps, 5.0, 20.0);
        acceptableMaxMsptAvg = clampDouble(acceptableMaxMsptAvg, 5.0, 200.0);
        acceptableMinTps = clampDouble(acceptableMinTps, 1.0, 20.0);
        defaultAutoStopConsecutiveOverloads = clampInt(defaultAutoStopConsecutiveOverloads, 1, 10);
        customConfirmTimeoutSeconds = clampInt(customConfirmTimeoutSeconds, 0, 3600);
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double clampDouble(double v, double min, double max) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return min;
        return Math.max(min, Math.min(max, v));
    }

    private static String stripComment(String s) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (!inSingle && !inDouble) {
                if (c == '#') {
                    return s.substring(0, i);
                }
                if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                    return s.substring(0, i);
                }
            }
        }
        return s;
    }

    public static String defaultTemplate() {
        return String.join("\n",
            "# StressBench 压测服务端配置文件 (config/stressbench.toml)",
            "# 修改后无需重启，进服执行 /stresstest reload（或直接 /stresstest start）即可生效",
            "",
            "[default_ladder]",
            "# /stresstest start（不带参数）时的默认假人阶梯配置",
            "default_start_bots = 10      # 起始假人数 (1~500)",
            "default_step_bots = 10       # 每档增加的假人数 (1~200)",
            "default_max_bots = 120       # 最高假人数上限 (1~500)",
            "default_hold_seconds = 45    # 每档正式采样秒数 (5~600)",
            "default_warmup_seconds = 15  # 每档假人生成后的预热稳定秒数 (3~120)",
            "default_mode = \"explore\"     # 默认模式: explore 分散步行 / idle 分散驻留 / cluster 聚集驻留 / mixed 混合",
            "samples_per_tier = 1         # 每档连续采样 1~5 轮，每轮重新预热。过载时优先保护服务器",
            "",
            "[placement]",
            "preload_concurrency = 2      # 同时等待的起始区块数量 (1~4)，每 Tick 最多加入一个假人",
            "preload_timeout_seconds = 90 # 单个起始区块的等待上限 (15~300 秒)，超时停止并清理",
            "",
            "[thresholds]",
            "# 每轮的假人负载评级阈值，档位取最差一轮",
            "optimal_max_mspt_p95 = 32.0    # 流畅档: MSPT P95 上限 (ms)",
            "optimal_min_tps = 19.5         # 流畅档: TPS 下限",
            "acceptable_max_mspt_avg = 48.0 # 可用档: MSPT 均值上限 (ms)",
            "acceptable_min_tps = 18.0      # 可用档: TPS 下限",
            "",
            "[overload_policy]",
            "# 默认阶梯跑不动时：自动停止、清理假人并直接输出 CSV 与 Markdown 报告",
            "default_auto_stop_consecutive_overloads = 2  # 默认阶梯连续几档过载后自动停止并出表 (1~10)",
            "",
            "# 自定义阶梯 (/stresstest start <起始> <步进> <上限> <采样秒数> [预热秒数]) 过载时：",
            "# true  = 暂停加压并停止步行输入，发警告询问是否继续（/stresstest continue 或 /stresstest stop）",
            "# false = 与默认阶梯一样直接按熔断规则自动停止并出表",
            "custom_pause_on_overload = true",
            "custom_confirm_timeout_seconds = 90  # 等待确认超时秒数，超时自动停止并出表 (0=不超时)",
            ""
        );
    }

    public static void writeDefaultFile(Path file) throws IOException {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, defaultTemplate(), StandardCharsets.UTF_8);
    }
}
