// Client-side mixin - shifts 3rd-person TaCZ tracers for mana-infused & artillery
// bullets so they originate cleanly from the weapon muzzle instead of the shooter's head.
package com.poseidon.sem_classsystem.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.client.ClientTanyaState;
import com.poseidon.sem_classsystem.client.TanyaMuzzleTracker;
import com.poseidon.sem_classsystem.event.TanyaMagicCombatEvents;
import com.tacz.guns.client.renderer.entity.EntityBulletRenderer;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityBulletRenderer.class)
public abstract class MixinEntityBulletRendererMuzzle {

    @Unique
    private boolean semcs$muzzleShifted;

    @Inject(method = "renderTracerAmmo", at = @At("HEAD"), remap = false)
    private void semcs$shiftThirdPersonTracer(EntityKineticBullet bullet, float[] tracerColor,
                                              float partialTicks, PoseStack poseStack,
                                              int packedLight, CallbackInfo ci) {
        this.semcs$muzzleShifted = false;
        if (!ClientTanyaState.hasAnyState()) {
            return;
        }
        CompoundTag pdata = bullet.getPersistentData();
        if (!pdata.getBoolean(TanyaMagicCombatEvents.NBT_MANA_BULLET)
                && !pdata.getBoolean(TanyaMagicCombatEvents.NBT_ARTILLERY_BULLET)) {
            return;
        }
        Entity owner = bullet.getOwner();
        if (owner == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        boolean firstPersonLocal = mc.player != null
                && owner == mc.player
                && mc.options.getCameraType().isFirstPerson();
        // First-person tracers are already shifted to the barrel by TaCZ's EntityBulletRenderer
        if (firstPersonLocal) {
            return;
        }
        Vec3 bulletPos = bullet.getPosition(partialTicks);
        double dist = bulletPos.distanceTo(owner.getEyePosition(partialTicks));
        Vec3 offset = TanyaMuzzleTracker.getBulletConvergenceOffset(bullet, partialTicks, dist);
        if (offset.lengthSqr() > 1.0E-5D && offset.lengthSqr() < 4.0D) {
            double conv = TanyaMuzzleTracker.getConvergenceFactor(dist);
            poseStack.pushPose();
            // Compensate for TaCZ's built-in -0.2 Y 3rd-person offset so exact muzzle height is preserved
            poseStack.translate(offset.x, offset.y + 0.2D * conv, offset.z);
            this.semcs$muzzleShifted = true;
        }
    }

    @Inject(method = "renderTracerAmmo", at = @At("RETURN"), remap = false)
    private void semcs$unShiftThirdPersonTracer(EntityKineticBullet bullet, float[] tracerColor,
                                                float partialTicks, PoseStack poseStack,
                                                int packedLight, CallbackInfo ci) {
        if (this.semcs$muzzleShifted) {
            this.semcs$muzzleShifted = false;
            poseStack.popPose();
        }
    }
}
