#!/usr/bin/env python3
"""Turns the androidx.benchmark JSON of each round into the result format perf_report.py reads."""
# Each metric of each benchmark gives one entry, one median per round in round order, so perf_report.py can pair round i
# of the base with round i of the head. A micro benchmark gives its time and allocations per call; a macro benchmark its
# startup time and memory. The unit comes from the metric's suffix (timeNs, timeToInitialDisplayMs, memoryHeapSizeLastKb).
#
# usage: benchmark_results.py ROUND_DIR OUT_FILE

import json
import os
import re
import sys


KNOWN = {"timeNs": ("time", "ns"), "allocationCount": ("allocations", "")}
UNITS = {"Ns": "ns", "Ms": "ms", "Kb": "KB", "Count": ""}


def metric_name(key):
    """The entry name and unit of a benchmark metric: the known micro benchmark names, else the key minus its unit."""
    if key in KNOWN:
        return KNOWN[key]
    for suffix, unit in UNITS.items():
        if key.endswith(suffix) and len(key) > len(suffix):
            return key[:-len(suffix)], unit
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
                metric, unit = metric_name(key)
                series.setdefault(f"{name}.{metric}", (unit, []))[1].append(values["median"])
    entries = [{"metric": name, "unit": unit, "better": "lower", "values": values} for name, (unit, values) in sorted(series.items())]
    with open(out_file, "w", encoding="utf-8") as fh:
        json.dump(entries, fh, indent=2)
    return 0


if __name__ == "__main__":
    sys.exit(main())
