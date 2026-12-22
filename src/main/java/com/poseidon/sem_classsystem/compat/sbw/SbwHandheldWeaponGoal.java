package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.gun.FireMode;
import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.gun.GunProp;
import com.mojang.logging.LogUtils;
import com.poseidon.sem_classsystem.compat.sbw.SbwWeaponSupport.SbwClass;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import org.slf4j.Logger;

import java.util.EnumSet;

// Operates Superb Warfare handheld weapons (Javelin, Igla, RPG, SBW rifles/MGs)
// on foot for both AbstractUnit and VdfUnitEntity.
public class SbwHandheldWeaponGoal extends Goal {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int DEFAULT_AIM_TICKS = 15;
    private static final double SEMI_EXTRA_TICKS = 10.0D;
    private static final int HOSTILE_BACKPACK_RESERVE = 64;
    private static volatile boolean FIRE_PATH_BROKEN = false;

    private final Mob unit;
    private int aimTicks = 0;
    private double shotClock = Double.NaN;
    private boolean lockTonePlayed = false;
    private int swapCheckCooldown = 0;
    private int lastSwapTargetId = -1;

    public SbwHandheldWeaponGoal(Mob unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (FIRE_PATH_BROKEN || this.unit.level().isClientSide()) return false;
        if (this.unit.isPassenger() || UnitCrewPresentation.shouldHideHeldWeapon(this.unit)) return false;
        if (!UnitCrewAdapter.canUseHandheldSbw(this.unit)) return false;

        LivingEntity target = this.unit.getTarget();
        if (!UnitCrewAdapter.isValidTarget(this.unit, target)) return false;

        if (this.swapCheckCooldown <= 0 || target.getId() != this.lastSwapTargetId) {
            this.swapCheckCooldown = 10;
            this.lastSwapTargetId = target.getId();
            SbwWeaponSupport.trySmartSwapForTarget(this.unit, target);
        } else {
            this.swapCheckCooldown--;
        }

        GunData gun = SbwWeaponSupport.usableGun(this.unit.getMainHandItem());
        if (gun == null) return false;

        SbwClass cls = SbwWeaponSupport.classOf(this.unit.getMainHandItem().getItem(), gun);
        if (SbwWeaponSupport.refusesTarget(this.unit, target, cls)) return false;

        return SbwWeaponSupport.hasAmmo(this.unit, gun);
    }

    @Override
    public boolean canContinueToUse() {
        if (FIRE_PATH_BROKEN || this.unit.isPassenger() || UnitCrewPresentation.shouldHideHeldWeapon(this.unit)) return false;
        LivingEntity target = this.unit.getTarget();
        if (!UnitCrewAdapter.isValidTarget(this.unit, target)) return false;
        if (this.unit.tickCount % 10 == 0 || target.getId() != this.lastSwapTargetId) {
            this.lastSwapTargetId = target.getId();
            SbwWeaponSupport.trySmartSwapForTarget(this.unit, target);
        }
        GunData gun = SbwWeaponSupport.usableGun(this.unit.getMainHandItem());
        if (gun == null) return false;
        SbwClass cls = SbwWeaponSupport.classOf(this.unit.getMainHandItem().getItem(), gun);
        return !SbwWeaponSupport.refusesTarget(this.unit, target, cls)
                && SbwWeaponSupport.hasAmmo(this.unit, gun);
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
        UnitCrewAdapter.setInCombat(this.unit, true);
    }

    @Override
    public void stop() {
        this.aimTicks = 0;
        this.shotClock = Double.NaN;
        this.lockTonePlayed = false;
    }

    @Override
    public void tick() {
        LivingEntity target = this.unit.getTarget();
        if (target == null) return;
        GunData gun = SbwWeaponSupport.usableGun(this.unit.getMainHandItem());
        if (gun == null) return;

        SbwClass cls = SbwWeaponSupport.classOf(this.unit.getMainHandItem().getItem(), gun);
        this.unit.getLookControl().setLookAt(target, 30.0F, 30.0F);
        faceTarget(target);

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

        if (!this.unit.getSensing().hasLineOfSight(target)) {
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
        if (this.aimTicks < requiredAim) {
            this.aimTicks++;
            return;
        }

        double range = SbwWeaponSupport.rangeFor(cls);
        if (this.unit.distanceToSqr(target) > range * range || !gun.canShoot(this.unit)) {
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

        double spread = (cls == SbwClass.AT || cls == SbwClass.AA) ? 0.4D : 2.2D;
        int shots = 0;
        while (this.shotClock >= cooldown && shots < 4 && gun.canShoot(this.unit)) {
            try {
                // zoom=true required by JavelinItem / IglaItem
                gun.shoot(this.unit, spread, true, target.getUUID());
                this.lockTonePlayed = false;
            } catch (Throwable t) {
                latchBrokenFirePath(t);
                return;
            }
            this.shotClock -= cooldown;
            shots++;
        }
        if (this.shotClock > cooldown) this.shotClock = cooldown;
    }

    private void faceTarget(LivingEntity target) {
        double dx = target.getX() - this.unit.getX();
        double dz = target.getZ() - this.unit.getZ();
        double dy = target.getEyeY() - this.unit.getEyeY();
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

    private static void latchBrokenFirePath(Throwable t) {
        if (FIRE_PATH_BROKEN) return;
        FIRE_PATH_BROKEN = true;
        LOGGER.error("SuperbWarfare handheld fire path threw; disabling SbwHandheldWeaponGoal for this session.", t);
    }
}
