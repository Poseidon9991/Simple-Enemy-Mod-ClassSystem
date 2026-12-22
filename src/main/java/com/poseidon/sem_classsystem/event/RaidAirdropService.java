package com.poseidon.sem_classsystem.event;

import com.poseidon.sem_classsystem.SemClassSystem;
import com.poseidon.sem_classsystem.block.SupplyCrateBlockEntity;
import com.poseidon.sem_classsystem.faction.ClassLoadouts;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.network.PacketRaidPing;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import com.poseidon.sem_classsystem.world.PlayerChunkClaims;
import com.poseidon.sem_classsystem.world.RaidSavedData;
import com.poseidon.sem_classsystem.world.RaidSavedData.AirdropRecord;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.builder.AmmoItemBuilder;
import com.tacz.guns.api.item.builder.AttachmentItemBuilder;
import com.tacz.guns.api.item.builder.GunItemBuilder;
import com.tacz.guns.api.item.gun.FireMode;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;
import net.nekoyuni.SimpleEnemyMod.data.UnitLoadout;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

// Handles sky-dropped supply crate rewards after a player defends a night raid.
// Drops persist in RaidSavedData, wait until the target chunk is loaded before
// placing, project a 20s signal-flare column + map ping, and scale loot by raid size.
@Mod.EventBusSubscriber(modid = SemClassSystem.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class RaidAirdropService {

    private static final int DROP_DURATION_TICKS = 60;
    private static final int FLARE_LINGER_TICKS = 400; // 20s beacon smoke after touchdown
    private static final double DROP_START_HEIGHT = 44.0D;

    private static final String[] ELITE_LOADOUT_FACTIONS = {"bhq_units", "pmc_units", "us_units", "ru_units"};
    private static final WeaponClass[] REWARD_CLASSES = {
            WeaponClass.RIFLE, WeaponClass.SNIPER, WeaponClass.HEAVY_MG,
            WeaponClass.SHOTGUN, WeaponClass.SMG, WeaponClass.HEAVY
    };
    private static final ResourceLocation[] FALLBACK_GUNS = {
            ResourceLocation.parse("tacz:m4a1"),
            ResourceLocation.parse("tacz:ak47"),
            ResourceLocation.parse("tacz:scar_l"),
            ResourceLocation.parse("tacz:hk_g3"),
            ResourceLocation.parse("tacz:mk14"),
            ResourceLocation.parse("tacz:aa12"),
            ResourceLocation.parse("tacz:rpk"),
            ResourceLocation.parse("tacz:m249")
    };
    private static final ResourceLocation[] BONUS_ATTACHMENTS = {
            ResourceLocation.parse("tacz:scope_elcan_4x"),
            ResourceLocation.parse("tacz:scope_mk5hd"),
            ResourceLocation.parse("tacz:sight_552"),
            ResourceLocation.parse("tacz:muzzle_silencer_ursus"),
            ResourceLocation.parse("tacz:muzzle_silencer_knight_qd"),
            ResourceLocation.parse("tacz:grip_rk1_b25u"),
            ResourceLocation.parse("tacz:extended_mag_3"),
            ResourceLocation.parse("tacz:laser_nightstick")
    };

    private RaidAirdropService() {
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        MinecraftServer server = event.getServer();
        RaidSavedData data = RaidSavedData.getOrNull(server);
        if (data == null || data.airdrops().isEmpty()) {
            return;
        }

        boolean dirty = false;
        Iterator<AirdropRecord> it = data.airdrops().iterator();
        while (it.hasNext()) {
            AirdropRecord drop = it.next();
            ServerLevel level = resolveLevel(server, drop.dimension);
            if (level == null) {
                it.remove();
                dirty = true;
                continue;
            }
            long now = level.getGameTime();

            if (!drop.landed) {
                long elapsed = Math.max(0L, now - drop.startTick);
                double progress = Math.min(1.0D, (double) elapsed / (double) DROP_DURATION_TICKS);
                double curY = drop.targetPos.getY() + DROP_START_HEIGHT * (1.0D - progress);

                if (drop.displayEntityId == null && level.isLoaded(drop.targetPos)) {
                    drop.displayEntityId = spawnFallingCrateDisplay(level, drop.targetPos, curY);
                    dirty = true;
                } else if (drop.displayEntityId != null) {
                    var ent = level.getEntity(drop.displayEntityId);
                    if (ent != null) {
                        ent.setPos(drop.targetPos.getX() + 0.5D, curY, drop.targetPos.getZ() + 0.5D);
                    }
                }

                if (now % 2L == 0L && level.isLoaded(drop.targetPos)) {
                    double px = drop.targetPos.getX() + 0.5D;
                    double pz = drop.targetPos.getZ() + 0.5D;
                    TanyaFlightEvents.sendParticlesLongDistance(level, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE,
                            px, curY + 1.1D, pz, 2, 0.15D, 0.2D, 0.15D, 0.01D);
                    TanyaFlightEvents.sendParticlesLongDistance(level, ParticleTypes.END_ROD,
                            px, curY + 0.6D, pz, 2, 0.25D, 0.25D, 0.25D, 0.02D);
                    if (now % 6L == 0L) {
                        TanyaFlightEvents.sendParticlesLongDistance(level, ParticleTypes.FLAME,
                                px, drop.targetPos.getY() + 0.25D, pz,
                                4, 0.25D, 0.1D, 0.25D, 0.02D);
                    }
                }

                // Chunk-load safety: wait until target chunk is loaded before placing block
                if (now >= drop.landTick && level.isLoaded(drop.targetPos)) {
                    finishDrop(level, drop);
                    drop.landed = true;
                    drop.lingerUntilTick = now + FLARE_LINGER_TICKS;
                    dirty = true;
                }
            } else {
                // Post-landing signal flare smoke column so player can spot crate easily
                if (now >= drop.lingerUntilTick) {
                    it.remove();
                    dirty = true;
                    continue;
                }
                if (now % 4L == 0L && level.isLoaded(drop.targetPos)) {
                    emitFlareBeacon(level, drop.targetPos, now);
                }
            }
        }
        if (dirty) {
            data.setDirty();
        }
    }

    public static void dispatchAirdrop(ServerLevel level, ServerPlayer player,
                                       BlockPos fallbackAnchor, int raidSize) {
        RaidSavedData data = RaidSavedData.get(level.getServer().overworld());
        BlockPos target = findAirdropSpot(level, player, fallbackAnchor);
        long now = level.getGameTime();
        UUID displayId = spawnFallingCrateDisplay(level, target, target.getY() + DROP_START_HEIGHT);

        data.airdrops().add(new AirdropRecord(
                UUID.randomUUID(),
                level.dimension().location().toString(),
                player.getUUID(),
                target,
                now,
                now + DROP_DURATION_TICKS,
                false,
                0L,
                Math.max(1, raidSize),
                displayId));
        data.setDirty();

        level.playSound(null, target, SoundEvents.FIREWORK_ROCKET_LAUNCH, SoundSource.PLAYERS, 1.2F, 0.85F);
        level.playSound(null, player.blockPosition(), SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, 0.85F, 1.25F);
        player.sendSystemMessage(Component.translatable(
                "message.sem_classsystem.raid_airdrop_incoming",
                target.getX(), target.getY(), target.getZ()).withStyle(ChatFormatting.GOLD));
        SemcsNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new PacketRaidPing(level.dimension().location().toString(),
                        target.getX() + 0.5D, target.getZ() + 0.5D, true));
    }

    private static void finishDrop(ServerLevel level, AirdropRecord drop) {
        if (drop.displayEntityId != null) {
            var ent = level.getEntity(drop.displayEntityId);
            if (ent != null) {
                ent.discard();
            }
            drop.displayEntityId = null;
        }

        BlockPos placePos = resolveFinalPlacementPos(level, drop.targetPos);
        drop.targetPos = placePos;
        level.setBlock(placePos, SemcsRegistries.SUPPLY_CRATE.get().defaultBlockState(), 3);
        if (level.getBlockEntity(placePos) instanceof SupplyCrateBlockEntity crate) {
            crate.setCustomName(Component.translatable("container.sem_classsystem.airdrop_crate"));
            populateAirdropCrate(crate, level.getRandom(), drop.raidSize);
            crate.setChanged();
        }

        double cx = placePos.getX() + 0.5D;
        double cy = placePos.getY() + 0.8D;
        double cz = placePos.getZ() + 0.5D;
        TanyaFlightEvents.sendParticlesLongDistance(level, ParticleTypes.FIREWORK,
                cx, cy + 0.6D, cz, 32, 0.5D, 0.7D, 0.5D, 0.14D);
        TanyaFlightEvents.sendParticlesLongDistance(level, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE,
                cx, cy + 0.5D, cz, 20, 0.45D, 0.6D, 0.45D, 0.04D);
        level.playSound(null, placePos, SoundEvents.ANVIL_LAND, SoundSource.BLOCKS, 0.55F, 0.9F);
        level.playSound(null, placePos, SoundEvents.FIREWORK_ROCKET_TWINKLE, SoundSource.PLAYERS, 1.1F, 1.05F);

        ServerPlayer owner = level.getServer().getPlayerList().getPlayer(drop.playerId);
        if (owner != null) {
            owner.displayClientMessage(Component.translatable(
                    "message.sem_classsystem.raid_airdrop_landed",
                    placePos.getX(), placePos.getY(), placePos.getZ()).withStyle(ChatFormatting.GREEN), false);
            SemcsNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> owner),
                    new PacketRaidPing(drop.dimension, cx, cz, true));
        }
    }

    private static void emitFlareBeacon(ServerLevel level, BlockPos pos, long gameTime) {
        double cx = pos.getX() + 0.5D;
        double cy = pos.getY() + 1.15D;
        double cz = pos.getZ() + 0.5D;
        TanyaFlightEvents.sendParticlesLongDistance(level, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE,
                cx, cy, cz, 2, 0.12D, 0.15D, 0.12D, 0.06D);
        TanyaFlightEvents.sendParticlesLongDistance(level, ParticleTypes.END_ROD,
                cx, cy + 1.5D, cz, 2, 0.25D, 2.2D, 0.25D, 0.01D);
        if (gameTime % 12L == 0L) {
            TanyaFlightEvents.sendParticlesLongDistance(level, ParticleTypes.FLAME,
                    cx, cy + 0.1D, cz, 4, 0.2D, 0.15D, 0.2D, 0.03D);
        }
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

    @Nullable
    private static UUID spawnFallingCrateDisplay(ServerLevel level, BlockPos target, double y) {
        Display.BlockDisplay display = EntityType.BLOCK_DISPLAY.create(level);
        if (display == null) {
            return null;
        }
        CompoundTag tag = new CompoundTag();
        tag.put("block_state", NbtUtils.writeBlockState(SemcsRegistries.SUPPLY_CRATE.get().defaultBlockState()));
        tag.putInt("teleport_duration", 2);
        display.load(tag);
        display.setPos(target.getX() + 0.5D, y, target.getZ() + 0.5D);
        display.setGlowingTag(true);
        level.addFreshEntity(display);
        return display.getUUID();
    }

    private static BlockPos findAirdropSpot(ServerLevel level, ServerPlayer player, BlockPos fallbackAnchor) {
        BlockPos origin = player.blockPosition();
        RandomSource rand = level.getRandom();
        BlockPos claimedBest = null;
        BlockPos openBest = null;

        for (int tries = 0; tries < 32; tries++) {
            double dist = 5.0D + rand.nextDouble() * 12.0D;
            double ang = rand.nextDouble() * Math.PI * 2.0D;
            int x = (int) Math.floor(origin.getX() + Math.cos(ang) * dist);
            int z = (int) Math.floor(origin.getZ() + Math.sin(ang) * dist);
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos pos = new BlockPos(x, y, z);
            if (!level.hasChunkAt(pos) || !isClearLandingSpot(level, pos)) {
                continue;
            }
            if (PlayerChunkClaims.isClaimedAt(level, pos)) {
                if (claimedBest == null) {
                    claimedBest = pos;
                }
            } else if (openBest == null) {
                openBest = pos;
            }
            if (claimedBest != null) {
                return claimedBest;
            }
        }
        if (openBest != null) {
            return openBest;
        }
        int sy = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin.getX(), origin.getZ());
        BlockPos atPlayer = new BlockPos(origin.getX(), sy, origin.getZ());
        if (level.hasChunkAt(atPlayer) && isClearLandingSpot(level, atPlayer)) {
            return atPlayer;
        }
        int fy = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, fallbackAnchor.getX(), fallbackAnchor.getZ());
        return new BlockPos(fallbackAnchor.getX(), fy, fallbackAnchor.getZ());
    }

    private static boolean isClearLandingSpot(ServerLevel level, BlockPos pos) {
        if (pos.getY() <= level.getMinBuildHeight() + 1 || pos.getY() >= level.getMaxBuildHeight() - 2) {
            return false;
        }
        BlockState here = level.getBlockState(pos);
        BlockState below = level.getBlockState(pos.below());
        return (here.isAir() || here.canBeReplaced())
                && level.getBlockEntity(pos) == null
                && level.getFluidState(pos).isEmpty()
                && level.getFluidState(pos.below()).isEmpty()
                && below.isSolid();
    }

    private static BlockPos resolveFinalPlacementPos(ServerLevel level, BlockPos preferred) {
        if (isClearLandingSpot(level, preferred)) {
            return preferred;
        }
        int sy = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, preferred.getX(), preferred.getZ());
        BlockPos top = new BlockPos(preferred.getX(), sy, preferred.getZ());
        if (level.getBlockEntity(top) == null && (level.getBlockState(top).isAir() || level.getBlockState(top).canBeReplaced())) {
            return top;
        }
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int nx = preferred.getX() + dx;
                int nz = preferred.getZ() + dz;
                int ny = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, nx, nz);
                BlockPos cand = new BlockPos(nx, ny, nz);
                if (isClearLandingSpot(level, cand)) {
                    return cand;
                }
            }
        }
        return top;
    }

    private static void populateAirdropCrate(SupplyCrateBlockEntity crate, RandomSource rand, int raidSize) {
        boolean heavyRaid = raidSize >= 10;
        boolean massiveRaid = raidSize >= 13;
        List<ItemStack> loot = new ArrayList<>();

        // 1. Primary elite weapon + matching ammo reserves
        ItemStack primaryGun = rollRewardGun(rand);
        if (!primaryGun.isEmpty()) {
            loot.add(primaryGun);
            addMatchingAmmoStacks(loot, primaryGun, rand, heavyRaid ? 4 : 3);
        }

        // 2. Heavy raids (10+) guarantee a 2nd elite gun + ammo; smaller raids roll 50%
        if (heavyRaid || rand.nextFloat() < 0.50F) {
            ItemStack bonusGun = rollRewardGun(rand);
            if (!bonusGun.isEmpty()) {
                loot.add(bonusGun);
                addMatchingAmmoStacks(loot, bonusGun, rand, heavyRaid ? 3 : 2);
            }
        }

        // 3. Bonus loose attachment on heavy/massive raids
        if (heavyRaid) {
            ItemStack att = rollBonusAttachment(rand);
            if (!att.isEmpty()) {
                loot.add(att);
            }
        }

        // 4. Tactical food / combat rations scaled with raid tier
        loot.add(new ItemStack(Items.COOKED_BEEF, (heavyRaid ? 12 : 8) + rand.nextInt(5)));
        loot.add(new ItemStack(Items.GOLDEN_CARROT, (heavyRaid ? 8 : 6) + rand.nextInt(5)));
        loot.add(new ItemStack(Items.GOLDEN_APPLE, (heavyRaid ? 3 : 2) + rand.nextInt(3)));
        if (rand.nextFloat() < (massiveRaid ? 0.40F : (heavyRaid ? 0.25F : 0.12F))) {
            loot.add(new ItemStack(Items.ENCHANTED_GOLDEN_APPLE, 1));
        }

        // 5. Medical stims, ballistic armor plates & recruit currency
        loot.add(new ItemStack(SemcsRegistries.COMBAT_STIM.get(), (heavyRaid ? 2 : 1) + rand.nextInt(2)));
        float plateRoll = rand.nextFloat();
        if (plateRoll < (massiveRaid ? 0.45F : (heavyRaid ? 0.30F : 0.20F))) {
            loot.add(new ItemStack(SemcsRegistries.ARMOR_PLATE_T5.get(), 1));
            loot.add(new ItemStack(SemcsRegistries.HELMET_PLATE_T5.get(), 1));
        } else if (heavyRaid || plateRoll < 0.75F) {
            loot.add(new ItemStack(SemcsRegistries.ARMOR_PLATE_T4.get(), heavyRaid && rand.nextBoolean() ? 2 : 1));
            loot.add(new ItemStack(SemcsRegistries.HELMET_PLATE_T4.get(), 1));
        } else {
            loot.add(new ItemStack(SemcsRegistries.ARMOR_PLATE_T3.get(), 1 + rand.nextInt(2)));
            loot.add(new ItemStack(SemcsRegistries.HELMET_PLATE_T3.get(), 1));
        }
        loot.add(new ItemStack(Items.EMERALD, (heavyRaid ? 12 : 8) + rand.nextInt(9)));
        loot.add(new ItemStack(Items.EXPERIENCE_BOTTLE, (heavyRaid ? 8 : 5) + rand.nextInt(7)));

        List<Integer> slots = new ArrayList<>(crate.getContainerSize());
        for (int i = 0; i < crate.getContainerSize(); i++) {
            slots.add(i);
        }
        Collections.shuffle(slots, new java.util.Random(rand.nextLong()));
        int count = Math.min(loot.size(), slots.size());
        for (int i = 0; i < count; i++) {
            crate.setItem(slots.get(i), loot.get(i));
        }
    }

    private static ItemStack rollBonusAttachment(RandomSource rand) {
        List<ResourceLocation> allAtts = new ArrayList<>();
        for (var entry : TimelessAPI.getAllCommonAttachmentIndex()) {
            allAtts.add(entry.getKey());
        }
        if (!allAtts.isEmpty()) {
            ResourceLocation picked = allAtts.get(rand.nextInt(allAtts.size()));
            ItemStack att = AttachmentItemBuilder.create().setId(picked).setCount(1).build();
            if (!att.isEmpty()) {
                return att;
            }
        }
        for (int i = 0; i < BONUS_ATTACHMENTS.length; i++) {
            ResourceLocation id = BONUS_ATTACHMENTS[(rand.nextInt(BONUS_ATTACHMENTS.length) + i) % BONUS_ATTACHMENTS.length];
            if (TimelessAPI.getCommonAttachmentIndex(id).isPresent()) {
                return AttachmentItemBuilder.create().setId(id).setCount(1).build();
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack rollRewardGun(RandomSource rand) {
        // Dynamically collect guns across ALL loaded TaCZ gunpacks (base + installed addons)
        List<ResourceLocation> packPrimary = new ArrayList<>();
        List<ResourceLocation> basePrimary = new ArrayList<>();
        List<ResourceLocation> allValid = new ArrayList<>();

        for (var entry : TimelessAPI.getAllCommonGunIndex()) {
            ResourceLocation id = entry.getKey();
            var idx = entry.getValue();
            if (idx == null || idx.getGunData() == null || idx.getGunData().getAmmoId() == null) {
                continue;
            }
            if (TimelessAPI.getCommonAmmoIndex(idx.getGunData().getAmmoId()).isEmpty()) {
                continue;
            }
            allValid.add(id);
            String type = idx.getType();
            if ("pistol".equalsIgnoreCase(type)) {
                continue;
            }
            if ("tacz".equals(id.getNamespace())) {
                basePrimary.add(id);
            } else {
                packPrimary.add(id);
            }
        }

        // Strongly favor non-base TaCZ gunpack weapons (75%) when external packs are installed,
        // while keeping elite faction loadouts & base guns (25%) in rotation.
        boolean preferExternal = !packPrimary.isEmpty() && rand.nextFloat() < 0.75F;
        if (preferExternal) {
            ResourceLocation gunId = packPrimary.get(rand.nextInt(packPrimary.size()));
            ItemStack built = buildPackGunStack(gunId, rand);
            if (!built.isEmpty()) {
                return built;
            }
        }

        // 25% branch (or if no external packs): mix elite faction loadouts & full gun pool
        if (allValid.isEmpty() || rand.nextBoolean()) {
            for (int attempt = 0; attempt < 8; attempt++) {
                String faction = ELITE_LOADOUT_FACTIONS[rand.nextInt(ELITE_LOADOUT_FACTIONS.length)];
                WeaponClass cls = REWARD_CLASSES[rand.nextInt(REWARD_CLASSES.length)];
                UnitLoadout loadout = ClassLoadouts.pick(faction, cls, rand);
                if (loadout != null && loadout.gunId != null
                        && TimelessAPI.getCommonGunIndex(loadout.gunId).isPresent()) {
                    return buildGunStack(loadout);
                }
            }
        }

        List<ResourceLocation> pool = !packPrimary.isEmpty() ? packPrimary
                : (!basePrimary.isEmpty() ? basePrimary : allValid);
        if (!pool.isEmpty()) {
            ResourceLocation gunId = pool.get(rand.nextInt(pool.size()));
            ItemStack built = buildPackGunStack(gunId, rand);
            if (!built.isEmpty()) {
                return built;
            }
        }

        for (int i = 0; i < FALLBACK_GUNS.length; i++) {
            ResourceLocation gunId = FALLBACK_GUNS[(rand.nextInt(FALLBACK_GUNS.length) + i) % FALLBACK_GUNS.length];
            ItemStack built = buildPackGunStack(gunId, rand);
            if (!built.isEmpty()) {
                return built;
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack buildPackGunStack(ResourceLocation gunId, RandomSource rand) {
        var idxOpt = TimelessAPI.getCommonGunIndex(gunId);
        if (idxOpt.isEmpty() || idxOpt.get().getGunData() == null) {
            return ItemStack.EMPTY;
        }
        var data = idxOpt.get().getGunData();
        int mag = Math.max(1, data.getAmmoAmount());
        FireMode mode = FireMode.AUTO;
        var modes = data.getFireModeSet();
        if (modes != null && !modes.isEmpty()) {
            mode = modes.contains(FireMode.AUTO) ? FireMode.AUTO : modes.get(0);
        }
        ItemStack stack = GunItemBuilder.create()
                .setId(gunId)
                .setAmmoCount(mag)
                .setAmmoInBarrel(true)
                .setFireMode(mode)
                .setCount(1)
                .build();
        if (stack.isEmpty()) {
            return stack;
        }
        installRandomCompatibleAttachments(stack, gunId.getNamespace(), rand);
        return stack;
    }

    private static void installRandomCompatibleAttachments(ItemStack gunStack, String gunNamespace, RandomSource rand) {
        IGun iGun = IGun.getIGunOrNull(gunStack);
        if (iGun == null) {
            return;
        }
        List<ItemStack> samePack = new ArrayList<>();
        List<ItemStack> anyPack = new ArrayList<>();
        for (var entry : TimelessAPI.getAllCommonAttachmentIndex()) {
            var attType = entry.getValue().getType();
            if (!iGun.allowAttachmentType(gunStack, attType)) {
                continue;
            }
            ItemStack att = AttachmentItemBuilder.create().setId(entry.getKey()).setCount(1).build();
            if (att.isEmpty() || !iGun.allowAttachment(gunStack, att)) {
                continue;
            }
            if (gunNamespace.equals(entry.getKey().getNamespace())) {
                samePack.add(att);
            } else {
                anyPack.add(att);
            }
        }
        int targetCount = 1 + rand.nextInt(2); // 1-2 compatible attachments
        List<ItemStack> pool = !samePack.isEmpty() ? samePack : anyPack;
        if (pool.isEmpty()) {
            return;
        }
        Collections.shuffle(pool, new java.util.Random(rand.nextLong()));
        int installed = 0;
        for (ItemStack att : pool) {
            if (iGun.allowAttachment(gunStack, att)) {
                iGun.installAttachment(gunStack, att);
                installed++;
                if (installed >= targetCount) {
                    break;
                }
            }
        }
        if (installed < targetCount && !samePack.isEmpty() && !anyPack.isEmpty()) {
            Collections.shuffle(anyPack, new java.util.Random(rand.nextLong()));
            for (ItemStack att : anyPack) {
                if (iGun.allowAttachment(gunStack, att)) {
                    iGun.installAttachment(gunStack, att);
                    break;
                }
            }
        }
    }

    private static ItemStack buildGunStack(UnitLoadout loadout) {
        GunItemBuilder builder = GunItemBuilder.create()
                .setId(loadout.gunId)
                .setAmmoCount(Math.max(1, loadout.ammoCount))
                .setAmmoInBarrel(true)
                .setCount(1);
        if (loadout.fireMode != null) {
            try {
                builder.setFireMode(FireMode.valueOf(loadout.fireMode));
            } catch (IllegalArgumentException ignored) {
            }
        }
        loadout.scopeId.ifPresent(id -> attachIfValid(builder, id));
        loadout.muzzleId.ifPresent(id -> attachIfValid(builder, id));
        loadout.gripId.ifPresent(id -> attachIfValid(builder, id));
        return builder.build();
    }

    private static void attachIfValid(GunItemBuilder builder, ResourceLocation attId) {
        TimelessAPI.getCommonAttachmentIndex(attId)
                .ifPresent(idx -> builder.putAttachment(idx.getType(), attId));
    }

    private static void addMatchingAmmoStacks(List<ItemStack> loot, ItemStack gunStack,
                                              RandomSource rand, int stackCount) {
        IGun iGun = IGun.getIGunOrNull(gunStack);
        if (iGun == null) {
            return;
        }
        ResourceLocation gunId = iGun.getGunId(gunStack);
        if (gunId == null) {
            return;
        }
        var gunIdxOpt = TimelessAPI.getCommonGunIndex(gunId);
        if (gunIdxOpt.isEmpty() || gunIdxOpt.get().getGunData() == null) {
            return;
        }
        ResourceLocation ammoId = gunIdxOpt.get().getGunData().getAmmoId();
        if (ammoId == null) {
            return;
        }
        ItemStack probe = AmmoItemBuilder.create().setId(ammoId).setCount(1).build();
        if (probe.isEmpty()) {
            return;
        }
        int maxStack = Math.max(1, Math.min(60, probe.getMaxStackSize()));
        int perStack = maxStack <= 8 ? maxStack : Math.max(16, Math.min(maxStack, 30 + rand.nextInt(31)));
        for (int i = 0; i < stackCount; i++) {
            ItemStack ammo = AmmoItemBuilder.create().setId(ammoId).setCount(perStack).build();
            if (!ammo.isEmpty()) {
                loot.add(ammo);
            }
        }
    }
}
