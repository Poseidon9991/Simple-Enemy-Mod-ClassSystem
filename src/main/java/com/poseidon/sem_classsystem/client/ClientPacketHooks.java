// Client package - packet landing pads, kept Xaero-free on purpose
package com.poseidon.sem_classsystem.client;

import com.poseidon.sem_classsystem.network.PacketOpenGuardPost;
import com.poseidon.sem_classsystem.network.PacketRaidPing;
import com.poseidon.sem_classsystem.network.PacketSyncClaims;
import com.poseidon.sem_classsystem.network.PacketSyncTanyaState;
import com.poseidon.sem_classsystem.network.PacketSyncUnitMarkers;
import com.poseidon.sem_classsystem.network.PacketTanyaArtilleryBlast;
import com.poseidon.sem_classsystem.network.PacketTanyaBarrierHit;
import com.poseidon.sem_classsystem.network.PacketTanyaSpellFlash;
import net.minecraft.client.Minecraft;

// The S2C packet handlers bounce through DistExecutor into here so the
// packet classes never name client types. Same rule as UnitMarkerStore:
// nothing in this file may reference xaero.* - it loads on every install.
public final class ClientPacketHooks {

    private ClientPacketHooks() {
    }

    public static void onUnitMarkers(PacketSyncUnitMarkers msg) {
        UnitMarkerStore.acceptMarkers(msg.markers());
    }

    public static void onVehicleMarkers(com.poseidon.sem_classsystem.network.PacketSyncVehicleMarkers msg) {
        UnitMarkerStore.acceptVehicleMarkers(msg.markers(), msg.depotDimension(), msg.depotPads());
    }

    public static void onVehiclePools(com.poseidon.sem_classsystem.network.PacketSyncVehiclePools msg) {
        UnitMarkerStore.acceptVehiclePools(msg.canEdit(), msg.spawnPools(), msg.roleLists(), msg.catalog());
    }

    public static void onBrigades(com.poseidon.sem_classsystem.network.PacketSyncBrigades msg) {
        UnitMarkerStore.acceptBrigades(msg.brigades(), msg.squads(), msg.controlGroups());
    }

    public static void onClaims(PacketSyncClaims msg) {
        UnitMarkerStore.acceptClaims(msg.dimension(), msg.claims());
    }

    // FieldTabletItem.use() -> DistExecutor -> here: boot the SEM-OS desktop.
    public static void openTablet() {
        Minecraft.getInstance().setScreen(new TabletScreen());
    }

    public static void openArtilleryRadio(com.poseidon.sem_classsystem.network.PacketOpenArtilleryRadio msg) {
        Minecraft.getInstance().setScreen(new ArtilleryRadioScreen(msg));
    }

    // GuardPostBlock.use() -> server snapshot -> here.
    public static void openGuardPost(PacketOpenGuardPost msg) {
        Minecraft.getInstance().setScreen(new GuardPostScreen(msg));
    }

    // ~2 minutes of game time (2400 ticks) from receipt, riding client level
    // ticks so a pause or slow TPS does not stretch the ping.
    public static void onRaidPing(PacketRaidPing msg) {
        if (Minecraft.getInstance().level == null) {
            return;
        }
        long expiry = Minecraft.getInstance().level.getGameTime() + 2400L;
        if (msg.airdrop()) {
            UnitMarkerStore.acceptAirdropPing(msg.dimension(), msg.x(), msg.z(), expiry);
        } else {
            UnitMarkerStore.acceptRaidPing(msg.dimension(), msg.x(), msg.z(), expiry);
        }
    }

    // Casualty board + tactical alerts snapshot for the INTEL app & Radio.
    public static void onCasualties(java.util.List<String> lines, java.util.List<String> alerts) {
        UnitMarkerStore.acceptCasualties(lines, alerts);
    }

    public static void onTanyaState(PacketSyncTanyaState msg) {
        ClientTanyaState.update(msg.entityId(), msg.barrierActive(), msg.infusionActive(),
                msg.flying(), msg.boostActive(), msg.manaTicks(), msg.maxManaTicks(), msg.hitFlash(),
                msg.artilleryCastTicks(), msg.artilleryCastMax(),
                msg.artilleryArmed(), msg.artilleryCooldownTicks());
    }

    public static void onTanyaArtilleryBlast(PacketTanyaArtilleryBlast msg) {
        TanyaBarrierRenderer.addArtilleryBlast(msg.x(), msg.y(), msg.z(), msg.radius());
    }

    public static void onTanyaSpellFlash(PacketTanyaSpellFlash msg) {
        TanyaBarrierRenderer.addSpellFlash(
                msg.shooterId(),
                msg.sx(), msg.sy(), msg.sz(),
                msg.ex(), msg.ey(), msg.ez(),
                msg.artillery(), msg.impactOnly());
    }

    public static void onTanyaBarrierHit(PacketTanyaBarrierHit msg) {
        ClientTanyaState.addBarrierImpact(msg.entityId(), msg.dirX(), msg.dirY(), msg.dirZ(), msg.intensity());
    }

    public static void onVehicleTurretSync(com.poseidon.sem_classsystem.network.PacketSyncVehicleTurret msg) {
        net.minecraft.world.level.Level level = Minecraft.getInstance().level;
        if (level == null) return;
        com.poseidon.sem_classsystem.compat.sbw.SbwCompat.applyClientTurretSync(
                level, msg.vehicleId(), msg.turretYRot(), msg.turretXRot(),
                msg.gunYRot(), msg.gunXRot(), msg.snap());
    }
}
