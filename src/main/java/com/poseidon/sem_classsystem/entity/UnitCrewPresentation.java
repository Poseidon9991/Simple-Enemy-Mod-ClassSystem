package com.poseidon.sem_classsystem.entity;

import com.poseidon.sem_classsystem.compat.sbw.SbwCompat;
import com.tacz.guns.api.item.IGun;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.nekoyuni.SimpleEnemyMod.entity.unit.AbstractUnit;

/**
 * Shared crew presentation state (NO SBW imports so it safely loads without SuperbWarfare):
 * - Suppresses in-hand firearm rendering and ground infantry AI when mounted in a vehicle
 *   or actively crewing/loading a mortar/launcher.
 * - Moves the stashed TaCZ firearm onto the unit's back sling ({@code UnitBackHolsterLayer}).
 * - Syncs visual mortar/rocket shell-loading state and progress for third-person animation.
 */
public final class UnitCrewPresentation {

    public static final byte ACTIVITY_NONE = 0;
    public static final byte ACTIVITY_MANNING_MORTAR = 1;
    public static final byte ACTIVITY_LOADING_MORTAR = 2;
    public static final byte ACTIVITY_PARACHUTING = 3;

    public static final int MORTAR_LOAD_TICKS = 14;
    public static final int ROCKET_LOAD_TICKS = 10;

    // Registered on AbstractUnit BEFORE any subclass static initializer runs (MixinAbstractUnit static {}).
    public static final EntityDataAccessor<Byte> SEM_CREW_ACTIVITY =
            SynchedEntityData.defineId(AbstractUnit.class, EntityDataSerializers.BYTE);
    public static final EntityDataAccessor<ItemStack> SEM_CREW_ORDNANCE =
            SynchedEntityData.defineId(AbstractUnit.class, EntityDataSerializers.ITEM_STACK);
    public static final EntityDataAccessor<Integer> SEM_LOAD_START_TICK =
            SynchedEntityData.defineId(AbstractUnit.class, EntityDataSerializers.INT);

    private UnitCrewPresentation() {
    }

    /** Called from MixinAbstractUnit static{} so entityData IDs allocate in deterministic order. */
    public static void touchAbstractUnitKeys() {
        // Class initialization of UnitCrewPresentation defines the three keys above.
    }

    public static void defineAbstractUnitSynchedData(AbstractUnit unit) {
        SynchedEntityData data = unit.getEntityData();
        data.define(SEM_CREW_ACTIVITY, ACTIVITY_NONE);
        data.define(SEM_CREW_ORDNANCE, ItemStack.EMPTY);
        data.define(SEM_LOAD_START_TICK, 0);
    }

    public static void setCrewActivity(LivingEntity entity, byte activity) {
        if (entity instanceof AbstractUnit unit) {
            unit.getEntityData().set(SEM_CREW_ACTIVITY, activity);
            if (activity != ACTIVITY_LOADING_MORTAR) {
                unit.getEntityData().set(SEM_CREW_ORDNANCE, ItemStack.EMPTY);
                unit.getEntityData().set(SEM_LOAD_START_TICK, 0);
            }
        } else if (entity instanceof VdfUnitEntity vdf) {
            vdf.semcs$setCrewActivity(activity);
            if (activity != ACTIVITY_LOADING_MORTAR) {
                vdf.semcs$setCrewOrdnance(ItemStack.EMPTY, 0);
            }
        }
    }

    public static void setCrewOrdnance(LivingEntity entity, ItemStack ordnance, int startTick) {
        ItemStack copy = ordnance == null || ordnance.isEmpty() ? ItemStack.EMPTY : ordnance.copyWithCount(1);
        if (entity instanceof AbstractUnit unit) {
            SynchedEntityData data = unit.getEntityData();
            data.set(SEM_CREW_ACTIVITY, ACTIVITY_LOADING_MORTAR);
            data.set(SEM_CREW_ORDNANCE, copy);
            data.set(SEM_LOAD_START_TICK, startTick);
        } else if (entity instanceof VdfUnitEntity vdf) {
            vdf.semcs$setCrewActivity(ACTIVITY_LOADING_MORTAR);
            vdf.semcs$setCrewOrdnance(copy, startTick);
        }
    }

    public static void clearCrewActivity(LivingEntity entity) {
        setCrewActivity(entity, ACTIVITY_NONE);
    }

