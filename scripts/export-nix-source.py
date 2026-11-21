#!/usr/bin/env python3
"""Export a source-only local flake input; never snapshot Android builds or secrets."""
import json
from pathlib import Path
import shutil
import tempfile

root = Path(__file__).resolve().parent.parent
output = root / "build/nix-source"
marker = ".music-remote-source"
if output.is_symlink() or output.exists() and not (output / marker).is_file():
    raise SystemExit(f"Refusing to replace an unmanaged path: {output}")
output.parent.mkdir(exist_ok=True)
with tempfile.TemporaryDirectory(prefix="nix-source-", dir=output.parent) as temp:
    staging = Path(temp)
    for name in json.loads((root / "nix/source-files.json").read_text()):
        source, target = root / name, staging / name
        target.parent.mkdir(parents=True, exist_ok=True)
        if source.is_dir():
            shutil.copytree(source, target, ignore=shutil.ignore_patterns("__pycache__"))
        else:
            shutil.copy2(source, target)
    (staging / marker).touch()
    if output.exists():
        shutil.rmtree(output)  # Only this script's marker-verified generated snapshot.
    staging.rename(output)
print(output)
