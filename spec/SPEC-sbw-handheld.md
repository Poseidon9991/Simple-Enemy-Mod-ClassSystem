# Spec: `sbw-handheld` — V1

## Objective
Enable `PMC`, `BHQ`, `VDF`, and (when config-enabled) hostile `RU`/`US`/`Terrorist` units on foot to operate Superb Warfare handheld launchers (Javelin, Igla, RPG) and SBW firearms via `SbwHandheldWeaponGoal`, with class integration, lock-on warning delay, smart anti-armor/anti-air switching, splash safety, and realistic owned ammo.

## Tech Stack
- Built on `sbw-core` (`UnitCrewAdapter`, `SbwCompat`) + existing `WeaponClassSupport`, `UnitWeaponFallbackGoal`, `RationCrate` / `UnitAmmoService`

## Commands
```powershell
.\gradlew.bat compileJava
```

## Project Structure
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/SbwWeaponSupport.java` — item/gun classification (`AT`, `AA`, `SNIPER`, `SMALL_ARMS`), lock-on & target rules, inventory ammo/rocket consumption
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/SbwHandheldWeaponGoal.java` — `Goal` (Flag.LOOK) ticking `GunData.tick`, reload/bolt, lock-on telegraph, body-square `faceTarget`, and `gun.shoot(unit, spread, true, target.getUUID())`
- Integration hooks in `UnitWeaponFallbackGoal` / `VdfGunAttackGoal` / `MixinRangedGunAttackGoal`

## Code Style
- Keep TaCZ `RangedGunAttackGoal` untouched for TaCZ guns; `SbwHandheldWeaponGoal` activates only when `SbwWeaponSupport.usableGun(mainHand)` is non-null or when smart-swapping an owned backup AT/AA launcher from unit inventory.

## Testing Strategy
- Compile check via `.\gradlew.bat compileJava`.
- Functional checks (in-game): PMC `HEAVY` with Javelin + rifle swaps to Javelin against SBW tank, plays lock-on delay, fires top-attack missile consuming 1 rocket from inventory, swaps back to rifle vs zombie; `SNIPER` with Igla targets flying unit/heli; refuses close-range explosive shot inside `isExplosiveShotUnsafe` radius.

## Boundaries
- Always: Square unit body yaw (`yBodyRot`, `setYRot`, `setXRot`) before calling `gun.shoot(..., true, target.getUUID())` so Javelin/Igla stay within SBW's 80° guidance cone. Catch `Throwable` around `gun.shoot` and latch gracefully if a third-party mod breaks SBW's fire path.
- Ask first: Giving hostile RU/US/Terrorist units Javelins in default loadouts while `hostileSbwWeaponsEnabled` is `false`.
- Never: Give owned units free/infinite Javelin or Igla ammo; never fire explosive launchers inside friendly blast radius.

## Success Criteria
1. Units holding SBW rifles/MGs/snipers/launchers tick `GunData`, auto-reload from real inventory (owned) or capped issued supply (hostiles, when enabled), and pace fire by `GunProp.RPM` + `FireMode`.
2. **Smart Swap (better than `tacz_sewv`)**: Owned units carrying both a primary rifle and an SBW launcher (`Javelin`/`Igla`/`RPG`) automatically draw the AT launcher when targeting an SBW `VehicleEntity` (or `Igla` against airborne/flying targets) and switch back to their firearm against infantry.
3. **Lock-On Telegraph**: Javelin/Igla require a configurable lock-on dwell (`sbwLauncherLockTicks`, default 30 ticks / 1.5s) with audible cue while maintaining LoS before launch, resetting if LoS breaks.
4. **Blast Safety**: Units refuse to fire `AT` rockets/missiles if shooter or protected allies sit inside blast radius (`WeaponClassSupport.isExplosiveShotUnsafe`), falling back to sidearm/primary.

## Out of Scope (Deferred)
- Hand-thrown SBW grenades (`GrenadeThrowGoal`) — deferred to V2.

## Open Questions
- None.
