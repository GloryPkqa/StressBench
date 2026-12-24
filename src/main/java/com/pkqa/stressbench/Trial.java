package com.pkqa.stressbench;

import java.util.ArrayList;

/** Independent observations for one sampling window. Negative alert counts mean unavailable. */
record Trial(int round, boolean complete, int minimumBots, int walkers, int moved,
             double meanDistance, int flyEvents, int flyBots, int afkBots, int externalFakes,
             double[] gaps, AlertMonitor.Counts warmup, int afkSeen) {
    boolean contaminated() { return flyEvents > 0 || warmup.flyEvents() > 0 || afkSeen > 0 || externalFakes > 0; }
    boolean stationaryRun() { return walkers > 0 && moved == 0; }

    String issues(int target, int realPlayers) {
        return issues(target, realPlayers, StressBenchI18n.Lang.ZH_CN);
    }

    String issues(int target, int realPlayers, StressBenchI18n.Lang lang) {
        boolean en = (lang == StressBenchI18n.Lang.EN_US);
        var issues = new ArrayList<String>();
        if (!complete) issues.add(en ? "Truncated sampling" : "采样中断");
        if (minimumBots < target) issues.add(en ? "Bot count shortfall" : "人数不足");
        if (walkers > moved) issues.add(en ? "Low walker displacement" : "位移不足");
        if (warmup.flyEvents() > 0) issues.add(en ? "Warmup fly alerts" : "预热飞行告警");
        if (warmup.afkBots() > 0) issues.add(en ? "Warmup AFK" : "预热挂机");
        if (afkSeen > 0 && afkBots <= 0 && warmup.afkBots() <= 0) {
            issues.add(en ? "Previously AFK" : "此前出现过挂机");
        }
        if (flyEvents > 0) issues.add(en ? "Fly alerts" : "飞行告警");
        if (afkBots > 0) issues.add(en ? "AFK" : "挂机");
        if (realPlayers > 0) issues.add(en ? "Real player(s) online" : "真人在线");
        if (externalFakes > 0) issues.add(en ? "Other fake bots online" : "其他假人在线");
        if (issues.isEmpty()) return en ? "None observed" : "未观察到异常";
        return String.join(en ? ", " : "、", issues);
    }
}
