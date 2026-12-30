// Client-side mixin - poses class-specific stances when a unit is sneaking/crouching.
// Registered in the "client" section of the mixin config: model classes
// only exist on the client, so this must never load on a server.
package com.poseidon.sem_classsystem.mixin;

import com.poseidon.sem_classsystem.client.IaPoseBridgeCompat;
import com.poseidon.sem_classsystem.client.TanyaFlightAnim;
import com.poseidon.sem_classsystem.client.UnitProceduralAnimState;
import com.poseidon.sem_classsystem.client.UnitProceduralPoses;
import com.poseidon.sem_classsystem.entity.UnitCrewPresentation;
import com.poseidon.sem_classsystem.entity.ai.UnitMeleeAttackGoal;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import com.tacz.guns.api.item.nbt.GunItemDataAccessor;
import net.minecraft.client.animation.AnimationDefinition;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.AnimationState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.nekoyuni.SimpleEnemyMod.entity.client.pmc_unit.PmcUnitModel;
import net.nekoyuni.SimpleEnemyMod.entity.client.ru_unit.RUunitModel;
import net.nekoyuni.SimpleEnemyMod.entity.client.us_unit.USunitModel;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// All three SEM unit models share the same field names (verified identical),
// and BHQ reuses PmcUnitModel - so one multi-target mixin covers every unit.
//
// The server sets the shared sneak flag on the entity (RangedGunAttackGoal
// mixin); here we read it and apply a CLASS-SPECIFIC firing pose.
//
// All pose math lives in UnitProceduralPoses - the same static library
// VdfUnitModel drives the militia rig with, so a retune lands everywhere.
//
// Pose catalogue (applied AFTER SEM's procedural aim layers so arms still
// track the target while the legs do the work):
//
//  CAMPER / SNIPER  - deep one-knee marksman kneel: right knee forward,
//                     left shin flat, strong forward body lean, left arm
//                     braces forward as a rifle rest.
//  SUPPRESSOR       - wide bipod crouch: knees out, body heavily pitched,
//                     left arm extends forward to "grip the bipod legs".
//  DEMOLISHER       - upright wide-leg blast stance: small rear lean,
//                     legs spread wider (carrying a tube). No kneel -
//                     you don't go prone with an RPG.
//  BREACHER / SWEEPER / RIFLEMAN / JACK / DEFAULT
//                   - tactical half-kneel: moderate torso lean, weight
//                     shifted, CQB-style low silhouette.
@Mixin({PmcUnitModel.class, RUunitModel.class, USunitModel.class})
public abstract class MixinUnitModelCrouch {

    // ModelPart fields exist in all three targets with identical names.
    // remap=false: SEM-internal names, same in dev and production.
    @Shadow(remap = false) @Final private ModelPart unit;
    @Shadow(remap = false) @Final private ModelPart head;
    @Shadow(remap = false) @Final private ModelPart body;
    @Shadow(remap = false) @Final private ModelPart rightArm;
    @Shadow(remap = false) @Final private ModelPart leftArm;
    @Shadow(remap = false) @Final private ModelPart rightLeg;
    @Shadow(remap = false) @Final private ModelPart leftLeg;

    @Unique private LivingEntity semcs$currentLiving;
    @Unique private UnitProceduralAnimState semcs$currentAnimState;

    @Inject(method = "setupAnim", at = @At("HEAD"))
    private void semcs$captureEntity(Entity entity, float limbSwing, float limbSwingAmount,
                                     float ageInTicks, float netHeadYaw, float headPitch,
                                     CallbackInfo ci) {
        if (entity instanceof LivingEntity living && living.isAlive()) {
            this.semcs$currentLiving = living;
            UnitProceduralAnimState animState = UnitProceduralAnimState.get(living);
            animState.update(living, ageInTicks);
            this.semcs$currentAnimState = animState;
        } else {
            this.semcs$currentLiving = null;
            this.semcs$currentAnimState = null;
        }
    }

    @ModifyArg(
        method = "setupAnim",
        at = @At(
            value = "INVOKE",
            target = "m_233385_(Lnet/minecraft/world/entity/AnimationState;Lnet/minecraft/client/animation/AnimationDefinition;FF)V",
            remap = false
        ),
        index = 3,
        require = 0
    )
    private float semcs$scaleWalkSpeedProd(float originalSpeed) {
        return semcs$computeScaledWalkSpeed(originalSpeed);
    }

    @ModifyArg(
        method = "setupAnim",
        at = @At(
            value = "INVOKE",
            target = "animate(Lnet/minecraft/world/entity/AnimationState;Lnet/minecraft/client/animation/AnimationDefinition;FF)V",
            remap = false
        ),
        index = 3,
        require = 0
    )
    private float semcs$scaleWalkSpeedDev(float originalSpeed) {
        return semcs$computeScaledWalkSpeed(originalSpeed);
    }

