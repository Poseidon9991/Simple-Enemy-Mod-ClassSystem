package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.CustomData;
import com.atsuishio.superbwarfare.data.drone_attachment.DroneAttachmentData;
import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.init.ModEntities;
import com.atsuishio.superbwarfare.init.ModItems;
import com.atsuishio.superbwarfare.tools.CustomExplosion;
import com.atsuishio.superbwarfare.tools.EntityFindUtil;
import com.atsuishio.superbwarfare.tools.ParticleTool;
import com.atsuishio.superbwarfare.tools.TagDataParser;
import com.google.gson.JsonObject;
import com.poseidon.sem_classsystem.block.VehicleDepotBlockEntity;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import com.poseidon.sem_classsystem.world.PlayerChunkClaims;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

// Persistent drone pilot claims (unit <-> DroneEntity UUIDs), inventory/crate drone
// deployment and munition mounting, AI munition drops, kamikaze detonation, and recon spotting.
public final class DroneSupport {

    private static final String NBT_DRONE_UUID = "semcs_drone_uuid";
    private static final String NBT_DRONE_POS = "semcs_drone_pos";
    private static final String NBT_MISSION_X = "semcs_drone_mx";
    private static final String NBT_MISSION_Y = "semcs_drone_my";
    private static final String NBT_MISSION_Z = "semcs_drone_mz";
    private static final String NBT_MISSION_UNTIL = "semcs_drone_m_until";
    private static final String NBT_SPOT_ID = "semcs_drone_spot_id";
    private static final String NBT_SPOT_UUID = "semcs_drone_spot_uuid";
    private static final String NBT_SPOT_UNTIL = "semcs_drone_spot_until";
    private static final String NBT_AI_PILOT = "semcs_ai_pilot";

    private DroneSupport() {}

    private static volatile boolean droneFieldsResolved = false;
    private static volatile Method mDroneGetFire;
    private static volatile Method mDroneSetFire;
    private static volatile Field fDroneFire;
    private static volatile Method mDroneGetCurrentItem;
    private static volatile Method mDroneSetCurrentItem;
    private static volatile Field fDroneCurrentItem;

    private static void resolveDroneFieldApi() {
        if (droneFieldsResolved) return;
        synchronized (DroneSupport.class) {
            if (droneFieldsResolved) return;
            try {
                mDroneGetFire = DroneEntity.class.getMethod("getFire");
                mDroneSetFire = DroneEntity.class.getMethod("setFire", boolean.class);
            } catch (NoSuchMethodException ignored) {
                try {
                    fDroneFire = DroneEntity.class.getField("fire");
                } catch (NoSuchFieldException ignored2) {
                }
            }
            try {
                mDroneGetCurrentItem = DroneEntity.class.getMethod("getCurrentItem");
                mDroneSetCurrentItem = DroneEntity.class.getMethod("setCurrentItem", ItemStack.class);
            } catch (NoSuchMethodException ignored) {
                try {
                    fDroneCurrentItem = DroneEntity.class.getField("currentItem");
                } catch (NoSuchFieldException ignored2) {
                }
            }
            droneFieldsResolved = true;
        }
    }

    public static boolean isDroneFire(DroneEntity drone) {
        resolveDroneFieldApi();
        try {
            if (mDroneGetFire != null) return Boolean.TRUE.equals(mDroneGetFire.invoke(drone));
            if (fDroneFire != null) return fDroneFire.getBoolean(drone);
        } catch (ReflectiveOperationException ignored) {
        }
        return false;
    }

