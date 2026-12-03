#!/usr/bin/env python3
"""
Checks the leaks LeakAuditListener recorded against an allowlist and writes a Markdown summary.

A leak counts when its leak trace passes through a class of the SDK's main sources (--sources) and no allowlist entry
matches it. Test classes share the SDK's package, so the trace's class names are looked up among the main source files
rather than matched by package. Each allowlist line is a text that the leak's signature, short description or trace
path contains, followed by "# reason". Other leaks are listed but never fail. A run that never finished, or a leak
check that threw, fails, because then the audit saw only part of the suite.

usage: leak_audit.py --sources DIR --allowlist FILE [--verdict FILE] RECORD_DIR
"""

import argparse
import os
import re
import sys

SDK_PACKAGE = "ly.count.android.sdk"
SDK_CLASS = re.compile(re.escape(SDK_PACKAGE) + r"\.([A-Za-z0-9_.$]+)")


def main_classes(sources):
    """The fully qualified names of the top-level classes in the main source tree."""
    classes = set()
    for directory, _, names in os.walk(sources):
        for name in names:
            if name.endswith(".java") or name.endswith(".kt"):
                relative = os.path.relpath(os.path.join(directory, os.path.splitext(name)[0]), sources)
                classes.add(relative.replace(os.sep, "."))
    return classes


def allowlist(path):
    """The allowlist entries as (text, reason) pairs."""
    entries = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            text, _, reason = line.partition("#")
            entries.append((text.strip(), reason.strip()))
    return entries


def through_sdk(trace, classes):
    """Whether the trace names a class, or a nested class of one, from the main sources."""
    for match in SDK_CLASS.finditer(trace):
        parts = match.group(1).split("$")[0].split(".")
        for end in range(len(parts), 0, -1):
            if ".".join([SDK_PACKAGE] + parts[:end]) in classes:
                return True
    return False


def read_records(records):
    """Every record line from every leaks.tsv under the directory, and the devices whose run did not finish."""
    lines, unfinished, found = [], [], False
    for directory, _, names in os.walk(records):
        if "leaks.tsv" not in names:
            continue
        found = True
        with open(os.path.join(directory, "leaks.tsv"), encoding="utf-8") as f:
            content = [line.rstrip("\n") for line in f]
        if not any(line.startswith("# started") for line in content) or not any(line.startswith("# finished") for line in content):
            unfinished.append(os.path.basename(directory))
        lines += [line.split("\t") for line in content if line and not line.startswith("#")]
    return found, lines, unfinished


def classify(lines, allowed, classes):
    """Sorts the records into new SDK leaks, allowlisted ones, leaks outside the SDK and failed checks."""
    new, known, outside, errors = [], [], [], []
    for fields in lines:
        if len(fields) < 4:
            continue
        test, signature, description, trace = fields[:4]
        if signature == "error":
            errors.append((test, f"{description} {trace}"))
            continue
        reason = next((r for t, r in allowed if t and t in " ".join((signature, description, trace))), None)
        if not through_sdk(trace, classes):
            outside.append((test, description))
        elif reason is None:
            new.append((test, f"{description}\n  `{trace}`"))
        else:
            known.append((test, f"{description} ({reason})"))
    return new, known, outside, errors


def section(title, items, folded):
    """A Markdown list of (test, text) items under a title, folded into details when asked."""
    if not items:
        return []
    body = [f"- `{test}`: {text}" for test, text in items]
    if folded:
        return [f"<details><summary>{title} ({len(items)})</summary>\n"] + body + ["\n</details>\n"]
    return [f"**{title}: {len(items)}.**\n"] + body + [""]


def main():
    """Reads the records, prints the summary, writes the verdict line and returns 1 when the audit fails."""
    parser = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    parser.add_argument("--sources", required=True, help="the SDK's main Java source root")
    parser.add_argument("--allowlist", required=True)
    parser.add_argument("--verdict", help="file for the one-line verdict the CI report shows")
    parser.add_argument("records")
    args = parser.parse_args()

    found, lines, unfinished = read_records(args.records)
    new, known, outside, errors = classify(lines, allowlist(args.allowlist), main_classes(args.sources))
    failures = len(new) + len(errors) + len(unfinished) + (0 if found else 1)
    out = ["## Leak audit", ""]
    if not found:
        out.append("No leak records: the listener did not run.\n")
    out += [f"The run on {device} did not finish, so the audit covers only part of the suite.\n" for device in unfinished]
    out += section("Leaks through SDK classes, not on the allowlist", new, False)
    out += section("Leak checks that failed to run", errors, False)
    if found and not new and not errors:
        out.append("No leaks through SDK classes outside the allowlist.\n")
    out += section("Allowlisted leaks", known, True)
    out += section("Leaks outside SDK classes", outside, True)
    print("\n".join(out))
    if args.verdict:
        with open(args.verdict, "w", encoding="utf-8") as f:
            f.write(f"{failures} failed\n" if failures else "No leaks through SDK classes\n")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
