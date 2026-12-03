#!/usr/bin/env bash
# Runs the macro benchmark for the benchmark host without the SDK (base) and with it (head), interleaved on the
# connected device, so that each round of the two sees the same device state. The order flips every round. Each run's
# benchmark JSON goes to <out>/<side>/<round>.json.
#   $1 host APK with the SDK
#   $2 host APK without the SDK
#   $3 macro benchmark test APK
#   $4 output directory
#   $5 number of rounds
# MACRO_ARGS adds instrumentation arguments, such as "-e androidx.benchmark.suppressErrors EMULATOR" for a local run.
set -euo pipefail
with_sdk=$1
without_sdk=$2
test_apk=$3
out=$4
rounds=$5
package=ly.count.android.sdk.macrobenchmark
media=/sdcard/Android/media/$package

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

# Runs the benchmark against one host flavor and keeps its JSON. The output is shown as it comes, and a run that takes
# longer than RUN_TIMEOUT seconds is stopped, so a stuck phone fails the job instead of holding it for an hour.
#   $1 side name (base or head), $2 the target argument (withoutSdk or withSdk), $3 round number
run_side() {
  adb shell rm -rf "$media" > /dev/null 2>&1 || true
  wake_screen
  mkdir -p "$out/$1"
  local log="$out/$1/$3.log" limit=""
  if command -v timeout > /dev/null; then
    limit="timeout ${RUN_TIMEOUT:-600}"
  fi
  # shellcheck disable=SC2086
  $limit adb shell am instrument -w ${MACRO_ARGS:-} -e target "$2" "$package/androidx.test.runner.AndroidJUnitRunner" | tee "$log" || true
  if ! grep -q '^OK (' "$log"; then
    echo "::error::The $2 macro benchmark failed or timed out in round $3"
    exit 1
  fi
  adb pull "$media/$package-benchmarkData.json" "$out/$1/$3.json" > /dev/null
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
