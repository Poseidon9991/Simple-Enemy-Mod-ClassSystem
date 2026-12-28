package com.poseidon.sem_classsystem.compat.sbw.air;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.poseidon.sem_classsystem.compat.sbw.UltimaRatioCompat;
import com.poseidon.sem_classsystem.compat.sbw.UnitCrewAdapter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// Unmanned UCAV link registry for Ultima Ratio MQ-9 Reaper (Vsr700Entity where canAddPassenger == false).
// Mirrors DroneSupport: infantry operator stays on ground while flying the MQ-9 via PlaneFlightController.
public final class UcavSupport {

    private static final String NBT_UCAV_UUID = "semcs_ucav_uuid";

    private static final Map<UUID, UUID> UCAV_TO_OPERATOR = new ConcurrentHashMap<>();

    private UcavSupport() {}

    public static void clearAll() {
        UCAV_TO_OPERATOR.clear();
    }

    public static boolean isUnmannedPlane(@Nullable Entity e) {
        return e instanceof VehicleEntity v && UltimaRatioCompat.isUnmannedUcav(v);
    }

    public static boolean isOperatedByPlayer(VehicleEntity ucav) {
        if (ucav.getFirstPassenger() instanceof Player) return true;
        UUID ctrl = UltimaRatioCompat.getUcavController(ucav);
        if (ctrl == null) return false;
        return ucav.level().getPlayerByUUID(ctrl) != null;
    }

    public static void claim(Mob operator, VehicleEntity ucav) {
        releaseClaim(operator);
        UnitCrewAdapter.data(operator).putUUID(NBT_UCAV_UUID, ucav.getUUID());
        UCAV_TO_OPERATOR.put(ucav.getUUID(), operator.getUUID());
        UltimaRatioCompat.setUcavController(ucav, operator.getUUID());
    }

    public static void releaseClaim(Mob operator) {
        CompoundTag tag = UnitCrewAdapter.data(operator);
        if (tag.hasUUID(NBT_UCAV_UUID)) {
            UUID prev = tag.getUUID(NBT_UCAV_UUID);
            UCAV_TO_OPERATOR.remove(prev, operator.getUUID());
            if (operator.level() instanceof ServerLevel sl && sl.getEntity(prev) instanceof VehicleEntity ucav) {
                PlaneFlightController.release(ucav);
                if (operator.getUUID().equals(UltimaRatioCompat.getUcavController(ucav))) {
                    UltimaRatioCompat.setUcavController(ucav, null);
                }
            }
            tag.remove(NBT_UCAV_UUID);
        }
    }

    public static boolean hasClaim(Mob operator) {
        return UnitCrewAdapter.data(operator).hasUUID(NBT_UCAV_UUID);
    }

    @Nullable
    public static UUID getClaimUuid(Mob operator) {
        CompoundTag tag = UnitCrewAdapter.data(operator);
        return tag.hasUUID(NBT_UCAV_UUID) ? tag.getUUID(NBT_UCAV_UUID) : null;
    }

    @Nullable
    public static VehicleEntity resolveClaimedUcav(Mob operator) {
        if (!(operator.level() instanceof ServerLevel sl)) return null;
        UUID id = getClaimUuid(operator);
        if (id == null) return null;
        Entity e = sl.getEntity(id);
        if (e instanceof VehicleEntity v && v.isAlive() && !v.isWreck() && UltimaRatioCompat.isUnmannedUcav(v)) {
            UCAV_TO_OPERATOR.put(v.getUUID(), operator.getUUID());
            return v;
        }
        return null;
    }

    @Nullable
    public static Mob getAiOperator(VehicleEntity ucav) {
        if (!(ucav.level() instanceof ServerLevel sl)) return null;
        UUID opId = UCAV_TO_OPERATOR.get(ucav.getUUID());
        if (opId == null) return null;
        Entity e = sl.getEntity(opId);
        if (e instanceof Mob m && m.isAlive() && ucav.getUUID().equals(getClaimUuid(m))) {
            return m;
        }
        UCAV_TO_OPERATOR.remove(ucav.getUUID(), opId);
        return null;
    }

    public static boolean isClaimedByOther(VehicleEntity ucav, Mob requester) {
        if (isOperatedByPlayer(ucav)) return true;
        Mob op = getAiOperator(ucav);
        return op != null && op != requester;
    }

    public static boolean isAiControlledClient(VehicleEntity plane) {
        return UltimaRatioCompat.isUnmannedUcav(plane)
                && !(plane.getFirstPassenger() instanceof Player)
                && !plane.isWreck()
                && (plane.getPower() > 0.01F || !plane.onGround());
    }
}
