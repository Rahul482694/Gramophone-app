#!/usr/bin/env python3
"""Trims the harness down to the screen tour, for the baseline build.

The baseline runs the same tour against unmodified upstream, which has none of this fork's new
classes, so the feature demos (and the imports they need) cannot be compiled there. Everything the
screen tour uses is defined above the marker, except the companion object at the end of the class,
so that block is lifted out and kept.
"""
import re
import sys

path = sys.argv[1]
source = open(path).read()

marker = "    // ---------------------------------------------------------------- run 2: the new features"
if marker not in source:
    print("could not find the feature demo marker", file=sys.stderr)
    sys.exit(1)

companion = re.search(r"\n    private companion object \{.*?\n    \}\n", source, re.S)
if companion is None:
    print("could not find the companion object", file=sys.stderr)
    sys.exit(1)

head = source.split(marker)[0].rstrip()
lines = [line for line in head.splitlines() if "logic.utils.AudioCapture" not in line]

# A run above the marker can call one of the demos below it (the file filter tour does). The call
# cannot compile against upstream, and neither can the test that makes it, so that whole test goes.
STRIPPED_CALLS = ("runCrossfadeDemo(", "runNormalisationDemo(", "runFilterDemo(",
                  "runRealMusicNormalisation(", "runLrcLibCheck(")
drop = set()
for i, line in enumerate(lines):
    if not any(call in line for call in STRIPPED_CALLS):
        continue
    start = i
    while start > 0 and not lines[start].lstrip().startswith("@Test"):
        start -= 1
    # take the doc comment above the annotation with it
    while start > 0 and lines[start - 1].strip() and not lines[start - 1].strip().startswith("//"):
        if lines[start - 1].strip().endswith("*/"):
            start -= 1
            while start > 0 and not lines[start].strip().startswith("/**"):
                start -= 1
            break
        start -= 1
    end = i
    while end < len(lines) - 1 and lines[end] != "    }":
        end += 1
    drop.update(range(start, end + 1))
    print("dropped the test that called", lines[i].strip(), "at line", i + 1)

lines = [line for i, line in enumerate(lines) if i not in drop]
open(path, "w").write(
    "\n".join(lines) + "\n\n" + companion.group(0).strip("\n") + "\n}\n"
)
print("trimmed", path)
