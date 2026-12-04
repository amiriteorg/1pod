#!/usr/bin/env python3
"""Fails when the Android app can reach a class newer than its minimum Android without a version check.

1Pod for Android runs from Android 10 (API 29). Its housing shaders use RuntimeShader (API 33),
its haptics VibrationEffect.Composition (API 30). R8 moves calls to such classes into small
"outline" classes and inlines what calls them, and in 1.0 it left a cast to RuntimeShader on a line
Android 10 runs: Android 10 then refused to open the app ("Failed resolution of:
Landroid/graphics/RuntimeShader"). This reads the shrunk APK's code and checks that every call
from app code into a method that takes or returns one of these classes sits directly behind
`Build.VERSION.SDK_INT >= level`.

R8's own outline classes (`$$ExternalSyntheticApiModelOutline`) are where those calls are meant to
be, so they are read from R8's mapping file and passed over.

Usage: check-android-api-guards.py <apk> <mapping.txt>
"""
import glob
import os
import re
import subprocess
import sys
import tempfile
import zipfile

# Classes newer than Android 10 that the app touches, and the API level each needs.
NEWER = {
    "Landroid/graphics/RuntimeShader;": 33,
    "Landroid/graphics/RenderEffect;": 31,
    "Landroid/os/VibrationEffect$Composition;": 30,
}


def dexdump() -> str:
    sdk = os.environ.get("ANDROID_HOME", os.path.expanduser("~/Library/Android/sdk"))
    tools = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "dexdump")))
    if not tools:
        sys.exit("No dexdump in the Android SDK's build-tools.")
    return tools[-1]


def methods(apk: str):
    """Each method's instructions as (offset, text), by the method's name in the dex."""
    found = {}
    with tempfile.TemporaryDirectory() as folder, zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            if not re.fullmatch(r"classes\d*\.dex", name):
                continue
            path = archive.extract(name, folder)
            dump = subprocess.run([dexdump(), "-d", path], capture_output=True, check=True).stdout.decode("utf-8", "replace")
            current = None
            for line in dump.splitlines():
                start = re.match(r".*\|\[[0-9a-f]+\] (\S+):\(", line)
                if start:
                    current = start.group(1)
                    found.setdefault(current, [])
                    continue
                step = re.search(r"\|([0-9a-f]{4}): (.*)", line)
                if step and current:
                    found[current].append((int(step.group(1), 16), step.group(2)))
    return found


def guarded(steps, at: int) -> bool:
    """True when a read of SDK_INT, and a branch on it, skip past `at` for older phones.

    Which level the branch compares with is not checked: R8 sets the constant once at the top of a
    method, and following it through the method's branches would need a real data-flow analysis.
    The level is in the source, next to each call.
    """
    for i, (offset, text) in enumerate(steps):
        read = re.match(r"sget v(\d+), Landroid/os/Build\$VERSION;\.SDK_INT", text)
        if offset >= at or not read:
            continue
        for later, step in steps[i + 1:i + 5]:
            branch = re.match(r"if-(lt|ge) v(\d+), v\d+, ([0-9a-f]{4})", step)
            if not branch or later >= at or branch.group(2) != read.group(1):
                continue
            target = int(branch.group(3), 16)
            if (branch.group(1) == "lt" and target > at) or (branch.group(1) == "ge" and target <= at):
                return True
    return False


def outlines(mapping: str) -> set:
    """R8's names for its API outline classes."""
    names = set()
    for line in open(mapping, encoding="utf-8"):
        found = re.match(r"(\S+) -> (\S+):$", line)
        if found and "$$ExternalSyntheticApiModelOutline" in found.group(1):
            names.add(found.group(2).replace(".", "/"))
    return names


def main() -> None:
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    found = methods(sys.argv[1])
    skip = outlines(sys.argv[2])
    unguarded = []
    for name, steps in found.items():
        owner = name.rsplit(".", 1)[0]
        if owner in skip:
            continue
        for offset, text in steps:
            if not text.startswith("invoke-"):
                continue
            callee = re.search(r"L([^;]+);\.", text)
            # Calls inside the class that holds the newer API's calls are what the guard protects.
            if callee is None or callee.group(1) == owner:
                continue
            for kind, level in NEWER.items():
                signature = text.split("//")[0]
                if kind in signature and not guarded(steps, offset):
                    unguarded.append(f"{name} at {offset:#06x}: {signature.strip()[:110]} (needs API {level})")
    if unguarded:
        print("Calls that Android 10 could reach into classes it does not have:")
        for line in unguarded:
            print("  " + line)
        sys.exit(1)
    print(f"Every call into {', '.join(k[1:-1].replace('/', '.') for k in NEWER)} is behind a version check.")


if __name__ == "__main__":
    main()
