# Capability Map: Superb Warfare Integration (Better Version of `tacz-simple-enemies-vehicular-warfare`)

## Scope & Confirmed Decisions
- **Soft dependency**: All SBW code lives behind `ModList.get().isLoaded("superbwarfare")` and `SuperbWarfareMixinPlugin` (`sem_classsystem.superbwarfare.mixins.json`) so the mod still runs cleanly without Superb Warfare. FCP 2.0+ (`fcp`) engine-start + separate driver/turret seat compat is also soft-gated via `FcpCompat`.
- **Unit coverage**: Supports `PMC`, `BHQ`, `VDF` (`VdfUnitEntity`, `PathfinderMob`), plus `RU`, `US`, and `TerroristUnitEntity`.
  - **Default**: Owned units (`PMC`, `BHQ`, `VDF`) enabled out of the box; hostile (`RU`, `US`, `Terrorist`) SBW weapons, mortars, and vehicles are **opt-in via config** (default `false`). When enabled, hostiles can **both** board nearby abandoned vehicles/mortars **and** spawn crewed inside armored vehicles / mortar batteries (Night Raids & patrols).
- **Command UX**: Integrated directly into **Field-Link Tablet** (`TabletScreen`) + **Xaero World Map** right-click context orders (no new keybinds or radial wheels).
- **Ammo & Supply**:
  - Owned units consume real ammo/shells/rockets from unit inventory, `RationCrate`/Resupply stockpile, or SBW vehicle containers.
  - Hostile units (when enabled) use capped/issued supply (`virtualAmmo` floor / bounded shell allowance).

---

## Module Map

| Module id | Responsibility | Depends on |
|---|---|---|
| `sbw-core` | Soft-dep bridge, config keys (hostile gates, ranges, safety), SBW safety mixins (`MixinVehicleTurretNaN`, `MixinVehicleMissileAim`, `MixinVehicleDamageRedirect`, `MixinNpcHullYaw`, `MixinVehicleFactionEnergy`, `MixinVehicleTurretLockConsume`), unified `UnitCrewAdapter` abstracting `AbstractUnit` + `VdfUnitEntity`, and `VehicleWeapons` slot classifier | — |
| `sbw-handheld` | Handheld SBW weapons (`AtWeaponGoal`, `SbwWeaponSupport`): Javelin, Igla, RPG, SBW rifles/MGs; class wiring (`HEAVY` = AT/Javelin, `SNIPER`/designated = Igla, `JACK` = flex); smart anti-armor/anti-air swap, lock-on delay/telegraph, explosive splash safety, real inventory ammo | `sbw-core` |
| `sbw-mortar` | Indirect fire (`ManMortarGoal`, `MortarSupport`): `MortarEntity` + `Type63Entity` aiming via `TrajectoryCalculator`, fire-mission queue, forward-observer spotter link (allied `SNIPER` / `CommsRadar` / Tablet mark), min-range friendly-fire veto, overrun self-defense & re-man | `sbw-core` |
| `sbw-vehicle-ground` | Ground vehicles (`DriveVehicleGoal`, `VehicleDriver`, `TurretGunnerGoal`, `BoardVehicleGoal`, `BailOutVehicleGoal`): hull-width A* + K-turn/pivot steering, front-armor facing, IFV troop dismount (keeps driver+gunner), SPAA air priority, smoke/bailout, multi-seat gunner & TOW/ZiS-3 emplacement support (`ManEmplacementGoal`) | `sbw-core`, `sbw-handheld` |
| `sbw-c2-orders` | Field-Link Tablet (Squad/Radar vehicle, mortar, fire-mission & dismount controls) + Xaero World Map orders + Guard Post emplacement linking | `sbw-core`, `sbw-mortar`, `sbw-vehicle-ground` |

**Build order**: `sbw-core` → `sbw-handheld` → `sbw-mortar` → `sbw-vehicle-ground` → `sbw-c2-orders`

---

## Key Improvements Over Original (`tacz-simple-enemies-vehicular-warfare`)

1. **Unified `UnitCrewAdapter` instead of hardcoding `AbstractUnit`**: Original ignores `VdfUnitEntity` (`PathfinderMob`) and `TerroristUnitEntity` rules. One lightweight adapter lets PMC, BHQ, VDF, RU, US, and Terrorists all use vehicles, mortars, and SBW guns cleanly.
2. **Smart Weapon Switching & Lock-On Telegraph (`sbw-handheld`)**:
   - Original keeps AT troops holding launchers or firing Javelins instantly without warning; `VdfUnitEntity`/SEM units will swap to Javelin/Igla **only when engaging armor/air/heavy targets** and revert to rifle/sidearm vs infantry, enforce `isExplosiveShotUnsafe` blast clearance, and include a realistic lock-on delay/sound before launch.
3. **Spotter-Linked Mortars & Overrun Recovery (`sbw-mortar`)**:
   - Original permanently abandons mortars on overrun and relies on blind manual marks; ours links allied units with LoS (and `CommsRadar` / Tablet fire missions) as forward observers, checks minimum safe radius around friendlies, and temporarily pulls a rifle/pistol to defend when rushed inside deadzone (`< 28m`) before re-manning.
4. **Cleaner Ground Vehicle AI + Class Roles (`sbw-vehicle-ground`)**:
   - Replaces `tacz_sewv`'s 2,800-line multi-planner overlap with a single hull-dimension A* + smooth lookahead + clean wheeled K-turn / tracked pivot controller, adds tank front-armor angling, class-aware IFV dismount (dismounts `SMG`/`SHOTGUN`/`HEAVY` while keeping `HEAVY_MG`/`RIFLE` crew aboard), and integrates static TOW/Kornet/ZiS-3 emplacements with Guard Posts.
5. **Zero Extra Clutter (`sbw-c2-orders`)**:
   - No extra TDT item, keybinds, or radial wheel — boarding, dismount, mortar crew assignment, and artillery fire missions plug straight into `TabletScreen` and Xaero World Map right-click menus.
6. **True Soft-Dep & Mod Compatibility**:
   - Uses `@WrapOperation` / low-priority `require = 0` guards and `SuperbWarfareMixinPlugin` so running without Superb Warfare (or alongside other vehicle packs) never crashes.
