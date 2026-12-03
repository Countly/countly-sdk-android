#!/usr/bin/env python3
"""Measures what a release AAR adds to an app and writes it in the result format perf_report.py reads."""
# For each AAR: its size, the size of its native libraries per ABI, and its classes.jar converted with d8 (release, the SDK's minimum API) into dex, whose size,
# class count and method reference count come from the dex header. Every value is exact, so a re-run gives the same
# numbers.
#
# usage: size_results.py [--build-tools DIR] [--android-jar FILE] --out FILE NAME=AAR [NAME=AAR ...]
# Both tools default to the newest ones under $ANDROID_HOME.

import argparse
import glob
import json
import os
import re
import subprocess
import sys
import tempfile
import zipfile


def measure(name, aar, build_tools, android_jar, min_api):
    """The size entries of one AAR, named <name>.<metric>."""
    with tempfile.TemporaryDirectory() as work:
        jar = os.path.join(work, "classes.jar")
        with zipfile.ZipFile(aar) as z:
            with z.open("classes.jar") as src, open(jar, "wb") as dst:
                dst.write(src.read())
        out = os.path.join(work, "dex")
        os.mkdir(out)
        subprocess.run([os.path.join(build_tools, "d8"), "--release", "--min-api", str(min_api), "--lib", android_jar,
                        "--output", out, jar], check=True, capture_output=True)
        dex_files = sorted(f for f in os.listdir(out) if f.endswith(".dex"))
        if not dex_files:
            sys.exit(f"size_results: d8 wrote no dex for {aar}")
        dex_bytes = classes = methods = 0
        for dex in dex_files:
            path = os.path.join(out, dex)
            dex_bytes += os.path.getsize(path)
            header = subprocess.run([os.path.join(build_tools, "dexdump"), "-f", path], check=True,
                                    capture_output=True, text=True).stdout
            classes += int(re.search(r"^class_defs_size\s*:\s*(\d+)", header, re.M).group(1))
            methods += int(re.search(r"^method_ids_size\s*:\s*(\d+)", header, re.M).group(1))
    native = {}
    with zipfile.ZipFile(aar) as z:
        for info in z.infolist():
            parts = info.filename.split("/")
            if len(parts) == 3 and parts[0] == "jni" and parts[2].endswith(".so"):
                native[parts[1]] = native.get(parts[1], 0) + info.file_size
    return [
        {"metric": f"{name}.aar_bytes", "unit": "bytes", "better": "lower", "value": os.path.getsize(aar)},
    ] + [
        {"metric": f"{name}.{abi}.so_bytes", "unit": "bytes", "better": "lower", "value": size} for abi, size in sorted(native.items())
    ] + [
        {"metric": f"{name}.dex_bytes", "unit": "bytes", "better": "lower", "value": dex_bytes},
        {"metric": f"{name}.classes", "unit": "", "better": "lower", "value": classes},
        {"metric": f"{name}.method_refs", "unit": "", "better": "lower", "value": methods},
    ]


def newest(pattern):
    """The path matching the pattern whose version numbers sort last, or None when nothing matches."""
    def version(path):
        return [int(n) for n in re.findall(r"\d+", path)]
    matches = sorted(glob.glob(pattern), key=version)
    return matches[-1] if matches else None


def main():
    """Parses the arguments and writes the entries of every AAR to the output file."""
    parser = argparse.ArgumentParser(description=__doc__)
    sdk = os.environ.get("ANDROID_HOME", "")
    parser.add_argument("--build-tools", default=newest(os.path.join(sdk, "build-tools", "*")),
                        help="Android build-tools directory with d8 and dexdump")
    parser.add_argument("--android-jar", default=newest(os.path.join(sdk, "platforms", "android-*", "android.jar")),
                        help="android.jar to resolve platform classes against")
    parser.add_argument("--min-api", type=int, default=21)
    parser.add_argument("--out", required=True)
    parser.add_argument("aars", nargs="+", help="NAME=path/to/release.aar")
    args = parser.parse_args()
    if not args.build_tools or not args.android_jar:
        sys.exit("size_results: no build-tools or android.jar found; set ANDROID_HOME or pass --build-tools and --android-jar")
    entries = []
    for spec in args.aars:
        name, _, aar = spec.partition("=")
        if not aar or not os.path.isfile(aar):
            sys.exit(f"size_results: no AAR at {aar!r} for {name!r}")
        entries += measure(name, aar, args.build_tools, args.android_jar, args.min_api)
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(entries, f, indent=2)
    return 0


if __name__ == "__main__":
    sys.exit(main())
