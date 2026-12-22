# Implementation Plan: Superb Warfare Ground Vehicles, Mortars, Emplacements & Handheld AT/AA

Source specs:
- [capability-map.md](file:///c:/Users/Poseidon/Documents/GitHub/Simple-Enemy-Mod-ClassSystem/spec/capability-map.md)
- [SPEC-sbw-core.md](file:///c:/Users/Poseidon/Documents/GitHub/Simple-Enemy-Mod-ClassSystem/spec/SPEC-sbw-core.md)
- [SPEC-sbw-handheld.md](file:///c:/Users/Poseidon/Documents/GitHub/Simple-Enemy-Mod-ClassSystem/spec/SPEC-sbw-handheld.md)
- [SPEC-sbw-mortar.md](file:///c:/Users/Poseidon/Documents/GitHub/Simple-Enemy-Mod-ClassSystem/spec/SPEC-sbw-mortar.md)
- [SPEC-sbw-vehicle-ground.md](file:///c:/Users/Poseidon/Documents/GitHub/Simple-Enemy-Mod-ClassSystem/spec/SPEC-sbw-vehicle-ground.md)
- [SPEC-sbw-c2-orders.md](file:///c:/Users/Poseidon/Documents/GitHub/Simple-Enemy-Mod-ClassSystem/spec/SPEC-sbw-c2-orders.md)

## Overview
Integrate Superb Warfare (0.8.9+) + optional FCP 2.0+ ground combat systems cleanly into `sem_classsystem` as a strict soft dependency (`ModList.get().isLoaded("superbwarfare")` + `SuperbWarfareMixinPlugin`). Owned units (`PMC`, `BHQ`, `VDF`) operate handheld launchers/guns (Javelin, Igla, RPG), mortars (`MortarEntity`, `Type63Entity`), ground vehicles (Tanks, IFVs, APCs, Cars, SPAA), and static emplacements (TOW, Kornet, ZiS-3) out of the box via Field-Link Tablet & Xaero Map orders, using real inventory/crate supply. Hostile units (`RU`, `US`, `Terrorists`) are opt-in via config (`false` by default) and can both board nearby empty vehicles/mortars and spawn crewed in Night Raids/patrols. Air & naval vehicles are deferred to V2.

## Architecture Decisions
- **True Soft-Dep Isolation**: Zero `com.atsuishio.superbwarfare.*` or `frontline.*` imports outside `compat/sbw/` and `mixin/compat/`. Goal registration goes through a single `SbwAiHooks.registerGoals(Mob)` guarded by `SbwCompat.isLoaded()`.
- **Unified `UnitCrewAdapter`**: Abstracts `AbstractUnit` (`PmcUnitEntity`, `BhqUnitEntity`, `RUunitEntity`, `USunitEntity`, `TerroristUnitEntity`) and `VdfUnitEntity` (`PathfinderMob`) for owner UUID, ally checks, `WeaponClass`, inventory `IItemHandler`, and `persistentData`.
- **Persistent Assignment Across Quit/Reload (Fixes `tacz_sewv` bug)**: Store `mortarUuid`, `mortarLastPos`, `vehicleUuid`, `preferredSeat`, and `fireMission` in unit `persistentData` NBT instead of transient runtime `entity.getId()`. Never clear a pending UUID claim when `ServerLevel.getEntity(uuid)` returns `null` during chunk load; walk toward `lastPos` and resolve once loaded, releasing only if verified dead/removed or unassigned by player.
- **Cave/Pinhole-Proof Ground Vehicle Navigator (Fixes `tacz_sewv` bug)**: One unified hull-footprint A* (`GroundVehicleNodeEvaluator`) that rejects cave roofs/overhangs (`!canSeeSky` / ceiling `< hullHeight + 1.5`), steep drops (`> 1.5` blocks), and enclosed pit/pinhole traps (`>= 2-3` walled sides without `<= 1.0` climb-out), removes blind direct-steer fallback off ledges, reverses along a breadcrumbed trail of recent clear positions, and applies temporary obstacle-cell penalties to force alternate-angle A* reroutes.
- **Zero Clutter C2**: All player commands live in `TabletScreen` + Xaero World Map right-click menus via bounded `PacketSbwOrder` (no new items, keybinds, or radial wheels).

## Task List

### Phase 1: Foundation (`sbw-core`)
- [ ] Task 1: Add `[superbwarfare]` config section + `SbwCompat`, `FcpCompat`, and `UnitCrewAdapter`
- [ ] Task 2: Add core SBW & FCP safety mixins (`MixinVehicleTurretNaN`, `MixinVehicleMissileAim`, `MixinVehicleDamageRedirect`, `MixinVehicleAiEngine`, `MixinNpcHullYaw`, `MixinVehicleFactionEnergy`, `MixinVehicleTurretLockConsume`)
- [ ] Task 3: Implement `VehicleWeapons` seat/slot classifier & `HullClassifier` (`TANK`, `IFV_APC`, `CAR`, `SPAA`, `EMPLACEMENT`)

### Checkpoint: Foundation
- [ ] `.\gradlew.bat compileJava` passes; mod boots both with and without `superbwarfare` jar

### Phase 2: Handheld SBW & Javelin/Igla (`sbw-handheld`)
- [ ] Task 4: Implement `SbwWeaponSupport` (weapon classification, real owned ammo/crate lookup, issued hostile ammo, blast-safety check)
- [ ] Task 5: Implement `SbwHandheldWeaponGoal` (RPM fire loop, body-square `faceTarget`, Javelin/Igla lock-on telegraph, smart anti-armor/anti-air swap) & wire into `AbstractUnit` + `VdfUnitEntity`

### Checkpoint: Handheld SBW
- [ ] Units fire Javelin/Igla/RPG/SBW guns, swap launchers vs tanks/air, consume real owned ammo, and refuse unsafe close shots

### Phase 3: Persistent Mortars & Spotter Fire (`sbw-mortar`)
- [ ] Task 6: Implement `MortarSupport` (persistent UUID+BlockPos NBT claims, `TrajectoryCalculator` steep-arc solver, real shell extraction, friendly-fire target veto, chunk tickets)
- [ ] Task 7: Implement `ManMortarGoal` (reload-safe recovery, spotter link via `SNIPER`/squad LoS/`CommsRadar`/fire mission, close-range rifle defense + auto re-man, hostile battery spawn hook)

### Checkpoint: Mortars
- [ ] Mortar crew persists across quit/reload, hits spotter/mission targets, obeys friendly safety radius, defends when rushed, and re-mans

### Phase 4: Ground Vehicles & Static Emplacements (`sbw-vehicle-ground`)
- [ ] Task 8: Implement `GroundVehicleNodeEvaluator` & `GroundVehicleNavigator` (hull-footprint A*, cave/pinhole rejection, breadcrumb reverse, penalized alternate-angle reroute)
- [ ] Task 9: Implement `BoardVehicleGoal` & `BailOutVehicleGoal` (persistent hull UUID, FCP engine-start, <20% HP/fire bailout)
- [ ] Task 10: Implement `DriveVehicleGoal` (tank front-armor angling, standoff rings, IFV class-aware passenger dismount/re-board, SPAA air focus)
- [ ] Task 11: Implement `TurretGunnerGoal`, `ManEmplacementGoal` (TOW/Kornet/ZiS-3 + Guard Post pairing), and opt-in hostile vehicle boarding & Night Raid/patrol spawns

### Checkpoint: Ground Vehicles & Emplacements
- [ ] Tanks/IFVs/TOWs drive cleanly around obstacles without entering caves/pinholes, reroute when blocked, shoot multi-seat turrets, dismount assault squads, and bail out on wreck

### Phase 5: Tablet & Xaero C2 Orders (`sbw-c2-orders`)
- [ ] Task 12: Add `PacketSbwOrder` (board, dismount, man mortar/emplacement, fire mission, cancel) + unit role/hull status sync
- [ ] Task 13: Integrate SBW actions & telemetry into `TabletScreen` and Xaero World Map right-click menus (cleanly hidden when SBW absent)

### Checkpoint: Complete
- [ ] `.\gradlew.bat build` succeeds; all 5 module specs verified end-to-end

## Risks and Mitigations
| Risk | Impact | Mitigation |
|---|---|---|
| Foreign vehicle packs (DNV, FCP) also `@Redirect` `DamageModifier.compute` | High (crash at boot) | Use `priority = 900, require = 0` on `MixinVehicleDamageRedirect` and guard gracefully |
| `VdfUnitEntity` extends `PathfinderMob` (not `AbstractUnit`) | Med | Route all SBW AI through `UnitCrewAdapter`; inject SBW goals in both `VdfUnitEntity.registerGoals` and SEM unit goal mixin |
| Mortar chunk unload / entity reload order on world rejoin | High | Persist `mortarUuid` + `mortarLastPos` in `persistentData`; hold/walk toward `mortarLastPos` and never auto-drop claim when `getEntity(uuid)` is temporarily `null` |
| Vehicle stuck in caves/pinholes or spinning on walls | High | Strict sky/ceiling/enclosure check in `GroundVehicleNodeEvaluator`, no blind direct-steer off cliffs, breadcrumb reverse + penalized A* reroute |
| `SuperbWarfare` absent at runtime | High | Keep zero SBW imports outside `compat/sbw/` + `mixin/compat/` gated by `SuperbWarfareMixinPlugin` |

## Open Questions
- None.
