# Music Remote

Three small parts: a **Morphe YouTube Music patch**, a **browser extension**, and a **Firefox-owned Python bridge**. No database, HTTP API, discovery service, audio streaming, or always-running desktop service.

```text
Phone A (patched YTM) → Python PC bridge ↔ Firefox extension ↔ music.youtube.com
Phone B (patched YTM) ↗       ↕
                       PipeWire volume
```

The desktop is authoritative. Each phone keeps its normal native player and queue UI; Remote mode routes supported native actions to the desktop instead of playing on the phone. Two or more phones (up to eight configured) can control the same tab simultaneously. Local mode restores the phone UI without automatically starting audio or stopping the desktop.

On app launch, a configured phone briefly checks the desktop. If it is online and actively playing, the app switches to Remote automatically; if it is paused or unreachable, the app stays in Local. A manual mode change cancels the startup check.

While Remote mode is active, including in the background, newly started phone media playback pauses the desktop. The desktop is not automatically resumed. Android reports audio usage rather than reliably identifying every app, so media-classified sounds can also trigger this; it cannot work while the service is stopped or the desktop is unreachable.

While the app is visible, Remote mode keeps the screen awake during connected desktop playback (including buffering). Pausing, disconnecting, or switching to Local clears the remote screen-on request. Backgrounding the app allows normal screen timeout; manual locking is never overridden.

Skip-button appearance and accessibility labels follow the desktop connection rather than the local queue. Rotation-lock settings are never changed.

The native artwork carousel uses remote queue rows and the desktop’s current index, including distinct neighboring covers. Native page selections send the selected row’s stable identity to the desktop; programmatic index updates do not send playback commands. No swipe events are intercepted, and Local mode retains its original queue and pager behavior.

Carousel pages load bounded, per-row cleaned covers and retain each cover’s aspect ratio while dragging, rather than switching to the phone’s video framing. Selecting a known queue row immediately presents that song with a loading indicator until its command is acknowledged. Old snapshots and older acknowledgements cannot undo a newer pending selection; errors, disconnection, and timeouts restore authoritative desktop state without starting local playback.

Incomplete metadata samples retain a previously known title for that video; unknown titles display “Loading…” instead of a content ID. This is enforced on the phone as well as in the extension. Mini-player labels remain plain, non-interactive text so native taps and vertical expansion gestures reach the parent; browse links are retained in the full player. Remote covers suppress only their competing native thumbnail requests, never a drawing pass, and unchanged aspect ratios do not request layout again.

### Desktop system volume

With the Linux bridge installed, hardware volume buttons in the foreground Android player control the desktop's **default PipeWire output**, not YTM's per-player level. Steps are 2 percentage points, capped at 100%; a volume-mute key toggles mute. There are no volume toast popups; errors appear in connection settings instead. Local mode delegates keys normally. Remote mode never falls back to changing tablet/phone volume. Lock-screen/background hardware keys are not intercepted. The updated PC bridge also translates older phones' ±5 requests into 2-point steps; after updating the bridge, fully restart Firefox.

`native/bridge.py` uses Python and `websockets`, bounded native-messaging JSON on stdin/stdout, and one authenticated WebSocket listener (`0.0.0.0:9863/v1/ws` by default). Firefox launches it through `connectNative("music_remote_bridge")`; it exits when Firefox closes stdin. It imports the small `native/volume.py` implementation for allowlisted default-output get/adjust/mute operations with fixed `wpctl` arguments and timeouts. Volume never enters YTM's page. Acknowledged volume is separate from the media clock, and cached request IDs are not applied twice.

The helper gives only its `wpctl` subprocess a bundled PipeWire client configuration with `media.category = Manager`. This permits output-volume writes from Firefox's Nixpak/Flatpak sandbox; ordinary sandbox audio access can read volume while silently ignoring writes. Firefox's own PipeWire permissions and environment are unchanged. Deploy the updated bridge and fully restart Firefox to apply this fix; no phone update is needed.

## Status

The full patch bundle builds without GitHub credentials. Generated artifacts:

