// Mixin package - syncs Type-95 mana-bullet & Explosion Formula flags
// and forces bright glowing cyan TaCZ tracers (without particle trail clutter).
package com.poseidon.sem_classsystem.mixin;

import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityKineticBullet.class)
public abstract class MixinEntityKineticBulletTracer {

    @Unique
    private static final String SEMCS_MANA_BULLET_KEY = "semcs_mana_bullet";
    @Unique
    private static final String SEMCS_ARTILLERY_BULLET_KEY = "semcs_artillery_bullet";
    @Unique
    private boolean semcs$manaTracer = false;

    // Force TaCZ's EntityBulletRenderer to draw its full glowing tracer beam
    // (colored cyan via TRACER_COLOR_OVERRIDER_KEY) even on non-tracer ammo packs.
    @Inject(method = "isTracerAmmo", at = @At("HEAD"), cancellable = true, remap = false)
    private void semcs$forceManaBulletTracer(CallbackInfoReturnable<Boolean> cir) {
        if (this.semcs$manaTracer) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "writeSpawnData", at = @At("TAIL"), remap = false)
    private void semcs$writeManaFlag(FriendlyByteBuf buffer, CallbackInfo ci) {
        CompoundTag pdata = ((Entity) (Object) this).getPersistentData();
        buffer.writeBoolean(pdata.getBoolean(SEMCS_MANA_BULLET_KEY));
        buffer.writeBoolean(pdata.getBoolean(SEMCS_ARTILLERY_BULLET_KEY));
    }

    @Inject(method = "readSpawnData", at = @At("TAIL"), remap = false)
    private void semcs$readManaFlag(FriendlyByteBuf buffer, CallbackInfo ci) {
        if (!buffer.isReadable()) {
            return;
        }
        boolean isMana = buffer.readBoolean();
        boolean isArtillery = buffer.isReadable() && buffer.readBoolean();
        if (isMana || isArtillery) {
            this.semcs$manaTracer = true;
            CompoundTag bTag = ((Entity) (Object) this).getPersistentData();
            bTag.putBoolean(SEMCS_MANA_BULLET_KEY, true);
            if (isArtillery) {
                bTag.putBoolean(SEMCS_ARTILLERY_BULLET_KEY, true);
                bTag.putIntArray(EntityKineticBullet.TRACER_COLOR_OVERRIDER_KEY, new int[]{255, 224, 130});
                bTag.putFloat(EntityKineticBullet.TRACER_SIZE_OVERRIDER_KEY, 2.2F);
            } else {
                bTag.putIntArray(EntityKineticBullet.TRACER_COLOR_OVERRIDER_KEY, new int[]{95, 245, 255});
                bTag.putFloat(EntityKineticBullet.TRACER_SIZE_OVERRIDER_KEY, 1.4F);
            }
        }
    }
}
