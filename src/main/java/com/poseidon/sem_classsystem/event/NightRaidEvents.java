// Event package - scheduled night ambush raids on players
package com.poseidon.sem_classsystem.event;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.block.CommsRadarBlockEntity;
import com.poseidon.sem_classsystem.block.GuardPostBlockEntity;
import com.poseidon.sem_classsystem.bridge.IClassifiedUnit;
import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.TerroristUnitEntity;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.network.PacketRaidPing;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import com.poseidon.sem_classsystem.world.PlayerChunkClaims;
import com.poseidon.sem_classsystem.world.RaidSavedData;
import com.poseidon.sem_classsystem.world.RaidSavedData.RaidRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;
import net.nekoyuni.SimpleEnemyMod.config.common.FactionsConfig;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import net.nekoyuni.SimpleEnemyMod.registry.ModEntities;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Night raid director: each night every player rolls the configured chance
// once; on success a multi-wave hostile force (RU, US, or Terrorist Insurgents)
// is scheduled and spawns outside any player-claimed chunks (~half a chunk beyond
// the local claim border), converging on the player's position. Active raids
// persist in RaidSavedData across restarts; victory dispatches a supply airdrop.
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID)
public final class NightRaidEvents {

    public static final String RAID_TARGET_KEY = "semcs_raid_target";
    public static final String RAID_UNTIL_KEY = "semcs_raid_until";
    public static final String RAID_ID_KEY = "semcs_raid_id";

    private static final String LAST_CHECK_DAY = "semcs_raid_check_day";
    private static final String RAID_AT = "semcs_raid_at";
    private static final String RAID_CX = "semcs_raid_cx";
    private static final String RAID_CZ = "semcs_raid_cz";
    private static final String RAID_ANGLE = "semcs_raid_ang";
    private static final String LAST_RAID_DAY = "semcs_last_raid_day";
    private static final String WARNED_DAY = "semcs_raid_warn_day";

    private static final long NIGHT_START = 13000L;
    private static final long NIGHT_END = 23000L;
    private static final long NO_RAID = -1L;
    private static final long WAVE2_DELAY_TICKS = 400L;
    private static final long RAID_DURATION_TICKS = 12000L;

    private static final Map<UUID, ServerBossEvent> BOSS_BARS = new HashMap<>();

