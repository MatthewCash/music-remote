#!/usr/bin/env python3
"""Apply the small, fail-closed overlay to an exact Morphe checkout. No APK included."""
import json
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parent
PIN = json.loads((ROOT / "upstream.json").read_text())
target = Path(sys.argv[1] if len(sys.argv) > 1 else ROOT.parent / "vendor/morphe-patches").resolve()
if not (target / ".git").exists():
    subprocess.run(["git", "clone", "--no-checkout", "--filter=blob:none", PIN["repository"], str(target)], check=True)
    subprocess.run(["git", "-C", str(target), "checkout", "--detach", PIN["commit"]], check=True)
head = subprocess.check_output(["git", "-C", str(target), "rev-parse", "HEAD"], text=True).strip()
if head != PIN["commit"]:
    sys.exit(f"Refusing unverified upstream {head}; expected {PIN['commit']}")
marker = target / ".desktop-remote-overlay"
if marker.exists():
    sys.exit("Overlay already applied. Use a fresh pinned checkout to reapply.")
java = target / "extensions/music/src/main/java/app/morphe/extension/music/patches/jam"
kotlin = target / "patches/src/main/kotlin/app/morphe/patches/music/interaction/jam"
changes = {}

def edit(path, before, after, count=1):
    text = changes.get(path, path.read_text())
    if text.count(before) != count:
        sys.exit(f"Upstream anchor mismatch in {path.name}: {before[:70]!r}")
    changes[path] = text.replace(before, after)

ui = java / "JamUI.java"
edit(ui, '    static boolean participant() {', '    static boolean participant() {\n        if (DesktopRemote.active()) return true;')
edit(ui, '        return ENABLED;', '        return ENABLED || DesktopRemote.configured();')
# All existing entry points must consult the dynamic flag after configuring the listener.
text = changes[ui]
changes[ui] = text.replace('if (!ENABLED)', 'if (!enabled())')
edit(ui, '    private static void publish(JSONObject value) {', '''    static void remotePublish(JSONObject value) {
        application = DesktopRemote.context();
        publishState(value);
    }

    private static void publish(JSONObject value) {
        // Late companion polls/commands must not clear the desktop clock,
        // restore local artwork, or replace the authoritative remote queue.
        if (DesktopRemote.active()) return;
        publishState(value);
    }

    private static void publishState(JSONObject value) {''')
edit(ui, '    private static final Runnable poll = new Runnable() {\n        public void run() {', '''    private static final Runnable poll = new Runnable() {
        public void run() {
            if (DesktopRemote.active()) {
                // Keep the existing companion configuration, but do not poll it
                // while the independent desktop transport owns presentation.
                main.postDelayed(this, 1000);
                return;
            }''')
edit(ui, '    static void call(Context c, JSONObject request, Consumer<JSONObject> done) {', '''    static void call(Context c, JSONObject request, Consumer<JSONObject> done) {
        if (DesktopRemote.active()) {
            DesktopRemote.call(request, done);
            return;
        }''')
edit(ui, 'if (a == null || a.isFinishing() || companion == null)', 'if (a == null || a.isFinishing() || (!DesktopRemote.active() && companion == null))')
edit(java / "YouTubeMusicBridge.java", '        queue = new WeakReference<>(access);', '        queue = new WeakReference<>(access);\n        if (DesktopRemote.active()) DesktopRemote.refresh();')

playback = java / "JamPlayback.java"
edit(java / "NativeQueueList.java", 'extends AbstractList<Object> {', 'extends AbstractList<Object> implements RemoteCarousel.Items {')
edit(playback, '        capture(owner);\n        String video = QueueCommand.watchVideo(bytes);', '        capture(owner);\n        if (DesktopRemote.offerPlayback(bytes)) return true;\n        String video = QueueCommand.watchVideo(bytes);')
edit(playback, '''    public static void observe(NowUi value) {
        if (views.add(value) && JamMirror.active()) refresh();
    }''', '''    public static void observe(NowUi value) {
        // Native bind callbacks recur during expansion. Register once rather than
        // republishing and rebuilding remote presentation on every animation bind.
        if (!views.add(value)) return;
        if (DesktopRemote.active()) DesktopRemote.refresh();
        if (JamMirror.active()) refresh();
    }''')
