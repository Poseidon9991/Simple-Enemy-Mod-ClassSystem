package com.poseidon.sem_classsystem.bridge;

// Transient AI level-of-detail state carried on AbstractUnit (via MixinAbstractUnit)
// and VdfUnitEntity. Recomputed periodically from player distances; zero-initialized
// default reads as FULL so reloaded units always start unthrottled.
public interface ILodUnit {

    byte semcs$lodTier();

    long semcs$lodStamp();

    void semcs$setLod(byte tier, long gameTime);

    long semcs$lodWakeUntil();

    void semcs$setLodWakeUntil(long gameTime);

    int semcs$lodWakeTargetId();

    void semcs$setLodWakeTargetId(int id);
}
