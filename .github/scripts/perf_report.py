#!/usr/bin/env python3
"""Compares the performance results of a pull request's base and head and writes a Markdown report."""
# The same script runs in every Countly SDK repository. Each SDK's own harness writes its results in one format: a JSON
# array of entries {"metric", "unit", "better": "lower" or "higher", and either "value" (an exact count) or "values" (one
# timed measurement per round)}. Exact counts are compared as they are. Timed values are compared round by round: base
# and head ran interleaved on one device, so round i of each saw the same conditions, and the report gives the median of
# the head/base ratios with a bootstrap 95% confidence interval.
#
# Exit status: 1 when --gate is given and an exact count grew past its allowance, or a timed value is slower past its
# threshold with the whole interval beyond it; 2 when the input cannot be read; 0 otherwise.

import argparse
import json
import random
import statistics
import sys

BOOTSTRAP_ROUNDS = 2000
TIME_UNITS = ("ns", "us", "ms", "s")


def unreadable(message):
    """Reports input that cannot be used and exits with 2, which callers tell apart from a failed gate."""
    sys.stderr.write(f"perf_report: {message}\n")
    sys.exit(2)


def load(path):
    """Reads one result file into a dict keyed by metric name."""
    try:
        with open(path, encoding="utf-8") as f:
            entries = json.load(f)
    except (OSError, ValueError) as e:
        unreadable(f"cannot read {path}: {e}")
    if not isinstance(entries, list):
        unreadable(f"{path} is not a JSON array")
    results = {}
    for entry in entries:
        if not isinstance(entry, dict) or "metric" not in entry or ("value" not in entry and "values" not in entry):
            unreadable(f"{path} has an entry without metric and value or values: {entry!r}")
        results[entry["metric"]] = entry
    return results


def worse_ratio(entry, ratio):
    """Turns a head/base ratio into how much worse the head is, as a fraction: positive is worse."""
    if entry.get("better", "lower") == "higher":
        return 1 / ratio - 1 if ratio else float("inf")
    return ratio - 1


def bootstrap_interval(ratios, seed):
    """The 95% bootstrap confidence interval of the median of the given ratios, reproducible for one seed."""
    rng = random.Random(seed)
    medians = sorted(statistics.median(rng.choices(ratios, k=len(ratios))) for _ in range(BOOTSTRAP_ROUNDS))
    return medians[int(0.025 * BOOTSTRAP_ROUNDS)], medians[int(0.975 * BOOTSTRAP_ROUNDS) - 1]


def number(value, unit):
    """Formats a value with thousands separators, whole numbers without decimals."""
    if float(value).is_integer():
        text = f"{int(value):,}"
    else:
        text = f"{value:,.1f}"
    return f"{text} {unit}".strip()


def percent(fraction):
    """Formats a fraction as a signed percentage."""
    return f"{fraction * 100:+.1f}%"


def compare_exact(name, base, head, allowance):
    """One report row for an exact count, and whether it grew past the allowance."""
    unit = head.get("unit", "")
    b, h = base["value"], head["value"]
    change = (h - b) / b if b else (0.0 if h == b else float("inf"))
    worse = change if head.get("better", "lower") == "lower" else -change
    over = allowance is not None and worse * 100 > allowance
    if h == b:
        verdict = "same"
    elif over:
        verdict = f"over the {allowance:g}% allowance"
    elif worse > 0:
        verdict = "larger" if head.get("better", "lower") == "lower" else "smaller"
        if allowance is not None:
            verdict += ", within allowance"
    else:
        verdict = "better"
    delta = h - b
    sign = "+" if delta >= 0 else "−"
    row = f"| {name} | {number(b, unit)} | {number(h, unit)} | {sign}{number(abs(delta), unit)} ({percent(change)}) | {verdict} |"
    return row, over


