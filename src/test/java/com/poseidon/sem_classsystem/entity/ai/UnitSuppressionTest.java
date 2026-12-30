package com.poseidon.sem_classsystem.entity.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnitSuppressionTest {

    @Test
    void suppressionClampsToOneAndDecaysToZero() {
        float lvl = UnitSuppressionSupport.addLevel(0.0F, 0.6F);
        assertEquals(0.6F, lvl, 1.0E-4F);

        lvl = UnitSuppressionSupport.addLevel(lvl, 0.8F);
        assertEquals(1.0F, lvl, 1.0E-4F);

        float after50 = UnitSuppressionSupport.decayLevel(lvl, 50L);
        assertTrue(after50 > 0.45F && after50 < 1.0F);

        float afterLong = UnitSuppressionSupport.decayLevel(lvl, 300L);
        assertEquals(0.0F, afterLong, 1.0E-4F);
    }

    @Test
    void spreadMultiplierStaysNeutralBelowThresholdAndScalesWhenPinned() {
        assertEquals(1.0D, UnitSuppressionSupport.spreadMultiplierForLevel(0.0F), 1.0E-6D);
        assertEquals(1.0D, UnitSuppressionSupport.spreadMultiplierForLevel(0.15F), 1.0E-6D);

        double suppressed = UnitSuppressionSupport.spreadMultiplierForLevel(UnitSuppressionSupport.SUPPRESSED_THRESHOLD);
        double pinned = UnitSuppressionSupport.spreadMultiplierForLevel(UnitSuppressionSupport.PINNED_THRESHOLD);
        double max = UnitSuppressionSupport.spreadMultiplierForLevel(1.0F);

        assertTrue(suppressed > 1.25D && suppressed < pinned);
        assertTrue(pinned > 1.55D && pinned < max);
        assertEquals(1.85D, max, 1.0E-6D);
    }

    @Test
    void radialFalloffPeaksAtZeroAndDropsToZeroAtRadius() {
        assertEquals(0.24F, UnitSuppressionSupport.falloffAmount(0.0D, 14.0D, 0.24F), 1.0E-5F);
        float mid = UnitSuppressionSupport.falloffAmount(7.0D * 7.0D, 14.0D, 0.24F);
        assertEquals(0.18F, mid, 1.0E-5F);
        assertEquals(0.0F, UnitSuppressionSupport.falloffAmount(14.0D * 14.0D, 14.0D, 0.24F), 1.0E-5F);
        assertEquals(0.0F, UnitSuppressionSupport.falloffAmount(20.0D * 20.0D, 14.0D, 0.24F), 1.0E-5F);
    }
}
