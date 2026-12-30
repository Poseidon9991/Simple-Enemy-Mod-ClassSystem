package com.poseidon.sem_classsystem.world;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrigadeSavedDataTest {

    @Test
    void crudAndNbtRoundTripPreservesHierarchyAndLeader() {
        UUID owner = UUID.randomUUID();
        UUID leader = UUID.randomUUID();

        BrigadeSavedData data = new BrigadeSavedData();
        var br = data.createBrigade(owner, "1st Armored", 0x3BF59C);
        assertNotNull(br);
        var sq = data.createOrGetSquad(owner, "Alpha", br.id(), 0x38BDF8);
        assertNotNull(sq);
        data.setSquadLeader(owner, sq.id(), leader);

        assertEquals("1st Armored", data.resolveBrigadeName(owner, sq.id()));
        assertEquals(0x38BDF8, data.resolveSquadColor(owner, sq.id()));
        assertTrue(data.isSquadLeader(owner, sq.id(), leader));
        assertTrue(data.squadIdsInBrigade(owner, br.id()).contains(sq.id()));

        CompoundTag saved = data.save(new CompoundTag());
        BrigadeSavedData loaded = BrigadeSavedData.load(saved);
        var snap = loaded.snapshotFor(owner);

        assertEquals(1, snap.brigades().size());
        assertEquals(1, snap.squads().size());
        assertEquals("1st Armored", snap.brigades().get(0).name());
        assertEquals("Alpha", snap.squads().get(0).name());
        assertEquals(leader, snap.squads().get(0).leaderUuid());
        assertTrue(loaded.isSquadLeader(owner, sq.id(), leader));
    }

    @Test
    void deletingBrigadeDetachesSquadsInsteadOfDeletingThem() {
        UUID owner = UUID.randomUUID();
        BrigadeSavedData data = new BrigadeSavedData();
        var br = data.createBrigade(owner, "2nd Inf", 0);
        var sq = data.createOrGetSquad(owner, "bravo", br.id(), 0);
        assertNotNull(sq);
        assertEquals(br.id(), sq.brigadeId());

        assertTrue(data.deleteBrigade(owner, br.id()));
        assertTrue(data.snapshotFor(owner).brigades().isEmpty());
        assertEquals(1, data.snapshotFor(owner).squads().size());
        assertEquals("", data.getSquad(owner, sq.id()).brigadeId());
        assertFalse(data.deleteBrigade(owner, br.id()));
    }

    @Test
    void autoNamingAvoidsCollisionsAndCyclesBrigadeAttachment() {
        UUID owner = UUID.randomUUID();
        BrigadeSavedData data = new BrigadeSavedData();
        var b1 = data.createBrigade(owner, "", 0);
        var b2 = data.createBrigade(owner, "", 0);
        assertEquals("1st Brigade", b1.name());
        assertEquals("2nd Brigade", b2.name());

        var s1 = data.createOrGetSquad(owner, "", "", 0);
        var s2 = data.createOrGetSquad(owner, "", "", 0);
        assertEquals("alpha", s1.name());
        assertEquals("bravo", s2.name());

        var c1 = data.cycleSquadBrigade(owner, s1.id());
        assertEquals(b1.id(), c1.brigadeId());
        var c2 = data.cycleSquadBrigade(owner, s1.id());
        assertEquals(b2.id(), c2.brigadeId());
        var c3 = data.cycleSquadBrigade(owner, s1.id());
        assertEquals("", c3.brigadeId());
    }

    @Test
    void controlGroupsPersistByUuidAcrossNbtRoundTrip() {
        UUID owner = UUID.randomUUID();
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();

        BrigadeSavedData data = new BrigadeSavedData();
        assertEquals(2, data.setControlGroup(owner, 3, java.util.List.of(u1, u2, u1)));
        assertEquals(0, data.setControlGroup(owner, 0, java.util.List.of(u1))); // out of range
        assertEquals(0, data.setControlGroup(owner, 10, java.util.List.of(u1)));

        CompoundTag saved = data.save(new CompoundTag());
        BrigadeSavedData loaded = BrigadeSavedData.load(saved);
        assertEquals(java.util.List.of(u1, u2), loaded.controlGroup(owner, 3));
        assertEquals(java.util.List.of(u1, u2), loaded.snapshotFor(owner).controlGroups().get(3));

        assertEquals(0, loaded.setControlGroup(owner, 3, java.util.List.of()));
        assertTrue(loaded.controlGroup(owner, 3).isEmpty());
    }
}