    public static byte getCrewActivity(LivingEntity entity) {
        if (entity instanceof AbstractUnit unit) {
            return unit.getEntityData().get(SEM_CREW_ACTIVITY);
        }
        if (entity instanceof VdfUnitEntity vdf) {
            return vdf.semcs$getCrewActivity();
        }
        return ACTIVITY_NONE;
    }

    public static ItemStack getCrewOrdnance(LivingEntity entity) {
        if (entity instanceof AbstractUnit unit) {
            return unit.getEntityData().get(SEM_CREW_ORDNANCE);
        }
        if (entity instanceof VdfUnitEntity vdf) {
            return vdf.semcs$getCrewOrdnance();
        }
        return ItemStack.EMPTY;
    }

    public static int getLoadStartTick(LivingEntity entity) {
        if (entity instanceof AbstractUnit unit) {
            return unit.getEntityData().get(SEM_LOAD_START_TICK);
        }
        if (entity instanceof VdfUnitEntity vdf) {
            return vdf.semcs$getLoadStartTick();
        }
        return 0;
    }

    public static float getMortarLoadProgress(LivingEntity entity, float ageInTicks, int durationTicks) {
        if (getCrewActivity(entity) != ACTIVITY_LOADING_MORTAR || durationTicks <= 0) {
            return 0.0F;
        }
        int start = getLoadStartTick(entity);
        if (start <= 0) {
            return 0.0F;
        }
        float elapsed = Math.max(0.0F, ageInTicks - (float) start);
        return Mth.clamp(elapsed / (float) durationTicks, 0.0F, 1.0F);
    }

    public static int getOrdnanceLoadDuration(LivingEntity entity) {
        ItemStack stack = getCrewOrdnance(entity);
        if (!stack.isEmpty() && stack.getDescriptionId().contains("rocket")) {
            return ROCKET_LOAD_TICKS;
        }
        return MORTAR_LOAD_TICKS;
    }

    public static boolean isMountedInVehicle(Entity entity) {
        return entity != null && entity.isPassenger() && SbwCompat.isVehicle(entity.getVehicle());
    }

    public static boolean isManningOrLoadingMortar(LivingEntity entity) {
        byte act = getCrewActivity(entity);
        return act == ACTIVITY_MANNING_MORTAR || act == ACTIVITY_LOADING_MORTAR;
    }

    public static boolean isParachuting(@javax.annotation.Nullable LivingEntity entity) {
        if (entity == null || !entity.isAlive() || entity.isPassenger()) {
            return false;
        }
        return getCrewActivity(entity) == ACTIVITY_PARACHUTING;
    }

    // Server tick hook: automatically collapses parachute and strips residual SLOW_FALLING on touchdown.
    public static void tickParachuteState(LivingEntity entity) {
        if (entity.level().isClientSide()) return;
        if (getCrewActivity(entity) != ACTIVITY_PARACHUTING) return;
        long until = entity.getPersistentData().getLong("semcs_parachute_until");
        boolean landed = entity.onGround() || entity.isInWater() || entity.isPassenger();
        boolean expired = !entity.hasEffect(net.minecraft.world.effect.MobEffects.SLOW_FALLING)
                || (until > 0L && entity.level().getGameTime() > until);
        if (landed || expired) {
            clearCrewActivity(entity);
            entity.getPersistentData().remove("semcs_parachute_until");
            if (landed) {
                entity.removeEffect(net.minecraft.world.effect.MobEffects.SLOW_FALLING);
            }
        }
    }

    /**
     * When true, the unit's personal firearm is slung on its back instead of drawn/aimed in hand,
     * and ground rifle AI does not aim or shoot.
     */
    public static boolean shouldHideHeldWeapon(LivingEntity entity) {
        return isMountedInVehicle(entity) || isManningOrLoadingMortar(entity);
    }

    /**
     * Returns the unit's TaCZ firearm to draw slung across its back while mounted or crewing a mortar.
     */
    public static ItemStack getBackHolsteredGun(LivingEntity entity) {
        if (entity == null || !entity.isAlive() || !shouldHideHeldWeapon(entity)) {
            return ItemStack.EMPTY;
        }
        ItemStack main = entity.getMainHandItem();
        if (!main.isEmpty() && IGun.getIGunOrNull(main) != null) {
            return main;
        }
        return ItemStack.EMPTY;
    }
}
