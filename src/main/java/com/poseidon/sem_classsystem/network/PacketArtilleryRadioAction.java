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

import java.util.function.Supplier;

// Client -> Server selection, options, preset save, cancel, or XYZ fire command from ArtilleryRadioScreen.
public class PacketArtilleryRadioAction {

    public static final int MODE_SELECT = 0;
    public static final int MODE_CANCEL = 1;
    public static final int MODE_SET_SALVO = 2;
    public static final int MODE_FIRE_POS = 3;
    public static final int MODE_SET_OPTIONS = 4;
    public static final int MODE_SAVE_PRESET = 5;
    public static final int ALL_IN_RANGE = -2;

    private static final int MAX_COORD = 30_000_000;

    private final int mode;
    private final int selectedUnitId;
    @javax.annotation.Nullable
    private final java.util.UUID selectedUuid;
    private final String label;
    private final int salvoCount;
    private final int shellMode;
    private final int arcMode;
    private final int patternMode;
    private final int presetSlot;
    @javax.annotation.Nullable
    private final BlockPos targetPos;
    private final boolean autoY;

    public PacketArtilleryRadioAction(int mode, int selectedUnitId,
                                      @javax.annotation.Nullable java.util.UUID selectedUuid,
                                      String label, int salvoCount) {
        this(mode, selectedUnitId, selectedUuid, label, salvoCount, 0, 0, 0, -1, null, false);
    }

    public PacketArtilleryRadioAction(int mode, int selectedUnitId,
                                      @javax.annotation.Nullable java.util.UUID selectedUuid,
                                      String label, int salvoCount,
                                      int shellMode, int arcMode, int patternMode, int presetSlot,
                                      @javax.annotation.Nullable BlockPos targetPos,
                                      boolean autoY) {
        this.mode = mode;
        this.selectedUnitId = selectedUnitId;
        this.selectedUuid = selectedUuid;
        this.label = label != null ? label : "";
        this.salvoCount = Math.max(0, Math.min(999, salvoCount));
        this.shellMode = Math.max(0, Math.min(ArtilleryRadioItem.SHELL_WP, shellMode));
        this.arcMode = Math.max(0, Math.min(ArtilleryRadioItem.ARC_FLAT, arcMode));
        this.patternMode = Math.max(0, Math.min(ArtilleryRadioItem.PATTERN_BOX, patternMode));
        this.presetSlot = presetSlot;
        this.targetPos = targetPos;
        this.autoY = autoY;
    }

    public static void encode(PacketArtilleryRadioAction msg, FriendlyByteBuf buf) {
        buf.writeByte(msg.mode);
        buf.writeVarInt(msg.selectedUnitId);
        buf.writeBoolean(msg.selectedUuid != null);
        if (msg.selectedUuid != null) {
            buf.writeUUID(msg.selectedUuid);
        }
        buf.writeUtf(msg.label, 48);
        buf.writeVarInt(msg.salvoCount);
        buf.writeByte(msg.shellMode);
        buf.writeByte(msg.arcMode);
        buf.writeByte(msg.patternMode);
        buf.writeByte(msg.presetSlot);
        buf.writeBoolean(msg.targetPos != null);
        if (msg.targetPos != null) {
            buf.writeInt(msg.targetPos.getX());
            buf.writeInt(msg.targetPos.getY());
            buf.writeInt(msg.targetPos.getZ());
            buf.writeBoolean(msg.autoY);
        }
    }

    public static PacketArtilleryRadioAction decode(FriendlyByteBuf buf) {
        int mode = buf.readByte();
        int id = buf.readVarInt();
        java.util.UUID uuid = buf.readBoolean() ? buf.readUUID() : null;
        String lbl = buf.readUtf(48);
        int salvo = buf.readVarInt();
        int shell = buf.readByte();
        int arc = buf.readByte();
        int pat = buf.readByte();
        int slot = buf.readByte();
        BlockPos pos = null;
        boolean autoY = false;
        if (buf.readBoolean()) {
            int x = Math.max(-MAX_COORD, Math.min(MAX_COORD, buf.readInt()));
            int y = Math.max(-64, Math.min(320, buf.readInt()));
            int z = Math.max(-MAX_COORD, Math.min(MAX_COORD, buf.readInt()));
            autoY = buf.readBoolean();
            pos = new BlockPos(x, y, z);
        }
        return new PacketArtilleryRadioAction(mode, id, uuid, lbl, salvo, shell, arc, pat, slot, pos, autoY);
    }

