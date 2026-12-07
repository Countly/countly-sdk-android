#!/usr/bin/env bash
# Runs the work count tests (scPF_WorkCountTests) of two SDK test APKs, base and head, interleaved on the connected
# device. The order flips every round, so neither side always runs first. Each run's work-<scenario>.json files go to
# <out>/<side>/<round>/ and its output to <out>/<side>/<round>.log.
#   $1 base test APK, or "-" to run the head alone
#   $2 head test APK
#   $3 output directory
#   $4 number of rounds
set -euo pipefail
# shellcheck source=instrument_run.sh
source "$(dirname "$0")/instrument_run.sh"
base_apk=$1
head_apk=$2
out=$3
rounds=$4
package=ly.count.android.sdk.test
runner=ly.count.android.sdk.test.InstrumentationTestRunner
output=/sdcard/Android/media/$package/additional_test_output

# Installs one test APK, runs the work count tests from empty app data and keeps the counts they wrote.
#   $1 side name, $2 APK, $3 round number
run_side() {
  adb install -r -t "$2" > /dev/null
  adb shell pm clear "$package" > /dev/null
  adb shell rm -rf "$output" > /dev/null 2>&1 || true
  adb shell mkdir -p "$output"
  mkdir -p "$out/$1/$3"
  if ! RUN_TIMEOUT=${RUN_TIMEOUT:-300} run_instrumentation "$out/$1/$3.log" -e class ly.count.android.sdk.scPF_WorkCountTests \
    -e additionalTestOutputDir "$output" "$package/$runner"; then
    echo "::error::The $1 work counts failed or timed out in round $3"
    exit 1
  fi
  adb pull "$output/." "$out/$1/$3" > /dev/null
  echo "round $3 $1 done"
}

for round in $(seq 1 "$rounds"); do
  if [ "$base_apk" = "-" ]; then
    run_side head "$head_apk" "$round"
  elif [ $((round % 2)) -eq 1 ]; then
    run_side base "$base_apk" "$round"
    run_side head "$head_apk" "$round"
  else
    run_side head "$head_apk" "$round"
    run_side base "$base_apk" "$round"
  fi
done
