package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity;
import com.atsuishio.superbwarfare.entity.vehicle.SodayoPickUpRocketEntity;
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.TurretAllyCompat;
import com.poseidon.sem_classsystem.compat.sbw.air.DriveAirplaneGoal;
import com.poseidon.sem_classsystem.compat.sbw.air.UcavSupport;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import com.poseidon.sem_classsystem.network.PacketArtilleryRadioAction;
import com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio;
import com.poseidon.sem_classsystem.world.ArtilleryBatterySavedData;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

// Handles Artillery Radio battery discovery, target-lock list collection, fire-mission dispatch
// (coordinate & entity-locked, including unloaded battery wakeup), and cancellation.
final class SbwArtilleryRadioHooks {

    private SbwArtilleryRadioHooks() {}

    static void setVehicleCrewEntityFireMission(VehicleEntity v, UUID ownerUuid, Entity target,
                                                long expiry, int salvoCount,
                                                int shellMode, int arcMode, int patternMode,
                                                int airWeaponMode) {
        for (Entity p : v.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)
                    && ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(m))) {
                MortarSupport.setEntityFireMission(m, target, expiry, salvoCount,
                        shellMode, arcMode, patternMode, airWeaponMode);
            }
        }
    }

    static void setVehicleCrewFireMission(VehicleEntity v, UUID ownerUuid, Vec3 missionVec,
                                          long expiry, int salvoCount) {
        setVehicleCrewFireMission(v, ownerUuid, missionVec, expiry, salvoCount, 0, 0, 0, 0, false);
    }

    static void setVehicleCrewFireMission(VehicleEntity v, UUID ownerUuid, Vec3 missionVec,
                                          long expiry, int salvoCount,
                                          int shellMode, int arcMode, int patternMode,
                                          int airWeaponMode, boolean autoY) {
        for (Entity p : v.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)
                    && ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(m))) {
                MortarSupport.setFireMission(m, missionVec, expiry, salvoCount,
                        shellMode, arcMode, patternMode, airWeaponMode, autoY);
            }
        }
    }

    static boolean clearVehicleCrewFireMission(VehicleEntity v, ServerPlayer owner) {
        boolean any = false;
        ServerLevel sl = v.level() instanceof ServerLevel s ? s : null;
        for (Entity p : v.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m)
                    && UnitCrewAdapter.isSameOwnerOrSquad(m, owner)) {
                if (MortarSupport.getActiveFireMission(m) != null) {
                    any = true;
                }
                MortarSupport.clearFireMission(m);
                if (sl != null) {
                    ArtillerySupportTracker.untrackActive(sl, m.getUUID());
                }
            }
        }
        return any;
    }

    @Nullable
    private static Mob pickArtilleryRepresentative(VehicleEntity v, UUID ownerUuid) {
        Mob best = null;
        int bestRank = Integer.MAX_VALUE;
        for (Entity p : v.getPassengers()) {
            if (!(p instanceof Mob m) || !m.isAlive() || !UnitCrewAdapter.isCrewCapable(m)
                    || !UnitCrewAdapter.canUseVehicles(m)
                    || !ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(m))) {
                continue;
            }
            int seat = v.getSeatIndex(m);
            int rank;
            if (seat >= 0 && VehicleWeapons.isCannonSeat(v, seat)) {
                rank = 0;
            } else if (seat >= 0 && VehicleWeapons.seatHasWeapon(v, seat)) {
                rank = 1;
            } else if (seat == 0) {
                rank = 2;
            } else {
                rank = 3;
            }
            if (rank < bestRank) {
                bestRank = rank;
                best = m;
            }
        }
        return best;
    }

    private static boolean artilleryVehicleHasAmmo(VehicleEntity v, UUID ownerUuid) {
        if (v instanceof SodayoPickUpRocketEntity) {
            return VehicleWeapons.countArtilleryAmmo(v) != 0;
        }
        for (Entity p : v.getPassengers()) {
            if (p instanceof Mob m && m.isAlive() && ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(m))) {
                int seatIdx = v.getSeatIndex(m);
                SeatInfo seat = seatIdx >= 0 ? v.getSeat(seatIdx) : null;
                boolean hasArtillerySlot = false;
                if (seat != null) {
                    for (int w = 0; w < seat.weapons().size(); w++) {
                        int role = VehicleWeapons.classifySlot(v, seatIdx, w);
                        if (role != VehicleWeapons.UNCLASSIFIED && role != VehicleWeapons.WEAPON_MG) {
                            hasArtillerySlot = true;
                            break;
                        }
                    }
                }
                if (hasArtillerySlot && (v.canShoot(m) || v.getAmmoCount(m) > 0)) {
                    return true;
                }
            }
        }
        return false;
    }

    static void syncLoadedBatteries(ServerLevel level) {
        String dim = level.dimension().location().toString();
        ArtilleryBatterySavedData data = ArtilleryBatterySavedData.get(level);
        for (LiveBattery lb : collectLiveBatteries(level, null)) {
            data.upsert(new ArtilleryBatterySavedData.BatteryRecord(
                    lb.rep().getUUID(), lb.ownerUuid(), dim, lb.pos(),
                    lb.roleTag(), lb.name(), lb.minRange(), lb.maxRange(), lb.ammoCount(), lb.capabilities()));
        }
    }

    private record LiveBattery(
            Mob rep,
            UUID ownerUuid,
            BlockPos pos,
            String roleTag,
            String name,
            double minRange,
            double maxRange,
            int ammoCount,
            int loadedRounds,
            int magCapacity,
            boolean readyToFire,
            int capabilities
    ) {}

    private static List<LiveBattery> collectLiveBatteries(ServerLevel level, @Nullable UUID ownerFilter) {
        List<LiveBattery> out = new ArrayList<>();
        Set<Integer> seenArtilleryVehicles = new HashSet<>();
        for (Mob mob : SbwAiHooks.snapshotOf(level).crewMobs) {
            if (!mob.isAlive()) continue;
            UUID owner = UnitCrewAdapter.getOwnerUuid(mob);
            if (owner == null || (ownerFilter != null && !ownerFilter.equals(owner))) continue;

            if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                    && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                    || UltimaRatioCompat.isTriomphant(v))
                    && UnitCrewAdapter.canUseVehicles(mob)) {
                if (!seenArtilleryVehicles.add(v.getId())) continue;
                Mob rep = pickArtilleryRepresentative(v, owner);
                if (rep == null) rep = mob;
                double minR = VehicleWeapons.computeArtilleryMinRange(v);
                double maxR = VehicleWeapons.computeArtilleryMaxRange(v);
                int ammoCount = VehicleWeapons.countArtilleryAmmo(v);
                if (ammoCount == 0 && artilleryVehicleHasAmmo(v, owner)) {
                    ammoCount = 1;
                }
                VehicleWeapons.ArtilleryLoadStatus loadStatus = VehicleWeapons.inspectArtilleryLoadStatus(v, rep);
                int caps = VehicleWeapons.computeRadioCapabilities(v);
                String roleTag = UltimaRatioCompat.isTriomphant(v) ? "SSBN" : "ARTY";
                out.add(new LiveBattery(rep, owner, v.blockPosition(), roleTag,
                        v.getDisplayName().getString(), minR, maxR, ammoCount,
                        loadStatus.loadedRounds(), loadStatus.magCapacity(), loadStatus.readyToFire(), caps));
            } else if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                    && HullClassifier.isAirplaneHull(v)
                    && v.getSeatIndex(mob) == 0
                    && UnitCrewAdapter.canFlyAirplanes(mob)) {
                if (!seenArtilleryVehicles.add(v.getId())) continue;
                HullClassifier.Role pRole = HullClassifier.roleOf(v);
                String tag = switch (pRole) {
                    case PLANE_GUNSHIP -> "GUNSHIP";
                    case PLANE_TRANSPORT -> "AIRDROP";
                    default -> "CAS";
                };
                double maxR = ClassSystemConfig.sbwPlaneCasRange();
                int caps = VehicleWeapons.computeRadioCapabilities(v);
                if (pRole == HullClassifier.Role.PLANE_TRANSPORT) {
                    int troops = 0;
                    for (Entity p : v.getPassengers()) {
                        if (p != mob && p instanceof Mob m && m.isAlive()
                                && UnitCrewAdapter.isCrewCapable(m) && !VehicleWeapons.controlsVehicleWeapon(m)) {
                            troops++;
                        }
                    }
                    int cap = Math.max(1, v.getMaxPassengers() - 1);
                    out.add(new LiveBattery(mob, owner, v.blockPosition(), tag,
                            v.getDisplayName().getString(), 45.0D, maxR, troops, troops, cap, troops > 0, caps));
                } else {
                    int ammoCount = VehicleWeapons.isTom6(v)
                            ? (VehicleWeapons.tom6HasMelon(v) ? 1 : 0)
                            : VehicleWeapons.countArtilleryAmmo(v);
                    boolean ready = !VehicleWeapons.isVehicleLowAmmo(v)
                            && (!VehicleWeapons.isTom6(v) || VehicleWeapons.tom6HasMelon(v));
                    out.add(new LiveBattery(mob, owner, v.blockPosition(), tag,
                            v.getDisplayName().getString(), 45.0D, maxR, ammoCount,
                            ready ? 1 : 0, 1, ready, caps));
                }
            } else if (UnitCrewAdapter.canFlyAirplanes(mob) && UcavSupport.hasClaim(mob)) {
                VehicleEntity ucav = UcavSupport.resolveClaimedUcav(mob);
                if (ucav != null && ucav.isAlive() && !ucav.isWreck() && seenArtilleryVehicles.add(ucav.getId())) {
                    double maxR = ClassSystemConfig.sbwPlaneCasRange();
                    int ammoCount = VehicleWeapons.countArtilleryAmmo(ucav);
                    boolean ready = !VehicleWeapons.isVehicleLowAmmo(ucav);
                    int caps = VehicleWeapons.computeRadioCapabilities(ucav);
                    out.add(new LiveBattery(mob, owner, ucav.blockPosition(), "UCAV",
                            ucav.getDisplayName().getString(), 45.0D, maxR, ammoCount,
                            ready ? 1 : 0, 1, ready, caps));
                }
            } else if (UnitCrewAdapter.canUseMortars(mob) && MortarSupport.hasClaim(mob)) {
                Type63Entity t63 = MortarSupport.resolveClaimedType63(mob);
                if (t63 != null && t63.isAlive()) {
                    double maxR = ClassSystemConfig.sbwType63MaxRange();
                    int loaded = 0;
                    for (ItemStack s : t63.getItems()) {
                        if (!s.isEmpty()) loaded += s.getCount();
                    }
                    int reserve = MortarSupport.countMediumRockets(mob, t63);
                    int ammoCount = reserve < 0 ? -1 : (loaded + reserve);
                    int cap = Math.max(1, t63.getItems().size());
                    boolean ready = loaded > 0 && SbwAiHooks.getType63Cooldown(t63) <= 0;
                    int caps = ArtilleryBatterySavedData.defaultCapsForRole("TYPE-63");
                    out.add(new LiveBattery(mob, owner, t63.blockPosition(), "TYPE-63",
                            mob.getDisplayName().getString(), 28.0D, maxR, ammoCount,
                            loaded, cap, ready, caps));
                    continue;
                }
                MortarEntity mortar = MortarSupport.resolveClaimedMortar(mob);
                if (mortar != null && mortar.isAlive()) {
                    double maxR = ClassSystemConfig.sbwMortarMaxRange();
                    IItemHandler tubeInv = mortar.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
                    int inTube = tubeInv != null ? tubeInv.getStackInSlot(MortarSupport.TUBE_SLOT).getCount() : 0;
                    int reserve = MortarSupport.countShells(mob, mortar);
                    int ammoCount = reserve < 0 ? -1 : (inTube + reserve);
                    boolean firingNow = mortar.getEntityData().get(MortarEntity.FIRE_TIME) != 0;
                    int caps = ArtilleryBatterySavedData.defaultCapsForRole("MORTAR");
                    out.add(new LiveBattery(mob, owner, mortar.blockPosition(), "MORTAR",
                            mob.getDisplayName().getString(), 28.0D, maxR, ammoCount,
                            inTube, 1, inTube > 0 && !firingNow, caps));
                }
            }
        }
        return out;
    }

    static List<PacketOpenArtilleryRadio.BatteryEntry> collectArtilleryBatteries(ServerPlayer player) {
        List<PacketOpenArtilleryRadio.BatteryEntry> out = new ArrayList<>();
        if (!(player.level() instanceof ServerLevel level)) return out;
        String dim = level.dimension().location().toString();
        ArtilleryBatterySavedData data = ArtilleryBatterySavedData.get(level);

        Set<UUID> liveUuids = new HashSet<>();
        for (LiveBattery lb : collectLiveBatteries(level, player.getUUID())) {
            liveUuids.add(lb.rep().getUUID());
            data.upsert(new ArtilleryBatterySavedData.BatteryRecord(
                    lb.rep().getUUID(), lb.ownerUuid(), dim, lb.pos(),
                    lb.roleTag(), lb.name(), lb.minRange(), lb.maxRange(), lb.ammoCount(), lb.capabilities()));
            double dist = Math.sqrt(lb.pos().distSqr(player.blockPosition()));
            out.add(new PacketOpenArtilleryRadio.BatteryEntry(
                    lb.rep().getId(), lb.rep().getUUID(), lb.roleTag(), lb.name(),
                    dist, lb.maxRange(), lb.ammoCount(),
                    lb.loadedRounds(), lb.magCapacity(), lb.readyToFire(), lb.capabilities()));
        }

        // Also surface owned batteries currently in unloaded chunks and wake them up
        for (var rec : data.forOwnerInDim(player.getUUID(), dim)) {
            if (liveUuids.contains(rec.unitUuid())) continue;
            if (level.isPositionEntityTicking(rec.pos())) {
                data.remove(rec.unitUuid());
                continue;
            }
            ArtillerySupportTracker.keepAreaEntityTicking(level, rec.pos());
            double dist = Math.sqrt(rec.pos().distSqr(player.blockPosition()));
            out.add(new PacketOpenArtilleryRadio.BatteryEntry(
                    -1, rec.unitUuid(), rec.roleTag(), rec.name(),
                    dist, rec.maxRange(), rec.lastAmmo(),
                    -1, 0, false, rec.capabilities()));
        }

        out.sort(Comparator.comparingDouble(PacketOpenArtilleryRadio.BatteryEntry::distance));
        return out;
    }

    // Collects live lockable targets (vehicles first, then notable enemy/allied units) within 1200m
    // for the Radio UI's [LOCK TARGET] mode. Excludes the player's own vehicles & units.
    static List<PacketOpenArtilleryRadio.TargetEntry> collectRadioTargets(ServerPlayer player) {
        List<PacketOpenArtilleryRadio.TargetEntry> out = new ArrayList<>();
        if (!(player.level() instanceof ServerLevel level)) return out;
        UUID me = player.getUUID();
        Vec3 origin = player.position();
        double maxRangeSq = 1200.0D * 1200.0D;
        Set<Integer> listedVehicleIds = new HashSet<>();

        for (Entity e : level.getAllEntities()) {
            if (e == null || !e.isAlive() || e == player) continue;
            double dSq = e.distanceToSqr(origin);
            if (dSq > maxRangeSq) continue;

            if (e instanceof VehicleEntity v && !v.isWreck()) {
                boolean ownVeh = false;
                for (Entity p : v.getPassengers()) {
                    if (p == player || (p instanceof Mob m && me.equals(UnitCrewAdapter.getOwnerUuid(m)))) {
                        ownVeh = true;
                        break;
                    }
                }
                if (ownVeh) continue;
                Mob ucavOp = UcavSupport.getAiOperator(v);
                if (ucavOp != null && me.equals(UnitCrewAdapter.getOwnerUuid(ucavOp))) continue;

                listedVehicleIds.add(v.getId());
                HullClassifier.Role r = HullClassifier.roleOf(v);
                String tag = HullClassifier.isAirplaneHull(v) ? "AIR"
                        : (HullClassifier.isHelicopterHull(v) ? "HELI"
                        : (UltimaRatioCompat.isTriomphant(v) ? "SSBN"
                        : (r == HullClassifier.Role.ARTILLERY ? "ARTY"
                        : (HullClassifier.isAirDefense(v) ? "AA" : "VEH"))));
                boolean allied = SbwAllyCompat.isFriendlyForSbw(player, v);
                BlockPos bp = v.blockPosition();
                out.add(new PacketOpenArtilleryRadio.TargetEntry(
                        v.getId(), v.getUUID(), tag, v.getDisplayName().getString(),
                        bp.getX(), bp.getY(), bp.getZ(), Math.sqrt(dSq), allied));
            }
        }

        for (Entity e : level.getAllEntities()) {
            if (!(e instanceof LivingEntity le) || !le.isAlive() || le == player) continue;
            if (le.getVehicle() instanceof VehicleEntity v && listedVehicleIds.contains(v.getId())) continue;
            if (le instanceof Mob m && me.equals(UnitCrewAdapter.getOwnerUuid(m))) continue;
            if (!(le instanceof AbstractUnit || le instanceof VdfUnitEntity
                    || le instanceof EnderDragon || le instanceof WitherBoss)) {
                continue;
            }
            double dSq = le.distanceToSqr(origin);
            if (dSq > maxRangeSq) continue;
            boolean allied = TurretAllyCompat.isFriendlyToOwner(level, me, player.getTeam(), le);
            BlockPos bp = le.blockPosition();
            out.add(new PacketOpenArtilleryRadio.TargetEntry(
                    le.getId(), le.getUUID(), "UNIT", le.getDisplayName().getString(),
                    bp.getX(), bp.getY(), bp.getZ(), Math.sqrt(dSq), allied));
        }

        out.sort((a, b) -> {
            boolean av = !"UNIT".equals(a.tag());
            boolean bv = !"UNIT".equals(b.tag());
            if (av != bv) return av ? -1 : 1;
            return Double.compare(a.distance(), b.distance());
        });
        if (out.size() > 64) {
            return new ArrayList<>(out.subList(0, 64));
        }
        return out;
    }

    @Nullable
    private static Mob resolveBatteryMob(ServerLevel level, int unitId, @Nullable UUID unitUuid) {
        if (unitUuid != null && level.getEntity(unitUuid) instanceof Mob m) {
            return m;
        }
        if (unitId >= 0 && level.getEntity(unitId) instanceof Mob m) {
            return m;
        }
        return null;
    }

    // Returns 1 = firing, 0 = invalid/not battery, -2 = out of range
    static int applyRadioFireMissionLoaded(ServerLevel level, UUID ownerUuid, Mob mob,
                                           BlockPos targetPos, int rounds,
                                           int shellMode, int arcMode, int patternMode,
                                           int airWeaponMode, boolean autoY) {
        if (!mob.isAlive() || !ownerUuid.equals(UnitCrewAdapter.getOwnerUuid(mob))) return 0;
        double maxR = -1.0D;
        double minR = 28.0D;
        Vec3 origin = mob.position();
        BlockPos originBlock = mob.blockPosition();
        VehicleEntity artyVehicle = null;
        VehicleEntity airVehicle = null;
        if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                || UltimaRatioCompat.isTriomphant(v))) {
            artyVehicle = v;
            maxR = VehicleWeapons.computeArtilleryMaxRange(v);
            minR = VehicleWeapons.computeArtilleryMinRange(v);
            origin = v.position();
            originBlock = v.blockPosition();
        } else if (mob.getVehicle() instanceof VehicleEntity v && !v.isWreck()
                && HullClassifier.isAirplaneHull(v) && UnitCrewAdapter.canFlyAirplanes(mob)) {
            airVehicle = v;
            maxR = ClassSystemConfig.sbwPlaneCasRange();
            minR = 45.0D;
            origin = v.position();
            originBlock = v.blockPosition();
        } else if (UnitCrewAdapter.canFlyAirplanes(mob) && UcavSupport.hasClaim(mob)) {
            VehicleEntity ucav = UcavSupport.resolveClaimedUcav(mob);
            if (ucav != null) {
                airVehicle = ucav;
                maxR = ClassSystemConfig.sbwPlaneCasRange();
                minR = 45.0D;
                origin = ucav.position();
                originBlock = ucav.blockPosition();
            }
        } else if (MortarSupport.hasClaim(mob)) {
            Type63Entity t63 = MortarSupport.resolveClaimedType63(mob);
            if (t63 != null) {
                maxR = ClassSystemConfig.sbwType63MaxRange();
                origin = t63.position();
                originBlock = t63.blockPosition();
            } else {
                MortarEntity mortar = MortarSupport.resolveClaimedMortar(mob);
                if (mortar != null) {
                    maxR = ClassSystemConfig.sbwMortarMaxRange();
                    origin = mortar.position();
                    originBlock = mortar.blockPosition();
                }
            }
        }
        if (maxR < 0.0D) return 0;
        Vec3 aimVec = Vec3.atCenterOf(targetPos);
        double distSq = origin.distanceToSqr(aimVec);
        // Planes & UCAVs can fly to the target instead of rejecting as out of range
        if (airVehicle == null && (distSq > maxR * maxR || distSq < minR * minR)) {
            return -2;
        }
        long durationSec = rounds > 0 ? Math.min(900L, Math.max(60L, rounds * 8L)) : 60L;
        if (airVehicle != null) {
            long travelSec = (long) Math.ceil(Math.sqrt(distSq) / 25.0D) + 60L;
            durationSec = Math.min(900L, Math.max(durationSec, travelSec));
        }
        long expiry = level.getGameTime() + 20L * durationSec;
        if (artyVehicle != null) {
            setVehicleCrewFireMission(artyVehicle, ownerUuid, aimVec, expiry, rounds,
                    shellMode, arcMode, patternMode, airWeaponMode, autoY);
        } else if (airVehicle != null) {
            if (mob.getVehicle() == airVehicle) {
                setVehicleCrewFireMission(airVehicle, ownerUuid, aimVec, expiry, rounds,
                        shellMode, arcMode, patternMode, airWeaponMode, autoY);
            } else {
                MortarSupport.setFireMission(mob, aimVec, expiry, rounds,
                        shellMode, arcMode, patternMode, airWeaponMode, autoY);
            }
            BoardVehicleGoal.clearParkDepot(mob);
            if (airVehicle.onGround() || DriveAirplaneGoal.isPlaneParked(mob)) {
                DriveAirplaneGoal.orderTakeoff(mob);
            }
        } else {
            MortarSupport.setFireMission(mob, aimVec, expiry, rounds,
                    shellMode, arcMode, patternMode, airWeaponMode, autoY);
        }
        ArtillerySupportTracker.trackActive(level, mob.getUUID(), originBlock, targetPos);
        return 1;
    }

    static boolean orderArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                           @Nullable UUID selectedUuid,
                                           List<UUID> selectedUuids,
                                           BlockPos targetPos,
                                           int salvoCount, int shellMode, int arcMode,
                                           int patternMode, int airWeaponMode, boolean autoY) {
        if (!(player.level() instanceof ServerLevel level)) return false;
        String dim = level.dimension().location().toString();
        Vec3 aimVec = Vec3.atCenterOf(targetPos);
        int rounds = Math.max(0, Math.min(999, salvoCount));
        int fired = 0;
        int waking = 0;
        int outOfRange = 0;

        record TargetRef(int id, @Nullable UUID uuid) {}
        List<TargetRef> targets = new ArrayList<>();
        if (selectedUuids != null && !selectedUuids.isEmpty()) {
            for (UUID u : selectedUuids) {
                if (u != null) targets.add(new TargetRef(-1, u));
            }
        } else if (selectedUnitId == PacketArtilleryRadioAction.ALL_IN_RANGE) {
            for (var entry : collectArtilleryBatteries(player)) {
                targets.add(new TargetRef(entry.unitId(), entry.unitUuid()));
            }
        } else {
            targets.add(new TargetRef(selectedUnitId, selectedUuid));
        }

        ArtilleryBatterySavedData data = ArtilleryBatterySavedData.get(level);
        Set<Integer> seenVehicles = new HashSet<>();
        for (TargetRef ref : targets) {
            Mob mob = resolveBatteryMob(level, ref.id(), ref.uuid());
            if (mob != null) {
                if (mob.getVehicle() instanceof VehicleEntity v && !seenVehicles.add(v.getId())) {
                    continue;
                }
                int res = applyRadioFireMissionLoaded(level, player.getUUID(), mob, targetPos, rounds,
                        shellMode, arcMode, patternMode, airWeaponMode, autoY);
                if (res == 1) fired++;
                else if (res == -2) outOfRange++;
                continue;
            }
            if (ref.uuid() != null) {
                var rec = data.get(ref.uuid());
                if (rec != null && player.getUUID().equals(rec.ownerUuid()) && dim.equals(rec.dimension())) {
                    String role = rec.roleTag();
                    boolean isAir = "CAS".equals(role) || "GUNSHIP".equals(role)
                            || "AIRDROP".equals(role) || "UCAV".equals(role);
                    double minR = rec.minRange();
                    double distSq = Vec3.atCenterOf(rec.pos()).distanceToSqr(aimVec);
                    if (!isAir && (distSq > rec.maxRange() * rec.maxRange() || distSq < minR * minR)) {
                        outOfRange++;
                        continue;
                    }
                    ArtillerySupportTracker.queuePending(level, player.getUUID(), rec, targetPos, rounds,
                            shellMode, arcMode, patternMode, airWeaponMode, autoY);
                    waking++;
                }
            }
        }

        if (fired > 0 || waking > 0) {
            String salvoTag = rounds > 0 ? (" (" + rounds + " rds)") : "";
            String status = fired > 0
                    ? (fired + " battery(s) firing" + (waking > 0 ? (", " + waking + " waking") : ""))
                    : ("waking " + waking + " distant battery(s)");
            player.displayClientMessage(Component.literal(String.format(
                            "Artillery Fire Mission [%d, %d] -> %s%s!",
                            targetPos.getX(), targetPos.getZ(), status, salvoTag))
                    .withStyle(ChatFormatting.GOLD), true);
            return true;
        }
        if (outOfRange > 0) {
            String rangeHint = "Target outside battery min/max range!";
            if (targets.size() == 1) {
                Mob single = resolveBatteryMob(level, targets.get(0).id(), targets.get(0).uuid());
                if (single != null && single.getVehicle() instanceof VehicleEntity v
                        && HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY) {
                    int dist = (int) Math.round(Math.sqrt(v.position().distanceToSqr(aimVec)));
                    int minI = (int) Math.round(VehicleWeapons.computeArtilleryMinRange(v));
                    int maxI = (int) Math.round(VehicleWeapons.computeArtilleryMaxRange(v));
                    rangeHint = String.format("Target at %dm outside %s range (%dm–%dm)!",
                            dist, v.getDisplayName().getString(), minI, maxI);
                }
            }
            player.displayClientMessage(Component.literal(rangeHint)
                    .withStyle(ChatFormatting.YELLOW), true);
        } else {
            player.displayClientMessage(Component.literal("Tuned artillery battery not found — Sneak+Use to re-select.")
                    .withStyle(ChatFormatting.RED), true);
        }
        return false;
    }

    static boolean orderArtilleryRadioFireEntity(ServerPlayer player, int selectedUnitId,
                                                 @Nullable UUID selectedUuid,
                                                 List<UUID> selectedUuids,
                                                 int targetEntityId, @Nullable UUID targetEntityUuid,
                                                 int salvoCount, int shellMode, int arcMode,
                                                 int patternMode, int airWeaponMode) {
        if (!(player.level() instanceof ServerLevel level)) return false;
        Entity rawTarget = targetEntityUuid != null ? level.getEntity(targetEntityUuid) : null;
        if (rawTarget == null && targetEntityId >= 0) {
            rawTarget = level.getEntity(targetEntityId);
        }
        if (rawTarget == null || !rawTarget.isAlive()
                || (rawTarget instanceof VehicleEntity tv && tv.isWreck())) {
            player.displayClientMessage(Component.literal("Locked target is no longer valid.")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }

        LivingEntity livingTarget = null;
        int targetVehId = -1;
        if (rawTarget instanceof LivingEntity le) {
            livingTarget = le;
            if (le.getVehicle() instanceof VehicleEntity tv && !tv.isWreck()) {
                targetVehId = tv.getId();
            }
        } else if (rawTarget instanceof VehicleEntity tv) {
            targetVehId = tv.getId();
            if (tv.getFirstPassenger() instanceof LivingEntity drv && drv.isAlive()) {
                livingTarget = drv;
            } else {
                for (Entity p : tv.getPassengers()) {
                    if (p instanceof LivingEntity le && le.isAlive()) {
                        livingTarget = le;
                        break;
                    }
                }
            }
        }
        Entity lockEnt = (rawTarget instanceof VehicleEntity)
                ? rawTarget
                : (livingTarget != null && livingTarget.getVehicle() instanceof VehicleEntity lv ? lv : rawTarget);

        record TargetRef(int id, @Nullable UUID uuid) {}
        List<TargetRef> batteries = new ArrayList<>();
        if (selectedUuids != null && !selectedUuids.isEmpty()) {
            for (UUID u : selectedUuids) {
                if (u != null) batteries.add(new TargetRef(-1, u));
            }
        } else if (selectedUnitId == PacketArtilleryRadioAction.ALL_IN_RANGE) {
            for (var entry : collectArtilleryBatteries(player)) {
                batteries.add(new TargetRef(entry.unitId(), entry.unitUuid()));
            }
        } else {
            batteries.add(new TargetRef(selectedUnitId, selectedUuid));
        }

        int rounds = Math.max(0, Math.min(999, salvoCount));
        int locked = 0;
        int outOfRange = 0;
        Set<Integer> seenVehicles = new HashSet<>();
        BlockPos targetBlock = lockEnt.blockPosition();
        Vec3 targetPos = lockEnt.getBoundingBox().getCenter();

        for (TargetRef ref : batteries) {
            Mob mob = resolveBatteryMob(level, ref.id(), ref.uuid());
            if (mob == null || !mob.isAlive() || !player.getUUID().equals(UnitCrewAdapter.getOwnerUuid(mob))) {
                continue;
            }
            VehicleEntity mounted = mob.getVehicle() instanceof VehicleEntity v && !v.isWreck() ? v : null;
            VehicleEntity ucav = mounted == null ? UcavSupport.resolveClaimedUcav(mob) : null;
            VehicleEntity activeVeh = mounted != null ? mounted : ucav;
            if (activeVeh != null) {
                if (activeVeh == lockEnt || !seenVehicles.add(activeVeh.getId())) continue;
                boolean isAir = HullClassifier.isAirplaneHull(activeVeh);
                boolean isArty = HullClassifier.roleOf(activeVeh) == HullClassifier.Role.ARTILLERY
                        || UltimaRatioCompat.isTriomphant(activeVeh);
                if (!isAir && !isArty) continue;
                if (isArty) {
                    double minR = VehicleWeapons.computeArtilleryMinRange(activeVeh);
                    double maxR = VehicleWeapons.computeArtilleryMaxRange(activeVeh);
                    double dSq = activeVeh.position().distanceToSqr(targetPos);
                    if (dSq > maxR * maxR || dSq < minR * minR) {
                        outOfRange++;
                        continue;
                    }
                }
                long durationSec = rounds > 0 ? Math.min(900L, Math.max(90L, rounds * 10L)) : 180L;
                long expiry = level.getGameTime() + 20L * durationSec;
                if (mounted != null) {
                    for (Entity p : activeVeh.getPassengers()) {
                        if (p instanceof PmcUnitEntity crewPmc && UnitCrewAdapter.isSameOwnerOrSquad(crewPmc, player)) {
                            SbwAiHooks.applyDesignatedAttack(crewPmc, livingTarget, targetVehId);
                        }
                    }
                    setVehicleCrewEntityFireMission(activeVeh, player.getUUID(), lockEnt, expiry,
                            rounds, shellMode, arcMode, patternMode, airWeaponMode);
                } else {
                    if (mob instanceof PmcUnitEntity opPmc) {
                        SbwAiHooks.applyDesignatedAttack(opPmc, livingTarget, targetVehId);
                    }
                    MortarSupport.setEntityFireMission(mob, lockEnt, expiry,
                            rounds, shellMode, arcMode, patternMode, airWeaponMode);
                }
                if (isAir) {
                    Mob driver = mounted != null && activeVeh.getFirstPassenger() instanceof Mob d ? d : mob;
                    BoardVehicleGoal.clearParkDepot(driver);
                    if (activeVeh.onGround() || DriveAirplaneGoal.isPlaneParked(driver)) {
                        DriveAirplaneGoal.orderTakeoff(driver);
                    }
                }
                ArtillerySupportTracker.trackActive(level, mob.getUUID(), activeVeh.blockPosition(), targetBlock);
                locked++;
            } else if (MortarSupport.hasClaim(mob)) {
                double maxR = MortarSupport.resolveClaimedType63(mob) != null
                        ? ClassSystemConfig.sbwType63MaxRange()
                        : ClassSystemConfig.sbwMortarMaxRange();
                double dSq = mob.position().distanceToSqr(targetPos);
                if (dSq > maxR * maxR || dSq < 28.0D * 28.0D) {
                    outOfRange++;
                    continue;
                }
                if (mob instanceof PmcUnitEntity pmc) {
                    SbwAiHooks.applyDesignatedAttack(pmc, livingTarget, targetVehId);
                }
                long durationSec = rounds > 0 ? Math.min(900L, Math.max(90L, rounds * 10L)) : 180L;
                MortarSupport.setEntityFireMission(mob, lockEnt, level.getGameTime() + 20L * durationSec,
                        rounds, shellMode, arcMode, patternMode, airWeaponMode);
                ArtillerySupportTracker.trackActive(level, mob.getUUID(), mob.blockPosition(), targetBlock);
                locked++;
            }
        }

        if (locked > 0) {
            String salvoTag = rounds > 0 ? (" (" + rounds + " rds)") : "";
            player.displayClientMessage(Component.literal(String.format(
                            "Radio LOCK [%s] -> %d battery(s) engaging%s!",
                            lockEnt.getDisplayName().getString(), locked, salvoTag))
                    .withStyle(ChatFormatting.GOLD), true);
            return true;
        }
        if (outOfRange > 0) {
            player.displayClientMessage(Component.literal("Locked target outside battery min/max range!")
                    .withStyle(ChatFormatting.YELLOW), true);
        } else {
            player.displayClientMessage(Component.literal("No tuned battery available for target lock.")
                    .withStyle(ChatFormatting.RED), true);
        }
        return false;
    }

    static void cancelArtilleryRadioFire(ServerPlayer player, int selectedUnitId,
                                         @Nullable UUID selectedUuid,
                                         List<UUID> selectedUuids) {
        if (!(player.level() instanceof ServerLevel level)) return;
        int cancelled = 0;
        Set<Integer> seenVehicles = new HashSet<>();
        if (selectedUuids != null && !selectedUuids.isEmpty()) {
            for (UUID u : selectedUuids) {
                if (u == null) continue;
                cancelled += ArtillerySupportTracker.cancelPending(level, player.getUUID(), u);
                Mob m = resolveBatteryMob(level, -1, u);
                if (m == null || !UnitCrewAdapter.isSameOwnerOrSquad(m, player)) continue;
                if (m.getVehicle() instanceof VehicleEntity v
                        && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                        || UltimaRatioCompat.isTriomphant(v)
                        || HullClassifier.isAirplaneHull(v))) {
                    if (seenVehicles.add(v.getId()) && clearVehicleCrewFireMission(v, player)) {
                        cancelled++;
                    }
                } else if (MortarSupport.getActiveFireMission(m) != null) {
                    MortarSupport.clearFireMission(m);
                    ArtillerySupportTracker.untrackActive(level, m.getUUID());
                    cancelled++;
                }
            }
        } else if (selectedUnitId == PacketArtilleryRadioAction.ALL_IN_RANGE
                || (selectedUnitId < 0 && selectedUuid == null)) {
            cancelled += ArtillerySupportTracker.cancelPending(level, player.getUUID(), null);
            for (var entry : collectArtilleryBatteries(player)) {
                Mob m = resolveBatteryMob(level, entry.unitId(), entry.unitUuid());
                if (m == null) continue;
                if (m.getVehicle() instanceof VehicleEntity v
                        && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                        || UltimaRatioCompat.isTriomphant(v)
                        || HullClassifier.isAirplaneHull(v))) {
                    if (seenVehicles.add(v.getId()) && clearVehicleCrewFireMission(v, player)) {
                        cancelled++;
                    }
                } else if (MortarSupport.getActiveFireMission(m) != null) {
                    MortarSupport.clearFireMission(m);
                    ArtillerySupportTracker.untrackActive(level, m.getUUID());
                    cancelled++;
                }
            }
        } else {
            if (selectedUuid != null) {
                cancelled += ArtillerySupportTracker.cancelPending(level, player.getUUID(), selectedUuid);
            }
            Mob m = resolveBatteryMob(level, selectedUnitId, selectedUuid);
            if (m != null && UnitCrewAdapter.isSameOwnerOrSquad(m, player)) {
                if (m.getVehicle() instanceof VehicleEntity v
                        && (HullClassifier.roleOf(v) == HullClassifier.Role.ARTILLERY
                        || UltimaRatioCompat.isTriomphant(v)
                        || HullClassifier.isAirplaneHull(v))) {
                    if (clearVehicleCrewFireMission(v, player)) {
                        cancelled++;
                    }
                } else if (MortarSupport.getActiveFireMission(m) != null) {
                    MortarSupport.clearFireMission(m);
                    ArtillerySupportTracker.untrackActive(level, m.getUUID());
                    cancelled++;
                }
            }
        }
        player.displayClientMessage(Component.literal(cancelled > 0
                        ? "Cancelled Fire Mission on " + cancelled + " battery(s)."
                        : "No active Fire Mission to cancel.")
                .withStyle(ChatFormatting.YELLOW), true);
    }
}
