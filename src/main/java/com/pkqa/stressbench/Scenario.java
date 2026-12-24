package com.pkqa.stressbench;

import java.util.Locale;

/** Layout and motion decisions are deterministic for a given scenario and bot index. */
enum Scenario {
    EXPLORE("分散步行", true),
    IDLE("分散驻留", false),
    CLUSTER("聚集驻留", false),
    MIXED("混合步行与驻留", true);

    static final double GOLDEN_ANGLE = 2.399963229728653;
    final String key = name().toLowerCase(Locale.ROOT);
    final String desc;
    final boolean explores;

    Scenario(String desc, boolean explores) {
        this.desc = desc;
        this.explores = explores;
    }

    String displayName() { return desc + " (" + key + ")"; }

    static Scenario parse(String key) {
        for (Scenario scenario : values()) if (scenario.key.equalsIgnoreCase(key)) return scenario;
        throw new IllegalArgumentException("Unknown scenario: " + key);
    }

    record Route(int x, int z, double angle, boolean walking, int phase) {
        float yaw() { return (float) Math.toDegrees(angle) - 90f; }
    }

    Route route(int index, int spawnX, int spawnZ) {
        boolean walking = this == EXPLORE || (this == MIXED && index % 2 == 1);
        boolean clustered = this == CLUSTER || (this == MIXED && !walking);
        int position = clustered && this == MIXED ? index / 2 : index;
        double angle = position * GOLDEN_ANGLE;
        double radius = clustered ? 3.5 * Math.sqrt(position) : 500 + 260 * Math.sqrt(position);
        int x = (clustered ? spawnX : 0) + (int) Math.floor(Math.cos(angle) * radius);
        int z = (clustered ? spawnZ : 0) + (int) Math.floor(Math.sin(angle) * radius);
        return new Route(x, z, angle, walking, (index * 7) % 20);
    }
}
