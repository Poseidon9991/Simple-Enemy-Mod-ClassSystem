package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.gun.FireMode;
import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.gun.GunProp;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.mojang.logging.LogUtils;
import com.poseidon.sem_classsystem.compat.sbw.SbwWeaponSupport.SbwClass;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// Operates Superb Warfare handheld weapons (Javelin, Igla, RPG, SBW rifles/MGs)
// on foot for ALL unit types (AbstractUnit + VdfUnitEntity). Automatically draws
// Javelin/Igla/RPG from inventory when enemy armor/aircraft appear and restores the
// unit's primary rifle as soon as the vehicle is destroyed or out of range.
public class SbwHandheldWeaponGoal extends Goal {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int DEFAULT_AIM_TICKS = 15;
    private static final double SEMI_EXTRA_TICKS = 10.0D;
    private static final int HOSTILE_BACKPACK_RESERVE = 64;
    private static final Set<Item> BROKEN_ITEMS = ConcurrentHashMap.newKeySet();

    private final Mob unit;
    private int aimTicks = 0;
    private double shotClock = Double.NaN;
    private boolean lockTonePlayed = false;
    private int swapCheckCooldown = 0;
    private int vehicleScanCooldown = 0;
    private int lastSwapTargetId = -1;
    private int lastLockedTargetId = -1;
    private Item lastHeldItem = null;

    public SbwHandheldWeaponGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (this.unit.level().isClientSide()) return false;
        if (this.unit.isPassenger() || UnitCrewPresentation.shouldHideHeldWeapon(this.unit)) return false;
        if (!UnitCrewAdapter.canUseHandheldSbw(this.unit)) return false;

        LivingEntity target = this.unit.getTarget();
        boolean validTarget = UnitCrewAdapter.isValidTarget(this.unit, target);

        // Proactive enemy vehicle/aircraft scan when carrying a loaded Javelin / Igla / RPG
        if (--this.vehicleScanCooldown <= 0) {
            this.vehicleScanCooldown = 15;
            if (!validTarget || (!SbwWeaponSupport.isAirTarget(target) && !SbwWeaponSupport.isVehicleOrArmorTarget(target))) {
                LivingEntity vehCrew = scanForHostileVehicleCrew();
                if (vehCrew != null) {
                    this.unit.setTarget(vehCrew);
                    target = vehCrew;
                    validTarget = true;
                }
            }
        }

        if (!validTarget) {
            // No target (e.g. vehicle destroyed): immediately put Javelin/Igla away and restore primary rifle
            if (SbwWeaponSupport.isHoldingLauncher(this.unit)) {
                SbwWeaponSupport.trySmartSwapForTarget(this.unit, null);
            }
            return false;
        }

        if (this.swapCheckCooldown <= 0 || target.getId() != this.lastSwapTargetId) {
            this.swapCheckCooldown = 10;
            this.lastSwapTargetId = target.getId();
            SbwWeaponSupport.trySmartSwapForTarget(this.unit, target);
        } else {
            this.swapCheckCooldown--;
        }

        Item item = this.unit.getMainHandItem().getItem();
        if (BROKEN_ITEMS.contains(item)) return false;
        GunData gun = SbwWeaponSupport.usableGun(this.unit.getMainHandItem());
        if (gun == null) return false;

        SbwClass cls = SbwWeaponSupport.classOf(item, gun);
        if (SbwWeaponSupport.refusesTarget(this.unit, target, cls)) return false;

