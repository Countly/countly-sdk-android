#!/usr/bin/env python3
"""
Turns the androidx.benchmark JSON of each round into the result format perf_report.py reads.

Each benchmark gives two entries: its median time per call and its median allocations per call, one value per round in
round order, so perf_report.py can pair round i of the base with round i of the head.

usage: benchmark_results.py ROUND_DIR OUT_FILE
"""

import json
import os
import re
import sys


def main():
    """Reads <ROUND_DIR>/<n>.json in round order and writes the combined entries."""
    if len(sys.argv) != 3:
        sys.exit(__doc__)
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
            for metric, unit, key in (("time", "ns", "timeNs"), ("allocations", "", "allocationCount")):
                if key in bench["metrics"]:
                    series.setdefault(f"{name}.{metric}", (unit, []))[1].append(bench["metrics"][key]["median"])
    entries = [{"metric": name, "unit": unit, "better": "lower", "values": values} for name, (unit, values) in sorted(series.items())]
    with open(out_file, "w", encoding="utf-8") as fh:
        json.dump(entries, fh, indent=2)
    return 0


if __name__ == "__main__":
    sys.exit(main())
