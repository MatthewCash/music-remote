"""Offline checks for the packaged bridge. Never invokes the real wpctl."""
import asyncio
import json
from pathlib import Path
import sys
import time
import unittest
import subprocess
import struct

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "native"))
import bridge


class Socket:
    close_code = None
    latency = 0

    def __init__(self):
        self.messages = []

    async def send(self, text):
        self.messages.append(json.loads(text))


class Tests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.hub, self.ws = bridge.Bridge(), Socket()
        self.hub.latest = {"snapshot": {"clock": {}}, "sampleAgeMs": 0}
        self.hub.sampled = time.monotonic()
        self.forwarded = []

        async def emit(value):
            self.forwarded.append(value)
        self.hub.emit = emit
        self.original_volume = bridge.volume
        bridge.volume = lambda request: {"level": .6, "muted": False}

    async def asyncTearDown(self):
        bridge.volume = self.original_volume

    async def test_validation(self):
        for value in [None, [], {}, {"id": []}, {"id": 1}, {"id": "ok", "op": []},
                      {"id": "ok", "op": "PLAY", "ttlMs": float("nan")},
                      {"id": "ok", "op": "PLAY", "ttlMs": -1},
                      {"id": "ok", "op": "VOLUME", "ttlMs": 100, "delta": 100},
                      {"id": "ok", "op": "VOLUME", "ttlMs": 100, "sink": "other"}]:
            with self.assertRaises(ValueError):
                await self.hub.command(self.ws, "phone", value)
        self.assertEqual(self.forwarded, [])
        with self.assertRaises(ValueError):
            bridge.decode('{"number": NaN}')

    async def test_volume_is_independent_and_not_replayed(self):
        count = []
        def volume(request):
            count.append(request)
            return {"level": .6, "muted": False}
        bridge.volume = volume
        command = {"id": "up", "op": "VOLUME", "delta": 2, "ttlMs": 8000}
        await self.hub.command(self.ws, "phone", command)
        await self.hub.command(self.ws, "phone", command)
        self.assertEqual(count, [{"op": "adjust", "delta": 2}])
        self.assertEqual(self.forwarded, [])
        self.assertEqual(self.ws.messages[-1]["result"]["volume"]["level"], .6)

    async def test_old_and_new_phone_steps_always_adjust_two_percent(self):
        requests = []
        def volume(request):
            requests.append(request)
            return {"level": .6, "muted": False}
        bridge.volume = volume
        for delta in (-5, -2, 2, 5):
            await self.hub.command(self.ws, "phone", {"id": str(delta), "op": "VOLUME", "delta": delta, "ttlMs": 8000})
        self.assertEqual(requests, [{"op": "adjust", "delta": delta} for delta in (-2, -2, 2, 2)])

    async def test_bounds_and_unknown_ack(self):
        for index in range(64):
            await self.hub.command(self.ws, "phone", {"id": str(index), "op": "PLAY", "ttlMs": 8000})
        with self.assertRaises(ValueError):
            await self.hub.command(self.ws, "phone", {"id": "overflow", "op": "PLAY", "ttlMs": 8000})
        await self.hub.finish("unknown", {"ok": True})
        self.assertEqual(len(self.hub.pending), 64)
        for wire in list(self.hub.pending):
            await self.hub.finish(wire, {"ok": False})
        self.assertEqual(len(self.hub.pending), 0)

    async def test_stale_age_is_not_reset_when_a_phone_joins(self):
        self.hub.latest = {"snapshot": {"clock": {}}, "sampleAgeMs": 20000}
        self.hub.sampled = time.monotonic()
        self.assertGreaterEqual(self.hub.state(self.ws)["sampleAgeMs"], 20000)

    async def test_native_frame_validation_before_listening(self):
        script = str(Path(bridge.__file__))
        for frame in [b"\x01", struct.pack("=I", 1048577), struct.pack("=I", 10) + b"{}",
                      struct.pack("=I", 2) + b"[]", struct.pack("=I", 2) + b"{}"]:
            result = subprocess.run([sys.executable, "-B", script], input=frame, capture_output=True, timeout=5)
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(result.stdout, b"")


if __name__ == "__main__":
    unittest.main()
