package com.poseidon.sem_classsystem.network;

import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.poseidon.sem_classsystem.item.ArtilleryRadioItem;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.network.NetworkEvent;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

// Client -> Server selection (single, multi, or all), options, preset save, cancel,
// XYZ coordinate fire, or specific entity/vehicle target-lock command from ArtilleryRadioScreen.
public class PacketArtilleryRadioAction {

    public static final int MODE_SELECT = 0;
    public static final int MODE_CANCEL = 1;
    public static final int MODE_FIRE_POS = 3;
    public static final int MODE_SET_OPTIONS = 4;
    public static final int MODE_SAVE_PRESET = 5;
    public static final int MODE_CLEAR_PRESET = 6;
    public static final int MODE_FIRE_ENTITY = 7;
    public static final int MODE_SAVE_EMPTY_PRESET = 8;
    public static final int ALL_IN_RANGE = -2;

    private static final int MAX_COORD = 30_000_000;
    private static final int MAX_SELECTED = 128;

    private final int mode;
    private final int selectedUnitId;
    @Nullable
    private final UUID selectedUuid;
    private final List<UUID> selectedUuids;
    private final String label;
    private final int salvoCount;
    private final int shellMode;
    private final int arcMode;
    private final int patternMode;
    private final int airWeaponMode;
    private final int presetSlot;
    @Nullable
    private final BlockPos targetPos;
    private final boolean autoY;
    private final int lockTargetId;
    @Nullable
    private final UUID lockTargetUuid;

    public PacketArtilleryRadioAction(int mode, int selectedUnitId,
                                      @Nullable UUID selectedUuid,
                                      List<UUID> selectedUuids,
                                      String label, int salvoCount) {
        this(mode, selectedUnitId, selectedUuid, selectedUuids, label, salvoCount,
                0, 0, 0, 0, -1, null, false, -1, null);
    }

    public PacketArtilleryRadioAction(int mode, int selectedUnitId,
                                      @Nullable UUID selectedUuid,
                                      List<UUID> selectedUuids,
                                      String label, int salvoCount,
                                      int shellMode, int arcMode, int patternMode, int airWeaponMode,
                                      int presetSlot, @Nullable BlockPos targetPos, boolean autoY,
                                      int lockTargetId, @Nullable UUID lockTargetUuid) {
        this.mode = mode;
        this.selectedUnitId = selectedUnitId;
        this.selectedUuid = selectedUuid;
        this.selectedUuids = selectedUuids != null ? List.copyOf(selectedUuids) : List.of();
        this.label = label != null ? label : "";
        this.salvoCount = Math.max(0, Math.min(999, salvoCount));
        this.shellMode = Math.max(0, Math.min(ArtilleryRadioItem.SHELL_WP, shellMode));
        this.arcMode = Math.max(0, Math.min(ArtilleryRadioItem.ARC_FLAT, arcMode));
        this.patternMode = Math.max(0, Math.min(ArtilleryRadioItem.PATTERN_BOX, patternMode));
        this.airWeaponMode = Math.max(0, Math.min(ArtilleryRadioItem.AIR_MISSILE, airWeaponMode));
        this.presetSlot = presetSlot;
        this.targetPos = targetPos;
        this.autoY = autoY;
        this.lockTargetId = lockTargetId;
        this.lockTargetUuid = lockTargetUuid;
    }

    public static void encode(PacketArtilleryRadioAction msg, FriendlyByteBuf buf) {
        buf.writeByte(msg.mode);
        buf.writeVarInt(msg.selectedUnitId);
        buf.writeBoolean(msg.selectedUuid != null);
        if (msg.selectedUuid != null) {
            buf.writeUUID(msg.selectedUuid);
        }
        int sCount = Math.min(msg.selectedUuids.size(), MAX_SELECTED);
        buf.writeVarInt(sCount);
        for (int i = 0; i < sCount; i++) {
            buf.writeUUID(msg.selectedUuids.get(i));
        }
        buf.writeUtf(msg.label, 48);
        buf.writeVarInt(msg.salvoCount);
        buf.writeByte(msg.shellMode);
        buf.writeByte(msg.arcMode);
        buf.writeByte(msg.patternMode);
        buf.writeByte(msg.airWeaponMode);
        buf.writeByte(msg.presetSlot);
        buf.writeBoolean(msg.targetPos != null);
        if (msg.targetPos != null) {
            buf.writeInt(msg.targetPos.getX());
            buf.writeInt(msg.targetPos.getY());
            buf.writeInt(msg.targetPos.getZ());
            buf.writeBoolean(msg.autoY);
        }
        buf.writeVarInt(msg.lockTargetId);
        buf.writeBoolean(msg.lockTargetUuid != null);
        if (msg.lockTargetUuid != null) {
            buf.writeUUID(msg.lockTargetUuid);
        }
    }

