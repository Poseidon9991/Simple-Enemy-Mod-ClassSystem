package com.poseidon.sem_classsystem.mixin.compat;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Eliminates the integrated-server vs client-render CompoundTag.getDouble() NPE inside SBW's DoubleValue.get()
// (used every frame by VehicleEntity.getWeaponHeat / GunData).
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.data.gun.value.DoubleValue", remap = false)
public abstract class MixinSbwDoubleValueSafe {

    @Shadow(remap = false) @Final private CompoundTag tag;
    @Shadow(remap = false) @Final private String name;
    @Shadow(remap = false) private double defaultValue;

    @Inject(method = "get()D", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$safeDoubleValueGet(CallbackInfoReturnable<Double> cir) {
        try {
            CompoundTag t = this.tag;
            String key = this.name;
            if (t == null || key == null) {
                cir.setReturnValue(this.defaultValue);
                return;
            }
            Tag raw = t.get(key);
            if (raw instanceof NumericTag num) {
                cir.setReturnValue(num.getAsDouble());
            } else {
                cir.setReturnValue(this.defaultValue);
            }
        } catch (Throwable ignored) {
            cir.setReturnValue(this.defaultValue);
        }
    }
}