edit(playback, '    public static Object chooseItem(Object local) {', '''    public static Object chooseItem(Object local) {
        // Pager lookups already return their own remote row, not the current song.
        if (DesktopRemote.active()) return local;''')
edit(playback, '                JamMetadata.refresh();', '                RemoteCarousel.refresh();\n                JamMetadata.refresh();')
edit(playback, '''        Activity activity = JamUI.activity(null);
        if (
                activity == null || activity.isFinishing() || !claimDialog()
        ) return;''', '''        Activity activity = JamUI.activity(null);
        if (DesktopRemote.active()) {
            if (activity == null) return;
            try {
                JSONObject command = JamUI.command("PLAY").put("videoId", video);
                if (item != null) command.put("item", item);
                JamUI.edit(activity, command);
            } catch (Exception error) { JamUI.unsupported(); }
            return;
        }
        if (
                activity == null || activity.isFinishing() || !claimDialog()
        ) return;''')
clock = java / "JamClock.java"
edit(clock, '        return sample == null ? null : sample.optBoolean("playing");', '        return sample == null ? null : sample.optBoolean("playing") || sample.optBoolean("buffering");')
edit(clock, '        if (!JamMirror.active()) return false;', '''        if (DesktopRemote.active()) {
            if (sample != null) try {
                JamUI.edit(DesktopRemote.context(), JamUI.command("SEEK")
                        .put("videoId", sample.optString("videoId"))
                        .put("position", Math.max(0, Math.min(sample.optLong("duration") - 1, target))));
            } catch (Exception error) { JamUI.unsupported(); }
            return true;
        }
        if (!JamMirror.active()) return false;''')
bar = java / "JamBar.java"
edit(bar, '        return original + JamUI.dp(watchWhileLayout.getContext(), HEIGHT_DP);', '        return original; // Desktop remote removes the Jam bottom bar.')
# Full player and miniplayer share the model setter and dragging API on their base class.
# Install the clock adapter there so the collapsed progress/accessibility state also stays synced.
edit(kotlin / "JamUIInstaller.kt", '    val timeBar = mutableClassDefBy(clock.timeBarType)', '    val timeBar = timeBase // Share remote clock across full and mini players.')
edit(java / "JamMirror.java", '''            mirror.replace(next);
            autoplay.replace(future);''', '''            // Native adapters retain their previous list for diffing. Never mutate that snapshot in place.
            NativeQueueList nextMirror = new NativeQueueList(), nextAutoplay = new NativeQueueList();
            nextMirror.replace(next);
            nextAutoplay.replace(future);
            mirror = nextMirror;
            autoplay = nextAutoplay;''')
edit(java / "JamMirror.java", '    private static Object item(JSONObject row) throws Exception {', '''    static void metadataReady() {
        rendered = "";
        try { render(); } catch (Exception error) { Logger.printException(() -> "Native metadata refresh failed", error); }
    }

    static boolean nativeMetadata() {
        return DesktopRemote.active() && RemoteMetadata.get(nowText("videoId")) != null;
    }

    private static Object item(JSONObject row) throws Exception {''')
edit(java / "JamMirror.java", '    public static Object now() {', '''    public static Object now() {
        Object resolved = DesktopRemote.active() ? RemoteMetadata.get(nowText("videoId")) : null;
        if (mirror != null && resolved != null) return resolved;''')
edit(java / "JamMirror.java", '    public static int current(Object list) {', '''    static NativeQueueList carousel() { return mirror; }

    static String carouselThumbnail(int index) {
        JSONObject view = snapshot;
        JSONArray rows = view == null ? null : view.optJSONArray("items");
        JSONObject row = rows == null || index < 0 ? null : rows.optJSONObject(index);
        return row == null ? "" : QueueModel.thumbnail(row.optString("thumbnail"), row.optString("videoId"));
    }

    public static int current(Object list) {''')
