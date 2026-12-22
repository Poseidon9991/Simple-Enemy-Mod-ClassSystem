package com.poseidon.sem_classsystem.map;

import java.util.Arrays;
import java.util.Objects;

// Xaero-free wire snapshot of a ground vehicle, mortar, or emplacement on the map.
public record VehicleMarker(
        int entityId,
        double x, double y, double z,
        String dimension,
        String roleTag,    // "TANK", "IFV", "SPAA", "ARTY", "CAR", "TOW", "MORTAR"
        String label,      // localized/short display name
        int crewCount,
        int maxCrew,
        boolean isMortar,  // true for MortarEntity / Type63Entity
        float hpFrac,
        int crewAllegiance, // 0 = empty/neutral, 1 = own crew, 2 = hostile/rival, 3 = friendly/teammate
        int[] ownedCrewIds,
        float maxFireRange  // > 0 for indirect-fire platforms (ARTY / MORTAR / DRONE)
) {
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
                && Objects.equals(this.dimension, that.dimension)
                && Objects.equals(this.roleTag, that.roleTag)
                && Objects.equals(this.label, that.label)
                && Arrays.equals(this.ownedCrewIds, that.ownedCrewIds);
    }

    @Override
    public int hashCode() {
        int res = Objects.hash(this.entityId, this.x, this.y, this.z, this.dimension,
                this.roleTag, this.label, this.crewCount, this.maxCrew,
                this.isMortar, this.hpFrac, this.crewAllegiance, this.maxFireRange);
        return 31 * res + Arrays.hashCode(this.ownedCrewIds);
    }
}
