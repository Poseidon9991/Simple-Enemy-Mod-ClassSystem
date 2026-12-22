package com.poseidon.sem_classsystem.item;

import com.mojang.blaze3d.vertex.PoseStack;
import com.poseidon.sem_classsystem.client.ClientPlateInsertAnimator;
import com.poseidon.sem_classsystem.client.SemcsPlateItemRenderer;
import com.poseidon.sem_classsystem.registry.SemcsRegistries;
import net.minecraft.ChatFormatting;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.capabilities.ICapabilityProvider;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandlerModifiable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animatable.GeoItem;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

// Craftable ballistic trauma plates (Levels 1 to 5):
//   - PlateTarget.BODY (armor_plate_t1..t5): slotted into BhqArmorItem vests (Front + Back).
//   - PlateTarget.HEAD (helmet_plate_t1..t5): dedicated curved helmet ballistic inserts (1 slot).
// Hold right-click in hand to play the 1st-person tactical plate insertion animation,
// or slot via inventory right-click / [V] plate carrier GUI / Armorer Bench.
public class ArmorPlateItem extends Item implements GeoItem {

    public enum PlateTarget {
        BODY,
        HEAD
    }

    public static final String NBT_PLATES = "semcs_plates";
    public static final int INSERT_TICKS_BODY = 36;
    public static final int INSERT_TICKS_HEAD = 28;

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    private final int tier;
    private final float generalReduction;
    private final float bulletReduction;
    private final ChatFormatting tierColor;
    private final PlateTarget target;

    public ArmorPlateItem(int tier, int maxDurability, float generalReduction,
                          float bulletReduction, ChatFormatting tierColor) {
        this(tier, maxDurability, generalReduction, bulletReduction, tierColor, PlateTarget.BODY);
    }

    public ArmorPlateItem(int tier, int maxDurability, float generalReduction,
                          float bulletReduction, ChatFormatting tierColor, PlateTarget target) {
        super(new Properties().stacksTo(1).durability(maxDurability));
        this.tier = tier;
        this.generalReduction = generalReduction;
        this.bulletReduction = bulletReduction;
        this.tierColor = tierColor;
        this.target = target;
    }

    public String modelSlug() {
        return (this.target == PlateTarget.HEAD ? "helmet_plate_t" : "armor_plate_t") + this.tier;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.cache;
    }

    public int tier() {
        return tier;
    }

    public float generalReduction() {
        return generalReduction;
    }

    public float bulletReduction() {
        return bulletReduction;
    }

    public ChatFormatting tierColor() {
        return tierColor;
    }

    public PlateTarget target() {
        return target;
    }

    public boolean isHelmetPlate() {
        return this.target == PlateTarget.HEAD;
    }

    public EquipmentSlot targetEquipmentSlot() {
        return this.target == PlateTarget.HEAD ? EquipmentSlot.HEAD : EquipmentSlot.CHEST;
    }

    @Override
    public int getUseDuration(ItemStack stack) {
        return this.target == PlateTarget.HEAD ? INSERT_TICKS_HEAD : INSERT_TICKS_BODY;
    }

    @Override
    public UseAnim getUseAnimation(ItemStack stack) {
        return UseAnim.CUSTOM;
    }

    @Override
    public boolean isValidRepairItem(ItemStack toRepair, ItemStack repair) {
        return switch (this.tier) {
            case 1 -> repair.is(Items.LEATHER) || repair.is(Items.WHITE_WOOL) || repair.is(Items.STRING);
            case 2 -> repair.is(Items.IRON_INGOT);
            case 3 -> repair.is(Items.QUARTZ) || repair.is(Items.IRON_INGOT);
            case 4 -> repair.is(Items.DIAMOND);
            case 5 -> repair.is(Items.NETHERITE_SCRAP) || repair.is(Items.NETHERITE_INGOT) || repair.is(Items.DIAMOND);
            default -> super.isValidRepairItem(toRepair, repair);
        };
    }

    @Override
    public int getBarColor(ItemStack stack) {
        return switch (this.tier) {
            case 1 -> 0x8BA870;
            case 2 -> 0xA8B8C8;
            case 3 -> 0x4BC3EB;
            case 4 -> 0xEBB437;
            case 5 -> 0xEB414B;
            default -> super.getBarColor(stack);
        };
    }