- `build/music-remote.mpp` — importable Morphe patch bundle.
- `build/music-remote-test.apk` — signed, isolated test app (`app.morphe.remote.music`) for experiments, installed alongside the existing app with permission. The tablet's normal Morphe YTM package carries the same patches in place; the isolated app is not required.

Validated against the original YouTube Music **9.20.53** APK: patch application, SDK DEX verification, cross-DEX hierarchy checks, resource assembly, and APK signing all pass. On a connected Galaxy S22, the top toggle, settings page, native metadata/queue, play/seek command push, collapsed/expanded clocks, optimistic seeking during a deliberately delayed acknowledgement, and a replacement queue after selecting a new song pass a metadata-only WebSocket smoke test. Returning to Local restores native local metadata. The existing Morphe app was not replaced.

The reverse transport is tested with the actual Android Java client against the Python native host. Earlier live-device tests used the previous phone-listener transport and do not validate the new connection direction. **Full live-browser playback and simultaneous multi-phone hardware testing are still pending**; a synthetic fixture does not establish every private YTM API path.

### Tablet layout (experimental)

**Tablet split layout** and **Desktop remote** are independent, opt-in patches. Select either, both, or neither. Layout-only keeps normal local playback and adds no desktop controls/listener. Remote-only retains YTM's normal layout. With both selected, remote control uses the two-pane layout.

In a window at least 840×600dp, **Tablet split layout** keeps native browsing/navigation on the left and the native player/queue/engagement panels on the right once a song is initialized. Navigating between browsing pages keeps the player expanded. Narrow windows retain the normal layout. The implementation targets the native layout ABI in YTM 9.20.53; it is not a general tablet-layout patch for other versions.

Both patches also add **Morphe → Player → Lyrics → Auto-open lyrics**, off by default. When enabled, the native lyrics control is tapped once each time a track starts while the player sheet is open, or in the split layout where the player is always visible. It works for local and remote playback, does not reopen a panel you closed for the current track, and opens again on the next track or after leaving and returning to the player screen. It clicks the same native control as the user; it does not change playback, queue, or panel state directly.

On a weak connection, automatic lyrics lookups retry transient failures up to six times for the current track. A timeout is not cached as “no lyrics found.” Playback does not wait for lyrics.

**Known failing remote path:** changing the desktop track updates title/artwork/queue, but the lyrics panel and some action-row details can retain the previous local track. Earlier queue-tap lyrics checks exercised local playback and do not establish remote lyrics correctness. Do not treat remote lyrics identity or timed highlighting as verified.

### Car auto-save (experimental)

Select **Car auto-save** alongside **Tablet split layout** when patching 9.20.53. Keep **Desktop remote** unselected for a local-only car install. With **Morphe → Player → Downloads → Download mode → Download in-app** enabled, the Morphe Downloads screen has an **Auto-save status** shortcut; it is also available directly under **Morphe → Player**.

While auto-save is enabled, the app checks the signed-in account’s recent History on launch or resume and during scheduled download jobs, without opening the History screen. Successful checks are spaced at least 30 minutes apart; Android controls when background jobs can run. The native browse client must be initialized, so open the app after a restart if background checks haven’t resumed. **Auto-save status** shows when recent History last synced. The manual History scan still loads older pages.

Auto-save fills up to **2,000 saved tracks**, subject to storage, without trimming an existing collection. For a hands-off scan, tap **Scan older YouTube Music history** in **Auto-save status**, then open YouTube Music’s **History** and leave it visible. To fill gaps without Takeout, tap **Scan Liked Music or a saved playlist**, then open one from Library and leave it visible. Repeat for other playlists as needed. The scan stops when it finds 2,400 candidates, leaves the list, or runs out of pages. With auto-save enabled, fresh online Home responses also contribute up to 120 identified music tracks per feed. The queue mixes in one Home suggestion per four history, liked, or playlist tracks, skipping duplicates. Home-only suggestions do not trigger rotation at the goal.

