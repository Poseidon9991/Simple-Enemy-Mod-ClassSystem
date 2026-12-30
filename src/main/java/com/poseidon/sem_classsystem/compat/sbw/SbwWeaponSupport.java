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
import com.poseidon.sem_classsystem.faction.ClassLoadouts;
import com.poseidon.sem_classsystem.faction.WeaponClass;
import com.tacz.guns.api.item.IGun;
import net.minecraft.nbt.CompoundTag;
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

// Superb Warfare handheld weapon classification, universal AT/AA inventory swap
// (Javelin / Igla / RPG / TaCZ launchers -> destroy vehicle -> restore primary rifle),
// real inventory ammo check, and explosive splash safety for ALL unit types.
public final class SbwWeaponSupport {

    public enum SbwClass { SMALL_ARMS, SNIPER, AT, AA }

    private static final String NBT_PRIMARY_SLOT = "semcs_sbw_primary_slot";

    private static final Set<String> EXCLUDED_IDS = Set.of(
            "superbwarfare:super_star_shooter",
            "superbwarfare:vehicle_gun",
            "superbwarfare:empty_gun"
    );

    private static final double MIN_AT_SAFE_DIST_SQ = 7.0D * 7.0D;
    private static final double AT_VS_LOW_AIR_MAX_DIST_SQ = 95.0D * 95.0D;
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

    public static boolean isTaCzLauncher(ItemStack stack) {
        if (stack.isEmpty()) return false;
        IGun igun = IGun.getIGunOrNull(stack);
        if (igun == null) return false;
        ResourceLocation gunId = igun.getGunId(stack);
        return gunId != null && ClassLoadouts.inferClass(gunId) == WeaponClass.HEAVY;
    }

    public static boolean hasTaCzLauncherAmmo(Mob unit, ItemStack stack) {
        if (!isTaCzLauncher(stack)) return false;
        if (!UnitCrewAdapter.isOwned(unit)) return true;
        IGun igun = IGun.getIGunOrNull(stack);
        if (igun == null) return false;
        if (igun.getCurrentAmmoCount(stack) > 0 || igun.hasBulletInBarrel(stack)) return true;
        return com.poseidon.sem_classsystem.entity.UnitAmmoService.hasReserveAmmo(unit, stack);
    }

    public static SbwClass classOf(Item item, @Nullable GunData gun) {
        if (item instanceof IglaItem) return SbwClass.AA;
        String clsName = item.getClass().getName();
        if (clsName.startsWith("com.atsuishio.superbwarfare.item.gun.launcher.")) {
            return SbwClass.AT;
        }
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
        if (id != null) {
            String p = id.getPath();
            if (p.contains("igla") || p.contains("stinger") || p.contains("manpad")) return SbwClass.AA;
            if (p.contains("javelin") || p.contains("rpg") || p.contains("m79") || p.contains("at4")
                    || p.contains("carl_gustaf") || p.contains("bazooka") || p.contains("panzerfaust")) {
                return SbwClass.AT;
            }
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
            return HullClassifier.isHelicopterHull(veh)
                    || HullClassifier.isAirplaneHull(veh)
                    || vt == VehicleType.AIRPLANE
                    || vt == VehicleType.HELICOPTER
                    || vt == VehicleType.DRONE;
        }
        if (TanyaFlightEvents.isFlying(target)) {
            return true;
        }
        return !root.onGround() && root.fallDistance <= 0.5F
                && root.level().isEmptyBlock(root.blockPosition().below(2))
                && root.level().isEmptyBlock(root.blockPosition().below(3));
    }