edit(java / "JamMirror.java", '    private static String nowText(String key) {', '''    static String currentId() { return nowText("id"); }

    static JSONArray byline() {
        JSONObject view = snapshot;
        JSONArray rows = view == null ? null : view.optJSONArray("items");
        JSONObject row = rows == null || current < 0 ? null : rows.optJSONObject(current);
        return row == null ? null : row.optJSONArray("byline");
    }

    private static String nowText(String key) {''')
edit(java / "JamMirror.java", '    public static int selection(Object item) {', '''    public static int selection(Object item) {
        if (nativeMetadata() && item == now()) return 1;''')
edit(playback, '.put("item", Long.toString(access.patch_jamItemId(item)))', '.put("item", JamMirror.currentId())')
edit(playback, '    private static void local(String video) {', '''    static void browse(String id, String params) {
        try {
            Router r = hostRouter();
            if (r == null) throw new IllegalStateException("Navigation is not ready");
            r.patch_jamWatch(RemoteBrowse.command(id, params));
        } catch (Exception error) {
            Logger.printInfo(() -> "Remote metadata navigation failed", error);
            Utils.showToastLong("Could not open artist or album");
        }
    }

    private static void local(String video) {''')
edit(java / "JamMirror.java", '''            JamArtwork.update(
                    QueueModel.thumbnail(''', '''            RemoteMetadata.resolve(row.getString("videoId"));
            String nativeArtwork = nativeMetadata() ? YouTubeMusicBridge.thumbnail(now()) : "";
            JamArtwork.update(
                    QueueModel.thumbnail(''')
edit(java / "JamMirror.java", '                            row.optString("thumbnail"),', '                            nativeArtwork.isEmpty() ? row.optString("thumbnail") : nativeArtwork,')
edit(java / "JamMetadata.java", '        view.setText(value(label));', '''        // A resolved remote model does not make later local native writes remote.
        // Keep desktop labels authoritative; RemoteLabels retains browse links.
        view.setText(RemoteLabels.text(view, label.title, value(label)));''')
edit(java / "JamMetadata.java", '            CharSequence text = value(entry.getValue());', '            CharSequence text = RemoteLabels.text(view, entry.getValue().title, value(entry.getValue()));')
edit(java / "QueueModel.java", '/hqdefault.jpg', '/mqdefault.jpg')
# Share the existing strict, duplicate-rejecting protobuf reader with playlist playback.
queue_command = java / "QueueCommand.java"
edit(queue_command, '    private static Object find(byte[] data, int wanted, int wire)', '    static Object find(byte[] data, int wanted, int wire)')
edit(queue_command, '    private static byte[] field(byte[] data, int field)', '    static byte[] field(byte[] data, int field)')
artwork = java / "JamArtwork.java"
edit(artwork, '        views.add(view);', '''        // The native pager binds genuine per-row artwork. Do not replace it with
        // the global current cover or register it for global artwork repainting.
        if (DesktopRemote.active() && RemoteCarousel.page(view)) return RemoteCarouselArtwork.choose(view, local);
        views.add(view);''')
edit(artwork, '                        retain(view);', '''                        if (DesktopRemote.active() && RemoteCarousel.page(view)) continue;
                        retain(view);''')
original = artwork.read_text()
start = original.index('                    HttpURLConnection connection = Requester.openConnection(')
end = original.index('\n                }\n\n                BitmapFactory.Options', start)
edit(artwork, original[start:end], '                    bytes = RemoteCover.load(requested);')
edit(artwork, '                Bitmap result = BitmapFactory.decodeByteArray(', '                Bitmap decoded = BitmapFactory.decodeByteArray(')
edit(artwork, '                Utils.runOnMainThread(() -> {', '                Bitmap result = RemoteCover.prepare(decoded, requested);\n                Utils.runOnMainThread(() -> {')
edit(artwork, '        return picture == null ? local : picture;', '''        // Never reveal the paused local song while a remote cover is loading.
        if (DesktopRemote.active()) return picture;
        return picture == null ? local : picture;''')