    // Hold right-click in hand -> 1st-person animated insertion into worn vest (BODY) or helmet (HEAD)
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack held = player.getItemInHand(hand);
        EquipmentSlot slot = targetEquipmentSlot();
        ItemStack worn = player.getItemBySlot(slot);

        if (maxPlateSlots(worn) <= 0) {
            if (!level.isClientSide) {
                String msgKey = this.target == PlateTarget.HEAD
                        ? "message.sem_classsystem.plate_need_helmet"
                        : "message.sem_classsystem.plate_need_vest";
                player.displayClientMessage(Component.translatable(msgKey).withStyle(ChatFormatting.YELLOW), true);
            }
            return InteractionResultHolder.pass(held);
        }

        if (!canAcceptPlate(worn, held)) {
            if (!level.isClientSide) {
                player.displayClientMessage(
                        Component.translatable("message.sem_classsystem.plate_tier_too_high", maxAllowedTier(worn))
                                .withStyle(ChatFormatting.RED),
                        true);
            }
            return InteractionResultHolder.pass(held);
        }

        player.startUsingItem(hand);
        return InteractionResultHolder.consume(held);
    }

    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remainingUseTicks) {
        if (level.isClientSide || !(entity instanceof Player player)) {
            return;
        }
        ItemStack worn = player.getItemBySlot(targetEquipmentSlot());
        if (maxPlateSlots(worn) <= 0 || !canAcceptPlate(worn, stack)) {
            player.stopUsingItem();
            return;
        }
        int total = getUseDuration(stack);
        int elapsed = total - remainingUseTicks;
        float pitchScale = this.target == PlateTarget.HEAD ? 1.12F : 1.0F;
        if (elapsed == 1) {
            level.playSound(null, player.blockPosition(),
                    SemcsRegistries.PLATE_UNZIP.get(), SoundSource.PLAYERS,
                    0.62F, pitchScale);
        } else if (elapsed == (total * 38) / 100) {
            level.playSound(null, player.blockPosition(),
                    SemcsRegistries.PLATE_INSERT_SLIDE.get(), SoundSource.PLAYERS,
                    0.62F, pitchScale);
        } else if (elapsed == (total * 64) / 100) {
            level.playSound(null, player.blockPosition(),
                    SemcsRegistries.PLATE_ZIP_BACK.get(), SoundSource.PLAYERS,
                    0.62F, pitchScale);
        }
    }

    @Override
    public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity entity) {
        if (!(entity instanceof Player player)) {
            return stack;
        }
        EquipmentSlot slot = targetEquipmentSlot();
        ItemStack worn = player.getItemBySlot(slot);
        if (maxPlateSlots(worn) <= 0 || !canAcceptPlate(worn, stack)) {
            return stack;
        }

        ItemStack single = stack.copy();
        single.setCount(1);
        ItemStack swapped = insertOrReplacePlate(worn, single);
        if (swapped == null) {
            if (!level.isClientSide) {
                level.playSound(null, player.blockPosition(),
                        SemcsRegistries.PLATE_INSERT_FINISH.get(), SoundSource.PLAYERS,
                        0.72F, this.target == PlateTarget.HEAD ? 1.14F : 1.0F);
                player.displayClientMessage(Component.translatable(
                                "message.sem_classsystem.plate_installed",
                                single.getHoverName(), worn.getHoverName())
                        .withStyle(ChatFormatting.GREEN), true);
                player.getCooldowns().addCooldown(this, 8);
            }
            if (!player.getAbilities().instabuild) {
                stack.shrink(1);
            }
            return stack;
        } else if (!swapped.isEmpty()) {
            if (!level.isClientSide) {
                level.playSound(null, player.blockPosition(),
                        SemcsRegistries.PLATE_INSERT_FINISH.get(), SoundSource.PLAYERS,
                        0.72F, this.target == PlateTarget.HEAD ? 1.06F : 0.94F);
                player.displayClientMessage(Component.translatable(
                                "message.sem_classsystem.plate_swapped",
                                single.getHoverName(), worn.getHoverName())
                        .withStyle(ChatFormatting.AQUA), true);
                player.getCooldowns().addCooldown(this, 8);
            }
            return player.getAbilities().instabuild ? stack : swapped;
        }
        return stack;
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level,
                                List<Component> tooltip, TooltipFlag flag) {
        int left = stack.getMaxDamage() - stack.getDamageValue();
        int bulletPct = Math.round(this.bulletReduction * 100.0F);
        int genPct = Math.round(this.generalReduction * 100.0F);

        String typeKey = this.target == PlateTarget.HEAD
                ? "item.sem_classsystem.helmet_plate.slot_type"
                : "item.sem_classsystem.armor_plate.slot_type";
        tooltip.add(Component.translatable(typeKey).withStyle(ChatFormatting.GOLD));
        tooltip.add(Component.translatable("item.sem_classsystem.armor_plate.tier",
                        this.tier, bulletPct, genPct)
                .withStyle(this.tierColor));
        tooltip.add(Component.translatable("item.sem_classsystem.armor_plate.durability",
                        left, stack.getMaxDamage())
                .withStyle(ChatFormatting.GRAY));
        String usageKey = this.target == PlateTarget.HEAD
                ? "item.sem_classsystem.helmet_plate.usage"
                : "item.sem_classsystem.armor_plate.usage";
        tooltip.add(Component.translatable(usageKey).withStyle(ChatFormatting.DARK_GRAY));
        super.appendHoverText(stack, level, tooltip, flag);
    }

    @Override
    public void initializeClient(@NotNull Consumer<IClientItemExtensions> consumer) {
        consumer.accept(new IClientItemExtensions() {
            private BlockEntityWithoutLevelRenderer renderer;

            @Override
            public @NotNull BlockEntityWithoutLevelRenderer getCustomRenderer() {
                if (this.renderer == null) {
                    this.renderer = new SemcsPlateItemRenderer();
                }
                return this.renderer;
            }

            @Override
            public boolean applyForgeHandTransform(PoseStack poseStack, LocalPlayer player, HumanoidArm arm,
                                                   ItemStack itemInHand, float partialTick,
                                                   float equipProcess, float swingProcess) {
                return ClientPlateInsertAnimator.applyFirstPersonTransform(
                        poseStack, player, arm, itemInHand, partialTick, equipProcess, swingProcess);
            }

            @Override
            public HumanoidModel.ArmPose getArmPose(LivingEntity entityLiving, InteractionHand hand, ItemStack itemStack) {
                if (entityLiving.isUsingItem() && entityLiving.getUsedItemHand() == hand) {
                    return ArmorPlateItem.this.isHelmetPlate()
                            ? HumanoidModel.ArmPose.TOOT_HORN
                            : HumanoidModel.ArmPose.CROSSBOW_CHARGE;
                }
                return HumanoidModel.ArmPose.ITEM;
            }
        });
    }

    // ---- Static Plate Slot Helpers for BhqArmorItem & Combat Events ----------

    // Vests hold 2 body plates (Front Strike + Back Trauma); Helmets hold 1 dedicated helmet insert.
    public static int maxPlateSlots(ItemStack armorStack) {
        if (armorStack.isEmpty() || !(armorStack.getItem() instanceof BhqArmorItem bhq)) {
            return 0;
        }
        if (bhq.getType() == ArmorItem.Type.CHESTPLATE) {
            return 2;
        }
        if (bhq.getType() == ArmorItem.Type.HELMET) {
            return 1;
        }
        return 0;
    }

    @Nullable
    public static PlateTarget requiredTargetFor(ItemStack armorStack) {
        if (armorStack.isEmpty() || !(armorStack.getItem() instanceof BhqArmorItem bhq)) {
            return null;
        }
        if (bhq.getType() == ArmorItem.Type.CHESTPLATE) {
            return PlateTarget.BODY;
        }
        if (bhq.getType() == ArmorItem.Type.HELMET) {
            return PlateTarget.HEAD;
        }
        return null;
    }

    // Soft caps/berets/boonies only accept up to Level 3 soft/medium helmet inserts;
    // hard ballistic helmets and all vests accept Levels 1 through 5.
    public static int maxAllowedTier(ItemStack armorStack) {
        if (!(armorStack.getItem() instanceof BhqArmorItem bhq)) {
            return 0;
        }
        if (bhq.getType() == ArmorItem.Type.HELMET) {
            String p = bhq.piece();
            if ("bhq_cap".equals(p) || "sf911_beret".equals(p)
                    || "camper_helmet".equals(p) || "terrorist_helmet".equals(p)
                    || "terrorist_black_helmet".equals(p) || "terrorist_sahel_helmet".equals(p)) {
                return 3;
            }
        }
        return 5;
    }

    public static boolean canAcceptPlate(ItemStack armorStack, ItemStack plateStack) {
        PlateTarget required = requiredTargetFor(armorStack);
        if (required == null || !(plateStack.getItem() instanceof ArmorPlateItem plate)) {
            return false;
        }
        if (plate.target() != required) {
            return false;
        }
        return plate.tier() <= maxAllowedTier(armorStack);
    }

    // Zero-allocation check for whether an armor stack currently holds at least one plate.
    public static boolean hasPlates(ItemStack armorStack) {
        if (maxPlateSlots(armorStack) <= 0 || !armorStack.hasTag()) {
            return false;
        }
        CompoundTag tag = armorStack.getTag();
        return tag != null
                && tag.contains(NBT_PLATES, Tag.TAG_LIST)
                && !tag.getList(NBT_PLATES, Tag.TAG_COMPOUND).isEmpty();
    }

    public static List<ItemStack> getPlates(ItemStack armorStack) {
        int max = maxPlateSlots(armorStack);
        List<ItemStack> out = new ArrayList<>(max);
        for (int i = 0; i < max; i++) {
            out.add(ItemStack.EMPTY);
        }
        if (max <= 0 || !armorStack.hasTag()) {
            return out;
        }
        CompoundTag tag = armorStack.getTag();
        if (tag == null || !tag.contains(NBT_PLATES, Tag.TAG_LIST)) {
            return out;
        }
        ListTag list = tag.getList(NBT_PLATES, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            int slot = entry.contains("Slot", Tag.TAG_INT) ? entry.getInt("Slot") : i;
            if (slot >= 0 && slot < max) {
                ItemStack loaded = ItemStack.of(entry);
                if (!loaded.isEmpty() && loaded.getItem() instanceof ArmorPlateItem) {
                    out.set(slot, loaded);
                }
            }
        }
        return out;
    }

    public static void setPlates(ItemStack armorStack, List<ItemStack> plates) {
        int max = maxPlateSlots(armorStack);
        if (max <= 0) {
            return;
        }
        ListTag list = new ListTag();
        for (int i = 0; i < Math.min(max, plates.size()); i++) {
            ItemStack s = plates.get(i);
            if (s != null && !s.isEmpty() && s.getItem() instanceof ArmorPlateItem) {
                CompoundTag entry = new CompoundTag();
                s.save(entry);
                entry.putInt("Slot", i);
                list.add(entry);
            }
        }
        if (list.isEmpty()) {
            if (armorStack.hasTag() && armorStack.getTag() != null) {
                armorStack.getTag().remove(NBT_PLATES);
            }
        } else {
            armorStack.getOrCreateTag().put(NBT_PLATES, list);
        }
    }

    // Inserts a plate into the first empty slot (returns null), or swaps with
    // the weakest/most-damaged plate if all slots are full (returns the old plate).
    // Returns ItemStack.EMPTY if the plate cannot be installed.
    @Nullable
    public static ItemStack insertOrReplacePlate(ItemStack armorStack, ItemStack newPlate) {
        if (!canAcceptPlate(armorStack, newPlate)) {
            return ItemStack.EMPTY;
        }
        List<ItemStack> plates = getPlates(armorStack);
        for (int i = 0; i < plates.size(); i++) {
            if (plates.get(i).isEmpty()) {
                ItemStack copy = newPlate.copy();
                copy.setCount(1);
                plates.set(i, copy);
                setPlates(armorStack, plates);
                return null;
            }
        }
        // All slots occupied: replace the lowest-tier or most-damaged plate
        int replaceIdx = 0;
        int worstScore = Integer.MAX_VALUE;
        for (int i = 0; i < plates.size(); i++) {
            ItemStack cur = plates.get(i);
            int t = cur.getItem() instanceof ArmorPlateItem ap ? ap.tier() : 0;
            int rem = cur.getMaxDamage() - cur.getDamageValue();
            int score = t * 10000 + rem;
            if (score < worstScore) {
                worstScore = score;
                replaceIdx = i;
            }
        }
        ItemStack old = plates.get(replaceIdx).copy();
        ItemStack copy = newPlate.copy();
        copy.setCount(1);
        plates.set(replaceIdx, copy);
        setPlates(armorStack, plates);
        return old;
    }

    // Extracts and returns the last installed plate from armorStack, or ItemStack.EMPTY if none.
    public static ItemStack extractLastPlate(ItemStack armorStack) {
        List<ItemStack> plates = getPlates(armorStack);
        for (int i = plates.size() - 1; i >= 0; i--) {
            ItemStack cur = plates.get(i);
            if (!cur.isEmpty()) {
                plates.set(i, ItemStack.EMPTY);
                setPlates(armorStack, plates);
                return cur;
            }
        }
        return ItemStack.EMPTY;
    }

    // Capability provider so BhqArmorItem exposes its plate slots via ForgeCapabilities.ITEM_HANDLER
    public static ICapabilityProvider createCapabilityProvider(ItemStack armorStack) {
        return new ICapabilityProvider() {
            private final LazyOptional<IItemHandlerModifiable> opt = LazyOptional.of(() -> new IItemHandlerModifiable() {
                @Override
                public void setStackInSlot(int slot, @NotNull ItemStack stack) {
                    List<ItemStack> plates = getPlates(armorStack);
                    if (slot >= 0 && slot < plates.size()) {
                        plates.set(slot, stack.copy());
                        setPlates(armorStack, plates);
                    }
                }

                @Override
                public int getSlots() {
                    return maxPlateSlots(armorStack);
                }

                @Override
                public @NotNull ItemStack getStackInSlot(int slot) {
                    List<ItemStack> plates = getPlates(armorStack);
                    return (slot >= 0 && slot < plates.size()) ? plates.get(slot) : ItemStack.EMPTY;
                }

                @Override
                public @NotNull ItemStack insertItem(int slot, @NotNull ItemStack stack, boolean simulate) {
                    if (stack.isEmpty() || !canAcceptPlate(armorStack, stack)) {
                        return stack;
                    }
                    List<ItemStack> plates = getPlates(armorStack);
                    if (slot < 0 || slot >= plates.size() || !plates.get(slot).isEmpty()) {
                        return stack;
                    }
                    if (!simulate) {
                        ItemStack single = stack.copy();
                        single.setCount(1);
                        plates.set(slot, single);
                        setPlates(armorStack, plates);
                    }
                    ItemStack rem = stack.copy();
                    rem.shrink(1);
                    return rem;
                }

                @Override
                public @NotNull ItemStack extractItem(int slot, int amount, boolean simulate) {
                    if (amount <= 0) {
                        return ItemStack.EMPTY;
                    }
                    List<ItemStack> plates = getPlates(armorStack);
                    if (slot < 0 || slot >= plates.size() || plates.get(slot).isEmpty()) {
                        return ItemStack.EMPTY;
                    }
                    ItemStack existing = plates.get(slot).copy();
                    if (!simulate) {
                        plates.set(slot, ItemStack.EMPTY);
                        setPlates(armorStack, plates);
                    }
                    return existing;
                }

                @Override
                public int getSlotLimit(int slot) {
                    return 1;
                }

                @Override
                public boolean isItemValid(int slot, @NotNull ItemStack stack) {
                    return canAcceptPlate(armorStack, stack);
                }
            });

            @Override
            public @NotNull <T> LazyOptional<T> getCapability(@NotNull Capability<T> cap, @Nullable Direction side) {
                if (cap == ForgeCapabilities.ITEM_HANDLER && maxPlateSlots(armorStack) > 0) {
                    return opt.cast();
                }
                return LazyOptional.empty();
            }
        };
    }
}
