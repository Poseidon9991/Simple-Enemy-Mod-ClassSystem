package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.tools.EntityFindUtil;
import com.poseidon.sem_classsystem.compat.sbw.VehicleCrewCoordinator;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.network.NetworkEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.UUID;
import java.util.function.Supplier;

// Records SBW seeking-weapon lock warnings on AI aircraft so pilots pop flares only when locked/targeted.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.network.message.send.SeekingWeaponWarningMessage")
public abstract class MixinSeekingWeaponWarning {

    @Shadow(remap = false)
    public abstract boolean getLockOn();

    @Shadow(remap = false)
    public abstract UUID getUuid();

    @Inject(method = "handler", at = @At("TAIL"), remap = false, require = 0)
    private void semcs$recordLockOnAircraft(Supplier<NetworkEvent.Context> ctx, CallbackInfo ci) {
        if (ctx == null) return;
        NetworkEvent.Context c = ctx.get();
        ServerPlayer sender = c != null ? c.getSender() : null;
        if (sender == null || getUuid() == null) return;
        Entity target = EntityFindUtil.findEntity(sender.level(), getUuid().toString());
        if (target != null && getLockOn()) {
            VehicleCrewCoordinator.recordLockWarning(target, true, sender.position());
            if (sender.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                com.poseidon.sem_classsystem.compat.sbw.RadarDatalink.recordLockedTarget(sl, sender.getUUID(), target);
            }
        }
    }
}
