package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.gun.Ammo;
import com.atsuishio.superbwarfare.data.gun.AmmoConsumer;
import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.gun.GunProp;
import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleType;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.item.gun.GunItem;
import com.atsuishio.superbwarfare.item.gun.launcher.IglaItem;
import com.atsuishio.superbwarfare.item.gun.launcher.JavelinItem;
import com.atsuishio.superbwarfare.item.gun.special.BocekItem;
import com.atsuishio.superbwarfare.item.gun.special.RepairToolItem;
import com.atsuishio.superbwarfare.item.gun.special.TaserItem;
import com.poseidon.sem_classsystem.config.ClassSystemConfig;
import com.poseidon.sem_classsystem.event.TanyaFlightEvents;
import com.tacz.guns.api.item.IGun;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

// Superb Warfare handheld weapon classification, smart AT/AA swap, real inventory
// ammo check, and explosive splash safety for SEM + VDF units.
public final class SbwWeaponSupport {

    public enum SbwClass { SMALL_ARMS, SNIPER, AT, AA }

    private static final Set<String> EXCLUDED_IDS = Set.of(
            "superbwarfare:super_star_shooter",
            "superbwarfare:vehicle_gun",
            "superbwarfare:empty_gun"
    );

    private static final double MIN_AT_SAFE_DIST_SQ = 7.0D * 7.0D;
    private static final double ALLY_SPLASH_RADIUS = 5.0D;
    private static final Map<Item, Boolean> USABLE_ITEM_CACHE = new ConcurrentHashMap<>();

    private SbwWeaponSupport() {}

    public static boolean isUsableSbwGun(@Nullable Item item) {
        if (item == null) return false;
        return USABLE_ITEM_CACHE.computeIfAbsent(item, it -> {
            if (!(it instanceof GunItem)) return false;
            if (it instanceof RepairToolItem || it instanceof BocekItem || it instanceof TaserItem) {
                return false;
            }
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(it);
            return id != null && !EXCLUDED_IDS.contains(id.toString());
        });
    }

