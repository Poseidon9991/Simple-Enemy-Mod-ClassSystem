// Client package - renderers only exist on the client (never server code!)
package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.faction.ClassLoadouts;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.poseidon.sem_classsystem.faction.WeaponClassSupport;
import com.tacz.guns.api.item.IGun;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

// Static pose library shared by every unit rig: MixinUnitModelCrouch layers
// these onto SEM's Pmc/RU/US/BHQ models at setupAnim TAIL, and VdfUnitModel
// calls the same entry points so the militia poses exactly like a PMC -
// one set of tuning constants, one place to retune.
//
// Contents (all math ported 1:1 from the SEM model path):
//   - combat stance blend (MixinCombatStateSmooth's replacement for
//     CombatStateLayer): low-ready patrol pose <-> raised clip/aim pose
//   - locomotion polish: distance-driven stride, natural knee lift, idle
//     breathing, rush lean, scale-strip of SEM's squash keyframes
//   - gun procedural: per-shot recoil kick, 3-stage tactical reload,
//     bolt-action / pump cycling
//   - use-item (eat/bandage) arm pose, prone prop-up, class crouch stances
public final class UnitProceduralPoses {

    private UnitProceduralPoses() {
    }

    private static void resetScales(ModelPart unit, ModelPart head, ModelPart body,
                                    ModelPart rightArm, ModelPart leftArm,
                                    ModelPart rightLeg, ModelPart leftLeg) {
        unit.xScale = 1.0F; unit.yScale = 1.0F; unit.zScale = 1.0F;
        head.xScale = 1.0F; head.yScale = 1.0F; head.zScale = 1.0F;
        body.xScale = 1.0F; body.yScale = 1.0F; body.zScale = 1.0F;
        rightArm.xScale = 1.0F; rightArm.yScale = 1.0F; rightArm.zScale = 1.0F;
        leftArm.xScale = 1.0F; leftArm.yScale = 1.0F; leftArm.zScale = 1.0F;
        rightLeg.xScale = 1.0F; rightLeg.yScale = 1.0F; rightLeg.zScale = 1.0F;
        leftLeg.xScale = 1.0F; leftLeg.yScale = 1.0F; leftLeg.zScale = 1.0F;
    }

    // -------------------------------------------------------------------
    // Combat stance: smoothly blends between the low-ready patrol hold and
    // whatever raised pose the clips / weapon-pose layer produced.
    // combatBlend 0 -> patrol constants, 1 -> untouched (full aim).
    // Runs BEFORE AdvancedWeaponPoseLayer, same as SEM's layer order.
    // -------------------------------------------------------------------
    public static void applyCombatStance(ModelPart rightArm, ModelPart leftArm, float combatBlend) {
        if (combatBlend >= 0.999F) {
            return;
        }
        float arc = Mth.sin(combatBlend * (float) Math.PI) * 0.08F;
        rightArm.xRot = Mth.lerp(combatBlend, -0.95F, rightArm.xRot) - arc;
        rightArm.yRot = Mth.lerp(combatBlend, 0.00F, rightArm.yRot);
        rightArm.zRot = Mth.lerp(combatBlend, 0.00F, rightArm.zRot);

        leftArm.xRot = Mth.lerp(combatBlend, -0.26F, leftArm.xRot) - arc * 0.8F;
        leftArm.yRot = Mth.lerp(combatBlend, 0.45F, leftArm.yRot);
        leftArm.zRot = Mth.lerp(combatBlend, 0.42F, leftArm.zRot);
    }

    // -------------------------------------------------------------------
    // Dynamic distance-locked locomotion: replaces SEM's fixed 0.9s wall-clock
    // UNIT_WALK hip-sliding & 32.5-deg torso whip with smooth distance-driven
    // stride, strafe/backpedal leg direction, turn banking, airborne tuck,
    // natural knee lift, idle breathing, and rush lean.
    // -------------------------------------------------------------------
    public static void applyLocomotionPolish(LivingEntity living, ModelPart unit, ModelPart head, ModelPart body,
                                             ModelPart rightArm, ModelPart leftArm,
                                             ModelPart rightLeg, ModelPart leftLeg,
                                             float limbSwing, float limbSwingAmount, float ageInTicks,
                                             UnitProceduralAnimState state) {
        float phase = state.hasWalkPhase() ? state.walkPhase() : (limbSwing * 0.6662F);
        float effLimbAmt = state.hasWalkPhase() ? state.smoothStrideAmplitude() : limbSwingAmount;
        boolean passenger = living != null && living.isPassenger();
        boolean twoHandedGun = living == null || isTwoHandedGun(living);
        applyLocomotionPolishCore(unit, head, body, rightArm, leftArm, rightLeg, leftLeg,
                phase / 0.6662F, effLimbAmt, ageInTicks,
                state.smoothWalkBlend(), state.smoothRunBlend(), state.smoothCombatBlend(),
                state.moveForward(), state.moveSide(), state.turnRate(), state.smoothAirBlend(),
                state.idlePhaseOffset(), state.landingImpact(),
                state.smoothCrouchBlend(), state.smoothRecoilKick(),
                state.aimPitchRad(), state.aimYawRad(), twoHandedGun, passenger);
    }

    public static void applyLocomotionPolish(ModelPart unit, ModelPart head, ModelPart body,
                                             ModelPart rightArm, ModelPart leftArm,
                                             ModelPart rightLeg, ModelPart leftLeg,
                                             float limbSwing, float limbSwingAmount, float ageInTicks,
                                             UnitProceduralAnimState state) {
        applyLocomotionPolish(null, unit, head, body, rightArm, leftArm, rightLeg, leftLeg,
                limbSwing, limbSwingAmount, ageInTicks, state);
    }

    private static boolean isTwoHandedGun(LivingEntity living) {
        ItemStack main = living.getMainHandItem();
        if (IGun.getIGunOrNull(main) == null) {
            return false;
        }
        return effectiveClass(living) != WeaponClass.PISTOL;
    }

    public static void applyLocomotionPolish(ModelPart unit, ModelPart head, ModelPart body,
                                             ModelPart rightArm, ModelPart leftArm,
                                             ModelPart rightLeg, ModelPart leftLeg,
                                             float limbSwing, float limbSwingAmount, float ageInTicks,
                                             float walkBlend, float combatBlend) {
        applyLocomotionPolish(unit, head, body, rightArm, leftArm, rightLeg, leftLeg,
                limbSwing, limbSwingAmount, ageInTicks, walkBlend, 0.0F, combatBlend,
                1.0F, 0.0F, 0.0F, 0.0F);
    }

    public static void applyLocomotionPolish(ModelPart unit, ModelPart head, ModelPart body,
                                             ModelPart rightArm, ModelPart leftArm,
                                             ModelPart rightLeg, ModelPart leftLeg,
                                             float limbSwing, float limbSwingAmount, float ageInTicks,
                                             float walkBlend, float combatBlend,
                                             float moveFwd, float moveSide, float turnRate, float airBlend) {
        applyLocomotionPolish(unit, head, body, rightArm, leftArm, rightLeg, leftLeg,
                limbSwing, limbSwingAmount, ageInTicks, walkBlend, 0.0F, combatBlend,
                moveFwd, moveSide, turnRate, airBlend);
    }

    public static void applyLocomotionPolish(ModelPart unit, ModelPart head, ModelPart body,
                                             ModelPart rightArm, ModelPart leftArm,
                                             ModelPart rightLeg, ModelPart leftLeg,
                                             float limbSwing, float limbSwingAmount, float ageInTicks,
                                             float walkBlend, float runBlend, float combatBlend,
                                             float moveFwd, float moveSide, float turnRate, float airBlend) {
        applyLocomotionPolishCore(unit, head, body, rightArm, leftArm, rightLeg, leftLeg,
                limbSwing, limbSwingAmount, ageInTicks, walkBlend, runBlend, combatBlend,
                moveFwd, moveSide, turnRate, airBlend,
                0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, true, false);
    }

