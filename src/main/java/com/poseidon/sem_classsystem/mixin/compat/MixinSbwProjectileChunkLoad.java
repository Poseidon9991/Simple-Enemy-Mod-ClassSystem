package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.projectile.FastThrowableProjectile;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Stamps long-range artillery/mortar projectiles once on first server tick so they keep
// chunks loaded through impact even after the final salvo round clears the fire mission.
@Pseudo
@Mixin(value = FastThrowableProjectile.class, remap = false)
public abstract class MixinSbwProjectileChunkLoad {

    @Unique
    private byte semcs$forceLoadState = 0; // 0 = unset, 1 = force-load, -1 = normal

    @Inject(method = "forceLoadChunk", at = @At("HEAD"), cancellable = true, require = 0)
    private void semcs$forceLoadArtilleryProjectile(CallbackInfoReturnable<Boolean> cir) {
        if (this.semcs$forceLoadState == 1) {
            cir.setReturnValue(true);
            return;
        }
        if (this.semcs$forceLoadState == -1) {
            return;
        }
        FastThrowableProjectile self = (FastThrowableProjectile) (Object) this;
        if (self.level().isClientSide()) return;
        if (self.getOwner() instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob)) {
            net.minecraft.world.phys.Vec3 mission = MortarSupport.getActiveFireMission(mob);
            if (mission != null && mob.distanceToSqr(mission) > 160.0D * 160.0D) {
                this.semcs$forceLoadState = 1;
                cir.setReturnValue(true);
                return;
            }
        }
        this.semcs$forceLoadState = -1;
    }
}
