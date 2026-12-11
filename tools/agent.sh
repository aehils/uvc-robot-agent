#!/bin/bash
# Laptop driver for the Robot Agent on the head unit. Same conventions as phase0_tools/p0.sh.
#
#   agent install            build-free: install the APK already built (release if built, else debug; AGENT_APK= to choose)
#   agent start              stop Reeman's apps and any p0 capture, start the agent, forward port 8765
#   agent check              who holds ttyS5, agent processes, its state in one line
#   agent watch              that line every second (Ctrl-C to stop)
#   agent state              the full state JSON
#   agent sensor on|off      switch the person sensor without a run
#   agent unlock | lock      retired: the UV development lock has been removed
#   agent charge-unlock | charge-lock   going to charge on (the default) / off (files/charge_locked, engineering, kept across reboots)
#   agent settings <low%> [point]       POST /v1/settings: low-battery level (floor 20) and the pile's point name
#   agent home-on | home-off | boot-check   start on boot as the home screen, Reeman's apps off (delivery) / undo / check after a reboot
#   agent tasks-unlock | tasks-lock     routines on (the default) / off (files/tasks_locked, engineering, kept across reboots)
#   agent routines | reports            the routines and reports kept on the robot
#   agent task                          the routine under way, if any
#   agent task-pause | task-end         pause / end the routine under way (never need a token)
#   agent route-test <point> [point…]   ASKS FIRST. DRIVES THE ROBOT to each saved point in turn, lamps off, then the pile
#   agent pin                set the PIN for Wi-Fi setup on the robot's screen (asked twice, never shown)
#   agent wifi-perms         let the agent list networks and read the head unit's network name (location permission)
#   agent uv <secs>          ASKS FIRST. Timed UV run from the laptop, holding the phone lease
#   agent lease-drop <secs>  ASKS FIRST. UV run, then stop renewing the lease: how fast do lamps go off?
#   agent kill               kill -9 the agent's main process: the guardian must send OFF
#   agent stop               POST /v1/stop (never needs a token)
#   agent pair               ask the robot for a code, type it in, keep the token for this robot
#   agent pairing on | off   require tokens (the default) / don't (files/pairing_off, engineering only)
#   agent stream [secs]      watch WS /v1/stream, one line a second (forever if no secs)
#   agent preview <page>     show a sign with sample data (READY COUNTDOWN UV_ON PAUSED MOVING TO_CHARGER ESTOP RUN_DONE UV_OFF NOT_READY), 'cycle', or 'off'
#   agent pull               pull the agent's raw captures and replay them through the core logic
#   agent restore            stop the agent, relaunch Reeman's app, verify it holds the port
#   agent remove             uninstall the agent
#
# Lamp rows need a yes in chat right before them, whatever this script asks.
set -u
SERIAL=${P0_SERIAL:-8be95682f39bdcf8}
PKG=com.expiation.robotagent
HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$HERE/.."
RELEASE_APK="$REPO/app/build/outputs/apk/release/app-release.apk"
APK="${AGENT_APK:-$([ -f "$RELEASE_APK" ] && echo "$RELEASE_APK" || echo "$REPO/app/build/outputs/apk/debug/app-debug.apk")}"
RUN="${AGENT_RUN:-$HOME/Documents/laboratory/employment/expiation intl/reemanSDK/build_mobile/beta/phase0_runs/$(date +%F)}"
mkdir -p "$RUN"
LOG="$RUN/agent_log.txt"
HOST=${AGENT_HOST:-127.0.0.1}
URL=http://$HOST:8765
# Token from `agent pair`, one file per robot, outside the repo. Never logged or put on a command line.
TOKEN_FILE=${AGENT_TOKEN_FILE:-$HOME/.config/robotagent/token-$SERIAL}
TOKEN=${AGENT_TOKEN:-$(cat "$TOKEN_FILE" 2>/dev/null)}
export AGENT_TOKEN=$TOKEN

