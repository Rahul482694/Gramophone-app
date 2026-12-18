#!/usr/bin/env python3
"""Prints "x y" of the centre of the nth uiautomator node whose text or content-desc contains a
string, so a shell script can tap it with `adb shell input tap`. Exits 1 when nothing matches."""
import re
import sys
import xml.etree.ElementTree as ET

path, needle = sys.argv[1], sys.argv[2]
which = int(sys.argv[3]) if len(sys.argv) > 3 else 0
hits = []
for node in ET.parse(path).iter("node"):
    label = (node.get("text") or "") + " " + (node.get("content-desc") or "")
    if needle.lower() in label.lower():
        # uiautomator writes bounds as "[x1,y1][x2,y2]"; splitting on ':' matched nothing and every
        # node was quietly skipped, which read as "not on the screen".
        match = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds") or "")
        if match is None:
            continue
        x1, y1, x2, y2 = (int(v) for v in match.groups())
        hits.append(((x1 + x2) // 2, (y1 + y2) // 2, label.strip()))
if len(hits) <= which:
    print("no node matching %r (%d hits)" % (needle, len(hits)), file=sys.stderr)
    sys.exit(1)
print(hits[which][0], hits[which][1])
