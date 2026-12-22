# Spec: `sbw-vehicle-ground` — V1

## Objective
Enable units (`PMC`, `BHQ`, `VDF`, and config-gated hostiles) to board, drive, gun, dismount from, and bail out of Superb Warfare ground vehicles (Tanks, IFVs, APCs, Cars, SPAA) and static emplacements (TOW, Kornet, ZiS-3, HMG/AA), including FCP 2.0 engine-start & multi-seat support, with cleaner navigation and smarter tactical behavior than `tacz_sewv`.

## Tech Stack
- Built on `sbw-core` + `sbw-handheld`
- SBW `VehicleEntity` seat/input/weapon APIs (`setInput`, `turretAutoAimFromUuid`, `getGunDataMap`, `shoot`) + `FcpCompat` (`startEngineNow` / `holdEngineStart`)

## Commands
```powershell
.\gradlew.bat compileJava
```

## Project Structure
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/HullClassifier.java` — classifies `VehicleEntity` by role (`TANK`, `IFV_APC`, `CAR`, `SPAA`, `EMPLACEMENT`, `OTHER`) & locomotion (`TRACKED`, `WHEELED`)
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/GroundVehicleNavigator.java` — single unified hull-width A* (`GroundVehicleNodeEvaluator`), path straightening, lookahead, wheeled K-turn/reverse vs tracked pivot, and clean unstuck backup
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/DriveVehicleGoal.java` — driver seat (`seat 0`) tactical positioning (tank front-armor angling, standoff rings, SPAA air priority, IFV troop dismount, FCP start-hold)
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/TurretGunnerGoal.java` — non-driver weapon seats (FCP multi-seat turrets, passenger MGs) with role switching & ATGM fire-assist
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/ManEmplacementGoal.java` — TOW/Kornet/ZiS-3/HMG reloading (real owned inventory/crate vs hostile issued) + Guard Post pairing
- `src/main/java/com/poseidon/sem_classsystem/compat/sbw/ground/BoardVehicleGoal.java` & `BailOutVehicleGoal.java`

## Code Style
- Keep pathfinding, steering, and tactical positioning cleanly separated (no 2,800-line monoliths).
- Reuse `WeaponClassSupport` for IFV passenger dismount selection (`SMG`/`SHOTGUN`/`HEAVY` dismount to fight; `HEAVY_MG`/driver/gunner stay aboard).

## Testing Strategy
- Compile check via `.\gradlew.bat compileJava`.
- Functional checks: order PMC/BHQ/VDF squad to board tank/IFV/TOW; verify tracked tank pivots & keeps front armor toward enemy tank while switching between `CANNON` (armor) and `MG` (infantry); verify FCP vehicle starts engine and seat 1 turret fires; verify crew bails out below 20% hull HP and fights on foot; verify hostiles (when enabled) can board abandoned hulls and spawn crewed in Night Raids.

## Boundaries
- Always: Only drive `EngineType` ground hulls (decline helicopters/planes/ships). Never crush friendly units (`MixinVehicleCrushAllies` / friendly velocity filter). Keep FCP compat isolated in `FcpCompat`.
- Ask first: Enabling `hostileVehiclesEnabled` by default (`false` default).
- Never: Allow an AI crew to drive an air/naval hull with ground steering inputs.

## Success Criteria
1. **Cave/Pinhole Avoidance & Smart Rerouting (fixes `tacz_sewv` bug)**:
   - `GroundVehicleNodeEvaluator` scores full hull-footprint clearance (`halfWidth`/`halfLength`) and **rejects**:
     - cave mouths / low-overhead tunnels (`!canSeeSky` or ceiling clearance `< hullHeight + 1.5`) when routing overland,
     - steep un-climbable drops (`drop > 1.5` blocks) and **pinholes / enclosed pits** (cells walled `>= 2` blocks high on `>= 2–3` sides or depressions lacking a `<= 1.0`-block climb-out path).
   - **No blind cliff/hole steering**: if A* finds no safe path, the vehicle holds a safe firing position or picks a wide flank node — never drives straight off ledges or into caves.
   - **Breadcrumb Reverse + Penalized Alternate Reroute**: record a ring buffer of recent safe ground positions; when stalled, reverse along the breadcrumbed trail (never deeper into a hole), add a short-lived cost penalty around the blocked obstacle cell, and force an alternate-angle A* reroute around it.
2. **Persistent Crew Assignment Across Quit/Reload**: Store assigned vehicle UUID + preferred seat index in unit `persistentData` NBT so dismounted/reloaded crews remember their hull across restarts.
3. **Clean Unified Mobility**: Tracked hulls pivot smoothly and hold steering inputs every tick (`VehicleEntity` ramp requirement); wheeled hulls roll arcs and execute clean K-turn/reverse maneuvers when facing >110° off-bearing or blocked ahead.
4. **Role-Smart Ground Combat (better than `tacz_sewv`)**:
   - **MBT/Tank**: holds armor standoff ring (35–55m), angles front hull toward primary threat, selects `CANNON`/`SPECIAL` vs armor and `MG` vs infantry.
   - **IFV/APC**: closes to ~24m, dismounts passenger assault classes (`SMG`/`SHOTGUN`/`HEAVY` with AT) while driver + turret gunner stay mounted and provide overwatch; re-boards passengers when combat ends.
   - **SPAA**: prioritizes airborne entities (`Helicopter`/flying `Tanya` players & units) over ground infantry.
5. **FCP 2.0 Compat**: Automatically holds/starts FCP engines (`MixinVehicleAiEngine`) and wires `TurretGunnerGoal` on weaponless-driver / separate-turret FCP hulls.
6. **Realistic Owned Ammo & Bailout**: Owned crews draw vehicle ammo/missiles from unit inventory or vehicle container before falling back; crew bails out safely before wreck explosion (`< 20%` HP or burning) and fights on foot.
7. **Hostile Vehicles (config-gated)**: When `hostileVehiclesEnabled = true`, RU/US/Terrorists can claim nearby empty ground vehicles and spawn crewed in Night Raids/patrols.

## Out of Scope (Deferred)
- Helicopters (`DriveHelicopterGoal`), fixed-wing planes (`DrivePlaneGoal`), naval ships (`DriveShipGoal`), and FCP wheeled mortar vehicles — deferred to V2.

## Open Questions
- None.
