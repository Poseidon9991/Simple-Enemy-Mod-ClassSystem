// Client-side mixin - applies smooth Type-95 Aerial Mage flight limb poses
// to PlayerModel after TaCZ's gun-aiming arm mixin runs.
package com.poseidon.sem_classsystem.mixin;

import com.poseidon.sem_classsystem.client.TanyaFlightAnim;
import com.tacz.guns.api.item.IGun;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = PlayerModel.class, priority = 1100)
public abstract class MixinPlayerFlightAnim<T extends LivingEntity> extends HumanoidModel<T> {

    @Shadow @Final public ModelPart leftSleeve;
    @Shadow @Final public ModelPart rightSleeve;
    @Shadow @Final public ModelPart leftPants;
    @Shadow @Final public ModelPart rightPants;
    @Shadow @Final public ModelPart jacket;

    protected MixinPlayerFlightAnim(ModelPart root) {
        super(root);
    }

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void semcs$applyPlayerFlightPose(T entity, float limbSwing, float limbSwingAmount,
                                             float ageInTicks, float netHeadYaw, float headPitch,
                                             CallbackInfo ci) {
        if (!(entity instanceof Player player)) {
            return;
        }
        TanyaFlightAnim.State state = TanyaFlightAnim.update(player, ageInTicks);
        if (state.flightBlend <= 0.001F) {
            return;
        }
        boolean holdsGun = IGun.getIGunOrNull(player.getMainHandItem()) != null
                || IGun.getIGunOrNull(player.getOffhandItem()) != null;
        boolean armsOccupied = holdsGun
                || player.isUsingItem()
                || this.attackTime > 0.0F
                || this.rightArmPose != ArmPose.EMPTY
                || this.leftArmPose != ArmPose.EMPTY;

        TanyaFlightAnim.applyPlayerModelPose(player, ageInTicks,
                this.head, this.body, this.rightArm, this.leftArm, this.rightLeg, this.leftLeg,
                armsOccupied);

        this.leftPants.copyFrom(this.leftLeg);
        this.rightPants.copyFrom(this.rightLeg);
        this.leftSleeve.copyFrom(this.leftArm);
        this.rightSleeve.copyFrom(this.rightArm);
        this.jacket.copyFrom(this.body);
        this.hat.copyFrom(this.head);
    }
}