# The dependency supplies native hooks, not a second Jam configuration page.
jam_patch = kotlin / "JamPatch.kt"
original = jam_patch.read_text()
start = original.index('        PreferenceScreen.PLAYER.addPreferences(')
end = original.rindex('    }\n}')
changes[jam_patch] = original[:start] + original[end:]
edit(jam_patch, '        installJamUiBridges(ui, queue)', '        installJamUiBridges(ui, queue)\n        desktopRemoteQueueAbi = queue')

downloads = java.parent / "downloads"
offline_service = downloads / "OfflinePlaybackService.java"
edit(offline_service, '    private static volatile OfflinePlaybackService instance;', '''    private static volatile OfflinePlaybackService instance;

    public static boolean carPlaybackActive() { return instance != null; }''')
edit(offline_service, '                prepared = true;\n                openAudioEffectSession(mp);', '''                prepared = true;
                String filename = new File(path).getName();
                int extension = filename.lastIndexOf('.');
                if (extension == 11) app.morphe.extension.music.patches.jam.CarAutoSaveActivity.noteOfflinePlay(
                        this, filename.substring(0, extension));
                openAudioEffectSession(mp);''')
ytm_lyrics = java.parent / "lyrics/requests/YouTubeMusicProvider.java"
lyrics_manager = java.parent / "lyrics/LyricsManager.java"
edit(lyrics_manager, '''    private long computeExpectedPositionMs() {
        final long now = SystemClock.uptimeMillis();''', '''    private long computeExpectedPositionMs() {
        long local = app.morphe.extension.music.patches.jam.CarNativeHome.localLyricsPosition(
                currentMediaUri, currentRawTitle, currentRawArtist);
        if (local >= 0) return local;
        final long now = SystemClock.uptimeMillis();''')
lyrics_panel = java.parent / "lyrics/ui/LyricsPanelView.java"
edit(lyrics_panel, '''        if (isLayoutRequested()) {
            deferScrollToPreDraw(anchor, lineChanged);
            return;
        }
        final int target = lineRows.get(anchor).getTop()''', '''        if (scrollView.isLayoutRequested() || linesContainer.isLayoutRequested()
                || scrollView.getHeight() == 0) {
            deferScrollToPreDraw(anchor, lineChanged);
            return;
        }
        applyScrollAnchor(anchor, lineChanged);
    }

    private void applyScrollAnchor(int anchor, boolean lineChanged) {
        if (anchor < 0 || anchor >= lineRows.size() || anchor >= lineViews.size()
                || seekStillPending() || SystemClock.uptimeMillis() < userScrollUntilUptimeMs) {
            return;
        }
        final int viewport = scrollView.getHeight();
        if (viewport <= 0) return;
        final int lineTop = lineRows.get(anchor).getTop()
                + lineViews.get(anchor).getTop()
                + mainLineOffset(lineViews.get(anchor));
        final int target = lineRows.get(anchor).getTop()''')
edit(lyrics_panel, '''        final int target = lineRows.get(anchor).getTop()
                + lineViews.get(anchor).getTop()
                + mainLineOffset(lineViews.get(anchor))
                - scrollView.getHeight() / SCROLL_OFFSET_FRACTION;
        final int clamped = Math.max(0, target);
        final int dist = Math.abs(scrollView.getScrollY() - clamped);
        if (dist > scrollView.getHeight() * SCROLL_INSTANT_THRESHOLD_FACTOR) {''', '''        final int target = lineTop - viewport / SCROLL_OFFSET_FRACTION;
        final int maxScroll = Math.max(0, linesContainer.getHeight() - viewport);
        final int clamped = Math.max(0, Math.min(target, maxScroll));
        final int scrollY = scrollView.getScrollY();
        final int dist = Math.abs(scrollY - clamped);
        final boolean offscreen = lineTop < scrollY || lineTop >= scrollY + viewport;
        if (dist > 0 && (offscreen || dist > viewport * SCROLL_INSTANT_THRESHOLD_FACTOR)) {''')
