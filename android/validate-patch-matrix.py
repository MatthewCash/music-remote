#!/usr/bin/env python3
"""Build and verify independent patch selections. Never installs anything."""
from pathlib import Path
import subprocess
import sys

root = Path(__file__).resolve().parent.parent
apk = Path(sys.argv[1] if len(sys.argv) > 1 else root / "build/ytm-original-9.20.53.apk").resolve()
if not apk.is_file():
    raise SystemExit(f"Original APK not found: {apk}")
output = root / "build/patch-matrix"
output.mkdir(parents=True, exist_ok=True)
aapt = root / "build/android-sdk/build-tools/36.0.0/aapt2"
for features in ["neither", "layout", "remote", "both", "jam"]:
    destination = output / f"{features}-unsigned.apk"
    log = output / f"{features}.log"
    with log.open("w") as stream:
        result = subprocess.run([
            sys.executable, str(root / "android/build.py"), ":patches:validateDesktopRemote",
            f"-PremoteApk={apk}", f"-PremoteOutput={destination}", f"-PremoteFeatures={features}",
        ], cwd=root, stdout=stream, stderr=subprocess.STDOUT)
    if result.returncode:
        raise SystemExit(f"FAILED {features}: see {log}")
    manifest = subprocess.check_output([
        str(aapt), "dump", "xmltree", "--file", "AndroidManifest.xml", str(destination)
    ], text=True)
    remote = features in ("remote", "both")
    assert ("DesktopRemoteService" in manifest) == remote, f"Listener manifest mismatch: {features}"
    if features in ("neither", "layout"):
        assert "JamBridgeService" not in manifest, f"Unexpected Jam listener: {features}"
    assert f"Verified independent patch selection: {features}" in log.read_text()
    print(f"PASS {features}: native hooks, listener manifest, SDK DEX verification, APK assembly", flush=True)
