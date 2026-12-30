package com.poseidon.sem_classsystem.compat.sbw;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MinefieldTrackerTest {

    @Test
    void friendlyVehiclesAvoidFriendlyAtMinesButNotAntiPersonnelMines() {
        UUID ownerA = UUID.randomUUID();
        MinefieldTracker.MineRecord atMine = new MinefieldTracker.MineRecord(10, 64, 10, ownerA, "PMC_UNIT", true, 100L);
        MinefieldTracker.MineRecord apMine = new MinefieldTracker.MineRecord(10, 64, 10, ownerA, "PMC_UNIT", false, 100L);

        assertTrue(MinefieldTracker.isFriendlyMine(atMine, ownerA, "PMC_UNIT", true));
        assertFalse(MinefieldTracker.isFriendlyMine(apMine, ownerA, "PMC_UNIT", true));
        assertTrue(MinefieldTracker.isFriendlyMine(apMine, ownerA, "PMC_UNIT", false));
    }

    @Test
    void enemyVehiclesDoNotAvoidPlayerAtMines() {
        UUID ownerA = UUID.randomUUID();
        MinefieldTracker.MineRecord atMine = new MinefieldTracker.MineRecord(10, 64, 10, ownerA, "PMC_UNIT", true, 100L);

        assertFalse(MinefieldTracker.isFriendlyMine(atMine, null, "RU_UNIT", true));
        assertFalse(MinefieldTracker.isFriendlyMine(atMine, null, "US_UNIT", true));
        assertFalse(MinefieldTracker.isFriendlyMine(atMine, null, "TERRORIST_UNIT", true));
    }

    @Test
    void rivalPlayerOwnerDoesNotShareMineIntel() {
        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();
        MinefieldTracker.MineRecord atMine = new MinefieldTracker.MineRecord(10, 64, 10, ownerA, "PMC_UNIT", true, 100L);

        assertFalse(MinefieldTracker.isFriendlyMine(atMine, ownerB, "PMC_UNIT", true));
    }

    @Test
    void avoidRadiusMatchesVehicleAndInfantryBounds() {
        MinefieldTracker.MineRecord atMine = new MinefieldTracker.MineRecord(100, 64, 100, null, "PMC_UNIT", true, 100L);

        assertTrue(MinefieldTracker.isWithinAvoidRadius(atMine, 104, 64, 100, true));
        assertFalse(MinefieldTracker.isWithinAvoidRadius(atMine, 105, 64, 100, true));
        assertFalse(MinefieldTracker.isWithinAvoidRadius(atMine, 100, 68, 100, true));

        assertTrue(MinefieldTracker.isWithinAvoidRadius(atMine, 102, 64, 100, false));
        assertFalse(MinefieldTracker.isWithinAvoidRadius(atMine, 103, 64, 100, false));
    }
}
