#!/usr/bin/env python3
"""Download checksum-verified stable Android build prerequisites into project storage."""
from pathlib import Path
import hashlib
import shutil
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

root = Path(__file__).resolve().parent.parent / "build"
sdk = root / "android-sdk"
downloads = root / "downloads"
downloads.mkdir(parents=True, exist_ok=True)
base = "https://dl.google.com/android/repository/"
tree = ET.fromstring(urllib.request.urlopen(base + "repository2-3.xml").read())
for package, destination in [("platforms;android-36", "platforms/android-36"), ("build-tools;36.0.0", "build-tools/36.0.0"), ("platform-tools", "platform-tools")]:
    target = sdk / destination
    if (target / "source.properties").exists():
        continue
    node = next(n for n in tree if n.tag.endswith("remotePackage") and n.attrib.get("path") == package)
    archive = next(a for a in node.findall("archives/archive") if a.findtext("host-os") in (None, "linux"))
    complete = archive.find("complete")
    filename, digest = complete.findtext("url"), complete.findtext("checksum")
    path = downloads / filename
    if not path.exists():
        print(f"Downloading {package}: {filename}", flush=True)
        urllib.request.urlretrieve(base + filename, path)
    if hashlib.sha1(path.read_bytes()).hexdigest() != digest:
        raise RuntimeError(f"Checksum mismatch: {path}")
    extracted = downloads / (filename + ".extracted")
    extracted.mkdir(exist_ok=True)
    with zipfile.ZipFile(path) as archive_file:
        archive_file.extractall(extracted)
        for entry in archive_file.infolist():
            mode = entry.external_attr >> 16
            if mode:
                (extracted / entry.filename).chmod(mode)
    directories = [p for p in extracted.iterdir() if p.is_dir()]
    if len(directories) != 1:
        raise RuntimeError(f"Unexpected SDK archive layout: {extracted}")
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.move(str(directories[0]), target)
    print(f"Installed {target}", flush=True)
# Android's launch scripts hardcode /bin/bash, which is absent on NixOS.
for name in ["d8", "apksigner"]:
    launcher = sdk / "build-tools/36.0.0" / name
    if launcher.exists():
        text = launcher.read_text()
        text = text.replace("#!/bin/bash", "#!/usr/bin/env bash").replace("`/bin/ls ", "`ls ")
        launcher.write_text(text)
print(sdk)
