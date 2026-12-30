package com.poseidon.sem_classsystem.compat.sbw;

import com.poseidon.sem_classsystem.compat.sbw.air.DriveAirplaneGoal;
import com.poseidon.sem_classsystem.compat.sbw.air.PlaneFlightController;
import com.poseidon.sem_classsystem.map.DepotPadMarker;
import com.poseidon.sem_classsystem.map.UnitMarker;
import com.poseidon.sem_classsystem.map.VehicleMarker;
import com.poseidon.sem_classsystem.network.PacketSyncUnitMarkers;
import com.poseidon.sem_classsystem.network.PacketSyncVehicleMarkers;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AirRadarAndRoleTest {

    @Test
    void highSpeedWidensTurnRadiusAndBankingUnlocksTurnAuthority() {
        float slowCorner = PlaneFlightController.computeTurnRateLimitDeg(1.5F, false, true, 0.78D, 1.0D, false);
        float fastCruise = PlaneFlightController.computeTurnRateLimitDeg(1.5F, false, false, 1.40D, 1.0D, false);
        float unbanked = PlaneFlightController.computeTurnRateLimitDeg(1.5F, false, false, 1.00D, 0.0D, false);
        float banked = PlaneFlightController.computeTurnRateLimitDeg(1.5F, false, false, 1.00D, 1.0D, false);
        float heavy = PlaneFlightController.computeTurnRateLimitDeg(1.5F, true, false, 1.00D, 1.0D, false);

        assertTrue(fastCruise < slowCorner, "Fast supersonic jet should turn wider than corner speed");
        assertTrue(fastCruise < 4.0F, "Fast jet should not perform instant arcade turns");
        assertTrue(unbanked < banked * 0.30F, "Plane must roll into bank before pulling full yaw");
        assertTrue(heavy < banked, "Heavy transports/gunships must turn slower than fighters");
    }

    @Test
    void jetTakeoffRollIsLongAndRealisticOnOpenRunwayAndAdaptsToShortStrips() {
        double jetCruise = 3.2D;
        var openJet = PlaneFlightController.computeTakeoffProfile(jetCruise, false, false, 96);
        var shortJet = PlaneFlightController.computeTakeoffProfile(jetCruise, false, false, 28);
        var heavyOpen = PlaneFlightController.computeTakeoffProfile(2.2D, true, false, 96);
        var propOpen = PlaneFlightController.computeTakeoffProfile(1.4D, false, true, 96);

        // Simulate ground roll distance to V_R with turbine power spool ramp (0.40 -> 1.00)
        double openRollDist = simulateGroundRollDistance(openJet);
        double shortRollDist = simulateGroundRollDistance(shortJet);
        double propRollDist = simulateGroundRollDistance(propOpen);

        assertTrue(openRollDist >= 48.0D && openRollDist <= 85.0D,
                "Supersonic jet open-runway roll should be ~50-80 blocks, was " + openRollDist);
        assertTrue(shortRollDist < openRollDist * 0.65D,
                "Short strip must adapt to rotate much earlier than open runway");
        assertTrue(propRollDist < openRollDist * 0.45D,
                "Light prop should take off much shorter than a jet");
        assertTrue(heavyOpen.rotatePitchDeg() > openJet.rotatePitchDeg(),
                "Heavy transport should rotate at a shallower nose-up angle than a fighter");
    }

    private static double simulateGroundRollDistance(PlaneFlightController.TakeoffProfile prof) {
        double speed = 0.0D;
        double dist = 0.0D;
        double pow = 0.40D;
        for (int t = 0; t < 200 && speed < prof.rotateSpeed(); t++) {
            pow = Math.min(1.0D, pow + 0.022D);
            speed += prof.accelPerTick() * (0.55D + 0.45D * pow);
            dist += speed;
        }
        return dist;
    }

    @Test
    void cobraManeuverProgressesThroughThreeCleanStages() {
        assertEquals(1, DriveAirplaneGoal.computeCobraStage(30));
        assertEquals(1, DriveAirplaneGoal.computeCobraStage(20));
        assertEquals(2, DriveAirplaneGoal.computeCobraStage(19));
        assertEquals(2, DriveAirplaneGoal.computeCobraStage(12));
        assertEquals(3, DriveAirplaneGoal.computeCobraStage(11));
        assertEquals(3, DriveAirplaneGoal.computeCobraStage(1));
        assertEquals(0, DriveAirplaneGoal.computeCobraStage(0));
        assertEquals(0, DriveAirplaneGoal.computeCobraStage(-4));
    }

    @Test
    void groundRadarBoostsAlliedAaRangeWithinSafeCaps() {
        double spaaBoosted = RadarDatalink.computeBoostedRange(180.0D, 420.0D, false);
        assertTrue(spaaBoosted > 180.0D && spaaBoosted <= 512.0D, "SPAA range should boost up to radar envelope");

        double vlsBoosted = RadarDatalink.computeBoostedRange(320.0D, 640.0D, true);
        assertTrue(vlsBoosted > 320.0D && vlsBoosted <= 640.0D, "VLS SAM should extend up to 640m");

        double neverShrink = RadarDatalink.computeBoostedRange(300.0D, 150.0D, false);
        assertEquals(300.0D, neverShrink, 1.0E-6D, "Radar datalink must never shrink base AA range");
    }

    @Test
    void roleMetadataIdentifiesAllFourVehiclePacksClearly() {
        assertEquals("Superb Warfare", HullClassifier.packNameForNamespace("superbwarfare"));
        assertEquals("Ultima Ratio", HullClassifier.packNameForNamespace("ultimaratio"));
        assertEquals("Frontline Combat Pack", HullClassifier.packNameForNamespace("fcp"));
        assertEquals("DragonRise: Reforge", HullClassifier.packNameForNamespace("dragonrise_reforge"));

        var radar = HullClassifier.roleMetadata("SPAA", "ultimaratio:mamba_radar", true, false, false, false, false, 2);
        assertEquals("RADAR", radar.roleCode());
        assertEquals("Ultima Ratio", radar.packName());
        assertTrue(radar.tags().stream().anyMatch(t -> t.contains("AA & Aircraft")));

        var sam = HullClassifier.roleMetadata("SPAA", "ultimaratio:mamba", false, true, false, false, false, 2);
        assertEquals("SPAA", sam.roleCode());
        assertTrue(sam.tags().stream().anyMatch(t -> t.contains("VLS SAM")));

        var fighter = HullClassifier.roleMetadata("PLANE_FIGHTER", "dragonrise_reforge:j_20", false, false, false, false, false, 1);
        assertEquals("FTR", fighter.roleCode());
        assertEquals("DragonRise: Reforge", fighter.packName());
        assertTrue(fighter.tags().stream().anyMatch(t -> t.contains("Cobra")));

        var arty = HullClassifier.roleMetadata("ARTILLERY", "fcp:ural_grad", false, false, false, false, false, 2);
        assertEquals("ARTY", arty.roleCode());
        assertEquals("Frontline Combat Pack", arty.packName());
        assertTrue(arty.tags().stream().anyMatch(t -> t.contains("MLRS")));

        var ssbn = HullClassifier.roleMetadata("SHIP", "ultimaratio:triomphant", false, false, false, false, true, 4);
        assertEquals("SSBN", ssbn.roleCode());
    }

    @Test
    void radarLockedFlagRoundTripsAcrossVehicleAndUnitMarkerPackets() {
        VehicleMarker lockedVeh = new VehicleMarker(
                42, 100.5D, 140.0D, -220.25D, "minecraft:overworld",
                "PLANE", "Su-57", 1, 1, false, 0.85F, 2, new int[0],
                640.0F, -1, false, "DOGFIGHT", 0, Double.NaN, Double.NaN, true);
        VehicleMarker normalVeh = new VehicleMarker(
                43, 10.0D, 64.0D, 20.0D, "minecraft:overworld",
                "TANK", "M1A2", 2, 3, false, 1.0F, 1, new int[]{7, 8},
                0.0F, 75, false, "PARKED", 0, 50.0D, 60.0D, false);

        FriendlyByteBuf vBuf = new FriendlyByteBuf(Unpooled.buffer());
        PacketSyncVehicleMarkers.encode(
                new PacketSyncVehicleMarkers(List.of(lockedVeh, normalVeh), "minecraft:overworld",
                        List.of(new DepotPadMarker(new BlockPos(1, 64, 2), (byte) 1, false, 100, true))),
                vBuf);
        PacketSyncVehicleMarkers vDec = PacketSyncVehicleMarkers.decode(vBuf);
        assertEquals(2, vDec.markers().size());
        assertTrue(vDec.markers().get(0).radarLocked());
        assertFalse(vDec.markers().get(1).radarLocked());
        assertEquals(0, vBuf.readableBytes());

        UnitMarker lockedUnit = new UnitMarker(
                99, 12.0D, 70.0D, -34.0D, "minecraft:overworld",
                0xC0403A, 0, UnitMarker.Allegiance.HOSTILE, 0.9F, "Hostile",
                6, 0, 0, 0, new long[0], "", 18.0F, 20.0F, 0,
                0, false, false, false, -1, -1, -1, false, "", "", false, "", 0, false, null, true);
        UnitMarker ownUnit = new UnitMarker(
                100, 1.0D, 64.0D, 2.0D, "minecraft:overworld",
                0x4BC06A, 1, UnitMarker.Allegiance.OWN, 1.0F, "Alpha-1",
                0, 0, 0, 0, new long[0], "Sgt.", 20.0F, 20.0F, 3,
                120, false, true, true, 18, 17, 80, false, "alpha", "PLANE", true,
                "1st Air", 0x38BDF8, true, UUID.randomUUID(), false);

        FriendlyByteBuf uBuf = new FriendlyByteBuf(Unpooled.buffer());
        PacketSyncUnitMarkers.encode(new PacketSyncUnitMarkers(List.of(lockedUnit, ownUnit)), uBuf);
        PacketSyncUnitMarkers uDec = PacketSyncUnitMarkers.decode(uBuf);
        assertEquals(2, uDec.markers().size());
        assertTrue(uDec.markers().get(0).radarLocked());
        assertFalse(uDec.markers().get(1).radarLocked());
        assertEquals(0, uBuf.readableBytes());
    }

    @Test
    void opticalZu23HasNoOwnAirRadarWhileRadarSpaaSystemsDo() {
        assertFalse(HullClassifier.hasOwnAirRadarPath("ural4320_zu23"));
        assertFalse(HullClassifier.hasOwnAirRadarPath("wlhgzu23"));
        assertFalse(HullClassifier.hasOwnAirRadarPath("zu23"));
        assertFalse(HullClassifier.hasOwnAirRadarPath("bofors"));
        assertFalse(HullClassifier.hasOwnAirRadarPath("dshk"));

        assertTrue(HullClassifier.hasOwnAirRadarPath("mamba_radar"));
        assertTrue(HullClassifier.hasOwnAirRadarPath("tunguska"));
        assertTrue(HullClassifier.hasOwnAirRadarPath("flarakpz1"));
        assertTrue(HullClassifier.hasOwnAirRadarPath("625e"));
        assertTrue(HullClassifier.hasOwnAirRadarPath("zsu234"));
        assertTrue(HullClassifier.hasOwnAirRadarPath("vl_mica"));
    }

    @Test
    void radarDetectionBeepSoundsAreMutedWithoutMutingMissileWarnings() {
        assertTrue(com.poseidon.sem_classsystem.client.ClientEventHandlers.isMutedRadarDetectSound(
                new net.minecraft.resources.ResourceLocation("ultimaratio", "radar_contact")));
        assertTrue(com.poseidon.sem_classsystem.client.ClientEventHandlers.isMutedRadarDetectSound(
                new net.minecraft.resources.ResourceLocation("ultimaratio", "rwr_appear_on_radar")));
        assertTrue(com.poseidon.sem_classsystem.client.ClientEventHandlers.isMutedRadarDetectSound(
                new net.minecraft.resources.ResourceLocation("superbwarfare", "radar_search_start")));
        assertTrue(com.poseidon.sem_classsystem.client.ClientEventHandlers.isMutedRadarDetectSound(
                new net.minecraft.resources.ResourceLocation("superbwarfare", "radar_search_idle")));
        assertTrue(com.poseidon.sem_classsystem.client.ClientEventHandlers.isMutedRadarDetectSound(
                new net.minecraft.resources.ResourceLocation("superbwarfare", "radar_search_end")));

        assertFalse(com.poseidon.sem_classsystem.client.ClientEventHandlers.isMutedRadarDetectSound(
                new net.minecraft.resources.ResourceLocation("superbwarfare", "missile_warning")));
        assertFalse(com.poseidon.sem_classsystem.client.ClientEventHandlers.isMutedRadarDetectSound(
                new net.minecraft.resources.ResourceLocation("superbwarfare", "medium_rocket_fire")));
    }

    @Test
    void dragonRiseMissileAndM270UpgradesSelectBestModernProjectiles() {
        assertEquals("ultimaratio:thundart_rocket", SbwVehicleDataPatcher.chooseUpgradedMlrsProjectile(true));
        assertEquals("superbwarfare:medium_rocket", SbwVehicleDataPatcher.chooseUpgradedMlrsProjectile(false));
        assertEquals("ultimaratio:mica", SbwVehicleDataPatcher.chooseUpgradedAaMissileProjectile(true));
        assertEquals("superbwarfare:ru_9m100_missile", SbwVehicleDataPatcher.chooseUpgradedAaMissileProjectile(false));
    }

    @Test
    void tacticalShellSelectionDistinguishesSlimeArmorClusterCoverAndAir() {
        // Lone soft mob (e.g. Slime / Zombie): must pick HE, never AP first
        assertEquals(com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_HE,
                VehicleWeapons.choosePrimaryShellMode(false, 1, false, false, false));
        int[] slimePrio = VehicleWeapons.tacticalShellPriority(false, 1, false, false, false);
        assertEquals(com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_HE, slimePrio[0]);
        assertEquals(com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AP, slimePrio[slimePrio.length - 1]);

        // Armored target (tank / IFV / boss): must pick AP first
        assertEquals(com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AP,
                VehicleWeapons.choosePrimaryShellMode(true, 1, false, false, false));

        // Enemy cluster (3+ hostiles, no friendlies danger-close): must pick CM (Cluster / Grapeshot)
        assertEquals(com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_CM,
                VehicleWeapons.choosePrimaryShellMode(false, 4, false, false, false));

        // Entrenched / roof-covered soft target (no friendlies danger-close): must pick WP
        assertEquals(com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_WP,
                VehicleWeapons.choosePrimaryShellMode(false, 1, true, false, false));

        // Danger-close friendly: avoids CM and WP splash even against cluster/covered targets
        int[] dangerClosePrio = VehicleWeapons.tacticalShellPriority(false, 5, true, true, false);
        assertEquals(com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_HE, dangerClosePrio[0]);
        for (int mode : dangerClosePrio) {
            assertFalse(mode == com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_CM
                    || mode == com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_WP);
        }

        // Air target: must pick AA proximity shell first
        assertEquals(VehicleWeapons.SHELL_AA,
                VehicleWeapons.choosePrimaryShellMode(false, 1, false, false, true));
    }

    @Test
    void shellModeMatcherRecognizesAllPackAmmoIds() {
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:large_shell_ap",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AP));
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:small_shell_ap",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AP));
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:large_shell_he",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_HE));
        assertFalse(VehicleWeapons.matchesShellMode("custom:tank_heat",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_HE));
        assertTrue(VehicleWeapons.matchesShellMode("custom:tank_heat",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AP));
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:large_shell_cm",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_CM));
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:large_shell_gs",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_CM));
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:small_shell_gs",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_CM));
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:large_shell_wp",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_WP));
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:small_shell_aa",
                VehicleWeapons.SHELL_AA));
    }

    @Test
    void artilleryTurretSettleGateRejectsSlewingOrMisalignedBarrels() {
        double tightCos = Math.cos(Math.toRadians(0.4D));
        double wideCos = Math.cos(Math.toRadians(4.0D));

        assertTrue(VehicleWeapons.isTurretSettledForArtillery(tightCos, 0.2D, 1.5D, 1.0D, 0.1D, 0.05D));
        assertFalse(VehicleWeapons.isTurretSettledForArtillery(wideCos, 0.2D, 1.5D, 1.0D, 0.0D, 0.0D),
                "Misaligned 3D angle must block firing");
        assertFalse(VehicleWeapons.isTurretSettledForArtillery(tightCos, 1.6D, 1.5D, 1.0D, 0.0D, 0.0D),
                "Pitch error above limit must block firing");
        assertFalse(VehicleWeapons.isTurretSettledForArtillery(tightCos, 0.2D, 1.5D, 1.0D, 2.5D, 0.0D),
                "Still-slewing turret yaw must block firing");
        assertFalse(VehicleWeapons.isTurretSettledForArtillery(tightCos, 0.2D, 1.5D, 1.0D, 0.0D, 1.2D),
                "Still-slewing barrel pitch must block firing");
    }

    @Test
    void vehicleTurretSyncPacketRoundTripsCleanly() {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        var orig = new com.poseidon.sem_classsystem.network.PacketSyncVehicleTurret(
                777, 134.25F, -48.5F, 12.0F, -5.25F, true);
        com.poseidon.sem_classsystem.network.PacketSyncVehicleTurret.encode(orig, buf);
        var dec = com.poseidon.sem_classsystem.network.PacketSyncVehicleTurret.decode(buf);

        assertEquals(777, dec.vehicleId());
        assertEquals(134.25F, dec.turretYRot(), 1.0E-5F);
        assertEquals(-48.5F, dec.turretXRot(), 1.0E-5F);
        assertEquals(12.0F, dec.gunYRot(), 1.0E-5F);
        assertEquals(-5.25F, dec.gunXRot(), 1.0E-5F);
        assertTrue(dec.snap());
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void m270SmallRocketMatchesHeForBackwardAmmoCompatibility() {
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:small_rocket",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_HE));
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:medium_rocket_he",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_HE));
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:medium_rocket_ap",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_AP));
        assertTrue(VehicleWeapons.matchesShellMode("superbwarfare:medium_rocket_cm",
                com.poseidon.sem_classsystem.item.ArtilleryRadioItem.SHELL_CM));
    }

    @Test
    void heliLandingRadiusScalesForWideTransportsWithoutPogoBounce() {
        double lightDepot = com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal
                .computeLandingTouchdownRadius(3.5F, true);
        double wideTransportDepot = com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal
                .computeLandingTouchdownRadius(7.0F, true);
        double lzRadius = com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal
                .computeLandingTouchdownRadius(4.0F, false);

        assertTrue(lightDepot >= 5.2D, "Light heli depot touchdown radius must be >= 5.2m");
        assertTrue(wideTransportDepot >= 7.0D, "Wide transport heli (Blackhawk/Mi-8) must accept >= 7.0m on pad");
        assertTrue(lzRadius >= 5.8D, "Field/Exfil LZ touchdown radius must be >= 5.8m");
    }

    @Test
    void aircraftBombPassCrossesCcipReleasePointAndChecksBlastWindow() {
        double levelBombPull = DriveAirplaneGoal.computeAttackRunMinPullDist(true, false, false);
        double stukaBombPull = DriveAirplaneGoal.computeAttackRunMinPullDist(true, false, true);
        double strafePull = DriveAirplaneGoal.computeAttackRunMinPullDist(false, false, false);

        assertTrue(levelBombPull <= 10.0D,
                "Level bomb run must not pull up before crossing CCIP release point (~20-45m), was " + levelBombPull);
        assertTrue(stukaBombPull <= 26.0D && stukaBombPull > levelBombPull);
        assertTrue(strafePull >= 32.0D && strafePull <= 42.0D);

        assertTrue(VehicleWeapons.isWithinBombReleaseWindow(100.0D, 200.0D, 108.0D, 206.0D, 13.5D));
        assertFalse(VehicleWeapons.isWithinBombReleaseWindow(100.0D, 200.0D, 120.0D, 200.0D, 13.5D));
    }

    @Test
    void radarLockStrictlyRejectsGroundInfantryLandVehiclesAndParkedAircraft() {
        assertFalse(RadarDatalink.isEligibleAirRadarLock(true, false, true),
                "Walking infantry must never receive radar lock-on");
        assertFalse(RadarDatalink.isEligibleAirRadarLock(true, false, false),
                "Jumping infantry / airborne ground vehicle must never receive radar lock-on");
        assertFalse(RadarDatalink.isEligibleAirRadarLock(true, true, true),
                "Grounded / parked aircraft must not receive air-radar lock-on");
        assertFalse(RadarDatalink.isEligibleAirRadarLock(false, true, false),
                "Wrecked/dead aircraft must not receive radar lock-on");
        assertTrue(RadarDatalink.isEligibleAirRadarLock(true, true, false),
                "Airborne aircraft/heli/drone/missile should be eligible for radar lock-on");
        assertFalse(UnitCrewAdapter.canAutoScavengeVehicles(null));
    }

    @Test
    void doorGunnerOrbitPresentsArmedDoorToTarget() {
        assertEquals(-1.0D, com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal
                .doorGunnerOrbitDirection(1, 0), "left door -> CCW orbit");
        assertEquals(1.0D, com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal
                .doorGunnerOrbitDirection(-1, 0), "right door -> CW orbit");
        assertEquals(1.0D, com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal
                .doorGunnerOrbitDirection(0, 2));
        assertEquals(-1.0D, com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal
                .doorGunnerOrbitDirection(0, 3));

        // Heli South of target (0,0,10) -> target at (0,0,0), toTarget = (0,0,-1) North
        net.minecraft.world.phys.Vec3 hp = new net.minecraft.world.phys.Vec3(0.0D, 20.0D, 10.0D);
        net.minecraft.world.phys.Vec3 tp = new net.minecraft.world.phys.Vec3(0.0D, 0.0D, 0.0D);
        // Left door gunner (+1): LEFT vector = (cos(yaw), 0, sin(yaw)) must point North (0, 0, -1)
        float leftYaw = com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal.sideGunnerYaw(hp, tp, 1);
        double leftDotNorth = -Math.sin(Math.toRadians(leftYaw));
        assertTrue(leftDotNorth > 0.9D, "Left door gunner yaw " + leftYaw + " must present left beam toward target");
        // Right door gunner (-1): RIGHT vector = (-cos(yaw), 0, -sin(yaw)) must point North (0, 0, -1)
        float rightYaw = com.poseidon.sem_classsystem.compat.sbw.air.DriveHelicopterGoal.sideGunnerYaw(hp, tp, -1);
        double rightDotNorth = Math.sin(Math.toRadians(rightYaw));
        assertTrue(rightDotNorth > 0.9D, "Right door gunner yaw " + rightYaw + " must present right beam toward target");
    }

    @Test
    void groundWhiskerRotationTurnsRightAndLeftCorrectlyInMcXZ() {
        // Facing South (fx=0, fz=+1): RIGHT is West (-X), LEFT is East (+X)
        double[] right = com.poseidon.sem_classsystem.compat.sbw.ground.GroundVehicleNavigator.rotate2D(0.0D, 1.0D, 28.0D);
        double[] left = com.poseidon.sem_classsystem.compat.sbw.ground.GroundVehicleNavigator.rotate2D(0.0D, 1.0D, -28.0D);
        assertTrue(right[0] < -0.4D && right[1] > 0.8D, "Positive rotation from South must point South-West (right)");
        assertTrue(left[0] > 0.4D && left[1] > 0.8D, "Negative rotation from South must point South-East (left)");
    }

    @Test
    void aircraftFlareChaffSpoofModelAndDamageCapWork() {
        assertTrue(com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.isRadarGuidedMissilePath("aster_30_missile"));
        assertTrue(com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.isRadarGuidedMissilePath("aim_120_amraam"));
        assertFalse(com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.isRadarGuidedMissilePath("fim_92"));
        assertFalse(com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures.isRadarGuidedMissilePath("aim_9_sidewinder"));

        // Chaff defeats radar missiles much better than flares alone; beam-notching + Cobra boosts odds
        double radarFlareOnly = com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures
                .computeSpoofChance(true, false, true, 0.9D, false, false, false);
        double radarChaffStraight = com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures
                .computeSpoofChance(true, true, false, 0.9D, false, false, false);
        double radarChaffNotch = com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures
                .computeSpoofChance(true, true, false, 0.1D, false, false, false);
        double heavySamMax = com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures
                .computeSpoofChance(true, true, true, 0.0D, true, true, true);
        assertTrue(radarChaffStraight > radarFlareOnly * 2.5D);
        assertTrue(radarChaffNotch > radarChaffStraight);
        assertTrue(heavySamMax <= 0.82D + 1e-6, "Heavy SAMs must remain dangerous even against full CM");

        // No-one-shot damage cap: 400 dmg on 200 HP jet capped to 90 HP (45%), duplicate splash in grace -> 0
        assertEquals(90.0F, com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures
                .computeCappedAircraftDamage(400.0F, 200.0F, 0.45D, false), 0.01F);
        assertEquals(0.0F, com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures
                .computeCappedAircraftDamage(180.0F, 200.0F, 0.45D, true), 0.01F);
        assertEquals(400.0F, com.poseidon.sem_classsystem.compat.sbw.air.AircraftCountermeasures
                .computeCappedAircraftDamage(400.0F, 200.0F, 1.0D, false), 0.01F);
    }
}
