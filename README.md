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
2. As an admin, look directly at B's monitor terminal block and run `/mipbc setmonitor`.
3. Look at C's operator terminal block and run `/mipbc setconsole`.
4. Look at a physical button for B to claim the monitor role and run `/mipbc setbindmonitor`.
5. Look at a physical button for C to claim the operator role and run `/mipbc setbindoperator`.
6. Look at C's separate start button and run `/mipbc setstart`.

After setup, players do the rest themselves:

- A player presses the monitor claim button. That player becomes the **监控员** and receives an explanation of the role and instructions.
- A different player presses the operator claim button. That player becomes the **操作员** and receives an explanation of the role and instructions.
- C presses the start button. The plugin checks that both roles are claimed by two different players, both are online, and both terminal blocks and the start button are configured. Only then does the six-minute round begin.

The start button gives a specific failure message if neither role is claimed, only one role is claimed, or either assigned player is offline. A player cannot claim both roles, and a role already claimed by someone else cannot be overwritten by another player.

Admin commands:
- `/mipbc reset` resets puzzle state but keeps the current role assignments.
- `/mipbc clearroles` clears both role assignments so the players can claim again (cannot be used during a running round).
- `/mipbc status` inspects the current puzzle state.
- `/mipbc start` remains available as an admin start command and performs the same readiness checks.

## Player interfaces

- Only the assigned **监控员** can open the monitor interface. It refreshes once per second and shows the precise countdown and current device readings.
- Only the assigned **操作员** can open the operator interface. It shows controls, not the monitor's private display.
- The eight operator controls are shuffled into random positions across the 27-slot GUI whenever it opens; their positions do not reveal the required sequence.
- Operation progress, success/failure details, circulation/supply completion, and calibration results are sent privately to the **监控员**. The operator receives only a generic submission acknowledgement and must rely on the monitor's reports.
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
- Role assignments are saved in config and persist across restarts until cleared.
- The build workflow must complete successfully before treating the JAR as verified. Hybrid-server compatibility and in-game testing remain outstanding.
