package com.poseidon.sem_classsystem.world;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SmokeVisionTest {

    @Test
    void rayPassingThroughCloudCenterIsBlocked() {
        assertTrue(SmokeVision.segmentIntersectsSphere(
                0.0D, 1.5D, 0.0D,
                20.0D, 1.5D, 0.0D,
                10.0D, 1.5D, 0.0D,
                6.0D * 6.0D));
    }

    @Test
    void rayOutsideCloudRadiusIsClear() {
        assertFalse(SmokeVision.segmentIntersectsSphere(
                0.0D, 1.5D, 0.0D,
                20.0D, 1.5D, 0.0D,
                10.0D, 1.5D, 8.5D,
                6.0D * 6.0D));
    }

    @Test
    void rayEndingBeforeCloudDoesNotIntersect() {
        assertFalse(SmokeVision.segmentIntersectsSphere(
                0.0D, 1.5D, 0.0D,
                3.0D, 1.5D, 0.0D,
                15.0D, 1.5D, 0.0D,
                5.0D * 5.0D));
    }

    @Test
    void rayStartingInsideCloudIntersects() {
        assertTrue(SmokeVision.segmentIntersectsSphere(
                10.0D, 1.5D, 1.0D,
                30.0D, 1.5D, 1.0D,
                10.0D, 1.5D, 0.0D,
                5.0D * 5.0D));
    }

    @Test
    void smokeCloudExpiresAfterDuration() {
        SmokeVision.SmokeCloud cloud = new SmokeVision.SmokeCloud(0, 64, 0, 25.0D, 260L);
        assertFalse(cloud.isExpired(100L));
        assertFalse(cloud.isExpired(260L));
        assertTrue(cloud.isExpired(261L));
    }
}
