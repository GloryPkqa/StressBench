package com.pkqa.stressbench;

import java.util.ArrayList;

/** Independent observations for one sampling window. Negative alert counts mean unavailable. */
record Trial(
    int round,
    boolean complete,
    int minimumBots,
    int walkers,
    int moved,
    double meanDistance,
    int flyEvents,
    int flyBots,
    int afkBots,
    int externalFakes,
    double[] gaps,
    AlertMonitor.Counts warmup,
    int afkSeen,
    AlertMonitor.AfkKind holdAfkKind,
    AlertMonitor.AfkKind everAfkKind
) {
    Trial {
        if (holdAfkKind == null) {
            holdAfkKind = AlertMonitor.AfkKind.fromCountOnly(afkBots);
        }
        if (everAfkKind == null) {
            everAfkKind = AlertMonitor.AfkKind.fromCountOnly(afkSeen);
        }
    }

    Trial(
        int round,
        boolean complete,
        int minimumBots,
        int walkers,
        int moved,
        double meanDistance,
        int flyEvents,
        int flyBots,
        int afkBots,
        int externalFakes,
        double[] gaps,
        AlertMonitor.Counts warmup,
        int afkSeen
    ) {
        this(
            round, complete, minimumBots, walkers, moved, meanDistance,
            flyEvents, flyBots, afkBots, externalFakes, gaps, warmup, afkSeen,
            AlertMonitor.AfkKind.fromCountOnly(afkBots),
            AlertMonitor.AfkKind.fromCountOnly(afkSeen)
        );
    }

    boolean contaminated() {
        return flyEvents > 0 || warmup.flyEvents() > 0 || afkSeen > 0 || externalFakes > 0;
    }

    boolean stationaryRun() {
        return walkers > 0 && moved == 0;
    }

    String issues(int target, int realPlayers) {
        return issues(target, realPlayers, StressBenchI18n.Lang.ZH_CN);
    }

    String issues(int target, int realPlayers, StressBenchI18n.Lang lang) {
        boolean en = (lang == StressBenchI18n.Lang.EN_US);
        var issues = new ArrayList<String>();
        if (!complete) issues.add(en ? "Truncated sampling" : "采样中断");
        if (minimumBots < target) issues.add(en ? "Bot count shortfall" : "人数不足");
        if (walkers > moved) {
            issues.add(en
                ? ("Low walker displacement (" + moved + "/" + walkers + " moved)")
                : ("步行位移不足(" + moved + "/" + walkers + " 达标)"));
        }
        if (warmup.flyEvents() > 0) issues.add(en ? "Warmup fly alerts" : "预热飞行告警");
        if (warmup.afkBots() > 0) {
            issues.add(warmupAfkText(warmup.afkKind(), en));
        }
        if (afkSeen > 0 && afkBots <= 0 && warmup.afkBots() <= 0) {
            issues.add(priorAfkText(everAfkKind, en));
        }
        if (flyEvents > 0) issues.add(en ? "Fly alerts" : "飞行告警");
        if (afkBots > 0) {
            issues.add(holdAfkText(holdAfkKind, en));
        }
        if (realPlayers > 0) issues.add(en ? "Real player(s) online" : "真人在线");
        if (externalFakes > 0) issues.add(en ? "Other fake bots online" : "其他假人在线");
        if (issues.isEmpty()) return en ? "None observed" : "未观察到异常";
        return String.join(en ? ", " : "、", issues);
    }

    private static String warmupAfkText(AlertMonitor.AfkKind kind, boolean en) {
        return switch (kind) {
            case STATIONARY_ONLY -> en ? "Stationary bot warmup AFK" : "驻留假人预热挂机(AFK)";
            case WALKING_ONLY -> en ? "Walking bot warmup AFK" : "步行假人预热挂机(AFK)";
            case BOTH -> en ? "Walking & stationary bot warmup AFK" : "步行与驻留假人预热挂机(AFK)";
            default -> en ? "Warmup AFK" : "预热挂机(AFK)";
        };
    }

    private static String holdAfkText(AlertMonitor.AfkKind kind, boolean en) {
        return switch (kind) {
            case STATIONARY_ONLY -> en ? "Stationary bot AFK" : "驻留假人挂机(AFK)";
            case WALKING_ONLY -> en ? "Walking bot AFK" : "步行假人挂机(AFK)";
            case BOTH -> en ? "Walking & stationary bot AFK" : "步行与驻留假人挂机(AFK)";
            default -> en ? "AFK" : "挂机(AFK)";
        };
    }

    private static String priorAfkText(AlertMonitor.AfkKind kind, boolean en) {
        return switch (kind) {
            case STATIONARY_ONLY -> en ? "Prior stationary bot AFK" : "此前驻留假人挂机(AFK)";
            case WALKING_ONLY -> en ? "Prior walking bot AFK" : "此前步行假人挂机(AFK)";
            case BOTH -> en ? "Prior walking & stationary bot AFK" : "此前步行与驻留假人挂机(AFK)";
            default -> en ? "Previously AFK" : "此前出现过挂机(AFK)";
        };
    }
}
