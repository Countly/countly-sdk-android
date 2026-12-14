#!/usr/bin/env bash
# Runs the macro benchmark for the benchmark host without the SDK (base) and with it (head), interleaved on the
# connected device, so that each round of the two sees the same device state. The order flips every round. Each run's
# benchmark JSON goes to <out>/<side>/<round>.json. With ANSWER_SERVER=1 (on an emulator), the host with the SDK sends
# to a local answer server (benchmark_server.py), reached from the emulator at 10.0.2.2; its log of every request goes
# to <out>/server.log.
#   $1 host APK with the SDK
#   $2 host APK without the SDK
#   $3 macro benchmark test APK
#   $4 output directory
#   $5 number of rounds
# MACRO_ARGS adds instrumentation arguments, such as "-e androidx.benchmark.suppressErrors EMULATOR" for a local run.
set -euo pipefail
# shellcheck source=instrument_run.sh
source "$(dirname "$0")/instrument_run.sh"
with_sdk=$1
without_sdk=$2
test_apk=$3
out=$4
rounds=$5
package=ly.count.android.sdk.macrobenchmark
media=/sdcard/Android/media/$package
port=18080
server_log=$out/server.log

mkdir -p "$out"
: > "$server_log"
if [ "${ANSWER_SERVER:-0}" = 1 ]; then
  python3 "$(dirname "$0")/benchmark_server.py" "$port" "$server_log" &
  server=$!
  trap 'kill "$server" 2> /dev/null || true' EXIT
fi

# Every CI run signs with a new debug key, and a phone refuses an update signed with another one, so each app is
# removed and installed fresh.
for installed in ly.count.android.benchmarkhost ly.count.android.benchmarkhost.nosdk "$package"; do
  adb uninstall "$installed" > /dev/null 2>&1 || true
done
for apk in "$with_sdk" "$without_sdk" "$test_apk"; do
  adb install -t "$apk" > /dev/null
done

# A cold start only counts once its first frame is drawn, which never happens behind a dark or locked screen.
wake_screen() {
  adb shell input keyevent KEYCODE_WAKEUP > /dev/null 2>&1 || true
  adb shell wm dismiss-keyguard > /dev/null 2>&1 || true
}

# Fails the job unless the host with the SDK sent its session start to the answer server and the host without it sent
# nothing, so a run whose SDK could not reach the server never passes for one that did.
#   $1 the target (withoutSdk or withSdk), $2 round number, $3 the server log's line count before the run
check_requests() {
  local sent sessions
  sent=$(tail -n +"$(($3 + 1))" "$server_log")
  sessions=$(grep -c begin_session <<< "$sent" || true)
  if [ "$1" = withSdk ] && [ "$sessions" -eq 0 ]; then
    echo "::error::The host with the SDK sent no session start to the answer server in round $2"
    exit 1
  fi
  if [ "$1" = withoutSdk ] && [ -n "$sent" ]; then
    echo "::error::The host without the SDK sent requests in round $2"
    exit 1
  fi
  echo "round $2 $1 requests: $(tr ' ' '\n' <<< "$sent" | grep . | sort | uniq -c | awk '{printf "%s %s, ", $2, $1}')"
}

# Runs the benchmark against one host flavor and keeps its JSON and its output.
#   $1 side name (base or head), $2 the target argument (withoutSdk or withSdk), $3 round number
run_side() {
  adb shell rm -rf "$media" > /dev/null 2>&1 || true
  wake_screen
  mkdir -p "$out/$1"
  local before
  before=$(wc -l < "$server_log")
  # shellcheck disable=SC2086
  if ! RUN_TIMEOUT=${RUN_TIMEOUT:-600} run_instrumentation "$out/$1/$3.log" ${MACRO_ARGS:-} -e target "$2" \
    "$package/androidx.test.runner.AndroidJUnitRunner"; then
    echo "::error::The $2 macro benchmark failed or timed out in round $3"
    exit 1
  fi
  adb pull "$media/$package-benchmarkData.json" "$out/$1/$3.json" > /dev/null
  if [ "${ANSWER_SERVER:-0}" = 1 ]; then
    check_requests "$2" "$3" "$before"
  fi
  echo "round $3 $2 done"
}

for round in $(seq 1 "$rounds"); do
  if [ $((round % 2)) -eq 1 ]; then
    run_side base withoutSdk "$round"
    run_side head withSdk "$round"
  else
    run_side head withSdk "$round"
    run_side base withoutSdk "$round"
  fi
done
