#!/usr/bin/env python3
"""Firefox-owned, authenticated phone hub. No persistence, HTTP API, or audio."""
import asyncio
from collections import OrderedDict
import contextlib
import hmac
import json
import math
import re
import socket
import struct
import sys
import time
import uuid

from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosed
from volume import volume

LIMIT = 1024 * 1024
OPS = {"PLAY", "SEEK", "SKIP_NEXT", "SKIP_PREVIOUS", "ADD", "PLAY_NEXT", "REMOVE", "MOVE", "VOLUME"}


def identifier(value):
    return isinstance(value, str) and re.fullmatch(r"[A-Za-z0-9_-]{1,80}", value) is not None


def decode(data):
    def invalid(value):
        raise ValueError("Non-finite JSON number")
    return json.loads(data, parse_constant=invalid)


def pairing_addresses(port):
    """A default-route suggestion, not discovery. UDP connect sends no packet."""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            probe.connect(("192.0.2.1", 9))
            address = probe.getsockname()[0]
        return [f"ws://{address}:{port}"] if address not in ("0.0.0.0", "127.0.0.1") else []
    except OSError:
        return []


def read_frame():
    header = sys.stdin.buffer.read(4)
    if not header:
        return None
    if len(header) != 4 or not 0 < (size := struct.unpack("=I", header)[0]) <= LIMIT:
        raise ValueError("Invalid native frame")
    data = sys.stdin.buffer.read(size)
    if len(data) != size:
        raise ValueError("Truncated native frame")
    value = decode(data)
    if not isinstance(value, dict):
        raise ValueError("Expected a native object")
    return value


