package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.bridge.IVehicleSeen;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VehicleClientLodTest {

    @Test
    void detectsAtRestVehicles() {
        assertTrue(VehicleClientLod.isAtRest(true, 0.0, 0.0, 0.0, 0.0, 0.0));
        assertFalse(VehicleClientLod.isAtRest(false, 0.0, 0.0, 0.0, 0.0, 0.0));
        assertFalse(VehicleClientLod.isAtRest(true, 0.05, 0.0, 0.0, 0.0, 0.0));
        assertFalse(VehicleClientLod.isAtRest(true, 0.0, 0.0, 0.02, 0.0, 0.0));
    }

    @Test
    void treatsNeverStampedAsSeenAndExpiredAsUnseen() {
        assertFalse(VehicleClientLod.isUnseen(IVehicleSeen.NEVER, 1000L));
        assertFalse(VehicleClientLod.isUnseen(996L, 1000L));
        assertTrue(VehicleClientLod.isUnseen(995L, 1000L));
    }
}