**Rotate stale playlist downloads** is off by default. At the goal, it can swap out at most one playlist-only auto-save per week, after 90 days without a recorded offline play and only after a replacement finishes saving. It leaves pre-existing downloads, manual downloads, known history, scanned likes, and tracks in the native offline queue alone. It skips rotation while the separate Morphe offline player is active. Retired tracks stay out of the auto-save queue for 180 days.

Auto-save fills the library with up to three simultaneous song downloads, sharing the same storage limit. Lyrics lookups run separately, so saved audio can be ready before its lyrics. Rotation still downloads one replacement at a time.

For better selection across your full history, export **YouTube and YouTube Music → history** as JSON from Google Takeout, extract `watch-history.json`, and import it in **Auto-save status**. It deduplicates video IDs and cycles through repeat favorites, newest listens, and tracks not played in 90 days in roughly a 50/30/20 mix when all three lists have candidates. A track earns only one favorite vote per listening day, so looping it in one session doesn't flood the queue. Mixed YouTube history entries that cannot be identified as music are skipped. Older pages are not fetched in the background; reaching 2,000 depends on available history, playable tracks, and storage.

Auto-save is off by default. When enabled, Android can schedule it on metered or unmetered networks. It stops adding tracks around 25 GB of catalogue audio and reserves 15 GB of available space; it does not delete existing downloads. The status shows completed tracks, queue remainder and current transfer progress.

Each track is fetched as 32 parallel HTTP range requests. googlevideo rate-limits a single connection to a few tens of KB/s, so one stream per track made a 4 MB song take minutes; splitting the file across connections raises the same track to roughly 1–1.5 MB/s on the same link. If a server refuses ranges, the transfer falls back to one stream.

Car auto-save preserves the native Home layout. If live Home stalls, the patch filters songs out of a saved native Home response, keeping playable tiles in their original shelves where possible. A shelf whose tracks are all missing locally is removed rather than shown with dead tiles. It also checks the previous playable response and uses it if it offers more saved tracks. It never generates a replacement shelf. If neither response matches the local library, there are no offline tiles to show; other saved songs remain in Morphe Downloads. Successful live responses restore the regular feed without interrupting local playback.

Saved tracks keep the stock player and queue. Downloads save album metadata, square cover art, and lyrics when available. Offline Home uses saved covers for thumbnail URLs that match a downloaded track. Open Lyrics once on an online track to cache the original action and panel. Offline playback then uses that same panel, with saved timing or the existing lyrics cache and a plain-text fallback. `python3 scripts/car-lyrics-backfill.py TABLET_SERIAL` can add exact LRCLIB timed matches to existing test-app downloads over USB without downloading audio again.

For the tablet Wi-Fi test, run `bash scripts/car-wifi-throttle.sh on`, `off`, or `status` from the repository. `on` sets the 1 KiB/s download cap; `status` shows both the Android setting and the actual Wi-Fi traffic filter. If Wi-Fi reconnects and the filter disappears, run `on` again to reapply it.
The app does not read the cap setting. To test the fallback on an already-loaded Home, turn the cap on and pull to refresh so there is a real request to slow down. Once offline Home is showing, it stays until a fresh live Home response arrives.

`scripts/tablet-fixture.mjs` is legacy phone-listener test tooling, incompatible with the reverse transport. Do not run it against an active desktop session.

With the isolated app already displaying the split, `python3 scripts/tablet-layout-smoke.py TABLET_SERIAL local` (or `remote`) checks the native player and browse toolbar/navigation bounds without changing playback. Local and Remote bounds checks pass on the SM-X518U; Library and artist navigation were also exercised in Local mode. These geometry checks do not test lyrics identity.

## Browser extension

Build requirements: Node.js 22+ and npm. Run `npm ci`, then `npm run build`. TypeScript sources live in `extension/`; esbuild writes browser-ready JavaScript to stable `build/extension/firefox/` and `build/extension/chromium/` directories. Do not load the source directory directly. `npm run check` type-checks sources; `npm test` builds and tests the compiled code. `npm run package:extension` also creates `build/extension/firefox.zip`, `firefox.xpi`, and `chromium.zip` (packaging requires Python 3). The current manifest version is `0.2.9`.

