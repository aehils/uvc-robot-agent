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
- **Starts on boot as the home screen only after `agent home-on`** (decided 2026-11-10 for delivery; spec section 9, stage 2): it writes `files/autostart`, disables Reeman's disinfection app (`pm disable-user`, not removed), keeps ROS Aging enabled for shutdown and sets our screen as home. `agent boot-check` after a reboot; `agent home-off` undoes it (then reboot, or `agent restore`). Without it, installing changes nothing until the agent is started by hand, and a reboot gives the port back to Reeman's app.
- Only commands on the allowlist in `Commands.kt` can be sent. `208 2 3 4` can't be added: a check refuses it at start-up and at send time.
- OFF on every start, OFF repeated three times, OFF also over the navigation computer's web API, OFF from the crash handler and from the guardian process.
- **Going to charge is on by default** (decided 2026-11-10: everything works once installed; the phone pairs). `agent charge-lock` (`files/charge_locked`, kept across reboots) turns it off, for engineering only. A robot with no run, still for 2 min and at or under the phone's low-battery level (never under 20%) warns for 10 s, sends OFF, then drives to its pile (`nav_point[<pile>]`, or `dock:start` when it is already where it last charged). Motion or STOP during the warning calls it off; STOP also snoozes it for 10 min. Lamps are refused during a trip. The robot menu's Go to charger uses the same trip.
- **Wi-Fi setup** opens directly from Robot settings → Connections → Manage Wi-Fi. No local setup PIN is required. The head unit joins first; only if it did does the navigation computer get `wifi[ssid …;pwd …]`. Then both networks are compared. The password never goes into the log, the state or the phone link. The legacy `agent pin` utility remains available but does not gate this screen. See [deferred decisions](docs/DEFERRED_DECISIONS.md) before revisiting access controls.
- **Routines are on by default** (same decision). `agent tasks-lock` (`files/tasks_locked`, kept across reboots) turns them off, for engineering only; it also covers Resume on the robot's TRIP STOPPED page. Each mover keeps its own switch: locking routines doesn't lock the charge trip, or the reverse. Trips are `nav_point[<point>]` over serial; `goal:nav` isn't on the allowlist. **The clock never starts a routine** (R23).
- **A lost phone doesn't end a routine** (`Tuning.phoneAwayCarriesOn`, R28): it finishes (R24) and the report says how long the phone was away (R26). **No phone is never a reason to act** (2026-11-10: R25's wait and R27's go-to-charge removed): the robot works the same with or without one.
- **Movement can hold UV off for 10 minutes at most** (`Tuning.uvBlockedLimitMs`, 2026-11-10): then the run ends ("Movement kept the UV off for 10 minutes"); in a routine that stop is SKIPPED and the routine goes on, ending as "… ended incomplete" with the skipped points listed.
- **Speech must work**: text-to-speech is retried every 15 s until it starts, and checks itself every hour (renders a line to a file), restarting if it fails.
- **Trips follow `nav_result` for their own point only**: stale `{4 0 -1 ..}` / old-point lines (seen for up to 3 min after a cancel) are ignored; a "cancelled" line counts only if the robot then stays still for 2 s.
- **The voice** speaks as an alarm, at `voiceVolume` percent of the alarm stream (set from the phone, `POST /v1/settings`; default 60, never under 30), so how the robot's volume was left doesn't matter. `POST /v1/voice/test` says the test line, never during a run.
- **The e-stop cancels a trip** (robot test 2026-11-09: on its own it only paused one, and the robot drove on when released): a press sends `nav_cancel` and `/cmd/cancel_goal`.
- **The robot's screen follows the trip, not the wheels** (2026-11-10, `Trip.kt`): ROBOT MOVING for a whole trip (from `nav_result`, whoever sent it); GOING TO CHARGE for a trip to the charger (the phone's goes to `charging_approach`) through docking; after an e-stop mid-trip, TRIP STOPPED with where it was going, **Resume** (once the e-stop is up; same checks as the menu) and **✕ Cancel**. State adds `trip{goal, toCharger, stoppedByEstop}`.
- **The robot's name** comes from `hostname:get` on serial, or, since our board never answers it, from `/reeman/hostname` on the navigation computer. NSD waits up to 15 s for it, so the phone can match the agent to the robot.
- **STOP overtakes what's queued** (E4): an ON or a trip still waiting for the serial port when OFF or STOP comes is dropped, never written after it. A run number is checked just before each write (`WriteQueue.kt`).
- **A recent pose is needed** (E3): with no `nav:pose` for `Tuning.poseStaleMs` (2 s, GUESS), the fault `NO_POSE` refuses the lamps, ends a lit run and stops routines and charge trips. "Not moving" from a stopped pose stream isn't trusted.
- **PERSON means movement the lamps care about** (E9): once the lamps light after a quiet countdown, `sensor.person` and the `PERSON` fault are false unless something moves again; movement with the lamps lit still switches them off at once (R9).
- **Pairing is required by default** (decided 2026-11-10). Lamp on, lease, sensor, settings, the voice test and routine starts need a token, from the phone (Right Now's Pair now, or Settings, Pair with this robot) or `agent pair`; STOP, OFF and reading state never do. `agent pairing off` (the file `files/pairing_off`, kept across reboots) is for engineering only. The phone can forget its pairing (Settings, Pair with this robot, while paired). A code on the robot's screen lasts 5 minutes, wrong tries are unlimited and a new code comes at once; tries less than 200 ms apart are turned away, which no person notices but stops guessing by program.

## Phone API

HTTP on port 8765 and `WS /v1/stream` (the same state about 5 times a second, as the watcher's own `GET /v1/state` would give it: send the pairing token with the upgrade). The contract and the full call list are in the private `NEXT_BUILDS.md`, "The agent's API today"; calls are only ever added to.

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

Replay a raw capture through the agent's logic: `./gradlew -q :core:replay -Pcap=/path/cap.bin.gz` (or an older raw `.bin`). The agent records compressed, a new file each hour, at most 64 MB and 7 days in all, and nothing while the head unit has under 512 MB free (`core/.../Capture.kt`).
Dry-run `tools/agent.sh` with no robot: `./gradlew -q :core:fakeAgent`, then `AGENT_NO_ADB=1 tools/agent.sh watch` (or `stream`). Auto-charge: `AGENT_BATTERY=18 AGENT_CHARGE_UNLOCKED=1 ./gradlew -q :core:fakeAgent` (the simulated robot never moves, so the trip ends "didn't move"). The fake requires tokens, as the robot does: it prints the pairing code the robot would show, for `AGENT_NO_ADB=1 tools/agent.sh pair`; `AGENT_REQUIRE_PAIRING=0` turns that off. Routines: `AGENT_NAV=1 AGENT_SPEED=10 ./gradlew -q :core:fakeAgent` drives a simulated robot round Bed 1–3 and its pile (add `AGENT_PHONE_AWAY=1` for R28's switch), then `AGENT_NO_ADB=1 tools/agent.sh task` or `reports`.

## Not done yet

Robot checks of idle auto-charge and Wi-Fi setup (runbook AC1–AC5: docking without Reeman's Confirm dialog, the agent's own trip), routines run by the robot (AD3–AD6), the sensor rows that set the R9 times (2 and 3), being the home app (autostart, stage 2), and Phase 3 (R30–R33). The phone reads its state from the stream, polling `GET /v1/state` only while the stream is down and shows `trip` (a trip it didn't send) on Right Now.

## Robot menu shortcuts

The menu provides Connect phone (pairing/management), Wi-Fi selection, robot-stored routines, Go to charger and Select map. Status, with its gear, opens full robot settings. Map selection uses the navigation computer's saved-map API and confirms the active map; map changes require an idle robot and temporarily block new motion/UV work. Switching maps resets the robot's assumed position to the charging pile, so the operator must verify/set position on the phone.

Locally started routines are owned by the running robot agent and renew their own execution lease; phone-started routines retain their phone lease behavior. The existing independent routine/charging movement gates remain. A refused action displays its reason and does not claim to have started. No UV development lock has been restored.