edit(lyrics_panel, '''                            scrollAnchorIntoView(anchor, lineChanged);''', '''                            // Pre-draw already follows layout. A queued parent relayout must not
                            // defer this anchor indefinitely in the tablet watch panel.
                            applyScrollAnchor(anchor, lineChanged);''')
edit(lyrics_manager, '        // Local files take priority: read embedded LYRICS/LYRIC tags before hitting providers.', '''        Lyrics offline = app.morphe.extension.music.patches.jam.CarTrackLyrics.offline(
                track, currentMediaUri, currentRawTitle, currentRawArtist);
        if (offline != null && offline.synced()) {
            publishFromLookup(id, offline);
            if (!suppressed) return;
        }

        // Local files take priority: read embedded LYRICS/LYRIC tags before hitting providers.''')
edit(lyrics_manager, '        int notFoundCached = 0;', '''        if (offline != null && !offline.synced()) {
            publishFromLookup(id, offline);
            if (!suppressed) return;
        }
        int notFoundCached = 0;''')
edit(ytm_lyrics, '        final String browseId = fetchLyricsBrowseId(videoId);', '''        return fetchForVideoId(videoId);
    }

    @Nullable
    public FetchResult fetchForVideoId(String videoId) {
        final String browseId = fetchLyricsBrowseId(videoId);''')
edit(ytm_lyrics, '    private static String fetchLyricsBrowseId(String videoId) {', '''    private static String fetchLyricsBrowseId(String videoId) {
        JSONObject response = fetchTrackContext(videoId);
        return response == null ? null : extractLyricsBrowseId(response);
    }

    @Nullable
    public static JSONObject fetchTrackContext(String videoId) {''')