        return SbwWeaponSupport.hasAmmo(this.unit, gun);
    }

    @Override
    public boolean canContinueToUse() {
        if (this.unit.isPassenger() || UnitCrewPresentation.shouldHideHeldWeapon(this.unit)) return false;
        LivingEntity target = this.unit.getTarget();
        if (!UnitCrewAdapter.isValidTarget(this.unit, target)) {
            if (SbwWeaponSupport.isHoldingLauncher(this.unit)) {
                SbwWeaponSupport.trySmartSwapForTarget(this.unit, null);
            }
            return false;
        }
        if (this.unit.tickCount % 10 == 0 || target.getId() != this.lastSwapTargetId) {
            this.lastSwapTargetId = target.getId();
            SbwWeaponSupport.trySmartSwapForTarget(this.unit, target);
        }
        Item item = this.unit.getMainHandItem().getItem();
        if (BROKEN_ITEMS.contains(item)) return false;
        GunData gun = SbwWeaponSupport.usableGun(this.unit.getMainHandItem());
        if (gun == null) return false;
        SbwClass cls = SbwWeaponSupport.classOf(item, gun);
        if (SbwWeaponSupport.refusesTarget(this.unit, target, cls) || !SbwWeaponSupport.hasAmmo(this.unit, gun)) {
            if (cls == SbwClass.AT || cls == SbwClass.AA) {
                SbwWeaponSupport.trySmartSwapForTarget(this.unit, null);
            }
            return false;
        }
        return true;
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void start() {
        this.aimTicks = 0;
        this.shotClock = Double.NaN;
        this.lockTonePlayed = false;
        this.lastLockedTargetId = -1;
        this.lastHeldItem = null;
        UnitCrewAdapter.setInCombat(this.unit, true);
    }

    @Override
    public void stop() {
        this.aimTicks = 0;
        this.shotClock = Double.NaN;
        this.lockTonePlayed = false;
        this.lastLockedTargetId = -1;
        this.lastHeldItem = null;
        UnitCrewAdapter.setInCombat(this.unit, false);
        LivingEntity cur = this.unit.getTarget();
        if (!UnitCrewAdapter.isValidTarget(this.unit, cur)
                || (!SbwWeaponSupport.isAirTarget(cur) && !SbwWeaponSupport.isVehicleOrArmorTarget(cur))) {
            SbwWeaponSupport.trySmartSwapForTarget(this.unit, null);
        }
    }

    @Override
    public void tick() {
        LivingEntity target = this.unit.getTarget();
        if (target == null) return;
        Item heldItem = this.unit.getMainHandItem().getItem();
        if (BROKEN_ITEMS.contains(heldItem)) return;
        GunData gun = SbwWeaponSupport.usableGun(this.unit.getMainHandItem());
        if (gun == null) return;

        if (target.getId() != this.lastLockedTargetId || heldItem != this.lastHeldItem) {
            this.lastLockedTargetId = target.getId();
            this.lastHeldItem = heldItem;
            this.aimTicks = 0;
            this.lockTonePlayed = false;
            this.shotClock = Double.NaN;
        }

        SbwClass cls = SbwWeaponSupport.classOf(heldItem, gun);
        Entity aimEnt = target.getVehicle() instanceof VehicleEntity v && !v.isWreck() ? v : target;
        Vec3 aimPos = aimEnt.getBoundingBox().getCenter();
        this.unit.getLookControl().setLookAt(aimPos.x, aimPos.y, aimPos.z, 35.0F, 35.0F);
        facePoint(aimPos);

        if (!UnitCrewAdapter.isOwned(this.unit)) {
            topUpHostile(gun);
        }

        gun.tick(this.unit, true);
        if (gun.shouldStartReloading(this.unit)) {
            gun.startReload();
        }
        if (gun.shouldStartBolt()) {
            gun.startBolt();
        }

        if (!WeaponClassSupport.hasCombatLineOfSight(this.unit, target)) {
            this.aimTicks = 0;
            this.shotClock = Double.NaN;
            this.lockTonePlayed = false;
            return;
        }

        boolean lockLauncher = SbwWeaponSupport.requiresLockOn(this.unit.getMainHandItem().getItem());
        int requiredAim = lockLauncher ? Math.max(DEFAULT_AIM_TICKS, ClassSystemConfig.sbwLauncherLockTicks()) : DEFAULT_AIM_TICKS;
        if (lockLauncher && !this.lockTonePlayed && this.aimTicks == 4) {
            this.lockTonePlayed = true;
            this.unit.level().playSound(null, this.unit.blockPosition(),
                    SoundEvents.NOTE_BLOCK_BIT.value(), SoundSource.HOSTILE, 0.7F, 1.8F);
        }
        if (lockLauncher && this.aimTicks >= Math.max(4, requiredAim - 12)) {
            VehicleCrewCoordinator.recordLockWarning(target, this.aimTicks >= Math.max(4, requiredAim - 4), this.unit.position());
        }
        if (this.aimTicks < requiredAim) {
            this.aimTicks++;
            return;
        }

        double range = SbwWeaponSupport.rangeFor(cls);
        if (this.unit.distanceToSqr(aimEnt) > range * range || !gun.canShoot(this.unit)) {
            this.shotClock = Double.NaN;
            return;
        }

        double cooldown = 1200.0D / Math.max(1, gun.get(GunProp.RPM));
        FireMode mode = gun.selectedFireModeInfo().mode;
        if (mode == FireMode.SEMI || (mode == FireMode.BURST && gun.burstAmount.get() == 0)) {
            cooldown += SEMI_EXTRA_TICKS;
        }
        if (Double.isNaN(this.shotClock)) this.shotClock = cooldown;
        this.shotClock += 1.0D;

        double spread = (cls == SbwClass.AT || cls == SbwClass.AA) ? 0.35D : 2.2D;
        UUID lockUuid = aimEnt.getUUID();
        int shots = 0;
        while (this.shotClock >= cooldown && shots < 4 && gun.canShoot(this.unit)) {
            try {
                // zoom=true required by JavelinItem / IglaItem; lock onto vehicle hull UUID when mounted
                gun.shoot(this.unit, spread, true, lockUuid);
                if (lockLauncher) {
                    this.aimTicks = 0;
                    this.lockTonePlayed = false;
                    this.shotClock = Double.NaN;
                    return;
                }
            } catch (Throwable t) {
                latchBrokenFirePath(heldItem, t);
                return;
            }
            this.shotClock -= cooldown;
            shots++;
        }
        if (this.shotClock > cooldown) this.shotClock = cooldown;
    }

    @Nullable
    private LivingEntity scanForHostileVehicleCrew() {
        boolean hasAa = SbwWeaponSupport.hasAnyLoadedAntiArmorWeapon(this.unit, true);
        boolean hasAt = SbwWeaponSupport.hasAnyLoadedAntiArmorWeapon(this.unit, false);
        if (!hasAa && !hasAt) return null;

        double scanRange = hasAa ? Math.max(ClassSystemConfig.sbwAaRange(), ClassSystemConfig.sbwAtEngageRange())
                : ClassSystemConfig.sbwAtEngageRange();
        AABB box = this.unit.getBoundingBox().inflate(scanRange, hasAa ? 96.0D : 32.0D, scanRange);
        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (VehicleEntity veh : this.unit.level().getEntitiesOfClass(VehicleEntity.class, box,
                v -> v.isAlive() && !v.isWreck() && !v.getPassengers().isEmpty())) {
            boolean isAir = HullClassifier.isHelicopterHull(veh) || HullClassifier.isAirplaneHull(veh);
            if (isAir && !hasAa) continue;
            if (!isAir && !hasAt) continue;
            double maxR = isAir ? ClassSystemConfig.sbwAaRange() : ClassSystemConfig.sbwAtEngageRange();
            double dSq = this.unit.distanceToSqr(veh);
            if (dSq > maxR * maxR || (!isAir && dSq < 49.0D)) continue;

            LivingEntity crew = null;
            for (Entity p : veh.getPassengers()) {
                if (p instanceof LivingEntity le && le.isAlive() && UnitCrewAdapter.isValidTarget(this.unit, le)) {
                    crew = le;
                    break;
                }
            }
            if (crew == null || !WeaponClassSupport.hasCombatLineOfSight(this.unit, crew)) continue;
            double score = Math.sqrt(dSq) - (isAir ? 25.0D : 0.0D);
            if (score < bestScore) {
                bestScore = score;
                best = crew;
            }
        }
        return best;
    }

    private void facePoint(Vec3 pt) {
        double dx = pt.x - this.unit.getX();
        double dz = pt.z - this.unit.getZ();
        double dy = pt.y - this.unit.getEyeY();
        double flat = Math.sqrt(dx * dx + dz * dz);

        float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        float pitch = (float) (-(Mth.atan2(dy, flat) * Mth.RAD_TO_DEG));

        this.unit.setYRot(yaw);
        this.unit.yBodyRot = yaw;
        this.unit.yHeadRot = yaw;
        this.unit.setXRot(pitch);
    }

    private static void topUpHostile(GunData gun) {
        int mag = gun.get(GunProp.MAGAZINE);
        int floor = mag > 0 ? mag * 2 : HOSTILE_BACKPACK_RESERVE;
        if (gun.virtualAmmo.get() < floor) {
            gun.virtualAmmo.set(floor);
            gun.save();
        }
    }

    private static void latchBrokenFirePath(Item item, Throwable t) {
        if (BROKEN_ITEMS.add(item)) {
            LOGGER.error("SuperbWarfare handheld fire path threw for {}; skipping this item.", item, t);
        }
    }
}