    @Unique
    private float semcs$computeScaledWalkSpeed(float originalSpeed) {
        UnitProceduralAnimState animState = this.semcs$currentAnimState;
        if (animState != null) {
            float ratio = animState.locomotionSpeedRatio();
            if (ratio > 0.05F) {
                return Mth.clamp(ratio, 0.20F, 1.35F);
            }
        }
        return originalSpeed;
    }

    // TAIL of setupAnim: SEM resets every part's pose, runs the keyframe
    // animations and all procedural aim layers - we then layer our class
    // pose on top so it composes with idle/aim instead of fighting it.
    @Inject(method = "setupAnim", at = @At("TAIL"))
    private void semcs$applyClassKneelPose(Entity entity, float limbSwing, float limbSwingAmount,
                                           float ageInTicks, float netHeadYaw, float headPitch,
                                           CallbackInfo ci) {
        LivingEntity living = this.semcs$currentLiving;
        UnitProceduralAnimState animState = this.semcs$currentAnimState;
        this.semcs$currentLiving = null;
        this.semcs$currentAnimState = null;

        if (living == null || animState == null) {
            return;
        }
        if (entity instanceof AbstractUnit unitEntity && unitEntity.deathAnimationState.isStarted()) {
            return;
        }

        if (UnitCrewPresentation.isMountedInVehicle(living)) {
            UnitProceduralPoses.applyVehicleSeatPose(this.unit, this.head, this.body,
                    this.rightArm, this.leftArm, this.rightLeg, this.leftLeg, ageInTicks);
            return;
        }
        if (entity instanceof AbstractUnit unitEntity && unitEntity.hurtAnimationState.isStarted()) {
            return;
        }
        if (UnitCrewPresentation.isManningOrLoadingMortar(living)) {
            UnitProceduralPoses.applyMortarCrewPose(living, ageInTicks, this.unit, this.head, this.body,
                    this.rightArm, this.leftArm, this.rightLeg, this.leftLeg);
            return;
        }

        ItemStack main = living.getMainHandItem();
        if (UnitMeleeAttackGoal.isMeleeWeapon(main)) {
            return;
        }

        // 1. Dynamic distance-locked locomotion (replaces SEM's fixed-speed piston leg slide)
        UnitProceduralPoses.applyLocomotionPolish(living, this.unit, this.head, this.body,
                this.rightArm, this.leftArm, this.rightLeg, this.leftLeg,
                limbSwing, limbSwingAmount, ageInTicks, animState);

        // 2. Gun procedural animations: class ready hold, recoil kick, reload, bolt cycling
        if (main.getItem() instanceof GunItemDataAccessor) {
            UnitProceduralPoses.applyGunProcedural(living, animState, ageInTicks,
                    this.unit, this.body, this.head, this.rightArm, this.leftArm,
                    this.rightLeg, this.leftLeg);
        }

        // 3. Type-95 Aerial Mage flight animation (overrides ground crouch/prone while airborne)
        TanyaFlightAnim.State flightState = TanyaFlightAnim.update(living, ageInTicks);
        float flightBlend = flightState.flightBlend;
        if (flightBlend < 0.5F) {
            // 4. Prone firing stance (smoothly blended when Pose.SWIMMING is active).
            float prone = animState.smoothProneBlend() * (1.0F - flightBlend);
            if (prone > 0.001F) {
                UnitProceduralPoses.applyPronePose(prone, ageInTicks, animState,
                        this.body, this.head, this.rightArm, this.leftArm,
                        this.rightLeg, this.leftLeg);
            }

            // 5. Smoothly blended class crouch/kneel stances (no 1-frame snap)
            if (prone <= 0.5F) {
                float crouch = animState.smoothCrouchBlend() * (1.0F - prone) * (1.0F - flightBlend);
                if (crouch > 0.001F) {
                    WeaponClass cls = WeaponClassSupport.getEffective(living);
                    if (cls == null) cls = WeaponClass.RIFLE;

                    UnitProceduralPoses.applyCrouchStance(crouch, cls, this.unit, this.body, this.head,
                            this.rightArm, this.leftArm, this.rightLeg, this.leftLeg);
                }
            }
        }

        // 6. Smoothly blended eating food / applying bandage or medkit animation (single pass)
        UnitProceduralPoses.applyUseItem(animState, ageInTicks,
                this.head, this.rightArm, this.leftArm);

        if (flightBlend > 0.001F) {
            boolean holdsGun = main.getItem() instanceof GunItemDataAccessor;
            UnitProceduralPoses.applyUnitFlightPose(living, ageInTicks, holdsGun,
                    this.unit, this.head, this.body,
                    this.rightArm, this.leftArm, this.rightLeg, this.leftLeg);
        }

        // Interactive Animation soft-compat: switch bone rest pivots for single actor boarding draw
        if ((Object) this instanceof net.minecraft.client.model.HierarchicalModel<?> hm) {
            IaPoseBridgeCompat.applyIfSceneActor(entity, hm.root());
        }
    }
}