    private static void applyLocomotionPolishCore(ModelPart unit, ModelPart head, ModelPart body,
                                                  ModelPart rightArm, ModelPart leftArm,
                                                  ModelPart rightLeg, ModelPart leftLeg,
                                                  float limbSwing, float limbSwingAmount, float ageInTicks,
                                                  float walkBlend, float runBlend, float combatBlend,
                                                  float moveFwd, float moveSide, float turnRate, float airBlend,
                                                  float idlePhaseOffset, float landingImpact,
                                                  float crouchBlend, float recoil,
                                                  float aimPitchRad, float aimYawRad,
                                                  boolean twoHandedGun, boolean passenger) {
        // 1. Strip SEM's cartoon squash-and-stretch scale keyframes (1.10x/0.97y)
        resetScales(unit, head, body, rightArm, leftArm, rightLeg, leftLeg);

        float moveAmt = passenger ? 0.0F
                : Mth.clamp(limbSwingAmount * Mth.clamp(walkBlend * 2.0F, 0.0F, 1.0F), 0.0F, 1.0F);
        float phase = limbSwing * 0.6662F;
        float stride = Mth.cos(phase);
        float stepSin = Mth.sin(phase);
        float doubleStep = Mth.cos(phase * 2.0F);
        float idleWeight = (1.0F - moveAmt) * (1.0F - crouchBlend * 0.65F);
        float relaxScale = 1.0F - 0.65F * combatBlend;

        // Desynced dual-harmonic idle breathing + slow posture weight shift
        float breathRate = Mth.lerp(combatBlend, 0.088F, 0.118F);
        float bPhase = ageInTicks * breathRate + idlePhaseOffset;
        float breath = Mth.sin(bPhase) + 0.24F * Mth.sin(2.0F * bPhase - 0.5F);
        float swayPhase = ageInTicks * 0.038F + idlePhaseOffset * 1.7F;
        float idleSway = Mth.cos(swayPhase) * idleWeight;
        float shift = Mth.sin(ageInTicks * 0.024F + idlePhaseOffset * 2.3F) * idleWeight;
        float turnBank = Mth.clamp(turnRate * 0.0045F, -0.09F, 0.09F);

        // 2. Stabilize root & torso: responsive walk bounce <-> athletic sprint drive + idle shift
        float walkBounce = -Math.abs(stepSin) * 0.28F;
        float sprintBounce = -Math.abs(Mth.sin(phase - 0.25F)) * 0.56F + 0.14F * runBlend;
        float strideBounce = Mth.lerp(runBlend, walkBounce, sprintBounce) * moveAmt;

        if (!passenger) {
            unit.x = stepSin * 0.11F * moveAmt + idleSway * (0.14F + 0.14F * relaxScale);
            unit.y = strideBounce + Math.abs(shift) * 0.09F * relaxScale;
            unit.z = 0.0F;
            unit.xRot = 0.075F;
            unit.yRot = 0.0F;
            unit.zRot = stepSin * (0.014F + runBlend * 0.016F) * moveAmt + turnBank * 0.85F
                    + idleSway * (0.014F + 0.010F * relaxScale);
        }

        // Upper-body aim alignment (chest follows vertical elevation + subtle off-axis yaw)
        float aimWeight = Mth.lerp(combatBlend, 0.30F, 1.0F) * (1.0F - crouchBlend * 0.35F);
        float aimPitchBody = Mth.clamp(aimPitchRad, -0.78F, 0.85F) * 0.24F * aimWeight;
        float aimYawExcess = Mth.clamp(aimYawRad, -0.85F, 0.85F) * 0.22F * aimWeight;

        // Tactical idle/walk lean & counter-rotation (removes frozen torso twist)
        float idleAngle = Mth.lerp(combatBlend, 0.34F, 0.44F);
        float walkAngle = Mth.lerp(combatBlend, 0.20F, 0.30F);
        float baseBodyYRot = Mth.lerp(walkBlend, idleAngle, walkAngle);
        float walkTwist = stride * (0.085F + runBlend * 0.115F) * moveAmt;
        float walkLean = walkBlend * (0.055F * (0.6F + 0.4F * Math.max(0.0F, moveFwd)));
        float fwdLean = walkLean + runBlend * (0.24F * Math.max(-0.35F, moveFwd));
        float posLean = Math.max(0.0F, fwdLean + Math.max(0.0F, aimPitchBody));
        float sideLean = moveSide * (0.055F + runBlend * 0.045F) * moveAmt + turnBank * 0.65F;
        body.x = 0.0F;
        body.y = -6.26F + breath * 0.14F * idleWeight;
        body.z = 1.0616F;
        body.xRot = 0.085F + fwdLean + aimPitchBody + breath * 0.026F * idleWeight;
        body.yRot = baseBodyYRot - walkTwist - turnBank * 0.85F + aimYawExcess
                + shift * 0.045F * relaxScale;
        body.zRot = 0.020F + stepSin * (0.020F + runBlend * 0.018F) * moveAmt + sideLean
                + idleSway * (0.012F + 0.010F * relaxScale);

        // Counter-stabilize head against chest twist + multi-frequency patrol look scan
        head.x = 0.0F;
        head.y = -6.16F + posLean * 0.85F + breath * 0.08F * idleWeight;
        head.z = 1.0616F - posLean * 2.0F;
        head.xRot += (breath * 0.018F + Mth.cos(swayPhase * 0.52F) * 0.016F) * idleWeight * (1.0F - combatBlend * 0.75F)
                - aimPitchBody * 0.55F;
        head.yRot += (Mth.sin(swayPhase * 0.7F) * 0.075F + Mth.sin(swayPhase * 0.31F) * 0.045F)
                * idleWeight * (1.0F - combatBlend)
                + walkTwist * 0.55F * (1.0F - 0.35F * combatBlend)
                - aimYawExcess * 0.45F;
        head.zRot = -sideLean * 0.30F + idleSway * 0.014F * relaxScale;

        // 3. Asymmetric human Walk & Sprint stride (damped during crouch; untouched if riding)
        if (!passenger) {
            float crouchDamp = 1.0F - 0.55F * crouchBlend;
            float absSide = Math.abs(moveSide) * moveAmt;
            float fwdScale = 1.0F - 0.35F * absSide;
            float asymShape = 0.16F * Mth.sin(2.0F * phase) * (0.55F + 0.45F * runBlend);
            float rSwing = (stride + asymShape) * 1.12F * moveAmt * fwdScale * crouchDamp;
            float lSwing = (-stride + asymShape) * 1.12F * moveAmt * fwdScale * crouchDamp;
            float liftScale = Mth.lerp(runBlend, 0.36F, 0.90F);
            float rLift = (Math.max(0.0F, -rSwing) + Math.max(0.0F, -stepSin) * 0.24F * moveAmt) * liftScale
                    + Math.max(0.0F, stepSin * moveSide) * 0.35F * absSide;
            float lLift = (Math.max(0.0F, -lSwing) + Math.max(0.0F, stepSin) * 0.24F * moveAmt) * liftScale
                    + Math.max(0.0F, -stepSin * moveSide) * 0.35F * absSide;
            float strafeRoll = stride * moveSide * (0.16F + runBlend * 0.08F) * moveAmt;
            float strafeShiftX = stepSin * moveSide * 0.30F * moveAmt;
            float strideYaw = stepSin * 0.045F * moveAmt * (1.0F - 0.5F * combatBlend);

            rightLeg.x = -1.9F + strafeShiftX;
            rightLeg.y = 6.0F - rLift;
            rightLeg.z = Mth.lerp(walkBlend, 4.0F, 1.0616F) + rSwing * 0.44F;
            rightLeg.xRot = Mth.lerp(walkBlend, 0.1309F, 0.0F) + rSwing;
            rightLeg.yRot = moveSide * 0.12F * moveAmt + strideYaw;
            rightLeg.zRot = strafeRoll;

            leftLeg.x = Mth.lerp(walkBlend, 2.15F, 1.9F) + strafeShiftX;
            leftLeg.y = Mth.lerp(walkBlend, 5.85F, 6.0F) - lLift;
            leftLeg.z = Mth.lerp(walkBlend, -1.0F, 1.0616F) + lSwing * 0.44F;
            leftLeg.xRot = Mth.lerp(walkBlend, -0.1745F, 0.0F) + lSwing;
            leftLeg.yRot = moveSide * 0.12F * moveAmt - strideYaw;
            leftLeg.zRot = -strafeRoll * 0.85F;
        }

        // 4. Coupled shoulders, idle breathing, weapon cradle sway & athletic sprint pump
        float patrolRelax = 1.0F - 0.72F * combatBlend;
        float carryWeight = patrolRelax * moveAmt;
        float armBobY = doubleStep * (0.10F + runBlend * 0.28F) * moveAmt + breath * 0.15F * idleWeight;
        float cradleZ = stepSin * 0.16F * carryWeight;
        float sprintPump = runBlend * moveAmt * (1.0F - recoil * 0.85F);
        float pumpX = stepSin * 0.050F * sprintPump;
        float pumpY = stride * 0.036F * sprintPump;

        rightArm.x = -3.0F;
        rightArm.y = -2.9089F + posLean * 0.85F + armBobY;
        rightArm.z = 3.4377F - posLean * 1.4F + cradleZ;
        leftArm.x = 2.5F;
        leftArm.y = -3.2588F + posLean * 0.85F + armBobY;
        leftArm.z = -3.4123F - posLean * 1.4F + cradleZ;

        if (!twoHandedGun && !passenger) {
            float freeSwing = (1.0F - 0.82F * combatBlend) * moveAmt * (0.28F + 0.22F * runBlend);
            float freeRoll = stride * 0.045F * (1.0F - 0.82F * combatBlend) * moveAmt;
            rightArm.xRot += (-stride * freeSwing) + pumpX * 0.5F + breath * 0.026F * idleWeight * (1.0F - 0.65F * combatBlend);
            rightArm.yRot += freeRoll + shift * 0.022F * idleWeight * relaxScale;
            leftArm.xRot += (stride * freeSwing) + pumpX * 0.5F + breath * 0.022F * idleWeight * (1.0F - 0.65F * combatBlend);
            leftArm.yRot -= freeRoll + shift * 0.018F * idleWeight * relaxScale;
        } else {
            float swayX = stepSin * (0.075F + runBlend * 0.085F) * carryWeight;
            float swayY = stride * (0.042F + runBlend * 0.052F) * carryWeight;
            float cradleRoll = stepSin * 0.032F * carryWeight;
            rightArm.xRot += swayX + pumpX + breath * 0.028F * idleWeight * (1.0F - 0.65F * combatBlend);
            rightArm.yRot += swayY + pumpY + shift * 0.020F * idleWeight * relaxScale;
            rightArm.zRot += cradleRoll;
            leftArm.xRot += swayX * 0.90F + pumpX * 0.90F + breath * 0.022F * idleWeight * (1.0F - 0.65F * combatBlend);
            leftArm.yRot += swayY + pumpY + shift * 0.016F * idleWeight * relaxScale;
            leftArm.zRot += cradleRoll;
        }

        // 5. Dynamic Airborne tuck (jumping / dropping off a ledge)
        if (!passenger && airBlend > 0.001F) {
            rightLeg.xRot = Mth.lerp(airBlend, rightLeg.xRot, 0.42F);
            leftLeg.xRot = Mth.lerp(airBlend, leftLeg.xRot, -0.34F);
            rightLeg.y -= 1.0F * airBlend;
            leftLeg.y -= 0.55F * airBlend;
            body.xRot += 0.08F * airBlend;
            rightArm.xRot -= 0.14F * airBlend;
            leftArm.xRot -= 0.14F * airBlend;
        }

        // 6. Landing impact knee-absorb compression
        float land = passenger ? 0.0F : landingImpact * (1.0F - airBlend);
        if (land > 0.005F) {
            unit.y += 1.35F * land;
            body.xRot += 0.14F * land;
            head.y += 0.35F * land;
            head.xRot += 0.06F * land;
            rightLeg.xRot += 0.22F * land;
            rightLeg.y -= 0.70F * land;
            leftLeg.xRot -= 0.18F * land;
            leftLeg.y -= 0.70F * land;
            rightArm.xRot += 0.09F * land;
            leftArm.xRot += 0.07F * land;
        }
    }