def timed_change(name, base, head, threshold):
    """How the head differs from the base for a timed value: the median change, its 95% interval, and the verdict.

    Values compared round by round as ratios, unless the base has a zero or negative value (frame overrun is negative
    when a frame finishes early), where a ratio means nothing: then as differences, a change only when the interval
    leaves zero. Returns (relative, median, low, high, verdict, worse word), relative telling ratios from differences.
    """
    unit = head.get("unit", "")
    pairs = list(zip(base["values"], head["values"]))
    if unit in TIME_UNITS:
        worse, better = "slower", "faster"
    elif head.get("better", "lower") == "lower":
        worse, better = "higher", "lower"
    else:
        worse, better = "lower", "higher"
    lower_is_better = head.get("better", "lower") == "lower"
    if all(b > 0 for b, _ in pairs):
        ratios = [h / b for b, h in pairs]
        median = statistics.median(ratios)
        low, high = bootstrap_interval(ratios, name)
        worse_low, worse_high = sorted((worse_ratio(head, low), worse_ratio(head, high)))
        verdict = worse if worse_low > threshold else better if worse_high < -threshold else "no clear change"
        return True, median, low, high, verdict, worse
    differences = [h - b for b, h in pairs]
    median = statistics.median(differences)
    low, high = bootstrap_interval(differences, name)
    if low > 0:
        verdict = worse if lower_is_better else better
    elif high < 0:
        verdict = better if lower_is_better else worse
    else:
        verdict = "no clear change"
    return False, median, low, high, verdict, worse


def compare_timed(name, base, head, threshold):
    """One report row for a timed value, and whether it is clearly worse past the threshold."""
    unit = head.get("unit", "")
    if not base["values"] or not head["values"]:
        return f"| {name} | no rounds | | | not measured |", False
    relative, median, low, high, verdict, worse = timed_change(name, base, head, threshold)
    if relative:
        change = f"{percent(median - 1)} ({percent(low - 1)} to {percent(high - 1)})"
    else:
        change = f"{signed(median, unit)} ({signed(low, unit)} to {signed(high, unit)})"
    row = (f"| {name} | {number(statistics.median(base['values']), unit)} | {number(statistics.median(head['values']), unit)} | "
           f"{change} | {verdict} |")
    return row, verdict == worse


def signed(value, unit):
    """A difference with its sign and unit."""
    sign = "+" if value >= 0 else "\u2212"
    return sign + number(abs(value), unit)


def human(value, unit):
    """A value in the unit a reader thinks in: kB from 10,000 bytes, MB from 1,000 KB, ms and us for ns, M from a million."""
    if unit == "" and abs(value) >= 1000000:
        return f"{value / 1000000:,.1f} M"
    if unit == "bytes" and abs(value) >= 10000:
        return f"{value / 1000:,.1f} kB"
    if unit == "KB" and abs(value) >= 1000:
        return f"{value / 1000:,.1f} MB"
    if unit == "ns" and abs(value) >= 1000000:
        return f"{value / 1000000:,.2f} ms"
    if unit == "ns" and abs(value) >= 1000:
        return f"{value / 1000:,.0f} \u00b5s"
    return number(value, unit)


def inferences(base, head, args):
    """Plain sentences for the top of the report: what changed beyond noise, by how much, and what did not."""
    versus = f"({args.head_label} vs {args.base_label})"
    changed, unchanged, only_head = [], [], []
    for name, entry in head.items():
        unit = entry.get("unit", "")
        if name not in base:
            value = entry["value"] if "value" in entry else statistics.median(entry["values"])
            only_head.append(f"{name} {human(value, unit)}")
            continue
        if "value" in entry:
            delta = entry["value"] - base[name]["value"]
            if delta == 0:
                unchanged.append(name)
            else:
                word = "more" if delta > 0 else "less"
                changed.append(f"{name}: {human(abs(delta), unit)} {word} {versus}")
            continue
        if not base[name]["values"] or not entry["values"]:
            continue
        relative, median, _, _, verdict, _ = timed_change(name, base[name], entry, args.threshold / 100)
        if verdict == "no clear change":
            unchanged.append(name)
            continue
        delta = statistics.median(entry["values"]) - statistics.median(base[name]["values"])
        share = f", {percent(median - 1)}" if relative else ""
        changed.append(f"{name}: {verdict} by about {human(abs(delta), unit)}{share} {versus}")
    lines = ["**What this means**", ""]
    lines += [f"- {line}" for line in changed]
    if only_head:
        lines.append(f"- Only measured in {args.head_label}: " + ", ".join(only_head) + ".")
    if unchanged:
        lines.append("- No change beyond noise in: " + ", ".join(unchanged) + ".")
    if len(lines) == 2:
        lines.append("- Nothing to compare.")
    return lines + [""]


