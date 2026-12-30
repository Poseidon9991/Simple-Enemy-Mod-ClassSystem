package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.tools.EntityFindUtil;
import com.poseidon.sem_classsystem.compat.sbw.RadarDatalink;
import net.minecraft.server.level.ServerLevel;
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

// Mirrors SBW RadarSetTargetMessage locks into RadarDatalink so radar-locked contacts
// immediately render on Xaero World Map & Minimap with a lock reticle.
@Pseudo
@Mixin(targets = "com.atsuishio.superbwarfare.network.message.send.RadarSetTargetMessage", remap = false)
public abstract class MixinSbwRadarSetTarget {

    @Shadow(remap = false)
    public abstract UUID getTarget();

    @Inject(method = "handler", at = @At("TAIL"), remap = false, require = 0)
    private void semcs$recordRadarSetTargetLock(Supplier<NetworkEvent.Context> ctx, CallbackInfo ci) {
        if (ctx == null) return;
        NetworkEvent.Context c = ctx.get();
        ServerPlayer sender = c != null ? c.getSender() : null;
        UUID targetUuid = getTarget();
        if (sender == null || targetUuid == null || !(sender.level() instanceof ServerLevel sl)) return;
        Entity target = EntityFindUtil.findEntity(sl, targetUuid.toString());
        if (RadarDatalink.isAirRadarContact(target)) {
            RadarDatalink.recordLockedTarget(sl, sender.getUUID(), target);
        }
    }
}
