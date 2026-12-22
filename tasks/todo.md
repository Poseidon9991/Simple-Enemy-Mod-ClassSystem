# Task Checklist: Superb Warfare Ground Combat Integration

See [tasks/plan.md](file:///c:/Users/Poseidon/Documents/GitHub/Simple-Enemy-Mod-ClassSystem/tasks/plan.md) for architecture decisions and risks.

---

### Phase 1: Foundation (`sbw-core`)

## Task 1: Config gates, `SbwCompat`, `FcpCompat`, and `UnitCrewAdapter`
**Description:** Add `[superbwarfare]` TOML config keys (hostile vehicles/mortars/weapons default `false`, ranges, lock-on ticks, safety thresholds) and build the soft-dependency facades (`SbwCompat`, reflective `FcpCompat` for FCP 2.0+ engine start) plus `UnitCrewAdapter` unifying `AbstractUnit` and `VdfUnitEntity`.
**Acceptance criteria:**
- [ ] Mod compiles and runs cleanly when `superbwarfare` is absent (`SbwCompat.isLoaded()` returns `false`).
- [ ] `[superbwarfare]` defaults keep hostile vehicle/mortar/weapon usage disabled (`false`) and owned units enabled.
- [ ] `UnitCrewAdapter` resolves owner UUID, ally checks, `WeaponClass`, inventory, and `persistentData` for PMC, BHQ, VDF, RU, US, and Terrorist units.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
**Dependencies:** None
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/config/ClassSystemConfig.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/SbwCompat.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/FcpCompat.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/UnitCrewAdapter.java`
**Estimated scope:** Medium (4 files)

## Task 2: Core SBW & FCP safety mixins
**Description:** Add soft-gated SBW mixins under `mixin/compat/` and register them in `sem_classsystem.superbwarfare.mixins.json`: `MixinVehicleTurretNaN`, `MixinVehicleMissileAim`, `MixinVehicleDamageRedirect` (`priority = 900, require = 0`), `MixinVehicleAiEngine` (FCP hold-start), `MixinNpcHullYaw`, `MixinVehicleFactionEnergy`, and `MixinVehicleTurretLockConsume`.
**Acceptance criteria:**
- [ ] All mixins use `@Pseudo`, `remap = false`, `@Unique semcs$` members, and load only when `superbwarfare` is present.
- [ ] Non-finite turret/gun rotations are rejected; ATGM aiming bypasses ballistic gravity loft; TaCZ bullets translate against SBW armor without conflicting with foreign redirects.
- [ ] FCP 2.0+ AI drivers hold engine-start automatically in `VehicleEntity.baseTick`.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
- [ ] Manual check: Verify mixin load & refmap generation in build log.
**Dependencies:** Task 1
**Files likely touched:**
- `src/main/resources/sem_classsystem.superbwarfare.mixins.json`
- `src/main/java/com/poseidon/sem_classsystem/mixin/compat/MixinVehicleTurretNaN.java`
- `src/main/java/com/poseidon/sem_classsystem/mixin/compat/MixinVehicleMissileAim.java`
- `src/main/java/com/poseidon/sem_classsystem/mixin/compat/MixinVehicleDamageRedirect.java`
- `src/main/java/com/poseidon/sem_classsystem/mixin/compat/MixinVehicleAiEngine.java`
- `src/main/java/com/poseidon/sem_classsystem/mixin/compat/MixinNpcHullYaw.java`
**Estimated scope:** Large (split across 2 focused edits if >5 files: vehicle aim/NaN/engine first, damage/energy/lock second)

## Task 3: `VehicleWeapons` seat/slot classifier & `HullClassifier`
**Description:** Implement per-tick `ThreadLocal` `GunData` snapshot cache, seat weapon role classifier (`CANNON`, `MG`, `SPECIAL`, `MORTAR`), `tryAiFireAssist` for lofted ATGMs, and ground hull classification (`TANK`, `IFV_APC`, `CAR`, `SPAA`, `EMPLACEMENT`; `TRACKED` vs `WHEELED`).
**Acceptance criteria:**
- [ ] Every ground `VehicleEntity` resolves role, locomotion type, and seat weapon slots without mutating/thrashing SBW's static `GunData` map.
- [ ] Aircraft and naval hulls are explicitly classified as non-ground and declined by ground AI.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
**Dependencies:** Task 1
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/VehicleWeapons.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/HullClassifier.java`
**Estimated scope:** Small (2 files)

## Checkpoint: Foundation (After Tasks 1–3)
- [ ] `.\gradlew.bat compileJava` passes with 0 errors
- [ ] `SuperbWarfareMixinPlugin` cleanly gates SBW mixins

---

### Phase 2: Handheld SBW & Javelin/Igla (`sbw-handheld`)

## Task 4: `SbwWeaponSupport` (classification, owned ammo, smart swap & blast safety)
**Description:** Classify SBW `GunItem`s (`AT`, `AA`, `SNIPER`, `SMALL_ARMS`), integrate with `WeaponClass` (`HEAVY` = AT/Javelin, `SNIPER`/designated = Igla, `JACK` = flex), implement owned inventory/crate ammo lookup vs hostile capped issued supply, smart anti-armor/anti-air weapon swap, and `WeaponClassSupport.isExplosiveShotUnsafe` check.
**Acceptance criteria:**
- [ ] Owned units consume real ammo/rockets from unit inventory; empty launchers fall back to primary rifle/sidearm.
- [ ] Units swap to Javelin/AT when targeting armored `VehicleEntity` and Igla when targeting air/flying targets, then swap back vs infantry.
- [ ] Explosive launchers refuse unsafe point-blank/friendly-line shots.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
**Dependencies:** Task 1, Task 3
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/SbwWeaponSupport.java`
- `src/main/java/com/poseidon/sem_classsystem/entity/ai/UnitWeaponFallbackGoal.java`
**Estimated scope:** Small (2 files)

## Task 5: `SbwHandheldWeaponGoal` & goal wiring on all unit types
**Description:** Implement `SbwHandheldWeaponGoal` (`GunData.tick`, reload/bolt, Javelin/Igla lock-on telegraph delay, body-squared `faceTarget`, `gun.shoot(..., true, target.getUUID())`, error latch) and register SBW handheld/crew hooks on `AbstractUnit` (`MixinAbstractUnitGoals`) and `VdfUnitEntity` via `SbwAiHooks`.
**Acceptance criteria:**
- [ ] Both `AbstractUnit` (PMC/BHQ/RU/US/Terrorist) and `VdfUnitEntity` operate SBW guns, Javelin, Igla, and RPGs cleanly.
- [ ] Javelin/Igla wait for lock-on dwell with LoS + audio cue before firing and stay within 80° guidance cone.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
- [ ] Manual check: Test PMC `HEAVY` with Javelin vs tank & zombie, and `VdfUnitEntity` with RPG/SBW rifle.
**Dependencies:** Task 4
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/SbwHandheldWeaponGoal.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/SbwAiHooks.java`
- `src/main/java/com/poseidon/sem_classsystem/mixin/MixinAbstractUnitGoals.java`
- `src/main/java/com/poseidon/sem_classsystem/entity/VdfUnitEntity.java`
**Estimated scope:** Medium (4 files)

## Checkpoint: Handheld SBW (After Tasks 4–5)
- [ ] `.\gradlew.bat compileJava` passes
- [ ] Javelin/Igla/RPG/SBW guns fire, reload from real owned ammo, smart-swap, and obey splash safety

---

### Phase 3: Persistent Mortars & Spotter Fire (`sbw-mortar`)

## Task 6: `MortarSupport` (persistent UUID+BlockPos claims, solver, shell logistics, safety)
**Description:** Implement persistent NBT-backed mortar claims (`mortarUuid` + `mortarLastPos` + `fireMission`, never transient entity IDs), `TrajectoryCalculator` steep-arc solver, real `MortarShellItem` extraction (unit inventory + nearby `RationCrate`/container), friendly-fire target radius check, and chunk-ticket lifecycle helpers.
**Acceptance criteria:**
- [ ] Mortar assignment (`mortarUuid`, `mortarLastPos`, `fireMission`) survives world quit & reload and resolves when the mortar chunk/entity loads.
- [ ] Never fires onto coordinates within friendly blast radius or inside minimum mortar range (~27 blocks).
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
**Dependencies:** Task 1
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/MortarSupport.java`
**Estimated scope:** Small (1 file)

## Task 7: `ManMortarGoal` (spotter link, overrun rifle defense + re-man, hostile batteries)
**Description:** Implement `ManMortarGoal` (MOVE+LOOK priority 1): approach `mortarLastPos`/resolved `MortarEntity`/`Type63Entity`, lay barrel, accept targets from live LoS, allied `SNIPER`/squadmate spotters, `CommsRadar`, or player fire-mission coords; pause mortar when rushed `< 28` blocks to fight with rifle/pistol and re-man once clear; add opt-in `hostileMortarsEnabled` Night Raid / patrol hook.
**Acceptance criteria:**
- [ ] After quit/rejoin, assigned crew walks back to / resumes operating its mortar without player reassignment.
- [ ] Mortar engages targets spotted by forward-observer allies even behind hills/walls, defends itself with firearms if rushed `< 28` blocks, and resumes firing once clear.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
- [ ] Manual check: Assign mortar crew -> fire -> quit world -> reload world -> verify unit resumes mortar automatically.
**Dependencies:** Task 5, Task 6
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ManMortarGoal.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/SbwAiHooks.java`
- `src/main/java/com/poseidon/sem_classsystem/event/NightRaidEvents.java`
**Estimated scope:** Medium (3 files)

## Checkpoint: Mortars (After Tasks 6–7)
- [ ] `.\gradlew.bat compileJava` passes
- [ ] Mortar persistence across quit/reload, spotter link, and overrun recovery verified

---

### Phase 4: Ground Vehicles & Static Emplacements (`sbw-vehicle-ground`)

## Task 8: `GroundVehicleNodeEvaluator` & `GroundVehicleNavigator` (cave/pinhole-proof)
**Description:** Build unified hull-footprint A* node evaluator and steering controller that rejects cave mouths/low overhangs (`!canSeeSky` or ceiling `< hullHeight + 1.5`), steep drops (`> 1.5` blocks), and pit/pinhole traps (`>= 2-3` walled sides / no climb-out path), removes blind direct-steer fallback, maintains a breadcrumb ring buffer of safe clear positions for controlled reverse recovery, and applies temporary obstacle-cell penalties to force alternate-angle reroutes.
**Acceptance criteria:**
- [ ] A* rejects caves, overhangs, steep cliffs, and 1–2 block pit/pinhole traps.
- [ ] When blocked or stalled, vehicle reverses cleanly along its breadcrumbed safe trail and reroutes around the penalized obstacle instead of wedging or spinning.
- [ ] Tracked hulls hold steering every tick; wheeled hulls roll smooth arcs and execute K-turn/reverse on sharp bearing reversals.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
**Dependencies:** Task 3
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/GroundVehicleNodeEvaluator.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/GroundVehicleNavigator.java`
**Estimated scope:** Small (2 files)

## Task 9: `BoardVehicleGoal` & `BailOutVehicleGoal` (persistent hull UUID + safe bailout)
**Description:** Implement persistent vehicle boarding (`vehicleUuid`, `vehicleLastPos`, `preferredSeat` in `persistentData`) supporting both owned orders and reload recovery, plus `BailOutVehicleGoal` at priority 0 when hull HP `< 20%` or burning/wrecked.
**Acceptance criteria:**
- [ ] Ordered crews walk to and board their assigned ground vehicle/seat; dismounted/reloaded crews retain hull memory.
- [ ] Surviving crew bails out before wreck detonation (`< 20%` HP) and transitions immediately to on-foot combat.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
**Dependencies:** Task 1, Task 3
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/BoardVehicleGoal.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/BailOutVehicleGoal.java`
**Estimated scope:** Small (2 files)

## Task 10: `DriveVehicleGoal` (tank angling, IFV troop dismount, SPAA air priority)
**Description:** Implement `DriveVehicleGoal` for ground driver seats (`seat 0`) using `GroundVehicleNavigator`: MBT front-armor angling & standoff ring (35–55m), IFV assault dismount (`SMG`/`SHOTGUN`/`HEAVY` exit on contact while driver + gunner stay aboard, re-board out of combat), SPAA air-target priority (helicopters + flying `Tanya`), and FCP engine hold-start.
**Acceptance criteria:**
- [ ] Tanks keep front hull angled toward primary armor threats and select `CANNON`/`SPECIAL` vs armor and `MG` vs infantry.
- [ ] IFVs dismount assault passengers at combat range while driver/gunner remain inside and provide support.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
**Dependencies:** Task 8, Task 9
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/DriveVehicleGoal.java`
**Estimated scope:** Small (1 file)

## Task 11: `TurretGunnerGoal`, `ManEmplacementGoal`, and opt-in hostile vehicles
**Description:** Implement `TurretGunnerGoal` (non-driver weapon seats + FCP separate turrets), `ManEmplacementGoal` (TOW, Kornet, ZiS-3, HMG reloading from real owned inventory/crate + Guard Post pairing), and opt-in (`hostileVehiclesEnabled`) hostile abandoned-vehicle claiming + crewed tank/IFV Night Raid spawns.
**Acceptance criteria:**
- [ ] Multi-seat turrets (e.g. FCP BMP gunner seats) switch ammo roles and fire ATGMs via `tryAiFireAssist`.
- [ ] Emplacements reload from real owned supplies and can be paired with Guard Posts.
- [ ] Hostile ground vehicles remain disabled when `hostileVehiclesEnabled = false`, and both board abandoned hulls + spawn crewed in Night Raids when `true`.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
- [ ] Manual check: Test tank/IFV terrain avoidance near caves/pits, FCP vehicle start+turret, and TOW emplacement.
**Dependencies:** Task 5, Task 10
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/TurretGunnerGoal.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/ManEmplacementGoal.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/SeekAbandonedVehicleGoal.java`
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/SbwAiHooks.java`
- `src/main/java/com/poseidon/sem_classsystem/event/NightRaidEvents.java`
**Estimated scope:** Medium (5 files)

## Checkpoint: Ground Vehicles & Emplacements (After Tasks 8–11)
- [ ] `.\gradlew.bat compileJava` passes
- [ ] Ground vehicles navigate hills/trees without cave/pinhole traps, reroute cleanly, and multi-seat/emplacements work

---

### Phase 5: Tablet & Xaero C2 Orders (`sbw-c2-orders`)

## Task 12: `PacketSbwOrder` & crew/vehicle telemetry sync
**Description:** Add C2S `PacketSbwOrder` (`BOARD_NEAREST_VEHICLE`, `DISMOUNT_VEHICLE`, `MAN_NEAREST_MORTAR`, `FIRE_MISSION`, `CANCEL_FIRE_MISSION`) with `MAX_UNITS` decoder bounds and owner UUID validation, plus lightweight SBW crew status fields on `UnitMarker` / telemetry snapshot.
**Acceptance criteria:**
- [ ] Packet decoder caps unit counts and verifies sender owns every target unit.
- [ ] Zero SBW class imports in `network/` (`SbwCompat` facade dispatch only).
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat compileJava`
**Dependencies:** Task 7, Task 11
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/network/SemcsNetwork.java`
- `src/main/java/com/poseidon/sem_classsystem/network/PacketSbwOrder.java`
- `src/main/java/com/poseidon/sem_classsystem/map/UnitMarker.java`
**Estimated scope:** Small (3 files)

## Task 13: `TabletScreen` & Xaero World Map order integration
**Description:** Add Board Vehicle / Dismount / Man Mortar / Fire Mission buttons & crew status badges to `TabletScreen` (Squad & Radar apps) and right-click Fire Mission / Board actions to `client/xaero/` — hidden/inert when Superb Warfare is absent.
**Acceptance criteria:**
- [ ] Selecting units in `TabletScreen` allows ordering nearby vehicle boarding, mortar manning, dismount, and Radar-targeted fire missions.
- [ ] Right-clicking Xaero World Map dispatches mortar fire missions to selected mortar crews.
- [ ] Build passes both with Xaero and with `-PnoXaero`, and UI stays unchanged when SBW is absent.
**Verification:**
- [ ] Build succeeds: `.\gradlew.bat build` and `.\gradlew.bat compileJava -PnoXaero`
- [ ] Manual check: Test Tablet & Xaero Map orders in-game with SBW installed and verify clean UI with SBW removed.
**Dependencies:** Task 12
**Files likely touched:**
- `src/main/java/com/poseidon/sem_classsystem/client/TabletScreen.java`
- `src/main/java/com/poseidon/sem_classsystem/client/xaero/SemcsXaeroMapActions.java`
**Estimated scope:** Small (2 files)

## Checkpoint: Complete (After Tasks 12–13)
- [ ] `.\gradlew.bat build` passes cleanly
- [ ] All acceptance criteria across all 5 specs verified