    private NightRaidEvents() {
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        for (ServerBossEvent bar : BOSS_BARS.values()) {
            bar.removeAllPlayers();
        }
        BOSS_BARS.clear();
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            reattachPlayerBossBars(player);
        }
    }

    @SubscribeEvent
    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            reattachPlayerBossBars(player);
        }
    }

    private static void reattachPlayerBossBars(ServerPlayer player) {
        RaidSavedData data = RaidSavedData.getOrNull(player.server);
        if (data == null || data.raids().isEmpty()) {
            return;
        }
        for (RaidRecord raid : data.raids().values()) {
            if (raid.playerId.equals(player.getUUID())) {
                syncBossBar(player.server, raid);
            }
        }
    }

    @SubscribeEvent
    public static void onRaiderDeath(LivingDeathEvent event) {
        if (event.getEntity().level().isClientSide() || !(event.getEntity() instanceof AbstractUnit unit)) {
            return;
        }
        CompoundTag pdata = unit.getPersistentData();
        if (!pdata.hasUUID(RAID_ID_KEY) || !(unit.level() instanceof ServerLevel level)) {
            return;
        }
        UUID raidId = pdata.getUUID(RAID_ID_KEY);
        RaidSavedData data = RaidSavedData.getOrNull(level.getServer());
        if (data == null) {
            return;
        }
        RaidRecord raid = data.raids().get(raidId);
        if (raid == null) {
            return;
        }
        if (raid.aliveRaiders.remove(unit.getUUID()) != null) {
            raid.killedCount++;
            data.setDirty();
            MinecraftServer server = level.getServer();
            syncBossBar(server, raid);
            checkRaidCompletion(server, data, raid);
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        MinecraftServer server = event.getServer();
        tickActiveRaids(server);

        if (!ClassSystemConfig.nightRaidsEnabled()) {
            return;
        }
        ServerLevel level = server.overworld();
        long dayTime = level.getDayTime() % 24000;
        long today = level.getDayTime() / 24000;

        for (ServerPlayer player : level.players()) {
            CompoundTag data = player.getPersistentData();
            long raidAt = data.getLong(RAID_AT);

            if (dayTime >= NIGHT_START && dayTime <= NIGHT_END) {
                if (data.getLong(LAST_CHECK_DAY) != today) {
                    data.putLong(LAST_CHECK_DAY, today);
                    if (!player.isSpectator() && !player.isCreative()
                            && hasHostileFaction()
                            && level.getRandom().nextFloat() < ClassSystemConfig.nightRaidChance()) {
                        long offset = 400 + level.getRandom().nextInt((int) (NIGHT_END - NIGHT_START - 400));
                        double angle = level.getRandom().nextDouble() * Math.PI * 2.0D;
                        double[] center = computeRaidCenter(level, player, angle);
                        data.putLong(RAID_AT, NIGHT_START + offset);
                        data.putDouble(RAID_ANGLE, angle);
                        data.putDouble(RAID_CX, center[0]);
                        data.putDouble(RAID_CZ, center[1]);
                    }
                }
                int warnTicks = ClassSystemConfig.nightRaidEarlyWarningTicks();
                if (warnTicks > 0 && raidAt > NO_RAID
                        && data.getLong(WARNED_DAY) != today
                        && !player.isSpectator() && !player.isCreative()) {
                    boolean radarOnline = commsRadarOnline(level, player);
                    boolean postOnline = radarOnline || watchPostOnline(level, player);
                    long lead = postOnline ? warnTicks : Math.min(warnTicks, 300L);
                    if (dayTime >= raidAt - lead && dayTime < raidAt) {
                        data.putLong(WARNED_DAY, today);
                        warnPlayer(level, player, raidAt - dayTime, postOnline, radarOnline);
                    }
                }
                if (raidAt > NO_RAID && dayTime >= raidAt
                        && data.getLong(LAST_RAID_DAY) != today
                        && !player.isSpectator() && !player.isCreative()) {
                    data.putLong(RAID_AT, NO_RAID);
                    data.putLong(LAST_RAID_DAY, today);
                    spawnRaid(level, player);
                }
            } else if (raidAt > NO_RAID) {
                data.putLong(RAID_AT, NO_RAID);
            }
        }
    }

    /**
     * Triggers an immediate night raid on the target player (admin/test command).
     */
    public static boolean triggerRaidNow(ServerPlayer player) {
        if (!(player.level() instanceof ServerLevel level)) {
            return false;
        }
        CompoundTag data = player.getPersistentData();
        data.putLong(RAID_AT, NO_RAID);
        data.remove(RAID_CX);
        data.remove(RAID_CZ);
        data.remove(RAID_ANGLE);
        return spawnRaid(level, player);
    }

    private static void tickActiveRaids(MinecraftServer server) {
        RaidSavedData data = RaidSavedData.getOrNull(server);
        if (data == null || data.raids().isEmpty()) {
            return;
        }
        boolean dirty = false;
        List<RaidRecord> snapshot = new ArrayList<>(data.raids().values());
        for (RaidRecord raid : snapshot) {
            if (!data.raids().containsKey(raid.raidId)) {
                continue;
            }
            ServerLevel level = resolveLevel(server, raid.dimension);
            if (level == null) {
                cleanupRaid(data, raid);
                dirty = true;
                continue;
            }
            long now = level.getGameTime();
            ServerPlayer owner = server.getPlayerList().getPlayer(raid.playerId);
            if (owner != null && owner.level() == level && owner.isAlive()) {
                raid.anchorPos = owner.blockPosition();
            }

            if (raid.wave2Remaining > 0 && now >= raid.wave2AtTick) {
                int count = raid.wave2Remaining;
                raid.wave2Remaining = 0;
                spawnWave2(level, data, raid, owner, count);
                dirty = true;
            }

            if (now % 10L == 0L) {
                Iterator<Map.Entry<UUID, BlockPos>> it = raid.aliveRaiders.entrySet().iterator();
                boolean changed = false;
                while (it.hasNext()) {
                    Map.Entry<UUID, BlockPos> entry = it.next();
                    UUID unitId = entry.getKey();
                    Entity ent = level.getEntity(unitId);
                    if (ent != null) {
                        if (!ent.isAlive()) {
                            it.remove();
                            raid.killedCount++;
                            changed = true;
                        } else {
                            BlockPos cur = ent.blockPosition();
                            if (!cur.equals(entry.getValue())) {
                                entry.setValue(cur);
                                dirty = true;
                            }
                        }
                    } else if (level.isLoaded(entry.getValue())) {
                        it.remove();
                        changed = true;
                    }
                }
                if (changed) {
                    dirty = true;
                }
                if (changed || !BOSS_BARS.containsKey(raid.raidId) || now % 40L == 0L) {
                    syncBossBar(server, raid);
                }
                if (checkRaidCompletion(server, data, raid)) {
                    dirty = true;
                    continue;
                }
            }

            if (now > raid.expiresAtTick) {
                cleanupRaid(data, raid);
                dirty = true;
                if (owner != null) {
                    owner.displayClientMessage(Component.translatable(
                            "message.sem_classsystem.raid_expired").withStyle(ChatFormatting.GRAY), false);
                }
            }
        }
        if (dirty) {
            data.setDirty();
        }
    }

    private static void syncBossBar(MinecraftServer server, RaidRecord raid) {
        ServerBossEvent bar = BOSS_BARS.computeIfAbsent(raid.raidId, id -> new ServerBossEvent(
                Component.empty(),
                BossEvent.BossBarColor.RED,
                BossEvent.BossBarOverlay.NOTCHED_10));
        ServerPlayer owner = server.getPlayerList().getPlayer(raid.playerId);
        if (owner != null && !bar.getPlayers().contains(owner)) {
            bar.removeAllPlayers();
            bar.addPlayer(owner);
        }
        int rem = Math.max(0, raid.aliveRaiders.size() + raid.wave2Remaining);
        float progress = raid.totalPlanned > 0
                ? Math.min(1.0F, (float) rem / (float) raid.totalPlanned)
                : 0.0F;
        bar.setProgress(progress);
        bar.setName(Component.translatable(
                raid.wave2Remaining > 0
                        ? "bossbar.sem_classsystem.night_raid_wave"
                        : "bossbar.sem_classsystem.night_raid",
                raid.factionLabel, rem));
    }

    private static boolean checkRaidCompletion(MinecraftServer server, RaidSavedData data, RaidRecord raid) {
        if (raid.wave2Remaining > 0 || !raid.aliveRaiders.isEmpty()) {
            return false;
        }
        cleanupRaid(data, raid);
        data.setDirty();
        if (raid.killedCount <= 0) {
            return true;
        }
        ServerPlayer owner = server.getPlayerList().getPlayer(raid.playerId);
        if (owner != null) {
            owner.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.raid_defended", raid.killedCount).withStyle(ChatFormatting.GREEN), false);
            ServerLevel soundLevel = (owner.level() instanceof ServerLevel sl) ? sl : server.overworld();
            soundLevel.playSound(null, owner.blockPosition(),
                    SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundSource.PLAYERS, 0.9F, 1.05F);
            if (ClassSystemConfig.nightRaidAirdropEnabled()) {
                RaidAirdropService.dispatchAirdrop(soundLevel, owner, raid.anchorPos, raid.totalPlanned);
            }
        }
        return true;
    }

    private static void cleanupRaid(RaidSavedData data, RaidRecord raid) {
        ServerBossEvent bar = BOSS_BARS.remove(raid.raidId);
        if (bar != null) {
            bar.removeAllPlayers();
        }
        data.raids().remove(raid.raidId);
    }

    @Nullable
    private static ServerLevel resolveLevel(MinecraftServer server, String dimId) {
        ResourceLocation loc = ResourceLocation.tryParse(dimId);
        if (loc == null) {
            return server.overworld();
        }
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, loc);
        return server.getLevel(key);
    }

    // ---- Claim-aware spawn geometry -----------------------------------------

    private static final double MIN_SPAWN_CHUNKS_BLOCKS = 80.0D; // 5 chunks
    private static final double MAX_SPAWN_CHUNKS_BLOCKS = 128.0D; // 8 chunks

    // Computes a raid spawn center 5-8 chunks (80-128 blocks) away along `angle`
    // from the player, always outside any player-claimed chunks.
    private static double[] computeRaidCenter(ServerLevel level, ServerPlayer player, double angle) {
        double px = player.getX();
        double pz = player.getZ();
        double dx = Math.cos(angle);
        double dz = Math.sin(angle);
        double buffer = Math.max(48.0D, ClassSystemConfig.nightRaidClaimBufferBlocks());
        double minDist = Math.max(MIN_SPAWN_CHUNKS_BLOCKS,
                Math.min(MAX_SPAWN_CHUNKS_BLOCKS, ClassSystemConfig.nightRaidSpawnDistance()));
        double maxDist = Math.max(minDist + 24.0D, MAX_SPAWN_CHUNKS_BLOCKS);

        double lastLocalClaimDist = -1.0D;
        double unclaimedGap = 0.0D;
        for (double d = 0.0D; d <= 192.0D; d += 4.0D) {
            int bx = (int) Math.floor(px + dx * d);
            int bz = (int) Math.floor(pz + dz * d);
            boolean claimed = PlayerChunkClaims.isClaimedAt(level, bx >> 4, bz >> 4);
            if (claimed) {
                if (lastLocalClaimDist >= 0.0D || d <= 24.0D) {
                    lastLocalClaimDist = d;
                    unclaimedGap = 0.0D;
                }
            } else if (lastLocalClaimDist >= 0.0D) {
                unclaimedGap += 4.0D;
                if (unclaimedGap > 16.0D) {
                    break;
                }
            }
        }

        double rolledDist = minDist + level.getRandom().nextDouble() * (maxDist - minDist);
        double targetDist;
        if (lastLocalClaimDist >= 0.0D) {
            // Stay at least 5-8 chunks from player AND outside the local claim border
            double edgeDist = lastLocalClaimDist + Math.min(buffer, 64.0D) + level.getRandom().nextDouble() * 32.0D;
            targetDist = Math.max(rolledDist, edgeDist);
            // Keep within loaded chunk range when bases are very large, while never stepping inside the claim
            if (targetDist > 144.0D && lastLocalClaimDist + 16.0D < 144.0D) {
                targetDist = Math.max(rolledDist, Math.min(144.0D, lastLocalClaimDist + 24.0D));
            }
        } else {
            targetDist = rolledDist;
        }

        for (int step = 0; step < 20; step++) {
            double cx = px + dx * targetDist;
            double cz = pz + dz * targetDist;
            if (!isInsideOrTouchingClaim(level, cx, cz, 8.0D)) {
                return new double[]{cx, cz};
            }
            targetDist += 4.0D;
        }
        return new double[]{px + dx * targetDist, pz + dz * targetDist};
    }

    private static boolean isInsideOrTouchingClaim(ServerLevel level, double x, double z, double pad) {
        int minCx = ((int) Math.floor(x - pad)) >> 4;
        int maxCx = ((int) Math.floor(x + pad)) >> 4;
        int minCz = ((int) Math.floor(z - pad)) >> 4;
        int maxCz = ((int) Math.floor(z + pad)) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (PlayerChunkClaims.isClaimedAt(level, cx, cz)) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- Early-warning infrastructure ---------------------------------------

    private static boolean watchPostOnline(ServerLevel level, ServerPlayer player) {
        String dim = level.dimension().location().toString();
        java.util.Set<Long> claims = PlayerChunkClaims.get(level.getServer().overworld())
                .allIn(dim).get(player.getUUID());
        if (claims == null || claims.isEmpty()) {
            return false;
        }
        for (long chunkLong : claims) {
            int cx = ChunkPos.getX(chunkLong);
            int cz = ChunkPos.getZ(chunkLong);
            if (!(level.getChunk(cx, cz, ChunkStatus.FULL, false) instanceof LevelChunk chunk)) {
                continue;
            }
            for (Map.Entry<BlockPos, BlockEntity> be : chunk.getBlockEntities().entrySet()) {
                if (be.getValue() instanceof GuardPostBlockEntity post && !post.isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean commsRadarOnline(ServerLevel level, ServerPlayer player) {
        String dim = level.dimension().location().toString();
        java.util.Set<Long> claims = PlayerChunkClaims.get(level.getServer().overworld())
                .allIn(dim).get(player.getUUID());
        if (claims == null || claims.isEmpty()) {
            return false;
        }
        for (long chunkLong : claims) {
            int cx = ChunkPos.getX(chunkLong);
            int cz = ChunkPos.getZ(chunkLong);
            if (!(level.getChunk(cx, cz, ChunkStatus.FULL, false) instanceof LevelChunk chunk)) {
                continue;
            }
            for (BlockEntity be : chunk.getBlockEntities().values()) {
                if (be instanceof CommsRadarBlockEntity) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasHostileFaction() {
        return !Boolean.TRUE.equals(FactionsConfig.RU_UNITS_FRIENDLY.get())
                || !Boolean.TRUE.equals(FactionsConfig.US_UNITS_FRIENDLY.get())
                || ClassSystemConfig.terroristRaidsEnabled();
    }

    @Nullable
    private static EntityType<? extends AbstractUnit> raidFaction(RandomSource random) {
        List<EntityType<? extends AbstractUnit>> eligible = new ArrayList<>(3);
        if (!Boolean.TRUE.equals(FactionsConfig.RU_UNITS_FRIENDLY.get())) {
            eligible.add(ModEntities.RUUNIT.get());
        }
        if (!Boolean.TRUE.equals(FactionsConfig.US_UNITS_FRIENDLY.get())) {
            eligible.add(ModEntities.USUNIT.get());
        }
        if (ClassSystemConfig.terroristRaidsEnabled()) {
            eligible.add(SemcsRegistries.TERRORIST_UNIT.get());
        }
        if (eligible.isEmpty()) {
            return null;
        }
        return eligible.get(random.nextInt(eligible.size()));
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static EntityType<? extends AbstractUnit> resolveFactionType(String typeId) {
        ResourceLocation loc = ResourceLocation.tryParse(typeId);
        if (loc == null) {
            return null;
        }
        EntityType<?> raw = ForgeRegistries.ENTITY_TYPES.getValue(loc);
        if (raw == ModEntities.RUUNIT.get() || raw == ModEntities.USUNIT.get()
                || raw == SemcsRegistries.TERRORIST_UNIT.get()) {
            return (EntityType<? extends AbstractUnit>) raw;
        }
        return null;
    }

    private static void warnPlayer(ServerLevel level, ServerPlayer player,
                                   long ticksLeft, boolean postOnline, boolean radarOnline) {
        CompoundTag data = player.getPersistentData();
        double pingX = player.getX();
        double pingZ = player.getZ();
        if (radarOnline && data.contains(RAID_CX) && data.contains(RAID_CZ)) {
            pingX = data.getDouble(RAID_CX);
            pingZ = data.getDouble(RAID_CZ);
            double dx = pingX - player.getX();
            double dz = pingZ - player.getZ();
            int dist = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
            String bearing = compassBearing(dx, dz);
            player.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.raid_warning_radar", bearing, dist, ticksLeft / 20), true);
        } else {
            player.displayClientMessage(postOnline
                    ? Component.translatable("message.sem_classsystem.raid_warning_post", ticksLeft / 20)
                    : Component.translatable("message.sem_classsystem.raid_warning_generic"), true);
        }
        level.playSound(null, player.blockPosition(), SoundEvents.RAID_HORN.get(),
                SoundSource.HOSTILE, postOnline ? 0.4F : 0.25F, 1.1F);
        SemcsNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new PacketRaidPing(level.dimension().location().toString(), pingX, pingZ));
    }

    private static String compassBearing(double dx, double dz) {
        double deg = Math.toDegrees(Math.atan2(dx, -dz));
        if (deg < 0.0D) {
            deg += 360.0D;
        }
        String[] dirs = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        return dirs[(int) Math.round(deg / 45.0D) % 8];
    }

    // ---- Raid spawning & wave orchestration ---------------------------------

    private static boolean spawnRaid(ServerLevel level, ServerPlayer player) {
        EntityType<? extends AbstractUnit> type = raidFaction(level.getRandom());
        if (type == null) {
            return false;
        }
        ResourceLocation typeKey = ForgeRegistries.ENTITY_TYPES.getKey(type);
        if (typeKey == null) {
            return false;
        }
        boolean russian = type == ModEntities.RUUNIT.get();
        boolean terrorist = type == SemcsRegistries.TERRORIST_UNIT.get();
        String factionLabel = terrorist ? "Insurgent" : (russian ? "RU" : "US");

        int min = ClassSystemConfig.nightRaidSquadSizeMin();
        int max = Math.max(min, ClassSystemConfig.nightRaidSquadSizeMax());
        int baseSize = min + level.getRandom().nextInt(max - min + 1);
        int totalSize = Math.max(2, (int) Math.round(baseSize * ClassSystemConfig.nightRaidSizeMultiplier()));

        int wave1Count = totalSize >= 6 ? (int) Math.ceil(totalSize * 0.55D) : totalSize;
        int wave2Count = totalSize - wave1Count;

        CompoundTag data = player.getPersistentData();
        double angle = data.contains(RAID_ANGLE)
                ? data.getDouble(RAID_ANGLE)
                : level.getRandom().nextDouble() * Math.PI * 2.0D;
        double cx;
        double cz;
        if (data.contains(RAID_CX) && data.contains(RAID_CZ)) {
            cx = data.getDouble(RAID_CX);
            cz = data.getDouble(RAID_CZ);
            data.remove(RAID_CX);
            data.remove(RAID_CZ);
            data.remove(RAID_ANGLE);
            double pad = Math.max(4.0D, ClassSystemConfig.nightRaidClaimBufferBlocks() * 0.5D);
            if (isInsideOrTouchingClaim(level, cx, cz, pad)) {
                double[] recenter = computeRaidCenter(level, player, angle);
                cx = recenter[0];
                cz = recenter[1];
            }
        } else {
            double[] center = computeRaidCenter(level, player, angle);
            cx = center[0];
            cz = center[1];
        }

        UUID raidId = UUID.randomUUID();
        long now = level.getGameTime();
        RaidRecord raid = new RaidRecord(
                raidId,
                player.getUUID(),
                level.dimension().location().toString(),
                typeKey.toString(),
                factionLabel,
                angle,
                totalSize,
                wave2Count,
                now + WAVE2_DELAY_TICKS,
                now + RAID_DURATION_TICKS,
                player.blockPosition(),
                0,
                new LinkedHashMap<>());

        int spawned = spawnRaidSquad(level, player, raid, type, cx, cz, wave1Count, true);
        if (spawned <= 0) {
            return false;
        }
        RaidSavedData saved = RaidSavedData.get(level.getServer().overworld());
        saved.raids().put(raidId, raid);
        saved.setDirty();
        syncBossBar(level.getServer(), raid);

        Component alertMsg = terrorist
                ? Component.translatable("message.sem_classsystem.raid_spawn_insurgent", totalSize)
                : Component.translatable("message.sem_classsystem.raid_spawn_patrol", factionLabel, totalSize);
        player.displayClientMessage(alertMsg, true);
        level.playSound(null, player.blockPosition(), SoundEvents.RAID_HORN.get(),
                SoundSource.HOSTILE, 1.0F, 0.7F);
        SemcsNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new PacketRaidPing(level.dimension().location().toString(), cx, cz));
        return true;
    }

    private static void spawnWave2(ServerLevel level, RaidSavedData saved, RaidRecord raid,
                                   @Nullable ServerPlayer owner, int count) {
        if (owner == null || owner.level() != level || !owner.isAlive()
                || owner.isSpectator() || owner.isCreative()) {
            checkRaidCompletion(level.getServer(), saved, raid);
            return;
        }
        EntityType<? extends AbstractUnit> type = resolveFactionType(raid.factionTypeId);
        if (type == null) {
            checkRaidCompletion(level.getServer(), saved, raid);
            return;
        }
        double flankOffset = (level.getRandom().nextBoolean() ? 1.0D : -1.0D)
                * (0.60D + level.getRandom().nextDouble() * 0.35D);
        double flankAngle = raid.baseAngle + flankOffset;
        double[] center = computeRaidCenter(level, owner, flankAngle);
        int spawned = spawnRaidSquad(level, owner, raid, type, center[0], center[1], count, false);
        saved.setDirty();
        syncBossBar(level.getServer(), raid);
        if (spawned > 0) {
            String bearing = compassBearing(center[0] - owner.getX(), center[1] - owner.getZ());
            owner.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.raid_wave2", raid.factionLabel, spawned, bearing)
                    .withStyle(ChatFormatting.RED), true);
            level.playSound(null, owner.blockPosition(), SoundEvents.RAID_HORN.get(),
                    SoundSource.HOSTILE, 0.85F, 0.88F);
            SemcsNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> owner),
                    new PacketRaidPing(level.dimension().location().toString(), center[0], center[1]));
        } else {
            checkRaidCompletion(level.getServer(), saved, raid);
        }
    }

    private static int spawnRaidSquad(ServerLevel level, ServerPlayer player, RaidRecord raid,
                                      EntityType<? extends AbstractUnit> type,
                                      double cx, double cz, int count, boolean includeCommander) {
        int spawned = 0;
        for (int i = 0; i < count; i++) {
            AbstractUnit unit = type.create(level);
            if (unit == null) {
                continue;
            }
            BlockPos spawnPos = findRaidSpawnSpot(level, cx, cz, player.getX(), player.getZ());
            if (spawnPos == null) {
                continue;
            }
            WeaponClass cls = rollRaidClass(type, i, level.getRandom());
            if (unit instanceof IClassifiedUnit classified) {
                classified.semcs$setWeaponClass(cls);
            }
            unit.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D,
                    level.getRandom().nextFloat() * 360.0F, 0.0F);
            unit.finalizeSpawn(level, level.getCurrentDifficultyAt(spawnPos),
                    MobSpawnType.EVENT, null, null);
            unit.setPersistenceRequired();

            var follow = unit.getAttribute(Attributes.FOLLOW_RANGE);
            if (follow != null && follow.getBaseValue() < 128.0D) {
                follow.setBaseValue(128.0D);
            }
            if (includeCommander && i == 0) {
                promoteRaidCommander(unit, raid.factionLabel);
            }

            CompoundTag uData = unit.getPersistentData();
            uData.putUUID(RAID_ID_KEY, raid.raidId);
            uData.putUUID(RAID_TARGET_KEY, player.getUUID());
            uData.putLong(RAID_UNTIL_KEY, level.getGameTime() + RAID_DURATION_TICKS);
            unit.setTarget(player);
            unit.getEntityData().set(AbstractUnit.IS_IN_COMBAT, true);
            unit.getNavigation().moveTo(player, 1.18D);

            if (level.addFreshEntity(unit)) {
                raid.aliveRaiders.put(unit.getUUID(), spawnPos);
                SbwCompat.trySpawnHostileRaidSupport(level, unit, spawnPos, includeCommander && i == 0);
                spawned++;
            }
        }
        return spawned;
    }

    private static WeaponClass rollRaidClass(EntityType<? extends AbstractUnit> type, int index, RandomSource rand) {
        if (type == SemcsRegistries.TERRORIST_UNIT.get()) {
            if (index == 1) {
                return WeaponClass.SNIPER;
            }
            if (index == 2) {
                return WeaponClass.HEAVY;
            }
            return TerroristUnitEntity.rollAllowedClass(rand);
        }
        return switch (index % 7) {
            case 0, 3 -> WeaponClass.RIFLE;
            case 1 -> WeaponClass.SMG;
            case 2 -> WeaponClass.SHOTGUN;
            case 4 -> WeaponClass.HEAVY_MG;
            case 5 -> rand.nextFloat() < 0.5F ? WeaponClass.SNIPER : WeaponClass.RIFLE;
            default -> rand.nextFloat() < 0.45F ? WeaponClass.HEAVY : WeaponClass.MEDIC;
        };
    }

    private static void promoteRaidCommander(AbstractUnit unit, String factionLabel) {
        var maxHp = unit.getAttribute(Attributes.MAX_HEALTH);
        if (maxHp != null) {
            maxHp.setBaseValue(maxHp.getBaseValue() * 1.4D);
            unit.setHealth(unit.getMaxHealth());
        }
        String title = "Insurgent".equals(factionLabel)
                ? "Insurgent Warlord"
                : factionLabel + " Raid Commander";
        unit.setCustomName(Component.literal(title).withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        unit.setCustomNameVisible(true);
    }

    @Nullable
    private static BlockPos findRaidSpawnSpot(ServerLevel level, double cx, double cz,
                                              double originX, double originZ) {
        double dirX = cx - originX;
        double dirZ = cz - originZ;
        double len = Math.sqrt(dirX * dirX + dirZ * dirZ);
        double stepX = len > 1.0E-3D ? (dirX / len) * 8.0D : 8.0D;
        double stepZ = len > 1.0E-3D ? (dirZ / len) * 8.0D : 0.0D;

        for (int shift = 0; shift < 5; shift++) {
            double scx = cx + stepX * shift;
            double scz = cz + stepZ * shift;
            BlockPos fallback = null;
            for (int tries = 0; tries < 16; tries++) {
                double ox = (level.getRandom().nextDouble() - 0.5D) * 14.0D;
                double oz = (level.getRandom().nextDouble() - 0.5D) * 14.0D;
                int sx = (int) Math.floor(scx + ox);
                int sz = (int) Math.floor(scz + oz);
                double pDx = (sx + 0.5D) - originX;
                double pDz = (sz + 0.5D) - originZ;
                if (pDx * pDx + pDz * pDz < MIN_SPAWN_CHUNKS_BLOCKS * MIN_SPAWN_CHUNKS_BLOCKS) {
                    continue;
                }
                if (PlayerChunkClaims.isClaimedAt(level, sx >> 4, sz >> 4)) {
                    continue;
                }
                int sy = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sx, sz);
                BlockPos pos = new BlockPos(sx, sy, sz);
                if (!level.hasChunkAt(pos)) {
                    continue;
                }
                if (fallback == null) {
                    fallback = pos;
                }
                if (level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                        && level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()
                        && level.getFluidState(pos).isEmpty()
                        && level.getFluidState(pos.below()).isEmpty()) {
                    return pos;
                }
            }
            if (fallback != null) {
                return fallback;
            }
        }
        return null;
    }
}
