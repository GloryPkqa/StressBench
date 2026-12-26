package com.pkqa.stressbench;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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

    // 1.2.0 新增可选字段（旧配置缺失时自动使用默认值）
    public String language = "zh_cn";
    public boolean allowExceedMaxPlayers = false;
    public String modpackId = "";

    private static final List<String> KNOWN_SECTIONS = List.of(
        "general", "default_ladder", "placement", "thresholds", "overload_policy"
    );

    private static final List<String> KNOWN_KEYS = List.of(
        "default_start_bots", "default_step_bots", "default_max_bots",
        "default_hold_seconds", "default_warmup_seconds", "default_mode", "samples_per_tier",
        "preload_concurrency", "preload_timeout_seconds",
        "optimal_max_mspt_p95", "optimal_min_tps", "acceptable_max_mspt_avg", "acceptable_min_tps",
        "default_auto_stop_consecutive_overloads", "custom_pause_on_overload", "custom_confirm_timeout_seconds",
        "language", "allow_exceed_max_players", "modpack_id"
    );

    private static final List<String> VALID_MODES = List.of("explore", "idle", "cluster", "mixed");
    private static final List<String> VALID_LANGS = List.of("zh_cn", "en_us");

    public record ConfigIssue(
        int line,
        String key,
        String rawValue,
        String detailZh,
        String detailEn,
        String suggestion
    ) {
        String format(StressBenchI18n.Lang lang) {
            String detail = StressBenchI18n.pick(lang, detailZh, detailEn);
            String base = StressBenchI18n.t(lang, "config.failed.item", line, key, rawValue, detail);
            if (suggestion != null && !suggestion.isEmpty()) {
                base += StressBenchI18n.t(lang, "config.failed.suggestion", suggestion);
            }
            return base;
        }
    }

    public record ValidationResult(
        StressBenchConfig config,
        List<ConfigIssue> issues,
        String contentHash
    ) {
        public boolean isValid() {
            return issues.isEmpty() && config != null;
        }
    }

    public StressBenchConfig copy() {
        StressBenchConfig c = new StressBenchConfig();
        c.defaultStartBots = this.defaultStartBots;
        c.defaultStepBots = this.defaultStepBots;
        c.defaultMaxBots = this.defaultMaxBots;
        c.defaultHoldSeconds = this.defaultHoldSeconds;
        c.defaultWarmupSeconds = this.defaultWarmupSeconds;
        c.defaultMode = this.defaultMode;
        c.samplesPerTier = this.samplesPerTier;
        c.preloadConcurrency = this.preloadConcurrency;
        c.preloadTimeoutSeconds = this.preloadTimeoutSeconds;
        c.optimalMaxMsptP95 = this.optimalMaxMsptP95;
        c.optimalMinTps = this.optimalMinTps;
        c.acceptableMaxMsptAvg = this.acceptableMaxMsptAvg;
        c.acceptableMinTps = this.acceptableMinTps;
        c.defaultAutoStopConsecutiveOverloads = this.defaultAutoStopConsecutiveOverloads;
        c.customPauseOnOverload = this.customPauseOnOverload;
        c.customConfirmTimeoutSeconds = this.customConfirmTimeoutSeconds;
        c.language = this.language;
        c.allowExceedMaxPlayers = this.allowExceedMaxPlayers;
        c.modpackId = this.modpackId;
        return c;
    }

    public StressBenchI18n.Lang resolvedLanguage() {
        StressBenchI18n.Lang parsed = StressBenchI18n.Lang.parseStrict(language);
        return parsed != null ? parsed : StressBenchI18n.Lang.ZH_CN;
    }

    public static Path resolveConfigPath(Path serverDir) {
        Path base = (serverDir != null) ? serverDir : Path.of(".");
        return base.resolve("config").resolve("stressbench.toml");
    }

    public static List<String> validateLadderParams(
        int startBots, int stepBots, int maxBots, int holdSec, int warmupSec, int samplesPerTier,
        StressBenchI18n.Lang lang
    ) {
        List<String> errors = new ArrayList<>();
        if (startBots < 1 || startBots > 500) {
            errors.add(StressBenchI18n.t(lang, "validate.range_int", "startBots", startBots, 1, 500));
        }
        if (stepBots < 1 || stepBots > 200) {
            errors.add(StressBenchI18n.t(lang, "validate.range_int", "stepBots", stepBots, 1, 200));
        }
        if (maxBots < 1 || maxBots > 500) {
            errors.add(StressBenchI18n.t(lang, "validate.range_int", "maxBots", maxBots, 1, 500));
        }
        if (startBots > maxBots) {
            errors.add(StressBenchI18n.t(lang, "validate.start_gt_max", startBots, maxBots));
        }
        if (holdSec < 5 || holdSec > 600) {
            errors.add(StressBenchI18n.t(lang, "validate.range_int", "holdSec", holdSec, 5, 600));
        }
        if (warmupSec < 3 || warmupSec > 120) {
            errors.add(StressBenchI18n.t(lang, "validate.range_int", "warmupSec", warmupSec, 3, 120));
        }
        if (samplesPerTier < 1 || samplesPerTier > 5) {
            errors.add(StressBenchI18n.t(lang, "validate.range_int", "samplesPerTier", samplesPerTier, 1, 5));
        }
        return errors;
    }

    /**
     * Backward-compatible helper for callers expecting a StressBenchConfig directly.
     * Prefer {@link #loadOrCreateValidated(Path)} so invalid configs are explicitly rejected.
     */
    public static StressBenchConfig loadOrCreate(Path file) {
        ValidationResult res = loadOrCreateValidated(file);
        if (res.isValid()) {
            return res.config();
        }
        return new StressBenchConfig();
    }

    public static ValidationResult loadOrCreateValidated(Path file) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            if (!Files.exists(file)) {
                writeDefaultFile(file);
            }
            String content = Files.readString(file, StandardCharsets.UTF_8);
            return parseAndValidate(content);
        } catch (IOException e) {
            ConfigIssue ioErr = new ConfigIssue(
                0, "file", String.valueOf(file),
                "无法读取配置文件: " + e.getMessage(),
                "Failed to read config file: " + e.getMessage(),
                null
            );
            return new ValidationResult(null, List.of(ioErr), "");
        }
    }

    public static ValidationResult parseAndValidate(String content) {
        StressBenchConfig cfg = new StressBenchConfig();
        List<ConfigIssue> issues = new ArrayList<>();
        Map<String, Integer> seenKeyLine = new HashMap<>();
        String[] lines = content.split("\\r?\\n", -1);

        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String raw = lines[i];
            if (i == 0 && !raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
                raw = raw.substring(1);
            }
            StripResult stripped = stripCommentChecked(raw);
            if (stripped.unclosedQuote) {
                issues.add(new ConfigIssue(lineNo, "<syntax>", raw.trim(),
                    "引号未闭合", "Unclosed string quote", null));
                continue;
            }
            String line = stripped.text.trim();
            if (line.isEmpty()) continue;

            if (line.startsWith("[")) {
                if (!line.endsWith("]") || line.length() < 3) {
                    issues.add(new ConfigIssue(lineNo, "<section>", line,
                        "无效的分节标题格式，缺少闭合 ']'", "Invalid section header, missing closing ']'", null));
                    continue;
                }
                String sec = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.ROOT);
                if (!KNOWN_SECTIONS.contains(sec)) {
                    String sug = closestMatch(sec, KNOWN_SECTIONS);
                    issues.add(new ConfigIssue(lineNo, "[" + sec + "]", line,
                        "未知配置分节", "Unknown config section",
                        sug != null ? "[" + sug + "]" : null));
                }
                continue;
            }

            int eq = line.indexOf('=');
            if (eq <= 0) {
                issues.add(new ConfigIssue(lineNo, "<syntax>", line,
                    "缺少 '=' 或键名为空", "Missing '=' or empty key", null));
                continue;
            }
            String keyRaw = line.substring(0, eq).trim();
            String key = keyRaw.toLowerCase(Locale.ROOT);
            String valRaw = line.substring(eq + 1).trim();
            if (valRaw.isEmpty()) {
                issues.add(new ConfigIssue(lineNo, keyRaw, "",
                    "配置值为空", "Empty config value", null));
                continue;
            }

            Integer prevLine = seenKeyLine.putIfAbsent(key, lineNo);
            if (prevLine != null) {
                issues.add(new ConfigIssue(lineNo, keyRaw, valRaw,
                    "重复的配置键（已在第 " + prevLine + " 行定义）",
                    "Duplicate config key (already defined on line " + prevLine + ")",
                    null));
                continue;
            }

            String val = unquote(valRaw);
            applyEntryValidated(cfg, lineNo, key, valRaw, val, issues);
        }

        // Cross-field logical conflict checks (unified with command validation)
        if (cfg.defaultStartBots > cfg.defaultMaxBots) {
            int conflictLine = seenKeyLine.getOrDefault("default_max_bots",
                seenKeyLine.getOrDefault("default_start_bots", 0));
            issues.add(new ConfigIssue(
                conflictLine,
                "default_start_bots / default_max_bots",
                cfg.defaultStartBots + " > " + cfg.defaultMaxBots,
                String.format(Locale.ROOT, "起始假人数 (%d) 大于上限假人数 (%d)，存在人数冲突",
                    cfg.defaultStartBots, cfg.defaultMaxBots),
                String.format(Locale.ROOT, "default_start_bots (%d) exceeds default_max_bots (%d)",
                    cfg.defaultStartBots, cfg.defaultMaxBots),
                "default_max_bots >= " + cfg.defaultStartBots
            ));
        }
        if (cfg.optimalMinTps < cfg.acceptableMinTps) {
            int conflictLine = seenKeyLine.getOrDefault("optimal_min_tps",
                seenKeyLine.getOrDefault("acceptable_min_tps", 0));
            issues.add(new ConfigIssue(
                conflictLine,
                "optimal_min_tps / acceptable_min_tps",
                cfg.optimalMinTps + " < " + cfg.acceptableMinTps,
                String.format(Locale.ROOT, "流畅档最低 TPS (%.1f) 不能低于可用档最低 TPS (%.1f)",
                    cfg.optimalMinTps, cfg.acceptableMinTps),
                String.format(Locale.ROOT, "optimal_min_tps (%.1f) cannot be lower than acceptable_min_tps (%.1f)",
                    cfg.optimalMinTps, cfg.acceptableMinTps),
                null
            ));
        }

        String hash = sha256Hex(content);
        return new ValidationResult(issues.isEmpty() ? cfg : null, List.copyOf(issues), hash);
    }

    private static void applyEntryValidated(
        StressBenchConfig cfg,
        int lineNo,
        String key,
        String rawVal,
        String val,
        List<ConfigIssue> issues
    ) {
        switch (key) {
            case "default_start_bots" -> {
                Integer v = parseIntInRange(lineNo, key, rawVal, val, 1, 500, issues);
                if (v != null) cfg.defaultStartBots = v;
            }
            case "default_step_bots" -> {
                Integer v = parseIntInRange(lineNo, key, rawVal, val, 1, 200, issues);
                if (v != null) cfg.defaultStepBots = v;
            }
            case "default_max_bots" -> {
                Integer v = parseIntInRange(lineNo, key, rawVal, val, 1, 500, issues);
                if (v != null) cfg.defaultMaxBots = v;
            }
            case "default_hold_seconds" -> {
                Integer v = parseIntInRange(lineNo, key, rawVal, val, 5, 600, issues);
                if (v != null) cfg.defaultHoldSeconds = v;
            }
            case "default_warmup_seconds" -> {
                Integer v = parseIntInRange(lineNo, key, rawVal, val, 3, 120, issues);
                if (v != null) cfg.defaultWarmupSeconds = v;
            }
            case "samples_per_tier" -> {
                Integer v = parseIntInRange(lineNo, key, rawVal, val, 1, 5, issues);
                if (v != null) cfg.samplesPerTier = v;
            }
            case "preload_concurrency" -> {
                Integer v = parseIntInRange(lineNo, key, rawVal, val, 1, 4, issues);
                if (v != null) cfg.preloadConcurrency = v;
            }
            case "preload_timeout_seconds" -> {
                Integer v = parseIntInRange(lineNo, key, rawVal, val, 15, 300, issues);
                if (v != null) cfg.preloadTimeoutSeconds = v;
            }
            case "default_auto_stop_consecutive_overloads" -> {
                Integer v = parseIntInRange(lineNo, key, rawVal, val, 1, 10, issues);
                if (v != null) cfg.defaultAutoStopConsecutiveOverloads = v;
            }
            case "custom_confirm_timeout_seconds" -> {
                Integer v = parseIntInRange(lineNo, key, rawVal, val, 0, 3600, issues);
                if (v != null) cfg.customConfirmTimeoutSeconds = v;
            }
            case "optimal_max_mspt_p95" -> {
                Double v = parseDoubleInRange(lineNo, key, rawVal, val, 5.0, 100.0, issues);
                if (v != null) cfg.optimalMaxMsptP95 = v;
            }
            case "optimal_min_tps" -> {
                Double v = parseDoubleInRange(lineNo, key, rawVal, val, 5.0, 20.0, issues);
                if (v != null) cfg.optimalMinTps = v;
            }
            case "acceptable_max_mspt_avg" -> {
                Double v = parseDoubleInRange(lineNo, key, rawVal, val, 5.0, 200.0, issues);
                if (v != null) cfg.acceptableMaxMsptAvg = v;
            }
            case "acceptable_min_tps" -> {
                Double v = parseDoubleInRange(lineNo, key, rawVal, val, 1.0, 20.0, issues);
                if (v != null) cfg.acceptableMinTps = v;
            }
            case "custom_pause_on_overload" -> {
                Boolean b = parseStrictBool(lineNo, key, rawVal, val, issues);
                if (b != null) cfg.customPauseOnOverload = b;
            }
            case "allow_exceed_max_players" -> {
                Boolean b = parseStrictBool(lineNo, key, rawVal, val, issues);
                if (b != null) cfg.allowExceedMaxPlayers = b;
            }
            case "default_mode" -> {
                String lower = val.toLowerCase(Locale.ROOT);
                if (VALID_MODES.contains(lower)) {
                    cfg.defaultMode = lower;
                } else {
                    String sug = closestMatch(lower, VALID_MODES);
                    issues.add(new ConfigIssue(lineNo, key, val,
                        "无效的场景模式（可选: explore, idle, cluster, mixed）",
                        "Invalid scenario mode (allowed: explore, idle, cluster, mixed)",
                        sug));
                }
            }
            case "language" -> {
                String lower = val.toLowerCase(Locale.ROOT);
                if (VALID_LANGS.contains(lower)) {
                    cfg.language = lower;
                } else {
                    StressBenchI18n.Lang flex = StressBenchI18n.Lang.parseFlexible(lower);
                    String sug = flex != null ? flex.code : closestMatch(lower, VALID_LANGS);
                    issues.add(new ConfigIssue(lineNo, key, val,
                        "无效的语言设置（可选: zh_cn, en_us）",
                        "Invalid language setting (allowed: zh_cn, en_us)",
                        sug));
                }
            }
            case "modpack_id" -> {
                if (val.length() > 120) {
                    issues.add(new ConfigIssue(lineNo, key, val,
                        "整合包标识长度不能超过 120 个字符",
                        "modpack_id length must not exceed 120 characters",
                        null));
                } else {
                    cfg.modpackId = val;
                }
            }
            default -> {
                String sug = closestMatch(key, KNOWN_KEYS);
                issues.add(new ConfigIssue(lineNo, key, rawVal,
                    "未知配置键",
                    "Unknown config key",
                    sug));
            }
        }
    }

    private static Integer parseIntInRange(
        int lineNo, String key, String rawVal, String val, int min, int max, List<ConfigIssue> issues
    ) {
        try {
            int parsed = Integer.parseInt(val);
            if (parsed < min || parsed > max) {
                issues.add(new ConfigIssue(lineNo, key, rawVal,
                    String.format(Locale.ROOT, "数值越界（允许范围: %d ~ %d）", min, max),
                    String.format(Locale.ROOT, "Value out of range (allowed: %d..%d)", min, max),
                    min + " ~ " + max));
                return null;
            }
            return parsed;
        } catch (NumberFormatException e) {
            issues.add(new ConfigIssue(lineNo, key, rawVal,
                String.format(Locale.ROOT, "不是有效整数（允许范围: %d ~ %d）", min, max),
                String.format(Locale.ROOT, "Not a valid integer (allowed: %d..%d)", min, max),
                null));
            return null;
        }
    }

    private static Double parseDoubleInRange(
        int lineNo, String key, String rawVal, String val, double min, double max, List<ConfigIssue> issues
    ) {
        try {
            double parsed = Double.parseDouble(val);
            if (!Double.isFinite(parsed) || parsed < min || parsed > max) {
                issues.add(new ConfigIssue(lineNo, key, rawVal,
                    String.format(Locale.ROOT, "数值越界（允许范围: %.1f ~ %.1f）", min, max),
                    String.format(Locale.ROOT, "Value out of range (allowed: %.1f..%.1f)", min, max),
                    String.format(Locale.ROOT, "%.1f ~ %.1f", min, max)));
                return null;
            }
            return parsed;
        } catch (NumberFormatException e) {
            issues.add(new ConfigIssue(lineNo, key, rawVal,
                String.format(Locale.ROOT, "不是有效数字（允许范围: %.1f ~ %.1f）", min, max),
                String.format(Locale.ROOT, "Not a valid number (allowed: %.1f..%.1f)", min, max),
                null));
            return null;
        }
    }

    private static Boolean parseStrictBool(
        int lineNo, String key, String rawVal, String val, List<ConfigIssue> issues
    ) {
        if ("true".equalsIgnoreCase(val)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(val)) return Boolean.FALSE;
        String lower = val.toLowerCase(Locale.ROOT);
        String sug = ("1".equals(lower) || "yes".equals(lower) || "on".equals(lower))
            ? "true"
            : (("0".equals(lower) || "no".equals(lower) || "off".equals(lower))
                ? "false"
                : closestMatch(lower, List.of("true", "false")));
        issues.add(new ConfigIssue(lineNo, key, rawVal,
            "非法布尔值（必须为 true 或 false）",
            "Invalid boolean value (must be true or false)",
            sug != null ? sug : "true / false"));
        return null;
    }

    private static String unquote(String val) {
        if ((val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2)
            || (val.startsWith("'") && val.endsWith("'") && val.length() >= 2)) {
            return val.substring(1, val.length() - 1).trim();
        }
        return val;
    }

    private record StripResult(String text, boolean unclosedQuote) {}

    private static StripResult stripCommentChecked(String s) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && inDouble && i + 1 < s.length()) {
                i++;
                continue;
            }
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (!inSingle && !inDouble) {
                if (c == '#') {
                    return new StripResult(s.substring(0, i), false);
                }
                if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                    return new StripResult(s.substring(0, i), false);
                }
            }
        }
        return new StripResult(s, inSingle || inDouble);
    }

    static String closestMatch(String input, List<String> candidates) {
        if (input == null || input.isEmpty()) return null;
        String best = null;
        int bestDist = Integer.MAX_VALUE;
        for (String cand : candidates) {
            int d = levenshtein(input, cand);
            if (d < bestDist) {
                bestDist = d;
                best = cand;
            }
        }
        int threshold = Math.max(2, Math.min(5, (input.length() + 1) / 2));
        return (best != null && bestDist <= threshold) ? best : null;
    }

    static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] curr = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = (a.charAt(i - 1) == b.charAt(j - 1)) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[b.length()];
    }

    static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }

    public static String defaultTemplate() {
        return String.join("\n",
            "# StressBench " + TierMetrics.MOD_VERSION + " 压测服务端配置文件 (config/stressbench.toml)",
            "# 修改后无需重启，执行 /stresstest reload（或直接发起新测试）会完整校验后再生效",
            "# 配置出错时会明确指出行号、键和建议拼法，保留上次有效配置并阻止按有问题的配置启动",
            "",
            "[general]",
            "language = \"zh_cn\"             # 界面与报告语言: zh_cn (简体中文) / en_us (English)",
            "allow_exceed_max_players = false # 默认保护剩余玩家名额；专用测试服如需默认放行超额压测可设为 true",
            "modpack_id = \"\"                # 可选：自定义整合包/环境标识，会写入报告和历史对比元数据",
            "",
            "[default_ladder]",
            "# /stresstest start（不带参数）时的默认假人阶梯配置（遵循手选场景；用 /stresstest start config 强制使用 default_mode）",
            "default_start_bots = 10      # 起始假人数 (1~500，不得大于 default_max_bots)",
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
            "# 默认阶梯跑不动时：自动停止、清理假人并直接输出 CSV、Markdown 与离线 HTML 报告",
            "default_auto_stop_consecutive_overloads = 2  # 默认阶梯连续几档过载后自动停止并出表 (1~10)",
            "",
            "# 自定义阶梯 (/stresstest start <起始> <步进> <上限> <采样秒数> [预热秒数]) 过载时：",
            "# true  = 暂停加压并停止步行输入，等待确认（期间 5 秒紧急熔断持续生效）",
            "# false = 与默认阶梯一样直接按熔断规则自动停止并出表",
            "custom_pause_on_overload = true",
            "custom_confirm_timeout_seconds = 90  # 等待确认超时秒数，超时自动停止并清理 (0=不自动超时，但 5 秒紧急熔断仍生效)",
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
