#!/usr/bin/env bash
# Runs the SDK call benchmarks of two test APKs, base and head, interleaved on the connected device, so that each round
# of the two sees the same device state. The order flips every round, so neither side always runs first. Each run's
# benchmark JSON goes to <out>/<side>/<round>.json.
#   $1 base test APK, or "-" to run the head alone
#   $2 head test APK
#   $3 output directory
#   $4 number of rounds
set -euo pipefail
base_apk=$1
head_apk=$2
out=$3
rounds=$4
package=ly.count.android.sdk.benchmark.test
runner=androidx.benchmark.junit4.AndroidBenchmarkRunner
media=/sdcard/Android/media/$package

# Installs one APK, compiles it ahead of time as the benchmark library requires, runs it and keeps its JSON.
#   $1 side name, $2 APK, $3 round number
run_side() {
  adb install -r -t "$2" > /dev/null
  adb shell cmd package compile -f -m speed "$package" > /dev/null
  adb shell rm -rf "$media" > /dev/null 2>&1 || true
  local log
  log=$(adb shell am instrument -w -e androidx.benchmark.suppressErrors EMULATOR \
    -e androidx.benchmark.profiling.mode none "$package/$runner")
  if ! grep -q '^OK (' <<< "$log"; then
    echo "$log"
    echo "::error::The $1 benchmarks failed in round $3"
    exit 1
  fi
  mkdir -p "$out/$1"
  adb pull "$media/$package-benchmarkData.json" "$out/$1/$3.json" > /dev/null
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
