package com.pkqa.stressbench;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Pure server-side localization for Simplified Chinese (zh_cn) and English (en_us)
 * with graceful fallback to zh_cn and finally to the raw key.
 */
final class StressBenchI18n {

    enum Lang {
        ZH_CN("zh_cn"),
        EN_US("en_us");

        final String code;
        Lang(String code) { this.code = code; }

        boolean isEnglish() { return this == EN_US; }

        static Lang parseFlexible(String raw) {
            if (raw == null) return null;
            String s = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
            return switch (s) {
                case "zh_cn", "zh", "cn", "chinese", "zh_hans" -> ZH_CN;
                case "en_us", "en", "us", "english" -> EN_US;
                default -> null;
            };
        }

        static Lang parseStrict(String raw) {
            if (raw == null) return null;
            String s = raw.trim().toLowerCase(Locale.ROOT);
            if ("zh_cn".equals(s)) return ZH_CN;
            if ("en_us".equals(s)) return EN_US;
            return null;
        }
    }

    private static final Map<Lang, Properties> BUNDLES = new EnumMap<>(Lang.class);

    static {
        BUNDLES.put(Lang.ZH_CN, loadBundle("/stressbench/lang/zh_cn.properties"));
        BUNDLES.put(Lang.EN_US, loadBundle("/stressbench/lang/en_us.properties"));
    }

    private static Properties loadBundle(String resourcePath) {
        Properties props = new Properties();
        try (InputStream in = StressBenchI18n.class.getResourceAsStream(resourcePath)) {
            if (in != null) {
                try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                    props.load(reader);
                }
            }
        } catch (Exception ignored) {
        }
        return props;
    }

    static String raw(Lang lang, String key) {
        Lang effective = lang != null ? lang : Lang.ZH_CN;
        Properties primary = BUNDLES.get(effective);
        if (primary != null) {
            String v = primary.getProperty(key);
            if (v != null) return v;
        }
        if (effective != Lang.ZH_CN) {
            Properties fallback = BUNDLES.get(Lang.ZH_CN);
            if (fallback != null) {
                String v = fallback.getProperty(key);
                if (v != null) return v;
            }
        }
        return key;
    }

    static String t(Lang lang, String key, Object... args) {
        String template = raw(lang, key);
        if (args == null || args.length == 0) return template;
        try {
            return String.format(Locale.ROOT, template, args);
        } catch (Exception e) {
            return template;
        }
    }

    static String pick(Lang lang, String zh, String en) {
        return (lang == Lang.EN_US) ? en : zh;
    }

    static Set<String> keys(Lang lang) {
        Properties p = BUNDLES.get(lang);
        return p == null ? Set.of() : Collections.unmodifiableSet(p.stringPropertyNames());
    }

    static String formatDuration(Lang lang, long totalSeconds) {
        long sec = Math.max(0L, totalSeconds);
        long hours = sec / 3600L;
        long mins = (sec % 3600L) / 60L;
        long rem = sec % 60L;
        if (lang == Lang.EN_US) {
            if (hours > 0) return String.format(Locale.ROOT, "%dh %02dm %02ds", hours, mins, rem);
            if (mins > 0) return String.format(Locale.ROOT, "%dm %02ds", mins, rem);
            return rem + "s";
        }
        if (hours > 0) return String.format(Locale.ROOT, "%d 小时 %d 分 %d 秒", hours, mins, rem);
        if (mins > 0) return String.format(Locale.ROOT, "%d 分 %02d 秒", mins, rem);
        return rem + " 秒";
    }
}