A() { adb -s "$SERIAL" shell "$@"; }
log() { echo "$(date +%T) $*" | tee -a "$LOG"; }
die() { log "STOPPED: $*"; exit 1; }
need_dev() { [ "${AGENT_NO_ADB:-0}" = 1 ] && return 0; adb devices | grep -q "^$SERIAL[[:space:]]*device$" || die "head unit $SERIAL not on adb"; }
holder() { A 'for p in /proc/[0-9]*; do ls -l $p/fd 2>/dev/null | grep -q ttyS5 && echo "$(cat $p/cmdline | tr "\0" " ")"; done' | sed 's/ *$//'; }
fwd() { [ "${AGENT_NO_ADB:-0}" = 1 ] || adb -s "$SERIAL" forward tcp:8765 tcp:8765 >/dev/null; }
auth() { printf 'Authorization: Bearer %s\n' "$TOKEN"; }
get() { curl -s -m 3 "$URL$1"; }
post() {
  if [ -n "$TOKEN" ]; then curl -s -m 3 -X POST -H 'Content-Type: application/json' -H @<(auth) -d "$2" "$URL$1"
  else curl -s -m 3 -X POST -H 'Content-Type: application/json' -d "$2" "$URL$1"; fi
}
line() {
  get /v1/state | python3 -I -c '
import json,sys
try: s=json.load(sys.stdin)
except Exception: print("agent not answering"); sys.exit()
l,se,r=s["lamp"],s["sensor"],s["robot"]
left=(l.get("leftMs") or 0)//1000; cd=(l.get("countdownMs") or 0)//1000
c,w=s.get("charge") or {},s.get("wifi") or {}
print("lamp %s left %ss cd %ss unlocked %s | sensor %s mask %02X person %s | batt %s estop %s moving %s | serial %s | faults %s | off: %s | charge %s%s | wifi %s" % (
  l["state"], left, cd, l["unlocked"], se["mode"], se["mask"], se["person"], r["battery"], r["estop"], r["moving"],
  s["ros"]["serial"], ",".join(s["faults"]) or "none", l["lastOffReason"],
  c.get("state"), " (%s)" % (c.get("reason") or c.get("lastResult")) if (c.get("reason") or c.get("lastResult")) else "", w.get("state")))'
}
confirm() { read -r -p "$1 [y/N] " a; [ "$a" = y ] || { log "not confirmed: stopping lamps"; post /v1/stop '{"reason":"not confirmed"}' >/dev/null; exit 1; }; }
lamp_on() {  # $1 = lamp ms. Dies unless the agent accepts.
  local rid body r
  rid="laptop-$(date +%s)"
  body=$(printf '{"forMs":%s,"countdownMs":15000,"requestId":"%s","controller":"laptop"}' "$1" "$rid")
  r=$(post /v1/lamp/on "$body")
  log "lamp/on: $r"
  case "$r" in *'"ok":true'*) ;; *) die "agent refused" ;; esac
}
lease_loop() {  # renew every second while the run lasts; returns when lamp is off
  local until_s=$1 t0; t0=$(date +%s)
  while :; do
    if [ "$until_s" -gt 0 ] && [ $(( $(date +%s) - t0 )) -ge "$until_s" ]; then return 0; fi
    post /v1/lease '{"controller":"laptop"}' >/dev/null
    local l; l=$(line); log "$l"
    case "$l" in "lamp off"*) return 0 ;; esac
    sleep 1
  done
}