    public static void setDroneFire(DroneEntity drone, boolean fire) {
        resolveDroneFieldApi();
        try {
            if (mDroneSetFire != null) {
                mDroneSetFire.invoke(drone, fire);
            } else if (fDroneFire != null) {
                fDroneFire.setBoolean(drone, fire);
            }
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private static ItemStack getDroneCurrentItem(DroneEntity drone) {
        resolveDroneFieldApi();
        try {
            Object val = null;
            if (mDroneGetCurrentItem != null) {
                val = mDroneGetCurrentItem.invoke(drone);
            } else if (fDroneCurrentItem != null) {
                val = fDroneCurrentItem.get(drone);
            }
            return val instanceof ItemStack stack ? stack : ItemStack.EMPTY;
        } catch (ReflectiveOperationException ignored) {
            return ItemStack.EMPTY;
        }
    }

    private static void setDroneCurrentItem(DroneEntity drone, ItemStack stack) {
        resolveDroneFieldApi();
        try {
            if (mDroneSetCurrentItem != null) {
                mDroneSetCurrentItem.invoke(drone, stack);
            } else if (fDroneCurrentItem != null) {
                fDroneCurrentItem.set(drone, stack);
            }
        } catch (ReflectiveOperationException ignored) {
        }
    }

    public static void zeroDroneInputs(DroneEntity drone) {
        drone.setForwardInputDown(false);
        drone.setBackInputDown(false);
        drone.setLeftInputDown(false);
        drone.setRightInputDown(false);
        drone.setUpInputDown(false);
        drone.setDownInputDown(false);
        setDroneFire(drone, false);
    }

    public static boolean hasClaim(Mob mob) {
        return UnitCrewAdapter.data(mob).hasUUID(NBT_DRONE_UUID);
    }

    @Nullable
    public static UUID getClaimUuid(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.hasUUID(NBT_DRONE_UUID) ? tag.getUUID(NBT_DRONE_UUID) : null;
    }

    @Nullable
    public static BlockPos getClaimPos(Mob mob) {
        CompoundTag tag = UnitCrewAdapter.data(mob);
        return tag.contains(NBT_DRONE_POS) ? BlockPos.of(tag.getLong(NBT_DRONE_POS)) : null;
    }

    public static void claim(Mob pilot, DroneEntity drone) {
        UUID prev = getClaimUuid(pilot);
        if (prev != null && !prev.equals(drone.getUUID())) {
            releaseClaim(pilot);
        }
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.putUUID(NBT_DRONE_UUID, drone.getUUID());
        tag.putLong(NBT_DRONE_POS, drone.blockPosition().asLong());
        drone.getPersistentData().putUUID(NBT_AI_PILOT, pilot.getUUID());
        drone.getEntityData().set(DroneEntity.LINKED, true);
    }

    public static void updateClaimPos(Mob pilot, DroneEntity drone) {
        UnitCrewAdapter.data(pilot).putLong(NBT_DRONE_POS, drone.blockPosition().asLong());
    }

    public static void releaseClaim(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        UUID droneId = tag.hasUUID(NBT_DRONE_UUID) ? tag.getUUID(NBT_DRONE_UUID) : null;
        tag.remove(NBT_DRONE_UUID);
        tag.remove(NBT_DRONE_POS);
        clearMission(pilot);
        clearSpottedTarget(pilot);

        if (droneId != null && pilot.level() instanceof ServerLevel sl
                && sl.getEntity(droneId) instanceof DroneEntity drone) {
            zeroDroneInputs(drone);
            if (drone.getPersistentData().hasUUID(NBT_AI_PILOT)
                    && pilot.getUUID().equals(drone.getPersistentData().getUUID(NBT_AI_PILOT))) {
                drone.getPersistentData().remove(NBT_AI_PILOT);
                String ctrl = drone.getEntityData().get(DroneEntity.CONTROLLER);
                if (ctrl == null || ctrl.isEmpty() || "undefined".equals(ctrl) || "none".equals(ctrl)) {
                    drone.getEntityData().set(DroneEntity.LINKED, false);
                }
            }
        }
    }

    public static void setMission(Mob pilot, Vec3 pos, long untilGameTime) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.putDouble(NBT_MISSION_X, pos.x);
        tag.putDouble(NBT_MISSION_Y, pos.y);
        tag.putDouble(NBT_MISSION_Z, pos.z);
        tag.putLong(NBT_MISSION_UNTIL, untilGameTime);
    }

    public static void clearMission(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.remove(NBT_MISSION_X);
        tag.remove(NBT_MISSION_Y);
        tag.remove(NBT_MISSION_Z);
        tag.remove(NBT_MISSION_UNTIL);
    }

    @Nullable
    public static Vec3 getActiveMission(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        if (!tag.contains(NBT_MISSION_UNTIL)) return null;
        if (pilot.level().getGameTime() > tag.getLong(NBT_MISSION_UNTIL)) {
            clearMission(pilot);
            return null;
        }
        return new Vec3(tag.getDouble(NBT_MISSION_X), tag.getDouble(NBT_MISSION_Y), tag.getDouble(NBT_MISSION_Z));
    }

    public static void setSpottedTarget(Mob pilot, @Nullable LivingEntity target, long untilGameTime) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        if (target == null) {
            clearSpottedTarget(pilot);
            return;
        }
        tag.putInt(NBT_SPOT_ID, target.getId());
        tag.putUUID(NBT_SPOT_UUID, target.getUUID());
        tag.putLong(NBT_SPOT_UNTIL, untilGameTime);
    }

