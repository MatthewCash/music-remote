"""Opt-in Linux integration test: npm run build, then run with Firefox Developer
Edition (or Nightly) and a Python environment with websockets. Uses a disposable
profile, a mock player, and the real native messaging helper."""
import argparse
import http.server
import json
import os
from pathlib import Path
import shlex
import socket
import subprocess
import sys
import tempfile
import threading
import time
import zipfile

from websockets.sync.client import connect

ROOT = Path(__file__).resolve().parents[1]
ADDON = "music-remote@music-remote.local"
TOKEN = "a1" * 32


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


class Firefox:
    def __init__(self, binary, profile, home, port, log):
        self.port = port
        env = dict(os.environ, HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"),
                   MOZ_NO_REMOTE="1", MOZ_REMOTE_ALLOW_SYSTEM_ACCESS="1")
        self.proc = subprocess.Popen([binary, "--headless", "--no-remote", "--profile", str(profile), "--marionette"],
                                     env=env, stdout=log, stderr=log)
        deadline = time.monotonic() + 15
        while True:
            try:
                self.sock = socket.create_connection(("127.0.0.1", port), timeout=10)
                break
            except OSError:
                if self.proc.poll() is not None or time.monotonic() >= deadline:
                    self.proc.kill()
                    self.proc.wait()
                    raise
                time.sleep(.1)
        self.stream = self.sock.makefile("rb")
        self.receive()
        self.call("WebDriver:NewSession", {"capabilities": {}})
        self.call("Marionette:SetContext", {"value": "chrome"})

    def receive(self):
        prefix = bytearray()
        while (byte := self.stream.read(1)) != b":":
            if not byte:
                raise EOFError("Firefox closed Marionette")
            prefix.extend(byte)
        return json.loads(self.stream.read(int(prefix)))

    def call(self, method, params):
        data = json.dumps([0, 1, method, params]).encode()
        self.sock.sendall(str(len(data)).encode() + b":" + data)
        _, _, error, result = self.receive()
        if error:
            raise RuntimeError(error)
        return result.get("value", result)

    def script(self, script):
        return self.call("WebDriver:ExecuteScript", {"script": script, "args": []})

    def close(self):
        try:
            self.call("Marionette:Quit", {"flags": ["eAttemptQuit"]})
            self.proc.wait(timeout=10)
        except (EOFError, OSError, subprocess.TimeoutExpired):
            if self.proc.poll() is None:
                self.proc.terminate()
                self.proc.wait(timeout=10)
        finally:
            self.stream.close()
            self.sock.close()