cmd=${1:-}; shift || true
case "$cmd" in install|start|check|home-on|home-off|boot-check|watch|state|sensor|charge-unlock|charge-lock|settings|pin|wifi-perms|uv|lease-drop|kill|stop|pull|restore|remove|preview|pair|pairing|stream|tasks-unlock|tasks-lock|routines|reports|task|task-pause|task-end|route-test) need_dev ;; esac
case "$cmd" in
  install)
    [ -f "$APK" ] || die "no APK: run ./gradlew :app:assembleRelease (signed: docs/RELEASE_SIGNING.md)"
    case "$APK" in *unsigned*) die "$APK is unsigned: set up the release key (docs/RELEASE_SIGNING.md)";; esac
    log "installing $(basename "$APK") sha256 $(shasum -a 256 "$APK" | cut -c1-16)"
    out=$(adb -s "$SERIAL" install -r "$APK" 2>&1); echo "$out" | tee -a "$LOG"
    case "$out" in *UPDATE_INCOMPATIBLE*|*signatures\ do\ not\ match*)
      die "the robot's agent is signed with another key (the old Mac debug key?). Switching keys means 'agent remove' first, which wipes pairings, routines and settings on the robot: see docs/RELEASE_SIGNING.md";; esac
    ;;
  start)
    A "ps -A -o ARGS | grep -q '^cat /dev/ttyS5'" && die "a p0 capture is reading ttyS5: run 'p0 rec stop' first"
    A am force-stop com.reeman.robot.disinfection; A am force-stop com.reeman.aging.ros3
    sleep 1
    [ -z "$(holder)" ] || die "ttyS5 still held by: $(holder)"
    A am start -n $PKG/.MainActivity >/dev/null
    fwd; sleep 4
    log "ttyS5 held by: $(holder | tr '\n' ' ')"
    log "$(line)"
    ;;
  check)
    log "ttyS5 held by: $(holder | tr '\n' ' ' | sed 's/^$/nobody/')"
    log "agent processes: $(A "ps -A -o PID,NAME | grep $PKG" | tr -s ' ' | tr '\n' ';')"
    fwd; log "$(line)"
    ;;
  watch) fwd; while :; do line; sleep 1; done ;;
  state) fwd; get /v1/state | python3 -I -m json.tool ;;
  sensor) fwd; log "sensor ${1:-on}: $(post /v1/sensor "{\"on\":$([ "${1:-on}" = on ] && echo true || echo false)}")" ;;
  unlock) log "UV development lock removed: no unlock is required, including after reboot" ;;
  lock) die "UV development lock removed; this command no longer disables lamps. Use agent stop to stop activity" ;;
  charge-unlock)
    [ "${AGENT_NO_ADB:-0}" = 1 ] && die "fake agent: restart it with AGENT_CHARGE_UNLOCKED=1"
    A run-as $PKG rm -f files/charge_locked files/charge_unlocked && log "going to charge ON (the default)"
    ;;
  charge-lock) A run-as $PKG touch files/charge_locked; log "going to charge locked (engineering): agent charge-unlock to undo" ;;
  tasks-unlock)
    [ "${AGENT_NO_ADB:-0}" = 1 ] && die "fake agent: restart it with AGENT_NAV=1"
    A run-as $PKG rm -f files/tasks_locked files/tasks_unlocked && log "routines ON (the default)"
    ;;
  tasks-lock) A run-as $PKG touch files/tasks_locked; log "routines locked (engineering): agent tasks-unlock to undo" ;;
  routines) fwd; get /v1/routines | python3 -I -m json.tool ;;
  reports) fwd; get /v1/reports | python3 -I -c '
import json,sys
for r in json.load(sys.stdin)["reports"]: print("%s: %s%s" % (r["title"], r["detail"], (" · " + r["next_step"]) if r.get("next_step") else ""))' ;;
  task) fwd; get /v1/state | python3 -I -c '
