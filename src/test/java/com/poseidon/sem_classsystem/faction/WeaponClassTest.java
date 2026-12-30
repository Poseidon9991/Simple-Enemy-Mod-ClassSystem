package com.poseidon.sem_classsystem.faction;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeaponClassTest {

    @Test
    void mainClassesExcludesSubclasses() {
        WeaponClass[] mains = WeaponClass.mainClasses();
        assertTrue(mains.length > 0);
        for (WeaponClass wc : mains) {
            assertFalse(wc.isSubclass(), "mainClasses must exclude subclass " + wc);
        }
        assertFalse(Arrays.asList(mains).contains(WeaponClass.PISTOL));
        assertTrue(WeaponClass.PISTOL.isSubclass());
    }

    @Test
    void byNameHandlesValidUnknownAndBlank() {
        assertEquals(WeaponClass.RIFLE, WeaponClass.byName("RIFLE"));
        assertEquals(WeaponClass.MEDIC, WeaponClass.byName("MEDIC"));
        assertNull(WeaponClass.byName(""));
        assertNull(WeaponClass.byName(null));
        assertNull(WeaponClass.byName("NOT_A_CLASS"));
    }
}
