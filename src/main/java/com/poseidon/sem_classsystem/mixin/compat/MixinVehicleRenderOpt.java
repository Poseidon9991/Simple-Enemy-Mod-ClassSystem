package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.poseidon.sem_classsystem.bridge.IVehicleSeen;
import com.poseidon.sem_classsystem.client.ClientRappelState;
import com.poseidon.sem_classsystem.client.UnitMarkerStore;
import com.poseidon.sem_classsystem.client.VehicleClientLod;
import com.poseidon.sem_classsystem.compat.EmbeddiumCompat;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.map.VehicleMarker;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.nekoyuni.SimpleEnemyMod.client.system.ClientGlowManager;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Client-only rendering optimizations for Superb Warfare's VehicleRenderer:
// 1. Caches RenderType.entityTranslucent(ResourceLocation) per resolved texture.
// 2. Distance-culls destroyed vehicle wrecks beyond 96 blocks.
// 3. Applies Embeddium occlusion culling (SBW skips super.shouldRender, bypassing Sodium/Embeddium).
// 4. Stamps IVehicleSeen so unseen hulls skip client-side collision prediction in MixinVehiclePerfClient.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.client.renderer.entity.VehicleRenderer", remap = false)
public abstract class MixinVehicleRenderOpt {

    @Shadow(remap = false)
    public abstract ResourceLocation getTextureLocation(VehicleEntity animatable);

    @Unique
    private static final double semcs$WRECK_CULL_DIST_SQ = 96.0D * 96.0D;

    @Unique
    private static final Map<ResourceLocation, RenderType> semcs$TRANSLUCENT_CACHE = new ConcurrentHashMap<>();

    @Inject(method = "getRenderType(Lcom/atsuishio/superbwarfare/entity/vehicle/base/VehicleEntity;Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/renderer/MultiBufferSource;F)Lnet/minecraft/client/renderer/RenderType;",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$cacheVehicleRenderType(VehicleEntity vehicle, ResourceLocation texture,
                                              MultiBufferSource bufferSource, float partialTick,
                                              CallbackInfoReturnable<RenderType> cir) {
        ResourceLocation resolved = this.getTextureLocation(vehicle);
        if (resolved != null) {
            cir.setReturnValue(semcs$TRANSLUCENT_CACHE.computeIfAbsent(resolved, RenderType::entityTranslucent));
        }
    }

    @Inject(method = "shouldRender(Lcom/atsuishio/superbwarfare/entity/vehicle/base/VehicleEntity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$cullDistantWreck(VehicleEntity vehicle, Frustum frustum,
                                        double camX, double camY, double camZ,
                                        CallbackInfoReturnable<Boolean> cir) {
        if (vehicle.isWreck() && vehicle.distanceToSqr(camX, camY, camZ) > semcs$WRECK_CULL_DIST_SQ) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "shouldRender(Lcom/atsuishio/superbwarfare/entity/vehicle/base/VehicleEntity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z",
            at = @At("RETURN"), cancellable = true, remap = false, require = 0)
    private void semcs$embeddiumOcclusionAndSeenStamp(VehicleEntity vehicle, Frustum frustum,
                                                      double camX, double camY, double camZ,
                                                      CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ()) return;
        if (ClassSystemConfig.perfEmbeddiumVehicleCull()
                && !vehicle.noCulling
                && !VehicleClientLod.isLocal(vehicle)
                && !ClientGlowManager.shouldGlow(vehicle.getId())
                && !EmbeddiumCompat.isEntityVisible(vehicle)) {
            cir.setReturnValue(false);
            return;
        }
        if (vehicle instanceof IVehicleSeen seen) {
            seen.semcs$markSeen(vehicle.level().getGameTime());
        }
    }

    @Inject(method = "render(Lcom/atsuishio/superbwarfare/entity/vehicle/base/VehicleEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("TAIL"), remap = false, require = 0)
    private void semcs$renderRappelWires(VehicleEntity vehicle, float entityYaw, float partialTick,
                                         PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                                         CallbackInfo ci) {
        if (vehicle.onGround() || vehicle.isWreck()) return;
        long now = vehicle.level().getGameTime();
        boolean active = ClientRappelState.isHeliRappelling(vehicle.getId(), now);
        if (!active) {
            VehicleMarker vm = UnitMarkerStore.vehicleMarkerById(vehicle.getId());
            active = vm != null && "RAPPEL".equals(vm.statusTag());
        }
        if (!active) return;

        float yawRad = (float) Math.toRadians(Mth.rotLerp(partialTick, vehicle.yRotO, vehicle.getYRot()));
        float rx = -Mth.cos(yawRad);
        float rz = -Mth.sin(yawRad);
        float sideOff = (float) (vehicle.getBbWidth() * 0.44D + 0.35D);
        float attachY = (float) Math.max(0.4D, vehicle.getBbHeight() * 0.32D);

        float length = semcs$ropeDropLength(vehicle, attachY);
        if (length < 1.2F) return;

        VertexConsumer vc = buffer.getBuffer(RenderType.leash());
        Matrix4f mat = poseStack.last().pose();
        semcs$drawRopeRibbon(vc, mat, packedLight, rx * sideOff, attachY, rz * sideOff, length);
        semcs$drawRopeRibbon(vc, mat, packedLight, -rx * sideOff, attachY, -rz * sideOff, length);
    }

    @Unique
    private static float semcs$ropeDropLength(VehicleEntity vehicle, float attachY) {
        var level = vehicle.level();
        int bx = vehicle.getBlockX();
        int bz = vehicle.getBlockZ();
        int startY = Mth.floor(vehicle.getY() + attachY);
        int minY = Math.max(level.getMinBuildHeight(), startY - 15);
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = startY; y >= minY; y--) {
            p.set(bx, y, bz);
            if (!level.getBlockState(p).getCollisionShape(level, p).isEmpty()) {
                return Mth.clamp((float) (vehicle.getY() + attachY - (y + 1.0D)), 1.0F, 14.0F);
            }
        }
        return 12.0F;
    }

    @Unique
    private static void semcs$drawRopeRibbon(VertexConsumer vc, Matrix4f mat, int light,
                                             float ax, float ay, float az, float length) {
        float hw = 0.028F;
        int steps = 12;
        // Break previous strip with degenerate vertex
        vc.vertex(mat, ax - hw, ay, az).color(0.42F, 0.38F, 0.30F, 1.0F).uv2(light).endVertex();
        for (int i = 0; i <= steps; i++) {
            float t = (float) i / steps;
            float y = ay - length * t;
            float shade = (i & 1) == 0 ? 1.0F : 0.84F;
            float r = 0.42F * shade;
            float g = 0.38F * shade;
            float b = 0.30F * shade;
            vc.vertex(mat, ax - hw, y, az - hw).color(r, g, b, 1.0F).uv2(light).endVertex();
            vc.vertex(mat, ax + hw, y, az + hw).color(r, g, b, 1.0F).uv2(light).endVertex();
        }
        float bottomY = ay - length;
        vc.vertex(mat, ax + hw, bottomY, az + hw).color(0.42F, 0.38F, 0.30F, 1.0F).uv2(light).endVertex();
    }
}
