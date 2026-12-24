package com.pkqa.stressbench;

/** Independent observations for one sampling window. Negative alert counts mean unavailable. */
record Trial(int round, boolean complete, int minimumBots, int walkers, int moved,
             double meanDistance, int flyEvents, int flyBots, int afkBots, int externalFakes,
             double[] gaps, AlertMonitor.Counts warmup, int afkSeen) {
    boolean contaminated() { return flyEvents > 0 || warmup.flyEvents() > 0 || afkSeen > 0 || externalFakes > 0; }
    boolean stationaryRun() { return walkers > 0 && moved == 0; }
    String issues(int target, int realPlayers) {
        var issues = new java.util.ArrayList<String>();
        if (!complete) issues.add("采样中断");
        if (minimumBots < target) issues.add("人数不足");
        if (walkers > moved) issues.add("位移不足");
        if (warmup.flyEvents() > 0) issues.add("预热飞行告警");
        if (warmup.afkBots() > 0) issues.add("预热挂机");
        if (afkSeen > 0 && afkBots <= 0 && warmup.afkBots() <= 0) issues.add("此前出现过挂机");
        if (flyEvents > 0) issues.add("飞行告警");
        if (afkBots > 0) issues.add("挂机");
        if (realPlayers > 0) issues.add("真人在线");
        if (externalFakes > 0) issues.add("其他假人在线");
        return issues.isEmpty() ? "未观察到异常" : String.join("、", issues);
    }
}
