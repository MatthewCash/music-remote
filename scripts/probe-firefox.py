#!/usr/bin/env python3
"""Exercise actual Firefox extension WebSocket in a fresh disposable profile, never the user's profile.

Usage: FIREFOX_BINARY=/path/to/firefox nix shell nixpkgs#geckodriver -c python3 scripts/probe-firefox.py
"""
from pathlib import Path
import json
import os
import socket
import subprocess
import time
import urllib.request
from zipfile import ZipFile

root = Path(__file__).resolve().parent.parent
work = root / "build/firefox-probe"
work.mkdir(parents=True, exist_ok=True)
source = root / "build/extension/firefox"
if not (source / "manifest.json").is_file():
    raise SystemExit("Run npm run build first")
manifest = json.loads((source / "manifest.json").read_text())
manifest["host_permissions"].append("http://192.168.0.45:9863/*" if os.environ.get("PROBE_PERMISSION_PORT") else "http://192.168.0.45/*")
package = work / "probe.xpi"
with ZipFile(package, "w") as archive:
    for path in source.iterdir():
        if path.is_file():
            archive.writestr(path.name, json.dumps(manifest) if path.name == "manifest.json" else path.read_bytes())
with socket.socket() as probe:
    probe.bind(("127.0.0.1", 0))
    port = probe.getsockname()[1]
log = (work / "webdriver.log").open("w")
process = subprocess.Popen(["geckodriver", "--port", str(port), "--allow-system-access", "--profile-root", str(work)], stdout=log, stderr=subprocess.STDOUT)
base = f"http://127.0.0.1:{port}"
def request(method, path, body=None):
    req = urllib.request.Request(base + path, method=method, data=json.dumps(body).encode() if body is not None else None,
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=60) as response:
        return json.load(response)["value"]
session = None
try:
    for attempt in range(100):
        try:
            request("GET", "/status")
            break
        except OSError:
            time.sleep(0.1)
    options = {"args": ["-headless"]}
    if os.environ.get("FIREFOX_BINARY"):
        options["binary"] = os.environ["FIREFOX_BINARY"]
    result = request("POST", "/session", {"capabilities": {"alwaysMatch": {"moz:firefoxOptions": options}}})
    session = result["sessionId"]
    prefix = f"/session/{session}"
    request("POST", prefix + "/moz/addon/install", {"path": str(package), "temporary": True})
    request("POST", prefix + "/moz/context", {"context": "chrome"})
    uuids = request("POST", prefix + "/execute/sync", {"script": "return JSON.parse(Services.prefs.getStringPref('extensions.webextensions.uuids'));", "args": []})
    uuid = uuids[manifest["browser_specific_settings"]["gecko"]["id"]]
    request("POST", prefix + "/moz/context", {"context": "content"})
    request("POST", prefix + "/url", {"url": f"moz-extension://{uuid}/popup.html"})
    token = (root / "build/device-test-token").read_text().strip()
    script = """
const done = arguments[arguments.length - 1];
const token = arguments[0];
(async () => {
  const granted = await browser.permissions.contains({origins:['http://192.168.0.45/*']});
  const socket = new WebSocket('ws://192.168.0.45:9863/v1/ws');
  let finished = false;
  const finish = value => { if (finished) return; finished = true; clearTimeout(timer); socket.close(); done({granted,...value}); };
  const timer = setTimeout(() => finish({error:'WebSocket timed out'}), 6000);
  socket.onopen = () => socket.send(JSON.stringify({type:'hello',token,desktop:'firefox-probe'}));
  socket.onmessage = event => { const message = JSON.parse(event.data); if(message.type==='ready') finish({ready:true,protocol:message.protocol}); };
  socket.onerror = () => finish({error:'WebSocket network error'});
  socket.onclose = event => finish({closeCode:event.code,reason:event.reason});
})();
"""
    result = request("POST", prefix + "/execute/async", {"script": script, "args": [token]})
    print(json.dumps(result, indent=2))
    (work / "result.json").write_text(json.dumps(result, indent=2))
finally:
    if session:
        try: request("DELETE", f"/session/{session}")
        except OSError: pass
    process.terminate()
    process.wait(timeout=10)
    log.close()
