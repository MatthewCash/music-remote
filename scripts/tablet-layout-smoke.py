#!/usr/bin/env python3
"""Read-only bounds check for an already expanded isolated tablet test app."""
import json
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

serial, mode = sys.argv[1:3]
assert mode in ("local", "remote")

def adb(*args):
    return subprocess.check_output(["adb", "-s", serial, *args], text=True)

adb("shell", "uiautomator", "dump", "/data/local/tmp/music-remote-tablet-layout.xml")
root = ET.fromstring(adb("exec-out", "cat", "/data/local/tmp/music-remote-tablet-layout.xml"))
nodes = [node.attrib for node in root.iter("node")]

def bounds(node):
    return list(map(int, re.findall(r"\d+", node["bounds"])))

def find(resource):
    return next(node for node in nodes if node.get("resource-id") == "app.morphe.remote.music:id/" + resource)

toggle = next(node for node in nodes if node.get("content-desc", "").startswith(mode.capitalize() + " playback;"))
screen = bounds(next(iter(root)).attrib)
midpoint = (screen[0] + screen[2]) // 2
title = next(node for node in nodes if node.get("resource-id") == "app.morphe.remote.music:id/title"
             and "view Related" in node.get("content-desc", ""))
assert bounds(title)[0] >= midpoint - 2, ("Player must stay in the right column", title)
assert bounds(toggle)[2] <= midpoint + 2, "Browse toolbar must stay in the left column"
home = next(node for node in nodes if node.get("text") == "Home" and node.get("resource-id", "").endswith("/text1"))
assert bounds(home)[2] <= midpoint + 2, "Native browse navigation must stay in the left column"
report = {"serial": serial, "mode": mode, "screen": screen, "title": bounds(title),
          "browseToggle": bounds(toggle), "home": bounds(home)}
Path(f"build/tablet-layout-{mode}-results.json").write_text(json.dumps(report, indent=2) + "\n")
print("PASS:", mode, "native player right; browse toolbar/navigation left")
