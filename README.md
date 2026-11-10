# Robot Agent

Our app for the Reeman UVC robot's head unit. It owns the serial line to the robot's base, so it can switch the UV lamps off and read the person sensor with no network. **Private:** it describes a hospital robot's weak points. The spec is `HEAD_UNIT_APP_SPEC.md` in the private `beta` folder, not in this repo.

## What's in it

| Part | Where | Notes |
|---|---|---|
| Safety logic | `core/` (plain Kotlin) | Frames, command allowlist, sensor, motion, lamp controller, faults, phone API (HTTP, `WS /v1/stream`, pairing, settings), idle auto-charge (`Charge.kt`), Wi-Fi setup and a dormant PIN utility (`WifiSetup.kt`), routines run on the robot (`Tasks.kt`, `TaskEngine.kt`, Phase 2). Tested on the laptop |
| Robot facts and numbers | `core/.../Tuning.kt` | Every value tomorrow's tests may change, each marked TESTED, CODE, GUESS or UNKNOWN |
| Android app | `app/` | Serial port (Reeman's native library), foreground service, `:guardian` process, screen, voice, HTTP on port 8765, Wi-Fi setup screen (`WifiScreen.kt`, `WifiHead.kt`) |
| Laptop driver | `tools/agent.sh` | Install, start, watch, stream, pair, lamp tests, kill test, restore. `tools/ws_watch.py` watches the stream |

## Safety defaults

- **UV has no development unlock gate.** It is available after installation and reboot without `agent unlock`. Starting UV still requires the normal countdown and operating interlocks. The retired `agent lock` command fails explicitly; use `agent stop` to stop activity.
- **No autostart.** Installing changes nothing until the agent is started by hand; a reboot gives the port back to Reeman's app. Autostart is stage 2 (spec section 9).
- Only commands on the allowlist in `Commands.kt` can be sent. `208 2 3 4` can't be added: a check refuses it at start-up and at send time.
- OFF on every start, OFF repeated three times, OFF also over the navigation computer's web API, OFF from the crash handler and from the guardian process.
- **Auto-charge is locked** until `agent charge-unlock` (`files/charge_unlocked`), because it drives the robot. A reboot locks it again. Unlocked, a robot with no run, still for 2 min and at or under the phone's low-battery level (never under 20%) warns for 10 s, sends OFF, then drives to its pile (`nav_point[<pile>]`, or `dock:start` when it is already where it last charged). Motion or STOP during the warning calls it off; STOP also snoozes it for 10 min. Lamps are refused during a trip.
- **Wi-Fi setup** opens directly from Robot settings → Connections → Manage Wi-Fi. No local setup PIN is required. The head unit joins first; only if it did does the navigation computer get `wifi[ssid …;pwd …]`. Then both networks are compared. The password never goes into the log, the state or the phone link. The legacy `agent pin` utility remains available but does not gate this screen. See [deferred decisions](docs/DEFERRED_DECISIONS.md) before revisiting access controls.
- **Routines are locked** until `agent tasks-unlock` (`files/tasks_unlocked`), because they drive the robot from point to point. A reboot locks them again. Each mover has its own lock: unlocking routines doesn't unlock the charge trip, or the reverse. Trips are `nav_point[<point>]` over serial; `goal:nav` isn't on the allowlist. **The clock never starts a routine** (R23).
- **A lost phone ends a routine** (lamps off at the 5 s lease), as in Phase 1, until `Tuning.phoneAwayCarriesOn` is turned on after runbook rows 2 and 3 (R28). Then the routine finishes (R24), the report says how long the phone was away (R26), nothing new starts until a phone is back (R25), and with no phone for 60 s after it, or while idle, the robot goes to charge (R27).
- **The voice** speaks as an alarm, at `voiceVolume` percent of the alarm stream (set from the phone, `POST /v1/settings`; default 60, never under 30), so how the robot's volume was left doesn't matter. `POST /v1/voice/test` says the test line, never during a run.
- **The e-stop cancels a trip** (robot test 2026-11-09: on its own it only paused one, and the robot drove on when released): a press sends `nav_cancel` and `/cmd/cancel_goal`.
- **The robot's name** comes from `hostname:get` on serial, or, since our board never answers it, from `/reeman/hostname` on the navigation computer. NSD waits up to 15 s for it, so the phone can match the agent to the robot.
- **STOP overtakes what's queued** (E4): an ON or a trip still waiting for the serial port when OFF or STOP comes is dropped, never written after it. A run number is checked just before each write (`WriteQueue.kt`).
- **A recent pose is needed** (E3): with no `nav:pose` for `Tuning.poseStaleMs` (2 s, GUESS), the fault `NO_POSE` refuses the lamps, ends a lit run and stops routines and charge trips. "Not moving" from a stopped pose stream isn't trusted.
- **PERSON means movement the lamps care about** (E9): once the lamps light after a quiet countdown, `sensor.person` and the `PERSON` fault are false unless something moves again; movement with the lamps lit still switches them off at once (R9).
- **Pairing is off** until `agent pairing on` (the file `files/require_pairing`, kept across reboots). Then lamp on, lease, sensor, settings and the voice test need a token, from the phone (Settings, Pair with this robot) or `agent pair`; STOP, OFF and reading state never do. A code on the robot's screen lasts 5 minutes, wrong tries are unlimited and a new code comes at once; tries less than 200 ms apart are turned away, which no person notices but stops guessing by program.

## Phone API

HTTP on port 8765 and `WS /v1/stream` (the same state about 5 times a second). The contract and the full call list are in the private `NEXT_BUILDS.md`, "The agent's API today"; calls are only ever added to.

`GET /v1/state` (`AgentState.toJson()` in `Agent.kt`): `lamp{state, leftMs, countdownMs, confirmed, lastOffReason, unlocked}`, `sensor{mode, person, mask, lastSeenAgoMs, healthy}`, `robot{estop, moving, battery, charging}`, `ros{serial, hostname}`, `controller`, `faults[]`, `charge{…}`, `wifi{…}`, `voice{volume, floor}`, `task`, `lastReport`, `routines{…}`.

`wifi` holds the Wi-Fi setup (`state`, `headOk`, `navOk`, `sameNetwork`) and, since E10, the head unit's own link from Android's WifiManager, read every 2 s:

| Field | Value |
|---|---|
| `rssi` | dBm, or `null` when not connected |
| `mhz` | the channel's frequency in MHz (2412…, 5180…), or `null` |
| `weak` | `true` when `rssi` ≤ `Tuning.wifiWeakRssi` (−70 dBm, GUESS); `false` when unknown |

No network name and no address, ever. The engineering view shows it as "Head Wi-Fi". The fake agent reports −58 dBm on 5180 MHz; `AGENT_WIFI_RSSI=-77` (or `none`) and `AGENT_WIFI_MHZ` change it.

## Build and test

```bash
export JAVA_HOME=~/Library/Java/JavaVirtualMachines/jbr-21.0.11/Contents/Home
./gradlew :core:test :app:assembleDebug
```

Replay a raw capture through the agent's logic: `./gradlew -q :core:replay -Pcap=/path/cap.bin`.
Dry-run `tools/agent.sh` with no robot: `./gradlew -q :core:fakeAgent`, then `AGENT_NO_ADB=1 tools/agent.sh watch` (or `stream`). Auto-charge: `AGENT_BATTERY=18 AGENT_CHARGE_UNLOCKED=1 ./gradlew -q :core:fakeAgent` (the simulated robot never moves, so the trip ends "didn't move"). With tokens: `AGENT_REQUIRE_PAIRING=1 ./gradlew -q :core:fakeAgent`; it prints the pairing code the robot would show, for `AGENT_NO_ADB=1 tools/agent.sh pair`. Routines: `AGENT_NAV=1 AGENT_SPEED=10 ./gradlew -q :core:fakeAgent` drives a simulated robot round Bed 1–3 and its pile (add `AGENT_PHONE_AWAY=1` for R28's switch), then `AGENT_NO_ADB=1 tools/agent.sh task` or `reports`.

## Not done yet

Robot checks of auto-charge and Wi-Fi setup (runbook rows AC1–AC5) and of routines (AD1–AD6: what `nav_result` looks like from our robot, and whether `nav_point` pulls off the pile by itself), the phone sending `POST /v1/settings` and showing `charge`, the phone's side of Phase 2 (starting routines on the robot, "Phone away" in the report, showing a run it didn't start), being the home app, and the phone's use of the stream (it polls `GET /v1/state`). The phone pairs and sends its token since 2026-11-09; turn pairing on once it's paired on the robot.

## Robot menu shortcuts

The menu provides Connect phone (pairing/management), Wi-Fi selection, robot-stored routines, Go to charger and Select map. Status, with its gear, opens full robot settings. Map selection uses the navigation computer's saved-map API and confirms the active map; map changes require an idle robot and temporarily block new motion/UV work. Switching maps resets the robot's assumed position to the charging pile, so the operator must verify/set position on the phone.

Locally started routines are owned by the running robot agent and renew their own execution lease; phone-started routines retain their phone lease behavior. The existing independent routine/charging movement gates remain. A refused action displays its reason and does not claim to have started. No UV development lock has been restored.
