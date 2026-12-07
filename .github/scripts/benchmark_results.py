#!/usr/bin/env python3
"""Turns the androidx.benchmark JSON of each round into the result format perf_report.py reads."""
# Each metric of each benchmark gives one entry, one median per round in round order, so perf_report.py can pair round i
# of the base with round i of the head. A micro benchmark gives its time and allocations per call; a macro benchmark its
# startup time, traced sections and memory, and frame times as their 50th and 90th percentiles. The unit comes from the
# metric's suffix (timeNs, timeToInitialDisplayMs, memoryHeapSizeLastKb); a trace section's mode word (First, Sum) is
# dropped. A frame count says how much was drawn, not how well, so it is left out. A benchmark that makes several calls
# per iteration (CALLS_PER_ITERATION) is divided down to one call, the unit every SDK reports.
#
# usage: benchmark_results.py ROUND_DIR OUT_FILE

import json
import os
import re
import sys


KNOWN = {"timeNs": ("time", "ns"), "allocationCount": ("allocations", "")}
UNITS = {"Ns": "ns", "Ms": "ms", "Kb": "KB", "Count": ""}
SKIPPED = {"frameCount"}
# QueueDrainBenchmark.QUEUED: each iteration drains this many requests
CALLS_PER_ITERATION = {"queueDrain": 100}


def metric_name(key):
    """The entry name and unit of a benchmark metric: the known micro benchmark names, else the key minus its unit."""
    if key in KNOWN:
        return KNOWN[key]
    for suffix, unit in UNITS.items():
        if key.endswith(suffix) and len(key) > len(suffix):
            return re.sub(r"(First|Sum|Min|Max|Average)$", "", key[:-len(suffix)]), unit
    return key, ""


def main():
    """Reads <ROUND_DIR>/<n>.json in round order and writes the combined entries."""
    if len(sys.argv) != 3:
        sys.exit("usage: benchmark_results.py ROUND_DIR OUT_FILE")
    round_dir, out_file = sys.argv[1], sys.argv[2]
    files = sorted((f for f in os.listdir(round_dir) if re.fullmatch(r"\d+\.json", f)), key=lambda f: int(f[:-5]))
    if not files:
        sys.exit(f"benchmark_results: no rounds in {round_dir}")
    series = {}
    for f in files:
        with open(os.path.join(round_dir, f), encoding="utf-8") as fh:
            data = json.load(fh)
        for bench in data["benchmarks"]:
            # the library prefixes names with the errors it was told to suppress, such as EMULATOR_
            name = re.sub(r"^(?:[A-Z][A-Z-]*_)+", "", bench["name"])
            for key, values in bench["metrics"].items():
                if key in SKIPPED:
                    continue
                metric, unit = metric_name(key)
                median = values["median"]
                if name in CALLS_PER_ITERATION:
                    median /= CALLS_PER_ITERATION[name]
                series.setdefault(f"{name}.{metric}", (unit, []))[1].append(median)
            for key, values in bench.get("sampledMetrics", {}).items():
                metric, unit = metric_name(key)
                for percentile in ("P50", "P90"):
                    if percentile in values:
                        series.setdefault(f"{name}.{metric}.{percentile.lower()}", (unit, []))[1].append(values[percentile])
    entries = [{"metric": name, "unit": unit, "better": "lower", "values": values} for name, (unit, values) in sorted(series.items())]
    with open(out_file, "w", encoding="utf-8") as fh:
        json.dump(entries, fh, indent=2)
    return 0


if __name__ == "__main__":
    sys.exit(main())