    @Nullable
    public static GunData usableGun(ItemStack stack) {
        if (stack.isEmpty() || !isUsableSbwGun(stack.getItem())) return null;
        try {
            return GunData.from(stack);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static SbwClass classOf(Item item, @Nullable GunData gun) {
        if (item instanceof IglaItem) return SbwClass.AA;
        if (item.getClass().getName().startsWith("com.atsuishio.superbwarfare.item.gun.launcher.")) {
            return SbwClass.AT;
        }
        Ammo ammoClass = null;
        boolean itemAmmo = false;
        if (gun != null) {
            try {
                List<AmmoConsumer> consumers = gun.get(GunProp.AMMO_CONSUMER);
                if (consumers != null && !consumers.isEmpty()) {
                    AmmoConsumer c = gun.selectedAmmoConsumer(consumers);
                    ammoClass = c.getPlayerAmmoType();
                    String ammo = c.getAmmo();
                    itemAmmo = ammoClass == null && ammo != null && ammo.contains(":");
                }
            } catch (Throwable ignored) {
            }
        }
        if (ammoClass == Ammo.SNIPER || ammoClass == Ammo.HEAVY) return SbwClass.SNIPER;
        if (itemAmmo) return SbwClass.AT;
        return SbwClass.SMALL_ARMS;
    }

    public static boolean requiresLockOn(Item item) {
        return item instanceof JavelinItem || item instanceof IglaItem;
    }

    public static boolean isAirTarget(LivingEntity target) {
        Entity root = target.getVehicle() != null ? target.getVehicle() : target;
        if (root instanceof VehicleEntity veh) {
            VehicleType vt = veh.getVehicleType();
            if (HullClassifier.isHelicopterHull(veh)
                    || vt == VehicleType.AIRPLANE
                    || vt == VehicleType.DRONE) {
                return true;
            }
            return false;
        }
        if (TanyaFlightEvents.isFlying(target)) {
            return true;
        }
        return !root.onGround() && root.fallDistance <= 0.5F
                && root.level().isEmptyBlock(root.blockPosition().below(2))
                && root.level().isEmptyBlock(root.blockPosition().below(3));
    }

    public static boolean refusesTarget(Mob unit, LivingEntity target, SbwClass cls) {
        if (cls == SbwClass.AA) {
            return !isAirTarget(target);
        }
        if (cls == SbwClass.AT) {
            if (unit.distanceToSqr(target) < MIN_AT_SAFE_DIST_SQ) {
                return true;
            }
            for (LivingEntity nearby : unit.level().getEntitiesOfClass(
                    LivingEntity.class, target.getBoundingBox().inflate(ALLY_SPLASH_RADIUS),
                    e -> e.isAlive() && UnitCrewAdapter.isAllied(unit, e))) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasAmmo(Mob mob, GunData gun) {
        if (!UnitCrewAdapter.isOwned(mob)) return true;
        return gun.hasEnoughAmmoToShoot(mob) || gun.countBackupAmmo(mob) > 0;
    }

    public static double rangeFor(SbwClass cls) {
        return switch (cls) {
            case AT -> ClassSystemConfig.sbwAtEngageRange();
            case AA -> ClassSystemConfig.sbwAaRange();
            case SNIPER -> 110.0D;
            case SMALL_ARMS -> 64.0D;
        };
    }

    // Smart swap: if an owned unit carries both a rifle/gun and an SBW Javelin/Igla
    // in its inventory, draw the launcher for armor/air targets and revert to rifle vs infantry.
    public static void trySmartSwapForTarget(Mob unit, LivingEntity target) {
        if (!UnitCrewAdapter.isOwned(unit) || !UnitCrewAdapter.canUseHandheldSbw(unit)) return;
        IItemHandler inv = UnitCrewAdapter.getInventory(unit);
        if (inv == null) return;

        boolean wantAa = isAirTarget(target);
        boolean wantAt = !wantAa && VehicleWeapons.isArmoredTarget(target)
                && unit.distanceToSqr(target) >= MIN_AT_SAFE_DIST_SQ;

        ItemStack held = unit.getMainHandItem();
        GunData heldSbw = usableGun(held);
        SbwClass heldCls = heldSbw != null ? classOf(held.getItem(), heldSbw) : null;

        if (wantAa && heldCls == SbwClass.AA && hasAmmo(unit, heldSbw)) return;
        if (wantAt && heldCls == SbwClass.AT && hasAmmo(unit, heldSbw)) return;
        if (!wantAa && !wantAt && (heldCls == null || (heldCls != SbwClass.AT && heldCls != SbwClass.AA))) return;

        int desiredSlot = -1;
        // Skip slot 0 (mainhand), slot 1 (offhand), and slots 2..5 (armor) on 18-slot PMC inventories.
        int startSlot = inv.getSlots() >= 18 ? 6 : 1;
        for (int i = startSlot; i < inv.getSlots(); i++) {
            ItemStack s = inv.getStackInSlot(i);
            if (s.isEmpty()) continue;
            GunData gd = usableGun(s);
            if (gd != null) {
                SbwClass sc = classOf(s.getItem(), gd);
                if (wantAa && sc == SbwClass.AA && hasAmmo(unit, gd)) {
                    desiredSlot = i;
                    break;
                }
                if (wantAt && sc == SbwClass.AT && hasAmmo(unit, gd)) {
                    desiredSlot = i;
                    break;
                }
                if (!wantAa && !wantAt && sc != SbwClass.AT && sc != SbwClass.AA && hasAmmo(unit, gd)) {
                    desiredSlot = i;
                    break;
                }
            } else if (!wantAa && !wantAt && IGun.getIGunOrNull(s) != null) {
                desiredSlot = i;
                break;
            }
        }

        if (desiredSlot >= startSlot) {
            if (inv instanceof IItemHandlerModifiable mod) {
                ItemStack picked = mod.getStackInSlot(desiredSlot).copy();
                ItemStack prev = mod.getStackInSlot(0).copy();
                mod.setStackInSlot(0, picked);
                mod.setStackInSlot(desiredSlot, prev);
                unit.setItemInHand(InteractionHand.MAIN_HAND, mod.getStackInSlot(0));
            } else {
                ItemStack picked = inv.extractItem(desiredSlot, 1, false);
                if (!picked.isEmpty()) {
                    ItemStack prev = inv.extractItem(0, 1, false);
                    ItemStack rem0 = inv.insertItem(0, picked, false);
                    if (!rem0.isEmpty()) {
                        inv.insertItem(desiredSlot, rem0, false);
                        if (!prev.isEmpty()) inv.insertItem(0, prev, false);
                        return;
                    }
                    if (!prev.isEmpty()) {
                        ItemStack remPrev = inv.insertItem(desiredSlot, prev, false);
                        if (!remPrev.isEmpty()) {
                            unit.spawnAtLocation(remPrev);
                        }
                    }
                    unit.setItemInHand(InteractionHand.MAIN_HAND, inv.getStackInSlot(0));
                }
            }
        }
    }
}