import json,sys
s=json.load(sys.stdin); t=s.get("task")
if not t: print("no routine running; last report:", (s.get("lastReport") or {}).get("detail")); sys.exit()
print("%s · %s of %s · %s %s%s · phone %s%s" % (t["name"], t["number"], t["total"], t["stage"], t["stop"],
  " (%s)" % t["problem"] if t.get("problem") else "", t["controller"], " AWAY %ss" % (t["phoneAwayMs"]//1000) if t["phoneAway"] else ""))
for e in t["events"][-5:]: print("  -%ss %s" % (e["agoMs"]//1000, e["detail"]))' ;;
  task-pause) fwd; log "task pause: $(post /v1/task/pause '{}')" ;;
  task-end) fwd; log "task end: $(post /v1/task/end '{"reason":"laptop"}')" ;;
  route-test)
    [ $# -ge 1 ] || die "agent route-test <point> [point…]: saved point names, in order"
    fwd
    read -r -p "The robot will DRIVE to $* in turn, lamps off, then try its pile. Everyone clear, a hand near STOP? [y/N] " a
    [ "$a" = y ] || die "not confirmed"
    body=$(python3 -I -c '
import json,sys,time
pts=sys.argv[1:]
task={"id":"route_test","name":"Route test","stops":[{"point":p,"minutes":1} for p in pts],"delay_s":15,"rounds":1,
      "when_done":"STAY","lamps_off":True}
print(json.dumps({"task":task,"points":[{"name":p} for p in pts],"pile":"charging_pile",
      "requestId":"laptop-%d" % time.time(),"controller":"laptop"}))' "$@")
    r=$(post /v1/task/start "$body"); log "route test: $r"
    case "$r" in *'"ok":true'*) ;; *) die "refused" ;; esac
    trap 'post /v1/stop '"'"'{"reason":"Ctrl-C on the laptop"}'"'"' >/dev/null; log "stopped by Ctrl-C"; exit 1' INT
    while :; do
      post /v1/lease '{"controller":"laptop"}' >/dev/null
      t=$("$0" task 2>/dev/null | head -1); log "$t"
      case "$t" in "no routine running"*) break ;; esac
      sleep 1
    done
    "$0" reports | head -1
    ;;
  settings)
    low=${1:?low-battery percent}; fwd
    body=$(printf '{"lowBattery":%s' "$(echo "$low" | tr -cd 0-9)")
    [ -n "${2:-}" ] && body="$body,\"chargePoint\":\"$(echo "$2" | tr -d '"\\')\""
    log "settings: $(post /v1/settings "$body}")"
    ;;
  pin)
    read -r -s -p "New setup PIN (4-8 digits): " p1; echo
    read -r -s -p "Again: " p2; echo
    [ "$p1" = "$p2" ] || die "the two PINs differ"
    echo "$p1" | grep -Eq '^[0-9]{4,8}$' || die "4 to 8 digits"
    h=$(printf 'robotagent-pin:%s' "$p1" | shasum -a 256 | cut -d' ' -f1)
    A "run-as $PKG sh -c 'echo $h > files/setup_pin'" && log "setup PIN set (only its hash is on the robot)"
    ;;
  wifi-perms) A pm grant $PKG android.permission.ACCESS_FINE_LOCATION && log "agent may list networks and read the head unit's network name" ;;
  uv)
    secs=${1:?seconds}; fwd
    confirm "Room empty, door closed, camera on the lamps, laptop outside? Start ${secs}s of UV after a 15 s countdown"
    lamp_on $((secs*1000))
    trap 'post /v1/stop '"'"'{"reason":"Ctrl-C on the laptop"}'"'"' >/dev/null; log "stopped by Ctrl-C"; exit 1' INT
    lease_loop 0
    log "run over: $(line)"
    ;;
  lease-drop)
    hold=${1:?seconds of lease before dropping it}; fwd
    confirm "Room empty, door closed, camera on? UV on after 15 s, lease dropped ${hold}s after the lamps come on"
    lamp_on 120000
    trap 'post /v1/stop '"'"'{"reason":"Ctrl-C on the laptop"}'"'"' >/dev/null; exit 1' INT
    until line | grep -q '^lamp on'; do post /v1/lease '{"controller":"laptop"}' >/dev/null; sleep 1; done
    log "lamps on: $(line)"
    lease_loop "$hold"
    t0=$(python3 -I -c 'import time;print(time.time())'); log "LEASE DROPPED"
    while :; do l=$(line); case "$l" in "lamp off"*) break ;; esac; sleep 0.2; done
    log "lamps off $(python3 -I -c "import time;print('%.1f'%(time.time()-$t0))") s after the last renewal: $(line)"
    ;;
  kill)
    pid=$(A pidof $PKG | tr -d '\r')
    [ -n "$pid" ] || die "agent main process not running"
    log "kill -9 $pid (main). Guardian: $(A pidof $PKG:guardian | tr -d '\r')"
    A kill -9 "$pid"
    sleep 4
    log "after kill: main $(A pidof $PKG | tr -d '\r'), guardian $(A pidof $PKG:guardian | tr -d '\r')"
    A "logcat -d -s Guardian:* | tail -5" | tee -a "$LOG"
    fwd; log "$(line)"
    ;;
  stop) fwd; log "stop: $(post /v1/stop '{"reason":"laptop"}')" ;;
  pair)
    fwd
    log "pair: $(post /v1/pair '{}')"
    read -r -p "Code on the robot's screen: " code
    r=$(post /v1/pair "{\"code\":\"$(echo "$code" | tr -cd 0-9)\"}")
    t=$(echo "$r" | python3 -I -c 'import json,sys; print(json.load(sys.stdin).get("token") or "")' 2>/dev/null)
    [ -n "$t" ] || die "not paired: $r"
    mkdir -p "$(dirname "$TOKEN_FILE")"; (umask 077; printf '%s\n' "$t" > "$TOKEN_FILE")
    log "paired: token kept in $TOKEN_FILE"
    ;;
  pairing)
    case "${1:-}" in
      on)  if [ "${AGENT_NO_ADB:-0}" = 1 ]; then log "fake agent: restart it without AGENT_REQUIRE_PAIRING=0"; else A run-as $PKG rm -f files/pairing_off files/require_pairing && log "pairing REQUIRED, the default (lamp on, lease, sensor need a token)"; fi ;;
      off) if [ "${AGENT_NO_ADB:-0}" = 1 ]; then log "fake agent: restart it with AGENT_REQUIRE_PAIRING=0"; else A run-as $PKG touch files/pairing_off; log "pairing not required (engineering): agent pairing on to undo"; fi ;;
      *) die "agent pairing on|off" ;;
    esac
    fwd; log "info: $(get /v1/info)"
    ;;
  stream) fwd; python3 -I "$HERE/ws_watch.py" "$HOST" 8765 --secs "${1:-0}" | tee -a "$LOG" ;;
  preview)
    p=${1:?page name, cycle or off}
    if [ "$p" = off ]; then A am start -n $PKG/.MainActivity >/dev/null; else A am start -n $PKG/.MainActivity --es preview "$p" >/dev/null; fi
    log "screen preview: $p (sample data only; nothing switched on)"
    ;;
  pull)
    mkdir -p "$RUN/agent_capture"
    adb -s "$SERIAL" pull /sdcard/Android/data/$PKG/files/capture/. "$RUN/agent_capture/" >/dev/null
    ls -t "$RUN"/agent_capture/*.bin | head -3
    latest=$(ls -t "$RUN"/agent_capture/*.bin | head -1)
    (cd "$REPO" && JAVA_HOME=${JAVA_HOME:-$HOME/Library/Java/JavaVirtualMachines/jbr-21.0.11/Contents/Home} ./gradlew -q :core:replay -Pcap="$latest") | tee -a "$LOG"
    ;;
  restore)
    A am force-stop $PKG
    sleep 1
    A 'monkey -p com.reeman.robot.disinfection -c android.intent.category.LAUNCHER 1' >/dev/null 2>&1
    sleep 6
    log "restored: ttyS5 held by $(holder | tr '\n' ' ')"
    ;;
  home-on)
    # Stage 2 (spec section 9): starts on boot and is the home screen; Reeman disinfection off, ROS Aging available. Undo: agent home-off.
    A run-as $PKG touch files/autostart
    A pm disable-user --user 0 com.reeman.robot.disinfection >/dev/null 2>&1
    # Keep ROS Aging accessible for shutdown; it has no boot receiver.
    A pm enable --user 0 com.reeman.aging.ros3 >/dev/null 2>&1
    A cmd package set-home-activity $PKG/.MainActivity >/dev/null 2>&1 || log "set-home-activity not accepted: pick Robot Agent if Android asks for a home app"
    log "home ON: autostart, Reeman disinfection disabled; ROS Aging available, home $(A cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN | tail -1)"
    ;;
  home-off)
    A run-as $PKG rm -f files/autostart
    A pm enable com.reeman.robot.disinfection >/dev/null 2>&1; A pm enable com.reeman.aging.ros3 >/dev/null 2>&1
    log "home OFF: no autostart, Reeman's apps enabled. Reboot, or agent restore, to hand the port back"
    ;;
  boot-check)
    # After a reboot with home on: is ours up, holding the port, with Reeman's apps not running?
    log "home: $(A cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN | tail -1)"
    log "reeman running: $(A 'ps -A -o NAME' | grep -c reeman)"
    log "ttyS5 held by: $(holder | tr '\n' ' ' | sed 's/^$/nobody/')"
    fwd; log "$(line)"
    ;;
  remove) A am force-stop $PKG; adb -s "$SERIAL" uninstall $PKG | tee -a "$LOG" ;;
  *) sed -n '2,28p' "$0"; exit 1 ;;
esac
