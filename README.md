# MiP-PartB-C

Paper plugin for the MIP monitoring station (B) and operator station (C).

## Build

Requires Java 21 and Gradle. Run:

```bash
gradle build
```

The plugin jar is created in `build/libs/`.

## Compatibility

Targets Paper API 1.21.1. Compatibility with a hybrid NeoForge/Paper server must be verified on the actual server build; it is not guaranteed by compilation against Paper.

## Commands

- `/mipbc start` — start a 6-minute (360-second) round.
- `/mipbc stop` — stop the timer.
- `/mipbc reset` — reset all device state.
- `/mipbc status` — show current state.
- `/mipbc setmonitor` — bind the block under the admin to B's terminal.
- `/mipbc setconsole` — bind the block under the admin to C's terminal.
- `/mipbc role <monitor|operator> <player>` — assign a role.
- `/mipbc monitor` and `/mipbc console` — open the respective interface as an admin.

## Current prototype scope

- Server-side six-minute timer and shared device state.
- Prerequisite validation: depressurize before closing intake; close intake before circulation; stabilize circulation before supply; finish supply before release.
- Manual target inputs: 120 kPa and 80%.
- Failed actions do not mutate puzzle state.
- Role assignment is persisted in the plugin config.

## Known limitations before live deployment

- The monitor inventory is currently a snapshot when opened; automatic live refresh still needs implementation.
- The isolation state is currently initialized as closed and has no operator action; bind it to the map's actual door/region state before gameplay.
- The round timer and device state are currently in memory and reset on server restart.
- Chat input is used for numeric calibration; a dedicated anvil/sign-style input UI may be preferable.
- Build and in-game testing are still required on the target server.
