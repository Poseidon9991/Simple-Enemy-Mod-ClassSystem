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

// Eliminates the integrated-server vs client-render CompoundTag.getBoolean() NPE inside SBW's BooleanValue.get().
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.data.gun.value.BooleanValue", remap = false)
public abstract class MixinSbwBooleanValueSafe {

    @Shadow(remap = false) @Final private CompoundTag tag;
    @Shadow(remap = false) @Final private String name;
    @Shadow(remap = false) private boolean defaultValue;

    @Inject(method = "get()Z", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void semcs$safeBooleanValueGet(CallbackInfoReturnable<Boolean> cir) {
        try {
            CompoundTag t = this.tag;
            String key = this.name;
            if (t == null || key == null) {
                cir.setReturnValue(this.defaultValue);
                return;
            }
            Tag raw = t.get(key);
            if (raw instanceof NumericTag num) {
                cir.setReturnValue(num.getAsByte() != 0);
            } else {
                cir.setReturnValue(this.defaultValue);
            }
        } catch (Throwable ignored) {
            cir.setReturnValue(this.defaultValue);
        }
    }
}
