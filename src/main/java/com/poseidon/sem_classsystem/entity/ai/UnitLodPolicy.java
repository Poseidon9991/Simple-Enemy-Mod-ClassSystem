package com.poseidon.sem_classsystem.entity.ai;

// Pure distance-to-LOD tier and tick-stride policy for UnitLod (unit-testable with zero MC bootstrap).
public final class UnitLodPolicy {

    public static final byte FULL = 0;
    public static final byte MID = 1;
    public static final byte FAR = 2;

    private UnitLodPolicy() {}

    public static int normaliseStride(int raw) {
        int clamped = Math.max(2, Math.min(32, raw));
        return (clamped & 1) == 0 ? clamped : clamped + 1;
    }

    public static byte tierFor(double nearestPlayerDistSq, double nearBlocks, double farBlocks,
                               boolean exempt, boolean hasPlayer) {
        if (exempt) return FULL;
        if (!hasPlayer) return FAR;
        double nearSq = nearBlocks * nearBlocks;
        if (nearestPlayerDistSq <= nearSq) return FULL;
        double farSq = Math.max(nearBlocks, farBlocks) * Math.max(nearBlocks, farBlocks);
        return nearestPlayerDistSq <= farSq ? MID : FAR;
    }

    public static int strideFor(byte tier, int midStride, int farStride) {
        return switch (tier) {
            case MID -> normaliseStride(midStride);
            case FAR -> normaliseStride(farStride);
            default -> 2;
        };
    }

    // Mob.serverAiStep only calls GoalSelector.tick() when (serverTick + entityId) is even.
    // Checking modulo an even stride >= 2 cleanly keeps a subset of those vanilla-even ticks
    // and spreads units evenly across ticks by entityId.
    public static boolean due(int serverTick, int entityId, int stride) {
        int s = normaliseStride(stride);
        if (s <= 2) return true;
        return Math.floorMod(serverTick + entityId, s) == 0;
    }
}