**Firefox 140+:** open `about:debugging#/runtime/this-firefox`, choose **Load Temporary Add-on**, and select `build/extension/firefox/manifest.json` (or the generated Firefox ZIP/XPI). This unsigned development add-on is removed on browser restart; normal persistent installation requires Mozilla signing. If Firefox reports that the selected file cannot be read, copy/extract the Firefox package into Downloads and select it there—sandboxed browsers may not have access to the project directory. Do not change broad filesystem permissions.

Port/token fields autosave on every input and are restored when the popup reopens. Drafts do not change active connections until **Listen** is clicked. Use **Open settings in a tab** for a stable configuration page that still controls the original YouTube Music tab. **Stop listening** closes the helper and all phone connections, keeping pairing settings for later.

**Connect** initializes already-open YouTube Music tabs without requiring a reload. The status at the bottom updates live with connected-phone counts or desktop adapter/network errors. A song must be open on the desktop so its native player and queue APIs exist.

Firefox remembers the selected tab across normal session restore and **Ctrl+Shift+T**. If listening was already enabled but there is no saved tab marker (including after upgrading), the extension automatically selects the only open YouTube Music tab. If it can’t identify a unique target, it asks you to choose. With an established target, the sole-tab fallback is enabled by default for new selections, but can be disabled and never crosses Firefox containers. It can still select a different YouTube Music session in the same container. While waiting for the tab or player, the bridge keeps paired phones connected but does not route media commands. Phone pairing is retained.

Upgrade the native bridge for immediate player-state invalidation, and update the Android patch to see the specific PC/player status on the phone. Older Android clients remain compatible. To test restore in disposable Firefox profiles against the real bridge, run `npm run build` and `python3 test/firefox-restore.test.py --firefox /path/to/firefox-devedition` (Linux; Python needs `websockets`).

The extension suppresses YTM's “Are you still listening?” inactivity timeouts on desktop tabs, including after track navigation. A fallback confirms only the specific YTM inactivity prompt while playback is active; it never calls play to undo a pause. Deliberate desktop/tablet/media-key pauses remain pauses. This does not defeat browser suspension, sleep, or future changes to YTM's private APIs. After updating, reload the extension and YTM tab (or click **Connect** for an already-open tab).

**Pairing (Firefox/Linux is the packaged target):**

1. Install and register the PC bridge, then fully restart Firefox.
2. Open a song at `https://music.youtube.com/`, open the extension, and choose **Listen and control selected tab**. The extension generates the shared PC token.
3. In the extension, check **PC address for pairing** (the bridge suggests its default-route address; edit it for another LAN/VPN interface) and click **Show pairing QR**.
4. On each patched phone, long-press the remote icon (or open **Morphe → Player → Desktop remote → Connection settings**), choose **Scan pairing QR**, allow camera access, then scan and confirm the PC address. Enable Remote in the top bar. Manual `ws://PC_ADDRESS:9863` and token entry remains available.

QR generation/decoding is entirely local, using bundled QRCode/ZXing libraries, with no image upload, Play Services, or separate scanner app. Camera access is requested only when scanning, and released when the scanner is backgrounded or closed. The scanner is not exported to other apps. A QR contains the PC's shared secret and grants desktop control: don't share screenshots or scan untrusted codes. Editing connection fields or stopping the listener hides the displayed QR. It is not a one-time or expiring token; rotate the PC token to revoke it.

Both phones use the same PC address/token, with independent device UUIDs. Old phone-listener tokens are deliberately not reused. **Both the app and extension must be updated.** Phones reconnect while Remote mode is enabled; uncertain commands are never automatically replayed. Android's foreground notification keeps the outbound connection alive. Local mode stops it without affecting other phones.

Firefox and the selected YTM tab must remain open. If the PC firewall blocks the listener, allow the configured port (default 9863) only from trusted devices or a private VPN. No cloud discovery or NAT traversal. `wss://` requires an external trusted TLS terminator; the built-in bridge serves plain WS only. Chromium output is generated, but its native-host registration/extension ID is not packaged or validated.

