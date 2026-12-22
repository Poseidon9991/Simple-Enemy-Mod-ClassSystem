# Spec: `sbw-c2-orders` — V1

## Objective
Integrate Superb Warfare unit orders (board vehicle, dismount all, man mortar/emplacement, designate indirect fire mission, vehicle/gunner telemetry) cleanly into the existing **Field-Link Tablet** (`TabletScreen`) and **Xaero World Map** right-click menus — with zero extra items, keybinds, or radial wheels.

## Tech Stack
- Existing `TabletScreen.java`, `SemcsNetwork.java` (`SimpleChannel`), `client/xaero/` (soft-gated via `XaeroSemcsMixinPlugin`), `GuardPostBlockEntity`

## Commands
```powershell
.\gradlew.bat compileJava
```

## Project Structure
- `src/main/java/com/poseidon/sem_classsystem/network/PacketSbwOrder.java` — C2S packet (`BOARD_VEHICLE`, `DISMOUNT_VEHICLE`, `MAN_MORTAR`, `FIRE_MISSION`, `CANCEL_FIRE_MISSION`) with `MAX_UNITS` decoder bounds and owner UUID validation
- `src/main/java/com/poseidon/sem_classsystem/client/TabletScreen.java` — Squad/Radar UI actions & unit status badges (`CREW`, `MORTAR`, `TOW`, `AT`)
- `src/main/java/com/poseidon/sem_classsystem/client/xaero/` — Xaero map context options for nearby owned vehicles/mortars and right-click artillery fire-mission target coords

## Code Style
- Keep all Xaero types inside `client/xaero/` and all SBW entity lookups behind `SbwCompat.isLoaded()` + packet-side ID validation (mirroring `PacketAssignRoute.MAX_UNITS`).

## Testing Strategy
- Compile check via `.\gradlew.bat compileJava` + test without Xaero (`-PnoXaero`) and without SBW.
- Functional checks: open Field-Link Tablet with SBW loaded -> select unit(s) -> order Board Nearby Vehicle / Man Mortar / Dismount; right-click Xaero World Map -> Fire Mission at target block for manned mortars; confirm Tablet works normally when SBW is absent (SBW buttons hidden/disabled cleanly).

## Boundaries
- Always: Validate unit ownership (`ownerUUID.equals(sender.getUUID())`) and cap unit ID array lengths in every new packet decoder. Keep `client/` root free of Xaero imports.
- Ask first: Adding new held items or global keybindings (explicitly excluded by user).
- Never: Send SBW-specific packets or crash `TabletScreen` when Superb Warfare is not installed on client or server.

## Success Criteria
1. **Tablet Squad & Radar Integration**: Selected owned units (`PMC`, `BHQ`, `VDF`) can be ordered to board the nearest friendly/empty vehicle, man the nearest mortar/emplacement, dismount, or shell a Radar-clicked coordinate.
2. **Xaero Map Integration**: Right-clicking the Xaero map allows issuing a **Mortar Fire Mission** at the clicked coordinates for selected mortar crews (or boarding a vehicle marker).
3. **Telemetry**: Tablet unit rows & inspector show mounted vehicle/mortar role, hull HP, and ammo readiness.
4. **Clean Degradation**: When Superb Warfare is not installed, Tablet and Xaero Map behave identically to vanilla `sem_classsystem` with zero clutter.

## Out of Scope (Deferred)
- Standalone Tactical Data Terminal (TDT) item, radial wheel, or dedicated keybinds (deferred / excluded per user preference).

## Open Questions
- None.
