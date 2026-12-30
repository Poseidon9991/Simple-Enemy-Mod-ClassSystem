// Config package - defines every key in sem_classsystem-server.toml
package com.poseidon.sem_classsystem.config;

// Faction axis (RU/US/PMC) -> attribute values
import com.poseidon.sem_classsystem.faction.UnitClass;
// Weapon-class axis (SMG/Rifle/Shotgun/Sniper/HeavyMG) -> combat tuning
import com.poseidon.sem_classsystem.faction.WeaponClass;
// Forge's builder class used to describe config keys, defaults, ranges and comments
import net.minecraftforge.common.ForgeConfigSpec;
// Lets us call registerConfig() on the currently-loading mod container
import net.minecraftforge.fml.ModLoadingContext;
// Enum of config types: COMMON / CLIENT / SERVER (we use SERVER = per-world file)
import net.minecraftforge.fml.config.ModConfig;

// EnumMap is a fast Map specialised for enum keys
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public class ClassSystemConfig {

    // Split into 3 focused config specs under config/sem_classsystem/:
    //   common.toml - gameplay, raids, claims, needs, garrisons, compat
    //   combat.toml - per-faction attributes & per-class combat tuning
    //   tanya.toml  - Imperial Aerial Mage flight, barrier & spell artillery
    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();
    private static final ForgeConfigSpec.Builder COMBAT_BUILDER = new ForgeConfigSpec.Builder();
    private static final ForgeConfigSpec.Builder TANYA_BUILDER = new ForgeConfigSpec.Builder();
    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec COMBAT_SPEC;
    public static final ForgeConfigSpec TANYA_SPEC;

    // faction -> its 4 attribute values  (phase 1)
    private static final Map<UnitClass, Entry> ENTRIES = new EnumMap<>(UnitClass.class);
    // weapon class -> its combat tuning values (phase 2)
    private static final Map<WeaponClass, ClassEntry> CLASS_ENTRIES = new EnumMap<>(WeaponClass.class);
    // faction -> whether village defenders (golems, guard mods) ignore it
    private static final Map<UnitClass, ForgeConfigSpec.BooleanValue> DEFENDER_IGNORE =
            new EnumMap<>(UnitClass.class);
    // BHQ recruit table price (assigned inside the static block below)
    private static ForgeConfigSpec.IntValue BHQ_RECRUIT_PRICE;
    private static ForgeConfigSpec.IntValue MAX_OWNED_UNITS;
    // Night raid knobs ([night_raids] section)
    private static ForgeConfigSpec.BooleanValue NIGHT_RAIDS_ENABLED;
    private static ForgeConfigSpec.DoubleValue NIGHT_RAID_CHANCE;
    private static ForgeConfigSpec.IntValue NIGHT_RAID_MIN;
    private static ForgeConfigSpec.IntValue NIGHT_RAID_MAX;
    private static ForgeConfigSpec.DoubleValue NIGHT_RAID_SIZE_MULTIPLIER;
    private static ForgeConfigSpec.DoubleValue NIGHT_RAID_DISTANCE;
    private static ForgeConfigSpec.DoubleValue NIGHT_RAID_CLAIM_BUFFER;
    private static ForgeConfigSpec.BooleanValue NIGHT_RAID_AIRDROP_ENABLED;
    private static ForgeConfigSpec.IntValue NIGHT_RAID_WARN_TICKS;
    // Global walk-speed nerf applied on top of every faction's speed value
    private static ForgeConfigSpec.DoubleValue GLOBAL_WALK_SPEED;
    // Map chunk claims: per-player cap ([map] section, Xaero integration)
    private static ForgeConfigSpec.IntValue MAX_CLAIMED_CHUNKS;
    // Whether a new claim must touch an existing claim of the same player
    private static ForgeConfigSpec.BooleanValue REQUIRE_CONTIGUOUS_CLAIMS;

    // ---- [needs]: hunger / energy / morale for owned units ------------
    private static ForgeConfigSpec.BooleanValue NEEDS_ENABLED;
    private static ForgeConfigSpec.IntValue HUNGER_DRAIN_TICKS;
    private static ForgeConfigSpec.IntValue ENERGY_DRAIN_TICKS;
    private static ForgeConfigSpec.DoubleValue COMBAT_DRAIN_MULTIPLIER;
    private static ForgeConfigSpec.DoubleValue BHQ_DRAIN_MULTIPLIER;
    private static ForgeConfigSpec.IntValue SLEEP_ENERGY_TICKS;
    private static ForgeConfigSpec.IntValue STARVE_DAMAGE_TICKS;
    private static ForgeConfigSpec.IntValue NEEDS_SEARCH_RADIUS;
    private static ForgeConfigSpec.IntValue SLEEP_HEAL_TICKS;
    private static ForgeConfigSpec.BooleanValue NEEDS_BARKS;
    private static ForgeConfigSpec.BooleanValue AMMO_RESUPPLY;
    private static ForgeConfigSpec.BooleanValue OFFLINE_REPORT;

    private static ForgeConfigSpec.BooleanValue LOOT_PICKUP;

    // ---- [loadout]: unit armor policy ----------------------------------
    private static ForgeConfigSpec.BooleanValue UNIFORM_FACTION_ARMOR;

    // ---- [vdf]: Village Defense Force garrison + militia tuning --------
    private static ForgeConfigSpec.BooleanValue VDF_ENABLED;
    private static ForgeConfigSpec.IntValue VDF_GARRISON_SIZE;
    private static ForgeConfigSpec.DoubleValue VDF_PATROL_RADIUS;
    private static ForgeConfigSpec.DoubleValue VDF_ARMOR_DROP_CHANCE;
    private static ForgeConfigSpec.BooleanValue VDF_NIGHT_WATCH;

    // ---- [tanya_armor]: Imperial Aerial Mage flight, barrier & spell bullets ----
    private static ForgeConfigSpec.DoubleValue TANYA_FLIGHT_MINUTES;
    private static ForgeConfigSpec.IntValue TANYA_RECHARGE_PER_TICK;
    private static ForgeConfigSpec.DoubleValue TANYA_BOOST_FLIGHT_SPEED;
    private static ForgeConfigSpec.IntValue TANYA_BOOST_DRAIN_PER_TICK;
    private static ForgeConfigSpec.IntValue TANYA_BARRIER_DRAIN_PER_TICK;
    private static ForgeConfigSpec.DoubleValue TANYA_BARRIER_DAMAGE_REDUCTION;
    private static ForgeConfigSpec.DoubleValue TANYA_BARRIER_MANA_PER_DAMAGE;
    private static ForgeConfigSpec.IntValue TANYA_SPELL_BULLET_MANA_COST;
    private static ForgeConfigSpec.DoubleValue TANYA_SPELL_BULLET_DAMAGE_MULT;
    private static ForgeConfigSpec.DoubleValue TANYA_SPELL_BULLET_VELOCITY_MULT;
    private static ForgeConfigSpec.DoubleValue TANYA_SPELL_BULLET_BLAST_RADIUS;
    private static ForgeConfigSpec.IntValue TANYA_ARTILLERY_CAST_TICKS;
    private static ForgeConfigSpec.IntValue TANYA_ARTILLERY_MANA_COST;
    private static ForgeConfigSpec.DoubleValue TANYA_ARTILLERY_MANA_COST_MULT;
    private static ForgeConfigSpec.IntValue TANYA_ARTILLERY_COOLDOWN_TICKS;
    private static ForgeConfigSpec.DoubleValue TANYA_ARTILLERY_COOLDOWN_MULT;
    private static ForgeConfigSpec.DoubleValue TANYA_ARTILLERY_DAMAGE_MULT;
    private static ForgeConfigSpec.DoubleValue TANYA_ARTILLERY_BLAST_DAMAGE;
    private static ForgeConfigSpec.DoubleValue TANYA_ARTILLERY_BLAST_RADIUS;
    private static ForgeConfigSpec.DoubleValue TANYA_ARTILLERY_BLAST_POWER;
    private static ForgeConfigSpec.DoubleValue TANYA_ARTILLERY_ULTIMATE_SCALE;
    private static ForgeConfigSpec.BooleanValue TANYA_ARTILLERY_BREAK_BLOCKS;

    // ---- [terrorist_spawning]: Desert patrols & global night raids -----
    private static ForgeConfigSpec.BooleanValue TERRORIST_NATURAL_SPAWNS_ENABLED;
    private static ForgeConfigSpec.BooleanValue TERRORIST_RAID_ENABLED;
    private static ForgeConfigSpec.DoubleValue TERRORIST_ARMOR_DROP_CHANCE;

    // ---- [superbwarfare]: Soft-dep SBW ground vehicles, mortars & AT -----
    private static ForgeConfigSpec.BooleanValue SBW_OWNED_ENABLED;
    private static ForgeConfigSpec.BooleanValue SBW_HOSTILE_WEAPONS_ENABLED;
    private static ForgeConfigSpec.BooleanValue SBW_HOSTILE_MORTARS_ENABLED;
    private static ForgeConfigSpec.BooleanValue SBW_HOSTILE_VEHICLES_ENABLED;
    private static ForgeConfigSpec.BooleanValue SBW_HOSTILE_BOARD_ABANDONED;
    private static ForgeConfigSpec.IntValue SBW_LAUNCHER_LOCK_TICKS;
    private static ForgeConfigSpec.DoubleValue SBW_AT_ENGAGE_RANGE;
    private static ForgeConfigSpec.DoubleValue SBW_AA_RANGE;
    private static ForgeConfigSpec.BooleanValue SBW_MUTE_RADAR_DETECT_SOUND;
    private static ForgeConfigSpec.DoubleValue SBW_MORTAR_FRIENDLY_SAFE_RADIUS;
    private static ForgeConfigSpec.DoubleValue SBW_VEHICLE_BAILOUT_HP_FRAC;
    private static ForgeConfigSpec.DoubleValue SBW_MORTAR_MAX_RANGE;
    private static ForgeConfigSpec.DoubleValue SBW_TYPE63_MAX_RANGE;
    private static ForgeConfigSpec.DoubleValue SBW_ARTILLERY_MAX_RANGE;
    private static ForgeConfigSpec.BooleanValue SBW_AUTO_PARK_AT_DEPOT;
    private static ForgeConfigSpec.BooleanValue SBW_DEPOT_PARK_QUEUE_WHEN_BUSY;
    private static ForgeConfigSpec.BooleanValue SBW_VEHICLE_TREE_FELLING;
    private static ForgeConfigSpec.BooleanValue SBW_VEHICLE_TREE_EXEMPT_GIANT;
    private static ForgeConfigSpec.BooleanValue SBW_ANIMATED_BOARDING;
    private static ForgeConfigSpec.BooleanValue PERF_UNIT_LOD_ENABLED;
    private static ForgeConfigSpec.IntValue PERF_UNIT_LOD_NEAR;
    private static ForgeConfigSpec.IntValue PERF_UNIT_LOD_FAR;
    private static ForgeConfigSpec.IntValue PERF_UNIT_LOD_MID_STRIDE;
    private static ForgeConfigSpec.IntValue PERF_UNIT_LOD_FAR_STRIDE;
    private static ForgeConfigSpec.IntValue PERF_UNIT_LOD_WAKE_TICKS;
    private static ForgeConfigSpec.BooleanValue PERF_CLIENT_VEHICLE_SIM_LOD;
    private static ForgeConfigSpec.IntValue PERF_CLIENT_VEHICLE_FAR_SIM_DIST;
    private static ForgeConfigSpec.BooleanValue PERF_EMBEDDIUM_VEHICLE_CULL;
    private static ForgeConfigSpec.IntValue PERF_TACZ_ATTACHMENT_LOD_DIST;
    private static ForgeConfigSpec.BooleanValue SBW_HOSTILE_DRONES_ENABLED;
    private static ForgeConfigSpec.DoubleValue SBW_DRONE_MAX_RANGE;
    private static ForgeConfigSpec.BooleanValue SBW_HOSTILE_HELICOPTERS_ENABLED;
    private static ForgeConfigSpec.DoubleValue SBW_HELI_CRUISE_AGL;
    private static ForgeConfigSpec.DoubleValue SBW_HELI_ENGAGE_RANGE;
    private static ForgeConfigSpec.IntValue SBW_HELI_IDLE_LAND_SECONDS;
    private static ForgeConfigSpec.BooleanValue SBW_HOSTILE_AIRPLANES_ENABLED;
    private static ForgeConfigSpec.BooleanValue SBW_HOSTILE_SHIPS_ENABLED;
    private static ForgeConfigSpec.BooleanValue SBW_HOSTILE_COMBINED_ARMS_ENABLED;
    private static ForgeConfigSpec.DoubleValue SBW_PLANE_CRUISE_AGL;
    private static ForgeConfigSpec.DoubleValue SBW_PLANE_ENGAGE_RANGE;
    private static ForgeConfigSpec.DoubleValue SBW_PLANE_CAS_RANGE;
    private static ForgeConfigSpec.BooleanValue SBW_AIRCRAFT_COUNTERMEASURES_ENABLED;
    private static ForgeConfigSpec.DoubleValue SBW_AIRCRAFT_MAX_SINGLE_HIT_FRACTION;
    private static ForgeConfigSpec.DoubleValue SBW_HOSTILE_VEHICLE_CHANCE;
    private static ForgeConfigSpec.DoubleValue SBW_HOSTILE_HELI_CHANCE;
    private static ForgeConfigSpec.DoubleValue SBW_HOSTILE_PLANE_CHANCE;
    private static ForgeConfigSpec.DoubleValue SBW_HOSTILE_SHIP_CHANCE;
    private static ForgeConfigSpec.DoubleValue SBW_HOSTILE_MORTAR_CHANCE;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_RU_GROUND;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_US_GROUND;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_TERRORIST_GROUND;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_RU_HELI;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_US_HELI;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_TERRORIST_HELI;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_RU_PLANE;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_US_PLANE;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_TERRORIST_PLANE;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_RU_SHIP;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_US_SHIP;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_TERRORIST_SHIP;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_POOL_MORTAR;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_TANK;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_ARTILLERY;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_SPAA;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_IFV;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_ATTACK_HELI;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_TRANSPORT_HELI;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_PLANE_ATTACK;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_PLANE_FIGHTER;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_PLANE_GUNSHIP;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_PLANE_TRANSPORT;
    private static ForgeConfigSpec.ConfigValue<List<? extends String>> SBW_ROLE_SHIP;

    // static {} runs once at class load - defines ALL keys before register()
    static {

        // ================= COMBAT CONFIG: per-faction attributes =================
        for (UnitClass unitClass : UnitClass.values()) {
            COMBAT_BUILDER.push(unitClass.configSection());
            COMBAT_BUILDER.comment(unitClass.comment());

            Entry entry = new Entry(
                    COMBAT_BUILDER.comment("Max Health for " + unitClass.displayName() + " units")
                            .defineInRange("health", factionHealthDefault(unitClass), 1.0, 200.0),
                    COMBAT_BUILDER.comment("Walk Speed for " + unitClass.displayName() + " units")
                            .defineInRange("speed", factionSpeedDefault(unitClass), 0.05, 1.5),
                    COMBAT_BUILDER.comment("Detection Range for " + unitClass.displayName() + " units")
                            .defineInRange("detectionRange", factionRangeDefault(unitClass), 32.0, 384.0),
                    COMBAT_BUILDER.comment("Accuracy multiplier (lower = tighter; stacks with [class_tuning])")
                            .defineInRange("accuracySpreadMultiplier", factionSpreadDefault(unitClass), 0.0, 10.0)
            );

            ENTRIES.put(unitClass, entry);
            COMBAT_BUILDER.pop();
        }

        // ================= COMBAT CONFIG: per-class combat tuning =================
        COMBAT_BUILDER.push("class_tuning");
        COMBAT_BUILDER.comment(
                "Per-weapon-class combat behaviour.",
                "accuracySpreadMultiplier: bullet spread scale (lower = more accurate)",
                "rangeFalloffMultiplier: how fast accuracy worsens with distance (higher = worse at range)",
                "burstLengthMultiplier: shots per burst scale (min 1 shot always)",
                "cooldownMultiplier: pause between bursts scale (lower = higher fire rate)",
                "engageDistance: preferred fighting distance in blocks",
                "shootDistanceMultiplier: max firing range scale",
                "approachSpeedMultiplier: movement speed while advancing",
                "crouchWhileFiring / crouchSpreadMultiplier: kneel & tighten spread while firing",
                "tacticalPatienceMultiplier: no-LoS wait before flanking (lower = flanks sooner)",
                "tacticalFlankDurationMultiplier / tacticalRushSpeedMultiplier / tacticalForcedRush: flank & rush behaviour",
                "tacticalRetreatHealthMultiplier: low-HP cover threshold scale (higher = hides sooner)",
                "tacticalCloseRangeMultiplier / tacticalKiteDistance: CQB range & keep-away distance",
                "proneDistance / sidearmDrawDistance / sidearmReturnDistance: prone range & backup pistol swap");

        for (WeaponClass cls : WeaponClass.values()) {
            COMBAT_BUILDER.push(cls.configKey());

            ClassEntry entry = new ClassEntry(
                    COMBAT_BUILDER.define("nickname", cls.defaultNickname()),
                    COMBAT_BUILDER.defineInRange("accuracySpreadMultiplier", classSpreadDefault(cls), 0.0, 10.0),
                    COMBAT_BUILDER.defineInRange("rangeFalloffMultiplier", classFalloffDefault(cls), 0.0, 20.0),
                    COMBAT_BUILDER.defineInRange("burstLengthMultiplier", classBurstDefault(cls), 0.0, 20.0),
                    COMBAT_BUILDER.defineInRange("cooldownMultiplier", classCooldownDefault(cls), 0.0, 20.0),
                    COMBAT_BUILDER.defineInRange("engageDistance", classEngageDefault(cls), 2.0, 384.0),
                    COMBAT_BUILDER.defineInRange("shootDistanceMultiplier", classShootDefault(cls), 0.1, 5.0),
                    COMBAT_BUILDER.defineInRange("approachSpeedMultiplier", classApproachDefault(cls), 0.3, 3.0),
                    COMBAT_BUILDER.define("crouchWhileFiring", classCrouchDefault(cls)),
                    COMBAT_BUILDER.defineInRange("crouchSpreadMultiplier", 0.8, 0.05, 2.0),
                    COMBAT_BUILDER.defineInRange("tacticalPatienceMultiplier", classPatienceDefault(cls), 0.05, 10.0),
                    COMBAT_BUILDER.defineInRange("tacticalFlankDurationMultiplier", classFlankDurationDefault(cls), 0.1, 10.0),
                    COMBAT_BUILDER.defineInRange("tacticalRushSpeedMultiplier", classRushSpeedDefault(cls), 0.3, 3.0),
                    COMBAT_BUILDER.define("tacticalForcedRush", classForcedRushDefault(cls)),
                    COMBAT_BUILDER.defineInRange("tacticalRetreatHealthMultiplier", classRetreatHealthDefault(cls), 0.1, 3.0),
                    COMBAT_BUILDER.defineInRange("tacticalCloseRangeMultiplier", classCloseRangeDefault(cls), 0.3, 4.0),
                    COMBAT_BUILDER.defineInRange("tacticalKiteDistance", classKiteDistanceDefault(cls), 0.0, 96.0),
                    COMBAT_BUILDER.defineInRange("proneDistance", classProneDistanceDefault(cls), 0.0, 200.0),
                    COMBAT_BUILDER.defineInRange("sidearmDrawDistance", classSidearmDrawDefault(cls), 0.0, 64.0),
                    COMBAT_BUILDER.defineInRange("sidearmReturnDistance", classSidearmReturnDefault(cls), 0.0, 96.0)
            );

            CLASS_ENTRIES.put(cls, entry);
            COMBAT_BUILDER.pop();
        }
        COMBAT_BUILDER.pop();   // close [class_tuning]

        // ================= GENERAL: global unit tweaks =================
        BUILDER.push("general");
        BUILDER.comment(
                "Global multiplier applied to every faction's Walk Speed",
                "attribute on top of its per-faction value. SEM units ship",
                "with 0.27-0.30 which makes them jog everywhere; 0.78 brings",
                "them down to a believable soldier pace. 1.0 = SEM default,",
                "lower = slower, higher = faster.");
        GLOBAL_WALK_SPEED = BUILDER
                .comment("Global walk speed multiplier for ALL units")
                .defineInRange("walkSpeedMultiplier", 0.78, 0.2, 2.0);
        MAX_OWNED_UNITS = BUILDER
                .comment("Maximum units a single player may own, counted",
                        "across every dimension. Recruitment is refused past",
                        "the limit on all paths (both recruit tables and",
                        "SEM's interact-to-recruit). 0 = unlimited.")
                .defineInRange("maxOwnedUnits", 32, 0, 512);
        BUILDER.pop();   // close [general]

        // ================= COMPAT: other-mod defender behaviour =================
        BUILDER.push("compat");
        BUILDER.comment(
                "Relationship between SEM units and 'village defender' mobs",
                "(iron golems, snow golems, guard mods like Guard Villagers).",
                "SEM units extend Monster, so defenders attack ALL of them by",
                "default - including your own recruited PMC soldiers.",
                "true = defenders of the sem_classsystem:unit_defenders entity tag",
                "will never target that faction. Other mobs (zombies etc.) are",
                "unaffected - they still fight units normally.");

        for (UnitClass unitClass : UnitClass.values()) {
            // PMC + BHQ default to true: recruited allies should not be
            // attacked by the player's own village. VDF is the village's
            // own militia - golems must never turn on them. RU/US stay hostile.
            boolean def = unitClass == UnitClass.PMC_UNIT || unitClass == UnitClass.BHQ_UNIT
                    || unitClass == UnitClass.VDF_UNIT;
            // RU_UNIT -> "RU" -> key "defendersIgnoreRU" etc.
            String key = "defendersIgnore" + unitClass.name().split("_")[0];
            DEFENDER_IGNORE.put(unitClass, BUILDER.comment(
                    "Village defenders ignore " + unitClass.displayName() + " units")
                    .define(key, def));
        }
        BUILDER.pop();   // close [compat]

        // ================= LOADOUT: unit armor policy ====================
        BUILDER.push("loadout");
        BUILDER.comment(
                "Unit armor loadouts. true = every unit wears its faction's",
                "own armor set (BHQ keeps its cap/helmet variation; VDF",
                "always wears the Village Warden set). false = legacy",
                "per-class gear: campers wear the Camper recon set,",
                "suppressors the Suppressor juggernaut set, demolishers the",
                "Demolisher EOD set, and BHQ classes their SF911/GRK/RAF",
                "kits. Class sets stay craftable for players either way.");
        UNIFORM_FACTION_ARMOR = BUILDER
                .comment("Dress every unit in its faction armor set")
                .define("uniformFactionArmor", true);
        BUILDER.pop();   // close [loadout]

        // ================= BHQ recruit table =================
        BUILDER.push("bhq_recruit");
        BUILDER.comment(
                "BHQ Recruit Table settings. The table hires BHQ operators -",
                "elite units with better stats than plain PMCs, so they cost",
                "more. The recruit ITEM itself is shared with SEM's table",
                "(MiscConfig.recruitItem - emerald by default).");
        BHQ_RECRUIT_PRICE = BUILDER
                .comment("Amount of the recruit item required to hire a BHQ operator")
                .defineInRange("price", 32, 1, 64);
        BUILDER.pop();   // close [bhq_recruit]

        // ================= VDF (Village Defense Force) =================
        BUILDER.push("vdf");
        BUILDER.comment(
                "Village Defense Force: a village militia garrison that",
                "spawns once when a village's first villager arrives, patrols",
                "between POIs, answers pillager raids, and fights monsters",
                "plus RU/US intruders. Neutral to players, PMC and BHQ.",
                "Unrecruitable, inventory-free, unlimited ammo.");
        VDF_ENABLED = BUILDER
                .comment("Enable VDF village garrisons")
                .define("enabled", true);
        VDF_GARRISON_SIZE = BUILDER
                .comment("Militia units spawned per village garrison")
                .defineInRange("garrisonSize", 3, 0, 12);
        VDF_PATROL_RADIUS = BUILDER
                .comment("How far from the village bell militia may patrol/chase")
                .defineInRange("patrolRadius", 64.0, 16.0, 256.0);
        VDF_ARMOR_DROP_CHANCE = BUILDER
                .comment("Chance each VDF armor piece drops on militia death")
                .defineInRange("armorDropChance", 0.03, 0.0, 1.0);
        VDF_NIGHT_WATCH = BUILDER
                .comment("Militia take watch posts near beds at night and",
                        "shelter from rain instead of day-patrolling")
                .define("nightWatch", true);
        BUILDER.pop();   // close [vdf]

        // ================= NIGHT RAIDS =================
        BUILDER.push("night_raids");
        BUILDER.comment(
                "Night ambush raids: once per night each player rolls",
                "chancePerNight; on success a hostile RU, US, or Insurgent force",
                "spawns outside player chunk claims and attacks in waves.",
                "Defending the raid calls in a supply airdrop reward.");
        NIGHT_RAIDS_ENABLED = BUILDER
                .comment("Enable night raid ambush events")
                .define("enabled", true);
        NIGHT_RAID_CHANCE = BUILDER
                .comment("Raid chance per night per player (0.35 = ~1 in 3 nights)")
                .defineInRange("chancePerNight", 0.35, 0.0, 1.0);
        NIGHT_RAID_MIN = BUILDER
                .comment("Base smallest raid squad size (scaled by squadSizeMultiplier)")
                .defineInRange("squadSizeMin", 3, 1, 32);
        NIGHT_RAID_MAX = BUILDER
                .comment("Base largest raid squad size (scaled by squadSizeMultiplier)")
                .defineInRange("squadSizeMax", 6, 1, 32);
        NIGHT_RAID_SIZE_MULTIPLIER = BUILDER
                .comment("Multiplier applied to rolled raid squad size (2.5 = 2-3x larger raids: ~8-15 raiders)")
                .defineInRange("squadSizeMultiplier", 2.5, 1.0, 5.0);
        NIGHT_RAID_DISTANCE = BUILDER
                .comment("Minimum spawn distance in blocks from players (80.0 = 5 chunks; raids roll 5-8 chunks away)")
                .defineInRange("spawnDistance", 80.0, 64.0, 160.0);
        NIGHT_RAID_CLAIM_BUFFER = BUILDER
                .comment("Minimum blocks outside a player's claimed chunks raids spawn (56.0 = 3.5 chunks)")
                .defineInRange("claimEdgeBuffer", 56.0, 24.0, 112.0);
        NIGHT_RAID_AIRDROP_ENABLED = BUILDER
                .comment("Drop a supply crate airdrop with guns, ammo, food and gear upon defeating a raid")
                .define("airdropEnabled", true);
        NIGHT_RAID_WARN_TICKS = BUILDER
                .comment("Early warning before a scheduled raid strikes, in",
                        "ticks. Only fires if a manned Guard Post sits inside",
                        "the player's claimed chunks - the post's watchman",
                        "overhears the inbound patrol's chatter.",
                        "1200 = ~60 seconds. 0 = no early warning.")
                .defineInRange("earlyWarningTicks", 1200, 0, 12000);
        BUILDER.pop();   // close [night_raids]

        // ================= MAP / CHUNK CLAIMS (Xaero World Map) =================
        BUILDER.push("map");
        BUILDER.comment(
                "Chunk claims and map command integration. When Xaero's World",
                "Map is installed, units appear as markers and players can",
                "claim chunks from the map's right-click menu, then post",
                "recruited PMC/BHQ units to guard or patrol them. The mod runs",
                "fine without Xaero - the claims and duty packets still work,",
                "only the map UI is absent.");
        MAX_CLAIMED_CHUNKS = BUILDER
                .comment("Maximum chunks a single player may claim per dimension")
                .defineInRange("maxClaimedChunks", 64, 1, 1024);
        REQUIRE_CONTIGUOUS_CLAIMS = BUILDER
                .comment("New claims must share an edge with one of the",
                        "player's existing claims in that dimension - the",
                        "first claim in a dimension is always allowed.",
                        "Unclaiming is never blocked; orphaned claims are legal.")
                .define("requireContiguousClaims", true);
        BUILDER.pop();   // close [map]

        // ================= UNIT NEEDS (hardcore survival mode) =================
        BUILDER.push("needs");
        BUILDER.comment(
                "Unit needs system for OWNED units (recruited PMC + BHQ).",
                "enabled = false keeps today's behaviour: units never get",
                "hungry or tired. enabled = true turns on hardcore mode:",
                "hunger (auto-eat from inventory or a stockpile container in",
                "your claimed chunks, starve to death when empty), energy",
                "(sleep on a bed inside your claims - day or night, only",
                "while out of combat) and morale (low morale = worse aim",
                "and a chance to break for cover when hurt).",
                "RU/US field units are never affected. BHQ operators drain",
                "slower - elite conditioning is part of what you pay for.");
        NEEDS_ENABLED = BUILDER
                .comment("Enable hunger/energy/morale for owned units")
                .define("enabled", false);
        HUNGER_DRAIN_TICKS = BUILDER
                .comment("Ticks per -1 hunger (20 hunger max).",
                        "3600 = a meal lasts ~60 minutes real time.")
                .defineInRange("hungerDrainTicks", 3600, 200, 72000);
        ENERGY_DRAIN_TICKS = BUILDER
                .comment("Ticks per -1 energy (20 energy max) while awake.")
                .defineInRange("energyDrainTicks", 2400, 200, 72000);
        COMBAT_DRAIN_MULTIPLIER = BUILDER
                .comment("Needs drain this much faster while the unit has",
                        "a live combat target.")
                .defineInRange("combatDrainMultiplier", 2.0, 1.0, 10.0);
        BHQ_DRAIN_MULTIPLIER = BUILDER
                .comment("BHQ operators drain hunger/energy at this fraction",
                        "of the normal rate.")
                .defineInRange("bhqDrainMultiplier", 0.6, 0.1, 1.0);
        SLEEP_ENERGY_TICKS = BUILDER
                .comment("Ticks per +1 energy while sleeping.",
                        "300 = full rest in ~5 minutes.")
                .defineInRange("sleepEnergyTicks", 300, 20, 24000);
        STARVE_DAMAGE_TICKS = BUILDER
                .comment("Ticks between 1-heart starvation hits at 0 hunger.",
                        "The unit dies and drops its gear when HP runs out.")
                .defineInRange("starveDamageTicks", 160, 20, 7200);
        NEEDS_SEARCH_RADIUS = BUILDER
                .comment("How far a unit searches for a bed or a stockpile",
                        "container, limited to chunks claimed by its owner.")
                .defineInRange("searchRadius", 48, 16, 128);
        SLEEP_HEAL_TICKS = BUILDER
                .comment("Ticks per +1 HP while sleeping (0 = sleep does",
                        "not heal). Rest is recovery, not magic - keep it",
                        "slower than a medic.")
                .defineInRange("sleepHealTicks", 600, 0, 24000);
        NEEDS_BARKS = BUILDER
                .comment("Units radio the owner when they cross a need",
                        "threshold (hungry, starving, exhausted, shaken).")
                .define("barks", true);
        AMMO_RESUPPLY = BUILDER
                .comment("Units whose gun is dry walk to a stockpile",
                        "container inside owner claims and pull matching",
                        "ammo - same search as the food goal.")
                .define("ammoResupply", true);
        OFFLINE_REPORT = BUILDER
                .comment("On login, chat a summary of squad events that",
                        "happened while the player was offline (starvation",
                        "deaths, unit losses, night raids).")
                .define("offlineReport", true);
        BUILDER.pop();   // close [needs]

        LOOT_PICKUP = BUILDER
                .comment("Owned units pick up nearby useful drops - ammo",
                        "matching guns they carry, food, medical items,",
                        "weapons and armour - into their storage inventory",
                        "while out of combat.")
                .define("lootPickup", true);

        TANYA_BUILDER.push("tanya_armor");
        TANYA_FLIGHT_MINUTES = TANYA_BUILDER
                .comment("Total active aerial flight duration in minutes when wearing",
                        "the full Imperial Aerial Mage (Tanya) armor set.")
                .defineInRange("flightMinutes", 5.0, 0.5, 60.0);
        TANYA_RECHARGE_PER_TICK = TANYA_BUILDER
                .comment("Flight ticks restored per tick while standing on the ground",
                        "(2 = 2x recharge rate, 1 = 1:1 with flight drain).")
                .defineInRange("rechargePerTick", 2, 1, 20);
        TANYA_BOOST_FLIGHT_SPEED = TANYA_BUILDER
                .comment("Player flyingSpeed while Type-95 Flight Booster Mode ([X]) is active (vanilla default is 0.05; 0.12 = 2.4x faster).")
                .defineInRange("boostFlightSpeed", 0.12, 0.06, 0.30);
        TANYA_BOOST_DRAIN_PER_TICK = TANYA_BUILDER
                .comment("Total mana ticks drained per tick while flying in Booster Mode (4 = 4x normal flight drain).")
                .defineInRange("boostDrainPerTick", 4, 2, 20);
        TANYA_BARRIER_DRAIN_PER_TICK = TANYA_BUILDER
                .comment("Passive mana ticks drained per tick while Active Mana Barrier is deployed.")
                .defineInRange("barrierDrainPerTick", 1, 0, 20);
        TANYA_BARRIER_DAMAGE_REDUCTION = TANYA_BUILDER
                .comment("Fraction of incoming gun/projectile damage absorbed by the Mana Barrier (0.75 = 75%).")
                .defineInRange("barrierDamageReduction", 0.75, 0.1, 0.95);
        TANYA_BARRIER_MANA_PER_DAMAGE = TANYA_BUILDER
                .comment("Mana ticks drained per 1.0 incoming attack damage absorbed by the Mana Barrier (35.0 = ~350 mana per 10-dmg shot; heavy blasts shatter barrier).")
                .defineInRange("barrierManaPerDamage", 35.0, 1.0, 200.0);
        TANYA_SPELL_BULLET_MANA_COST = TANYA_BUILDER
                .comment("Mana ticks consumed per Mana-Infused Spell Sniping shot.")
                .defineInRange("spellBulletManaCost", 40, 0, 600);
        TANYA_SPELL_BULLET_DAMAGE_MULT = TANYA_BUILDER
                .comment("Damage multiplier applied to Mana-Infused Spell Sniping shots.")
                .defineInRange("spellBulletDamageMultiplier", 1.35, 1.0, 3.0);
        TANYA_SPELL_BULLET_VELOCITY_MULT = TANYA_BUILDER
                .comment("Velocity multiplier applied to Mana-Infused Spell Sniping shots.")
                .defineInRange("spellBulletVelocityMultiplier", 1.45, 1.0, 2.5);
        TANYA_SPELL_BULLET_BLAST_RADIUS = TANYA_BUILDER
                .comment("Kinetic mana detonation radius on bullet impact (blocks, 0 to disable AoE).")
                .defineInRange("spellBulletBlastRadius", 2.5, 0.0, 8.0);
        TANYA_ARTILLERY_CAST_TICKS = TANYA_BUILDER
                .comment("Channel/enchantment ticks required before the Type-95 Explosion Formula arms the next bullet (60 = 3s).")
                .defineInRange("artilleryCastTicks", 60, 10, 200);
        TANYA_ARTILLERY_MANA_COST = TANYA_BUILDER
                .comment("Base mana ticks consumed when firing the enchanted Explosion Formula bullet.")
                .defineInRange("artilleryManaCost", 240, 0, 4000);
        TANYA_ARTILLERY_MANA_COST_MULT = TANYA_BUILDER
                .comment("Mana cost multiplier for the upgraded colossal Explosion Formula (4.5 = ~1080 mana per blast).")
                .defineInRange("artilleryManaCostMultiplier", 4.5, 1.0, 20.0);
        TANYA_ARTILLERY_COOLDOWN_TICKS = TANYA_BUILDER
                .comment("Base cooldown in ticks after firing the Explosion Formula bullet (120 = 6s).")
                .defineInRange("artilleryCooldownTicks", 120, 0, 2400);
        TANYA_ARTILLERY_COOLDOWN_MULT = TANYA_BUILDER
                .comment("Cooldown multiplier for the upgraded colossal Explosion Formula (3.5 = ~21s cooldown).")
                .defineInRange("artilleryCooldownMultiplier", 3.5, 1.0, 20.0);
        TANYA_ARTILLERY_DAMAGE_MULT = TANYA_BUILDER
                .comment("Direct-hit bullet damage multiplier for the enchanted Explosion Formula shot.")
                .defineInRange("artilleryDamageMultiplier", 6.0, 1.0, 40.0);
        TANYA_ARTILLERY_BLAST_DAMAGE = TANYA_BUILDER
                .comment("Base epicenter AoE magic explosion damage dealt by the Explosion Formula shot.")
                .defineInRange("artilleryBlastDamage", 220.0, 4.0, 4000.0);
        TANYA_ARTILLERY_BLAST_RADIUS = TANYA_BUILDER
                .comment("Base explosion radius (in blocks) of the Explosion Formula detonation.")
                .defineInRange("artilleryBlastRadius", 18.0, 1.0, 96.0);
        TANYA_ARTILLERY_BLAST_POWER = TANYA_BUILDER
                .comment("Primary devastation scale for Explosion Formula (5.0 default).")
                .defineInRange("artilleryBlastPower", 5.0, 1.0, 16.0);
        TANYA_ARTILLERY_ULTIMATE_SCALE = TANYA_BUILDER
                .comment("Additional colossal blast multiplier stacked on top of artilleryBlastPower (3.2 = massive blast zone, crater & damage).")
                .defineInRange("artilleryUltimateScale", 3.2, 1.0, 6.0);
        TANYA_ARTILLERY_BREAK_BLOCKS = TANYA_BUILDER
                .comment("Whether the Explosion Formula blast destroys terrain blocks like RPG ammo (false = non-griefing).")
                .define("artilleryBreakBlocks", false);
        TANYA_BUILDER.pop();   // close [tanya_armor]

        BUILDER.push("terrorist_spawning");
        TERRORIST_NATURAL_SPAWNS_ENABLED = BUILDER
                .comment("Allow Terrorist Insurgent squads to naturally spawn on the surface of desert biomes.")
                .define("naturalSpawnsEnabled", true);
        TERRORIST_RAID_ENABLED = BUILDER
                .comment("Allow Terrorist Insurgent squads to appear as a Night Raid faction in any biome.")
                .define("raidEnabled", true);
        TERRORIST_ARMOR_DROP_CHANCE = BUILDER
                .comment("Per-piece bonus trophy drop chance (0.0-1.0) when a player kills a Terrorist Insurgent (all 4 armor variants).")
                .defineInRange("armorDropChance", 0.05, 0.0, 1.0);
        BUILDER.pop();   // close [terrorist_spawning]

        BUILDER.push("superbwarfare");
        BUILDER.comment("Soft-dependency integration with Superb Warfare (mortars, ground vehicles, TOWs, Javelin/Igla).");
        SBW_OWNED_ENABLED = BUILDER
                .comment("Allow owned units (PMC, BHQ, VDF) to use SBW handheld weapons, mortars, emplacements, and ground vehicles.")
                .define("ownedEnabled", true);
        SBW_HOSTILE_WEAPONS_ENABLED = BUILDER
                .comment("Allow hostile units (RU, US, Terrorists) to use SBW handheld weapons / launchers (default false).")
                .define("hostileWeaponsEnabled", false);
        SBW_HOSTILE_MORTARS_ENABLED = BUILDER
                .comment("Allow hostile units to man abandoned mortars and spawn crewed mortar batteries (default false).")
                .define("hostileMortarsEnabled", false);
        SBW_HOSTILE_VEHICLES_ENABLED = BUILDER
                .comment("Allow hostile units (RU, US, Terrorists) to spawn crewed in Night Raid ground vehicles (default false).")
                .define("hostileVehiclesEnabled", false);
        SBW_HOSTILE_BOARD_ABANDONED = BUILDER
                .comment("Allow autonomous/hostile units (RU, US, Terrorists, VDF) to board nearby abandoned ground vehicles, helicopters, and fixed-wing airplanes even when not spawning with them (default true).")
                .define("hostileBoardAbandonedVehicles", true);
        SBW_LAUNCHER_LOCK_TICKS = BUILDER
                .comment("Lock-on dwell ticks before Javelin/Igla fires (30 = 1.5s telegraph).")
                .defineInRange("launcherLockTicks", 30, 0, 100);
        SBW_AT_ENGAGE_RANGE = BUILDER
                .comment("Max engagement range in blocks for handheld AT launchers (Javelin/RPG).")
                .defineInRange("atEngageRange", 96.0, 16.0, 200.0);
        SBW_AA_RANGE = BUILDER
                .comment("Max engagement range in blocks for handheld AA launchers (Igla).")
                .defineInRange("aaEngageRange", 140.0, 24.0, 256.0);
        SBW_MUTE_RADAR_DETECT_SOUND = BUILDER
                .comment("Mute repetitive radar aircraft-detection & RWR ping sounds (Ultima Ratio radar_contact / rwr_appear_on_radar & SBW radar_search_*).")
                .define("muteRadarDetectSound", true);
        SBW_MORTAR_FRIENDLY_SAFE_RADIUS = BUILDER
                .comment("Minimum distance in blocks from friendly units before a mortar will fire at a coordinate.")
                .defineInRange("mortarFriendlySafeRadius", 10.0, 0.0, 32.0);
        SBW_VEHICLE_BAILOUT_HP_FRAC = BUILDER
                .comment("Hull HP fraction below which AI crew bails out of a burning/critical ground vehicle.")
                .defineInRange("vehicleBailoutHpFrac", 0.20, 0.05, 0.60);
        SBW_MORTAR_MAX_RANGE = BUILDER
                .comment("Max indirect-fire range in blocks for manned mortars.")
                .defineInRange("mortarMaxRange", 180.0, 48.0, 800.0);
        SBW_TYPE63_MAX_RANGE = BUILDER
                .comment("Max indirect-fire range in blocks for manned Type 63 rocket artillery.")
                .defineInRange("type63MaxRange", 240.0, 64.0, 800.0);
        SBW_ARTILLERY_MAX_RANGE = BUILDER
                .comment("Max indirect-fire range in blocks for mobile artillery vehicles (HIMARS/BM-21/SPGs).")
                .defineInRange("artilleryMaxRange", 220.0, 64.0, 800.0);
        SBW_AUTO_PARK_AT_DEPOT = BUILDER
                .comment("If true, idle owned vehicles low on HP/power/ammo automatically drive to the nearest Vehicle Depot pad.")
                .define("autoParkAtDepot", true);
        SBW_DEPOT_PARK_QUEUE_WHEN_BUSY = BUILDER
                .comment("When true, idle vehicles/helicopters whose nearest Vehicle Depot pad is occupied will queue in a staging hold nearby and dock as soon as a pad opens. When false, idle vehicles skip busy depots.")
                .define("depotParkQueueWhenBusy", true);
        SBW_VEHICLE_TREE_FELLING = BUILDER
                .comment("When Enhanced Falling Trees (efallingtrees) is installed, armored/tracked AI ground vehicles plow through and fell trees instead of routing around every trunk.")
                .define("vehicleTreeFellingEnabled", true);
        SBW_VEHICLE_TREE_EXEMPT_GIANT = BUILDER
                .comment("Exempt 2x2 giant tree trunks (dark oak, mega spruce/jungle) from vehicle tree felling.")
                .define("vehicleTreeFellingExemptGiantTrunks", true);
        SBW_ANIMATED_BOARDING = BUILDER
                .comment("When Interactive Animation + Superb Warfare: Boarding are installed, AI crew play animated climbing/boarding clips before seating.")
                .define("animatedBoardingEnabled", true);
        SBW_HOSTILE_DRONES_ENABLED = BUILDER
                .comment("Allow hostile units (RU, US, Terrorists) to deploy or operate drones in raids (default false).")
                .define("hostileDronesEnabled", false);
        SBW_DRONE_MAX_RANGE = BUILDER
                .comment("Max operating radius in blocks for AI-piloted drones.")
                .defineInRange("droneMaxRange", 220.0, 48.0, 600.0);
        SBW_HOSTILE_HELICOPTERS_ENABLED = BUILDER
                .comment("Allow hostile units (RU, US, Terrorists) to spawn/board helicopters in raids (default false).")
                .define("hostileHelicoptersEnabled", false);
        SBW_HELI_CRUISE_AGL = BUILDER
                .comment("Default cruise height in blocks above terrain/trees for AI-flown helicopters.")
                .defineInRange("heliCruiseAgl", 32.0, 14.0, 72.0);
        SBW_HELI_ENGAGE_RANGE = BUILDER
                .comment("Max combat acquisition & weapon engagement radius in blocks for AI helicopters.")
                .defineInRange("heliEngageRange", 160.0, 64.0, 320.0);
        SBW_HELI_IDLE_LAND_SECONDS = BUILDER
                .comment("Seconds an idle airborne PMC helicopter hovers with no orders before auto-landing safely.")
                .defineInRange("heliIdleLandSeconds", 15, 5, 180);
        SBW_HOSTILE_AIRPLANES_ENABLED = BUILDER
                .comment("Allow hostile units (RU, US, Terrorists) to spawn/fly fixed-wing aircraft in raids (default false).")
                .define("hostileAirplanesEnabled", false);
        SBW_HOSTILE_SHIPS_ENABLED = BUILDER
                .comment("Allow hostile units to spawn naval patrol boats in nearby open water during raids.")
                .define("hostileShipsEnabled", true);
        SBW_HOSTILE_COMBINED_ARMS_ENABLED = BUILDER
                .comment("Allow hostile AI commanders to coordinate artillery fire missions and SEAD/CAS strikes against spotted player assets.")
                .define("hostileCombinedArmsEnabled", true);
        SBW_PLANE_CRUISE_AGL = BUILDER
                .comment("Default cruise altitude in blocks above terrain for AI-flown fixed-wing aircraft.")
                .defineInRange("planeCruiseAgl", 104.0, 32.0, 220.0);
        SBW_PLANE_ENGAGE_RANGE = BUILDER
                .comment("Max combat acquisition radius in blocks for AI fixed-wing aircraft.")
                .defineInRange("planeEngageRange", 320.0, 96.0, 640.0);
        SBW_PLANE_CAS_RANGE = BUILDER
                .comment("Max radio CAS / airstrike call-in radius in blocks for AI fixed-wing aircraft.")
                .defineInRange("planeCasRange", 640.0, 160.0, 1200.0);
        SBW_AIRCRAFT_COUNTERMEASURES_ENABLED = BUILDER
                .comment("Enable enhanced IR Flare + Radar Chaff countermeasures for airborne aircraft (AI and players).")
                .define("aircraftCountermeasuresEnabled", true);
        SBW_AIRCRAFT_MAX_SINGLE_HIT_FRACTION = BUILDER
                .comment("Maximum fraction of max HP a single missile/blast hit can deal to an airborne aircraft (0.45 prevents 1-shot kills; set 1.0 for vanilla).")
                .defineInRange("aircraftMaxSingleHitFraction", 0.45, 0.15, 1.0);

        BUILDER.push("pools");
        BUILDER.comment("Per-faction vehicle spawn pools (SBW / FCP 2.0 / Ultima Ratio entity IDs). Uninstalled IDs are skipped.");
        SBW_HOSTILE_VEHICLE_CHANCE = BUILDER
                .comment("Probability (0.0-1.0) a hostile raid commander spawns with a ground vehicle from that faction's pool.")
                .defineInRange("hostileVehicleSpawnChance", 0.35, 0.0, 1.0);
        SBW_HOSTILE_HELI_CHANCE = BUILDER
                .comment("Probability (0.0-1.0) a hostile raid commander spawns with an attack helicopter from that faction's pool.")
                .defineInRange("hostileHelicopterSpawnChance", 0.25, 0.0, 1.0);
        SBW_HOSTILE_PLANE_CHANCE = BUILDER
                .comment("Probability (0.0-1.0) a hostile raid commander spawns with a fixed-wing aircraft when hostileAirplanesEnabled=true.")
                .defineInRange("hostileAirplaneSpawnChance", 0.18, 0.0, 1.0);
        SBW_HOSTILE_SHIP_CHANCE = BUILDER
                .comment("Probability (0.0-1.0) a hostile raid commander spawns a patrol boat when open water is nearby.")
                .defineInRange("hostileShipSpawnChance", 0.20, 0.0, 1.0);
        SBW_HOSTILE_MORTAR_CHANCE = BUILDER
                .comment("Probability (0.0-1.0) a hostile raid unit deploys with an indirect launcher from the mortar pool.")
                .defineInRange("hostileMortarSpawnChance", 0.25, 0.0, 1.0);
        SBW_POOL_RU_GROUND = BUILDER
                .comment("RU faction ground vehicle entity IDs (tanks, IFVs, SPAA, artillery, cars).")
                .defineListAllowEmpty("ruGroundPool",
                        () -> List.of("superbwarfare:t_90a", "superbwarfare:bmp_2", "superbwarfare:lav_150"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_US_GROUND = BUILDER
                .comment("US faction ground vehicle entity IDs.")
                .defineListAllowEmpty("usGroundPool",
                        () -> List.of("superbwarfare:m_1a_2", "superbwarfare:bradley", "superbwarfare:humvee"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_TERRORIST_GROUND = BUILDER
                .comment("Terrorist / Insurgent faction ground vehicle entity IDs.")
                .defineListAllowEmpty("terroristGroundPool",
                        () -> List.of("superbwarfare:lav_150", "superbwarfare:yk_12", "superbwarfare:humvee"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_RU_HELI = BUILDER
                .comment("RU faction helicopter entity IDs.")
                .defineListAllowEmpty("ruHeliPool",
                        () -> List.of("superbwarfare:mi_28", "superbwarfare:z_10"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_US_HELI = BUILDER
                .comment("US faction helicopter entity IDs.")
                .defineListAllowEmpty("usHeliPool",
                        () -> List.of("superbwarfare:ah_6"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_TERRORIST_HELI = BUILDER
                .comment("Terrorist / Insurgent faction helicopter entity IDs.")
                .defineListAllowEmpty("terroristHeliPool",
                        () -> List.of("superbwarfare:ah_6"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_RU_PLANE = BUILDER
                .comment("RU faction fixed-wing aircraft entity IDs.")
                .defineListAllowEmpty("ruPlanePool",
                        () -> List.of("superbwarfare:ju_87", "superbwarfare:j_16"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_US_PLANE = BUILDER
                .comment("US faction fixed-wing aircraft entity IDs.")
                .defineListAllowEmpty("usPlanePool",
                        () -> List.of("superbwarfare:a_10a"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_TERRORIST_PLANE = BUILDER
                .comment("Terrorist / Insurgent faction fixed-wing aircraft entity IDs.")
                .defineListAllowEmpty("terroristPlanePool",
                        () -> List.of("superbwarfare:ju_87"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_RU_SHIP = BUILDER
                .comment("RU faction naval vessel entity IDs.")
                .defineListAllowEmpty("ruShipPool",
                        () -> List.of("superbwarfare:speedboat", "superbwarfare:tiny_speedboat"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_US_SHIP = BUILDER
                .comment("US faction naval vessel entity IDs.")
                .defineListAllowEmpty("usShipPool",
                        () -> List.of("superbwarfare:speedboat"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_TERRORIST_SHIP = BUILDER
                .comment("Terrorist / Insurgent faction naval vessel entity IDs.")
                .defineListAllowEmpty("terroristShipPool",
                        () -> List.of("superbwarfare:tiny_speedboat"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_POOL_MORTAR = BUILDER
                .comment("Indirect mortar / rocket launcher entity IDs for hostile raids.")
                .defineListAllowEmpty("mortarPool",
                        () -> List.of("superbwarfare:mortar", "superbwarfare:type_63"),
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_TANK = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.TANK (world-editable in Tablet 5 POOLS).")
                .defineListAllowEmpty("roleTankIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_ARTILLERY = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.ARTILLERY (indirect long-range fire only).")
                .defineListAllowEmpty("roleArtilleryIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_SPAA = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.SPAA (anti-aircraft / drone defense).")
                .defineListAllowEmpty("roleSpaaIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_IFV = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.IFV_APC.")
                .defineListAllowEmpty("roleIfvIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_ATTACK_HELI = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.ATTACK_HELI.")
                .defineListAllowEmpty("roleAttackHeliIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_TRANSPORT_HELI = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.TRANSPORT_HELI (fast-rope / troop LZ).")
                .defineListAllowEmpty("roleTransportHeliIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_PLANE_ATTACK = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.PLANE_ATTACK (CAS / dive-bomber).")
                .defineListAllowEmpty("rolePlaneAttackIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_PLANE_FIGHTER = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.PLANE_FIGHTER (air superiority / multirole).")
                .defineListAllowEmpty("rolePlaneFighterIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_PLANE_GUNSHIP = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.PLANE_GUNSHIP (left-pylon orbit gunship).")
                .defineListAllowEmpty("rolePlaneGunshipIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_PLANE_TRANSPORT = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.PLANE_TRANSPORT (paradrop transport).")
                .defineListAllowEmpty("rolePlaneTransportIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        SBW_ROLE_SHIP = BUILDER
                .comment("Default entity ID overrides treated explicitly as Role.SHIP (surface vessels & submarines).")
                .defineListAllowEmpty("roleShipIds", List::of,
                        o -> o instanceof String s && !s.isBlank() && s.indexOf(':') > 0);
        BUILDER.pop();   // close [superbwarfare.pools]
        BUILDER.pop();   // close [superbwarfare]

        BUILDER.comment("Server AI LOD and client rendering optimizations for large battles.")
                .push("performance");
        PERF_UNIT_LOD_ENABLED = BUILDER
                .comment("Enable distance-based AI GoalSelector throttling for far-away units (keeps 20 TPS in 80+ unit battles; wakes instantly on damage or new targets).")
                .define("unitLodEnabled", true);
        PERF_UNIT_LOD_NEAR = BUILDER
                .comment("Units within this distance (blocks) of any player run at full vanilla AI rate.")
                .defineInRange("unitLodNearBlocks", 96, 32, 512);
        PERF_UNIT_LOD_FAR = BUILDER
                .comment("Units beyond this distance (blocks) drop to the far AI stride.")
                .defineInRange("unitLodFarBlocks", 192, 64, 1024);
        PERF_UNIT_LOD_MID_STRIDE = BUILDER
                .comment("GoalSelector evaluation stride (ticks, even) in the mid band.")
                .defineInRange("unitLodMidStride", 4, 2, 16);
        PERF_UNIT_LOD_FAR_STRIDE = BUILDER
                .comment("GoalSelector evaluation stride (ticks, even) in the far band.")
                .defineInRange("unitLodFarStride", 8, 2, 32);
        PERF_UNIT_LOD_WAKE_TICKS = BUILDER
                .comment("Ticks a throttled unit runs at full AI rate after taking damage or acquiring a new target.")
                .defineInRange("unitLodWakeTicks", 40, 0, 200);
        PERF_CLIENT_VEHICLE_SIM_LOD = BUILDER
                .comment("Skip redundant client-side collision prediction on parked, unseen, or distant non-local SBW vehicles and throttle distant terrainCompact.")
                .define("clientVehicleSimLod", true);
        PERF_CLIENT_VEHICLE_FAR_SIM_DIST = BUILDER
                .comment("Distance (blocks) beyond which non-local SBW vehicles throttle client simulation and cull turret turn audio.")
                .defineInRange("clientVehicleFarSimDistance", 96, 32, 512);
        PERF_EMBEDDIUM_VEHICLE_CULL = BUILDER
                .comment("When Embeddium is installed, occlusion-cull SBW vehicles hidden behind terrain/walls using an expanded turret-safe culling box.")
                .define("embeddiumVehicleOcclusionCull", true);
        PERF_TACZ_ATTACHMENT_LOD_DIST = BUILDER
                .comment("Skip rendering tiny TaCZ gun attachments (scopes/grips/muzzles) on third-person units beyond this distance (0 = disable).")
                .defineInRange("taczAttachmentLodDistance", 40, 0, 256);
        BUILDER.pop();   // close [performance]

        // Freeze all 3 builders into immutable specs for Forge registration
        SPEC = BUILDER.build();
        COMBAT_SPEC = COMBAT_BUILDER.build();
        TANYA_SPEC = TANYA_BUILDER.build();
    }

    // ---- per-faction stat defaults -------------------------------------
    // RU/US/PMC keep SEM's vanilla-feel numbers (20 HP / 0.27 / 96 / x1.0).
    // VDF is PMC-equal on purpose: a militia gunner now fights through the
    // same class system, so its faction numbers match the line troops'.
    // BHQ is the elite tier: tougher, faster, spots further, shoots straighter.
    private static double factionHealthDefault(UnitClass c) {
        return switch (c) {
            case BHQ_UNIT -> 35.0;
            case TERRORIST_UNIT -> 22.0;
            default -> 20.0;            // PMC baseline - VDF matches
        };
    }

    private static double factionSpeedDefault(UnitClass c) {
        return switch (c) {
            case BHQ_UNIT -> 0.30;
            case TERRORIST_UNIT -> 0.28;
            default -> 0.27;            // PMC baseline - VDF matches
        };
    }

    private static double factionRangeDefault(UnitClass c) {
        return switch (c) {
            case BHQ_UNIT -> 112.0;
            default -> 96.0;            // PMC baseline - VDF matches
        };
    }

    private static double factionSpreadDefault(UnitClass c) {
        return switch (c) {
            case BHQ_UNIT -> 0.65;
            default -> 1.0;             // PMC baseline - VDF matches
        };
    }

    // ---- per-class default multipliers (match the README table) ----
    private static double classSpreadDefault(WeaponClass cls) {
        return switch (cls) {
            case SMG -> 1.3;      // less accurate overall
            case RIFLE -> 1.0;    // baseline
            case SHOTGUN -> 0.8;  // tight when close
            case SNIPER -> 0.6;   // scoped but human - ~65-75% vs players
            case HEAVY_MG -> 1.15;
            case HEAVY -> 1.2;    // launchers are AoE - precision is optional
            case JACK -> 1.1;     // a touch sloppier than the Rifleman
            case MEDIC -> 1.15;   // corpsman - self-defence grade accuracy
            case PISTOL -> 0.9;   // decent per-shot accuracy
        };
    }

    private static double classFalloffDefault(WeaponClass cls) {
        return switch (cls) {
            case SMG -> 2.5;      // accuracy dies at range
            case RIFLE -> 1.0;
            case SHOTGUN -> 4.0;  // only dangerous up close
            case SNIPER -> 0.15;  // near-flat to max range - a sniper hits far
            case HEAVY_MG -> 1.1; // suppression still reaches out a bit
            case HEAVY -> 0.8;    // arc math does the ranging, not spread
            case JACK -> 1.5;     // fades faster than any specialist
            case MEDIC -> 1.8;    // light weapon, poor reach
            case PISTOL -> 2.0;   // fades past mid-range
        };
    }

    private static double classBurstDefault(WeaponClass cls) {
        return switch (cls) {
            case SMG -> 1.5;      // bigger bursts
            case RIFLE -> 1.0;
            case SHOTGUN -> 0.5;  // 1-2 shells then pause
            case SNIPER -> 0.25;  // single aimed shots
            case HEAVY_MG -> 1.4;
            case HEAVY -> 0.2;    // one tube at a time
            case JACK -> 0.9;     // slightly shorter bursts than Rifleman
            case MEDIC -> 0.8;    // short defensive bursts
            case PISTOL -> 0.4;   // short taps, mostly singles
        };
    }

    private static double classCooldownDefault(WeaponClass cls) {
        return switch (cls) {
            case SMG -> 0.5;      // fires again quickly
            case RIFLE -> 1.0;
            case SHOTGUN -> 1.3;  // pump-action feel
            case SNIPER -> 4.0;   // deliberate but not sluggish - ~2-3s shots
            case HEAVY_MG -> 0.65;
            case HEAVY -> 5.0;    // reload, shoulder, fire - deliberate pace
            case JACK -> 1.15;    // a beat slower than the Rifleman
            case MEDIC -> 1.0;    // steady defensive cadence
            case PISTOL -> 0.7;   // snappy semi-auto cadence
        };
    }

    // ---- per-class behaviour defaults: where they fight from ----
    private static double classEngageDefault(WeaponClass cls) {
        return switch (cls) {
            case SMG -> 25.0;     // closes to SMG range
            case RIFLE -> 60.0;   // standard infantry spacing
            case SHOTGUN -> 12.0; // charges into shotgun range
            case SNIPER -> 105.0; // beyond shoot range -> never advances
            case HEAVY_MG -> 55.0;// plants itself mid-field and suppresses
            case HEAVY -> 42.0;   // blast standoff - far enough not to splash
            case JACK -> 45.0;    // flexible mid-range
            case MEDIC -> 32.0;   // stays with the squad, not the front
            case PISTOL -> 30.0;  // works mid-range, keeps moving
        };
    }

    private static double classShootDefault(WeaponClass cls) {
        return switch (cls) {
            case SMG -> 0.5;      // fires up to ~45 blocks (SEM max 90)
            case RIFLE -> 1.0;    // SEM default
            case SHOTGUN -> 0.3;  // holds fire beyond ~27 blocks
            case SNIPER -> 1.25;  // engages out to ~112 blocks
            case HEAVY_MG -> 1.0;
            case HEAVY -> 0.8;    // lobbing far costs accuracy anyway
            case JACK -> 0.8;     // ~72 blocks - solid but not sniper reach
            case MEDIC -> 0.55;   // holds fire past ~50 blocks
            case PISTOL -> 0.5;   // engages inside ~45 blocks
        };
    }

    private static double classApproachDefault(WeaponClass cls) {
        return switch (cls) {
            case SMG -> 1.15;     // pushes in briskly
            case RIFLE -> 1.0;
            case SHOTGUN -> 1.2;  // rushes the target
            case SNIPER -> 1.0;   // rarely moves anyway
            case HEAVY_MG -> 0.9; // lumbers into position
            case HEAVY -> 0.85;   // carrying a tube is heavy work
            case JACK -> 1.0;     // baseline mobility
            case MEDIC -> 0.95;   // carries the aid bag, slightly slower
            case PISTOL -> 1.1;   // light on its feet, keeps closing
        };
    }

    private static boolean classCrouchDefault(WeaponClass cls) {
        return switch (cls) {
            case SNIPER -> true;    // takes a knee to aim
            case HEAVY_MG -> true;  // braces the gun before firing
            default -> false;       // assault classes stay mobile
        };
    }

    // ---- per-class tactical AI defaults: how the squad brain plays them ----
    private static double classPatienceDefault(WeaponClass cls) {
        return switch (cls) {
            case SMG -> 0.5;      // flanks almost immediately
            case SHOTGUN -> 0.5;  // impatient - wants the door now
            case SNIPER -> 3.0;   // waits the target out
            case HEAVY_MG -> 2.0; // plants and lets the target come
            case HEAVY -> 1.5;    // holds a firing spot a while
            case PISTOL -> 0.8;
            default -> 1.0;      // RIFLE baseline
        };
    }

    private static double classFlankDurationDefault(WeaponClass cls) {
        return switch (cls) {
            case SHOTGUN -> 0.7;  // short arc, then commit
            case SNIPER -> 2.0;   // patient repositioning arc
            case HEAVY_MG -> 1.5;
            default -> 1.0;
        };
    }

    private static double classRushSpeedDefault(WeaponClass cls) {
        return switch (cls) {
            case SMG -> 1.1;
            case SHOTGUN -> 1.2;  // full sprint into the room
            case HEAVY_MG -> 0.9;
            case HEAVY -> 0.9;    // lumbers on the rush too
            default -> 1.0;
        };
    }

    private static double classKiteDistanceDefault(WeaponClass cls) {
        return switch (cls) {
            case SNIPER -> 20.0;  // back-pedals out of ~20 blocks, keeps standoff
            case HEAVY -> 16.0;   // own blast radius - never fires point blank
            case MEDIC -> 10.0;   // corpsman stays out of the scrum
            default -> 0.0;       // everyone else holds their ground
        };
    }

    private static boolean classForcedRushDefault(WeaponClass cls) {
        return switch (cls) {
            // Hold-position classes never charge on flank timeout - the mixin
            // re-arms a fresh flank arc instead of letting them charge.
            case SNIPER, HEAVY_MG, HEAVY -> false;
            default -> true;
        };
    }

    private static double classRetreatHealthDefault(WeaponClass cls) {
        return switch (cls) {
            case SMG -> 0.8;
            case SHOTGUN -> 0.7;  // keeps fighting wounded
            case SNIPER -> 1.3;   // bails to cover earlier - too valuable to lose
            case HEAVY_MG -> 1.1;
            default -> 1.0;
        };
    }

    private static double classCloseRangeDefault(WeaponClass cls) {
        return switch (cls) {
            case SHOTGUN -> 1.5;  // CQB tactics kick in from ~22 blocks out
            default -> 1.0;
        };
    }

    private static double classProneDistanceDefault(WeaponClass cls) {
        return switch (cls) {
            case SNIPER -> 26.0;
            // Suppressor is excluded from prone entirely - it kneels (the
            // crouchWhileFiring brace) and keeps suppression up instead of
            // going flat.
            default -> 0.0;
        };
    }

    private static double classSidearmDrawDefault(WeaponClass cls) {
        return switch (cls) {
            case HEAVY -> 12.0;   // Demolisher switches to pistol inside blast/CQB radius
            case SNIPER -> 8.5;   // Camper draws pistol when rushed at close range
            case HEAVY_MG -> 7.0;
            default -> 0.0;       // other classes swap on empty mag / mid-reload in CQB
        };
    }

    private static double classSidearmReturnDefault(WeaponClass cls) {
        return switch (cls) {
            case HEAVY -> 16.5;   // returns to launcher cleanly past blast range
            case SNIPER -> 14.0;
            default -> 14.0;
        };
    }

    // Called once from the mod constructor while Forge loads us
    public static void register() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, SPEC, "sem_classsystem/common.toml");
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, COMBAT_SPEC, "sem_classsystem/combat.toml");
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, TANYA_SPEC, "sem_classsystem/tanya.toml");
    }

    // ================= Faction accessors (phase 1) =================

    public static double health(UnitClass unitClass) {
        return safeGet(ENTRIES.get(unitClass).health, 20.0);
    }

    public static double speed(UnitClass unitClass) {
        return safeGet(ENTRIES.get(unitClass).speed, 0.27);
    }

    // Global walk-speed nerf stacked on every faction's configured speed
    public static double globalWalkSpeedMultiplier() {
        return safeGet(GLOBAL_WALK_SPEED, 0.78);
    }

    public static double detectionRange(UnitClass unitClass) {
        return safeGet(ENTRIES.get(unitClass).detectionRange, 96.0);
    }

    public static double spreadMultiplier(UnitClass unitClass) {
        return safeGet(ENTRIES.get(unitClass).spreadMultiplier, 1.0);
    }

    // ================= Class accessors (phase 2) =================

    // The display nickname ("Sweeper", "Camper", ...) for the name tag
    public static String classNickname(WeaponClass cls) {
        try {
            return CLASS_ENTRIES.get(cls).nickname.get();
        } catch (IllegalStateException notLoadedYet) {
            return cls.defaultNickname();
        }
    }

    // Per-class bullet-spread multiplier (stacks on the faction one)
    public static double classSpread(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).spreadMultiplier, 1.0);
    }

    // Per-class distance falloff multiplier
    public static double classFalloff(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).falloffMultiplier, 1.0);
    }

    // Per-class burst length multiplier
    public static double classBurst(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).burstMultiplier, 1.0);
    }

    // Per-class burst cooldown multiplier (the "fire rate" knob)
    public static double classCooldown(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).cooldownMultiplier, 1.0);
    }

    // Per-class preferred fighting distance in blocks (MoveToAttackRangeGoal)
    public static double classEngageDistance(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).engageDistance, 90.0);
    }

    // Per-class max shooting distance multiplier (RangedGunAttackGoal)
    public static double classShootDistance(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).shootDistanceMultiplier, 1.0);
    }

    // Per-class movement speed multiplier while advancing
    public static double classApproachSpeed(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).approachSpeedMultiplier, 1.0);
    }

    // Should this class crouch while its shoot goal is running?
    public static boolean classCrouchWhileFiring(WeaponClass cls) {
        ForgeConfigSpec.BooleanValue v = CLASS_ENTRIES.get(cls).crouchWhileFiring;
        try {
            return v.get();
        } catch (IllegalStateException notLoadedYet) {
            return classCrouchDefault(cls);
        }
    }

    // Extra spread multiplier applied while the unit is crouched
    public static double classCrouchSpread(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).crouchSpreadMultiplier, 0.8);
    }

    // Per-class no-LoS patience multiplier (TacticalManagerGoal)
    public static double classPatienceMultiplier(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).patienceMultiplier, 1.0);
    }

    // Per-class flank duration multiplier
    public static double classFlankDurationMultiplier(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).flankDurationMultiplier, 1.0);
    }

    // Per-class forced-rush speed multiplier
    public static double classRushSpeedMultiplier(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).rushSpeedMultiplier, 1.0);
    }

    // May this class forced-rush when a flank times out? false = re-arc.
    public static boolean classForcedRush(WeaponClass cls) {
        ForgeConfigSpec.BooleanValue v = CLASS_ENTRIES.get(cls).forcedRush;
        try {
            return v.get();
        } catch (IllegalStateException notLoadedYet) {
            return classForcedRushDefault(cls);
        }
    }

    // Per-class low-health retreat threshold multiplier
    public static double classRetreatHealthMultiplier(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).retreatHealthMultiplier, 1.0);
    }

    // Per-class close-quarters band edge multiplier
    public static double classCloseRangeMultiplier(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).closeRangeMultiplier, 1.0);
    }

    public static double classKiteDistance(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).kiteDistance, 0.0);
    }

    public static double classProneDistance(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).proneDistance, 0.0);
    }

    public static double classSidearmDrawDistance(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).sidearmDrawDistance, 0.0);
    }

    public static double classSidearmReturnDistance(WeaponClass cls) {
        return safeGet(CLASS_ENTRIES.get(cls).sidearmReturnDistance, 0.0);
    }

    // ================= Compat accessors =================

    // Should village defenders (unit_defenders tag) never target this faction?
    // Defaults: PMC=true (allies), RU/US=false (hostile - defenders fight them)
    public static boolean defendersIgnore(UnitClass unitClass) {
        ForgeConfigSpec.BooleanValue v = DEFENDER_IGNORE.get(unitClass);
        try {
            return v.get();
        } catch (IllegalStateException notLoadedYet) {
            return unitClass == UnitClass.PMC_UNIT || unitClass == UnitClass.BHQ_UNIT;
        }
    }

    // ================= Night raid accessors =================

    public static boolean nightRaidsEnabled() {
        try {
            return NIGHT_RAIDS_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static double nightRaidChance() {
        return safeGet(NIGHT_RAID_CHANCE, 0.35);
    }

    public static int nightRaidSquadSizeMin() {
        try {
            return NIGHT_RAID_MIN.get();
        } catch (IllegalStateException notLoadedYet) {
            return 3;
        }
    }

    public static int nightRaidSquadSizeMax() {
        try {
            return NIGHT_RAID_MAX.get();
        } catch (IllegalStateException notLoadedYet) {
            return 6;
        }
    }

    public static double nightRaidSpawnDistance() {
        return safeGet(NIGHT_RAID_DISTANCE, 80.0);
    }

    public static double nightRaidSizeMultiplier() {
        return safeGet(NIGHT_RAID_SIZE_MULTIPLIER, 2.5);
    }

    public static double nightRaidClaimBufferBlocks() {
        return safeGet(NIGHT_RAID_CLAIM_BUFFER, 56.0);
    }

    public static boolean nightRaidAirdropEnabled() {
        try {
            return NIGHT_RAID_AIRDROP_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static int nightRaidEarlyWarningTicks() {
        try {
            return NIGHT_RAID_WARN_TICKS.get();
        } catch (IllegalStateException notLoadedYet) {
            return 1200;
        }
    }

    // Maximum chunks one player may claim per dimension ([map] section)
    public static int maxClaimedChunks() {
        try {
            return MAX_CLAIMED_CHUNKS.get();
        } catch (IllegalStateException notLoadedYet) {
            return 64;
        }
    }

    public static boolean lootPickupEnabled() {
        try {
            return LOOT_PICKUP.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    // Must a new claim edge-touch one of the player's own claims ([map])
    public static boolean requireContiguousClaims() {
        try {
            return REQUIRE_CONTIGUOUS_CLAIMS.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    // Maximum units one player may own across all dimensions ([general])
    public static int maxOwnedUnits() {
        try {
            return MAX_OWNED_UNITS.get();
        } catch (IllegalStateException notLoadedYet) {
            return 32;
        }
    }

    // Price (in the shared recruit item) to hire a BHQ operator
    public static int bhqRecruitPrice() {
        try {
            return BHQ_RECRUIT_PRICE.get();
        } catch (IllegalStateException notLoadedYet) {
            return 32;
        }
    }

    // Unit armor policy ([loadout]): true = faction sets on every unit
    public static boolean uniformFactionArmor() {
        try {
            return UNIFORM_FACTION_ARMOR.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    // ================= Unit needs accessors ([needs] section) =================

    // Master switch - false means units behave exactly like plain SEM.
    public static boolean needsEnabled() {
        try {
            return NEEDS_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return false;
        }
    }

    public static int hungerDrainTicks() {
        try {
            return HUNGER_DRAIN_TICKS.get();
        } catch (IllegalStateException notLoadedYet) {
            return 3600;
        }
    }

    public static int energyDrainTicks() {
        try {
            return ENERGY_DRAIN_TICKS.get();
        } catch (IllegalStateException notLoadedYet) {
            return 2400;
        }
    }

    public static double combatDrainMultiplier() {
        return safeGet(COMBAT_DRAIN_MULTIPLIER, 2.0);
    }

    public static double bhqDrainMultiplier() {
        return safeGet(BHQ_DRAIN_MULTIPLIER, 0.6);
    }

    public static int sleepEnergyTicks() {
        try {
            return SLEEP_ENERGY_TICKS.get();
        } catch (IllegalStateException notLoadedYet) {
            return 300;
        }
    }

    public static int starveDamageTicks() {
        try {
            return STARVE_DAMAGE_TICKS.get();
        } catch (IllegalStateException notLoadedYet) {
            return 160;
        }
    }

    public static int needsSearchRadius() {
        try {
            return NEEDS_SEARCH_RADIUS.get();
        } catch (IllegalStateException notLoadedYet) {
            return 48;
        }
    }

    public static int sleepHealTicks() {
        try {
            return SLEEP_HEAL_TICKS.get();
        } catch (IllegalStateException notLoadedYet) {
            return 600;
        }
    }

    public static boolean needsBarks() {
        try {
            return NEEDS_BARKS.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static boolean ammoResupply() {
        try {
            return AMMO_RESUPPLY.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static boolean offlineReport() {
        try {
            return OFFLINE_REPORT.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    // ---- [vdf] accessors ------------------------------------------------

    public static boolean vdfEnabled() {
        try {
            return VDF_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static int vdfGarrisonSize() {
        try {
            return VDF_GARRISON_SIZE.get();
        } catch (IllegalStateException notLoadedYet) {
            return 3;
        }
    }

    public static double vdfPatrolRadius() {
        try {
            return VDF_PATROL_RADIUS.get();
        } catch (IllegalStateException notLoadedYet) {
            return 64.0;
        }
    }

    public static double vdfArmorDropChance() {
        try {
            return VDF_ARMOR_DROP_CHANCE.get();
        } catch (IllegalStateException notLoadedYet) {
            return 0.03;
        }
    }

    public static boolean vdfNightWatch() {
        try {
            return VDF_NIGHT_WATCH.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static double tanyaFlightMinutes() {
        return safeGet(TANYA_FLIGHT_MINUTES, 5.0);
    }

    public static int tanyaFlightRechargePerTick() {
        return safeInt(TANYA_RECHARGE_PER_TICK, 2);
    }

    public static float tanyaBoostFlightSpeed() {
        return (float) safeGet(TANYA_BOOST_FLIGHT_SPEED, 0.12);
    }

    public static int tanyaBoostDrainPerTick() {
        return safeInt(TANYA_BOOST_DRAIN_PER_TICK, 4);
    }

    public static int tanyaBarrierDrainPerTick() {
        return safeInt(TANYA_BARRIER_DRAIN_PER_TICK, 1);
    }

    public static double tanyaBarrierDamageReduction() {
        return safeGet(TANYA_BARRIER_DAMAGE_REDUCTION, 0.75);
    }

    public static double tanyaBarrierManaPerDamage() {
        return safeGet(TANYA_BARRIER_MANA_PER_DAMAGE, 35.0);
    }

    public static int tanyaSpellBulletManaCost() {
        return safeInt(TANYA_SPELL_BULLET_MANA_COST, 40);
    }

    public static double tanyaSpellBulletDamageMult() {
        return safeGet(TANYA_SPELL_BULLET_DAMAGE_MULT, 1.35);
    }

    public static double tanyaSpellBulletVelocityMult() {
        return safeGet(TANYA_SPELL_BULLET_VELOCITY_MULT, 1.45);
    }

    public static double tanyaSpellBulletBlastRadius() {
        return safeGet(TANYA_SPELL_BULLET_BLAST_RADIUS, 2.5);
    }

    public static int tanyaArtilleryCastTicks() {
        return safeInt(TANYA_ARTILLERY_CAST_TICKS, 60);
    }

    public static int tanyaArtilleryManaCost() {
        return (int) Math.round(safeInt(TANYA_ARTILLERY_MANA_COST, 240)
                * safeGet(TANYA_ARTILLERY_MANA_COST_MULT, 4.5));
    }

    public static int tanyaArtilleryCooldownTicks() {
        return (int) Math.round(safeInt(TANYA_ARTILLERY_COOLDOWN_TICKS, 120)
                * safeGet(TANYA_ARTILLERY_COOLDOWN_MULT, 3.5));
    }

    public static double tanyaArtilleryDamageMultiplier() {
        return safeGet(TANYA_ARTILLERY_DAMAGE_MULT, 6.0);
    }

    public static double tanyaArtilleryBlastDamage() {
        return safeGet(TANYA_ARTILLERY_BLAST_DAMAGE, 220.0);
    }

    public static double tanyaArtilleryBlastRadius() {
        return safeGet(TANYA_ARTILLERY_BLAST_RADIUS, 18.0);
    }

    public static double tanyaArtilleryBlastPower() {
        return safeGet(TANYA_ARTILLERY_BLAST_POWER, 5.0)
                * safeGet(TANYA_ARTILLERY_ULTIMATE_SCALE, 3.2);
    }

    public static boolean tanyaArtilleryBreakBlocks() {
        try {
            return TANYA_ARTILLERY_BREAK_BLOCKS.get();
        } catch (IllegalStateException notLoadedYet) {
            return false;
        }
    }

    private static int safeInt(ForgeConfigSpec.IntValue value, int fallback) {
        try {
            return value.get();
        } catch (IllegalStateException notLoadedYet) {
            return fallback;
        }
    }

    public static boolean terroristNaturalSpawnsEnabled() {
        try {
            return TERRORIST_NATURAL_SPAWNS_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static boolean terroristRaidsEnabled() {
        try {
            return TERRORIST_RAID_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static double terroristArmorDropChance() {
        try {
            return TERRORIST_ARMOR_DROP_CHANCE.get();
        } catch (IllegalStateException notLoadedYet) {
            return 0.05;
        }
    }

    public static boolean sbwOwnedEnabled() {
        try {
            return SBW_OWNED_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static boolean sbwHostileWeaponsEnabled() {
        try {
            return SBW_HOSTILE_WEAPONS_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return false;
        }
    }

    public static boolean sbwHostileMortarsEnabled() {
        try {
            return SBW_HOSTILE_MORTARS_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return false;
        }
    }

    public static boolean sbwHostileVehiclesEnabled() {
        try {
            return SBW_HOSTILE_VEHICLES_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return false;
        }
    }

    public static boolean sbwHostileBoardAbandonedVehicles() {
        try {
            return SBW_HOSTILE_BOARD_ABANDONED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static int sbwLauncherLockTicks() {
        return safeInt(SBW_LAUNCHER_LOCK_TICKS, 30);
    }

    public static double sbwAtEngageRange() {
        return safeGet(SBW_AT_ENGAGE_RANGE, 96.0);
    }

    public static double sbwAaRange() {
        return safeGet(SBW_AA_RANGE, 140.0);
    }

    public static boolean sbwMuteRadarDetectSound() {
        try {
            return SBW_MUTE_RADAR_DETECT_SOUND.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static double sbwMortarFriendlySafeRadius() {
        return safeGet(SBW_MORTAR_FRIENDLY_SAFE_RADIUS, 10.0);
    }

    public static double sbwVehicleBailoutHpFrac() {
        return safeGet(SBW_VEHICLE_BAILOUT_HP_FRAC, 0.20);
    }

    public static double sbwMortarMaxRange() {
        return safeGet(SBW_MORTAR_MAX_RANGE, 180.0);
    }

    public static double sbwType63MaxRange() {
        return safeGet(SBW_TYPE63_MAX_RANGE, 240.0);
    }

    public static double sbwArtilleryMaxRange() {
        return safeGet(SBW_ARTILLERY_MAX_RANGE, 220.0);
    }

    public static boolean sbwAutoParkAtDepot() {
        try {
            return SBW_AUTO_PARK_AT_DEPOT.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static boolean sbwDepotParkQueueWhenBusy() {
        try {
            return SBW_DEPOT_PARK_QUEUE_WHEN_BUSY.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static boolean sbwVehicleTreeFellingEnabled() {
        try {
            return SBW_VEHICLE_TREE_FELLING.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static boolean sbwVehicleTreeExemptGiantTrunks() {
        try {
            return SBW_VEHICLE_TREE_EXEMPT_GIANT.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static boolean sbwAnimatedBoardingEnabled() {
        try {
            return SBW_ANIMATED_BOARDING.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static boolean perfUnitLodEnabled() {
        try {
            return PERF_UNIT_LOD_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static int perfUnitLodNearBlocks() {
        return safeInt(PERF_UNIT_LOD_NEAR, 96);
    }

    public static int perfUnitLodFarBlocks() {
        return safeInt(PERF_UNIT_LOD_FAR, 192);
    }

    public static int perfUnitLodMidStride() {
        return safeInt(PERF_UNIT_LOD_MID_STRIDE, 4);
    }

    public static int perfUnitLodFarStride() {
        return safeInt(PERF_UNIT_LOD_FAR_STRIDE, 8);
    }

    public static int perfUnitLodWakeTicks() {
        return safeInt(PERF_UNIT_LOD_WAKE_TICKS, 40);
    }

    public static boolean perfClientVehicleSimLod() {
        try {
            return PERF_CLIENT_VEHICLE_SIM_LOD.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static int perfClientVehicleFarSimDistance() {
        return safeInt(PERF_CLIENT_VEHICLE_FAR_SIM_DIST, 96);
    }

    public static boolean perfEmbeddiumVehicleCull() {
        try {
            return PERF_EMBEDDIUM_VEHICLE_CULL.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static int perfTaczAttachmentLodDistance() {
        return safeInt(PERF_TACZ_ATTACHMENT_LOD_DIST, 40);
    }

    public static boolean sbwHostileDronesEnabled() {
        try {
            return SBW_HOSTILE_DRONES_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return false;
        }
    }

    public static double sbwDroneMaxRange() {
        return safeGet(SBW_DRONE_MAX_RANGE, 220.0);
    }

    public static boolean sbwHostileHelicoptersEnabled() {
        try {
            return SBW_HOSTILE_HELICOPTERS_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return false;
        }
    }

    public static double sbwHeliCruiseAgl() {
        return safeGet(SBW_HELI_CRUISE_AGL, 32.0);
    }

    public static double sbwHeliEngageRange() {
        return safeGet(SBW_HELI_ENGAGE_RANGE, 160.0);
    }

    public static int sbwHeliIdleLandTicks() {
        return safeInt(SBW_HELI_IDLE_LAND_SECONDS, 15) * 20;
    }

    public static boolean sbwHostileAirplanesEnabled() {
        try {
            return SBW_HOSTILE_AIRPLANES_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return false;
        }
    }

    public static boolean sbwHostileShipsEnabled() {
        try {
            return SBW_HOSTILE_SHIPS_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static boolean sbwHostileCombinedArmsEnabled() {
        try {
            return SBW_HOSTILE_COMBINED_ARMS_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static double sbwPlaneCruiseAgl() {
        return safeGet(SBW_PLANE_CRUISE_AGL, 72.0);
    }

    public static double sbwPlaneEngageRange() {
        return safeGet(SBW_PLANE_ENGAGE_RANGE, 240.0);
    }

    public static double sbwPlaneCasRange() {
        return safeGet(SBW_PLANE_CAS_RANGE, 640.0);
    }

    public static boolean sbwAircraftCountermeasuresEnabled() {
        try {
            return SBW_AIRCRAFT_COUNTERMEASURES_ENABLED.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static double sbwAircraftMaxSingleHitFraction() {
        return safeGet(SBW_AIRCRAFT_MAX_SINGLE_HIT_FRACTION, 0.45);
    }

    public static double sbwHostileVehicleChance() {
        return safeGet(SBW_HOSTILE_VEHICLE_CHANCE, 0.35);
    }

    public static double sbwHostileHeliChance() {
        return safeGet(SBW_HOSTILE_HELI_CHANCE, 0.25);
    }

    public static double sbwHostilePlaneChance() {
        return safeGet(SBW_HOSTILE_PLANE_CHANCE, 0.18);
    }

    public static double sbwHostileShipChance() {
        return safeGet(SBW_HOSTILE_SHIP_CHANCE, 0.20);
    }

    public static double sbwHostileMortarChance() {
        return safeGet(SBW_HOSTILE_MORTAR_CHANCE, 0.25);
    }

    public static List<String> sbwGroundPool(String faction) {
        return switch (faction) {
            case "RU" -> safeStringList(SBW_POOL_RU_GROUND, List.of("superbwarfare:t_90a", "superbwarfare:bmp_2", "superbwarfare:lav_150"));
            case "US" -> safeStringList(SBW_POOL_US_GROUND, List.of("superbwarfare:m_1a_2", "superbwarfare:bradley", "superbwarfare:humvee"));
            default -> safeStringList(SBW_POOL_TERRORIST_GROUND, List.of("superbwarfare:lav_150", "superbwarfare:yk_12", "superbwarfare:humvee"));
        };
    }

    public static List<String> sbwHeliPool(String faction) {
        return switch (faction) {
            case "RU" -> safeStringList(SBW_POOL_RU_HELI, List.of("superbwarfare:mi_28", "superbwarfare:z_10"));
            case "US" -> safeStringList(SBW_POOL_US_HELI, List.of("superbwarfare:ah_6"));
            default -> safeStringList(SBW_POOL_TERRORIST_HELI, List.of("superbwarfare:ah_6"));
        };
    }

    public static List<String> sbwPlanePool(String faction) {
        return switch (faction) {
            case "RU" -> safeStringList(SBW_POOL_RU_PLANE, List.of("superbwarfare:ju_87", "superbwarfare:j_16"));
            case "US" -> safeStringList(SBW_POOL_US_PLANE, List.of("superbwarfare:a_10a"));
            default -> safeStringList(SBW_POOL_TERRORIST_PLANE, List.of("superbwarfare:ju_87"));
        };
    }

    public static List<String> sbwShipPool(String faction) {
        return switch (faction) {
            case "RU" -> safeStringList(SBW_POOL_RU_SHIP, List.of("superbwarfare:speedboat", "superbwarfare:tiny_speedboat"));
            case "US" -> safeStringList(SBW_POOL_US_SHIP, List.of("superbwarfare:speedboat"));
            default -> safeStringList(SBW_POOL_TERRORIST_SHIP, List.of("superbwarfare:tiny_speedboat"));
        };
    }

    public static List<String> sbwMortarPool() {
        return safeStringList(SBW_POOL_MORTAR, List.of("superbwarfare:mortar", "superbwarfare:type_63"));
    }

    public static List<String> sbwRoleOverrideIds(String roleKey) {
        return switch (roleKey) {
            case "TANK" -> safeStringList(SBW_ROLE_TANK, List.of());
            case "ARTILLERY" -> safeStringList(SBW_ROLE_ARTILLERY, List.of());
            case "SPAA" -> safeStringList(SBW_ROLE_SPAA, List.of());
            case "IFV_APC" -> safeStringList(SBW_ROLE_IFV, List.of());
            case "ATTACK_HELI" -> safeStringList(SBW_ROLE_ATTACK_HELI, List.of());
            case "TRANSPORT_HELI" -> safeStringList(SBW_ROLE_TRANSPORT_HELI, List.of());
            case "PLANE_ATTACK" -> safeStringList(SBW_ROLE_PLANE_ATTACK, List.of());
            case "PLANE_FIGHTER" -> safeStringList(SBW_ROLE_PLANE_FIGHTER, List.of());
            case "PLANE_GUNSHIP" -> safeStringList(SBW_ROLE_PLANE_GUNSHIP, List.of());
            case "PLANE_TRANSPORT" -> safeStringList(SBW_ROLE_PLANE_TRANSPORT, List.of());
            case "SHIP" -> safeStringList(SBW_ROLE_SHIP, List.of());
            default -> List.of();
        };
    }

    private static List<String> safeStringList(ForgeConfigSpec.ConfigValue<List<? extends String>> cfg,
                                               List<String> fallback) {
        try {
            List<? extends String> raw = cfg.get();
            if (raw == null) return fallback;
            List<String> out = new ArrayList<>(raw.size());
            for (String s : raw) {
                if (s != null && !s.isBlank()) out.add(s.trim());
            }
            return out;
        } catch (IllegalStateException notLoadedYet) {
            return fallback;
        }
    }

    // Config values throw IllegalStateException if read before the file loads.
    // Catch that and fall back to SEM-equivalent defaults instead of crashing.
    private static double safeGet(ForgeConfigSpec.DoubleValue value, double fallback) {
        try {
            return value.get();
        } catch (IllegalStateException notLoadedYet) {
            return fallback;
        }
    }

    // One faction's 4 config values bundled together
    private record Entry(ForgeConfigSpec.DoubleValue health,
                         ForgeConfigSpec.DoubleValue speed,
                         ForgeConfigSpec.DoubleValue detectionRange,
                         ForgeConfigSpec.DoubleValue spreadMultiplier) {
    }

    // One weapon class's tuning bundle: nickname + 4 combat multipliers
    // + 3 behaviour values (engage distance, shoot distance, approach speed)
    private record ClassEntry(ForgeConfigSpec.ConfigValue<String> nickname,
                              ForgeConfigSpec.DoubleValue spreadMultiplier,
                              ForgeConfigSpec.DoubleValue falloffMultiplier,
                              ForgeConfigSpec.DoubleValue burstMultiplier,
                              ForgeConfigSpec.DoubleValue cooldownMultiplier,
                              ForgeConfigSpec.DoubleValue engageDistance,
                              ForgeConfigSpec.DoubleValue shootDistanceMultiplier,
                              ForgeConfigSpec.DoubleValue approachSpeedMultiplier,
                              ForgeConfigSpec.BooleanValue crouchWhileFiring,
                              ForgeConfigSpec.DoubleValue crouchSpreadMultiplier,
                              ForgeConfigSpec.DoubleValue patienceMultiplier,
                              ForgeConfigSpec.DoubleValue flankDurationMultiplier,
                              ForgeConfigSpec.DoubleValue rushSpeedMultiplier,
                              ForgeConfigSpec.BooleanValue forcedRush,
                              ForgeConfigSpec.DoubleValue retreatHealthMultiplier,
                              ForgeConfigSpec.DoubleValue closeRangeMultiplier,
                              ForgeConfigSpec.DoubleValue kiteDistance,
                              ForgeConfigSpec.DoubleValue proneDistance,
                              ForgeConfigSpec.DoubleValue sidearmDrawDistance,
                              ForgeConfigSpec.DoubleValue sidearmReturnDistance) {
    }
}