    public static PacketArtilleryRadioAction decode(FriendlyByteBuf buf) {
        int mode = buf.readByte();
        int id = buf.readVarInt();
        UUID uuid = buf.readBoolean() ? buf.readUUID() : null;
        int sCount = buf.readVarInt();
        if (sCount < 0 || sCount > MAX_SELECTED) {
            throw new io.netty.handler.codec.DecoderException("radio selected count " + sCount);
        }
        List<UUID> selUuids = new ArrayList<>(sCount);
        for (int i = 0; i < sCount; i++) {
            selUuids.add(buf.readUUID());
        }
        String lbl = buf.readUtf(48);
        int salvo = buf.readVarInt();
        int shell = buf.readByte();
        int arc = buf.readByte();
        int pat = buf.readByte();
        int airWpn = buf.readByte();
        int slot = buf.readByte();
        BlockPos pos = null;
        boolean autoY = false;
        if (buf.readBoolean()) {
            int x = Math.max(-MAX_COORD, Math.min(MAX_COORD, buf.readInt()));
            int y = Math.max(-2048, Math.min(2048, buf.readInt()));
            int z = Math.max(-MAX_COORD, Math.min(MAX_COORD, buf.readInt()));
            autoY = buf.readBoolean();
            pos = new BlockPos(x, y, z);
        }
        int lockId = buf.readVarInt();
        UUID lockUuid = buf.readBoolean() ? buf.readUUID() : null;
        return new PacketArtilleryRadioAction(mode, id, uuid, selUuids, lbl, salvo,
                shell, arc, pat, airWpn, slot, pos, autoY, lockId, lockUuid);
    }

