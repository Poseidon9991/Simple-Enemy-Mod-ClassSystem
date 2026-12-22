package com.poseidon.sem_classsystem.entity.ai;

import com.poseidon.sem_classsystem.needs.UnitNeeds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;

import java.util.EnumSet;

// Hunger handler for owned units ([needs].enabled). A hungry unit first eats
// real food it carries (same inventory/bag/Curios pipeline as self-heal); if
// it carries nothing edible it walks to the nearest container inside the
// OWNER'S claimed chunks and pulls a ration out of the stockpile.
//
// Runs only while out of combat - units under fire don't stop for lunch.
// Priority 3: below combat/self-heal (1) and duty (2) so a fighting or
// posted unit finishes its job before breaking for chow... except it must
// yield to nothing hungrier than the mission.
public class UnitEatGoal extends Goal {

    private static final int EAT_AT = 14;            // hunger level that triggers eating
    private static final int USE_TICKS = 28;
    private static final int COOLDOWN_TICKS = 60;
    private static final int RESCAN_TICKS = 40;
    private static final int TARGET_POCKET_RATIONS = 3;
    private static final int FIRST_STORAGE_SLOT = 6;
    private static final double REACH_SQR = 2.6 * 2.6;

    private final PmcUnitEntity unit;
    private int useTicks = 0;
    private int cooldown = 0;
    private int rescanTicks = 0;
    private ItemStack visualStack = ItemStack.EMPTY;
    private ItemStack pulledRation = ItemStack.EMPTY;
    private java.util.function.Supplier<ItemStack> consumeAction;
    private BlockPos stockpile;                      // container being walked to
    private boolean swappedOffhand = false;

