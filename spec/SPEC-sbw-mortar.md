# Spec: `sbw-mortar` — V1

## Objective
Allow owned units (and config-enabled hostiles) to man Superb Warfare `MortarEntity` and `Type63Entity` tubes with realistic owned shell logistics, forward-observer spotter links, friendly-fire safety, and intelligent close-range self-defense + re-manning.

## Tech Stack
- Built on `sbw-core` (`UnitCrewAdapter`, `SbwCompat`, `TrajectoryCalculator` in `libs/superbwarfare.jar`)
- Integrates with `CommsRadarBlockEntity`, `GuardPostBlockEntity`, `RationCrateBlockEntity` / nearby ammo containers

## Commands
```powershell
.\gradlew.bat compileJava
```

## Project Structure
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/MortarSupport.java` — claim tracking (`persistentData` + `EntityData` sync if needed), `TrajectoryCalculator` steep-arc solver, shell extraction (unit inventory -> adjacent crate/emplacement pad -> issued for enabled hostiles)
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ManMortarGoal.java` — `Goal` (MOVE + LOOK priority 1) managing approach, barrel lay (`turretYRot`/`turretXRot`), reload, fire, spotter target acquisition, overrun defense, and chunk tickets

## Code Style
- Store mortar entity ID / fire mission target on unit `persistentData` (or lightweight bridge) so both `AbstractUnit` and `VdfUnitEntity` work identically without entity-specific mixins.

## Testing Strategy
- Compile check via `.\gradlew.bat compileJava`.
- Functional checks: PMC/VDF unit ordered onto `MortarEntity` walks to tube, pulls `MortarShellItem` from inventory or adjacent crate, lays steep trajectory toward a spotted enemy or Tablet/Xaero fire-mission coordinate, fires, refuses shots near allies (`< 10` blocks), temporarily switches to rifle/pistol when an enemy rushes `< 28` blocks, and re-mans the tube once clear.

## Boundaries
- Always: Respect mortar minimum range (`~27` blocks) and check friendly unit radius around target coordinates before firing. Release chunk tickets immediately on death, dismount, mission expiry, or goal stop.
- Ask first: Enabling `hostileMortarsEnabled` by default (must remain `false` default).
- Never: Permanently strand chunk tickets loaded after the crew dies or leaves the tube.

## Success Criteria
1. **Persistent Crew Assignment Across Quit/Reload (fixes `tacz_sewv` bug)**: Store `mortarUuid`, `mortarLastPos`, and `fireMission` in unit `persistentData` NBT (NOT transient `entity.getId()`). On world reload, resolve by `ServerLevel.getEntity(uuid)` or wait/walk toward `mortarLastPos` until the mortar entity loads — **never** drop the claim just because the mortar wasn't resolved on tick 0; only release when the mortar is verified destroyed/removed or explicitly unassigned by the player.
2. **Claim & Approach**: Units walk to their assigned `MortarEntity` / `Type63Entity` without overlapping another unit's claim (self-healing if crew dies/despawns).
3. **Spotter Link (better than `tacz_sewv`)**: Even without direct LoS, a manned mortar can engage targets actively spotted by allied `SNIPER`s, squadmates with LoS, `CommsRadar` detections, or explicit player fire-mission coordinates.
4. **Realistic Owned Ammo**: Owned crews pull real `MortarShellItem` rounds from their own inventory or within 4 blocks of a `RationCrate` / storage chest; when empty, hold fire and notify owner once. Hostiles (when enabled) use config-capped issued shells.
5. **Overrun Recovery (better than `tacz_sewv`)**: If an enemy closes inside the deadzone (`< 28` blocks), the crew pauses mortar duty to fight with its rifle/pistol, then automatically resumes the mortar once the threat is cleared.
6. **Hostile Spawn Batteries (config-gated)**: When `hostileMortarsEnabled = true`, Night Raids / patrol events can optionally spawn a guarded mortar crew outside claim borders.

## Out of Scope (Deferred)
- Self-propelled wheeled/tracked FCP artillery coordinate mode (`ManArtilleryGoal`, HIMARS) — deferred to V2 unless FCP pack vehicles are explicitly requested.

## Open Questions
- None.
