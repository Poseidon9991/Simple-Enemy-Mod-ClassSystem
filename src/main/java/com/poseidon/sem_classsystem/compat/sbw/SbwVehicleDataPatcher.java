package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.CustomData;
import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData;
import com.atsuishio.superbwarfare.data.vehicle.VehicleData;
import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.world.phys.Vec2;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

// Patches Superb Warfare's CustomData.VEHICLE_DATA in memory right before SBW syncs datapacks to clients:
// 1. fcp:ural_grad: 30s reload (600t), 35 RPM, Type 63 Medium Rocket ammo (HE/AP/CM) with both
//    standard-range (v=18, g=0.122097) and short-range high-arc (v=8.4, g=0.122097) ammo overrides.
// 2. Cannon artillery (PLZ-05, FH-77BW, M109, Msta, 2S31): appends reduced-charge short-range
//    ammo overrides (v=7.5, g=0.06) directly inside existing "Main" AmmoType array + elevates max pitch
//    to 84 deg so high-arc firing works continuously from ~195m to ~937m without adding extra weapon slots.
public final class SbwVehicleDataPatcher {

    private static final Logger LOGGER = LoggerFactory.getLogger("sem_classsystem/sbw_patch");
    private static final String MARKER_SHORT_PROP = "_semcsShortCharge";

    private static final double CANNON_SHORT_VEL = 7.5D;
    private static final double CANNON_SHORT_GRAV = 0.06D;
    private static final float CANNON_HIGH_ARC_PITCH = 84.0F;

    private static final double GRAD_STD_VEL = 18.0D;
    private static final double GRAD_SHORT_VEL = 8.4D;
    private static final double GRAD_GRAV = 0.122097D;
    private static final float GRAD_HIGH_ARC_PITCH = 80.0F;

    private static final Set<String> CANNON_ARTY_IDS = Set.of(
            "superbwarfare:plz_05",
            "superbwarfare:fh_77bw",
            "fcp:m109",
            "fcp:msta",
            "fcp:2s31",
            "dragonrise_reforge:bkan1c"
    );

    private static volatile boolean fieldsResolved = false;
    private static Field fWeapons;
    private static Field fProcessedWeapons;

    private SbwVehicleDataPatcher() {}

    private static void resolveFields() {
        if (fieldsResolved) return;
        synchronized (SbwVehicleDataPatcher.class) {
            if (fieldsResolved) return;
            try {
                fWeapons = DefaultVehicleData.class.getDeclaredField("weapons");
                fWeapons.setAccessible(true);
            } catch (Throwable ignored) {}
            try {
                fProcessedWeapons = DefaultVehicleData.class.getDeclaredField("processedWeapons");
                fProcessedWeapons.setAccessible(true);
            } catch (Throwable ignored) {}
            fieldsResolved = true;
        }
    }

    @SuppressWarnings("unchecked")
    public static void patchAll() {
        resolveFields();
        if (fWeapons == null) return;
        int patched = 0;
        try {
            for (Map.Entry<String, DefaultVehicleData> entry : CustomData.VEHICLE_DATA.entrySet()) {
                String id = entry.getKey();
                DefaultVehicleData data = entry.getValue();
                if (id == null || data == null) continue;
                String lower = id.toLowerCase(Locale.ROOT);
                Object rawWeps = fWeapons.get(data);
                if (!(rawWeps instanceof Map<?, ?> map)) continue;
                Map<String, JsonObject> weapons = (Map<String, JsonObject>) map;

                boolean changed = false;
                if ("fcp:ural_grad".equals(lower)) {
                    changed = patchUralGrad(data, weapons);
                } else if ("dragonrise_reforge:m270".equals(lower)) {
                    raisePitchLimit(data, GRAD_HIGH_ARC_PITCH);
                    changed = true;
                } else if (CANNON_ARTY_IDS.contains(lower)) {
                    changed = patchCannonArtillery(data, weapons);
                }

                if (changed) {
                    if (fProcessedWeapons != null) {
                        fProcessedWeapons.set(data, null);
                    }
                    patched++;
                }
            }
            if (patched > 0) {
                VehicleData.dataCache.invalidateAll();
                GunData.DATA_CACHE.invalidateAll();
                LOGGER.info("Patched {} SBW/FCP artillery vehicle data definitions (Grad + short-range charges)", patched);
            }
        } catch (Throwable t) {
            LOGGER.warn("Failed patching SBW vehicle data: {}", t.toString());
        }
    }

