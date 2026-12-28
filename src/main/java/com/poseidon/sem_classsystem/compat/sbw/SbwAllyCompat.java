package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.entity.vehicle.DroneEntity;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.tools.EntityFindUtil;
import com.poseidon.sem_classsystem.compat.TurretAllyCompat;
import com.poseidon.sem_classsystem.world.DepotSavedData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TraceableEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.scores.Team;

import javax.annotation.Nullable;
import java.util.UUID;

// SBW + Ultima Ratio friend-or-foe resolver invoked from SeekTool.IS_FRIENDLY,
// UR MambaEntity.isAutoTarget, and UR ServalLadEntity.isAutoTarget.
public final class SbwAllyCompat {

    private SbwAllyCompat() {}

    public static boolean isFriendlyForSbw(@Nullable Entity observer, @Nullable Entity target) {
        if (observer == null || target == null) return false;
        if (observer == target) return true;
        if (TurretAllyCompat.isExplicitAttackTarget(observer, target)
                || TurretAllyCompat.isExplicitAttackTarget(target, observer)) {
            return false;
        }
        return isFriendlyForSbwDepth(observer, target, 0);
    }

    private static boolean isFriendlyForSbwDepth(Entity observer, Entity target, int depth) {
        if (depth > 3) return false;
        if (observer == target) return true;

        if (observer instanceof Mob mob && UnitCrewAdapter.isCrewCapable(mob)) {
            if (UnitCrewAdapter.isAllied(mob, target)) return true;
            if (target instanceof DroneEntity drone) {
                return isDroneAlliedToMob(mob, drone);
            }
            if (target instanceof TraceableEntity proj) {
                Entity projOwner = proj.getOwner();
                if (projOwner != null && projOwner != target
                        && isFriendlyForSbwDepth(observer, projOwner, depth + 1)) {
                    return true;
                }
            }
            if (target instanceof VehicleEntity veh) {
                if (!veh.getPassengers().isEmpty()) {
                    for (Entity p : veh.getPassengers()) {
                        if (isFriendlyForSbwDepth(observer, p, depth + 1)) return true;
                    }
                    return false;
                }
                String last = veh.getLastDriverUUID();
                if (last != null && !last.isEmpty()) {
                    Entity prev = EntityFindUtil.findEntity(veh.level(), last);
                    if (prev != null && isFriendlyForSbwDepth(observer, prev, depth + 1)) {
                        return true;
                    }
                }
            }
            return false;
        }

        if (observer instanceof Player player) {
            return isTargetFriendlyToOwner(player.level(), player.getUUID(), player.getTeam(), target, depth);
        }

        if (observer instanceof VehicleEntity obsVeh) {
            for (Entity p : obsVeh.getPassengers()) {
                if (isFriendlyForSbwDepth(p, target, depth + 1)) return true;
            }
            UUID vlsOwner = UltimaRatioCompat.getVlsOwnerUuid(obsVeh);
            if (vlsOwner != null) {
                Player op = obsVeh.level().getPlayerByUUID(vlsOwner);
                Team team = op != null ? op.getTeam() : null;
                if (isTargetFriendlyToOwner(obsVeh.level(), vlsOwner, team, target, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean shouldUrAutoAaIgnore(Entity launcher, @Nullable Player ownerPlayer, @Nullable Entity target) {
        if (target == null || target == launcher) return true;
        if (TurretAllyCompat.isExplicitAttackTarget(launcher, target)
                || TurretAllyCompat.isExplicitAttackTarget(target, launcher)) {
            return false;
        }
        Level level = launcher.level();

        if (ownerPlayer != null) {
            if (isTargetFriendlyToOwner(level, ownerPlayer.getUUID(), ownerPlayer.getTeam(), target, 0)) {
                return true;
            }
        }

        UUID ownerUuid = UltimaRatioCompat.getVlsOwnerUuid(launcher);
        if (ownerUuid != null && (ownerPlayer == null || !ownerUuid.equals(ownerPlayer.getUUID()))) {
            Player resolved = level.getPlayerByUUID(ownerUuid);
            Team team = resolved != null ? resolved.getTeam() : null;
            if (isTargetFriendlyToOwner(level, ownerUuid, team, target, 0)) {
                return true;
            }
        }

        if (launcher instanceof VehicleEntity veh) {
            for (Entity p : veh.getPassengers()) {
                if (isFriendlyForSbwDepth(p, target, 0)) {
                    return true;
                }
            }
        }

        // Unclaimed / player-neutral launcher should still never shoot down PMC/BHQ/VDF/friendly-US units
        if (ownerPlayer == null && ownerUuid == null && launcher.getPassengers().isEmpty()) {
            return isTargetFriendlyToOwner(level, null, null, target, 0);
        }
        return false;
    }

    private static boolean isTargetFriendlyToOwner(Level level, @Nullable UUID ownerUuid,
                                                   @Nullable Team ownerTeam, Entity target, int depth) {
        if (depth > 3) return false;
        if (TurretAllyCompat.isFriendlyToOwner(level, ownerUuid, ownerTeam, target)) {
            return true;
        }
        if (target instanceof DroneEntity drone) {
            Mob aiPilot = DroneSupport.getAiPilot(drone);
            if (aiPilot != null && isTargetFriendlyToOwner(level, ownerUuid, ownerTeam, aiPilot, depth + 1)) {
                return true;
            }
            String ctrlStr = drone.getEntityData().get(DroneEntity.CONTROLLER);
            if (ctrlStr != null && !ctrlStr.isEmpty() && !"none".equalsIgnoreCase(ctrlStr)) {
                try {
                    UUID ctrlUuid = UUID.fromString(ctrlStr);
                    if (ownerUuid != null && ownerUuid.equals(ctrlUuid)) return true;
                    if (ownerUuid != null && level instanceof ServerLevel sl
                            && DepotSavedData.canAccess(sl, ownerUuid, ctrlUuid)) {
                        return true;
                    }
                    Player ctrlP = level.getPlayerByUUID(ctrlUuid);
                    if (ctrlP != null && ownerTeam != null && ctrlP.getTeam() != null
                            && ownerTeam.isAlliedTo(ctrlP.getTeam())) {
                        return true;
                    }
                } catch (IllegalArgumentException ignored) {
                }
            }
            return false;
        }
        if (target instanceof TraceableEntity proj) {
            Entity projOwner = proj.getOwner();
            if (projOwner != null && projOwner != target
                    && isTargetFriendlyToOwner(level, ownerUuid, ownerTeam, projOwner, depth + 1)) {
                return true;
            }
        }
        if (target instanceof VehicleEntity veh) {
            if (!veh.getPassengers().isEmpty()) {
                for (Entity p : veh.getPassengers()) {
                    if (isTargetFriendlyToOwner(level, ownerUuid, ownerTeam, p, depth + 1)) {
                        return true;
                    }
                }
                return false;
            }
            String last = veh.getLastDriverUUID();
            if (last != null && !last.isEmpty()) {
                Entity prev = EntityFindUtil.findEntity(level, last);
                if (prev != null && isTargetFriendlyToOwner(level, ownerUuid, ownerTeam, prev, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isDroneAlliedToMob(Mob mob, DroneEntity drone) {
        Mob aiPilot = DroneSupport.getAiPilot(drone);
        if (aiPilot != null) {
            return UnitCrewAdapter.isAllied(mob, aiPilot);
        }
        String ctrlStr = drone.getEntityData().get(DroneEntity.CONTROLLER);
        if (ctrlStr != null && !ctrlStr.isEmpty() && !"none".equalsIgnoreCase(ctrlStr)) {
            try {
                UUID ctrlUuid = UUID.fromString(ctrlStr);
                Player ctrlP = mob.level().getPlayerByUUID(ctrlUuid);
                if (ctrlP != null && UnitCrewAdapter.isAllied(mob, ctrlP)) {
                    return true;
                }
                UUID mobOwner = UnitCrewAdapter.getOwnerUuid(mob);
                if (mobOwner != null && mob.level() instanceof ServerLevel sl
                        && DepotSavedData.canAccess(sl, mobOwner, ctrlUuid)) {
                    return true;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return false;
    }
}
