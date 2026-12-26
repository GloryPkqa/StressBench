package com.pkqa.stressbench;

/** Local direction choice for walkers. Only queried at staggered 5-tick intervals. */
final class WalkingGuide {
    static final int BLOCKED = Integer.MIN_VALUE;
    private static final int[] OFFSETS = {0, 45, -45, 90, -90, 135, -135, 180};

    interface Terrain {
        /** Return a reachable foot height, or BLOCKED for unloaded/unsafe terrain. */
        int step(int x, int fromY, int z);
    }

    private final float routeYaw;
    private final int side;
    private float yaw;
    private int detour;
    private int samples;
    private double anchorX, anchorZ;

    WalkingGuide(float routeYaw, int phase) {
        this.routeYaw = yaw = routeYaw;
        side = phase % 2 == 0 ? 1 : -1;
    }

    float heading() { return yaw; }

    void pause() {
        samples = 0;
    }

    boolean update(double x, int y, double z, Terrain terrain) {
        if (samples == 0) {
            anchorX = x;
            anchorZ = z;
        } else if (samples == 4) {
            double dx = x - anchorX;
            double dz = z - anchorZ;
            if (dx * dx + dz * dz < 0.64) {
                // A fence, an entity, or a corner may trap the player even when a ray looks free.
                yaw += side * 105;
                detour = 16;
            }
            anchorX = x;
            anchorZ = z;
            samples = 0;
        }
        samples++;
        float preferred = detour > 0 ? yaw : routeYaw;
        if (detour > 0) detour--;
        for (int offset : OFFSETS) {
            float candidate = preferred + side * offset;
            if (!clear(x, y, z, candidate, terrain)) continue;
            if (offset != 0) detour = 16;
            yaw = candidate;
            return true;
        }
        return false;
    }

    private static boolean clear(double x, int y, double z, float yaw, Terrain terrain) {
        double radians = Math.toRadians(yaw);
        double dx = -Math.sin(radians), dz = Math.cos(radians);
        for (int i = 1; i <= 3; i++) {
            int next = terrain.step((int) Math.floor(x + dx * i), y, (int) Math.floor(z + dz * i));
            if (next == BLOCKED) return false;
            y = next;
        }
        return true;
    }
}
