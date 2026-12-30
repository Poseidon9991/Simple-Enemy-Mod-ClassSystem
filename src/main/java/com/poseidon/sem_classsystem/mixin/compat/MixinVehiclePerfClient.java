package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMotionUtils;
import com.poseidon.sem_classsystem.bridge.IVehicleSeen;
import com.poseidon.sem_classsystem.client.VehicleClientLod;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

// Client-only SBW VehicleEntity performance optimizations:
// 1. Turret-safe combined culling AABB (cached per tick) so Embeddium/EntityCulling never hide
//    elevated turrets/barrels peeking over terrain crests.
// 2. Skips client-side move() collision prediction on non-local parked, unseen, or distant hulls.
// 3. Tightens far lerp interpolation steps, throttles far terrainCompact to 1/4 ticks, and culls
//    distant turret turn audio.
@Mixin(VehicleEntity.class)
public abstract class MixinVehiclePerfClient extends Entity implements IVehicleSeen {

    @Unique private static final int semcs$FAR_INTERP_STEPS = 3;
    @Unique private static final int semcs$FAR_TERRAIN_STRIDE = 4;

    @Unique private long semcs$seenTick = IVehicleSeen.NEVER;
    @Unique private AABB semcs$cullBox;
    @Unique private int semcs$cullBoxTick = -1;

    @Shadow(remap = false)
    private int interpolationSteps;

    protected MixinVehiclePerfClient(EntityType<?> type, Level level) {
        super(type, level);
    }

    @Override
    public long semcs$seenTick() {
        return this.semcs$seenTick;
    }

    @Override
    public void semcs$markSeen(long gameTime) {
        this.semcs$seenTick = gameTime;
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        if (!this.level().isClientSide() || !ClassSystemConfig.perfEmbeddiumVehicleCull()) {
            return super.getBoundingBoxForCulling();
        }
        AABB box = this.semcs$cullBox;
        if (box == null || this.semcs$cullBoxTick != this.tickCount) {
            try {
                box = VehicleMotionUtils.INSTANCE.calculateCombinedAABBOptimized((VehicleEntity) (Object) this).inflate(3.0D);
            } catch (Throwable ignored) {
                box = super.getBoundingBoxForCulling();
            }
            this.semcs$cullBox = box;
            this.semcs$cullBoxTick = this.tickCount;
        }
        return box;
    }

    @Inject(method = {"move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V",
            "m_6478_(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V"},
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$skipNonLocalClientMove(MoverType type, Vec3 motion, CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (!self.level().isClientSide() || type != MoverType.SELF || self instanceof DroneEntity) return;
        if (!VehicleClientLod.shouldSkipClientMove(self)) return;
        Vec3 delta = self.getDeltaMovement();
        if (delta.y != 0.0D) {
            self.setDeltaMovement(delta.x, 0.0D, delta.z);
        }
        ci.cancel();
    }

    @Inject(method = {"lerpTo(DDDFFIZ)V", "m_6453_(DDDFFIZ)V"},
            at = @At("RETURN"), remap = false, require = 0)
    private void semcs$tightFarLerp(double x, double y, double z, float yRot, float xRot,
                                    int steps, boolean teleport, CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (!self.level().isClientSide() || !ClassSystemConfig.perfClientVehicleSimLod()
                || self instanceof DroneEntity || VehicleClientLod.isLocal(self)) {
            return;
        }
        if (this.interpolationSteps > semcs$FAR_INTERP_STEPS && VehicleClientLod.far(self)) {
            this.interpolationSteps = semcs$FAR_INTERP_STEPS;
        }
    }

    @Inject(method = "terrainCompact(Ljava/util/List;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$throttleFarTerrainCompact(List<Vec3> points, CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (!self.level().isClientSide() || !ClassSystemConfig.perfClientVehicleSimLod()
                || self instanceof DroneEntity) {
            return;
        }
        if (((self.tickCount + self.getId()) & (semcs$FAR_TERRAIN_STRIDE - 1)) == 0) return;
        if (!VehicleClientLod.isLocal(self) && VehicleClientLod.far(self)) {
            ci.cancel();
        }
    }

    @Inject(method = "turretTurnSound(FFF)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$cullFarTurretTurnSound(float diffX, float diffY, float pitch, CallbackInfo ci) {
        VehicleEntity self = (VehicleEntity) (Object) this;
        if (!self.level().isClientSide() || !ClassSystemConfig.perfClientVehicleSimLod()
                || VehicleClientLod.isLocal(self)) {
            return;
        }
        int dist = ClassSystemConfig.perfClientVehicleFarSimDistance();
        if (dist > 0 && VehicleClientLod.beyondCamera(self.getX(), self.getY(), self.getZ(), Math.min(dist, 64))) {
            ci.cancel();
        }
    }
}
