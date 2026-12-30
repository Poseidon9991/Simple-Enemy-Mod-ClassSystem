package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import com.poseidon.sem_classsystem.compat.sbw.VehicleWeapons;
import com.poseidon.sem_classsystem.compat.sbw.ground.BoardVehicleGoal;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

import java.util.List;

// Unified parachute manager for BOTH emergency mid-air aircraft ejection (BailOutVehicleGoal)
// and transport paradrop insertion (A400M / PLANE_TRANSPORT).
// Uses vanilla SLOW_FALLING + persistent timestamp so chutes survive server reloads with zero hang risk.
public final class AirDropSupport {

    public static final String NBT_PARACHUTE_UNTIL = "semcs_parachute_until";
    private static final int CHUTE_DURATION_TICKS = 600;

    private AirDropSupport() {}

    public static void ejectWithParachute(Mob mob, VehicleEntity aircraft, int seatIndex) {
        BoardVehicleGoal.clearVehicle(mob);
        BoardVehicleGoal.clearParkDepot(mob);
        BoardVehicleGoal.clearParkFieldSpot(mob);
        DriveAirplaneGoal.clearPlaneOrders(mob);
        DriveHelicopterGoal.clearHeliOrders(mob);
        mob.stopRiding();

        // Clear the fuselage/tailplane upward and slightly laterally by seat index
        double yawRad = Math.toRadians(aircraft.getYRot());
        double rx = -Math.cos(yawRad);
        double rz = -Math.sin(yawRad);
        double side = ((seatIndex & 1) == 0 ? 1.0D : -1.0D) * (1.4D + (seatIndex * 0.45D));
        mob.setPos(aircraft.getX() + rx * side,
                aircraft.getY() + Math.max(2.6D, aircraft.getBbHeight() + 1.0D),
                aircraft.getZ() + rz * side);
        mob.setDeltaMovement(rx * side * 0.14D, 0.52D, rz * side * 0.14D);
        deployChute(mob);
    }

    public static boolean hasParatroopers(VehicleEntity plane, Mob pilot) {
        for (Entity p : plane.getPassengers()) {
            if (p == pilot || !(p instanceof Mob mob) || !mob.isAlive()) continue;
            if (!UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (!VehicleWeapons.controlsVehicleWeapon(mob)) return true;
        }
        return false;
    }

    public static boolean tryDropNextParatrooper(VehicleEntity plane, Mob pilot) {
        for (Entity p : List.copyOf(plane.getPassengers())) {
            if (p == pilot || !(p instanceof Mob mob) || !mob.isAlive()) continue;
            if (!UnitCrewAdapter.isCrewCapable(mob)) continue;
            if (VehicleWeapons.controlsVehicleWeapon(mob)) continue;

            BoardVehicleGoal.clearVehicle(mob);
            BoardVehicleGoal.rememberParkedVehicle(mob, plane);
            mob.stopRiding();

            double yawRad = Math.toRadians(plane.getYRot());
            double bx = Math.sin(yawRad);
            double bz = -Math.cos(yawRad);
            double aftOffset = Math.max(3.5D, plane.getBbWidth() * 0.45D);
            mob.setPos(plane.getX() + bx * aftOffset, plane.getY() - 1.2D, plane.getZ() + bz * aftOffset);
            Vec3 inherit = plane.getDeltaMovement().scale(0.25D);
            mob.setDeltaMovement(inherit.x, -0.10D, inherit.z);
            deployChute(mob);
            return true;
        }
        return false;
    }

    private static void deployChute(Mob mob) {
        mob.fallDistance = 0.0F;
        mob.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, CHUTE_DURATION_TICKS, 0, false, false, false));
        mob.getPersistentData().putLong(NBT_PARACHUTE_UNTIL, mob.level().getGameTime() + CHUTE_DURATION_TICKS);
        com.poseidon.sem_classsystem.entity.UnitCrewPresentation.setCrewActivity(
                mob, com.poseidon.sem_classsystem.entity.UnitCrewPresentation.ACTIVITY_PARACHUTING);
        if (mob.level() instanceof ServerLevel sl) {
            sl.playSound(null, mob.blockPosition(), SoundEvents.ARMOR_EQUIP_LEATHER,
                    SoundSource.NEUTRAL, 1.0F, 0.85F);
            sl.sendParticles(ParticleTypes.CLOUD, mob.getX(), mob.getY() + mob.getBbHeight() + 0.9D, mob.getZ(),
                    8, 0.55D, 0.15D, 0.55D, 0.02D);
        }
    }
}