def history(head):
    """The head's results in github-action-benchmark's customSmallerIsBetter form, lower-is-better metrics only."""
    out = []
    for name, entry in head.items():
        if entry.get("better", "lower") != "lower":
            continue
        value = entry["value"] if "value" in entry else statistics.median(entry["values"])
        out.append({"name": name, "unit": entry.get("unit", ""), "value": value})
    return out


def main():
    """Parses the arguments, compares the two result files and prints the report."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", help="results of the base branch; leave out to report the head alone")
    parser.add_argument("--head", required=True, help="results of the pull request's head")
    parser.add_argument("--title", required=True, help="heading of the report")
    parser.add_argument("--marker", default="", help="first line of the report, to find a pull request comment again")
    parser.add_argument("--allowance", type=float, help="percent an exact count may grow before --gate fails")
    parser.add_argument("--threshold", type=float, default=5.0, help="percent a timed value must move to count as a change")
    parser.add_argument("--gate", action="store_true", help="exit 1 on a count over its allowance or a clear slowdown")
    parser.add_argument("--history", help="also write the head's results for github-action-benchmark to this file")
    parser.add_argument("--base-label", default="Base", help="column name for the base results")
    parser.add_argument("--head-label", default="Head", help="column name for the head results")
    args = parser.parse_args()

    head = load(args.head)
    base = load(args.base) if args.base else {}
    lines = [args.marker] if args.marker else []
    lines += [f"### {args.title}", ""]
    failed = False

    exact = [n for n in head if "value" in head[n]]
    timed = [n for n in head if "values" in head[n]]
    if not base:
        lines += ["| Metric | Head |", "| --- | --- |"]
        for n in exact + timed:
            entry = head[n]
            value = entry["value"] if n in exact else statistics.median(entry["values"])
            lines.append(f"| {n} | {number(value, entry.get('unit', ''))} |")
    else:
        lines += inferences(base, head, args)
        if exact:
            lines += [f"| Exact count | {args.base_label} | {args.head_label} | Change | Verdict |", "| --- | --- | --- | --- | --- |"]
            for n in exact:
                if n not in base:
                    lines.append(f"| {n} | none | {number(head[n]['value'], head[n].get('unit', ''))} | | new metric |")
                    continue
                row, over = compare_exact(n, base[n], head[n], args.allowance)
                lines.append(row)
                failed |= over
            lines.append("")
        if timed:
            lines += [f"| Timed | {args.base_label}, median | {args.head_label}, median | Change, 95% interval | Verdict (±{args.threshold:g}%) |",
                      "| --- | --- | --- | --- | --- |"]
            for n in timed:
                if n not in base:
                    lines.append(f"| {n} | none | {number(statistics.median(head[n]['values']), head[n].get('unit', ''))} | | new metric |")
                    continue
                row, slower = compare_timed(n, base[n], head[n], args.threshold / 100)
                lines.append(row)
                failed |= slower
            lines.append("")
        gone = [n for n in base if n not in head]
        if gone:
            lines.append("No longer measured: " + ", ".join(gone) + ".")
    if args.history:
        with open(args.history, "w", encoding="utf-8") as f:
            json.dump(history(head), f, indent=2)
    print("\n".join(lines).rstrip() + "\n")
    return 1 if failed and args.gate else 0


if __name__ == "__main__":
    sys.exit(main())
