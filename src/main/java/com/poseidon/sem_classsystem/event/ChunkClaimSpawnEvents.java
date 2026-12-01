package com.poseidon.sem_classsystem.event;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.entity.BhqUnitEntity;
import com.poseidon.sem_classsystem.entity.TerroristUnitEntity;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.world.PlayerChunkClaims;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.MobSpawnEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.nekoyuni.SimpleEnemyMod.config.common.FactionsConfig;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.RUunitEntity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.USunitEntity;

// Player-claimed chunks act as protected player bases: prevent hostile mobs
// (vanilla monsters, modded Enemy mobs, and hostile RU/US/Insurgent units)
// from spawning inside claimed chunks, while leaving recruited allies
// (PMC/BHQ), VDF village militia, passive mobs, and manual spawn eggs/commands
// intact. Also keeps natural hostile SEM unit spawns at least 3 chunks (48 blocks)
// away from players so squads never materialize right next to you.
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ChunkClaimSpawnEvents {

    private static final String NBT_ALLOW_CLAIMED_SPAWN = "semcs_allow_claimed_spawn";
    private static final double MIN_HOSTILE_UNIT_SPAWN_DIST_SQ = 48.0D * 48.0D; // 3 chunks

    private ChunkClaimSpawnEvents() {
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onPositionCheck(MobSpawnEvent.PositionCheck event) {
        if (isManualSpawn(event.getSpawnType()) || !isHostileMob(event.getEntity())) {
            return;
        }
        ServerLevel level = event.getLevel().getLevel();
        BlockPos pos = BlockPos.containing(event.getX(), event.getY(), event.getZ());
        if (PlayerChunkClaims.isClaimedAt(level, pos)) {
            event.setResult(Event.Result.DENY);
            return;
        }
        if (event.getSpawnType() == MobSpawnType.NATURAL && event.getEntity() instanceof AbstractUnit) {
            for (ServerPlayer p : level.players()) {
                if (p.isSpectator()) {
                    continue;
                }
                double dx = p.getX() - event.getX();
                double dz = p.getZ() - event.getZ();
                if (dx * dx + dz * dz < MIN_HOSTILE_UNIT_SPAWN_DIST_SQ) {
                    event.setResult(Event.Result.DENY);
                    return;
                }
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onFinalizeSpawn(MobSpawnEvent.FinalizeSpawn event) {
        Mob mob = event.getEntity();
        if (isManualSpawn(event.getSpawnType())) {
            mob.getPersistentData().putBoolean(NBT_ALLOW_CLAIMED_SPAWN, true);
            return;
        }
        if (!isHostileMob(mob)) {
            return;
        }
        ServerLevel level = event.getLevel().getLevel();
        BlockPos pos = BlockPos.containing(event.getX(), event.getY(), event.getZ());
        if (PlayerChunkClaims.isClaimedAt(level, pos)) {
            event.setSpawnCancelled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || event.loadedFromDisk()) {
            return;
        }
        if (!(event.getLevel() instanceof ServerLevel level) || !(event.getEntity() instanceof Mob mob)) {
            return;
        }
        if (mob.getPersistentData().getBoolean(NBT_ALLOW_CLAIMED_SPAWN)) {
            mob.getPersistentData().remove(NBT_ALLOW_CLAIMED_SPAWN);
            return;
        }
        if (isHostileMob(mob) && PlayerChunkClaims.isClaimedAt(level, mob.blockPosition())) {
            event.setCanceled(true);
        }
    }

    public static boolean isHostileMob(Mob mob) {
        if (mob instanceof PmcUnitEntity || mob instanceof BhqUnitEntity || mob instanceof VdfUnitEntity) {
            return false;
        }
        if (mob instanceof RUunitEntity) {
            return !Boolean.TRUE.equals(FactionsConfig.RU_UNITS_FRIENDLY.get());
        }
        if (mob instanceof USunitEntity) {
            return !Boolean.TRUE.equals(FactionsConfig.US_UNITS_FRIENDLY.get());
        }
        if (mob instanceof TerroristUnitEntity) {
            return true;
        }
        return mob instanceof Enemy || mob.getType().getCategory() == MobCategory.MONSTER;
    }

    private static boolean isManualSpawn(MobSpawnType type) {
        return type == MobSpawnType.SPAWN_EGG
                || type == MobSpawnType.COMMAND
                || type == MobSpawnType.DISPENSER;
    }
}