edit(ytm_lyrics, '                return extractLyricsBrowseId(response);', '                return response;')
edit(downloads / "LocalDownloadManager.java", '    private record ResolvedStream', '''    /** A single low-concurrency background transfer with a cancellable byte budget. */
    public static long carAutoSave(String id, java.util.function.LongPredicate budget,
                                   java.util.function.BiConsumer<Long, Long> progress,
                                   java.util.function.Consumer<String> titleChanged) {
        if (!VIDEO_ID.matcher(id).matches() || !ACTIVE_DOWNLOADS.add(id)) return 0;
        File temporary = null;
        try {
            File root = Utils.getContext().getExternalFilesDir(Environment.DIRECTORY_MUSIC);
            if (root == null) return -1;
            File directory = new File(root, "Morphe");
            if (new File(directory, id + ".m4a").isFile() || new File(directory, id + ".webm").isFile()) return 0;
            if (!budget.test(1)) return -1;
            ResolvedStream resolved = resolveStream(id);
            if (resolved == null || resolved.format().getUrl().isBlank()) return -1;
            Format format = resolved.format();
            VideoDetails details = resolved.details();
            String title = firstNotBlank(null, details.getTitle(), id);
            titleChanged.accept(title);
            if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) return -1;
            File destination = new File(directory, id + (format.getMimeType().contains("mp4") ? ".m4a" : ".webm"));
            temporary = new File(directory, id + ".autosave.part");
            long total = format.getContentLength();
            if (total <= 0 || !budget.test(total)) return -1;
            progress.accept(0L, total);
            long copied = downloadRanges(format, temporary, total, budget, progress);
            if (copied < 0) return -1;
            if (copied == 0) {
                copied = downloadSingle(format, temporary, total, budget, progress);
                if (copied < 0) return -1;
            }
            if (copied != total || !budget.test(total)) return -1;
            String artist = stripTopic(details.getOwnerChannelName());
            String album = id.equals(VideoInformation.getVideoId()) ? ScrobbleManager.getInstance().getCurrentAlbum() : null;
            if ((album == null || album.isBlank()) && budget.test(1)) {
                album = app.morphe.extension.music.patches.jam.CarTrackLyrics.findAlbum(id);
            }
            Bitmap cover = budget.test(1) ? resolveArtwork(id, details) : null;
            if (cover != null) cover = app.morphe.extension.music.patches.jam.CarTrackArtwork.square(cover);
            if (!budget.test(total) || title.equals(id)) return -1;
            OfflineTrack.save(directory, id, title, artist, album, details.getLengthSeconds(), cover);
            File metadata = new File(directory, id + ".json");
            if (metadata.length() == 0 || !title.equals(OfflineTrack.load(destination).title())
                    || !temporary.renameTo(destination)) return -1;
            if (budget.test(1)) {
                app.morphe.extension.music.patches.jam.CarTrackLyrics.saveLater(directory, id, title, artist, album, details.getLengthSeconds());
            }
            return copied;
        } catch (Exception ex) {
            Logger.printException(() -> "Automatic offline save failed", ex);
            return -1;
        } finally {
            if (temporary != null) OfflineStorage.delete(temporary);
            ACTIVE_DOWNLOADS.remove(id);
        }
    }

    /** Recover sidecars for an existing audio file without touching its audio bytes. */
    public static boolean carRepairMetadata(File audio, java.util.function.BooleanSupplier active) {
        OfflineTrack track = OfflineTrack.load(audio);
        String id = track.videoId();
        if (!VIDEO_ID.matcher(id).matches() || !active.getAsBoolean() || !ACTIVE_DOWNLOADS.add(id)) return false;
        try {
            ResolvedStream resolved = resolveStream(id);
            if (resolved == null || !active.getAsBoolean() || !audio.isFile()) return false;
            VideoDetails details = resolved.details();
            Bitmap cover = track.artworkFile().length() > 0 ? null : resolveArtwork(id, details);
            if (cover != null) cover = app.morphe.extension.music.patches.jam.CarTrackArtwork.square(cover);
            if (!active.getAsBoolean() || !audio.isFile()) return false;
            if (!track.displayTitle().equals(id)) {
                if (cover != null) OfflineStorage.writeJpeg(track.artworkFile(), cover);
                return track.artworkFile().length() > 0;
            }
            String title = details.getTitle();
            if (title.isBlank() || title.equals(id)) return false;
            String artist = stripTopic(details.getOwnerChannelName());
            String album = app.morphe.extension.music.patches.jam.CarTrackLyrics.findAlbum(id);
            if (!active.getAsBoolean() || !audio.isFile()) return false;
            OfflineTrack.save(audio.getParentFile(), id, title, artist, album, details.getLengthSeconds(), cover);
            app.morphe.extension.music.patches.jam.CarTrackLyrics.saveLater(audio.getParentFile(), id, title, artist, album, details.getLengthSeconds());
            return !OfflineTrack.load(audio).displayTitle().equals(id) && track.artworkFile().length() > 0;
        } catch (Exception ex) {
            Logger.printException(() -> "Could not repair saved metadata: " + id, ex);
            return false;
        } finally {
            ACTIVE_DOWNLOADS.remove(id);
        }
    }

    /**
     * googlevideo throttles a single connection. Splitting the file into byte ranges
     * spends one throttled budget per connection instead of per track. Returns 0 when
     * the server refuses ranges so the caller falls back to one stream, and -1 when
     * the byte budget is revoked.
     */
    private static long downloadRanges(Format format, File target, long total,
                                       java.util.function.LongPredicate budget,
                                       java.util.function.BiConsumer<Long, Long> progress) {
        final int connections = 8;
        java.util.concurrent.atomic.AtomicLong copied = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();
        try (RandomAccessFile output = new RandomAccessFile(target, "rw")) { output.setLength(total); }
        catch (IOException ex) { return 0; }
        long chunk = (total + connections - 1) / connections;
        List<Thread> workers = new ArrayList<>();
        for (int index = 0; index < connections; index++) {
            long start = index * chunk;
            long end = Math.min(total, start + chunk);
            if (start >= end) continue;
            Thread worker = new Thread(() -> {
                HttpURLConnection connection = null;
                try {
                    connection = Requester.openConnection(format.getUrl());
                    connection.setConnectTimeout(5_000);
                    connection.setReadTimeout(15_000);
                    connection.setRequestProperty("User-Agent", USER_AGENT);
                    connection.setRequestProperty("Referer", "https://music.youtube.com/");
                    connection.setRequestProperty("Accept-Encoding", "identity");
                    connection.setRequestProperty("Range", "bytes=" + start + "-" + (end - 1));
                    if (connection.getResponseCode() != 206) { failed.set(true); return; }
                    long length = connection.getContentLengthLong();
                    if (length > 0 && length != end - start) { failed.set(true); return; }
                    try (InputStream input = connection.getInputStream();
                         RandomAccessFile part = new RandomAccessFile(target, "rw")) {
                        part.seek(start);
                        byte[] buffer = new byte[BUFFER_SIZE];
                        long position = start;
                        while (position < end) {
                            if (!budget.test(total)) { failed.set(true); return; }
                            int count = input.read(buffer, 0, (int) Math.min(buffer.length, end - position));
                            if (count < 0) break;
                            part.write(buffer, 0, count);
                            position += count;
                            progress.accept(copied.addAndGet(count), total);
                        }
                        if (position < end) failed.set(true);
                    }
                } catch (Exception ex) {
                    failed.set(true);
                } finally {
                    if (connection != null) connection.disconnect();
                }
            });
            workers.add(worker);
            worker.start();
        }
        for (Thread worker : workers) {
            try { worker.join(); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); failed.set(true); break; }
        }
        if (failed.get()) return budget.test(total) ? 0 : -1;
        return copied.get() == total ? total : 0;
    }

    private static long downloadSingle(Format format, File target, long total,
                                       java.util.function.LongPredicate budget,
                                       java.util.function.BiConsumer<Long, Long> progress) throws IOException {
        HttpURLConnection connection = Requester.openConnection(format.getUrl());
        connection.setConnectTimeout(5_000);
        connection.setReadTimeout(15_000);
        connection.setRequestProperty("User-Agent", USER_AGENT);
        connection.setRequestProperty("Referer", "https://music.youtube.com/");
        long copied = 0;
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return -1;
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(target)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (copied + count > total || !budget.test(total)) return -1;
                    output.write(buffer, 0, count);
                    copied += count;
                    progress.accept(copied, total);
                }
            }
        } finally { connection.disconnect(); }
        return copied;
    }

    private record ResolvedStream''')

