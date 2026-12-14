#!/usr/bin/env python3
"""Merges the benchmark rounds of the Call cost shards into one set of rounds, as one unsharded run would have written.

Each shard ran its share of the benchmarks for the same rounds and sides, writing <shard>/<side>/<round>.json. The merged
<OUT>/<side>/<round>.json holds the benchmarks of every shard for that side and round. A side or round missing from a shard
fails the merge, so a lost shard never passes for a smaller set of benchmarks.

usage: benchmark_shards.py OUT SHARD_DIR...
"""

import json
import os
import re
import sys


def rounds(shard):
    """The side and round file names a shard wrote, as (side, file name) pairs."""
    found = set()
    for side in ("base", "head"):
        folder = os.path.join(shard, side)
        if os.path.isdir(folder):
            found.update((side, f) for f in os.listdir(folder) if re.fullmatch(r"\d+\.json", f))
    return found


def main():
    """Checks every shard wrote the same rounds and writes the merged rounds."""
    if len(sys.argv) < 3:
        sys.exit("usage: benchmark_shards.py OUT SHARD_DIR...")
    out, shards = sys.argv[1], sys.argv[2:]
    expected = rounds(shards[0])
    if not expected:
        sys.exit(f"benchmark_shards: no rounds in {shards[0]}")
    for shard in shards[1:]:
        if rounds(shard) != expected:
            sys.exit(f"benchmark_shards: {shard} did not run the same rounds as {shards[0]}")
    for side, name in sorted(expected):
        merged = None
        for shard in shards:
            with open(os.path.join(shard, side, name), encoding="utf-8") as fh:
                data = json.load(fh)
            if merged is None:
                merged = data
            else:
                merged["benchmarks"].extend(data["benchmarks"])
        os.makedirs(os.path.join(out, side), exist_ok=True)
        with open(os.path.join(out, side, name), "w", encoding="utf-8") as fh:
            json.dump(merged, fh, indent=2)


if __name__ == "__main__":
    main()
