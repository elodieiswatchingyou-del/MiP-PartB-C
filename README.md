# MiP-PartB-C

Paper plugin prototype for the MIP monitoring station (B) and operator station (C).

## Build

Requires Java 21 and Gradle:

```bash
gradle build
```

The jar is generated in `build/libs/`.

## Compatibility

Targets Paper API 1.21.1. A NeoForge/Paper hybrid server is not guaranteed to be compatible; test on the exact server distribution.

## Setup

1. Install the jar in the server's `plugins` folder and restart.
2. As an admin, look directly at the block that should act as B's monitor terminal and run `/mipbc setmonitor`.
3. Look at C's operator terminal block and run `/mipbc setconsole`.
4. Look at a physical Minecraft button and run `/mipbc setstart`. Pressing this button starts the six-minute round.
5. Assign the two online players:
   - `/mipbc role monitor <player>`
   - `/mipbc role operator <player>`
6. The start button checks that both roles are online and both terminal blocks are bound before starting.

You can also start the round with `/mipbc start` as an admin. Use `/mipbc reset` to reset the puzzle and `/mipbc status` to inspect it.

## Player interfaces

- B can open the monitor interface only if assigned the MONITOR role. It refreshes once per second and shows the precise countdown and current device readings.
- C can open the operator interface only if assigned the OPERATOR role. It shows controls, not the monitor's private display.
- Each player gets an individual inventory GUI. B and C can keep their different screens open at the same time.
- Numeric pressure/concentration entry is through chat; the operator GUI reopens after the value is entered.

## Current puzzle logic

- Six-minute (360-second) timer.
- Depressurize before closing external intake.
- Close external intake before starting internal circulation.
- Circulation must stabilize before supply.
- Supply must finish before release.
- Calibration targets are 120 kPa and 80%.
- The operator can register that the isolation area is sealed.
- Failed actions do not change device state.

## Known limitations

- The isolation confirmation is currently a manual operator confirmation, not linked to a WorldGuard region or actual door state.
- Timer and puzzle state are in memory and reset on server restart.
- The build workflow must complete successfully before treating the JAR as verified. Hybrid-server compatibility and in-game testing remain outstanding.