    public static void handle(PacketArtilleryRadioAction msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer sp = ctx.get().getSender();
            if (sp == null) return;
            ItemStack held = findHeldRadio(sp);
            if (msg.mode == MODE_SELECT && !held.isEmpty()) {
                ArtilleryRadioItem.setTuned(held, msg.selectedUnitId, msg.selectedUuid, msg.label);
                ArtilleryRadioItem.setSalvoCount(held, msg.salvoCount);
                ArtilleryRadioItem.setShellMode(held, msg.shellMode);
                ArtilleryRadioItem.setArcMode(held, msg.arcMode);
                ArtilleryRadioItem.setPatternMode(held, msg.patternMode);
                String name = msg.selectedUnitId == ALL_IN_RANGE ? "ALL IN RANGE" : msg.label;
                String salvoStr = msg.salvoCount > 0 ? (msg.salvoCount + " rds") : "MAX";
                sp.displayClientMessage(
                        Component.literal("Radio tuned: " + name + " [" + salvoStr + " | "
                                        + ArtilleryRadioItem.shellLabel(msg.shellMode) + " | "
                                        + ArtilleryRadioItem.arcLabel(msg.arcMode) + "]")
                                .withStyle(ChatFormatting.GREEN),
                        true);
            } else if (msg.mode == MODE_SET_SALVO && !held.isEmpty()) {
                ArtilleryRadioItem.setSalvoCount(held, msg.salvoCount);
            } else if (msg.mode == MODE_SET_OPTIONS && !held.isEmpty()) {
                ArtilleryRadioItem.setSalvoCount(held, msg.salvoCount);
                ArtilleryRadioItem.setShellMode(held, msg.shellMode);
                ArtilleryRadioItem.setArcMode(held, msg.arcMode);
                ArtilleryRadioItem.setPatternMode(held, msg.patternMode);
            } else if (msg.mode == MODE_SAVE_PRESET && !held.isEmpty() && msg.targetPos != null) {
                if (msg.presetSlot >= 0 && msg.presetSlot < ArtilleryRadioItem.PRESET_COUNT) {
                    ArtilleryRadioItem.setPreset(held, msg.presetSlot,
                            msg.targetPos.getX(), msg.targetPos.getY(), msg.targetPos.getZ(), msg.autoY);
                }
            } else if (msg.mode == MODE_FIRE_POS && msg.targetPos != null) {
                int tx = msg.targetPos.getX();
                int ty = msg.targetPos.getY();
                int tz = msg.targetPos.getZ();
                boolean stillAutoY = msg.autoY;
                if (!held.isEmpty()) {
                    ArtilleryRadioItem.setSalvoCount(held, msg.salvoCount);
                    ArtilleryRadioItem.setShellMode(held, msg.shellMode);
                    ArtilleryRadioItem.setArcMode(held, msg.arcMode);
                    ArtilleryRadioItem.setPatternMode(held, msg.patternMode);
                    ArtilleryRadioItem.setLastCoord(held, tx, ty, tz, msg.autoY);
                }
                if (stillAutoY && sp.level() instanceof ServerLevel sl) {
                    if (sl.hasChunkAt(new BlockPos(tx, 0, tz))) {
                        ty = sl.getHeight(Heightmap.Types.MOTION_BLOCKING, tx, tz);
                        stillAutoY = false;
                    } else {
                        ty = sp.blockPosition().getY();
                    }
                }
                int targetId = (msg.selectedUnitId == -1 && msg.selectedUuid == null)
                        ? ALL_IN_RANGE
                        : msg.selectedUnitId;
                SbwCompat.orderArtilleryRadioFire(sp, targetId, msg.selectedUuid, new BlockPos(tx, ty, tz),
                        msg.salvoCount, msg.shellMode, msg.arcMode, msg.patternMode, stillAutoY);
                if (sp.level() instanceof ServerLevel sl) {
                    sl.playSound(null, sp.blockPosition(), SoundEvents.UI_BUTTON_CLICK.value(),
                            SoundSource.PLAYERS, 0.7F, 1.45F);
                }
            } else if (msg.mode == MODE_CANCEL) {
                SbwCompat.cancelArtilleryRadioFire(sp, msg.selectedUnitId, msg.selectedUuid);
            }
        });
        ctx.get().setPacketHandled(true);
    }

    private static ItemStack findHeldRadio(ServerPlayer sp) {
        ItemStack main = sp.getItemInHand(InteractionHand.MAIN_HAND);
        if (main.getItem() instanceof ArtilleryRadioItem) return main;
        ItemStack off = sp.getItemInHand(InteractionHand.OFF_HAND);
        if (off.getItem() instanceof ArtilleryRadioItem) return off;
        return ItemStack.EMPTY;
    }
}
