package com.poseidon.sem_classsystem.compat.sbw;

import com.atsuishio.superbwarfare.data.CustomData;
import com.atsuishio.superbwarfare.data.DataLoader;
import com.atsuishio.superbwarfare.data.gun.GunData;
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData;
import com.atsuishio.superbwarfare.data.vehicle.VehicleData;
import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec2;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

// Patches Superb Warfare's CustomData.VEHICLE_DATA in memory right before SBW syncs datapacks to clients:
// 1. fcp:ural_grad: 30s reload (600t), 60 RPM, Type 63 Medium Rocket ammo (HE/AP/CM) with both
//    standard-range (v=18, g=0.122097) and short-range high-arc (v=8.4, g=0.122097) ammo overrides.
// 2. dragonrise_reforge:m270: upgrades weak small_rocket (42 exp dmg) to devastating 227mm GMLRS barrage
//    (ultimaratio:thundart_rocket when installed, else superbwarfare:medium_rocket), 90 RPM 12-rocket ripple,
//    heavy HE/AP/Cluster ammo with both standard-range and short-range high-arc charges.
// 3. DragonRise AA missiles (SPAA & aircraft still using old superbwarfare:ru_9m336_missile): upgrades to
//    sleek modern ultimaratio:mica (or superbwarfare:ru_9m100_missile) with higher lethality & blast radius.
// 4. Cannon artillery (PLZ-05, FH-77BW, M109, Msta, 2S31, Bkan 1C): appends reduced-charge short-range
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
    private static final float GRAD_HIGH_ARC_PITCH = 85.0F;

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
        boolean sawAlreadyPatched = false;
        try {
            for (Map.Entry<String, DefaultVehicleData> entry : CustomData.VEHICLE_DATA.entrySet()) {
                try {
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
                        if (!changed && weapons.get("Main") != null && weapons.get("Main").has("_semcsGradPatched")) {
                            sawAlreadyPatched = true;
                        }
                    } else if ("dragonrise_reforge:m270".equals(lower)) {
                        changed = patchDragonRiseM270(data, weapons);
                        JsonObject m270Wep = weapons.get("Rocket") != null ? weapons.get("Rocket") : weapons.get("Main");
                        if (!changed && m270Wep != null && m270Wep.has("_semcsM270Patched")) {
                            sawAlreadyPatched = true;
                        }
                    } else if ("ultimaratio:thundart".equals(lower)) {
                        changed = patchUrThundart(data, weapons);
                        if (!changed && weapons.get("Main") != null && weapons.get("Main").has("_semcsThundartPatched")) {
                            sawAlreadyPatched = true;
                        }
                    } else if (CANNON_ARTY_IDS.contains(lower)) {
                        changed = patchCannonArtillery(data, weapons);
                    }
                    if (lower.startsWith("dragonrise_reforge:")) {
                        if (patchDragonRiseAaMissiles(lower, weapons)) {
                            changed = true;
                        }
                    }

                    if (changed) {
                        if (fProcessedWeapons != null) {
                            fProcessedWeapons.set(data, null);
                        }
                        patched++;
                    }
                } catch (Throwable perEntry) {
                    LOGGER.warn("Skipped SBW vehicle data patch for {}: {}", entry.getKey(), perEntry.toString());
                }
            }
            if (patched > 0 || sawAlreadyPatched) {
                invalidateSbwCaches();
                if (patched > 0) {
                    LOGGER.info("Patched {} SBW/FCP/DragonRise vehicle data definitions (Grad, M270, AA missiles, short-range charges)", patched);
                }
            }
        } catch (Throwable t) {
            LOGGER.warn("Failed patching SBW vehicle data: {}", t.toString());
        }
    }

    private static void invalidateSbwCaches() {
        // Critical: IDBasedData.copy() reads DataLoader.JSON_OBJECT_CACHE; without invalidating it,
        // any vehicle touched before patchAll() keeps returning the unpatched pre-patch JsonObject!
        try {
            DataLoader.JSON_OBJECT_CACHE.invalidateAll();
        } catch (Throwable ignored) {}
        try {
            VehicleData.dataCache.invalidateAll();
        } catch (Throwable ignored) {}
        try {
            GunData.DATA_CACHE.invalidateAll();
        } catch (Throwable ignored) {}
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

    private static final double THUNDART_STD_VEL = 17.32D;
    private static final double THUNDART_STD_GRAV = 0.05D;
    private static final double THUNDART_MED_VEL = 12.0D;

    // Patches Ultima Ratio Thundart MLRS so it can fire BOTH flat-arc AND high-arc plunging barrages
    // across all distances (~100m..3000m+) with Ural Grad's crisp 60 RPM salvo interval (1 rocket/sec).
    private static boolean patchUrThundart(DefaultVehicleData data, Map<String, JsonObject> weapons) {
        JsonObject main = weapons.get("Main");
        if (main == null || main.has("_semcsThundartPatched")) {
            raisePitchLimit(data, GRAD_HIGH_ARC_PITCH);
            return false;
        }
        applyThundartWeaponPatch(main);
        raisePitchLimit(data, GRAD_HIGH_ARC_PITCH);
        return true;
    }

    // Pure helper so unit tests can verify Thundart weapon JSON patching (flat + high arc charges & 60 RPM).
    public static void applyThundartWeaponPatch(JsonObject main) {
        main.addProperty("RPM", 60);
        main.addProperty("EmptyReloadTime", 600);
        main.addProperty("Name", "weapon.sem_classsystem.thundart_he");

        JsonArray ammoArr = new JsonArray();
        // 1. Standard long-range charge (v=17.32, g=0.05 -> flat arc any range, high arc >= 1040m)
        ammoArr.add(makeThundartAmmo("weapon.sem_classsystem.thundart_he",
                THUNDART_STD_VEL, THUNDART_STD_GRAV, false));
        // 2. Medium-range high-arc charge (v=12.0, g=0.122097 -> high arc ~320m..1179m)
        ammoArr.add(makeThundartAmmo("weapon.sem_classsystem.thundart_he_med",
                THUNDART_MED_VEL, GRAD_GRAV, true));
        // 3. Short-range high-arc charge (v=8.4, g=0.122097 -> high arc ~100m..578m)
        ammoArr.add(makeThundartAmmo("weapon.sem_classsystem.thundart_he_short",
                GRAD_SHORT_VEL, GRAD_GRAV, true));

        main.add("AmmoType", ammoArr);
        main.addProperty("_semcsThundartPatched", true);
    }

    private static JsonObject makeThundartAmmo(String nameKey, double vel, double grav, boolean isShort) {
        JsonObject entry = new JsonObject();
        entry.addProperty("Ammo", "superbwarfare:medium_rocket_he");
        JsonObject ov = new JsonObject();
        ov.addProperty("Name", nameKey);
        ov.addProperty("ShellType", "HE");
        ov.addProperty("Projectile", "ultimaratio:thundart_rocket");
        ov.addProperty("Velocity", vel);
        ov.addProperty("Gravity", grav);
        ov.addProperty("Damage", 650.0D);
        ov.addProperty("ExplosionDamage", 650.0D);
        ov.addProperty("ExplosionRadius", 22.0D);
        if (isShort) {
            ov.addProperty(MARKER_SHORT_PROP, true);
        }
        entry.add("Override", ov);
        return entry;
    }

    private static boolean hasRegisteredEntity(String entityId) {
        ResourceLocation rl = ResourceLocation.tryParse(entityId);
        return rl != null && ForgeRegistries.ENTITY_TYPES.containsKey(rl);
    }

    // Pure helper choosing the best available modern projectile entity ID (unit-testable).
    public static String chooseUpgradedMlrsProjectile(boolean hasUrThundart) {
        return hasUrThundart ? "ultimaratio:thundart_rocket" : "superbwarfare:medium_rocket";
    }

    public static String chooseUpgradedAaMissileProjectile(boolean hasUrMica) {
        return hasUrMica ? "ultimaratio:mica" : "superbwarfare:ru_9m100_missile";
    }

    // Upgrades DragonRise M270 from weak small_rocket (42 exp dmg, radius 6) to a true
    // overwhelming 227mm GMLRS 12-pod barrage with heavy HE / AP / Cluster (14-bomblet) warheads
    // and both standard-range (~900m) and short-range high-arc (~200-580m) charges.
    private static boolean patchDragonRiseM270(DefaultVehicleData data, Map<String, JsonObject> weapons) {
        JsonObject rocket = weapons.get("Rocket");
        if (rocket == null) rocket = weapons.get("Main");
        if (rocket == null || rocket.has("_semcsM270Patched")) {
            raisePitchLimit(data, GRAD_HIGH_ARC_PITCH);
            return false;
        }

        boolean hasUrThundart = hasRegisteredEntity("ultimaratio:thundart_rocket");
        String projId = chooseUpgradedMlrsProjectile(hasUrThundart);
        applyM270WeaponPatch(rocket, projId, hasUrThundart);
        raisePitchLimit(data, GRAD_HIGH_ARC_PITCH);
        return true;
    }

    // Pure helper so unit tests can verify M270 weapon JSON transformation and projectile overrides directly.
    public static void applyM270WeaponPatch(JsonObject rocket, String projId, boolean hasUrThundart) {
        rocket.addProperty("Projectile", projId);
        rocket.addProperty("Magazine", 12);
        rocket.addProperty("EmptyReloadTime", 480);
        rocket.addProperty("RPM", 90);
        rocket.addProperty("Velocity", GRAD_STD_VEL);
        rocket.addProperty("Gravity", GRAD_GRAV);
        rocket.addProperty("Spread", 0.45D);
        rocket.addProperty("ProjectileLife", 1200);
        rocket.addProperty("Damage", 380.0D);
        rocket.addProperty("ExplosionDamage", 320.0D);
        rocket.addProperty("ExplosionRadius", 16.0D);
        rocket.addProperty("Name", "weapon.sem_classsystem.m270_he");
        rocket.addProperty("Icon", hasUrThundart
                ? "ultimaratio:textures/overlay/vehicle/weapon/icons/thundart_rocket.png"
                : "superbwarfare:textures/overlay/vehicle/weapon/icons/medium_rocket.png");
        rocket.addProperty("SoundRadius", 48);

        JsonArray shake = new JsonArray();
        shake.add(7);
        shake.add(7);
        shake.add(22);
        rocket.add("ShootShake", shake);

        JsonObject soundInfo = rocket.has("SoundInfo") && rocket.get("SoundInfo").isJsonObject()
                ? rocket.getAsJsonObject("SoundInfo") : new JsonObject();
        soundInfo.addProperty("Fire1P", "superbwarfare:medium_rocket_fire");
        soundInfo.addProperty("Fire3P", "superbwarfare:medium_rocket_fire");
        rocket.add("SoundInfo", soundInfo);

        JsonArray ammoArr = new JsonArray();
        // Standard-range 227mm GMLRS barrage (HE/AP/CM first, plus backward-compat small_rocket item
        // that still spawns the upgraded heavy 227mm GMLRS projectile via explicit Projectile override).
        ammoArr.add(makeMlrsAmmo("superbwarfare:medium_rocket_he", "HE", "weapon.sem_classsystem.m270_he",
                projId, GRAD_STD_VEL, 380.0D, 320.0D, 16.0D, 0, 0, false));
        ammoArr.add(makeMlrsAmmo("superbwarfare:medium_rocket_ap", "AP", "weapon.sem_classsystem.m270_ap",
                projId, GRAD_STD_VEL, 620.0D, 180.0D, 8.0D, 0, 120, false));
        ammoArr.add(makeMlrsAmmo("superbwarfare:medium_rocket_cm", "CM", "weapon.sem_classsystem.m270_cm",
                projId, GRAD_STD_VEL, 340.0D, 300.0D, 10.0D, 14, 0, false));
        ammoArr.add(makeMlrsAmmo("superbwarfare:small_rocket", "HE", "weapon.sem_classsystem.m270_he",
                projId, GRAD_STD_VEL, 380.0D, 320.0D, 16.0D, 0, 0, false));

        // Short-range high-arc 227mm GMLRS barrage (~105m..578m)
        ammoArr.add(makeMlrsAmmo("superbwarfare:medium_rocket_he", "HE", "weapon.sem_classsystem.m270_he_short",
                projId, GRAD_SHORT_VEL, 380.0D, 320.0D, 16.0D, 0, 0, true));
        ammoArr.add(makeMlrsAmmo("superbwarfare:medium_rocket_ap", "AP", "weapon.sem_classsystem.m270_ap_short",
                projId, GRAD_SHORT_VEL, 620.0D, 180.0D, 8.0D, 0, 120, true));
        ammoArr.add(makeMlrsAmmo("superbwarfare:medium_rocket_cm", "CM", "weapon.sem_classsystem.m270_cm_short",
                projId, GRAD_SHORT_VEL, 340.0D, 300.0D, 10.0D, 14, 0, true));
        ammoArr.add(makeMlrsAmmo("superbwarfare:small_rocket", "HE", "weapon.sem_classsystem.m270_he_short",
                projId, GRAD_SHORT_VEL, 380.0D, 320.0D, 16.0D, 0, 0, true));

        rocket.add("AmmoType", ammoArr);
        rocket.addProperty("_semcsM270Patched", true);
    }

    // Upgrades DragonRise SPAA & aircraft weapons still firing the old weak superbwarfare:ru_9m336_missile
    // to sleek modern ultimaratio:mica (or superbwarfare:ru_9m100_missile) with stronger blast & warhead power.
    private static boolean patchDragonRiseAaMissiles(String vehicleIdLower, Map<String, JsonObject> weapons) {
        boolean anyChanged = false;
        String modernMissile = chooseUpgradedAaMissileProjectile(hasRegisteredEntity("ultimaratio:mica"));
        boolean isGroundAa = vehicleIdLower.contains("flarak") || vehicleIdLower.contains("tunguska")
                || vehicleIdLower.contains("625e") || vehicleIdLower.contains("zsu234")
                || vehicleIdLower.contains("2s38");

        for (JsonObject wep : weapons.values()) {
            if (wep == null || wep.has("_semcsDrAaPatched")) continue;
            if (!wep.has("Projectile") || !wep.get("Projectile").isJsonPrimitive()) continue;
            String proj = wep.get("Projectile").getAsString().toLowerCase(Locale.ROOT);
            if (!"superbwarfare:ru_9m336_missile".equals(proj)) continue;

            wep.addProperty("Projectile", modernMissile);
            double curDmg = readJsonDouble(wep, "Damage");
            double curExpDmg = readJsonDouble(wep, "ExplosionDamage");
            double curExpRad = readJsonDouble(wep, "ExplosionRadius");
            double minDmg = isGroundAa ? 380.0D : 480.0D;
            double minExpDmg = isGroundAa ? 240.0D : 220.0D;
            double minExpRad = isGroundAa ? 8.0D : 9.0D;
            if (curDmg < minDmg) wep.addProperty("Damage", minDmg);
            if (curExpDmg < minExpDmg) wep.addProperty("ExplosionDamage", minExpDmg);
            if (curExpRad < minExpRad) wep.addProperty("ExplosionRadius", minExpRad);
            wep.addProperty("_semcsDrAaPatched", true);
            anyChanged = true;
        }
        return anyChanged;
    }

    private static JsonObject makeGradAmmo(String ammoItem, String shellType, String nameKey,
                                           double vel, double dmg, double expDmg, double expRad,
                                           int spreadAmount, int apDurability, boolean isShort) {
        return makeMlrsAmmo(ammoItem, shellType, nameKey, null, vel, dmg, expDmg, expRad,
                spreadAmount, apDurability, isShort);
    }

    private static JsonObject makeMlrsAmmo(String ammoItem, String shellType, String nameKey,
                                           String projId, double vel, double dmg, double expDmg, double expRad,
                                           int spreadAmount, int apDurability, boolean isShort) {
        JsonObject entry = new JsonObject();
        entry.addProperty("Ammo", ammoItem);
        JsonObject ov = new JsonObject();
        ov.addProperty("Name", nameKey);
        ov.addProperty("ShellType", shellType);
        if (projId != null && !projId.isEmpty()) {
            ov.addProperty("Projectile", projId);
        }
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
                if (!obj.has("Ammo") || !obj.get("Ammo").isJsonPrimitive()) continue;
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

    private static double readJsonDouble(JsonObject obj, String key) {
        if (!obj.has(key) || !obj.get(key).isJsonPrimitive()) return 0.0D;
        var prim = obj.get(key).getAsJsonPrimitive();
        if (prim.isNumber()) return prim.getAsDouble();
        try {
            return Double.parseDouble(prim.getAsString());
        } catch (NumberFormatException ignored) {
            return 0.0D;
        }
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