If the phone uses a Tailscale exit node that routes local-network traffic through the VPN, pair with the PC’s stable Tailscale IP or hostname rather than its LAN IP. An unreachable LAN URL can otherwise look like a broken bridge after a restart even when Firefox is listening. The same PC/token works over either route; changing the URL does not require changing VPN settings or re-pairing credentials.

### Nix / declarative Firefox installation

The flake exports `packages.<system>.firefox-extension` (also `default`) for x86_64/aarch64 Linux and aarch64 macOS. It uses the locked npm dependencies, type-checks and compiles the TypeScript, runs the extension-only tests without network access, and installs a reproducible unsigned XPI. Android sources/builds, vendor checkouts, pairing tokens, signing keys, and browser profiles are excluded from the package source. No Android SDK/JDK is needed.

Linux exports `packages.<system>.bridge`, with Python/websockets/WirePlumber in its closure and a native-host manifest allowing only this extension ID. Register it using `programs.firefox.nativeMessagingHosts = [ inputs.music-remote.packages.${system}.bridge ];` in Home Manager, or the equivalent Firefox wrapper argument if wrapped manually. The old standalone `volume-helper` package is retained for compatibility, but is not used by the new extension.

From a Git checkout containing the committed flake and extension sources:

```sh
nix build .#firefox-extension
nix flake check
```

The XPI is `result/share/mozilla/extensions/music-remote@music-remote.local.xpi`. The package also exposes `.addonId`, `.xpiPath`, and a ready-made `.policy` with `force_installed`, a store-backed `file://` URL, and automatic external updates disabled.

To use a local Git checkout as an input, add this to the consuming flake's `inputs` and replace the path with your checkout:

```nix
music-remote = {
    url = "git+file:///absolute/path/to/music-remote";
};
```

In the Firefox policy configuration, add this **inside the existing `ExtensionSettings` set**, keeping the other extensions. This example assumes `inputs` and `pkgs` are in scope:

```nix
"music-remote@music-remote.local" =
    inputs.music-remote.packages.${pkgs.stdenv.hostPlatform.system}.firefox-extension.policy;
```

Persistent installation of this unsigned XPI requires a Firefox edition that honors `xpinstall.signatures.required = false`, such as Developer Edition. Enterprise policy alone does **not** bypass Mozilla signing requirements on regular Firefox. If you sandbox Firefox, make the package available through the Firefox configuration's Nix closure rather than exposing the project directory. Restart Firefox after applying the configuration; inspect `about:policies` for installation errors. The NixOS equivalent is assigning the same `.policy` to `programs.firefox.policies.ExtensionSettings."music-remote@music-remote.local"`.

**Local source safety:** use a committed Git checkout for a `git+file` input, or use the URL of a published Git repository. Do not point a raw `path:` input at a populated checkout: Nix snapshots that directory before package source filtering, which can copy private generated files into the Nix store. To update a local Git input, commit the changes and update the input in the consuming flake's lock file.

To test uncommitted changes, `python3 scripts/export-nix-source.py` creates a source-only flake at `build/nix-source/`. If the consuming flake uses that directory as a `path:` input, re-export and update its lock file after changing extension or helper sources:

```sh
python3 scripts/export-nix-source.py
nix flake update music-remote --flake /absolute/path/to/your/config
```

Apply the configuration yourself, then fully restart Firefox. Exporting/updating/building does not activate the configuration. New phones enter the same PC URL/token in their own connection settings. Keep pairing secrets out of Nix configuration and the store.

**Versioned policy updates:** version `0.2.1` adds QR pairing and upgrades older policy installations. Firefox skips policy upgrades when manifest versions are equal, even if the store URL changed; future declarative releases need a version bump.

## Morphe patch build

Requirements: Python 3, Git, JDK 21, Bash, and network access for public source/build dependencies. On NixOS, use `nix shell` for missing tools. No GitHub credentials are required.

