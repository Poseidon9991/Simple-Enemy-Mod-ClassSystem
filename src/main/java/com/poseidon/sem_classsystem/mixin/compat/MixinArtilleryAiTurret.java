package com.poseidon.sem_classsystem.mixin.compat;

import com.atsuishio.superbwarfare.entity.vehicle.base.ArtilleryEntity;
import com.poseidon.sem_classsystem.compat.sbw.MortarSupport;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Fixes artillery cannon turret visual/aim sync on PLZ-05, Caesar, M109, Msta, 2S31,
// Thundart, VBMR MEPAC, Stryker/Hilux Mortar, and Ural Grad when crewed by an AI Mob:
// - Server: stops ArtilleryEntity.baseTick from overwriting our ballistic SHOOT_VEC with mob.getLookAngle().
// - Client: drives turretAutoAimFromVector(SHOOT_VEC) so the turret rotates visibly toward the firing direction.
@Pseudo
@Mixin(value = ArtilleryEntity.class)
public abstract class MixinArtilleryAiTurret {

    @Unique
    private Vector3f semcs$savedAiShootVec = null;

    @Inject(method = "m_6075_()V", at = @At("HEAD"), remap = false, require = 0)
    private void semcs$preserveAiShootVecHead(CallbackInfo ci) {
        ArtilleryEntity self = (ArtilleryEntity) (Object) this;
        this.semcs$savedAiShootVec = null;
        if (self.isWreck()) return;
        Entity ctrl = self.getNthEntity(self.getTurretControllerIndex());
        if (ctrl instanceof Mob mob) {
            boolean preserve = self.level().isClientSide()
                    || (UnitCrewAdapter.isCrewCapable(mob) && MortarSupport.getActiveFireMission(mob) != null);
            if (preserve) {
                Vector3f cur = self.getShootVec();
                if (cur != null && cur.lengthSquared() > 1.0E-4F) {
                    this.semcs$savedAiShootVec = new Vector3f(cur);
                }
            }
        }
    }

    @Inject(method = "m_6075_()V", at = @At("TAIL"), remap = false, require = 0)
    private void semcs$syncAiArtilleryTurretTail(CallbackInfo ci) {
        ArtilleryEntity self = (ArtilleryEntity) (Object) this;
        if (self.isWreck()) {
            this.semcs$savedAiShootVec = null;
            return;
        }
        if (this.semcs$savedAiShootVec != null) {
            self.setShootVec(this.semcs$savedAiShootVec);
            this.semcs$savedAiShootVec = null;
        }
        if (!self.level().isClientSide()) {
            return;
        }
        // When authoritative server turret sync packets are actively arriving, do not double-step
        // or fight the server turret angles on the client.
        if (com.poseidon.sem_classsystem.compat.sbw.SbwAiHooks.hasRecentClientTurretSync(self.level(), self.getId())) {
            return;
        }
        if (self.getLockTurret()) return;
        Entity ctrl = self.getNthEntity(self.getTurretControllerIndex());
        if (ctrl instanceof Mob || (ctrl == null && self.getFirstPassenger() instanceof Mob)) {
            Vector3f sv = self.getShootVec();
            if (sv != null && sv.lengthSquared() > 1.0E-4F) {
                self.turretAutoAimFromVector(new Vec3(sv.x(), sv.y(), sv.z()));
            }
        }
    }
}
