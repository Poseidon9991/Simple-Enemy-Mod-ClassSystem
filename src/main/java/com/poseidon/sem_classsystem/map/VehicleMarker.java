package com.poseidon.sem_classsystem.map;

import java.util.Arrays;
import java.util.Objects;

// Xaero-free wire snapshot of a ground, air, or naval vehicle, mortar, or emplacement on the map.
public record VehicleMarker(
        int entityId,
        double x, double y, double z,
        String dimension,
        String roleTag,    // "TANK", "IFV", "SPAA", "ARTY", "CAR", "TOW", "MORTAR", "HELI", "PLANE", "SHIP", "DRONE"
        String label,      // localized/short display name
        int crewCount,
        int maxCrew,
        boolean isMortar,  // true for MortarEntity / Type63Entity
        float hpFrac,
        int crewAllegiance, // 0 = empty/neutral, 1 = own crew, 2 = hostile/rival, 3 = friendly/teammate
        int[] ownedCrewIds,
        float maxFireRange, // > 0 for indirect-fire platforms (ARTY / MORTAR / DRONE / PLANE)
        int fuelPct,        // -1 = no energy storage, else 0..100
        boolean lowAmmo,
        String statusTag,   // live status badge e.g. "PARKED", "DOGFIGHT", "EVADING", "RTB", "SCOOT", "SAILING"
        int airMode,        // 0 = MULTIROLE, 1 = CAP (air only), 2 = CAS (ground only)
        double targetX,     // Double.NaN when no active attack target
        double targetZ,
        boolean radarLocked, // true when actively locked by player/allied radar or seeking missile
        boolean radarLinked  // true when AA/aircraft is linked to an active allied ground radar node
) {
    public VehicleMarker(int entityId, double x, double y, double z, String dimension,
                         String roleTag, String label, int crewCount, int maxCrew,
                         boolean isMortar, float hpFrac, int crewAllegiance, int[] ownedCrewIds,
                         float maxFireRange, int fuelPct, boolean lowAmmo, String statusTag,
                         int airMode, double targetX, double targetZ) {
        this(entityId, x, y, z, dimension, roleTag, label, crewCount, maxCrew, isMortar, hpFrac,
                crewAllegiance, ownedCrewIds, maxFireRange, fuelPct, lowAmmo, statusTag,
                airMode, targetX, targetZ, false, false);
    }

    public VehicleMarker(int entityId, double x, double y, double z, String dimension,
                         String roleTag, String label, int crewCount, int maxCrew,
                         boolean isMortar, float hpFrac, int crewAllegiance, int[] ownedCrewIds,
                         float maxFireRange, int fuelPct, boolean lowAmmo, String statusTag,
                         int airMode, double targetX, double targetZ, boolean radarLocked) {
        this(entityId, x, y, z, dimension, roleTag, label, crewCount, maxCrew, isMortar, hpFrac,
                crewAllegiance, ownedCrewIds, maxFireRange, fuelPct, lowAmmo, statusTag,
                airMode, targetX, targetZ, radarLocked, false);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VehicleMarker that)) return false;
        return this.entityId == that.entityId
                && Double.compare(this.x, that.x) == 0
                && Double.compare(this.y, that.y) == 0
                && Double.compare(this.z, that.z) == 0
                && this.crewCount == that.crewCount
                && this.maxCrew == that.maxCrew
                && this.isMortar == that.isMortar
                && Float.compare(this.hpFrac, that.hpFrac) == 0
                && this.crewAllegiance == that.crewAllegiance
                && Float.compare(this.maxFireRange, that.maxFireRange) == 0
                && this.fuelPct == that.fuelPct
                && this.lowAmmo == that.lowAmmo
                && this.airMode == that.airMode
                && Double.compare(this.targetX, that.targetX) == 0
                && Double.compare(this.targetZ, that.targetZ) == 0
                && this.radarLocked == that.radarLocked
                && this.radarLinked == that.radarLinked
                && Objects.equals(this.dimension, that.dimension)
                && Objects.equals(this.roleTag, that.roleTag)
                && Objects.equals(this.label, that.label)
                && Objects.equals(this.statusTag, that.statusTag)
                && Arrays.equals(this.ownedCrewIds, that.ownedCrewIds);
    }

    @Override
    public int hashCode() {
        int res = Objects.hash(this.entityId, this.x, this.y, this.z, this.dimension,
                this.roleTag, this.label, this.crewCount, this.maxCrew,
                this.isMortar, this.hpFrac, this.crewAllegiance, this.maxFireRange,
                this.fuelPct, this.lowAmmo, this.statusTag, this.airMode,
                this.targetX, this.targetZ, this.radarLocked, this.radarLinked);
        return 31 * res + Arrays.hashCode(this.ownedCrewIds);
    }
}
