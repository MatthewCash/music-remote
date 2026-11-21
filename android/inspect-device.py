#!/usr/bin/env python3
"""Dump visible controls for targeted manual ADB testing (no input injection)."""
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET

adb = ["adb"] + (["-s", sys.argv[1]] if len(sys.argv) > 1 else [])
subprocess.run([*adb, "shell", "uiautomator", "dump", "/data/local/tmp/music-remote-ui.xml"], check=True, capture_output=True)
xml = subprocess.check_output([*adb, "exec-out", "cat", "/data/local/tmp/music-remote-ui.xml"])
root = Path(__file__).resolve().parent.parent
(root / "build/phone-ui.xml").write_bytes(xml)
for node in ET.fromstring(xml).iter("node"):
    if (node.get("text") or node.get("content-desc")) and node.get("package") in ("app.morphe.remote.music", "android", "com.android.permissioncontroller", "com.google.android.permissioncontroller"):
        values = {k: node.get(k) for k in ["text", "content-desc", "resource-id", "class", "bounds", "clickable"]}
        if node.get("class") == "android.widget.EditText" and len(node.get("text", "")) == 64:
            values["text"] = "[pairing token redacted]"
        print(values)