    // -------------------------------------------------------------------
    // Shared Better Combat melee pose pass (guards, 3-hit combos, lunge
    // thrusts and watch crouch) - called by both MixinUnitMeleeWeaponPose
    // (for PMC/RU/US/BHQ) and VdfUnitModel (for militia carrying knives/
    // machetes/axes).
    // -------------------------------------------------------------------
    public static void applyMeleePose(LivingEntity living, float limbSwing, float limbSwingAmount,
                                      float ageInTicks, float fallbackAttackTime,
                                      ModelPart unit, ModelPart head, ModelPart body,
                                      ModelPart rightArm, ModelPart leftArm,
                                      ModelPart rightLeg, ModelPart leftLeg) {
        ItemStack main = living.getMainHandItem();
        UnitProceduralAnimState animState = UnitProceduralAnimState.get(living);
        animState.update(living, ageInTicks);

        resetScales(unit, head, body, rightArm, leftArm, rightLeg, leftLeg);

        float walkBlend = animState.smoothWalkBlend();
        float runBlend = animState.smoothRunBlend();
        float combatBlend = animState.smoothCombatBlend();
        float crouchBlend = animState.smoothCrouchBlend();
        float moveSide = animState.moveSide();
        float turnBank = Mth.clamp(animState.turnRate() * 0.0040F, -0.08F, 0.08F);
        float effLimbAmt = animState.hasWalkPhase() ? animState.smoothStrideAmplitude() : limbSwingAmount;
        float legMove = Mth.clamp(effLimbAmt * Mth.clamp(walkBlend * 2.0F, 0.0F, 1.0F), 0.0F, 1.0F);
        float phase = animState.hasWalkPhase() ? animState.walkPhase() : (limbSwing * 0.6662F);
        float stride = Mth.cos(phase);
        float stepSin = Mth.sin(phase);
        float bPhase = ageInTicks * 0.09F + animState.idlePhaseOffset();
        float breath = Mth.sin(bPhase) + 0.20F * Mth.sin(2.0F * bPhase - 0.5F);

        unit.x = stepSin * 0.08F * legMove;
        unit.y = -Math.abs(stepSin) * Mth.lerp(runBlend, 0.14F, 0.42F) * legMove;
        unit.z = 0.0F;
        unit.xRot = 0.04F;
        unit.yRot = 0.0F;
        unit.zRot = stepSin * (0.010F + runBlend * 0.012F) * legMove + turnBank * 0.85F;

        float pt = Mth.frac(ageInTicks);
        float bodyYaw = Mth.rotLerp(pt, living.yBodyRotO, living.yBodyRot);
        float headYaw = Mth.rotLerp(pt, living.yHeadRotO, living.yHeadRot);
        float smoothYaw = Mth.clamp(Mth.wrapDegrees(headYaw - bodyYaw), -45.0F, 45.0F);
        float smoothPitch = Mth.clamp(Mth.lerp(pt, living.xRotO, living.getXRot()), -30.0F, 45.0F);
        head.x = 0.0F;
        head.y = -6.16F;
        head.z = 1.0616F;
        head.xRot = smoothPitch * Mth.DEG_TO_RAD;
        head.yRot = smoothYaw * Mth.DEG_TO_RAD;
        head.zRot = 0.0F;

        body.x = 0.0F;
        body.y = -6.26F + breath * 0.07F * (1.0F - legMove);
        body.z = 1.0616F;
        body.xRot = 0.04F + breath * 0.012F * (1.0F - legMove);
        body.yRot = 0.0F;
        body.zRot = moveSide * 0.07F * legMove + turnBank * 0.6F;

        rightArm.x = -4.0F;
        rightArm.y = -4.15F + breath * 0.09F * (1.0F - legMove);
        rightArm.z = 1.06F;

        leftArm.x = 4.0F;
        leftArm.y = -4.15F + breath * 0.09F * (1.0F - legMove);
        leftArm.z = 1.06F;

        float legSwing = stride * 1.25F * legMove;
        float rLift = Math.max(0.0F, -legSwing) * 0.75F;
        float lLift = Math.max(0.0F, legSwing) * 0.75F;
        float strafeRoll = stride * moveSide * 0.22F * legMove;

        rightLeg.x = -1.95F + stepSin * moveSide * 0.35F * legMove;
        rightLeg.y = 6.0F - rLift;
        rightLeg.z = 1.06F + legSwing * 0.35F;
        rightLeg.xRot = legSwing;
        rightLeg.yRot = moveSide * 0.12F * legMove;
        rightLeg.zRot = strafeRoll;

        leftLeg.x = 1.95F + stepSin * moveSide * 0.35F * legMove;
        leftLeg.y = 6.0F - lLift;
        leftLeg.z = 1.06F - legSwing * 0.35F;
        leftLeg.xRot = -legSwing;
        leftLeg.yRot = moveSide * 0.12F * legMove;
        leftLeg.zRot = -strafeRoll * 0.85F;

        boolean twoHanded = isTwoHandedWeapon(main);
        boolean spearOrThrust = isSpearOrThrustWeapon(main);

        float swing = animState.meleeSwingProgress();
        if (swing <= 0.0F && fallbackAttackTime > 0.0F) {
            swing = fallbackAttackTime;
        }
        int combo = Math.max(0, animState.meleeComboIndex());

        if (swing > 0.001F) {
            // Subtle forward weight lunge into the strike
            float lunge = Mth.sin(swing * (float) Math.PI);
            rightLeg.xRot += 0.22F * lunge;
            rightLeg.z -= 0.7F * lunge;
            leftLeg.xRot -= 0.18F * lunge;
            leftLeg.z += 0.5F * lunge;
            unit.y += 0.35F * lunge;

            if (spearOrThrust) {
                applyThrustComboSwing(swing, body, rightArm, leftArm);
            } else if (twoHanded) {
                applyTwoHandedComboSwing(swing, combo, body, rightArm, leftArm);
            } else {
                applyOneHandedComboSwing(swing, combo, body, rightArm, leftArm);
            }
            if (crouchBlend > 0.001F && TanyaFlightAnim.get(living).flightBlend < 0.5F) {
                applyMeleeWatchCrouch(crouchBlend, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
            }
            applyMeleeLanding(animState, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
            applyUnitFlightPose(living, ageInTicks, true, unit, head, body, rightArm, leftArm, rightLeg, leftLeg);
            return;
        }

        if (twoHanded) {
            body.yRot = -0.18F - stride * 0.08F * legMove;
            body.xRot = 0.08F + legMove * 0.14F;

            rightArm.x = -3.4F;
            rightArm.z = 1.6F;
            rightArm.xRot = -0.78F + stride * 0.22F * legMove;
            rightArm.yRot = -0.28F;
            rightArm.zRot = 0.12F;

            leftArm.x = 3.2F;
            leftArm.z = -0.2F;
            leftArm.xRot = -0.82F + stride * 0.22F * legMove;
            leftArm.yRot = 0.52F;
            leftArm.zRot = -0.10F;
        } else {
            float patrolRx = -0.18F + stride * 0.52F * legMove;
            float patrolRy = -0.04F;
            float patrolRz = 0.06F;
            float patrolLx = -0.06F - stride * 0.58F * legMove;
            float patrolLy = 0.04F;
            float patrolLz = -0.05F;

            float guardRx = -0.68F + stride * 0.30F * legMove;
            float guardRy = -0.20F;
            float guardRz = 0.16F;
            float guardLx = -0.38F - stride * 0.38F * legMove;
            float guardLy = 0.22F;
            float guardLz = -0.16F;

            body.yRot = Mth.lerp(combatBlend, -stride * 0.09F * legMove, -0.16F - stride * 0.06F * legMove);
            body.xRot = Mth.lerp(combatBlend, 0.05F + legMove * 0.10F, 0.12F + legMove * 0.16F);

            rightArm.xRot = Mth.lerp(combatBlend, patrolRx, guardRx);
            rightArm.yRot = Mth.lerp(combatBlend, patrolRy, guardRy);
            rightArm.zRot = Mth.lerp(combatBlend, patrolRz, guardRz);

            leftArm.xRot = Mth.lerp(combatBlend, patrolLx, guardLx);
            leftArm.yRot = Mth.lerp(combatBlend, patrolLy, guardLy);
            leftArm.zRot = Mth.lerp(combatBlend, patrolLz, guardLz);
        }

        if (crouchBlend > 0.001F && TanyaFlightAnim.get(living).flightBlend < 0.5F) {
            applyMeleeWatchCrouch(crouchBlend, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
        }
        applyMeleeLanding(animState, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
        applyUnitFlightPose(living, ageInTicks, false, unit, head, body, rightArm, leftArm, rightLeg, leftLeg);
    }

    private static void applyMeleeLanding(UnitProceduralAnimState animState, ModelPart unit, ModelPart body,
                                          ModelPart head, ModelPart rightArm, ModelPart leftArm,
                                          ModelPart rightLeg, ModelPart leftLeg) {
        float land = animState.landingImpact() * (1.0F - animState.smoothAirBlend());
        if (land <= 0.005F) {
            return;
        }
        unit.y += 1.25F * land;
        body.xRot += 0.12F * land;
        head.y += 0.30F * land;
        rightLeg.xRot += 0.20F * land;
        rightLeg.y -= 0.65F * land;
        leftLeg.xRot -= 0.16F * land;
        leftLeg.y -= 0.65F * land;
        rightArm.xRot += 0.08F * land;
        leftArm.xRot += 0.06F * land;
    }

    private static void applyMeleeWatchCrouch(float c, ModelPart unit, ModelPart body, ModelPart head,
                                              ModelPart rightArm, ModelPart leftArm,
                                              ModelPart rightLeg, ModelPart leftLeg) {
        unit.y += 1.6F * c;
        body.xRot += 0.34F * c;
        body.y += 0.6F * c;
        body.z += 0.4F * c;

        head.y += 0.9F * c;
        head.z += 0.2F * c;

        rightLeg.xRot += 0.24F * c;
        rightLeg.y -= 0.9F * c;
        leftLeg.xRot -= 0.32F * c;
        leftLeg.y += 0.1F * c;

        rightArm.y += 0.7F * c;
        rightArm.z += 0.4F * c;
        rightArm.xRot -= 0.18F * c;
        leftArm.y += 0.7F * c;
        leftArm.z += 0.4F * c;
    }

    private static void applyOneHandedComboSwing(float t, int combo, ModelPart body,
                                                 ModelPart rightArm, ModelPart leftArm) {
        float strike = combo >= 2 ? strikeCurve(t, true) : strikeCurve(t, false);
        float arc = Mth.sin(t * (float) Math.PI);

        if (combo == 0) {
            float twist = Mth.lerp(strike, -0.38F, 0.46F) * arc;
            body.yRot = twist;
            body.xRot = 0.08F + 0.16F * arc;
            applyShoulderTwistOffsets(twist, rightArm, leftArm);

            rightArm.xRot = Mth.lerp(strike, -1.75F, -0.45F);
            rightArm.yRot = Mth.lerp(strike, -0.55F, 0.65F);
            rightArm.zRot = Mth.lerp(strike, 0.35F, -0.48F);

            leftArm.xRot = -0.25F + 0.45F * arc;
            leftArm.yRot = -0.25F * arc;
            leftArm.zRot = -0.28F * arc;
        } else if (combo == 1) {
            float twist = Mth.lerp(strike, 0.42F, -0.44F) * arc;
            body.yRot = twist;
            body.xRot = 0.08F + 0.14F * arc;
            applyShoulderTwistOffsets(twist, rightArm, leftArm);

            rightArm.xRot = Mth.lerp(strike, -1.15F, -0.75F);
            rightArm.yRot = Mth.lerp(strike, 0.72F, -0.68F);
            rightArm.zRot = Mth.lerp(strike, -0.42F, 0.42F);

            leftArm.xRot = 0.20F + 0.35F * arc;
            leftArm.zRot = -0.22F;
        } else {
            float twist = Mth.lerp(strike, -0.22F, 0.28F) * arc;
            body.yRot = twist;
            body.xRot = Mth.lerp(strike, -0.10F, 0.30F) * arc;
            applyShoulderTwistOffsets(twist, rightArm, leftArm);

            rightArm.xRot = Mth.lerp(strike, -2.35F, -0.25F);
            rightArm.yRot = Mth.lerp(strike, -0.15F, 0.20F);
            rightArm.zRot = 0.10F * (1.0F - strike);

            leftArm.xRot = 0.35F * arc;
            leftArm.zRot = -0.25F * arc;
        }
    }

    private static void applyTwoHandedComboSwing(float t, int combo, ModelPart body,
                                                 ModelPart rightArm, ModelPart leftArm) {
        float strike = combo == 1 ? strikeCurve(t, false) : strikeCurve(t, true);
        float arc = Mth.sin(t * (float) Math.PI);

        if (combo == 1) {
            float twist = Mth.lerp(strike, -0.52F, 0.55F) * arc;
            body.yRot = twist;
            body.xRot = 0.16F * arc;
            applyShoulderTwistOffsets(twist, rightArm, leftArm);

            float armX = Mth.lerp(strike, -1.25F, -0.85F);
            float armY = Mth.lerp(strike, -0.55F, 0.60F);
            rightArm.xRot = armX;
            rightArm.yRot = armY;
            rightArm.zRot = 0.20F;

            leftArm.xRot = armX - 0.08F;
            leftArm.yRot = armY + 0.45F;
            leftArm.zRot = -0.15F;
        } else {
            body.xRot = Mth.lerp(strike, -0.16F, 0.34F) * arc;
            body.yRot = Mth.lerp(strike, -0.18F, 0.18F) * arc;

            float chopX = Mth.lerp(strike, -2.45F, -0.35F);
            rightArm.xRot = chopX;
            rightArm.yRot = -0.12F;
            rightArm.zRot = 0.08F;

            leftArm.xRot = chopX - 0.10F;
            leftArm.yRot = 0.28F;
            leftArm.zRot = -0.08F;
        }
    }

    private static void applyThrustComboSwing(float t, ModelPart body,
                                              ModelPart rightArm, ModelPart leftArm) {
        float thrust = strikeCurve(t, false);
        float twist = 0.35F * thrust;
        body.yRot = twist;
        body.xRot = 0.22F * thrust;
        applyShoulderTwistOffsets(twist, rightArm, leftArm);

        rightArm.xRot = -0.75F - 0.85F * thrust;
        rightArm.yRot = 0.10F * thrust;
        rightArm.z -= 2.2F * thrust;

        leftArm.xRot = -0.35F + 0.45F * thrust;
        leftArm.zRot = -0.25F * thrust;
    }

    private static void applyShoulderTwistOffsets(float twist, ModelPart rightArm, ModelPart leftArm) {
        rightArm.z = 1.06F + Mth.sin(twist) * 3.6F;
        leftArm.z = 1.06F - Mth.sin(twist) * 3.6F;
    }

    private static float strikeCurve(float t, boolean heavy) {
        float windupEnd = heavy ? 0.20F : 0.16F;
        float pullBack = heavy ? -0.20F : -0.14F;
        float overshoot = heavy ? 1.15F : 1.10F;
        if (t < windupEnd) {
            float u = t / windupEnd;
            return pullBack * (u * u);
        }
        float strikeEnd = heavy ? 0.62F : 0.55F;
        if (t < strikeEnd) {
            float u = (t - windupEnd) / (strikeEnd - windupEnd);
            return Mth.lerp(u * u * (3.0F - 2.0F * u), pullBack, overshoot);
        }
        float u = (t - strikeEnd) / (1.0F - strikeEnd);
        return Mth.lerp(1.0F - (1.0F - u) * (1.0F - u), overshoot, 0.10F);
    }

    private static boolean isTwoHandedWeapon(ItemStack stack) {
        if (stack.getItem() instanceof net.minecraft.world.item.AxeItem) {
            return true;
        }
        ResourceLocation id = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (id == null) {
            return false;
        }
        String p = id.getPath().toLowerCase(java.util.Locale.ROOT);
        return p.contains("greatsword") || p.contains("claymore") || p.contains("zweihander")
                || p.contains("halberd") || p.contains("glaive") || p.contains("sledge")
                || p.contains("hammer") || p.contains("battleaxe") || p.contains("scythe")
                || p.contains("longsword") || p.contains("katana");
    }

    private static boolean isSpearOrThrustWeapon(ItemStack stack) {
        if (stack.getItem() instanceof net.minecraft.world.item.TridentItem) {
            return true;
        }
        ResourceLocation id = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (id == null) {
            return false;
        }
        String p = id.getPath().toLowerCase(java.util.Locale.ROOT);
        return p.contains("spear") || p.contains("pike") || p.contains("lance") || p.contains("rapier");
    }

    // -------------------------------------------------------------------
    // Per-shot recoil kick, 4-stage / shell-feed reload, and bolt cycling
    // -------------------------------------------------------------------
    public static void applyGunProcedural(LivingEntity living, UnitProceduralAnimState state,
                                          ModelPart body, ModelPart head,
                                          ModelPart rightArm, ModelPart leftArm) {
        applyGunProcedural(living, state, 0.0F, null, body, head, rightArm, leftArm, null, null);
    }

    public static void applyGunProcedural(LivingEntity living, UnitProceduralAnimState state,
                                          float ageInTicks,
                                          ModelPart body, ModelPart head,
                                          ModelPart rightArm, ModelPart leftArm) {
        applyGunProcedural(living, state, ageInTicks, null, body, head, rightArm, leftArm, null, null);
    }

    public static void applyGunProcedural(LivingEntity living, UnitProceduralAnimState state,
                                          float ageInTicks,
                                          ModelPart unit, ModelPart body, ModelPart head,
                                          ModelPart rightArm, ModelPart leftArm,
                                          ModelPart rightLeg, ModelPart leftLeg) {
        WeaponClass cls = effectiveClass(living);
        ItemStack main = living.getMainHandItem();
        IGun iGun = IGun.getIGunOrNull(main);
        ResourceLocation gunId = iGun != null ? iGun.getGunId(main) : null;
        boolean isMinigun = gunId != null && gunId.getPath().contains("minigun");

        // 0. Class-distinctive standing/moving combat gun holds (breaks 1-pose RIFLE_AIM stiffness)
        float combat = state.smoothCombatBlend();
        float actionSuppress = Math.max(state.smoothReloadBlend(), state.smoothBoltBlend());
        float aimStance = combat * (1.0F - actionSuppress * 0.85F) * (1.0F - state.smoothProneBlend());
        if (aimStance > 0.01F && cls != null && !isMinigun) {
            switch (cls) {
                case SNIPER -> {
                    head.z -= 0.40F * aimStance;
                    head.zRot += 0.055F * aimStance;
                    rightArm.y -= 0.25F * aimStance;
                    rightArm.z += 0.25F * aimStance;
                    leftArm.z += 0.25F * aimStance;
                }
                case HEAVY_MG -> {
                    rightArm.y += 0.65F * aimStance;
                    rightArm.xRot += 0.18F * aimStance;
                    rightArm.zRot += 0.06F * aimStance;
                    leftArm.xRot += 0.12F * aimStance;
                    body.xRot += 0.05F * aimStance;
                }
                case SMG -> {
                    rightArm.z -= 0.35F * aimStance;
                    leftArm.z -= 0.35F * aimStance;
                    body.xRot += 0.06F * aimStance;
                }
                case SHOTGUN -> {
                    body.yRot -= 0.08F * aimStance;
                    leftArm.z -= 0.35F * aimStance;
                }
                case HEAVY -> {
                    rightArm.y -= 0.40F * aimStance;
                    rightArm.xRot -= 0.10F * aimStance;
                    body.xRot -= 0.04F * aimStance;
                }
                default -> {
                }
            }
        }

        // 1. Punchy class-tuned recoil kick + damped follow-through + lower-body brace
        float recoil = state.smoothRecoilKick();
        float sustained = state.sustainedRecoil();
        if (recoil > 0.005F) {
            float scale = UnitProceduralAnimState.classRecoilScale(living);
            float kick = recoil * scale;
            float side = state.recoilSign() * 0.020F * kick;
            float settle = -0.18F * kick * Mth.sin(Math.min(state.recoilAge(), 3.2F) * 1.65F);
            boolean heavyKick = cls == WeaponClass.SNIPER || cls == WeaponClass.HEAVY || cls == WeaponClass.SHOTGUN;
            float extraPush = heavyKick ? 0.26F * kick : 0.0F;
            float extraTwist = heavyKick ? 0.040F * kick : 0.0F;

            rightArm.xRot -= 0.165F * kick + settle * 0.07F;
            rightArm.yRot += side * 1.40F;
            rightArm.zRot += side * 1.25F;
            rightArm.z += 0.68F * kick + extraPush;

            leftArm.xRot -= 0.135F * kick + settle * 0.055F;
            leftArm.yRot += side * 1.15F;
            leftArm.z += 0.56F * kick + extraPush * 0.85F;

            body.xRot -= 0.068F * kick;
            body.yRot += 0.042F * kick + extraTwist;
            body.z += 0.28F * kick;
            head.xRot -= 0.034F * kick;
            head.z += 0.14F * kick;

            if (unit != null && rightLeg != null && leftLeg != null && !living.isPassenger()) {
                float brace = (1.0F - state.smoothWalkBlend() * 0.75F)
                        * (1.0F - state.smoothCrouchBlend())
                        * (1.0F - state.smoothProneBlend());
                if (brace > 0.01F) {
                    unit.y += 0.20F * kick * brace;
                    rightLeg.xRot += 0.045F * kick * brace;
                    leftLeg.xRot -= 0.040F * kick * brace;
                }
            }
        }
        if (cls == WeaponClass.HEAVY_MG && sustained > 0.01F) {
            float vib = Mth.sin(ageInTicks * 2.6F) * sustained * 0.030F;
            rightArm.xRot += vib;
            leftArm.xRot -= vib * 0.85F;
            body.xRot += 0.06F * sustained + vib * 0.45F;
        } else if ((cls == WeaponClass.RIFLE || cls == WeaponClass.SMG) && sustained > 0.18F) {
            float vib = Mth.sin(ageInTicks * 2.9F) * (sustained - 0.18F) * 0.012F;
            rightArm.xRot += vib;
            leftArm.xRot += vib * 0.8F;
        }

        // 2. Tactical reload animation (shotgun shell-feed vs 4-stage mag reload)
        float rel = state.smoothReloadBlend();
        if (rel > 0.005F) {
            if (cls == WeaponClass.SHOTGUN) {
                float p = (state.reloadTicks() % 14.0F) / 14.0F;
                float stuff = Mth.sin(p * (float) Math.PI);
                rightArm.xRot += 0.16F * rel - 0.06F * stuff * rel;
                rightArm.yRot -= 0.16F * rel;
                rightArm.zRot -= 0.48F * rel;
                body.xRot += 0.06F * rel;
                head.xRot += 0.18F * rel;
                leftArm.xRot += (0.50F - 0.34F * stuff) * rel;
                leftArm.yRot += (0.34F - 0.14F * stuff) * rel;
                leftArm.zRot -= 0.12F * stuff * rel;
            } else {
                float phase = (state.reloadTicks() % 36.0F) / 36.0F;
                rightArm.xRot += 0.22F * rel;
                rightArm.yRot -= 0.18F * rel;
                rightArm.zRot -= 0.36F * rel;

                body.xRot += 0.06F * rel;
                body.yRot -= 0.08F * rel;

                float lx, ly, lz;
                if (phase < 0.22F) {
                    float u = smoothstep01(phase / 0.22F);
                    lx = 0.38F * u;
                    ly = 0.24F * u;
                    lz = -0.14F * u;
                    head.xRot += 0.16F * u * rel;
                } else if (phase < 0.48F) {
                    float u = smoothstep01((phase - 0.22F) / 0.26F);
                    lx = Mth.lerp(u, 0.38F, 0.60F);
                    ly = Mth.lerp(u, 0.24F, 0.38F);
                    lz = Mth.lerp(u, -0.14F, -0.26F);
                    head.xRot += 0.22F * rel;
                } else if (phase < 0.74F) {
                    float u = smoothstep01((phase - 0.48F) / 0.26F);
                    float jolt = Mth.sin(Math.max(0.0F, (u - 0.55F) / 0.45F) * (float) Math.PI);
                    lx = Mth.lerp(u, 0.60F, -0.10F);
                    ly = Mth.lerp(u, 0.38F, 0.16F);
                    lz = Mth.lerp(u, -0.26F, 0.12F);
                    rightArm.xRot -= 0.07F * jolt * rel;
                    rightArm.y -= 0.25F * jolt * rel;
                    head.xRot += Mth.lerp(u, 0.22F, 0.10F) * rel;
                } else {
                    float u = (phase - 0.74F) / 0.26F;
                    float rack = Mth.sin(u * (float) Math.PI);
                    lx = 0.24F * rack;
                    ly = 0.26F * rack;
                    lz = 0.16F * rack;
                    leftArm.z += 0.65F * rack * rel;
                    rightArm.xRot += 0.05F * rack * rel;
                    head.xRot += 0.10F * (1.0F - u) * rel;
                }
                leftArm.xRot += lx * rel;
                leftArm.yRot += ly * rel;
                leftArm.zRot += lz * rel;
            }
        }

        // 3. Asymmetric mechanical bolt-action / pump cycling
        float bolt = state.smoothBoltBlend();
        if (bolt > 0.005F) {
            float bt = Math.min(1.0F, state.boltTicks() / 12.0F);
            float cycle;
            if (bt < 0.38F) {
                cycle = smoothstep01(bt / 0.38F);
            } else if (bt < 0.55F) {
                cycle = 1.0F;
            } else {
                cycle = 1.0F - smoothstep01((bt - 0.55F) / 0.45F);
            }
            if (cls == WeaponClass.SHOTGUN) {
                leftArm.xRot += 0.30F * bolt * cycle;
                leftArm.yRot -= 0.12F * bolt * cycle;
                leftArm.z += 0.70F * bolt * cycle;
                rightArm.xRot += 0.10F * bolt * cycle;
                body.xRot += 0.04F * bolt * cycle;
            } else {
                rightArm.xRot += 0.28F * bolt * cycle;
                rightArm.yRot += 0.20F * bolt * cycle;
                rightArm.zRot -= 0.26F * bolt * cycle;
                leftArm.zRot += 0.12F * bolt * cycle;
                head.yRot -= 0.06F * bolt * cycle;
            }
        }
    }

    private static float smoothstep01(float v) {
        float t = Mth.clamp(v, 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    // -------------------------------------------------------------------
    // Smoothly blended eating food / applying bandage or medkit animation
    // (offhand use - supports both self-heal and kneeling Medic triage).
    // -------------------------------------------------------------------
    public static void applyUseItem(UnitProceduralAnimState state, float ageInTicks,
                                    ModelPart head, ModelPart rightArm, ModelPart leftArm) {
        float useBlend = state.smoothUseItemBlend();
        if (useBlend <= 0.001F) {
            return;
        }
        float crouch = state.smoothCrouchBlend();
        if (crouch > 0.35F) {
            // Kneeling Medic triage: both arms reach forward toward the patient
            // and perform an active rhythmic bandaging / compress motion.
            float wrap = Mth.sin(ageInTicks * 0.75F);
            float cross = Mth.cos(ageInTicks * 0.75F);
            leftArm.xRot = Mth.lerp(useBlend, leftArm.xRot, -1.25F + wrap * 0.22F);
            leftArm.yRot = Mth.lerp(useBlend, leftArm.yRot, 0.38F + cross * 0.16F);
            leftArm.zRot = Mth.lerp(useBlend, leftArm.zRot, 0.15F);

            rightArm.xRot = Mth.lerp(useBlend, rightArm.xRot, -1.18F - wrap * 0.28F);
            rightArm.yRot = Mth.lerp(useBlend, rightArm.yRot, -0.34F - cross * 0.18F);
            rightArm.zRot = Mth.lerp(useBlend, rightArm.zRot, -0.14F);
            head.xRot += (0.28F + wrap * 0.06F) * useBlend;
            return;
        }
        float chew = Mth.sin(ageInTicks * 0.85F);
        leftArm.xRot = Mth.lerp(useBlend, leftArm.xRot, -1.45F + chew * 0.14F);
        leftArm.yRot = Mth.lerp(useBlend, leftArm.yRot, 0.52F);
        leftArm.zRot = Mth.lerp(useBlend, leftArm.zRot, 0.18F);
        rightArm.xRot = Mth.lerp(0.55F * useBlend, rightArm.xRot, -0.85F);
        head.xRot += (0.18F + chew * 0.05F) * useBlend;
    }

    // -------------------------------------------------------------------
    // Prone firing stance: MixinUnitRenderProne tilts the whole PoseStack
    // forward -82 deg onto the belly; counter-pitch head and arms up so the
    // soldier props on its elbows and aims horizontally at the target, with
    // legs neutralized onto the hip line and spread into a prone V-stance.
    // -------------------------------------------------------------------
    public static void applyPronePose(float p, ModelPart head,
                                      ModelPart rightArm, ModelPart leftArm,
                                      ModelPart rightLeg, ModelPart leftLeg) {
        applyPronePose(p, 0.0F, null, null, head, rightArm, leftArm, rightLeg, leftLeg);
    }

    public static void applyPronePose(float p, float ageInTicks, UnitProceduralAnimState state,
                                      ModelPart body, ModelPart head,
                                      ModelPart rightArm, ModelPart leftArm,
                                      ModelPart rightLeg, ModelPart leftLeg) {
        float phaseOff = state != null ? state.idlePhaseOffset() : 0.0F;
        float pb = Mth.sin(ageInTicks * 0.07F + phaseOff) * p;

        if (body != null) {
            body.yRot = Mth.lerp(p, body.yRot, 0.12F);
            body.zRot = Mth.lerp(p, body.zRot, 0.0F);
            body.y += 0.08F * pb;
        }

        // Lift head so eyes & helmet look forward along the ground
        head.xRot -= 1.30F * p - 0.015F * pb;
        head.y += 1.2F * p;
        head.z -= 1.5F * p;

        // Prop both arms forward on elbows so the rifle points at the target
        rightArm.xRot -= 1.26F * p;
        rightArm.zRot += 0.14F * p;
        rightArm.y += 1.4F * p;
        rightArm.z -= 1.0F * p;

        leftArm.xRot -= 1.30F * p;
        leftArm.yRot += 0.22F * p;
        leftArm.zRot -= 0.16F * p;
        leftArm.y += 1.4F * p;
        leftArm.z -= 1.0F * p;

        // Align staggered idle legs onto hip line and spread into grounded V-brace
        rightLeg.xRot = Mth.lerp(p, rightLeg.xRot, 0.06F);
        leftLeg.xRot = Mth.lerp(p, leftLeg.xRot, -0.04F);
        rightLeg.z = Mth.lerp(p, rightLeg.z, 1.06F);
        leftLeg.z = Mth.lerp(p, leftLeg.z, 1.06F);
        rightLeg.zRot = Mth.lerp(p, rightLeg.zRot, -0.20F);
        leftLeg.zRot = Mth.lerp(p, leftLeg.zRot, 0.20F);
        rightLeg.yRot = Mth.lerp(p, rightLeg.yRot, 0.12F);
        leftLeg.yRot = Mth.lerp(p, leftLeg.yRot, -0.12F);
    }

    // -------------------------------------------------------------------
    // Class-specific crouch/kneel stances. Caller passes unit + limbs so
    // hip-drop lives on unit.y (keeping torso/head/arms/3D armor coupled).
    // -------------------------------------------------------------------
    public static void applyCrouchStance(float c, WeaponClass cls,
                                         ModelPart body, ModelPart head,
                                         ModelPart rightArm, ModelPart leftArm,
                                         ModelPart rightLeg, ModelPart leftLeg) {
        applyCrouchStance(c, cls, null, body, head, rightArm, leftArm, rightLeg, leftLeg);
    }

    public static void applyCrouchStance(float c, WeaponClass cls,
                                         ModelPart unit, ModelPart body, ModelPart head,
                                         ModelPart rightArm, ModelPart leftArm,
                                         ModelPart rightLeg, ModelPart leftLeg) {
        switch (cls) {
            case SNIPER -> applyMarksmanKneel(c, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
            case HEAVY_MG -> applyBipodCrouch(c, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
            case HEAVY -> applyDemolisherBlastStance(c, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
            case SMG -> applyBreacherCqcCrouch(c, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
            case SHOTGUN -> applySweeperStance(c, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
            case PISTOL -> applyPistolStance(c, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
            default -> applyTacticalHalfKneel(c, unit, body, head, rightArm, leftArm, rightLeg, leftLeg);
        }
    }

    // The weapon class a pose pass should read for ANY unit rig: classed
    // units (SEM units + the VDF militia, which now implements
    // IClassifiedUnit natively) resolve through the class system - the
    // held gun can still subclass the assigned class (pistol sidearm).
    // The inference fallback stays for any rig carrying a gun with no
    // class at all.
    public static WeaponClass effectiveClass(LivingEntity living) {
        WeaponClass cls = WeaponClassSupport.getEffective(living);
        if (cls != null) {
            return cls;
        }
        ItemStack stack = living.getMainHandItem();
        IGun iGun = IGun.getIGunOrNull(stack);
        if (iGun == null) {
            return null;
        }
        ResourceLocation gunId = iGun.getGunId(stack);
        return gunId == null ? null : ClassLoadouts.inferClass(gunId);
    }

    private static void applyCrouchDrop(float c, ModelPart unit, float unitDrop,
                                        ModelPart body, float bodyDrop, float bodyZ,
                                        ModelPart head, float headZShift,
                                        ModelPart rightArm, ModelPart leftArm,
                                        ModelPart rightLeg, ModelPart leftLeg) {
        if (unit != null) {
            unit.y += unitDrop * c;
        }
        float totalTopDrop = (unit != null ? bodyDrop : unitDrop + bodyDrop) * c;
        body.y += totalTopDrop;
        body.z += bodyZ * c;

        // Collar-coupled head + cheek-weld tuck forward (never sinks into chest)
        head.y += totalTopDrop + 0.15F * c;
        head.z += (bodyZ - headZShift) * c;

        rightArm.y += totalTopDrop;
        rightArm.z += bodyZ * c;
        leftArm.y += totalTopDrop;
        leftArm.z += bodyZ * c;

        // Normalize idle leg stagger onto hip line while keeping feet planted
        rightLeg.z = Mth.lerp(c, rightLeg.z, 1.0616F);
        leftLeg.z = Mth.lerp(c, leftLeg.z, 1.0616F);
    }

    // -------------------------------------------------------------------
    // Pose: BREACHER (SMG) - aggressive tight CQB crouch
    // -------------------------------------------------------------------
    private static void applyBreacherCqcCrouch(float c, ModelPart unit, ModelPart body, ModelPart head,
                                               ModelPart rightArm, ModelPart leftArm,
                                               ModelPart rightLeg, ModelPart leftLeg) {
        body.xRot += 0.44F * c;
        applyCrouchDrop(c, unit, 3.0F, body, 0.5F, 0.4F, head, 0.55F, rightArm, leftArm, rightLeg, leftLeg);

        rightLeg.xRot += 0.40F * c;
        rightLeg.y -= 2.4F * c;
        rightLeg.z -= 1.0F * c;
        leftLeg.xRot -= 0.52F * c;
        leftLeg.y -= 0.4F * c;
        leftLeg.z += 0.9F * c;

        rightArm.xRot -= 0.10F * c;
        rightArm.zRot -= 0.15F * c;
        leftArm.xRot += 0.10F * c;
        leftArm.zRot += 0.10F * c;
    }

    // -------------------------------------------------------------------
    // Pose: SWEEPER (SHOTGUN) - wide-base recoil absorption crouch
    // -------------------------------------------------------------------
    private static void applySweeperStance(float c, ModelPart unit, ModelPart body, ModelPart head,
                                           ModelPart rightArm, ModelPart leftArm,
                                           ModelPart rightLeg, ModelPart leftLeg) {
        body.xRot += 0.40F * c;
        body.yRot -= 0.08F * c;
        applyCrouchDrop(c, unit, 2.7F, body, 0.4F, 0.3F, head, 0.50F, rightArm, leftArm, rightLeg, leftLeg);

        rightLeg.xRot += 0.42F * c;
        rightLeg.zRot -= 0.15F * c;
        rightLeg.y -= 2.1F * c;
        rightLeg.z -= 0.9F * c;

        leftLeg.xRot -= 0.46F * c;
        leftLeg.zRot += 0.15F * c;
        leftLeg.y -= 0.5F * c;
        leftLeg.z += 0.8F * c;
    }

    // -------------------------------------------------------------------
    // Pose: SIDEARM (PISTOL) - tactical one-knee pistol stance
    // -------------------------------------------------------------------
    private static void applyPistolStance(float c, ModelPart unit, ModelPart body, ModelPart head,
                                          ModelPart rightArm, ModelPart leftArm,
                                          ModelPart rightLeg, ModelPart leftLeg) {
        body.xRot += 0.34F * c;
        applyCrouchDrop(c, unit, 2.5F, body, 0.35F, 0.25F, head, 0.45F, rightArm, leftArm, rightLeg, leftLeg);

        rightLeg.xRot -= 0.72F * c;
        rightLeg.y -= 0.2F * c;
        rightLeg.z += 1.0F * c;

        leftLeg.xRot += 0.46F * c;
        leftLeg.y -= 2.2F * c;
        leftLeg.z -= 1.0F * c;

        rightArm.z += 0.6F * c;
        rightArm.xRot -= 0.20F * c;
        leftArm.z += 0.6F * c;
        leftArm.xRot -= 0.20F * c;
        leftArm.yRot += 0.15F * c;
    }

    // -------------------------------------------------------------------
    // Pose: CAMPER / SNIPER - deep one-knee marksman kneel
    // -------------------------------------------------------------------
    private static void applyMarksmanKneel(float c, ModelPart unit, ModelPart body, ModelPart head,
                                           ModelPart rightArm, ModelPart leftArm,
                                           ModelPart rightLeg, ModelPart leftLeg) {
        body.xRot += 0.56F * c;
        applyCrouchDrop(c, unit, 3.6F, body, 0.55F, 0.5F, head, 0.70F, rightArm, leftArm, rightLeg, leftLeg);

        rightLeg.xRot += 0.52F * c;
        rightLeg.y -= 2.9F * c;
        rightLeg.z -= 1.2F * c;

        leftLeg.xRot -= 1.18F * c;
        leftLeg.y -= 0.1F * c;
        leftLeg.z += 1.2F * c;

        rightArm.xRot -= 0.15F * c;
        leftArm.y += 1.0F * c;
        leftArm.xRot += 0.20F * c;
    }

    // -------------------------------------------------------------------
    // Pose: SUPPRESSOR - wide bipod crouch
    // -------------------------------------------------------------------
    private static void applyBipodCrouch(float c, ModelPart unit, ModelPart body, ModelPart head,
                                         ModelPart rightArm, ModelPart leftArm,
                                         ModelPart rightLeg, ModelPart leftLeg) {
        body.xRot += 0.48F * c;
        applyCrouchDrop(c, unit, 3.8F, body, 0.5F, 0.4F, head, 0.60F, rightArm, leftArm, rightLeg, leftLeg);

        rightLeg.xRot += 0.44F * c;
        rightLeg.zRot -= 0.20F * c;
        rightLeg.y -= 2.8F * c;
        rightLeg.z -= 0.8F * c;

        leftLeg.xRot += 0.44F * c;
        leftLeg.zRot += 0.20F * c;
        leftLeg.y -= 2.8F * c;
        leftLeg.z -= 0.8F * c;

        leftArm.z -= 0.9F * c;
        leftArm.xRot -= 0.35F * c;
    }

    // -------------------------------------------------------------------
    // Pose: DEMOLISHER - upright wide-leg blast stance
    // -------------------------------------------------------------------
    private static void applyDemolisherBlastStance(float c, ModelPart unit, ModelPart body, ModelPart head,
                                                   ModelPart rightArm, ModelPart leftArm,
                                                   ModelPart rightLeg, ModelPart leftLeg) {
        body.xRot += 0.16F * c;
        applyCrouchDrop(c, unit, 0.9F, body, 0.2F, 0.0F, head, 0.25F, rightArm, leftArm, rightLeg, leftLeg);

        rightLeg.zRot -= 0.25F * c;
        rightLeg.xRot += 0.14F * c;
        rightLeg.y -= 0.6F * c;

        leftLeg.zRot += 0.25F * c;
        leftLeg.xRot += 0.14F * c;
        leftLeg.y -= 0.6F * c;

        rightArm.xRot -= 0.20F * c;
    }

    // -------------------------------------------------------------------
    // Pose: DEFAULT - tactical half-kneel: moderate lean, CQB low silhouette
    // -------------------------------------------------------------------
    private static void applyTacticalHalfKneel(float c, ModelPart unit, ModelPart body, ModelPart head,
                                               ModelPart rightArm, ModelPart leftArm,
                                               ModelPart rightLeg, ModelPart leftLeg) {
        body.xRot += 0.38F * c;
        applyCrouchDrop(c, unit, 2.4F, body, 0.4F, 0.25F, head, 0.45F, rightArm, leftArm, rightLeg, leftLeg);

        rightLeg.xRot += 0.28F * c;
        rightLeg.y -= 1.8F * c;
        rightLeg.z -= 0.7F * c;

        leftLeg.xRot -= 0.38F * c;
        leftLeg.y -= 0.4F * c;
        leftLeg.z += 0.7F * c;
    }

    // -------------------------------------------------------------------
    // Type-95 Aerial Mage flight pose for SEM / VDF units
    // -------------------------------------------------------------------
    public static void applyUnitFlightPose(LivingEntity living, float ageInTicks, boolean armsOccupied,
                                           ModelPart unit, ModelPart head, ModelPart body,
                                           ModelPart rightArm, ModelPart leftArm,
                                           ModelPart rightLeg, ModelPart leftLeg) {
        TanyaFlightAnim.State s = TanyaFlightAnim.update(living, ageInTicks);
        float fb = s.flightBlend;
        if (fb <= 0.001F) {
            return;
        }
        float sp = s.speedBlend;
        float pitchRad = TanyaFlightAnim.forwardPitchDeg(s) * Mth.DEG_TO_RAD;
        float flutter = Mth.sin(ageInTicks * 0.16F) * 0.06F;

        // Replace ground walk bob with calm aerial float
        unit.y = Mth.lerp(fb, unit.y, -Mth.sin(ageInTicks * 0.14F) * 0.30F * (1.0F - 0.5F * sp));
        unit.zRot = Mth.lerp(fb, unit.zRot, 0.0F);

        // Counter-pitch head so the unit looks straight at its target while leaning forward
        head.xRot -= pitchRad * 0.72F;

        // Legs: poised aerial hover knee-tuck -> fast cruise trail (UnitModel coords: leg Y=6.0, Z=1.0616)
        float targetRRotX = Mth.lerp(sp, 0.22F + flutter, 0.44F + flutter);
        float targetLRotX = Mth.lerp(sp, -0.34F - flutter * 0.6F, 0.26F - flutter * 0.8F);
        float targetLY = Mth.lerp(sp, 5.05F, 5.75F);
        float targetLZ = Mth.lerp(sp, -0.30F, 0.85F);
        float targetRY = 6.0F;
        float targetRZ = Mth.lerp(sp, 1.18F, 1.35F);

        rightLeg.xRot = Mth.lerp(fb, rightLeg.xRot, targetRRotX);
        leftLeg.xRot = Mth.lerp(fb, leftLeg.xRot, targetLRotX);
        rightLeg.yRot = Mth.lerp(fb, rightLeg.yRot, 0.0F);
        leftLeg.yRot = Mth.lerp(fb, leftLeg.yRot, 0.0F);
        rightLeg.zRot = Mth.lerp(fb, rightLeg.zRot, 0.07F);
        leftLeg.zRot = Mth.lerp(fb, leftLeg.zRot, -0.07F);
        rightLeg.y = Mth.lerp(fb, rightLeg.y, targetRY);
        rightLeg.z = Mth.lerp(fb, rightLeg.z, targetRZ);
        leftLeg.y = Mth.lerp(fb, leftLeg.y, targetLY);
        leftLeg.z = Mth.lerp(fb, leftLeg.z, targetLZ);

        if (armsOccupied) {
            // Keep aimed gun / active swing pointed horizontally at target while torso leans
            rightArm.xRot -= pitchRad * 0.72F;
            leftArm.xRot -= pitchRad * 0.72F;
        } else {
            float sway = Mth.sin(ageInTicks * 0.12F) * 0.05F;
            float targetArmX = 0.18F + sp * 0.42F + sway;
            float targetArmZ = 0.24F + sp * 0.08F;
            rightArm.xRot = Mth.lerp(fb, rightArm.xRot, targetArmX);
            leftArm.xRot = Mth.lerp(fb, leftArm.xRot, targetArmX - sway * 0.5F);
            rightArm.zRot = Mth.lerp(fb, rightArm.zRot, targetArmZ);
            leftArm.zRot = Mth.lerp(fb, leftArm.zRot, -targetArmZ);
        }
    }

    // -------------------------------------------------------------------
    // Seated crew pose when inside a SuperbWarfare vehicle seat
    // -------------------------------------------------------------------
    public static void applyVehicleSeatPose(ModelPart unit, ModelPart head, ModelPart body,
                                            ModelPart rightArm, ModelPart leftArm,
                                            ModelPart rightLeg, ModelPart leftLeg,
                                            float ageInTicks) {
        resetScales(unit, head, body, rightArm, leftArm, rightLeg, leftLeg);
        float breath = Mth.sin(ageInTicks * 0.09F) * 0.02F;

        unit.x = 0.0F;
        unit.y = 0.0F;
        unit.z = 0.0F;
        unit.xRot = 0.06F;
        unit.yRot = 0.0F;
        unit.zRot = 0.0F;

        body.x = 0.0F;
        body.y = -6.26F;
        body.z = 1.0616F;
        body.xRot = 0.08F + breath;
        body.yRot = 0.0F;
        body.zRot = 0.0F;

        head.x = 0.0F;
        head.y = -6.16F;
        head.z = 1.0616F;

        rightLeg.x = -1.9F;
        rightLeg.y = 6.0F;
        rightLeg.z = 1.0616F;
        rightLeg.xRot = -1.4137167F;
        rightLeg.yRot = 0.31415927F;
        rightLeg.zRot = 0.07853982F;

        leftLeg.x = 1.9F;
        leftLeg.y = 6.0F;
        leftLeg.z = 1.0616F;
        leftLeg.xRot = -1.4137167F;
        leftLeg.yRot = -0.31415927F;
        leftLeg.zRot = -0.07853982F;

        rightArm.x = -5.0F;
        rightArm.y = -4.26F;
        rightArm.z = 1.0616F;
        rightArm.xRot = -0.68F + breath * 0.5F;
        rightArm.yRot = 0.18F;
        rightArm.zRot = 0.06F;

        leftArm.x = 5.0F;
        leftArm.y = -4.26F;
        leftArm.z = 1.0616F;
        leftArm.xRot = -0.68F + breath * 0.5F;
        leftArm.yRot = -0.18F;
        leftArm.zRot = -0.06F;
    }

    // -------------------------------------------------------------------
    // Mortar / Type-63 crew pose: standby crouch beside tube + 2-hand shell load
    // -------------------------------------------------------------------
    public static void applyMortarCrewPose(LivingEntity living, float ageInTicks,
                                           ModelPart unit, ModelPart head, ModelPart body,
                                           ModelPart rightArm, ModelPart leftArm,
                                           ModelPart rightLeg, ModelPart leftLeg) {
        resetScales(unit, head, body, rightArm, leftArm, rightLeg, leftLeg);
        float idleShift = Mth.sin(ageInTicks * 0.08F) * 0.025F;

        float bodyPitch = 0.24F + idleShift;
        float dipY = 1.6F;
        float armXR = -0.85F;
        float armYR = 0.12F;
        float armZR = 0.08F;
        float armXL = -0.60F;
        float armYL = -0.22F;
        float armZL = -0.08F;

        if (com.poseidon.sem_classsystem.entity.UnitCrewPresentation.getCrewActivity(living)
                == com.poseidon.sem_classsystem.entity.UnitCrewPresentation.ACTIVITY_LOADING_MORTAR) {
            float p = com.poseidon.sem_classsystem.entity.UnitCrewPresentation.getMortarLoadProgress(
                    living, ageInTicks,
                    com.poseidon.sem_classsystem.entity.UnitCrewPresentation.getOrdnanceLoadDuration(living));
            if (p < 0.35F) {
                float k = p / 0.35F;
                k = k * k * (3.0F - 2.0F * k);
                bodyPitch = Mth.lerp(k, 0.16F, 0.28F);
                dipY = Mth.lerp(k, 1.5F, 1.8F);
                armXR = Mth.lerp(k, -0.85F, -2.15F);
                armXL = Mth.lerp(k, -0.60F, -2.15F);
                armYR = Mth.lerp(k, 0.12F, 0.28F);
                armYL = Mth.lerp(k, -0.22F, -0.28F);
            } else if (p < 0.75F) {
                float k = (p - 0.35F) / 0.40F;
                k = k * k * (3.0F - 2.0F * k);
                bodyPitch = Mth.lerp(k, 0.28F, 0.34F);
                dipY = Mth.lerp(k, 1.8F, 2.4F);
                armXR = Mth.lerp(k, -2.15F, -1.15F);
                armXL = Mth.lerp(k, -2.15F, -1.15F);
                armYR = 0.28F;
                armYL = -0.28F;
            } else {
                float k = (p - 0.75F) / 0.25F;
                k = k * k * (3.0F - 2.0F * k);
                bodyPitch = Mth.lerp(k, 0.34F, 0.20F);
                dipY = Mth.lerp(k, 2.4F, 1.6F);
                armXR = Mth.lerp(k, -1.15F, -1.35F);
                armXL = Mth.lerp(k, -1.15F, -1.35F);
                armYR = Mth.lerp(k, 0.28F, 0.15F);
                armYL = Mth.lerp(k, -0.28F, -0.15F);
                armZR = Mth.lerp(k, 0.08F, 0.35F);
                armZL = Mth.lerp(k, -0.08F, -0.35F);
            }
        }

        unit.x = 0.0F;
        unit.y = dipY;
        unit.z = 0.0F;
        unit.xRot = 0.075F;
        unit.yRot = 0.0F;
        unit.zRot = 0.0F;

        body.x = 0.0F;
        body.y = -6.26F;
        body.z = 1.0616F;
        body.xRot = bodyPitch;
        body.yRot = 0.0F;
        body.zRot = 0.0F;

        head.x = 0.0F;
        head.y = -6.16F;
        head.z = 1.0616F;

        rightLeg.x = -2.1F;
        rightLeg.y = 4.6F;
        rightLeg.z = 0.4F;
        rightLeg.xRot = 0.32F;
        rightLeg.yRot = 0.16F;
        rightLeg.zRot = -0.12F;

        leftLeg.x = 2.1F;
        leftLeg.y = 5.4F;
        leftLeg.z = 1.7F;
        leftLeg.xRot = -0.45F;
        leftLeg.yRot = -0.16F;
        leftLeg.zRot = 0.12F;

        rightArm.x = -5.0F;
        rightArm.y = -4.26F;
        rightArm.z = 1.0616F;
        rightArm.xRot = armXR;
        rightArm.yRot = armYR;
        rightArm.zRot = armZR;

        leftArm.x = 5.0F;
        leftArm.y = -4.26F;
        leftArm.z = 1.0616F;
        leftArm.xRot = armXL;
        leftArm.yRot = armYL;
        leftArm.zRot = armZL;
    }
}
