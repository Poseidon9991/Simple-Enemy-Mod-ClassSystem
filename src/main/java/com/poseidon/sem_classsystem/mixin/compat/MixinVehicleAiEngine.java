package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.FcpCompat;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.UUID;

// Holds FCP 2.0+ engine start key for AI drivers in VehicleEntity.baseTick, prevents
// SBW's built-in passenger auto-fire loop from shooting autonomously on artillery vehicles,
// enforces the 65% AI vehicle/heli machine-gun fire-rate reduction, and syncs FCP HIMARS pod elevation on client.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity")
public abstract class MixinVehicleAiEngine {

    @Inject(method = {"baseTick()V", "m_6075_()V"}, at = @At("HEAD"), remap = false, require = 0)
    private void semcs$suppressArtilleryAutoFire(CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (self.level().isClientSide() || self.getPassengers().isEmpty()) return;
        if (HullClassifier.roleOf(self) != HullClassifier.Role.ARTILLERY || HullClassifier.isType63(self)) {
            return;
        }
        if (!self.getAiTurretTargetUUID().isEmpty()) {
            self.setAiTurretTargetUUID("");
        }
        if (!self.getAiPassengerWeaponTargetUUID().isEmpty()) {
            self.setAiPassengerWeaponTargetUUID("");
        }
        for (Entity p : self.getPassengers()) {
            if (p instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob) && mob.getTarget() != null) {
                mob.setTarget(null);
            }
        }
    }

    @Inject(method = {"baseTick()V", "m_6075_()V"}, at = @At("TAIL"), remap = false, require = 0)
    private void semcs$aiHoldsStartAndClientPod(CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (self.getPassengers().isEmpty()) return;
        if (self.level().isClientSide()) {
            if (!self.isWreck()) {
                if (FcpCompat.isFcp(self) && VehicleWeapons.hasCoordTargetSupport(self)) {
                    Entity ctrl = self.getNthEntity(self.getTurretControllerIndex());
                    if (ctrl instanceof Mob) {
                        self.adjustTurretAngle();
                    }
                }
                // SBW's handleClientSync() skips yaw/pitch lerp when interpolationSteps <= 0, freezing
                // stationary hull-pivoting tanks/SPGs on client. Keep non-air/non-ship AI hulls synced smoothly.
                if (self.getFirstPassenger() instanceof Mob m
                        && UnitCrewAdapter.isCrewCapable(m)
                        && !HullClassifier.isAirHull(self)
                        && !HullClassifier.isShipHull(self)) {
                    float yawDiff = Mth.wrapDegrees(self.getServerYaw() - self.getYRot());
                    if (Math.abs(yawDiff) > 0.25F) {
                        self.setYRot(self.getYRot() + yawDiff * 0.22F);
                    }
                    float pitchDiff = Mth.wrapDegrees(self.getServerPitch() - self.getXRot());
                    if (Math.abs(pitchDiff) > 0.25F) {
                        self.setXRot(self.getXRot() + pitchDiff * 0.22F);
                    }
                }
                // Snap stale pre-mount / packet-desync old coords on seated Mob passengers so frustum
                // culling and seat interpolation never flicker on mount or seat changes.
                for (Entity p : self.getPassengers()) {
                    if (p instanceof Mob) {
                        double dx = p.getX() - p.xOld;
                        double dy = p.getY() - p.yOld;
                        double dz = p.getZ() - p.zOld;
                        if (dx * dx + dy * dy + dz * dz > 4.0D) {
                            p.xOld = p.xo = p.getX();
                            p.yOld = p.yo = p.getY();
                            p.zOld = p.zo = p.getZ();
                        }
                    }
                }
            }
            return;
        }
        if (!UnitCrewAdapter.isCrewCapable(self.getFirstPassenger())
                && !UnitCrewAdapter.hasInfiniteVehicleSupply(self)) return;
        if (FcpCompat.isFcp(self) && FcpCompat.engineBlocked(self)) {
            FcpCompat.holdEngineStart(self);
        }
        // Keep non-PMC/BHQ vehicles (US, RU, Terrorist, VDF) loaded even when spawned empty
        if (self.tickCount % 20 == 0 && UnitCrewAdapter.hasInfiniteVehicleSupply(self)) {
            VehicleWeapons.ensureInfiniteFactionMagazinesLoaded(self);
        }
    }

    @Inject(
            method = "vehicleShoot(Lnet/minecraft/world/entity/LivingEntity;Ljava/lang/String;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$throttleAiMgNamed2(LivingEntity shooter, String weaponName, CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (!self.level().isClientSide() && VehicleWeapons.shouldThrottleAiMgShot(self, shooter, weaponName)) {
            ci.cancel();
        }
    }

    @Inject(
            method = "vehicleShoot(Lnet/minecraft/world/entity/LivingEntity;Ljava/util/UUID;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$throttleAiMgSeat(LivingEntity shooter, UUID uuid, Vec3 targetPos, CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (!self.level().isClientSide() && VehicleWeapons.shouldThrottleAiMgShot(self, shooter, null)) {
            ci.cancel();
        }
    }

    @Inject(
            method = "vehicleShoot(Lnet/minecraft/world/entity/LivingEntity;Ljava/lang/String;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$throttleAiMgNamed(LivingEntity shooter, String weaponName, Vec3 targetPos, CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (!self.level().isClientSide() && VehicleWeapons.shouldThrottleAiMgShot(self, shooter, weaponName)) {
            ci.cancel();
        }
    }

    @Inject(
            method = "vehicleShoot(Lnet/minecraft/world/entity/LivingEntity;Ljava/lang/String;Ljava/util/UUID;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$throttleAiMgNamedUuid(LivingEntity shooter, String weaponName, UUID uuid, Vec3 targetPos, CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (!self.level().isClientSide() && VehicleWeapons.shouldThrottleAiMgShot(self, shooter, weaponName)) {
            ci.cancel();
        }
    }
}
