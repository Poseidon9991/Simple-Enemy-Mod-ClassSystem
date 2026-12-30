// Mixin package - widens suppression for Suppressor-class shooters
package com.poseidon.sem_classsystem.mixin;

import com.poseidon.sem_classsystem.entity.ai.UnitSuppressionSupport;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import com.tacz.guns.api.event.server.AmmoHitBlockEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.nekoyuni.SimpleEnemyMod.event.server.PlayerSuppressionEventHandler;
import net.nekoyuni.SimpleEnemyMod.network.ModNetworking;
import net.nekoyuni.SimpleEnemyMod.network.packets.PacketSuppression;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// SEM's PlayerSuppressionEventHandler sends PacketSuppression to players
// within a hardcoded 7-block radius of a bullet impact - and ONLY when the
// shooter is an RU or US unit (PMC and BHQ never suppress anyone).
// TAIL-inject:
//   1. Widens player suppression to 14 blocks (1.4x peak) for HEAVY_MG Suppressors.
//   2. Applies real AI unit suppression (UnitSuppressionSupport) on near-miss impacts
//      so Suppressor LMGs pin hostile infantry and enable Breacher/Sweeper flanking.
// remap=false: onAmmoHitBlock and everything it touches are mod classes.
@Mixin(PlayerSuppressionEventHandler.class)
public abstract class MixinBulletImpactSuppression {

    @Inject(method = "onAmmoHitBlock", at = @At("TAIL"), remap = false)
    private static void semcs$heavySuppression(AmmoHitBlockEvent event, CallbackInfo ci) {
        Level level = event.getLevel();
        if (level.isClientSide()) {
            return;
        }
        Entity owner = event.getAmmo().getOwner();
        if (!(owner instanceof LivingEntity living)) {
            return;
        }
        Vec3 pos = event.getHitResult().getLocation();
        boolean isHeavyMg = WeaponClassSupport.get(living) == WeaponClass.HEAVY_MG
                && WeaponClassSupport.getEffective(living) == WeaponClass.HEAVY_MG;

        if (isHeavyMg) {
            double radius = 14.0;                 // SEM uses 7.0 flat
            for (ServerPlayer player : level.getEntitiesOfClass(ServerPlayer.class,
                    new AABB(pos, pos).inflate(radius))) {
                double d2 = player.distanceToSqr(pos);
                if (d2 < radius * radius) {
                    // same falloff curve as SEM, scaled 1.4x - closer = harder hit
                    float amount = (float) (1.0 - d2 / (radius * radius)) * 0.3f * 1.4f;
                    ModNetworking.sendToPlayer(new PacketSuppression(amount), player);
                }
            }
        }

        // Suppress enemy AI infantry near bullet impact (LMG Suppressors pin wide 14m zone)
        double unitRadius = isHeavyMg ? 14.0D : 6.5D;
        float unitPeak = isHeavyMg ? 0.24F : 0.11F;
        for (Mob mob : level.getEntitiesOfClass(Mob.class,
                new AABB(pos, pos).inflate(unitRadius),
                m -> m != living && m.isAlive() && !m.isPassenger() && WeaponClassSupport.isClassifiable(m))) {
            float amount = UnitSuppressionSupport.falloffAmount(mob.distanceToSqr(pos), unitRadius, unitPeak);
            if (amount > 0.015F) {
                UnitSuppressionSupport.addSuppression(mob, amount, living);
            }
        }
    }
}