def scenario(binary, parent, undo_close):
    with tempfile.TemporaryDirectory(prefix="music-remote-firefox-", dir=parent) as directory:
        root = Path(directory)
        home, profile = root / "home", root / "profile"
        (profile / "extensions").mkdir(parents=True)
        hosts = home / ".mozilla/native-messaging-hosts"
        hosts.mkdir(parents=True)
        helper = root / "host"
        # Use real framing/socket logic but never run system volume subprocesses.
        entry = f"import sys; sys.path.insert(0,{str(ROOT / 'native')!r}); import bridge; bridge.volume=lambda request: {{'level': .5, 'muted': False}}; bridge.asyncio.run(bridge.Bridge().run())"
        helper.write_text(f"#!/bin/sh\nexec {shlex.quote(sys.executable)} -B -c {shlex.quote(entry)}\n")
        helper.chmod(0o700)
        (hosts / "music_remote_bridge.json").write_text(json.dumps({
            "name": "music_remote_bridge", "description": "Test bridge", "path": str(helper),
            "type": "stdio", "allowed_extensions": [ADDON],
        }))
        marionette, bridge = free_port(), free_port()
        while bridge == marionette:
            bridge = free_port()
        prefs = {"xpinstall.signatures.required": False, "extensions.autoDisableScopes": 0, "extensions.enabledScopes": 5,
                 "marionette.port": marionette, "browser.startup.page": 3, "browser.shell.checkDefaultBrowser": False,
                 "browser.aboutwelcome.enabled": False}
        (profile / "user.js").write_text("".join(f'user_pref("{key}", {json.dumps(value)});\n' for key, value in prefs.items()))

        class Fixture(http.server.BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def do_GET(self):
                self.send_response(200)
                self.send_header("Content-Type", "text/html")
                self.end_headers()
                self.wfile.write(b"<title>Music Remote test player</title>")

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Fixture)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        origin = f"http://127.0.0.1:{server.server_port}"
        url = origin + "/song"
        extension = ROOT / "build/extension/firefox"
        with zipfile.ZipFile(profile / "extensions" / (ADDON + ".xpi"), "w") as xpi:
            for path in extension.iterdir():
                data = path.read_bytes()
                if path.name == "manifest.json":
                    data = data.replace(b"https://music.youtube.com", b"http://127.0.0.1")
                if path.name == "target-tab.js":
                    data = data.replace(b"https://music.youtube.com", origin.encode())
                    data = data.replace(b"`${YTM}/*`", b"'http://127.0.0.1/*'")
                if path.name == "adapter.js":
                    data = b'''export function pageAdapter() {
                      const page = window.fixture ??= { generation: crypto.randomUUID(), sequence: 0 };
                      return { snapshot: { items: [], revision: "test", clock: {
                        generation: page.generation, sequence: ++page.sequence, sampledAt: Date.now(),
                        playing: false, position: 0, duration: 1000, speed: 1 } }, results: [] };
                    }'''
                xpi.writestr(path.name, data)
            # Exercise the 0.2.8 upgrade without a marker in the Undo Close case.
            xpi.writestr("test.html", '<title>Music Remote test driver</title><script src="test.js" type="module"></script>')
            if undo_close:
                xpi.writestr("test.js", f'''
                  await browser.storage.local.set({{
                    listening: true, desktop: "fixture", bridgeToken: {json.dumps(TOKEN)}, port: {bridge}
                  }});
                ''')
            else:
                xpi.writestr("test.js", f'''
              for (let attempt = 0; attempt < 50; attempt++) {{
                const tab = (await browser.tabs.query({{url: 'http://127.0.0.1/*'}})).find(tab => tab.url === {json.dumps(url)});
                if (tab) {{
                  const response = await browser.runtime.sendMessage({{
                    type: 'connect', tabId: tab.id, bridgeToken: {json.dumps(TOKEN)}, port: {bridge}
                  }});
                  if (!response?.ok) throw Error(response?.error);
                  break;
                }}
                await new Promise(resolve => setTimeout(resolve, 100));
              }}
            ''')

        def probe():
            deadline = time.monotonic() + 15
            error = None
            while time.monotonic() < deadline:
                try:
                    with connect(f"ws://127.0.0.1:{bridge}/v1/ws", open_timeout=1, close_timeout=1) as peer:
                        peer.send(json.dumps(dict(type="hello", token=TOKEN, device="fixture-phone")))
                        assert json.loads(peer.recv(timeout=1))["type"] == "ready"
                        state = json.loads(peer.recv(timeout=1))
                        assert state["type"] == "state"
                        return state["snapshot"]["clock"]["generation"]
                except (OSError, TimeoutError) as exc:
                    error = exc
                    time.sleep(.2)
            raise RuntimeError("Bridge did not publish a player snapshot") from error

        with (root / "firefox.log").open("w+") as log:
            browser = None
            try:
                browser = Firefox(binary, profile, home, marionette, log)
                browser.script(f'''
                  const w = Services.wm.getMostRecentWindow("navigator:browser");
                  w.gBrowser.selectedTab = w.gBrowser.addTrustedTab({json.dumps(url)});
                ''')
                browser.script(f'''
                  const w = Services.wm.getMostRecentWindow("navigator:browser");
                  const uuids = JSON.parse(Services.prefs.getStringPref("extensions.webextensions.uuids"));
                  w.gBrowser.selectedTab = w.gBrowser.addTrustedTab("moz-extension://" + uuids[{json.dumps(ADDON)}] + "/test.html");
                ''')
                old = probe()
                browser.script('''
                  const w = Services.wm.getMostRecentWindow("navigator:browser");
                  const tab = Array.from(w.gBrowser.tabs).find(t => t.linkedBrowser.currentURI.spec.endsWith("/test.html"));
                  w.gBrowser.removeTab(tab, {animate:false});
                ''')
                if undo_close:
                    browser.script(f'''
                      const w = Services.wm.getMostRecentWindow("navigator:browser");
                      const tab = Array.from(w.gBrowser.tabs).find(t => t.linkedBrowser.currentURI.spec === {json.dumps(url)});
                      w.gBrowser.removeTab(tab, {{animate:false}});
                    ''')
                browser.close()
                browser = Firefox(binary, profile, home, marionette, log)
                if undo_close:
                    browser.script('''
                      const w = Services.wm.getMostRecentWindow("navigator:browser");
                      w.gBrowser.addTrustedTab("about:blank");
                      w.document.getElementById("History:UndoCloseTab").doCommand();
                    ''')
                else:
                    # Startup can restore the tab lazily. Focus it as a user would.
                    browser.script(f'''
                      const w = Services.wm.getMostRecentWindow("navigator:browser");
                      const tab = Array.from(w.gBrowser.tabs).find(t => t.linkedBrowser.currentURI.spec === {json.dumps(url)});
                      if (tab) w.gBrowser.selectedTab = tab;
                    ''')
                assert probe() != old, "Expected state from the restored document without rebinding"
                print("PASS:", "Ctrl+Shift+T after restart" if undo_close else "automatic startup restore", flush=True)
            except Exception:
                output = (root / "firefox.log").read_text()
                print(output[-6000:], file=sys.stderr)
                raise
            finally:
                if browser and browser.proc.poll() is None:
                    browser.close()
                server.shutdown()
                server.server_close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--firefox", default="firefox-devedition")
    parser.add_argument("--temp-dir", default=None)
    args = parser.parse_args()
    for undo_close in (True, False):
        scenario(args.firefox, args.temp_dir, undo_close)