    public static boolean isVehicleOrArmorTarget(LivingEntity target) {
        if (target.getVehicle() instanceof VehicleEntity v && !v.isWreck()) {
            return true;
        }
        return VehicleWeapons.isArmoredTarget(target);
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

    public static boolean isHoldingLauncher(Mob unit) {
        ItemStack held = unit.getMainHandItem();
        if (isTaCzLauncher(held)) return true;
        GunData gd = usableGun(held);
        if (gd == null) return false;
        SbwClass sc = classOf(held.getItem(), gd);
        return sc == SbwClass.AT || sc == SbwClass.AA;
    }

    // Checks mainhand, offhand, and all inventory slots for any loaded AT or AA launcher.
    public static boolean hasAnyLoadedAntiArmorWeapon(Mob unit, boolean airThreat) {
        if (matchesLauncher(unit, unit.getMainHandItem(), airThreat, true)) return true;
        if (matchesLauncher(unit, unit.getOffhandItem(), airThreat, true)) return true;
        IItemHandler inv = UnitCrewAdapter.getInventory(unit);
        if (inv == null) return false;
        int startSlot = inv.getSlots() >= 18 ? 6 : 1;
        for (int i = startSlot; i < inv.getSlots(); i++) {
            if (matchesLauncher(unit, inv.getStackInSlot(i), airThreat, true)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesLauncher(Mob unit, ItemStack stack, boolean airThreat, boolean allowAtFallbackForAir) {
        if (stack.isEmpty()) return false;
        GunData gd = usableGun(stack);
        if (gd != null) {
            SbwClass sc = classOf(stack.getItem(), gd);
            if (airThreat) {
                if (sc == SbwClass.AA && hasAmmo(unit, gd)) return true;
                if (allowAtFallbackForAir && sc == SbwClass.AT && hasAmmo(unit, gd)) return true;
            } else if (sc == SbwClass.AT && hasAmmo(unit, gd)) {
                return true;
            }
            return false;
        }
        return !airThreat && isTaCzLauncher(stack) && hasTaCzLauncherAmmo(unit, stack);
    }

    // Universal smart swap for ALL units (PMC, BHQ, RU, US, Terrorist, VDF):
    // - Enemy air/heli/plane -> draw Igla/AA launcher (or Javelin/AT if low/close).
    // - Enemy tank/IFV/vehicle -> draw Javelin/RPG/AT launcher (or TaCZ RPG).
    // - Enemy infantry, no target, or launcher out of ammo -> restore primary rifle/gun.
    public static void trySmartSwapForTarget(Mob unit, @Nullable LivingEntity target) {
        if (!UnitCrewAdapter.isCrewCapable(unit) || !UnitCrewAdapter.canUseHandheldSbw(unit)) return;
        IItemHandler inv = UnitCrewAdapter.getInventory(unit);
        if (inv == null) return;

        boolean wantAa = target != null && target.isAlive() && isAirTarget(target);
        boolean allowAtVsAir = wantAa && unit.distanceToSqr(target) <= AT_VS_LOW_AIR_MAX_DIST_SQ;
        boolean wantAt = target != null && target.isAlive() && !wantAa
                && isVehicleOrArmorTarget(target)
                && unit.distanceToSqr(target) >= MIN_AT_SAFE_DIST_SQ;

        ItemStack held = unit.getMainHandItem();
        GunData heldSbw = usableGun(held);
        SbwClass heldCls = heldSbw != null ? classOf(held.getItem(), heldSbw) : null;
        boolean heldTaCzLauncher = isTaCzLauncher(held);
        boolean heldAnyLauncher = (heldCls == SbwClass.AT || heldCls == SbwClass.AA || heldTaCzLauncher);

        // Already holding the right weapon with ammo -> keep it
        if (wantAa && heldCls == SbwClass.AA && hasAmmo(unit, heldSbw)) return;
        if (wantAt && ((heldCls == SbwClass.AT && hasAmmo(unit, heldSbw))
                || (heldTaCzLauncher && hasTaCzLauncherAmmo(unit, held)))) {
            return;
        }
        if (!wantAa && !wantAt && !heldAnyLauncher) return;

        int startSlot = inv.getSlots() >= 18 ? 6 : 1;
        int desiredSlot = -1;

        if (wantAa || wantAt) {
            // Priority 1: Exact SBW AA (for air) or SBW AT (for armor)
            desiredSlot = findSlotMatching(unit, inv, startSlot, wantAa, false, false);
            // Priority 2: Fallback AT vs close/low helicopter, or TaCZ RPG vs ground armor
            if (desiredSlot < 0 && wantAa && allowAtVsAir) {
                if (heldCls == SbwClass.AT && hasAmmo(unit, heldSbw)) return;
                desiredSlot = findSlotMatching(unit, inv, startSlot, false, false, false);
            }
            if (desiredSlot < 0 && wantAt) {
                desiredSlot = findSlotMatching(unit, inv, startSlot, false, true, false);
            }
            // If we want AA/AT but don't have one (or current launcher ran dry), fall back to primary rifle
            if (desiredSlot < 0 && heldAnyLauncher) {
                desiredSlot = findPrimaryReturnSlot(unit, inv, startSlot);
            }
        } else {
            // Target gone or ordinary infantry: swap launcher back to primary gun
            desiredSlot = findPrimaryReturnSlot(unit, inv, startSlot);
        }

        if (desiredSlot >= 1 && desiredSlot < inv.getSlots()) {
            boolean drawingLauncher = (wantAa || wantAt)
                    && matchesLauncher(unit, inv.getStackInSlot(desiredSlot), wantAa, allowAtVsAir);
            if (swapSlots(unit, inv, desiredSlot)) {
                CompoundTag data = UnitCrewAdapter.data(unit);
                if (drawingLauncher && !heldAnyLauncher) {
                    data.putInt(NBT_PRIMARY_SLOT, desiredSlot);
                } else if (!drawingLauncher) {
                    data.remove(NBT_PRIMARY_SLOT);
                }
            }
        }
    }

    private static int findSlotMatching(Mob unit, IItemHandler inv, int startSlot,
                                        boolean wantAa, boolean wantTaCzRpg, boolean includeOffhand) {
        // Also check offhand slot 1 if it holds a launcher
        if (inv.getSlots() > 1 && isCandidate(unit, inv.getStackInSlot(1), wantAa, wantTaCzRpg)) {
            return 1;
        }
        for (int i = startSlot; i < inv.getSlots(); i++) {
            if (isCandidate(unit, inv.getStackInSlot(i), wantAa, wantTaCzRpg)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isCandidate(Mob unit, ItemStack s, boolean wantAa, boolean wantTaCzRpg) {
        if (s.isEmpty()) return false;
        if (wantTaCzRpg) {
            return isTaCzLauncher(s) && hasTaCzLauncherAmmo(unit, s);
        }
        GunData gd = usableGun(s);
        if (gd == null) return false;
        SbwClass sc = classOf(s.getItem(), gd);
        return wantAa ? (sc == SbwClass.AA && hasAmmo(unit, gd))
                : (sc == SbwClass.AT && hasAmmo(unit, gd));
    }

    private static int findPrimaryReturnSlot(Mob unit, IItemHandler inv, int startSlot) {
        CompoundTag data = UnitCrewAdapter.data(unit);
        if (data.contains(NBT_PRIMARY_SLOT)) {
            int remembered = data.getInt(NBT_PRIMARY_SLOT);
            if (remembered >= 1 && remembered < inv.getSlots()
                    && isNonLauncherPrimary(unit, inv.getStackInSlot(remembered))) {
                return remembered;
            }
        }
        for (int i = startSlot; i < inv.getSlots(); i++) {
            if (isNonLauncherPrimary(unit, inv.getStackInSlot(i))) {
                return i;
            }
        }
        if (inv.getSlots() > 1 && isNonLauncherPrimary(unit, inv.getStackInSlot(1))) {
            return 1;
        }
        return -1;
    }

    private static boolean isNonLauncherPrimary(Mob unit, ItemStack s) {
        if (s.isEmpty()) return false;
        if (IGun.getIGunOrNull(s) != null && !isTaCzLauncher(s)) {
            return true;
        }
        GunData gd = usableGun(s);
        if (gd != null) {
            SbwClass sc = classOf(s.getItem(), gd);
            return sc != SbwClass.AT && sc != SbwClass.AA && hasAmmo(unit, gd);
        }
        return false;
    }

    private static boolean swapSlots(Mob unit, IItemHandler inv, int desiredSlot) {
        if (inv instanceof IItemHandlerModifiable mod) {
            ItemStack picked = mod.getStackInSlot(desiredSlot).copy();
            ItemStack prev = mod.getStackInSlot(0).copy();
            mod.setStackInSlot(0, picked);
            mod.setStackInSlot(desiredSlot, prev);
            unit.setItemInHand(InteractionHand.MAIN_HAND, mod.getStackInSlot(0));
            if (desiredSlot == 1) {
                unit.setItemInHand(InteractionHand.OFF_HAND, mod.getStackInSlot(1));
            }
            return true;
        }
        ItemStack picked = inv.extractItem(desiredSlot, 1, false);
        if (picked.isEmpty()) return false;
        ItemStack prev = inv.extractItem(0, 1, false);
        ItemStack rem0 = inv.insertItem(0, picked, false);
        if (!rem0.isEmpty()) {
            inv.insertItem(desiredSlot, rem0, false);
            if (!prev.isEmpty()) inv.insertItem(0, prev, false);
            return false;
        }
        if (!prev.isEmpty()) {
            ItemStack remPrev = inv.insertItem(desiredSlot, prev, false);
            if (!remPrev.isEmpty()) {
                unit.spawnAtLocation(remPrev);
            }
        }
        unit.setItemInHand(InteractionHand.MAIN_HAND, inv.getStackInSlot(0));
        return true;
    }
}
