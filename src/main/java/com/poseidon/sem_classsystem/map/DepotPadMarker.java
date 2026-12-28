package com.poseidon.sem_classsystem.map;

import net.minecraft.core.BlockPos;

// Xaero-free snapshot of an accessible Vehicle Depot (0), Airfield Runway (1), or Naval Pier (2).
public record DepotPadMarker(
        BlockPos pos,
        byte kind,
        boolean occupied,
        int fuelPct,
        boolean own
) {}