    private static boolean patchUralGrad(DefaultVehicleData data, Map<String, JsonObject> weapons) {
        JsonObject main = weapons.get("Main");
        if (main == null) return false;
        if (main.has("_semcsGradPatched")) return false;

        main.addProperty("EmptyReloadTime", 600);
        main.addProperty("RPM", 60);
        main.addProperty("Velocity", GRAD_STD_VEL);
        main.addProperty("Gravity", GRAD_GRAV);
        main.addProperty("Name", "weapon.sem_classsystem.grad_he");
        main.addProperty("Icon", "superbwarfare:textures/overlay/vehicle/weapon/icons/medium_rocket.png");

        JsonArray ammoArr = new JsonArray();
        // Standard-range Type 63 rockets (keeps original Grad long range, v=18, g=0.122097)
        ammoArr.add(makeGradAmmo("superbwarfare:medium_rocket_he", "HE", "weapon.sem_classsystem.grad_he",
                GRAD_STD_VEL, 200.0D, 200.0D, 12.0D, 0, 0, false));
        ammoArr.add(makeGradAmmo("superbwarfare:medium_rocket_ap", "AP", "weapon.sem_classsystem.grad_ap",
                GRAD_STD_VEL, 500.0D, 100.0D, 5.0D, 0, 100, false));
        ammoArr.add(makeGradAmmo("superbwarfare:medium_rocket_cm", "CM", "weapon.sem_classsystem.grad_cm",
                GRAD_STD_VEL, 300.0D, 300.0D, 6.0D, 12, 0, false));

        // Short-range high-arc Type 63 rockets (v=8.4, g=0.122097 -> ~198m..578m high arc)
        ammoArr.add(makeGradAmmo("superbwarfare:medium_rocket_he", "HE", "weapon.sem_classsystem.grad_he_short",
                GRAD_SHORT_VEL, 200.0D, 200.0D, 12.0D, 0, 0, true));
        ammoArr.add(makeGradAmmo("superbwarfare:medium_rocket_ap", "AP", "weapon.sem_classsystem.grad_ap_short",
                GRAD_SHORT_VEL, 500.0D, 100.0D, 5.0D, 0, 100, true));
        ammoArr.add(makeGradAmmo("superbwarfare:medium_rocket_cm", "CM", "weapon.sem_classsystem.grad_cm_short",
                GRAD_SHORT_VEL, 300.0D, 300.0D, 6.0D, 12, 0, true));

        main.add("AmmoType", ammoArr);
        main.addProperty("_semcsGradPatched", true);

        raisePitchLimit(data, GRAD_HIGH_ARC_PITCH);
        return true;
    }

    private static JsonObject makeGradAmmo(String ammoItem, String shellType, String nameKey,
                                           double vel, double dmg, double expDmg, double expRad,
                                           int spreadAmount, int apDurability, boolean isShort) {
        JsonObject entry = new JsonObject();
        entry.addProperty("Ammo", ammoItem);
        JsonObject ov = new JsonObject();
        ov.addProperty("Name", nameKey);
        ov.addProperty("ShellType", shellType);
        ov.addProperty("Velocity", vel);
        ov.addProperty("Gravity", GRAD_GRAV);
        ov.addProperty("Damage", dmg);
        ov.addProperty("ExplosionDamage", expDmg);
        ov.addProperty("ExplosionRadius", expRad);
        if (spreadAmount > 0) {
            ov.addProperty("SpreadAmount", spreadAmount);
            ov.addProperty("SpreadAngle", 12);
        }
        if (apDurability > 0) {
            ov.addProperty("ApDurability", apDurability);
        }
        if (isShort) {
            ov.addProperty(MARKER_SHORT_PROP, true);
        }
        entry.add("Override", ov);
        return entry;
    }

