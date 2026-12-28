package com.poseidon.sem_classsystem.item;

import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio;
import com.poseidon.sem_classsystem.network.SemcsNetwork;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// Artillery Support Radio:
//   - Sneak + Right-Click (or Right-Click when untuned): lists available owned artillery
//     units in range (HIMARS, BM-21, SPGs, Type 63, Mortars) so the player can pick one.
//   - Right-Click when tuned: raycasts the player's crosshair up to 1200m and orders the
//     selected artillery battery (or ALL IN RANGE) to shell that target position.
public class ArtilleryRadioItem extends Item {

    public static final int SHELL_AUTO = 0;
    public static final int SHELL_HE = 1;
    public static final int SHELL_AP = 2;
    public static final int SHELL_CM = 3;
    public static final int SHELL_WP = 4;

    public static final int ARC_HIGH = 0;
    public static final int ARC_FLAT = 1;

    public static final int PATTERN_POINT = 0;
    public static final int PATTERN_SPREAD = 1;
    public static final int PATTERN_BOX = 2;

    public static final int AIR_AUTO = 0;
    public static final int AIR_GUN = 1;
    public static final int AIR_ROCKET = 2;
    public static final int AIR_BOMB = 3;
    public static final int AIR_MISSILE = 4;

    public static final int PRESET_COUNT = 3;

    public record CoordSlot(boolean set, int x, int y, int z, boolean autoY) {
        public static final CoordSlot EMPTY = new CoordSlot(false, 0, 0, 0, true);
    }

    private static final String NBT_UNIT_ID = "semcs_arty_id";
    private static final String NBT_UNIT_UUID = "semcs_arty_uuid";
    private static final String NBT_UNIT_UUIDS = "semcs_arty_uuids";
    private static final String NBT_UNIT_LABEL = "semcs_arty_label";
    private static final String NBT_SALVO_COUNT = "semcs_arty_salvo";
    private static final String NBT_SHELL_MODE = "semcs_arty_shell";
    private static final String NBT_ARC_MODE = "semcs_arty_arc";
    private static final String NBT_PATTERN_MODE = "semcs_arty_pat";
    private static final String NBT_AIR_WEAPON_MODE = "semcs_arty_air_wpn";
    private static final String NBT_LAST_PREFIX = "semcs_arty_last_";
    private static final String NBT_PRESET_PREFIX = "semcs_arty_p";
    private static final double TARGET_RANGE = 1200.0D;
    private static final DustParticleOptions SMOKE_MARKER =
            new DustParticleOptions(new Vector3f(1.0F, 0.55F, 0.1F), 1.6F);

    public ArtilleryRadioItem(Properties properties) {
        super(properties);
    }

    public static void setTuned(ItemStack stack, int unitId, @Nullable java.util.UUID unitUuid, String label) {
        CompoundTag tag = stack.getOrCreateTag();
        tag.putInt(NBT_UNIT_ID, unitId);
        if (unitUuid != null) {
            tag.putUUID(NBT_UNIT_UUID, unitUuid);
        } else {
            tag.remove(NBT_UNIT_UUID);
        }
        tag.remove(NBT_UNIT_UUIDS);
        tag.putString(NBT_UNIT_LABEL, label != null ? label : "");
    }

    public static void setTunedMulti(ItemStack stack, List<UUID> uuids, String label) {
        CompoundTag tag = stack.getOrCreateTag();
        if (uuids == null || uuids.isEmpty()) {
            setTuned(stack, -2, null, "ALL IN RANGE");
            return;
        }
        if (uuids.size() == 1) {
            setTuned(stack, -1, uuids.get(0), label);
            return;
        }
        tag.putInt(NBT_UNIT_ID, -3);
        tag.remove(NBT_UNIT_UUID);
        ListTag list = new ListTag();
        int cap = Math.min(uuids.size(), 128);
        for (int i = 0; i < cap; i++) {
            UUID u = uuids.get(i);
            if (u != null) list.add(StringTag.valueOf(u.toString()));
        }
        tag.put(NBT_UNIT_UUIDS, list);
        tag.putString(NBT_UNIT_LABEL, (label != null && !label.isEmpty()) ? label : ("SELECTED (" + list.size() + ")"));
    }

