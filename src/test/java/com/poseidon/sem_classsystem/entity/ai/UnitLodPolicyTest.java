package com.poseidon.sem_classsystem.entity.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnitLodPolicyTest {

    @Test
    void assignsTiersByDistanceExemptionAndPlayerPresence() {
        assertEquals(UnitLodPolicy.FULL, UnitLodPolicy.tierFor(50.0 * 50.0, 96.0, 192.0, false, true));
        assertEquals(UnitLodPolicy.FULL, UnitLodPolicy.tierFor(96.0 * 96.0, 96.0, 192.0, false, true));
        assertEquals(UnitLodPolicy.MID, UnitLodPolicy.tierFor(140.0 * 140.0, 96.0, 192.0, false, true));
        assertEquals(UnitLodPolicy.FAR, UnitLodPolicy.tierFor(220.0 * 220.0, 96.0, 192.0, false, true));
        // Exempt units always stay FULL even when far or no players in dimension
        assertEquals(UnitLodPolicy.FULL, UnitLodPolicy.tierFor(999.0 * 999.0, 96.0, 192.0, true, false));
        // Non-exempt unit in an empty dimension drops to FAR
        assertEquals(UnitLodPolicy.FAR, UnitLodPolicy.tierFor(Double.MAX_VALUE, 96.0, 192.0, false, false));
    }

    @Test
    void normalisesStridesToEvenClampedRange() {
        assertEquals(2, UnitLodPolicy.normaliseStride(0));
        assertEquals(2, UnitLodPolicy.normaliseStride(1));
        assertEquals(4, UnitLodPolicy.normaliseStride(3));
        assertEquals(4, UnitLodPolicy.normaliseStride(4));
        assertEquals(8, UnitLodPolicy.normaliseStride(7));
        assertEquals(32, UnitLodPolicy.normaliseStride(99));
    }

    @Test
    void staggersDueTicksEvenlyByEntityId() {
        int firedAtStride4 = 0;
        for (int tick = 0; tick < 16; tick += 2) {
            if (UnitLodPolicy.due(tick, 10, 4)) firedAtStride4++;
        }
        assertEquals(4, firedAtStride4, "Stride 4 should fire on half of vanilla even ticks");

        int firedAtStride8 = 0;
        for (int tick = 0; tick < 16; tick += 2) {
            if (UnitLodPolicy.due(tick, 10, 8)) firedAtStride8++;
        }
        assertEquals(2, firedAtStride8, "Stride 8 should fire on 1/4 of vanilla even ticks");

        assertTrue(UnitLodPolicy.due(4, 0, 4));
        assertFalse(UnitLodPolicy.due(4, 2, 4));
    }
}
