package com.poseidon.sem_classsystem.compat.sbw;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HullClassifierTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "2s38", "625e", "akm", "flarakpz1", "l1a2",
            "pantsir_s1", "gepard", "shilka", "zsu_23_4",
            "mamba", "vl_mica", "serval_lad", "serval_dsa",
            "lav_ad", "hpj_11", "tunguska", "adats"
    })
    void recognizesAirDefensePaths(String path) {
        assertTrue(HullClassifier.isAirDefensePath(path), "Expected AA path: " + path);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "m1a2", "t90m", "leopard2a7", "plz05", "caesar", "bkan1c", "uh60", "a10"
    })
    void rejectsNonAirDefensePaths(String path) {
        assertFalse(HullClassifier.isAirDefensePath(path), "Unexpected AA path: " + path);
    }

    @Test
    void twoS38MatchesAirDefenseDespiteTwoS3Substring() {
        // Role resolution checks air defense before artillery; verify 2s38 stays matched as AA.
        assertTrue(HullClassifier.isAirDefensePath("2s38"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "bkan1c", "plz05", "caesar", "m270", "himars", "ural_grad",
            "bm21", "m109", "2s19_msta", "pzh2000", "hades", "thundart",
            "mepac", "type63", "sodayo_pick_up_rocket"
    })
    void recognizesArtilleryPaths(String path) {
        assertTrue(HullClassifier.isArtilleryPath(path), "Expected artillery path: " + path);
    }

    @Test
    void excludesSpg9RecoillessRifleFromArtillery() {
        assertFalse(HullClassifier.isArtilleryPath("spg9"));
        assertFalse(HullClassifier.isArtilleryPath("spg_9"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "uh60", "uh_60", "mi8", "mi17", "ch47", "ch53", "uh1", "huey",
            "z20", "nh90", "nh_90", "z9", "z_9", "blackhawk"
    })
    void recognizesTransportHelicopterPaths(String path) {
        assertTrue(HullClassifier.isTransportHeliPath(path), "Expected transport heli: " + path);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ah64", "ah_6", "mi24", "ka52", "z10", "z19"})
    void rejectsAttackHelicopterPathsFromTransportHeli(String path) {
        assertFalse(HullClassifier.isTransportHeliPath(path), "Unexpected transport heli: " + path);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "fa18e", "f16", "f15e", "f22", "f35", "refale", "refaleaa", "rafale",
            "j8", "j10", "j15t", "j16", "j20", "j35", "jas39e",
            "su24m", "su27", "su35", "su57", "mig29", "syy651", "typhoon"
    })
    void classifiesFighterPlanes(String path) {
        assertEquals(HullClassifier.Role.PLANE_FIGHTER, HullClassifier.classifyPlanePath(path, null));
    }

    @Test
    void classifiesGunshipTransportAndAttackPlanes() {
        assertEquals(HullClassifier.Role.PLANE_GUNSHIP, HullClassifier.classifyPlanePath("ac130", null));
        assertEquals(HullClassifier.Role.PLANE_TRANSPORT, HullClassifier.classifyPlanePath("c130", null));
        assertEquals(HullClassifier.Role.PLANE_TRANSPORT, HullClassifier.classifyPlanePath("a400m", null));
        assertEquals(HullClassifier.Role.PLANE_TRANSPORT, HullClassifier.classifyPlanePath("y20", null));
        assertEquals(HullClassifier.Role.PLANE_ATTACK, HullClassifier.classifyPlanePath("a10", null));
        assertEquals(HullClassifier.Role.PLANE_ATTACK, HullClassifier.classifyPlanePath("su25", null));
    }
}
