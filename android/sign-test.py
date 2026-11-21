#!/usr/bin/env python3
"""Sign only the isolated test APK with a project-local development key."""
from pathlib import Path
import subprocess

root = Path(__file__).resolve().parent.parent
build = root / "build"
tools = build / "android-sdk/build-tools/36.0.0"
keystore = build / "music-remote-test.keystore"
def run(*args):
    subprocess.run([str(arg) for arg in args], check=True)
if not keystore.exists():
    run("keytool", "-genkeypair", "-keystore", keystore, "-storepass", "android", "-keypass", "android",
        "-alias", "music-remote-test", "-dname", "CN=Music Remote Local Test", "-keyalg", "RSA", "-validity", "3650")
run(tools / "zipalign", "-P", "16", "-f", "4", build / "music-remote-test-unsigned.apk", build / "music-remote-test-aligned.apk")
run(tools / "apksigner", "sign", "--ks", keystore, "--ks-pass", "pass:android", "--key-pass", "pass:android",
    "--out", build / "music-remote-test.apk", build / "music-remote-test-aligned.apk")
run(tools / "apksigner", "verify", "--verbose", build / "music-remote-test.apk")
print(build / "music-remote-test.apk")
