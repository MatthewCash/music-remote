#!/usr/bin/env python3
"""Firefox native host: bounded stdio JSON -> default PipeWire output only."""
import json
import math
import os
from pathlib import Path
import re
import struct
import subprocess
import sys


def volume(request):
    if not isinstance(request, dict):
        raise ValueError("Expected an object")
    op = request.get("op")
    args = []
    if op == "adjust" and set(request) == {"op", "delta"} and type(request["delta"]) is int and request["delta"] in (-2, 2):
        args = ["set-volume", "--limit", "1.0", "@DEFAULT_AUDIO_SINK@", "2%+" if request["delta"] > 0 else "2%-"]
    elif op == "mute" and set(request) == {"op"}:
        args = ["set-mute", "@DEFAULT_AUDIO_SINK@", "toggle"]
    elif op != "get" or set(request) != {"op"}:
        raise ValueError("Unsupported volume request")

    def wpctl(*arguments):
        return subprocess.run(["wpctl", *arguments], check=True, capture_output=True, text=True,
                              timeout=2, env={**os.environ, "LC_ALL": "C",
                                             "PIPEWIRE_CONFIG_NAME": str(Path(__file__).resolve().with_name("volume-client.conf"))}).stdout

    if args:
        wpctl(*args)
    text = wpctl("get-volume", "@DEFAULT_AUDIO_SINK@")
    match = re.fullmatch(r"Volume:\s+([0-9.]+)(?:\s+\[MUTED\])?\s*", text)
    if not match or not math.isfinite(level := float(match[1])) or not 0 <= level <= 16:
        raise ValueError("Invalid PipeWire volume response")
    return {"ok": True, "level": level, "muted": "[MUTED]" in text}


def main():
    while header := sys.stdin.buffer.read(4):
        if len(header) != 4 or not 0 < (size := struct.unpack("=I", header)[0]) <= 4096:
            return 1
        data = sys.stdin.buffer.read(size)
        if len(data) != size:
            return 1
        try:
            reply = volume(json.loads(data))
        except (ValueError, OSError, subprocess.SubprocessError) as error:
            reply = {"ok": False, "error": str(error) if isinstance(error, ValueError) else "PipeWire volume control failed"}
        data = json.dumps(reply, separators=(",", ":"), allow_nan=False).encode()
        sys.stdout.buffer.write(struct.pack("=I", len(data)) + data)
        sys.stdout.buffer.flush()
    return 0


if __name__ == "__main__":
    sys.exit(main())
