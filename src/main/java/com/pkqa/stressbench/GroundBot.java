package com.pkqa.stressbench;

import carpet.fakes.ServerPlayerInterface;
import carpet.helpers.EntityPlayerActionPack;
import carpet.patches.EntityPlayerMPFake;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

final class GroundBot {
    final EntityPlayerMPFake player;
    final Scenario.Route route;
    private final EntityPlayerActionPack input;
    private double startX, startZ, previousX, previousZ;
    private int turns;
    private float heading;
    private boolean walking;

    GroundBot(EntityPlayerMPFake player, Scenario.Route route) {
        this.player = player;
        this.route = route;
        input = ((ServerPlayerInterface) player).getActionPack();
        player.setNoGravity(false);
        player.getAbilities().flying = false;
        previousX = player.getX();
        previousZ = player.getZ();
        heading = route.yaw();
        pause();
        protect();
    }

    // Search the starting chunk only. Ocean starts use the water surface if no dry land is available.
    static BlockPos landing(ServerLevel level, Scenario.Route route, LevelChunk chunk) {
        BlockPos dry = null, water = null;
        int dryDistance = Integer.MAX_VALUE, waterDistance = Integer.MAX_VALUE;
        for (int dx = -15; dx <= 15; dx++) {
            for (int dz = -15; dz <= 15; dz++) {
                int x = route.x() + dx, z = route.z() + dz;
                int distance = dx * dx + dz * dz;
                if (distance >= dryDistance || (x >> 4) != (route.x() >> 4) || (z >> 4) != (route.z() >> 4)) continue;
                int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x & 15, z & 15) + 1;
                if (y <= level.getMinBuildHeight() || y + 1 >= level.getMaxBuildHeight()) continue;
                BlockPos pos = new BlockPos(x, y, z);
                if (!level.getWorldBorder().isWithinBounds(pos)) continue;
                var floor = chunk.getBlockState(pos.below());
                boolean wet = floor.getFluidState().is(FluidTags.WATER);
                if (wet ? distance >= waterDistance :
                    !floor.getFluidState().isEmpty() || !floor.isFaceSturdy(level, pos.below(), Direction.UP)) continue;
                if (!level.noCollision(new AABB(x + .2, y, z + .2, x + .8, y + 1.8, z + .8))) continue;
                if (wet) { water = pos; waterDistance = distance; }
                else { dry = pos; dryDistance = distance; }
            }
        }
        if (dry == null && water == null) throw new IllegalStateException("起始区块没有合适落点");
        return dry != null ? dry : water;
    }

    void beginSample() {
        startX = player.getX();
        startZ = player.getZ();
    }

    double displacement() {
        return Math.hypot(player.getX() - startX, player.getZ() - startZ);
    }

    void pause() {
        input.stopMovement();
        player.zza = player.xxa = 0;
        player.setJumping(false);
        walking = false;
    }

    void tick(int tick, boolean paused) {
        if ((tick + route.phase()) % 80 == 0) protect();
        if (paused || !route.walking()) {
            if (walking) pause();
            player.setJumping(player.isInWater());
            return;
        }
        if (tick % 20 == route.phase()) {
            if (walking && Math.hypot(player.getX() - previousX, player.getZ() - previousZ) < 0.8) {
                turns++;
                heading = route.yaw() + (turns % 2 == 0 ? 1 : -1) * (45 + (turns % 3) * 35);
            } else {
                heading = route.yaw();
            }
            input.look(heading, 0).setForward(1.0f);
            previousX = player.getX();
            previousZ = player.getZ();
            walking = true;
        }
        player.setJumping(player.isInWater() || (walking && player.horizontalCollision));
    }

    private void protect() {
        player.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 200, 4, true, false));
        player.addEffect(new MobEffectInstance(MobEffects.SATURATION, 200, 4, true, false));
        player.addEffect(new MobEffectInstance(MobEffects.WATER_BREATHING, 200, 0, true, false));
    }
}
