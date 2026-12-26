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
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

final class GroundBot {
    final EntityPlayerMPFake player;
    final Scenario.Route route;
    private final EntityPlayerActionPack input;
    private double startX, startZ;
    private final WalkingGuide guide;
    private final WalkingGuide.Terrain terrain = this::stepHeight;
    private boolean walking;

    GroundBot(EntityPlayerMPFake player, Scenario.Route route) {
        this.player = player;
        this.route = route;
        input = ((ServerPlayerInterface) player).getActionPack();
        player.setNoGravity(false);
        player.getAbilities().flying = false;
        guide = new WalkingGuide(route.yaw(), route.phase());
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
        guide.pause();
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
        if ((tick + route.phase()) % 5 == 0) {
            walking = guide.update(player.getX(), player.getBlockY(), player.getZ(), terrain);
            if (walking) input.look(guide.heading(), 0).setForward(1.0f);
            else input.stopMovement();
        }
        player.setJumping(player.isInWater() || (walking && player.horizontalCollision));
    }

    // Consult loaded chunks only. Probe three blocks ahead for walls, cliffs and headroom.
    // Collision shapes here are conservative hints. Vanilla movement still handles collisions.
    private int stepHeight(int x, int y, int z) {
        ServerLevel level = player.serverLevel();
        LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) return WalkingGuide.BLOCKED;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, y, z);
        if (!level.getWorldBorder().isWithinBounds(pos)) return WalkingGuide.BLOCKED;
        int open = 0;
        for (int h = y + 2; h >= y - 2; h--) {
            pos.setY(h);
            var block = chunk.getBlockState(pos);
            if (block.is(Blocks.POWDER_SNOW) || block.is(Blocks.FIRE) || block.is(Blocks.MAGMA_BLOCK)
                    || block.is(Blocks.CACTUS) || block.getFluidState().is(FluidTags.LAVA)) return WalkingGuide.BLOCKED;
            if (block.getFluidState().is(FluidTags.WATER)) {
                return open >= 2 ? h + 1 : WalkingGuide.BLOCKED;
            }
            if (block.getCollisionShape(EmptyBlockGetter.INSTANCE, pos).isEmpty()) {
                open++;
            } else if (open >= 2) {
                return h + 1;
            } else {
                open = 0;
            }
        }
        return WalkingGuide.BLOCKED;
    }

    private void protect() {
        player.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 200, 4, true, false));
        player.addEffect(new MobEffectInstance(MobEffects.SATURATION, 200, 4, true, false));
        player.addEffect(new MobEffectInstance(MobEffects.WATER_BREATHING, 200, 0, true, false));
    }
}