    public static void clearSpottedTarget(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        tag.remove(NBT_SPOT_ID);
        tag.remove(NBT_SPOT_UUID);
        tag.remove(NBT_SPOT_UNTIL);
    }

    @Nullable
    public static LivingEntity getSpottedTarget(Mob pilot) {
        CompoundTag tag = UnitCrewAdapter.data(pilot);
        if (!tag.contains(NBT_SPOT_ID)) return null;
        if (pilot.level().getGameTime() > tag.getLong(NBT_SPOT_UNTIL)) {
            clearSpottedTarget(pilot);
            return null;
        }
        Entity e = null;
        if (pilot.level() instanceof ServerLevel sl && tag.hasUUID(NBT_SPOT_UUID)) {
            e = sl.getEntity(tag.getUUID(NBT_SPOT_UUID));
        }
        if (e == null) {
            e = pilot.level().getEntity(tag.getInt(NBT_SPOT_ID));
            if (e != null && tag.hasUUID(NBT_SPOT_UUID) && !tag.getUUID(NBT_SPOT_UUID).equals(e.getUUID())) {
                clearSpottedTarget(pilot);
                return null;
            }
        }
        return e instanceof LivingEntity le && le.isAlive() ? le : null;
    }

    @Nullable
    public static Mob getAiPilot(DroneEntity drone) {
        if (!(drone.level() instanceof ServerLevel sl)) return null;
        if (!drone.getPersistentData().hasUUID(NBT_AI_PILOT)) return null;
        UUID id = drone.getPersistentData().getUUID(NBT_AI_PILOT);
        Entity e = sl.getEntity(id);
        return e instanceof Mob m && m.isAlive() && UnitCrewAdapter.isCrewCapable(m) ? m : null;
    }

    @Nullable
    public static DroneEntity resolveClaimedDrone(Mob pilot) {
        UUID id = getClaimUuid(pilot);
        if (id == null) return null;
        if (pilot.level() instanceof ServerLevel sl) {
            Entity e = sl.getEntity(id);
            if (e instanceof DroneEntity d) {
                if (!d.isAlive() || d.isWreck()) {
                    releaseClaim(pilot);
                    return null;
                }
                return d;
            }
            if (e != null && !e.isAlive()) {
                releaseClaim(pilot);
            }
            return null;
        }
        BlockPos pos = getClaimPos(pilot);
        BlockPos center = pos != null ? pos : pilot.blockPosition();
        for (DroneEntity d : pilot.level().getEntitiesOfClass(
                DroneEntity.class, new AABB(center).inflate(24.0D))) {
            if (id.equals(d.getUUID())) {
                return d;
            }
        }
        return null;
    }