    public static void handle(PacketArtilleryRadioAction msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer sp = ctx.get().getSender();
            if (sp == null) return;
            if (msg.mode == MODE_SAVE_EMPTY_PRESET && msg.targetPos != null) {
                RadioTargetSlot target = findRadioForSavePreset(sp, msg.presetSlot);
                if (target == null) {
                    sp.displayClientMessage(
                            Component.literal("All Radio coord slots are full — clear one in Radio first.")
                                    .withStyle(ChatFormatting.YELLOW),
                            true);
                    return;
                }
                int tx = msg.targetPos.getX();
                int clampedY = Math.max(sp.level().getMinBuildHeight(),
                        Math.min(sp.level().getMaxBuildHeight() - 1, msg.targetPos.getY()));
                int tz = msg.targetPos.getZ();
                ArtilleryRadioItem.setPreset(target.stack(), target.slot(), tx, clampedY, tz, msg.autoY);
                sp.inventoryMenu.broadcastChanges();
                if (sp.level() instanceof ServerLevel sl) {
                    sl.playSound(null, sp.blockPosition(), SoundEvents.UI_BUTTON_CLICK.value(),
                            SoundSource.PLAYERS, 0.7F, 1.35F);
                }
                String coords = msg.autoY ? (tx + ", " + tz) : (tx + ", " + clampedY + ", " + tz);
                sp.displayClientMessage(
                        Component.literal("Copied [" + coords + "] -> Radio P" + (target.slot() + 1))
                                .withStyle(ChatFormatting.GREEN),
                        true);
                return;
            }
            ItemStack held = findHeldRadio(sp);
            if (held.isEmpty()) return;
            if (msg.mode == MODE_SELECT) {
                if (msg.selectedUuids.size() > 1) {
                    ArtilleryRadioItem.setTunedMulti(held, msg.selectedUuids, msg.label);
                } else if (msg.selectedUuids.size() == 1) {
                    ArtilleryRadioItem.setTuned(held, msg.selectedUnitId, msg.selectedUuids.get(0), msg.label);
                } else {
                    ArtilleryRadioItem.setTuned(held, msg.selectedUnitId, msg.selectedUuid, msg.label);
                }
                ArtilleryRadioItem.setSalvoCount(held, msg.salvoCount);
                ArtilleryRadioItem.setShellMode(held, msg.shellMode);
                ArtilleryRadioItem.setArcMode(held, msg.arcMode);
                ArtilleryRadioItem.setPatternMode(held, msg.patternMode);
                ArtilleryRadioItem.setAirWeaponMode(held, msg.airWeaponMode);
                String name = msg.selectedUuids.size() > 1
                        ? (msg.selectedUuids.size() + " batteries")
                        : (msg.selectedUnitId == ALL_IN_RANGE && msg.selectedUuids.isEmpty() ? "ALL IN RANGE" : msg.label);
                String salvoStr = msg.salvoCount > 0 ? (msg.salvoCount + " rds") : "MAX";
                sp.displayClientMessage(
                        Component.literal("Radio tuned: " + name + " [" + salvoStr + "]")
                                .withStyle(ChatFormatting.GREEN),
                        true);
            } else if (msg.mode == MODE_SET_OPTIONS) {
                ArtilleryRadioItem.setSalvoCount(held, msg.salvoCount);
                ArtilleryRadioItem.setShellMode(held, msg.shellMode);
                ArtilleryRadioItem.setArcMode(held, msg.arcMode);
                ArtilleryRadioItem.setPatternMode(held, msg.patternMode);
                ArtilleryRadioItem.setAirWeaponMode(held, msg.airWeaponMode);
            } else if (msg.mode == MODE_SAVE_PRESET && msg.targetPos != null) {
                if (msg.presetSlot >= 0 && msg.presetSlot < ArtilleryRadioItem.PRESET_COUNT) {
                    int clampedY = Math.max(sp.level().getMinBuildHeight(),
                            Math.min(sp.level().getMaxBuildHeight() - 1, msg.targetPos.getY()));
                    ArtilleryRadioItem.setPreset(held, msg.presetSlot,
                            msg.targetPos.getX(), clampedY, msg.targetPos.getZ(), msg.autoY);
                }
            } else if (msg.mode == MODE_CLEAR_PRESET) {
                if (msg.presetSlot >= 0 && msg.presetSlot < ArtilleryRadioItem.PRESET_COUNT) {
                    ArtilleryRadioItem.clearPreset(held, msg.presetSlot);
                }
            } else if (msg.mode == MODE_FIRE_POS && msg.targetPos != null) {
                if (sp.getCooldowns().isOnCooldown(held.getItem())) return;
                int tx = msg.targetPos.getX();
                int ty = Math.max(sp.level().getMinBuildHeight(),
                        Math.min(sp.level().getMaxBuildHeight() - 1, msg.targetPos.getY()));
                int tz = msg.targetPos.getZ();
                boolean stillAutoY = msg.autoY;
                ArtilleryRadioItem.setSalvoCount(held, msg.salvoCount);
                ArtilleryRadioItem.setShellMode(held, msg.shellMode);
                ArtilleryRadioItem.setArcMode(held, msg.arcMode);
                ArtilleryRadioItem.setPatternMode(held, msg.patternMode);
                ArtilleryRadioItem.setAirWeaponMode(held, msg.airWeaponMode);
                ArtilleryRadioItem.setLastCoord(held, tx, ty, tz, msg.autoY);
                if (stillAutoY && sp.level() instanceof ServerLevel sl) {
                    if (sl.hasChunkAt(new BlockPos(tx, 0, tz))) {
                        ty = sl.getHeight(Heightmap.Types.MOTION_BLOCKING, tx, tz);
                        stillAutoY = false;
                    } else {
                        ty = sp.blockPosition().getY();
                    }
                }
                int targetId = (msg.selectedUnitId == -1 && msg.selectedUuid == null && msg.selectedUuids.isEmpty())
                        ? ALL_IN_RANGE
                        : msg.selectedUnitId;
                SbwCompat.orderArtilleryRadioFire(sp, targetId, msg.selectedUuid, msg.selectedUuids,
                        new BlockPos(tx, ty, tz),
                        msg.salvoCount, msg.shellMode, msg.arcMode, msg.patternMode, msg.airWeaponMode, stillAutoY);
                sp.getCooldowns().addCooldown(held.getItem(), 10);
                if (sp.level() instanceof ServerLevel sl) {
                    sl.playSound(null, sp.blockPosition(), SoundEvents.UI_BUTTON_CLICK.value(),
                            SoundSource.PLAYERS, 0.7F, 1.45F);
                }
            } else if (msg.mode == MODE_FIRE_ENTITY && (msg.lockTargetId >= 0 || msg.lockTargetUuid != null)) {
                if (sp.getCooldowns().isOnCooldown(held.getItem())) return;
                ArtilleryRadioItem.setSalvoCount(held, msg.salvoCount);
                ArtilleryRadioItem.setShellMode(held, msg.shellMode);
                ArtilleryRadioItem.setArcMode(held, msg.arcMode);
                ArtilleryRadioItem.setPatternMode(held, msg.patternMode);
                ArtilleryRadioItem.setAirWeaponMode(held, msg.airWeaponMode);
                int targetId = (msg.selectedUnitId == -1 && msg.selectedUuid == null && msg.selectedUuids.isEmpty())
                        ? ALL_IN_RANGE
                        : msg.selectedUnitId;
                SbwCompat.orderArtilleryRadioFireEntity(sp, targetId, msg.selectedUuid, msg.selectedUuids,
                        msg.lockTargetId, msg.lockTargetUuid,
                        msg.salvoCount, msg.shellMode, msg.arcMode, msg.patternMode, msg.airWeaponMode);
                sp.getCooldowns().addCooldown(held.getItem(), 10);
                if (sp.level() instanceof ServerLevel sl) {
                    sl.playSound(null, sp.blockPosition(), SoundEvents.UI_BUTTON_CLICK.value(),
                            SoundSource.PLAYERS, 0.7F, 1.45F);
                }
            } else if (msg.mode == MODE_CANCEL) {
                SbwCompat.cancelArtilleryRadioFire(sp, msg.selectedUnitId, msg.selectedUuid, msg.selectedUuids);
            }
        });
        ctx.get().setPacketHandled(true);
    }

    private record RadioTargetSlot(ItemStack stack, int slot) {}

    @Nullable
    private static RadioTargetSlot findRadioForSavePreset(ServerPlayer sp, int preferredSlot) {
        RadioTargetSlot found = checkEmptySlot(sp.getItemInHand(InteractionHand.MAIN_HAND), preferredSlot);
        if (found != null) return found;
        found = checkEmptySlot(sp.getItemInHand(InteractionHand.OFF_HAND), preferredSlot);
        if (found != null) return found;
        for (ItemStack stack : sp.getInventory().items) {
            found = checkEmptySlot(stack, preferredSlot);
            if (found != null) return found;
        }
        return null;
    }

    @Nullable
    private static RadioTargetSlot checkEmptySlot(ItemStack stack, int preferredSlot) {
        if (stack.isEmpty() || !(stack.getItem() instanceof ArtilleryRadioItem)) return null;
        if (preferredSlot >= 0 && preferredSlot < ArtilleryRadioItem.PRESET_COUNT
                && !ArtilleryRadioItem.getPreset(stack, preferredSlot).set()) {
            return new RadioTargetSlot(stack, preferredSlot);
        }
        for (int i = 0; i < ArtilleryRadioItem.PRESET_COUNT; i++) {
            if (!ArtilleryRadioItem.getPreset(stack, i).set()) {
                return new RadioTargetSlot(stack, i);
            }
        }
        return null;
    }

    private static ItemStack findHeldRadio(ServerPlayer sp) {
        ItemStack main = sp.getItemInHand(InteractionHand.MAIN_HAND);
        if (main.getItem() instanceof ArtilleryRadioItem) return main;
        ItemStack off = sp.getItemInHand(InteractionHand.OFF_HAND);
        if (off.getItem() instanceof ArtilleryRadioItem) return off;
        return ItemStack.EMPTY;
    }
}
