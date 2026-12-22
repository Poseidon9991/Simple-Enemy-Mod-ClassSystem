// Compat package - alliance and auto-turret target-filtering helpers for PMC/BHQ units
package com.poseidon.sem_classsystem.compat;

import com.poseidon.sem_classsystem.entity.VdfUnitEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.scores.Team;
import net.nekoyuni.SimpleEnemyMod.entity.unit.PmcUnitEntity;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

// PmcUnitEntity (and BhqUnitEntity, which extends it) inherit from Monster -> Enemy,
// causing auto-turrets in Superb Warfare and SBW Helldivers to treat them as hostile mobs.
// Kept free of soft-dep imports so it safely loads whether or not those mods are installed.
public final class TurretAllyCompat {

    private TurretAllyCompat() {
    }

    // Symmetric alliance check injected into Entity#isAlliedTo(Entity).
    // Never calls Entity#isAlliedTo to avoid recursion; only compares scoreboard Teams.
    public static boolean isAlliedPair(@Nullable Entity a, @Nullable Entity b) {
        if (a == null || b == null || a == b) {
            return false;
        }
        if (a instanceof PmcUnitEntity unit) {
            return isUnitAlliedTo(unit, b);
        }
        if (b instanceof PmcUnitEntity unit) {
            return isUnitAlliedTo(unit, a);
        }
        return false;
    }

    // Returns true if an auto-turret / autonomous stratagem (or its owner) should not target entity.
    public static boolean shouldTurretIgnore(@Nullable Entity turretOrOwner, @Nullable Entity target) {
        if (!(target instanceof PmcUnitEntity unit)) {
            return false;
        }
        if (turretOrOwner == null) {
            return true;
        }
        if (turretOrOwner instanceof Player
                || turretOrOwner instanceof OwnableEntity
                || turretOrOwner instanceof PmcUnitEntity
                || turretOrOwner instanceof VdfUnitEntity) {
            return isUnitAlliedTo(unit, turretOrOwner);
        }
        Team otherTeam = turretOrOwner.getTeam();
        if (otherTeam != null) {
            Team unitTeam = resolveUnitTeam(unit);
            if (unitTeam != null) {
                return unitTeam.isAlliedTo(otherTeam);
            }
        }
        return true;
    }

    private static boolean isUnitAlliedTo(PmcUnitEntity unit, Entity other) {
        if (other instanceof PmcUnitEntity otherUnit) {
            return areOwnersCompatible(unit, otherUnit.getOwnerUUID(), resolveUnitTeam(otherUnit));
        }
        if (other instanceof VdfUnitEntity) {
            return true;
        }
        if (other instanceof Player player) {
            return areOwnersCompatible(unit, player.getUUID(), player.getTeam());
        }
        if (other instanceof OwnableEntity ownable && !(other instanceof Enemy)) {
            UUID otherOwnerId = ownable.getOwnerUUID();
            Team otherTeam = other.getTeam();
            if (otherTeam == null && otherOwnerId != null && unit.level() != null) {
                Player otherOwner = unit.level().getPlayerByUUID(otherOwnerId);
                if (otherOwner != null) {
                    otherTeam = otherOwner.getTeam();
                }
            }
            return areOwnersCompatible(unit, otherOwnerId, otherTeam);
        }
        return false;
    }

    private static boolean areOwnersCompatible(PmcUnitEntity unit,
                                               @Nullable UUID otherOwnerId,
                                               @Nullable Team otherTeam) {
        UUID unitOwnerId = unit.getOwnerUUID();
        if (unitOwnerId == null || otherOwnerId == null) {
            return true;
        }
        if (unitOwnerId.equals(otherOwnerId)) {
            return true;
        }
        Team unitTeam = resolveUnitTeam(unit);
        if (unitTeam != null && otherTeam != null) {
            return unitTeam.isAlliedTo(otherTeam);
        }
        return true;
    }

    private static @Nullable Team resolveUnitTeam(PmcUnitEntity unit) {
        Team team = unit.getTeam();
        if (team != null) {
            return team;
        }
        UUID ownerId = unit.getOwnerUUID();
        if (ownerId == null || unit.level() == null) {
            return null;
        }
        Player owner = unit.level().getPlayerByUUID(ownerId);
        return owner != null ? owner.getTeam() : null;
    }
}
