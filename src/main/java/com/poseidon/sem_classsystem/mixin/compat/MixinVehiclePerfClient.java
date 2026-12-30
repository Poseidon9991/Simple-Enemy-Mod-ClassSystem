package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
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
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

// Client-only SBW VehicleEntity performance optimizations:
// 1. Turret-safe combined culling AABB (volatile-cached per tick, finite & bounded <=256m so empty OBBs
//    never return +/-Double.MAX_VALUE and hang Embeddium/EntityCulling).
// 2. Skips client-side move() collision prediction on non-local parked, unseen, or distant hulls.
// 3. Tightens far lerp interpolation steps, throttles far terrainCompact to 1/4 ticks, and culls
//    distant turret turn audio.
@Pseudo
@Mixin(VehicleEntity.class)
public abstract class MixinVehiclePerfClient extends Entity implements IVehicleSeen {

    @Unique private static final int semcs$FAR_INTERP_STEPS = 3;
    @Unique private static final int semcs$FAR_TERRAIN_STRIDE = 4;

    @Unique private static volatile boolean semcs$aabbMethodResolved = false;
    @Unique @Nullable private static Object semcs$motionUtilsInstance = null;
    @Unique @Nullable private static Method semcs$combinedAabbMethod = null;

    @Unique private long semcs$seenTick = IVehicleSeen.NEVER;
    @Unique @Nullable private volatile Object[] semcs$cullCache = null; // immutable pair: [Integer tick, AABB box]

    @Shadow(remap = false)
    private int interpolationSteps;

    protected MixinVehiclePerfClient(EntityType<?> type, Level level) {
        super(type, level);
    }

    @Unique
    private static void semcs$resolveCombinedAabb() {
        if (semcs$aabbMethodResolved) return;
        try {
            Class<?> cls = Class.forName("com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMotionUtils");
            Method m = cls.getMethod("calculateCombinedAABBOptimized", VehicleEntity.class);
            Object inst = null;
            if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                Field f = cls.getField("INSTANCE");
                inst = f.get(null);
            }
            semcs$motionUtilsInstance = inst;
            semcs$combinedAabbMethod = m;
        } catch (Throwable ignored) {
            semcs$motionUtilsInstance = null;
            semcs$combinedAabbMethod = null;
        }
        semcs$aabbMethodResolved = true;
    }

    @Unique
    private static boolean semcs$isValidCullBox(@Nullable AABB box) {
        if (box == null) return false;
        if (!Double.isFinite(box.minX) || !Double.isFinite(box.minY) || !Double.isFinite(box.minZ)
                || !Double.isFinite(box.maxX) || !Double.isFinite(box.maxY) || !Double.isFinite(box.maxZ)) {
            return false;
        }
        double sx = box.maxX - box.minX;
        double sy = box.maxY - box.minY;
        double sz = box.maxZ - box.minZ;
        return sx >= 0.0D && sy >= 0.0D && sz >= 0.0D
                && sx <= 256.0D && sy <= 256.0D && sz <= 256.0D;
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
        int curTick = this.tickCount;
        Object[] cached = this.semcs$cullCache;
        if (cached != null && ((Integer) cached[0]).intValue() == curTick) {
            return (AABB) cached[1];
        }
        AABB box = null;
        semcs$resolveCombinedAabb();
        Method m = semcs$combinedAabbMethod;
        if (m != null) {
            try {
                VehicleEntity self = (VehicleEntity) (Object) this;
                // Only invoke when the vehicle has non-empty OBBs or AABB enabled; empty OBBs return +-Double.MAX_VALUE!
                var obbs = self.getOBBs();
                if (obbs != null && !obbs.isEmpty()) {
                    Object raw = m.invoke(semcs$motionUtilsInstance, self);
                    if (raw instanceof AABB aabb && semcs$isValidCullBox(aabb)) {
                        box = aabb.inflate(3.0D);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (box == null) {
            box = super.getBoundingBoxForCulling();
        }
        this.semcs$cullCache = new Object[]{Integer.valueOf(curTick), box};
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
                || self instanceof DroneEntity) {
            return;
        }
        if (!VehicleClientLod.isLocal(self) && VehicleClientLod.far(self)) {
            ci.cancel();
        }
    }
}
