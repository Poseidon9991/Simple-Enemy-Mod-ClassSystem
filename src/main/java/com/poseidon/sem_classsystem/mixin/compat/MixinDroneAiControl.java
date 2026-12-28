package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.tools.EntityFindUtil;
import com.poseidon.sem_classsystem.compat.sbw.DroneSupport;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Enables non-Player AI units to drop munitions, ignore friendly collision crashes,
// and trigger kamikaze warheads / safe drops on destroy without SBW's assert crash.
@Pseudo
@Mixin(value = DroneEntity.class)
public abstract class MixinDroneAiControl {

    @Inject(method = {"baseTick", "m_6075_"}, at = @At("HEAD"), remap = false, require = 0)
    private void semcs$aiDropHead(CallbackInfo ci) {
        DroneEntity drone = (DroneEntity) (Object) this;
        if (drone.level().isClientSide()) return;
        if (!DroneSupport.isDroneFire(drone) || drone.getAmmo() <= 0 || drone.getEntityData().get(DroneEntity.IS_KAMIKAZE)) return;
        if (EntityFindUtil.findPlayer(drone.level(), drone.getEntityData().get(DroneEntity.CONTROLLER)) != null) return;

        Mob pilot = DroneSupport.getAiPilot(drone);
        if (pilot != null) {
            DroneSupport.aiDropMunition(drone, pilot);
            DroneSupport.setDroneFire(drone, false);
        }
    }

    @Inject(
            method = "hitEntityCrash(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$guardAiCrash(Player player, Entity target, CallbackInfo ci) {
        DroneEntity drone = (DroneEntity) (Object) this;
        if (drone.level().isClientSide() || player != null) return;
        if (EntityFindUtil.findPlayer(drone.level(), drone.getEntityData().get(DroneEntity.CONTROLLER)) != null) return;

        Mob pilot = DroneSupport.getAiPilot(drone);
        if (pilot == null) return;

        if (target == pilot || UnitCrewAdapter.isAllied(pilot, target)) {
            ci.cancel();
            return;
        }
        if (drone.getEntityData().get(DroneEntity.IS_KAMIKAZE)) {
            DroneSupport.aiKamikazeExplosion(drone);
            drone.discard();
            ci.cancel();
        }
    }

    @Inject(method = "destroy()V", at = @At("HEAD"), remap = false, require = 0)
    private void semcs$aiBomberDestroyDrops(CallbackInfo ci) {
        DroneEntity drone = (DroneEntity) (Object) this;
        if (drone.level().isClientSide()) return;
        if (drone.getAmmo() <= 0 || drone.getEntityData().get(DroneEntity.IS_KAMIKAZE)) return;
        if (EntityFindUtil.findPlayer(drone.level(), drone.getEntityData().get(DroneEntity.CONTROLLER)) != null) return;

        Mob pilot = DroneSupport.getAiPilot(drone);
        if (pilot == null) return;

        int guard = 0;
        while (drone.getAmmo() > 0 && guard++ < 16) {
            DroneSupport.aiDropMunition(drone, pilot);
        }
    }

    @Inject(method = "kamikazeExplosion", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$aiKamikazeHead(CallbackInfo ci) {
        DroneEntity drone = (DroneEntity) (Object) this;
        if (EntityFindUtil.findPlayer(drone.level(), drone.getEntityData().get(DroneEntity.CONTROLLER)) != null) return;

        if (DroneSupport.aiKamikazeExplosion(drone)) {
            ci.cancel();
        }
    }
}