    public static boolean isClaimedByOther(DroneEntity drone, @Nullable Mob except) {
        if (EntityFindUtil.findPlayer(drone.level(), drone.getEntityData().get(DroneEntity.CONTROLLER)) != null) {
            return true;
        }
        if (drone.getPersistentData().hasUUID(NBT_AI_PILOT)) {
            UUID holder = drone.getPersistentData().getUUID(NBT_AI_PILOT);
            if (except == null || !holder.equals(except.getUUID())) {
                if (drone.level() instanceof ServerLevel sl) {
                    Entity holderEnt = sl.getEntity(holder);
                    if (holderEnt == null) {
                        // Holder may be in an unloaded chunk; do not steal an active claim.
                        return true;
                    }
                    if (holderEnt instanceof Mob m && m.isAlive()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static boolean hasDroneItem(Mob mob) {
        IItemHandler inv = UnitCrewAdapter.getInventory(mob);
        if (inv == null) return false;
        for (int i = 0; i < inv.getSlots(); i++) {
            if (inv.getStackInSlot(i).is(ModItems.DRONE.get())) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    public static DroneEntity tryDeployFromInventory(Mob pilot) {
        if (!(pilot.level() instanceof ServerLevel sl) || hasClaim(pilot)) return null;
        IItemHandler inv = UnitCrewAdapter.getInventory(pilot);
        if (inv == null) return null;

        int slot = -1;
        for (int i = 0; i < inv.getSlots(); i++) {
            if (inv.getStackInSlot(i).is(ModItems.DRONE.get())) {
                slot = i;
                break;
            }
        }
        if (slot < 0) return null;
        ItemStack extracted = inv.extractItem(slot, 1, false);
        if (extracted.isEmpty()) return null;

        DroneEntity drone = new DroneEntity(ModEntities.DRONE.get(), sl);
        Vec3 launchPos = findClearLaunchPos(pilot, sl);
        drone.moveTo(launchPos.x, launchPos.y, launchPos.z, pilot.getYRot(), 0.0F);
        if (!sl.addFreshEntity(drone)) {
            inv.insertItem(slot, extracted, false);
            return null;
        }
        claim(pilot, drone);
        tryLoadFromSupply(pilot, drone);
        return drone;
    }

    public static Vec3 findClearLaunchPos(Mob pilot, ServerLevel sl) {
        Vec3 fwd = pilot.getLookAngle().multiply(1.0D, 0.0D, 1.0D);
        if (fwd.lengthSqr() < 1.0E-4D) {
            double rad = Math.toRadians(pilot.getYRot());
            fwd = new Vec3(-Math.sin(rad), 0.0D, Math.cos(rad));
        } else {
            fwd = fwd.normalize();
        }
        Vec3[] candidates = new Vec3[]{
                new Vec3(pilot.getX() + fwd.x * 1.1D, pilot.getY() + pilot.getBbHeight() + 0.85D, pilot.getZ() + fwd.z * 1.1D),
                new Vec3(pilot.getX(), pilot.getY() + pilot.getBbHeight() + 0.95D, pilot.getZ()),
                new Vec3(pilot.getX() + fwd.x * 1.5D, pilot.getY() + 1.2D, pilot.getZ() + fwd.z * 1.5D)
        };
        for (Vec3 cand : candidates) {
            BlockPos bp = BlockPos.containing(cand);
            if (sl.getBlockState(bp).getCollisionShape(sl, bp).isEmpty()) {
                return cand;
            }
        }
        return candidates[0];
    }

    public static boolean tryPackUpDrone(Mob pilot, DroneEntity drone) {
        if (!(pilot.level() instanceof ServerLevel sl)) return false;
        if (!drone.isAlive() || drone.isRemoved() || drone.isWreck()) return false;
        if (EntityFindUtil.findPlayer(sl, drone.getEntityData().get(DroneEntity.CONTROLLER)) != null) {
            return false;
        }
        IItemHandler inv = UnitCrewAdapter.getInventory(pilot);
        int left = drone.getAmmo();
        ItemStack curItem = getDroneCurrentItem(drone);
        if (left > 0 && !curItem.isEmpty()) {
            int maxStack = Math.max(1, curItem.getMaxStackSize());
            while (left > 0) {
                int take = Math.min(left, maxStack);
                left -= take;
                ItemStack leftover = curItem.copyWithCount(take);
                ItemStack rem = inv != null ? ItemHandlerHelper.insertItemStacked(inv, leftover, false) : leftover;
                if (!rem.isEmpty()) {
                    sl.addFreshEntity(new ItemEntity(sl, pilot.getX(), pilot.getY() + 0.6D, pilot.getZ(), rem));
                }
            }
        }
        ItemStack droneItem = new ItemStack(ModItems.DRONE.get());
        ItemStack remDrone = inv != null ? ItemHandlerHelper.insertItemStacked(inv, droneItem, false) : droneItem;
        if (!remDrone.isEmpty()) {
            sl.addFreshEntity(new ItemEntity(sl, pilot.getX(), pilot.getY() + 0.6D, pilot.getZ(), remDrone));
        }
        releaseClaim(pilot);
        drone.discard();
        return true;
    }

    public static double getKamikazeBlastRadius(DroneEntity drone) {
        ItemStack curItem = getDroneCurrentItem(drone);
        if (CustomData.DRONE_ATTACHMENT != null && !curItem.isEmpty()) {
            DroneAttachmentData data = CustomData.DRONE_ATTACHMENT.get(itemId(curItem));
            if (data != null && data.explosionRadius > 0.0F) {
                return data.explosionRadius;
            }
        }
        return 10.0D;
    }

    public static boolean hasCompatibleMunitionAvailable(Mob pilot, DroneEntity drone) {
        if (CustomData.DRONE_ATTACHMENT == null) return false;
        DroneAttachmentData existing = CustomData.DRONE_ATTACHMENT.get(itemId(getDroneCurrentItem(drone)));
        if (existing != null && drone.getAmmo() >= existing.count()) {
            return false;
        }
        IItemHandler inv = UnitCrewAdapter.getInventory(pilot);
        if (inv != null && !scanCompatibleSlot(inv, drone, true).isEmpty()) {
            return true;
        }
        if (UnitCrewAdapter.isOwned(pilot) && pilot.level() instanceof ServerLevel sl) {
            UUID actor = UnitCrewAdapter.getOwnerUuid(pilot);
            BlockPos origin = pilot.blockPosition();
            for (BlockPos p : BlockPos.betweenClosed(origin.offset(-3, -1, -3), origin.offset(3, 2, 3))) {
                BlockEntity be = sl.getBlockEntity(p);
                if (!canAccessContainer(sl, p, be, actor)) continue;
                IItemHandler chest = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
                if (chest != null && !scanCompatibleSlot(chest, drone, true).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean tryLoadFromSupply(Mob pilot, DroneEntity drone) {
        if (CustomData.DRONE_ATTACHMENT == null) return false;
        boolean loadedAny = false;
        int maxPasses = 16;
        for (int pass = 0; pass < maxPasses; pass++) {
            DroneAttachmentData existing = CustomData.DRONE_ATTACHMENT.get(itemId(getDroneCurrentItem(drone)));
            if (existing != null && drone.getAmmo() >= existing.count()) {
                break;
            }
            ItemStack next = extractCompatibleMunition(pilot, drone);
            if (next.isEmpty()) break;
            if (!mountOneMunition(pilot, drone, next)) {
                IItemHandler inv = UnitCrewAdapter.getInventory(pilot);
                if (inv == null || !ItemHandlerHelper.insertItemStacked(inv, next, false).isEmpty()) {
                    if (pilot.level() instanceof ServerLevel sl) {
                        sl.addFreshEntity(new ItemEntity(sl, pilot.getX(), pilot.getY() + 0.5D, pilot.getZ(), next));
                    }
                }
                break;
            }
            loadedAny = true;
        }
        return loadedAny;
    }

    private static boolean canAccessContainer(ServerLevel sl, BlockPos p, @Nullable BlockEntity be, @Nullable UUID actor) {
        if (be == null || actor == null) return false;
        if (be instanceof VehicleDepotBlockEntity depot) {
            UUID dOwner = depot.ownerUuid();
            return dOwner == null || DepotSavedData.canAccess(sl, actor, dOwner);
        }
        UUID chunkOwner = PlayerChunkClaims.get(sl.getServer().overworld())
                .ownerOf(sl.dimension().location().toString(), p);
        return chunkOwner == null || DepotSavedData.canAccess(sl, actor, chunkOwner);
    }

    private static ItemStack extractCompatibleMunition(Mob pilot, DroneEntity drone) {
        IItemHandler inv = UnitCrewAdapter.getInventory(pilot);
        if (inv != null) {
            ItemStack found = scanCompatibleSlot(inv, drone, false);
            if (!found.isEmpty()) return found;
        }
        if (!UnitCrewAdapter.isOwned(pilot) || !(pilot.level() instanceof ServerLevel sl)) {
            return ItemStack.EMPTY;
        }
        UUID actor = UnitCrewAdapter.getOwnerUuid(pilot);
        BlockPos origin = pilot.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(origin.offset(-3, -1, -3), origin.offset(3, 2, 3))) {
            BlockEntity be = sl.getBlockEntity(p);
            if (!canAccessContainer(sl, p, be, actor)) continue;
            IItemHandler chest = be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
            if (chest == null) continue;
            ItemStack found = scanCompatibleSlot(chest, drone, false);
            if (!found.isEmpty()) return found;
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack scanCompatibleSlot(IItemHandler handler, DroneEntity drone, boolean simulate) {
        String existingDisplay = drone.getEntityData().get(DroneEntity.DISPLAY_ENTITY);
        int curAmmo = drone.getAmmo();
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack s = handler.getStackInSlot(i);
            if (s.isEmpty()) continue;
            String id = itemId(s);
            if (id.isEmpty() || id.endsWith(":medical_kit") || id.endsWith(":blu_43_mine")) continue;
            DroneAttachmentData data = CustomData.DRONE_ATTACHMENT.get(id);
            if (data == null || curAmmo >= data.count()) continue;
            if (curAmmo == 0 || (existingDisplay.equals(data.displayEntity())
                    && ItemStack.isSameItem(getDroneCurrentItem(drone), s))) {
                return handler.extractItem(i, 1, simulate);
            }
        }
        return ItemStack.EMPTY;
    }

    public static boolean mountOneMunition(Mob pilot, DroneEntity drone, ItemStack single) {
        DroneAttachmentData data = CustomData.DRONE_ATTACHMENT.get(itemId(single));
        if (data == null || drone.getAmmo() >= data.count()) return false;

        if (drone.getAmmo() > 0) {
            if (!ItemStack.isSameItem(single, getDroneCurrentItem(drone))) {
                return false;
            }
            drone.setAmmo(drone.getAmmo() + 1);
            return true;
        }

        setDroneCurrentItem(drone, single.copyWithCount(1));
        drone.getEntityData().set(DroneEntity.DISPLAY_ENTITY, data.displayEntity());
        drone.setAmmo(1);
        drone.getEntityData().set(DroneEntity.IS_KAMIKAZE, data.isKamikaze);
        drone.getEntityData().set(DroneEntity.MAX_AMMO, data.count());

        if (data.displayData() != null) {
            drone.getEntityData().set(
                    DroneEntity.DISPLAY_ENTITY_TAG,
                    parseTagData(data.displayData(), key -> replaceOwnerTag(pilot.getUUID(), key)));
        }
        float[] sc = data.scale();
        float[] off = data.offset();
        float[] rot = data.rotation();
        drone.getEntityData().set(DroneEntity.DISPLAY_DATA, List.of(
                sc[0], sc[1], sc[2],
                off[0], off[1], off[2],
                rot[0], rot[1], rot[2],
                data.xLength, data.zLength,
                (float) data.tickCount));
        return true;
    }

    private static volatile java.lang.reflect.Method tagParserMethod;
    private static volatile boolean tagParserSearched = false;

    // Compatible with both SBW <=0.8.8 (TagDataParser.parse) and 0.8.9.2+ (TagDataParser.parseObject).
    private static CompoundTag parseTagData(JsonObject obj, java.util.function.Function<String, Tag> varResolver) {
        if (!tagParserSearched) {
            java.lang.reflect.Method found = null;
            try {
                found = TagDataParser.class.getMethod("parseObject", JsonObject.class, java.util.function.Function.class);
            } catch (NoSuchMethodException ignored) {
                try {
                    found = TagDataParser.class.getMethod("parse", JsonObject.class, java.util.function.Function.class);
                } catch (NoSuchMethodException ignored2) {
                }
            }
            tagParserMethod = found;
            tagParserSearched = true;
        }
        java.lang.reflect.Method m = tagParserMethod;
        if (m != null) {
            try {
                Object res = m.invoke(null, obj, varResolver);
                if (res instanceof CompoundTag ct) {
                    return ct;
                }
            } catch (Throwable ignored) {
            }
        }
        return new CompoundTag();
    }

    public static void aiDropMunition(DroneEntity drone, Mob pilot) {
        if (!(drone.level() instanceof ServerLevel sl) || CustomData.DRONE_ATTACHMENT == null) return;
        DroneAttachmentData data = CustomData.DRONE_ATTACHMENT.get(itemId(getDroneCurrentItem(drone)));
        if (data == null || data.isKamikaze) return;

        Entity drop = EntityType.byString(data.dropEntity()).map(t -> t.create(sl)).orElse(null);
        if (drop == null) return;

        if (drop instanceof Projectile proj) {
            proj.setOwner(pilot);
        }
        if (data.dropData() != null) {
            CompoundTag parsed = parseTagData(data.dropData(), key -> replaceOwnerTag(pilot.getUUID(), key));
            drop.load(parsed);
        }

        float[] dropPos = data.dropPosition();
        drop.setPos(drone.getX() + dropPos[0], drone.getY() + dropPos[1], drone.getZ() + dropPos[2]);
        Vec3 inherited = drone.getDeltaMovement().scale(0.2D);
        drop.setDeltaMovement(inherited);
        double horiz = inherited.horizontalDistance();
        drop.setYRot((float) (Mth.atan2(inherited.x, inherited.z) * Mth.RAD_TO_DEG));
        drop.setXRot((float) (Mth.atan2(inherited.y, horiz) * Mth.RAD_TO_DEG));
        drop.yRotO = drop.getYRot();
        drop.xRotO = drop.getXRot();
        sl.addFreshEntity(drop);

        int remaining = Math.max(0, drone.getAmmo() - 1);
        drone.setAmmo(remaining);
        if (remaining == 0) {
            drone.getEntityData().set(DroneEntity.DISPLAY_ENTITY, "");
            drone.getEntityData().set(DroneEntity.DISPLAY_ENTITY_TAG, new CompoundTag());
            drone.getEntityData().set(DroneEntity.MAX_AMMO, 1);
            drone.getEntityData().set(DroneEntity.IS_KAMIKAZE, false);
            setDroneCurrentItem(drone, ItemStack.EMPTY);
        }
    }

    public static boolean aiKamikazeExplosion(DroneEntity drone) {
        if (!(drone.level() instanceof ServerLevel sl) || CustomData.DRONE_ATTACHMENT == null) return false;
        Mob pilot = getAiPilot(drone);
        Entity attacker = pilot != null ? pilot : EntityFindUtil.findEntity(sl, drone.getLastAttackerUUID());

        String attached = drone.getEntityData().get(DroneEntity.DISPLAY_ENTITY);
        if (attached.isEmpty()) return true;

        DroneAttachmentData data = CustomData.DRONE_ATTACHMENT.get(itemId(getDroneCurrentItem(drone)));
        if (data == null) return true;

        Entity bomb = EntityType.byString(attached).map(t -> t.create(sl)).orElse(null);
        if (bomb == null) return true;

        float radius = data.explosionRadius;
        ParticleTool.ParticleType pType;
        if (radius < 4.0F) {
            pType = ParticleTool.ParticleType.SMALL;
        } else if (radius < 10.0F) {
            pType = ParticleTool.ParticleType.MEDIUM;
        } else if (radius < 20.0F) {
            pType = ParticleTool.ParticleType.LARGE;
        } else {
            pType = ParticleTool.ParticleType.HUGE;
        }

        CustomExplosion.Builder builder = new CustomExplosion.Builder(drone)
                .source(bomb)
                .damage(data.explosionDamage)
                .radius(radius)
                .withParticleType(pType);
        if (attacker != null) {
            builder.attacker(attacker);
        }
        builder.explode();
        if (pilot != null) {
            releaseClaim(pilot);
        }
        drone.discard();
        return true;
    }

    private static Tag replaceOwnerTag(UUID owner, String key) {
        return switch (key) {
            case "@sbw:owner" -> NbtUtils.createUUID(owner);
            case "@sbw:owner_string_lower" -> StringTag.valueOf(owner.toString().replace("-", "").toLowerCase(Locale.ROOT));
            case "@sbw:owner_string_upper" -> StringTag.valueOf(owner.toString().replace("-", "").toUpperCase(Locale.ROOT));
            default -> StringTag.valueOf(key);
        };
    }

    public static String itemId(ItemStack stack) {
        if (stack.isEmpty()) return "";
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return key != null ? key.toString() : "";
    }
}
