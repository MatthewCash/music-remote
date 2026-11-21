#!/usr/bin/env python3
"""Check the isolated app's mode icon across native toolbar navigation (ADB required)."""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ADB = ["adb", "-s", sys.argv[1] if len(sys.argv) > 1 else "R5CT32F0TSZ"]


def adb(*args):
    return subprocess.check_output([*ADB, *args])


def nodes():
    adb("shell", "uiautomator", "dump", "/data/local/tmp/remote-icon.xml")
    return list(ET.fromstring(adb("exec-out", "cat", "/data/local/tmp/remote-icon.xml")).iter("node"))


def tap(node, hold=False):
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    x, y = str((left + right) // 2), str((top + bottom) // 2)
    if hold:
        adb("shell", "input", "swipe", x, y, x, y, "900")
    else:
        adb("shell", "input", "tap", x, y)


def icon():
    matches = [n for n in nodes() if "; tap to switch to " in n.get("content-desc", "")]
    assert len(matches) == 1, f"Expected one visible mode icon, got {len(matches)}"
    assert matches[0].get("class") == "android.widget.ImageButton"
    assert not matches[0].get("text"), "Mode icon must have no visible text"
    return matches[0]


before = icon().get("content-desc")
tap(icon())
after = icon().get("content-desc")
assert before != after, "Tapping must switch playback mode"
tap(icon())
assert icon().get("content-desc") == before, "Tapping again must restore mode"
for destination in ["Library", "Home", "Library", "Home"]:
    tab = next(n for n in nodes() if n.get("text") == destination and n.get("resource-id", "").endswith("/text1"))
    tap(tab)
    assert icon().get("content-desc") == before, f"Mode icon lost on {destination}"
tap(icon(), hold=True)
assert any(n.get("text") == "Desktop remote" for n in nodes()), "Long-press must open settings"
adb("shell", "input", "keyevent", "4")
assert icon().get("content-desc") == before
print("PASS: icon toggles modes, survives Home/Library navigation without duplicates, and opens settings")