    public UnitEatGoal(PmcUnitEntity unit) {
        this.unit = unit;
        this.setFlags(EnumSet.of(Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        if (this.cooldown > 0) {
            this.cooldown--;
            return false;
        }
        if (this.rescanTicks > 0) {
            this.rescanTicks--;
        }
        if (!UnitNeeds.appliesTo(this.unit) || !this.unit.isAlive()
                || this.unit.isSleeping() || this.unit.isUsingItem()
                || this.unit.getTarget() != null) {
            return false;
        }
        if (UnitNeeds.hunger(this.unit) > EAT_AT) {
            return false;
        }
        // Carried food? Can eat right on the spot (even while seated in a vehicle/mortar).
        UnitSelfHealGoal.FoundConsumable found = UnitSelfHealGoal.findFood(this.unit);
        if (found != null) {
            this.visualStack = found.preview().copy();
            this.visualStack.setCount(1);
            this.consumeAction = found.consumeOne();
            this.stockpile = null;
            return true;
        }
        // Nothing carried - walk to a stockpile inside claims (dismount only if safe & stationary).
        if (this.unit.isPassenger() && !UnitNeeds.canDismountForNeeds(this.unit)) {
            return false;
        }
        if (this.rescanTicks > 0) {
            return false;
        }
        this.rescanTicks = RESCAN_TICKS;
        this.stockpile = StockpileSearch.findContainer(this.unit,
                s -> UnitSelfHealGoal.isFoodItem(s, this.unit));
        return this.stockpile != null;
    }

    public static boolean canStepOutToChest(PmcUnitEntity unit) {
        if (!UnitNeeds.appliesTo(unit) || !unit.isAlive()
                || unit.isSleeping() || unit.getTarget() != null) {
            return false;
        }
        if (UnitNeeds.hunger(unit) > 8 || UnitSelfHealGoal.findFood(unit) != null) {
            return false;
        }
        if (!UnitNeeds.canDismountForNeeds(unit)) {
            return false;
        }
        return StockpileSearch.findContainer(unit, s -> UnitSelfHealGoal.isFoodItem(s, unit)) != null;
    }

    @Override
    public boolean canContinueToUse() {
        if (!this.unit.isAlive() || this.unit.getTarget() != null) {
            return false;
        }
        if (this.consumeAction != null) {
            return this.useTicks < USE_TICKS;
        }
        if (this.unit.isPassenger()) {
            return false;
        }
        // Stockpile run: keep going while the container still holds food.
        return this.stockpile != null && UnitNeeds.hunger(this.unit) <= EAT_AT;
    }

    @Override
    public void start() {
        this.useTicks = 0;
        if (this.consumeAction != null) {
            beginOffhandEat();
        } else if (this.stockpile != null) {
            if (this.unit.isPassenger()) {
                this.unit.stopRiding();
            }
            UnitNeeds.setOnNeedsBreak(this.unit, true);
            this.unit.getNavigation().moveTo(
                    this.stockpile.getX() + 0.5, this.stockpile.getY(),
                    this.stockpile.getZ() + 0.5, 1.0D);
        }
    }

    private void beginOffhandEat() {
        ItemStack off = this.unit.getItemBySlot(EquipmentSlot.OFFHAND);
        if (off.isEmpty() && !this.visualStack.isEmpty()) {
            this.swappedOffhand = true;
            this.unit.setItemSlot(EquipmentSlot.OFFHAND, this.visualStack.copy());
        }
        this.unit.startUsingItem(InteractionHand.OFF_HAND);
    }

    @Override
    public void tick() {
        if (this.consumeAction != null) {
            if (!this.unit.isPassenger() && UnitNeeds.isOnNeedsBreak(this.unit) && this.unit.tickCount % 40 == 0) {
                UnitNeeds.setOnNeedsBreak(this.unit, true);
            }
            tickEating();
            return;
        }
        // Walking to a stockpile: arrived -> pull meal + 2-3 spare rations, then chew it normally.
        if (this.stockpile == null) {
            return;
        }
        if (this.unit.tickCount % 40 == 0) {
            UnitNeeds.setOnNeedsBreak(this.unit, true);
        }
        if (this.unit.distanceToSqr(this.stockpile.getX() + 0.5,
                this.stockpile.getY() + 0.5, this.stockpile.getZ() + 0.5) <= REACH_SQR) {
            ItemStack ration = takeFood(this.stockpile);
            if (ration.isEmpty()) {
                this.stockpile = null;   // cupboard's bare - give up
                return;
            }
            packSpareRations(this.stockpile);
            this.unit.getNavigation().stop();
            this.pulledRation = ration;
            this.visualStack = ration.copy();
            this.visualStack.setCount(1);
            this.consumeAction = () -> {
                ItemStack out = this.pulledRation;
                this.pulledRation = ItemStack.EMPTY;
                return out;
            };
            this.stockpile = null;
            this.useTicks = 0;
            beginOffhandEat();
        } else if (this.unit.getNavigation().isDone()) {
            this.unit.getNavigation().moveTo(
                    this.stockpile.getX() + 0.5, this.stockpile.getY(),
                    this.stockpile.getZ() + 0.5, 1.0D);
        }
    }

    private void tickEating() {
        this.useTicks++;
        if (!this.unit.isUsingItem()) {
            this.unit.startUsingItem(InteractionHand.OFF_HAND);
        }
        if (this.useTicks % 4 == 0) {
            this.unit.playSound(SoundEvents.GENERIC_EAT, 0.7F,
                    0.9F + this.unit.getRandom().nextFloat() * 0.2F);
            if (this.unit.level() instanceof ServerLevel serverLevel) {
                serverLevel.sendParticles(
                        new ItemParticleOption(ParticleTypes.ITEM, this.visualStack),
                        this.unit.getX(), this.unit.getEyeY() - 0.25D, this.unit.getZ(),
                        3, 0.12D, 0.08D, 0.12D, 0.02D);
            }
        }
        if (this.useTicks >= USE_TICKS && this.consumeAction != null) {
            ItemStack eaten = this.consumeAction.get();
            if (!eaten.isEmpty()) {
                finishMeal(eaten);
            }
            this.consumeAction = null;
        }
    }

    // Shared "swallowed it" path for both carried food and stockpile pulls:
    // fills hunger, small morale bump, and the item's own eat effects still
    // run (golden apple absorption etc.).
    private void finishMeal(ItemStack eaten) {
        try {
            eaten.copy().finishUsingItem(this.unit.level(), this.unit);
        } catch (Throwable ignored) {
        }
        UnitNeeds.feed(this.unit, eaten);
        this.unit.playSound(SoundEvents.PLAYER_BURP, 0.6F,
                0.9F + this.unit.getRandom().nextFloat() * 0.2F);
        this.stop();
    }

    @Override
    public void stop() {
        this.unit.stopUsingItem();
        if (this.swappedOffhand) {
            this.unit.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            this.swappedOffhand = false;
        }
        if (!this.pulledRation.isEmpty()) {
            ItemStack rem = storeInUnitInventory(this.pulledRation);
            if (!rem.isEmpty()) {
                this.unit.spawnAtLocation(rem);
            }
            this.pulledRation = ItemStack.EMPTY;
        }
        this.visualStack = ItemStack.EMPTY;
        this.consumeAction = null;
        this.stockpile = null;
        this.cooldown = COOLDOWN_TICKS;
        UnitNeeds.setOnNeedsBreak(this.unit, false);
    }

    // ---- stockpile -----------------------------------------------------------

    // Pull the best safe ration out of the target container. Container lookup
    // is shared with UnitResupplyGoal via StockpileSearch.
    private ItemStack takeFood(BlockPos pos) {
        if (!(this.unit.level() instanceof ServerLevel level)) {
            return ItemStack.EMPTY;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            return ItemStack.EMPTY;
        }
        var cap = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
        if (cap.isEmpty()) {
            return ItemStack.EMPTY;
        }
        var handler = cap.get();
        int bestSlot = -1;
        int bestScore = -1;
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack stack = handler.getStackInSlot(i);
            int score = UnitNeeds.foodNutritionScore(stack, this.unit);
            if (score > bestScore && !handler.extractItem(i, 1, true).isEmpty()) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot >= 0 ? handler.extractItem(bestSlot, 1, false) : ItemStack.EMPTY;
    }

    // Grab spare rations during the same chest trip (up to TARGET_POCKET_RATIONS carried)
    // so the soldier eats in the field later instead of walking back every meal.
    private void packSpareRations(BlockPos pos) {
        int carried = countCarriedSafeFood();
        int want = TARGET_POCKET_RATIONS - carried;
        for (int n = 0; n < want; n++) {
            ItemStack extra = takeFood(pos);
            if (extra.isEmpty()) {
                break;
            }
            ItemStack leftover = storeInUnitInventory(extra);
            if (!leftover.isEmpty()) {
                // Storage full - return unstored item back to chest or leave it
                if (this.unit.level() instanceof ServerLevel level) {
                    BlockEntity be = level.getBlockEntity(pos);
                    var cap = be != null ? be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve() : java.util.Optional.<net.minecraftforge.items.IItemHandler>empty();
                    if (cap.isPresent()) {
                        leftover = net.minecraftforge.items.ItemHandlerHelper.insertItemStacked(cap.get(), leftover, false);
                    }
                }
                if (!leftover.isEmpty()) {
                    this.unit.spawnAtLocation(leftover);
                }
                break;
            }
        }
    }

    private int countCarriedSafeFood() {
        var invOpt = this.unit.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
        if (invOpt.isEmpty()) {
            return 0;
        }
        var inv = invOpt.get();
        int total = 0;
        for (int i = 0; i < inv.getSlots(); i++) {
            if (inv.getSlots() >= 18 && (i == 0 || (i >= 2 && i <= 5))) {
                continue;
            }
            ItemStack s = inv.getStackInSlot(i);
            if (UnitNeeds.isSafeFood(s, this.unit)) {
                total += s.getCount();
            }
        }
        return total;
    }

    private ItemStack storeInUnitInventory(ItemStack stack) {
        var invOpt = this.unit.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve();
        if (invOpt.isEmpty() || stack.isEmpty()) {
            return stack;
        }
        var inv = invOpt.get();
        ItemStack rem = stack.copy();
        int start = inv.getSlots() > FIRST_STORAGE_SLOT ? FIRST_STORAGE_SLOT : 0;
        for (int slot = start; slot < inv.getSlots() && !rem.isEmpty(); slot++) {
            rem = inv.insertItem(slot, rem, false);
        }
        return rem;
    }
}
