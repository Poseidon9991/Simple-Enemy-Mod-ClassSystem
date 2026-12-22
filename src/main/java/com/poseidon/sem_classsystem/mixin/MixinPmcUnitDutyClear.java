// Mixin package - a fresh SEM order always cancels chunk duty
package com.poseidon.sem_classsystem.mixin;

import com.poseidon.sem_classsystem.entity.ai.UnitChunkDutyGoal;
import net.nekoyuni.SimpleEnemyMod.entity.ai.orders.OrderType;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Any standing order supersedes map duty - PacketIssueOrder, the commander
// GUI and the squad whistle all funnel through setOrder, so clearing here
// covers every command path without each caller having to remember.
@Mixin(PmcUnitEntity.class)
public abstract class MixinPmcUnitDutyClear {

    @Inject(method = "setOrder", at = @At("TAIL"), remap = false)
    private void semcs$clearDutyOnOrder(OrderType order, CallbackInfo ci) {
        PmcUnitEntity self = (PmcUnitEntity) (Object) this;
        int duty = UnitChunkDutyGoal.dutyOf(self);
        if (duty != 0) {
            UnitChunkDutyGoal.clear(self);
            // A primary leaving its post on a fresh order hands the post
            // over to the bound reserve.
            com.poseidon.sem_classsystem.event.GuardPostEvents
                    .onPostDutyCleared(self, duty);
        }
        // Switching to FREE_FIRE / HOLD_POSITION / CEASE_FIRE must immediately cancel
        // any leftover navigation path from a previous FOLLOW_COMMANDER / formation order.
        if ((order == OrderType.FREE_FIRE || order == OrderType.HOLD_POSITION || order == OrderType.CEASE_FIRE)
                && !self.level().isClientSide) {
            self.releaseMovementLock();
            if (self.getNavigation().isInProgress()) {
                self.getNavigation().stop();
            }
        }
        // Any active move/follow/attack order supersedes pending helicopter land-here / park state
        if ((order == OrderType.MOVE_TO_POSITION || order == OrderType.FOLLOW_COMMANDER
                || order == OrderType.ATTACK_THAT_TARGET) && !self.level().isClientSide) {
            self.getPersistentData().remove("semcs_heli_land_pos");
            self.getPersistentData().remove("semcs_park_depot");
            self.getPersistentData().remove("semcs_park_field");
            self.getPersistentData().putBoolean("semcs_heli_parked", false);
        }
    }
}