```sh
python3 android/build.py
```

The build script uses the exact source revisions in `android/upstream.json` and `android/build-dependencies.json`, builds Morphe's plugin/patcher/libraries/smali/resource dependencies from public sources, and downloads checksum-verified Android SDK 36 prerequisites. SDK, Gradle cache, and temporary files stay under this project's ignored `build/` directory rather than filling a small system tmpfs. Android launch-script shebangs are fixed for NixOS. Java 17 bytecode compatibility is preserved while compiling with JDK 21.

The underlying installer validates all modification anchors before writing upstream files. Neither script silently discards changed checkouts. For an updated overlay, use a fresh checkout with `MUSIC_REMOTE_BUILD_DIR=/absolute/path/to/vendor/fresh-build` rather than overwriting local work. Import `build/music-remote.mpp` in Morphe Manager and select **Desktop remote** when patching an **original, unmodified** YouTube Music APK. Already-patched APKs are intentionally rejected. Existing native Jam hooks are automatically included as a dependency; its extra settings and bottom bar are removed. Do not enable or pair the separate Jam companion.

The ignored `vendor/morphe-patches/`, `vendor/morphe-build/`, and `vendor/morphe-ws/` directories are older research/build checkouts, not the current build input. The build now uses `vendor/morphe-tablet/`. Canonical extension sources are in `android/overlay/`; native hook edits are in `android/install.py`.

### Build an isolated test APK

```sh
python3 android/build.py :patches:validateDesktopRemote \
  -PremoteApk=/absolute/path/original-ytm.apk \
  -PremoteOutput=/absolute/path/to/this/project/build/music-remote-test-unsigned.apk
python3 android/sign-test.py
```

The validation task applies this patch plus GmsCore support, ad removal, and background playback, and verifies generated DEX files before assembling. The signing script uses an ignored project-local development keystore, **not a release key**. Install `build/music-remote-test.apk` only with the device owner's permission; it can coexist with the normal Morphe package. Never uninstall the original app merely to resolve a signing mismatch.

The validation task selects both new patches by default. Add `-PremoteFeatures=layout`, `remote`, `neither`, `jam`, or `integrated` (with `-PremoteOutput=...`) to validate other selections. `integrated` combines **Desktop remote**, **Tablet split layout**, and **Car auto-save**, matching the tablet's normal Morphe YTM install; it is not installed by the validation task. `MUSIC_REMOTE_BUILD_DIR=/absolute/path/to/vendor/morphe-lyrics python3 android/validate-patch-matrix.py` builds the supported combinations, checks presence/absence of native hooks, listener services, and the shared auto-open lyrics hook, and runs SDK DEX verification. It never installs the APKs. For an existing installation that used the formerly combined patch, select **both Desktop remote and Tablet split layout** when rebuilding to retain both features.

`scripts/device-ws-smoke.mjs` and `scripts/probe-firefox.py` target the retired phone listener and are not reverse-transport validation. **ADB is not required for normal operation.**

## Synchronization

- Desktop clock samples carry millisecond position/duration, play/pause/buffering state, speed, generation, and monotonically increasing sequence numbers.
- Persistent authenticated WebSockets carry commands immediately in either direction. Playback/media events and native queue-store subscriptions push new samples; the Android UI is updated by a callback, not a polling loop. A slow 10-second desktop anchor repairs missed events, and ping/pong heartbeats detect lost sockets. Android extrapolates its native clock between samples.
- Snapshot age and smoothed half-round-trip network delay compensate transport latency. No matching phone/desktop wall clocks are required. Command expiry uses remaining TTL, not cross-device timestamps.
- Stale clock samples cannot rewind state. Paused/buffering samples do not advance time. Closed/unresponsive sockets freeze the phone's clock, and samples older than 15 seconds stop extrapolating even if a socket remains alive. Remote mode stays fenced against local audio; heartbeats keep paused sessions controllable.
- A seek projects the requested position immediately and masks pre-acknowledgement samples. Only the matching acknowledgement resolves it; an older seek cannot undo a newer gesture. Failures/timeouts reconcile explicitly instead of falling through to local playback.
- All phones receive the final desktop state after commands. Play/pause, seek, skip, select, remove, move, and enqueue acknowledgements wait for observed native desktop state, rather than merely reporting method dispatch.
- Remote mode has a single presentation owner: the PC bridge. An existing Jam companion configuration is retained, but its polls pause and late companion publications are ignored while Remote is active. They cannot clear the remote clock, restore local artwork, or replace the queue. Native label writes remain tied to desktop metadata even after the native song model resolves.
- Queue revisions reject simultaneous stale edits; stable row IDs distinguish duplicates. Commands have bounded lifetimes and cached acknowledgements. Unknown outcomes are reported, not silently replayed.
- Native queue updates use fresh list snapshots so YTM's adapter can diff changes. During desktop SPA navigation, the current row must match the actual player video, even if the old queue index has not caught up. A pending replacement queue shows the new current track immediately and fills in the queue when its store updates.

