// Event package - procedural desert patrol spawning matching SEM's RU/US patrol conditions
package com.poseidon.sem_classsystem.event;

import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.TerroristUnitEntity;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.common.Tags;
import net.nekoyuni.SimpleEnemyMod.config.common.EventSpawnConfig;
import net.nekoyuni.SimpleEnemyMod.procedural.events.system.DynamicEvent;
import net.nekoyuni.SimpleEnemyMod.spawn.utils.SpawnHelper;

/**
 * Spawns Terrorist Insurgent patrols through SEM's cooldown-gated DynamicEvent
 * system (same chance, escalation, distance, and squad size as RU/US patrols),
 * restricted to desert biomes (#forge:is_desert).
 */
public class TerroristPatrolEvent extends DynamicEvent {

    public TerroristPatrolEvent() {
        super("terrorist_desert_patrol");
    }

    @Override
    public double getBaseChance() {
        return EventSpawnConfig.PATROL_BASE_CHANCE.get();
    }

    @Override
    public double getFailureMultiplier() {
        return EventSpawnConfig.PATROL_FAILURE_MULTIPLIER.get();
    }

    @Override
    public int getMinDistance() {
        return 48; // 3 chunks
    }

    @Override
    public int getMaxDistance() {
        return 96; // 6 chunks
    }

    @Override
    public boolean canExecute(ServerLevel level, ServerPlayer player) {
        return ClassSystemConfig.terroristNaturalSpawnsEnabled();
    }

    @Override
    public double getBiomeModifier(ServerLevel level, BlockPos pos) {
        return level.getBiome(pos).is(Tags.Biomes.IS_DESERT) ? 1.0D : 0.0D;
    }

    @Override
    public boolean execute(ServerLevel level, ServerPlayer player, BlockPos pos) {
        if (!ClassSystemConfig.terroristNaturalSpawnsEnabled()
                || !level.getBiome(pos).is(Tags.Biomes.IS_DESERT)
                || !SpawnHelper.isValidSpawn(level, pos)) {
            return false;
        }

        int minSize = EventSpawnConfig.PATROL_MIN_SIZE.get();
        int maxSize = EventSpawnConfig.PATROL_MAX_SIZE.get();
        int count = minSize + level.random.nextInt(Math.max(1, maxSize - minSize + 1));

        for (int i = 0; i <= count; i++) {
            spawnInsurgent(level, pos);
        }
        return true;
    }

    private void spawnInsurgent(ServerLevel level, BlockPos center) {
        double dx = (level.random.nextDouble() - 0.5D) * 4.0D;
        double dz = (level.random.nextDouble() - 0.5D) * 4.0D;
        int sx = (int) Math.floor(center.getX() + 0.5D + dx);
        int sz = (int) Math.floor(center.getZ() + 0.5D + dz);
        int sy = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sx, sz);
        BlockPos spawnPos = new BlockPos(sx, sy, sz);

        TerroristUnitEntity unit = SemcsRegistries.TERRORIST_UNIT.get().create(level);
        if (unit == null) {
            return;
        }
        unit.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                level.random.nextFloat() * 360.0F, 0.0F);
        unit.finalizeSpawn(level, level.getCurrentDifficultyAt(spawnPos), MobSpawnType.EVENT, null, null);
        level.addFreshEntity(unit);
    }
}