edit(downloads / "LocalDownloadsFragment.java", '        root.addView(createHeader(), new LinearLayout.LayoutParams(-1, -2));', '''        root.addView(createHeader(), new LinearLayout.LayoutParams(-1, -2));
        if (app.morphe.extension.music.patches.jam.CarAutoSaveActivity.available(getActivity())) {
            android.widget.Button autoSave = new android.widget.Button(getActivity());
            autoSave.setText("Auto-save status");
            autoSave.setOnClickListener(v -> app.morphe.extension.music.patches.jam.CarAutoSaveActivity.open(getActivity()));
            root.addView(autoSave);
        }''')

edit(target / "extensions/music/build.gradle.kts", 'dependencies {', '''dependencies {
    implementation("org.java-websocket:Java-WebSocket:1.6.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.slf4j:slf4j-nop:2.0.13")''')

# Validate all anchors before changing any upstream files.
for source in (ROOT / "overlay").iterdir():
    destination = (kotlin if source.suffix == '.kt' else java) / source.name
    if destination.exists():
        sys.exit(f"Refusing to overwrite existing {destination}")
    changes[destination] = source.read_text()
for path, text in changes.items():
    path.write_text(text)
marker.write_text(PIN['commit'] + '\n')
print(f"Applied Desktop remote patch to {target}")