class Bridge:
    def __init__(self):
        self.peers, self.pending, self.completed = {}, {}, OrderedDict()
        self.latest, self.sampled = None, 0
        self.player_unavailable, self.player_status_clients = "loading", set()
        self.volume = {"available": False}
        self.writing, self.volume_lane = asyncio.Lock(), asyncio.Lock()
        self.changed = asyncio.Event()

    async def emit(self, message):
        data = json.dumps(message, separators=(",", ":"), allow_nan=False).encode()
        if len(data) > LIMIT:
            raise ValueError("Native message too large")
        async with self.writing:
            await asyncio.to_thread(self.write, struct.pack("=I", len(data)) + data)

    @staticmethod
    def write(data):
        sys.stdout.buffer.write(data)
        sys.stdout.buffer.flush()

    async def status(self):
        await self.emit({"type": "status", "phones": len(self.peers)})

    async def send(self, ws, message):
        try:
            text = json.dumps(message, separators=(",", ":"), allow_nan=False)
            if len(text.encode()) > LIMIT:
                await ws.close(1009, "Message too large")
                return
            await asyncio.wait_for(ws.send(text), 2)
        except (ConnectionClosed, TimeoutError):
            await ws.close(1013, "Connection backpressure")

    def state(self, ws):
        if self.latest is None:
            return {}
        return {"snapshot": {**self.latest["snapshot"], "volume": self.volume},
                "sampleAgeMs": min(60000, self.latest.get("sampleAgeMs", 0) + (time.monotonic() - self.sampled) * 1000),
                "oneWayMs": min(1000, ws.latency * 500)}

    async def finish(self, wire, result):
        request = self.pending.pop(wire, None)
        if request is None:
            return
        ws, key, _ = request
        result = {**result, "id": key[1]}
        self.completed[key] = result
        if len(self.completed) > 512:
            self.completed.popitem(last=False)
        await self.send(ws, {"type": "ack", **self.state(ws), "result": result})

    async def read_volume(self):
        try:
            async with self.volume_lane:
                reply = await asyncio.to_thread(volume, {"op": "get"})
                self.volume = {"available": True, "level": reply["level"], "muted": reply["muted"]}
        except Exception:
            self.volume = {"available": False}

    async def command(self, ws, device, command):
        if not isinstance(command, dict) or not identifier(command.get("id")):
            raise ValueError("Invalid command ID")
        if len(json.dumps(command)) > 16384:
            raise ValueError("Command too large")
        key = (device, command["id"])
        if key in self.completed:
            await self.send(ws, {"type": "ack", **self.state(ws), "result": self.completed[key]})
            return
        if any(request[1] == key for request in self.pending.values()):
            return
        ttl = command.get("ttlMs", 0)
        if not isinstance(command.get("op"), str) or command["op"] not in OPS or type(ttl) not in (int, float) or not math.isfinite(ttl) or ttl <= 0:
            raise ValueError("Unsupported or expired command")
        if command["op"] == "VOLUME" and not (
                (set(command) <= {"id", "op", "ttlMs", "delta"} and type(command.get("delta")) is int and command["delta"] in (-5, -2, 2, 5))
                or set(command) <= {"id", "op", "ttlMs"}):
            raise ValueError("Invalid volume command")
        if self.latest is None:
            await self.send(ws, {"type": "ack", "result": {"id": key[1], "ok": False, "error": "Desktop player is not ready"}})
            return
        if len(self.pending) >= 64:
            raise ValueError("Too many pending commands")
        wire = uuid.uuid4().hex
        self.pending[wire] = (ws, key, time.monotonic() + min(8000, ttl) / 1000)
        if command["op"] != "VOLUME":
            # Both helper and extension run on the PC: preserve its local deadline
            # across native-pipe backpressure, without comparing phone clocks.
            await self.emit({"type": "command", "command": {**command, "id": wire, "ttlMs": min(8000, ttl),
                             "expiresAt": time.time() * 1000 + min(8000, ttl)}})
            return
        try:
            async with self.volume_lane:
                if wire not in self.pending or time.monotonic() >= self.pending[wire][2] or ws.close_code is not None:
                    raise ValueError("Volume command expired")
                # Older installed phones send +/-5. Treat both protocol versions
                # as one key step; the actual desktop adjustment is always 2%.
                request = {"op": "adjust", "delta": 2 if command["delta"] > 0 else -2} if "delta" in command else {"op": "mute"}
                reply = await asyncio.to_thread(volume, request)
                self.volume = {"available": True, "level": reply["level"], "muted": reply["muted"]}
            await self.finish(wire, {"ok": True, "volume": self.volume})
            self.changed.set()
        except Exception:
            await self.finish(wire, {"ok": False, "error": "System volume failed; outcome unknown. Do not replay."})

    async def phone(self, ws):
        device = None
        try:
            if ws.request.path != "/v1/ws" or len(self.server.connections) > 16:
                await ws.close(1008, "Forbidden path or connection limit")
                return
            first = await asyncio.wait_for(ws.recv(), 3)
            if isinstance(first, bytes):
                await ws.close(1003, "Binary and audio frames are not supported")
                return
            hello = decode(first)
            device = hello.get("device", "") if isinstance(hello, dict) else ""
            if (not identifier(device)
                    or hello.get("type") != "hello" or not isinstance(hello.get("token"), str)
                    or not hmac.compare_digest(hello["token"].encode(), self.token.encode())):
                await ws.close(1008, "Unauthorized: copy the PC pairing token")
                return
            if device not in self.peers and len(self.peers) >= 8:
                await ws.close(1008, "Eight phones are already connected")
                return
            previous = self.peers.get(device)
            self.peers[device] = ws
            if hello.get("playerStatus") is True:
                self.player_status_clients.add(ws)
            if previous is not None:
                await previous.close(1000, "Reconnected")
            await self.send(ws, {"type": "ready", "protocol": 2, "desktop": self.desktop})
            if self.latest is not None:
                await self.send(ws, {"type": "state", **self.state(ws)})
            elif ws in self.player_status_clients:
                await self.send(ws, {"type": "playerStatus", "reason": self.player_unavailable})
            await self.status()
            async for raw in ws:
                if isinstance(raw, bytes):
                    await ws.close(1003, "Binary and audio frames are not supported")
                    break
                message = decode(raw)
                if not isinstance(message, dict):
                    raise ValueError("Expected an object")
                if message.get("type") == "ping":
                    await self.send(ws, {"type": "pong", "id": message.get("id")})
                elif message.get("type") == "command" and self.peers.get(device) is ws:
                    await self.command(ws, device, message.get("command"))
                else:
                    raise ValueError("Unsupported phone message")
        except (ValueError, TypeError, TimeoutError):
            await ws.close(1008, "Invalid or unauthenticated message")
        except ConnectionClosed:
            pass
        finally:
            self.player_status_clients.discard(ws)
            if isinstance(device, str) and self.peers.get(device) is ws:
                del self.peers[device]
            for wire, (owner, _, _) in list(self.pending.items()):
                if owner is ws:
                    await self.finish(wire, {"ok": False, "error": "Phone disconnected; outcome unknown"})
            await self.status()

    async def broadcast(self):
        while True:
            await self.changed.wait()
            self.changed.clear()
            # Coalesce snapshots while a slow phone drains; never queue old clocks.
            if self.latest is not None:
                await asyncio.gather(*(self.send(ws, {"type": "state", **self.state(ws)})
                                        for ws in list(self.peers.values())))
            else:
                await asyncio.gather(*(self.send(ws, {"type": "playerStatus", "reason": self.player_unavailable})
                                        for ws in list(self.player_status_clients)))

    async def maintenance(self):
        tick = 0
        while True:
            await asyncio.sleep(1)
            for wire, (_, _, deadline) in list(self.pending.items()):
                if time.monotonic() >= deadline:
                    await self.finish(wire, {"ok": False, "error": "Desktop acknowledgement timed out; outcome unknown"})
            tick += 1
            if self.peers and tick % 2 == 0:
                await self.read_volume()

    async def run(self):
        config = await asyncio.to_thread(read_frame)
        if config is None:
            return
        self.token, self.desktop = config.get("token", ""), config.get("desktop", "")
        port = config.get("port")
        if (config.get("type") != "configure" or type(port) is not int or not 1024 <= port <= 65535
                or not isinstance(self.token, str) or not re.fullmatch(r"[a-f0-9]{64}", self.token) or not identifier(self.desktop)):
            raise ValueError("Invalid PC bridge configuration")
        await self.read_volume()
        async with serve(self.phone, "0.0.0.0", port, origins=[None], compression=None,
                         max_size=LIMIT, max_queue=4, write_limit=32768, open_timeout=3,
                         ping_interval=5, ping_timeout=10, close_timeout=1) as self.server:
            await self.emit({"type": "ready", "port": port, "addresses": pairing_addresses(port)})
            tasks = [asyncio.create_task(self.broadcast()), asyncio.create_task(self.maintenance())]
            try:
                while (message := await asyncio.to_thread(read_frame)) is not None:
                    kind = message.get("type")
                    if kind == "state" and message.get("playerUnavailable") in ("missing", "choose", "loading", "song", "player"):
                        self.latest = None
                        self.player_unavailable = message["playerUnavailable"]
                        self.changed.set()
                    if kind in ("state", "ack") and "snapshot" in message:
                        sample = message["snapshot"]
                        if not isinstance(sample, dict) or not isinstance(sample.get("clock"), dict):
                            raise ValueError("Invalid native state")
                        age = message.get("sampleAgeMs", 0)
                        if type(age) not in (int, float) or not math.isfinite(age):
                            raise ValueError("Invalid sample age")
                        self.latest = {"snapshot": sample, "sampleAgeMs": max(0, min(60000, age))}
                        self.sampled = time.monotonic()
                        self.changed.set()
                    if kind == "ack":
                        result = message.get("result", {})
                        if not isinstance(result, dict) or not identifier(result.get("id")) or type(result.get("ok")) is not bool:
                            raise ValueError("Invalid native acknowledgement")
                        await self.finish(result["id"], result)
                    elif kind != "state":
                        raise ValueError("Unsupported native message")
            finally:
                for task in tasks:
                    task.cancel()
                for task in tasks:
                    with contextlib.suppress(asyncio.CancelledError):
                        await task


if __name__ == "__main__":
    try:
        asyncio.run(Bridge().run())
    except (ValueError, OSError, BrokenPipeError):
        print("Music Remote bridge stopped; check configuration or port availability", file=sys.stderr)
        sys.exit(1)
