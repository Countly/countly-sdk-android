#!/usr/bin/env python3
"""Merges the work counts of every round of one side into one result file and lists the counts that varied."""
# Reads <SIDE_DIR>/<round>/work-*.json, each a JSON array of entries in the shared result format. A count must be the
# same in every round; one that is not is left out of the result and listed in UNSTABLE as "metric: values", so a count
# that moves on its own never fails a pull request.
#
# usage: work_results.py SIDE_DIR OUT UNSTABLE

import glob
import json
import os
import sys


def main():
    """Reads every round, writes the stable counts to OUT and the varying ones to UNSTABLE."""
    if len(sys.argv) != 4:
        print(__doc__, file=sys.stderr)
        return 2
    side, out, unstable_path = sys.argv[1:]
    rounds = sorted(path for path in glob.glob(os.path.join(side, "*")) if os.path.isdir(path))
    entries, values = {}, {}
    for round_dir in rounds:
        for path in sorted(glob.glob(os.path.join(round_dir, "work-*.json"))):
            with open(path, encoding="utf-8") as f:
                for entry in json.load(f):
                    entries.setdefault(entry["metric"], entry)
                    values.setdefault(entry["metric"], []).append(entry["value"])
    if not entries:
        print(f"no work counts under {side}", file=sys.stderr)
        return 2
    stable, unstable = [], []
    for name, entry in entries.items():
        seen = values[name]
        if len(seen) == len(rounds) and len(set(seen)) == 1:
            stable.append(entry)
        else:
            unstable.append(f"{name}: {', '.join(str(value) for value in seen)}")
    with open(out, "w", encoding="utf-8") as f:
        json.dump(stable, f, indent=2)
    with open(unstable_path, "w", encoding="utf-8") as f:
        f.write("".join(line + "\n" for line in unstable))
    return 0


if __name__ == "__main__":
    sys.exit(main())
