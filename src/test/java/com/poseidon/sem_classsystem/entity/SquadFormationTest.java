package com.poseidon.sem_classsystem.entity;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class SquadFormationTest {

    @Test
    void infantryGetsSequentialIndicesAndVehiclesGetDoubleStrideSpacing() {
        int[] infOnly = Squads.computeFormationIndices(List.of(false, false, false, false));
        assertArrayEquals(new int[]{0, 1, 2, 3}, infOnly);

        int[] mixed = Squads.computeFormationIndices(List.of(false, false, true, true, false));
        assertArrayEquals(new int[]{0, 1, 2, 4, 6}, mixed);
    }
}
