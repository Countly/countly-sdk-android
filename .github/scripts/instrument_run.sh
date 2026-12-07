#!/usr/bin/env bash
# Sourced by the *_rounds.sh scripts for the one instrumentation run they all make.

# Runs "adb shell am instrument -w ARGS", showing its output as it comes and keeping it in LOG. A run longer than
# RUN_TIMEOUT seconds (900 by default) is stopped, so a stuck device fails the job instead of holding it. An emulator
# now and then hangs before the first test starts; such a run, stopped before printing anything, is made once more. A
# run that hangs inside a test is not, since it would hang again. Returns 0 when the run ends with OK.
#   $1 log file, then the arguments of am instrument, the last being the package/runner component
run_instrumentation() {
  local log=$1
  shift
  local component="${*: -1}"
  local attempt code
  for attempt in 1 2; do
    code=0
    if command -v timeout > /dev/null; then
      timeout "${RUN_TIMEOUT:-900}" adb shell am instrument -w "$@" | tee "$log" || code=$?
    else
      adb shell am instrument -w "$@" | tee "$log" || code=$?
    fi
    if grep -q '^OK (' "$log"; then
      return 0
    fi
    if [ "$code" -ne 124 ] || grep -q '[^[:space:]]' "$log" || [ "$attempt" -eq 2 ]; then
      return 1
    fi
    echo "::warning::The run stalled before its first test started, so it runs once more."
    adb shell am force-stop "${component%%/*}" > /dev/null 2>&1 || true
  done
}