    public static List<UUID> getTunedUuids(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null) return List.of();
        if (tag.contains(NBT_UNIT_UUIDS, Tag.TAG_LIST)) {
            ListTag list = tag.getList(NBT_UNIT_UUIDS, Tag.TAG_STRING);
            List<UUID> out = new ArrayList<>(list.size());
            for (int i = 0; i < list.size(); i++) {
                try {
                    out.add(UUID.fromString(list.getString(i)));
                } catch (IllegalArgumentException ignored) {
                }
            }
            return out;
        }
        if (tag.hasUUID(NBT_UNIT_UUID)) {
            return List.of(tag.getUUID(NBT_UNIT_UUID));
        }
        return List.of();
    }

    public static int getTunedId(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return tag != null && tag.contains(NBT_UNIT_ID) ? tag.getInt(NBT_UNIT_ID) : -1;
    }

    @Nullable
    public static java.util.UUID getTunedUuid(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return tag != null && tag.hasUUID(NBT_UNIT_UUID) ? tag.getUUID(NBT_UNIT_UUID) : null;
    }

    public static String getTunedLabel(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return tag != null ? tag.getString(NBT_UNIT_LABEL) : "";
    }

    public static int getSalvoCount(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return tag != null && tag.contains(NBT_SALVO_COUNT) ? Math.max(0, tag.getInt(NBT_SALVO_COUNT)) : 0;
    }

    public static void setSalvoCount(ItemStack stack, int count) {
        int clamped = Math.max(0, Math.min(999, count));
        stack.getOrCreateTag().putInt(NBT_SALVO_COUNT, clamped);
    }

    public static int getShellMode(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        int v = tag != null ? tag.getInt(NBT_SHELL_MODE) : SHELL_AUTO;
        return Math.max(SHELL_AUTO, Math.min(SHELL_WP, v));
    }

    public static void setShellMode(ItemStack stack, int mode) {
        stack.getOrCreateTag().putInt(NBT_SHELL_MODE, Math.max(SHELL_AUTO, Math.min(SHELL_WP, mode)));
    }

    public static int getArcMode(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        int v = tag != null ? tag.getInt(NBT_ARC_MODE) : ARC_HIGH;
        return Math.max(ARC_HIGH, Math.min(ARC_FLAT, v));
    }

    public static void setArcMode(ItemStack stack, int mode) {
        stack.getOrCreateTag().putInt(NBT_ARC_MODE, Math.max(ARC_HIGH, Math.min(ARC_FLAT, mode)));
    }

    public static int getPatternMode(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        int v = tag != null ? tag.getInt(NBT_PATTERN_MODE) : PATTERN_POINT;
        return Math.max(PATTERN_POINT, Math.min(PATTERN_BOX, v));
    }

    public static void setPatternMode(ItemStack stack, int mode) {
        stack.getOrCreateTag().putInt(NBT_PATTERN_MODE, Math.max(PATTERN_POINT, Math.min(PATTERN_BOX, mode)));
    }

    public static int getAirWeaponMode(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        int v = tag != null ? tag.getInt(NBT_AIR_WEAPON_MODE) : AIR_AUTO;
        return Math.max(AIR_AUTO, Math.min(AIR_MISSILE, v));
    }

    public static void setAirWeaponMode(ItemStack stack, int mode) {
        stack.getOrCreateTag().putInt(NBT_AIR_WEAPON_MODE, Math.max(AIR_AUTO, Math.min(AIR_MISSILE, mode)));
    }

    public static String airWeaponLabel(int mode) {
        return switch (mode) {
            case AIR_GUN -> "MG/GUN";
            case AIR_ROCKET -> "ROCKETS";
            case AIR_BOMB -> "BOMB";
            case AIR_MISSILE -> "MISSILE";
            default -> "AUTO";
        };
    }

    public static String shellLabel(int mode) {
        return switch (mode) {
            case SHELL_HE -> "HE";
            case SHELL_AP -> "AP";
            case SHELL_CM -> "CM";
            case SHELL_WP -> "WP";
            default -> "AUTO";
        };
    }

    public static String arcLabel(int mode) {
        return mode == ARC_FLAT ? "FLAT" : "HIGH";
    }

    public static String patternLabel(int mode) {
        return switch (mode) {
            case PATTERN_SPREAD -> "SPREAD";
            case PATTERN_BOX -> "BOX";
            default -> "POINT";
        };
    }

    private static CoordSlot readCoordSlot(@Nullable CompoundTag tag, String prefix) {
        if (tag == null || !tag.getBoolean(prefix + "set")) return CoordSlot.EMPTY;
        return new CoordSlot(true,
                tag.getInt(prefix + "x"),
                tag.getInt(prefix + "y"),
                tag.getInt(prefix + "z"),
                tag.getBoolean(prefix + "ay"));
    }

    private static void writeCoordSlot(ItemStack stack, String prefix, int x, int y, int z, boolean autoY) {
        CompoundTag tag = stack.getOrCreateTag();
        tag.putBoolean(prefix + "set", true);
        tag.putInt(prefix + "x", x);
        tag.putInt(prefix + "y", y);
        tag.putInt(prefix + "z", z);
        tag.putBoolean(prefix + "ay", autoY);
    }

    public static CoordSlot getLastCoord(ItemStack stack) {
        return readCoordSlot(stack.getTag(), NBT_LAST_PREFIX);
    }

    public static void setLastCoord(ItemStack stack, int x, int y, int z, boolean autoY) {
        writeCoordSlot(stack, NBT_LAST_PREFIX, x, y, z, autoY);
    }

    public static CoordSlot getPreset(ItemStack stack, int slot) {
        if (slot < 0 || slot >= PRESET_COUNT) return CoordSlot.EMPTY;
        return readCoordSlot(stack.getTag(), NBT_PRESET_PREFIX + slot + "_");
    }

    public static void setPreset(ItemStack stack, int slot, int x, int y, int z, boolean autoY) {
        if (slot < 0 || slot >= PRESET_COUNT) return;
        writeCoordSlot(stack, NBT_PRESET_PREFIX + slot + "_", x, y, z, autoY);
    }

    public static void clearPreset(ItemStack stack, int slot) {
        if (slot < 0 || slot >= PRESET_COUNT) return;
        CompoundTag tag = stack.getTag();
        if (tag == null) return;
        String prefix = NBT_PRESET_PREFIX + slot + "_";
        tag.remove(prefix + "set");
        tag.remove(prefix + "x");
        tag.remove(prefix + "y");
        tag.remove(prefix + "z");
        tag.remove(prefix + "ay");
    }

    public static CoordSlot[] getAllPresets(ItemStack stack) {
        CoordSlot[] arr = new CoordSlot[PRESET_COUNT];
        for (int i = 0; i < PRESET_COUNT; i++) {
            arr[i] = getPreset(stack, i);
        }
        return arr;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide) {
            return InteractionResultHolder.success(stack);
        }
        if (!(player instanceof ServerPlayer sp)) {
            return InteractionResultHolder.pass(stack);
        }
        if (!SbwCompat.isLoaded()) {
            sp.displayClientMessage(Component.literal("Superb Warfare is not loaded.")
                    .withStyle(ChatFormatting.RED), true);
            return InteractionResultHolder.fail(stack);
        }

        int tunedId = getTunedId(stack);
        java.util.UUID tunedUuid = getTunedUuid(stack);
        List<UUID> tunedUuids = getTunedUuids(stack);
        int salvoCount = getSalvoCount(stack);
        int shellMode = getShellMode(stack);
        int arcMode = getArcMode(stack);
        int patternMode = getPatternMode(stack);
        int airWeaponMode = getAirWeaponMode(stack);
        if (sp.isShiftKeyDown() || (tunedId == -1 && tunedUuid == null && tunedUuids.isEmpty())) {
            List<PacketOpenArtilleryRadio.BatteryEntry> batteries = SbwCompat.collectArtilleryBatteries(sp);
            List<PacketOpenArtilleryRadio.TargetEntry> targets = SbwCompat.collectRadioTargets(sp);
            SemcsNetwork.CHANNEL.send(
                    PacketDistributor.PLAYER.with(() -> sp),
                    new PacketOpenArtilleryRadio(batteries, targets, tunedId, tunedUuid, tunedUuids, salvoCount,
                            shellMode, arcMode, patternMode, airWeaponMode, getLastCoord(stack), getAllPresets(stack)));
            return InteractionResultHolder.consume(stack);
        }

        CrosshairHit hit = raycastCrosshair(sp, TARGET_RANGE);
        if (hit == null) {
            sp.displayClientMessage(Component.literal("No valid target under crosshair (max 1200m).")
                    .withStyle(ChatFormatting.YELLOW), true);
            return InteractionResultHolder.fail(stack);
        }

        Vec3 hitPos = hit.pos();
        if (level instanceof ServerLevel sl) {
            sl.sendParticles(SMOKE_MARKER,
                    hitPos.x, hitPos.y + 1.0D, hitPos.z,
                    10, 0.3D, 0.5D, 0.3D, 0.02D);
            sl.playSound(null, sp.blockPosition(), SoundEvents.UI_BUTTON_CLICK.value(),
                    SoundSource.PLAYERS, 0.7F, 1.45F);
        }

        BlockPos targetBlock = BlockPos.containing(hitPos);
        setLastCoord(stack, targetBlock.getX(), targetBlock.getY(), targetBlock.getZ(), false);
        boolean ok = hit.entity() != null
                ? SbwCompat.orderArtilleryRadioFireEntity(sp, tunedId, tunedUuid, tunedUuids,
                        hit.entity().getId(), hit.entity().getUUID(),
                        salvoCount, shellMode, arcMode, patternMode, airWeaponMode)
                : SbwCompat.orderArtilleryRadioFire(sp, tunedId, tunedUuid, tunedUuids, targetBlock,
                        salvoCount, shellMode, arcMode, patternMode, airWeaponMode, false);
        sp.getCooldowns().addCooldown(this, 10);
        return ok ? InteractionResultHolder.consume(stack) : InteractionResultHolder.fail(stack);
    }

    @Override
    public boolean onEntitySwing(ItemStack stack, LivingEntity entity) {
        if (!entity.level().isClientSide() && entity instanceof ServerPlayer sp
                && SbwCompat.isLoaded() && !sp.getCooldowns().isOnCooldown(this)) {
            int tunedId = getTunedId(stack);
            java.util.UUID tunedUuid = getTunedUuid(stack);
            List<UUID> tunedUuids = getTunedUuids(stack);
            if (tunedId != -1 || tunedUuid != null || !tunedUuids.isEmpty()) {
                SbwCompat.cancelArtilleryRadioFire(sp, tunedId, tunedUuid, tunedUuids);
                if (sp.level() instanceof ServerLevel sl) {
                    sl.playSound(null, sp.blockPosition(), SoundEvents.UI_BUTTON_CLICK.value(),
                            SoundSource.PLAYERS, 0.65F, 0.85F);
                }
                sp.getCooldowns().addCooldown(this, 12);
                return true;
            }
        }
        return false;
    }

    private record CrosshairHit(Vec3 pos, @Nullable Entity entity) {}

    @Nullable
    private static CrosshairHit raycastCrosshair(ServerPlayer sp, double range) {
        Vec3 eye = sp.getEyePosition();
        Vec3 look = sp.getViewVector(1.0F);
        Vec3 end = eye.add(look.scale(range));

        BlockHitResult blockHit = sp.level().clip(new ClipContext(
                eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, sp));
        double maxDistSq = blockHit.getType() == HitResult.Type.MISS
                ? range * range
                : blockHit.getLocation().distanceToSqr(eye);
        Vec3 entEnd = blockHit.getType() == HitResult.Type.MISS ? end : blockHit.getLocation();

        AABB searchBox = sp.getBoundingBox().expandTowards(entEnd.subtract(eye)).inflate(2.0D);
        EntityHitResult entHit = ProjectileUtil.getEntityHitResult(
                sp, eye, entEnd, searchBox,
                e -> !e.isSpectator() && e.isPickable() && (e instanceof LivingEntity || SbwCompat.isVehicle(e)),
                maxDistSq);
        if (entHit != null) {
            return new CrosshairHit(entHit.getEntity().getBoundingBox().getCenter(), entHit.getEntity());
        }
        return blockHit.getType() != HitResult.Type.MISS ? new CrosshairHit(blockHit.getLocation(), null) : null;
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tip, TooltipFlag flag) {
        int id = getTunedId(stack);
        java.util.UUID uuid = getTunedUuid(stack);
        List<UUID> multi = getTunedUuids(stack);
        String label = getTunedLabel(stack);
        if (id == -2) {
            tip.add(Component.literal("Tuned: ALL IN RANGE").withStyle(ChatFormatting.GOLD));
        } else if (multi.size() > 1) {
            tip.add(Component.literal("Tuned: " + multi.size() + " batteries").withStyle(ChatFormatting.GOLD));
        } else if (id >= 0 || uuid != null || !multi.isEmpty()) {
            tip.add(Component.literal("Tuned: " + (label.isEmpty() ? ("#" + id) : label))
                    .withStyle(ChatFormatting.GOLD));
        } else {
            tip.add(Component.literal("Untuned — Right-Click to list available artillery")
                    .withStyle(ChatFormatting.GRAY));
        }
        int salvo = getSalvoCount(stack);
        tip.add(Component.literal("Salvo: " + (salvo > 0 ? (salvo + " rds") : "MAX")
                        + " | Shell: " + shellLabel(getShellMode(stack))
                        + " | Arc: " + arcLabel(getArcMode(stack))
                        + " | Air: " + airWeaponLabel(getAirWeaponMode(stack)))
                .withStyle(ChatFormatting.YELLOW));
        tip.add(Component.literal("Right-Click: Call Fire Mission at crosshair").withStyle(ChatFormatting.AQUA));
        tip.add(Component.literal("Left-Click: Cancel active Fire Mission").withStyle(ChatFormatting.YELLOW));
        tip.add(Component.literal("Sneak + Right-Click: Switch Artillery Battery").withStyle(ChatFormatting.DARK_GRAY));
    }
}
