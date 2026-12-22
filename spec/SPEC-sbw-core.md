# Spec: `sbw-core` — V1

## Objective
Provide the soft-dependency Superb Warfare (SBW 0.8.9+) + FCP 2.0+ foundation, safety mixins, unified crew abstraction (`UnitCrewAdapter`) across `AbstractUnit` and `VdfUnitEntity`, config gates, and weapon/vehicle classifiers shared by all SBW AI modules.

## Tech Stack
- Minecraft 1.20.1, Forge 47.4.0, Java 17, MixinGradle 0.7+
- `libs/superbwarfare.jar` (`compileOnly` soft dep, `ModList.get().isLoaded("superbwarfare")`)
- Optional FCP 2.0+ (`fcp` modid) detected reflectively via `FcpCompat` (zero compile-time `frontline.*` imports)

## Commands
```powershell
.\gradlew.bat compileJava
.\gradlew.bat build
```

## Project Structure
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/` — common SBW bridge, `UnitCrewAdapter`, `SbwCompat`, `FcpCompat`, `VehicleWeapons`
- `src/main/java/com/poseidon/sem_classsystem/mixin/compat/` — soft-gated SBW mixins in `sem_classsystem.superbwarfare.mixins.json`
- `src/main/java/com/poseidon/sem_classsystem/config/ClassSystemConfig.java` — `[superbwarfare]` TOML config section

## Code Style
- Every SBW/FCP class reference stays strictly inside `compat/sbw/` or `mixin/compat/` (never imported directly by core entity/packet/UI classes).
- Mixins use `@Pseudo`, `remap = false`, `@Unique semcs$` fields/methods, and `require = 0` where foreign mods may also target the hook.
```java
public static boolean isAllowedForSbw(Mob mob) {
    if (!SbwCompat.isLoaded()) return false;
    if (UnitCrewAdapter.isOwned(mob)) return true;
    return ClassSystemConfig.sbwHostileCrewsEnabled();
}
```

## Testing Strategy
- `.\gradlew.bat compileJava` & `.\gradlew.bat build` pass both with and without SBW classes referenced outside `compat/sbw/`.
- In-game / dev verification: boot without `superbwarfare` jar in runtime `mods/` to confirm zero `ClassNotFoundException` on startup, spawn, and Tablet open; boot with `superbwarfare` jar to verify mixin application in logs.

## Boundaries
- Always: Gate all SBW loading behind `SuperbWarfareMixinPlugin` / `SbwCompat.isLoaded()`. Keep `hostileVehiclesEnabled`, `hostileMortarsEnabled`, and `hostileSbwWeaponsEnabled` defaulting to `false`.
- Ask first: Adding hard dependencies in `mods.toml`, changing `MixinVehicleDamageRedirect` priority if another mod conflicts.
- Never: Import `com.atsuishio.superbwarfare.*` from `client/`, `network/`, `VdfUnitEntity`, or `AbstractUnit` mixins outside `compat/sbw/`.

## Success Criteria
1. Mod boots cleanly with Superb Warfare **absent** (no classload crashes) and **present** (all soft mixins apply cleanly).
2. `UnitCrewAdapter` uniformly resolves owner UUID, team/ally predicate, faction/hostility, `WeaponClass`, inventory `IItemHandler`, and `persistentData` for `PmcUnitEntity`, `BhqUnitEntity`, `VdfUnitEntity`, `RUunitEntity`, `USunitEntity`, and `TerroristUnitEntity`.
3. `MixinVehicleTurretNaN` rejects non-finite `turret/gun` rotations; `MixinVehicleMissileAim` aims ATGM/wire-guided missiles without ballistic loft; `MixinVehicleDamageRedirect` (`priority = 900, require = 0`) translates TaCZ projectiles against SBW armor; `MixinVehicleAiEngine` holds FCP engine-start for AI drivers; `MixinNpcHullYaw`, `MixinVehicleFactionEnergy`, and `MixinVehicleTurretLockConsume` prevent wild spinning, friendly energy drain, and infinite player-only ammo bugs.
4. `VehicleWeapons` classifies every seat's weapon slots into `CANNON`, `MG`, `SPECIAL` (ATGM/AA/heavy), or `MORTAR` with per-tick `ThreadLocal` `GunData` caching.

## Out of Scope (Deferred)
- Aircraft (helicopters, fixed-wing planes, aircraft carriers) and naval ships (`DriveShipGoal`) — deferred to V2.
- ASH Sapsan coordinate missile systems — deferred to V2.

## Open Questions
- None.
