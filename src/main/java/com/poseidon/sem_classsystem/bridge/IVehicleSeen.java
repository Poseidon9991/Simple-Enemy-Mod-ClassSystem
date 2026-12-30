package com.poseidon.sem_classsystem.bridge;

// Client-only last-rendered stamp mixed onto SBW VehicleEntity so VehicleClientLod
// can skip client-side collision prediction for occluded/unseen non-local hulls.
public interface IVehicleSeen {

    long NEVER = Long.MIN_VALUE;

    long semcs$seenTick();

    void semcs$markSeen(long gameTime);
}
