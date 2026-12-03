#!/usr/bin/env python3
"""Checks the leaks LeakAuditListener recorded against an allowlist and writes a Markdown summary.

A leak counts when its leak trace passes through an SDK class (ly.count.android.sdk) and no allowlist entry matches
it. Each allowlist line is a text that the leak's signature, short description or trace path contains, followed by
"# reason". Leaks outside the SDK are listed but never fail. A run that never finished, or a leak check that threw,
fails, because then the audit saw only part of the suite.

usage: leak_audit.py --allowlist FILE RECORD_DIR
"""

import argparse
import os
import sys

SDK = "ly.count.android.sdk."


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


def main():
    """Reads every leaks.tsv under RECORD_DIR, prints the summary and returns 1 when a leak counts."""
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--allowlist", required=True)
    parser.add_argument("records")
    args = parser.parse_args()
    allowed = allowlist(args.allowlist)

    files = [os.path.join(d, f) for d, _, names in os.walk(args.records) for f in names if f == "leaks.tsv"]
    print("## Leak audit\n")
    if not files:
        print("No leak records: the listener did not run.")
        return 1
    failed = False
    new, known, outside, errors = [], [], [], []
    for path in files:
        started = finished = False
        with open(path, encoding="utf-8") as f:
            for line in f:
                line = line.rstrip("\n")
                if line.startswith("# started"):
                    started = True
                    continue
                if line.startswith("# finished"):
                    finished = True
                    continue
                fields = line.split("\t")
                if len(fields) < 4:
                    continue
                test, signature, description, trace = fields[:4]
                if signature == "error":
                    errors.append((test, description, trace))
                    continue
                text = " ".join((signature, description, trace))
                reason = next((r for t, r in allowed if t in text), None)
                if SDK not in trace:
                    outside.append((test, description))
                elif reason is not None:
                    known.append((test, description, reason))
                else:
                    new.append((test, description, trace))
        device = os.path.basename(os.path.dirname(path)) or path
        if not started or not finished:
            print(f"The run on {device} did not finish, so the audit covers only part of the suite.\n")
            failed = True
    if new:
        failed = True
        print(f"**{len(new)} leaks through SDK classes, not on the allowlist:**\n")
        for test, description, trace in new:
            print(f"- `{test}`: {description}\n  `{trace}`")
        print()
    if errors:
        failed = True
        print(f"**{len(errors)} leak checks failed to run:**\n")
        for test, kind, message in errors:
            print(f"- `{test}`: {kind} {message}")
        print()
    if not new and not errors:
        print("No leaks through SDK classes outside the allowlist.\n")
    if known:
        print(f"<details><summary>Allowlisted leaks ({len(known)})</summary>\n")
        for test, description, reason in known:
            print(f"- `{test}`: {description} ({reason})")
        print("\n</details>\n")
    if outside:
        print(f"<details><summary>Leaks outside SDK classes ({len(outside)})</summary>\n")
        for test, description in outside:
            print(f"- `{test}`: {description}")
        print("\n</details>\n")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
