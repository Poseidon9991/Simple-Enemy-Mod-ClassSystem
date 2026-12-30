package com.poseidon.sem_classsystem.entity.ai;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.bridge.ILodUnit;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingChangeTargetEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import java.util.List;

// Distance-based AI level-of-detail manager for SEM & VDF units.
// Far from every player, GoalSelector.tick() runs every 4 or 8 ticks instead of every 2
// (skipped ticks still run tickRunningGoals(false) just like vanilla odd ticks so navigation,
// movement, physics, and damage stay untouched). Units wake instantly on hurt or new targets.
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID)
public final class UnitLod {

    private static final long STALE_TICKS = 100L;
    private static final int REBUILD_INTERVAL_TICKS = 20;

    private static volatile boolean enabled = true;
    private static volatile int nearBlocks = 96;
    private static volatile int farBlocks = 192;
    private static volatile int midStride = 4;
    private static volatile int farStride = 8;
    private static volatile int wakeTicks = 40;

    private UnitLod() {}

    public static boolean due(Mob mob) {
        if (!enabled || !(mob instanceof ILodUnit lod)) return true;
        byte tier = lod.semcs$lodTier();
        if (tier == UnitLodPolicy.FULL) return true;
        long now = mob.level().getGameTime();
        if (now - lod.semcs$lodStamp() > STALE_TICKS || now < lod.semcs$lodWakeUntil()) {
            return true;
        }
        MinecraftServer server = mob.getServer();
        if (server == null) return true;
        int stride = UnitLodPolicy.strideFor(tier, midStride, farStride);
        return UnitLodPolicy.due(server.getTickCount(), mob.getId(), stride);
    }

    public static void wake(Mob mob) {
        if (!enabled || wakeTicks <= 0 || !(mob instanceof ILodUnit lod)) return;
        if (lod.semcs$lodTier() == UnitLodPolicy.FULL) return;
        long until = mob.level().getGameTime() + wakeTicks;
        if (until > lod.semcs$lodWakeUntil()) {
            lod.semcs$setLodWakeUntil(until);
        }
    }

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel sl)) return;
        long now = sl.getGameTime();
        if (now % REBUILD_INTERVAL_TICKS != 0L) return;

        refreshConfig();
        if (!enabled) return;

        List<ServerPlayer> players = sl.players();
        double near = nearBlocks;
        double far = farBlocks;

        for (Entity e : sl.getAllEntities()) {
            if (!(e instanceof Mob mob) || !(mob instanceof ILodUnit lod) || !mob.isAlive()) continue;
            boolean exempt = isExempt(mob);
            double bestSq = Double.MAX_VALUE;
            boolean hasPlayer = false;
            if (!exempt) {
                for (ServerPlayer p : players) {
                    if (p.isSpectator()) continue;
                    double dx = p.getX() - mob.getX();
                    double dz = p.getZ() - mob.getZ();
                    double dSq = dx * dx + dz * dz;
                    if (dSq < bestSq) bestSq = dSq;
                    hasPlayer = true;
                }
            }
            byte tier = UnitLodPolicy.tierFor(bestSq, near, far, exempt, hasPlayer);
            lod.semcs$setLod(tier, now);
        }
    }

    // Never throttle mounted vehicle crews or actively commanded/boarding/claimed PMCs.
    private static boolean isExempt(Mob mob) {
        if (mob.isPassenger()) return true;
        if (mob instanceof PmcUnitEntity pmc && pmc.getOwnerUUID() != null) {
            OrderType order = pmc.getOrder();
            if (order == OrderType.MOVE_TO_POSITION
                    || order == OrderType.FOLLOW_COMMANDER
                    || order == OrderType.ATTACK_THAT_TARGET) {
                return true;
            }
            var tag = pmc.getPersistentData();
            if (tag.hasUUID("semcs_veh_uuid")
                    || tag.hasUUID("semcs_mortar_uuid")
                    || tag.hasUUID("semcs_type63_uuid")
                    || tag.hasUUID("semcs_drone_uuid")
                    || tag.hasUUID("semcs_ucav_uuid")) {
                return true;
            }
        }
        return false;
    }

    @SubscribeEvent
    public static void onHurt(LivingHurtEvent event) {
        if (event.getEntity() instanceof Mob mob && mob instanceof ILodUnit && !mob.level().isClientSide()) {
            wake(mob);
        }
    }

    @SubscribeEvent
    public static void onTargetChanged(LivingChangeTargetEvent event) {
        LivingEntity next = event.getNewTarget();
        if (next == null) return;
        if (event.getEntity() instanceof Mob mob && mob instanceof ILodUnit lod && !mob.level().isClientSide()) {
            if (lod.semcs$lodWakeTargetId() != next.getId()) {
                lod.semcs$setLodWakeTargetId(next.getId());
                wake(mob);
            }
        }
    }

    private static void refreshConfig() {
        enabled = ClassSystemConfig.perfUnitLodEnabled();
        nearBlocks = ClassSystemConfig.perfUnitLodNearBlocks();
        farBlocks = ClassSystemConfig.perfUnitLodFarBlocks();
        midStride = UnitLodPolicy.normaliseStride(ClassSystemConfig.perfUnitLodMidStride());
        farStride = UnitLodPolicy.normaliseStride(ClassSystemConfig.perfUnitLodFarStride());
        wakeTicks = ClassSystemConfig.perfUnitLodWakeTicks();
    }
}
