#!/usr/bin/env bash
# Turns the macro benchmark rounds into the app impact report: the results without and with the SDK, plus the size of
# each minified host APK as an exact count. Writes the job summary, $RUNNER_TEMP/history.json for the chart, and the
# CI report fragment under $RUNNER_TEMP/ci-report-app-impact.
#   $1 where it ran, as the report names it (for example "the emulator" or "a real phone")
#   $2 number of rounds
set -euo pipefail
device=$1
rounds=$2
tmp=$RUNNER_TEMP

python3 .github/scripts/benchmark_results.py "$tmp/rounds/base" "$tmp/without.json"
python3 .github/scripts/benchmark_results.py "$tmp/rounds/head" "$tmp/with.json"
python3 - "$tmp" <<'PY'
import json, os, sys
tmp = sys.argv[1]
for side, flavor in (("without", "withoutSdk"), ("with", "withSdk")):
    path = os.path.join(tmp, side + ".json")
    entries = json.load(open(path))
    apk = f"benchmark-host/build/outputs/apk/{flavor}/release/benchmark-host-{flavor}-release.apk"
    entries.append({"metric": "app.apk_bytes", "unit": "bytes", "better": "lower", "value": os.path.getsize(apk)})
    json.dump(entries, open(path, "w"), indent=2)
PY
python3 .github/scripts/perf_report.py --base "$tmp/without.json" --head "$tmp/with.json" \
  --base-label "Without the SDK" --head-label "With the SDK" --history "$tmp/history.json" \
  --title "What the SDK costs an app on $device ($rounds rounds)" > "$tmp/impact-tables.md"
{
  sed -n '/^| /q;p' "$tmp/impact-tables.md"
  printf 'The app starts the SDK with every feature that runs without showing anything: automatic sessions, crash reporting, push registration, automatic view tracking, remote config, the content zone, the feedback widget list, location, attribution, app start time and foreground/background time. It is a release build shrunk by R8, as an app store build is.\n\n'
  sed -n '/^| /,$p' "$tmp/impact-tables.md"
} > "$tmp/impact.md"
cat "$tmp/impact.md" >> "$GITHUB_STEP_SUMMARY"
mkdir -p "$tmp/ci-report-app-impact"
{ printf 'App impact\nMeasured on %s, report only\n' "$device"; tail -n +3 "$tmp/impact.md"; } > "$tmp/ci-report-app-impact/report.md"
