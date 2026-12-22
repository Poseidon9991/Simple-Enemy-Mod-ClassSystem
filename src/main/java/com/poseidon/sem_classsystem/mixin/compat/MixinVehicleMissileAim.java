package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.tools.EntityFindUtil;
import com.poseidon.sem_classsystem.compat.sbw.HullClassifier;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleMissileAim;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Corrects SBW's AI turret aim for beam-rider ATGMs and zero-gravity seekers,
// which otherwise get lofted by GunProp.GRAVITY's 0.05 schema default.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity")
public abstract class MixinVehicleMissileAim {

    @Inject(
            method = "turretAutoAimFromUuid(Ljava/lang/String;Lnet/minecraft/world/entity/LivingEntity;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$aimMissileByPhysics(String targetUuid, LivingEntity controller, CallbackInfo ci) {
        if (!(controller instanceof Mob mob) || !UnitCrewAdapter.isCrewCapable(mob)) return;
        VehicleEntity vehicle = (VehicleEntity) (Object) this;
        if (HullClassifier.roleOf(vehicle) == HullClassifier.Role.ARTILLERY && !HullClassifier.isType63(vehicle)) {
            ci.cancel();
            return;
        }
        Entity target = EntityFindUtil.findEntity(vehicle.level(), targetUuid);
        if (target == null) return;
        if (target.getVehicle() != null) target = target.getVehicle();

        Vec3 aim = VehicleMissileAim.aimOverride(vehicle, controller, target);
        if (aim == null) return;

        vehicle.turretAutoAimFromVector(aim);
        ci.cancel();
    }

    @Inject(
            method = "passengerWeaponAutoAimFormUuid(Ljava/lang/String;Lnet/minecraft/world/entity/LivingEntity;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$aimPassengerMissileByPhysics(String targetUuid, LivingEntity controller, CallbackInfo ci) {
        if (!(controller instanceof Mob mob) || !UnitCrewAdapter.isCrewCapable(mob)) return;
        VehicleEntity vehicle = (VehicleEntity) (Object) this;
        if (HullClassifier.roleOf(vehicle) == HullClassifier.Role.ARTILLERY && !HullClassifier.isType63(vehicle)) {
            ci.cancel();
            return;
        }
        Entity target = EntityFindUtil.findEntity(vehicle.level(), targetUuid);
        if (target == null) return;
        if (target.getVehicle() != null) target = target.getVehicle();

        Vec3 aim = VehicleMissileAim.aimOverride(vehicle, controller, target);
        if (aim == null) return;

        vehicle.passengerWeaponAutoAimFormVector(aim);
        ci.cancel();
    }
}