This is **latency-compensated UI synchronization, not sample-exact synchronization**. State-change visibility depends on network latency, buffering, Android scheduling, and browser background-tab throttling. The desktop remains the only audio output.

## Supported paths and limitations

Implemented: play/pause, track selection, native playlist/album Play endpoints (including playlist context, index, and playback parameters), next/previous, seek, play next, enqueue, queue removal/reordering, native now-playing/queue mirroring, multi-phone fan-out, and local/remote switching. Playlist Play requires both the updated Android patch and extension; rebuild/reload the extension after updating the app.

YouTube Music's private web APIs and Morphe's version-specific hooks can change. Unknown queue renderer shapes disable queue editing and surface a warning, but current-track metadata/clock remain synchronized instead of freezing. The native phone bridge may need its player initialized by opening a song once before mirroring. The top switch and shared full/miniplayer clock hooks are verified on 9.20.53 but need validation on other APK layouts. Whole-playlist/album enqueue actions, shuffle/repeat/volume routing, every search/context-menu variant, lock-screen/Bluetooth controls, suggested/autoplay queue edits, queue-source headers, and exact buffering UI parity are **not yet guaranteed**; they require additional native command coverage and testing. Do not assume complete local-mode parity until those paths are verified.

## Security

- The PC generates a shared 256-bit pairing token, sent in the first WebSocket authentication frame, never a URL or YTM-page payload. It is stored in Android app-private preferences and extension storage. Rotating it and clicking Listen revokes every phone until re-paired.
- Only the PC exposes a listener. No proxy, arbitrary file, media, or streaming endpoints exist. Browser Origins are refused; the extension needs no LAN host permissions.
- Binary/audio frames, normal website origins, oversized messages, and unauthenticated clients are rejected. Reconnects never replay unacknowledged commands.
- Built-in transport is **unencrypted WebSocket (WS)**, so tokens and metadata are visible to a hostile LAN. Use only trusted LAN or an encrypted private VPN. Do not expose the PC port to the public internet. This is not internet-hardened.
- Up to eight authenticated phones, 16 open handler connections, 1 MiB frames, 64 pending commands, and 512 cached outcomes are allowed. IDs are namespaced per device. Cache lifetime is the helper process: phones never replay uncertain commands across its restart.

## Tests

```sh
npm run check
npm test
```

Node 22+, a JDK, and Python with `websockets` are required for the full suite. Tests download pinned `org.json`, Java-WebSocket, and SLF4J JARs into ignored `build/test/`, compile the real Android client, and connect it to the actual Python native host on temporary ports. Test volume is mocked, never the real desktop output. Run `python3 -B test/bridge-helper.test.py` for additional offline validation/bounds checks. The phone settings include Java-WebSocket/SLF4J MIT notices under **Licenses**.

## License

The overlay and extension are licensed under GPL-3.0-only; see [LICENSE](LICENSE). Third-party components retain their own licenses. Morphe upstream is GPLv3 with additional notices; preserve its `LICENSE` and `NOTICE` when distributing modified bundles.
