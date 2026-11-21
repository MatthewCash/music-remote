#!/usr/bin/env python3
"""Package browser-specific manifests without signing or touching browser profiles."""
from pathlib import Path
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

root = Path(__file__).resolve().parent.parent
for browser in ["firefox", "chromium"]:
    output = root / "build" / "extension" / browser
    if not (output / "manifest.json").is_file():
        raise SystemExit("Run npm run build first")
    archive = output.parent / (output.name + ".zip")
    with ZipFile(archive, "w", ZIP_DEFLATED) as bundle:
        for path in sorted(output.iterdir()):
            if path.is_file():
                if path.name in {"socket-client.js", "system-volume.js"}:
                    continue  # Retired transport outputs from an older build.
                # Fixed metadata makes the XPI reproducible, including under Nix.
                entry = ZipInfo(path.name, date_time=(1980, 1, 1, 0, 0, 0))
                entry.create_system = 3
                entry.external_attr = 0o100644 << 16
                entry.compress_type = ZIP_DEFLATED
                bundle.writestr(entry, path.read_bytes())
    with ZipFile(archive) as bundle:
        assert bundle.testzip() is None
        assert "manifest.json" in bundle.namelist()
    archive.chmod(0o644)
    if browser == "firefox":
        # XPI is the same archive format. This is unsigned: use about:debugging, not normal add-on installation.
        xpi = archive.parent / (output.name + ".xpi")
        xpi.write_bytes(archive.read_bytes())
        xpi.chmod(0o644)
    print(archive)