    private static boolean patchCannonArtillery(DefaultVehicleData data, Map<String, JsonObject> weapons) {
        if (weapons.containsKey("Short")) return false; // e.g. Caesar already has dedicated Short slot
        JsonObject main = weapons.get("Main");
        if (main == null || !main.has("AmmoType")) return false;
        if (main.has("_semcsShortPatched")) return false;

        JsonElement rawAmmo = main.get("AmmoType");
        JsonArray ammoArr = new JsonArray();
        if (rawAmmo.isJsonArray()) {
            for (JsonElement el : rawAmmo.getAsJsonArray()) {
                ammoArr.add(el.deepCopy());
            }
        } else if (rawAmmo.isJsonPrimitive() || rawAmmo.isJsonObject()) {
            ammoArr.add(rawAmmo.deepCopy());
        } else {
            return false;
        }

        int origCount = ammoArr.size();
        if (origCount == 0) return false;

        // Append a reduced-charge short-range variant for each existing shell entry inside "Main"
        for (int i = 0; i < origCount; i++) {
            JsonElement el = ammoArr.get(i);
            String ammoId;
            JsonObject ov;
            if (el.isJsonPrimitive()) {
                ammoId = el.getAsString();
                ov = new JsonObject();
                // Copy base Main shell stats so Override preserves exact shell behavior
                copyIfPresent(main, ov, "Icon");
                copyIfPresent(main, ov, "ShellType");
                copyIfPresent(main, ov, "Damage");
                copyIfPresent(main, ov, "ExplosionDamage");
                copyIfPresent(main, ov, "ExplosionRadius");
                copyIfPresent(main, ov, "ApDurability");
                copyIfPresent(main, ov, "SpreadAmount");
                copyIfPresent(main, ov, "SpreadAngle");
            } else if (el.isJsonObject()) {
                JsonObject obj = el.getAsJsonObject();
                if (!obj.has("Ammo")) continue;
                ammoId = obj.get("Ammo").getAsString();
                ov = obj.has("Override") && obj.get("Override").isJsonObject()
                        ? obj.getAsJsonObject("Override").deepCopy()
                        : new JsonObject();
            } else {
                continue;
            }

            ov.addProperty("Velocity", CANNON_SHORT_VEL);
            ov.addProperty("Gravity", CANNON_SHORT_GRAV);
            ov.addProperty("Name", shortCannonNameKey(ammoId));
            ov.addProperty(MARKER_SHORT_PROP, true);

            JsonObject shortEntry = new JsonObject();
            shortEntry.addProperty("Ammo", ammoId);
            shortEntry.add("Override", ov);
            ammoArr.add(shortEntry);
        }

        main.add("AmmoType", ammoArr);
        main.addProperty("_semcsShortPatched", true);

        raisePitchLimit(data, CANNON_HIGH_ARC_PITCH);
        return true;
    }

    private static void copyIfPresent(JsonObject src, JsonObject dst, String key) {
        if (src.has(key) && !dst.has(key)) {
            dst.add(key, src.get(key).deepCopy());
        }
    }

    private static String shortCannonNameKey(String ammoId) {
        String s = ammoId.toLowerCase(Locale.ROOT);
        if (s.contains("_he")) return "weapon.sem_classsystem.cannon_he_short";
        if (s.contains("_cm")) return "weapon.sem_classsystem.cannon_cm_short";
        if (s.contains("_wp")) return "weapon.sem_classsystem.cannon_wp_short";
        return "weapon.sem_classsystem.cannon_ap_short";
    }

    private static void raisePitchLimit(DefaultVehicleData data, float minHighPitch) {
        Vec2 range = data.getTurretPitchRange();
        if (range != null && range.y < minHighPitch) {
            data.setTurretPitchRange(new Vec2(range.x, minHighPitch));
        }
        for (SeatInfo seat : data.seats()) {
            if (seat != null && !seat.weapons().isEmpty() && seat.getMaxPitch() < minHighPitch) {
                seat.setMaxPitch(minHighPitch);
            }
        }
    }
}
