# Robot Agent

Our app for the Reeman UVC robot's head unit. It owns the serial line to the robot's base, so it can switch the UV lamps off and read the person sensor with no network. **Private:** it describes a hospital robot's weak points. The spec is `HEAD_UNIT_APP_SPEC.md` in the private `beta` folder, not in this repo.

## What's in it

| Part | Where | Notes |
|---|---|---|
| Safety logic | `core/` (plain Kotlin) | Frames, command allowlist, sensor, motion, lamp controller, faults, phone API (HTTP, `WS /v1/stream`, pairing). Tested on the laptop |
| Robot facts and numbers | `core/.../Tuning.kt` | Every value tomorrow's tests may change, each marked TESTED, CODE, GUESS or UNKNOWN |
| Android app | `app/` | Serial port (Reeman's native library), foreground service, `:guardian` process, screen, voice, HTTP on port 8765 |
| Laptop driver | `tools/agent.sh` | Install, start, watch, stream, pair, lamp tests, kill test, restore. `tools/ws_watch.py` watches the stream |

## Safety defaults

- **Lamps are locked** until `agent unlock` (a file in the app's folder). A reboot locks them again.
- **No autostart.** Installing changes nothing until the agent is started by hand; a reboot gives the port back to Reeman's app. Autostart is stage 2 (spec section 9).
- Only commands on the allowlist in `Commands.kt` can be sent. `208 2 3 4` can't be added: a check refuses it at start-up and at send time.
- OFF on every start, OFF repeated three times, OFF also over the navigation computer's web API, OFF from the crash handler and from the guardian process.
- **Pairing is off** until `agent pairing on` (the file `files/require_pairing`, kept across reboots). Then lamp on, lease, sensor and settings need a token from `agent pair`; STOP, OFF and reading state never do.

## Build and test

```bash
export JAVA_HOME=~/Library/Java/JavaVirtualMachines/jbr-21.0.11/Contents/Home
./gradlew :core:test :app:assembleDebug
```

Replay a raw capture through the agent's logic: `./gradlew -q :core:replay -Pcap=/path/cap.bin`.
Dry-run `tools/agent.sh` with no robot: `./gradlew -q :core:fakeAgent`, then `AGENT_NO_ADB=1 tools/agent.sh watch` (or `stream`). With tokens: `AGENT_REQUIRE_PAIRING=1 ./gradlew -q :core:fakeAgent`; it prints the pairing code the robot would show, for `AGENT_NO_ADB=1 tools/agent.sh pair`.

## Not done yet

Auto-charge (R14), Wi-Fi setup (R15), being the home app, the task engine (Phase 2), and the phone's use of tokens and the stream (it polls `GET /v1/state` and has no token yet, so pairing stays off).
