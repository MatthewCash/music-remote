package app.morphe.extension.music.patches.jam;

import app.morphe.extension.music.patches.lyrics.LyricsMatch;
import app.morphe.extension.music.patches.lyrics.LyricsProviders;
import app.morphe.extension.music.patches.lyrics.model.Lyrics;
import app.morphe.extension.music.patches.lyrics.model.LyricsLine;
import app.morphe.extension.music.patches.lyrics.model.TrackInfo;
import app.morphe.extension.music.patches.lyrics.requests.LyricsProvider;
import app.morphe.extension.music.patches.lyrics.requests.LyricsRequests;
import app.morphe.extension.music.patches.lyrics.requests.YouTubeMusicProvider;
import app.morphe.extension.music.patches.lyrics.storage.LyricsCache;
import app.morphe.extension.music.settings.Settings;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONObject;

/** Populate the same cache the lyrics panel reads; do not change the active track. */
public final class CarTrackLyrics {
    // Bound the backlog if providers are slower than the audio downloads.
    private static final java.util.concurrent.Executor enrichment = new java.util.concurrent.ThreadPoolExecutor(
            2, 2, 30, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(24),
            new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());

    public static void saveLater(File directory, String id, String title, String artist, String album, int seconds) {
        enrichment.execute(() -> save(directory, id, title, artist, album, seconds));
    }

    public static void save(File directory, String id, String title, String artist, String album, int seconds) {
        if (!Settings.LYRICS_ENABLED.get() || LyricsRequests.isCustomMatchMode()
                || title == null || title.isBlank() || artist == null || artist.isBlank()) return;
        TrackInfo track = new TrackInfo(title, artist, album == null ? "" : album, seconds);
        Lyrics fallback = null;
        for (LyricsProvider provider : LyricsProviders.providersInOrder(Settings.LYRICS_SOURCE.get())) {
            if (Thread.currentThread().isInterrupted()) return;
            try {
                Lyrics cached = LyricsCache.get(track, provider.name(), id);
                if (LyricsMatch.isValidLyrics(cached, track)) {
                    if (cached.synced()) { write(directory, id, cached); return; }
                    if (fallback == null) fallback = cached;
                    continue;
                }
                if (cached == Lyrics.NOT_FOUND) continue;
                LyricsProvider.FetchResult result;
                if (provider instanceof YouTubeMusicProvider ytm) result = ytm.fetchForVideoId(id);
                else if (LyricsProviders.searchableProviders(java.util.List.of(provider)).isEmpty()) continue;
                else result = provider.fetch(track);
                if (result != null && LyricsMatch.isValidLyrics(result.lyrics(), track)) {
                    LyricsCache.put(track, LyricsMatch.cacheSourceFor(result.lyrics()), result.lyrics(), id);
                    if (result.lyrics().synced()) { write(directory, id, result.lyrics()); return; }
                    if (fallback == null) { fallback = result.lyrics(); write(directory, id, fallback); }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ignored) { /* Optional providers can be offline or have no match. */ }
        }
        if (fallback != null) try { write(directory, id, fallback); } catch (Exception ignored) { }
    }

    private static void write(File directory, String id, Lyrics lyrics) throws Exception {
        if (lyrics.synced()) {
            JSONArray lines = new JSONArray();
            for (var line : lyrics.lines()) lines.put(new JSONArray().put(line.startTimeMs()).put(line.endTimeMs()).put(line.text()));
            String timed = new JSONObject().put("provider", lyrics.providerName()).put("lines", lines).toString();
            if (timed.length() <= 256_000) writeFile(directory, id + ".lyrics.json", timed);
        }
        StringBuilder text = new StringBuilder();
        for (var line : lyrics.lines()) text.append(line.text()).append('\n');
        if (text.length() == 0 || text.length() > 128_000) return;
        writeFile(directory, id + ".lyrics.txt", text.toString());
    }

    private static void writeFile(File directory, String name, String text) throws java.io.IOException {
        AtomicFile file = new AtomicFile(new File(directory, name));
        FileOutputStream out = file.startWrite();
        try { out.write(text.getBytes(StandardCharsets.UTF_8)); file.finishWrite(out); }
        catch (java.io.IOException failure) { file.failWrite(out); throw failure; }
    }

    public static Lyrics offline(TrackInfo requested, android.net.Uri uri, String rawTitle, String rawArtist) {
        if (LyricsRequests.isCustomMatchMode()) return null;
        var saved = CarNativeHome.lyricsTrack(uri, rawTitle, rawArtist);
        if (saved == null) return null;
        File directory = saved.audioFile().getParentFile();
        String id = saved.videoId();
        try {
            File timed = new File(directory, id + ".lyrics.json");
            if (timed.isFile() && timed.length() <= 1_024_000) {
                var data = new JSONObject(new String(new AtomicFile(timed).readFully(), StandardCharsets.UTF_8));
                JSONArray entries = data.getJSONArray("lines");
                var lines = new ArrayList<LyricsLine>();
                for (int i = 0; i < entries.length(); i++) {
                    JSONArray line = entries.getJSONArray(i);
                    lines.add(new LyricsLine(line.getLong(0), line.getLong(1), line.getString(2), java.util.List.of()));
                }
                if (!lines.isEmpty()) return new Lyrics(lines, data.optString("provider", "Saved lyrics"), true,
                        null, null, null, null, null, null, null);
            }
        } catch (Exception ignored) { }
        // Existing downloads may already have timing in the regular Morphe cache.
        TrackInfo stored = new TrackInfo(saved.displayTitle(), saved.displayArtist(), saved.album() == null ? "" : saved.album(), saved.durationSeconds());
        Lyrics plain = null;
        for (LyricsProvider provider : LyricsProviders.providersInOrder(Settings.LYRICS_SOURCE.get())) {
            Lyrics cached = LyricsCache.get(stored, provider.name(), id);
            if (!LyricsMatch.isValidLyrics(cached, stored)) cached = LyricsCache.get(requested, provider.name(), id);
            if (LyricsMatch.isValidLyrics(cached, stored)) {
                if (cached.synced()) return cached;
                if (plain == null) plain = cached;
            }
        }
        if (plain != null) return plain;
        try {
            File text = new File(directory, id + ".lyrics.txt");
            if (!text.isFile() || text.length() > 512_000) return null;
            var lines = new ArrayList<LyricsLine>();
            for (String line : new String(new AtomicFile(text).readFully(), StandardCharsets.UTF_8).split("\n")) {
                lines.add(new LyricsLine(LyricsLine.NO_TIME, line));
            }
            return new Lyrics(lines, "Saved lyrics", false, null, null, null, null, null, null, null);
        } catch (Exception ignored) { return null; }
    }

    public static String findAlbum(String id) {
        return album(YouTubeMusicProvider.fetchTrackContext(id), id, 0, new int[]{15000});
    }

    static String findArtist(String id, String name) {
        return artist(YouTubeMusicProvider.fetchTrackContext(id), name, 0, new int[]{15000});
    }

    private static String artist(Object node, String name, int depth, int[] budget) {
        if (depth > 30 || --budget[0] < 0) return null;
        if (node instanceof JSONObject obj) {
            if (name.equalsIgnoreCase(obj.optString("text").trim())) {
                JSONObject navigation = obj.optJSONObject("navigationEndpoint");
                JSONObject browse = navigation == null ? null : navigation.optJSONObject("browseEndpoint");
                String channel = browse == null ? "" : browse.optString("browseId");
                if (channel.matches("UC[A-Za-z0-9_-]{22}")) return channel;
            }
            for (var keys = obj.keys(); keys.hasNext();) {
                String found = artist(obj.opt(keys.next()), name, depth + 1, budget);
                if (found != null) return found;
            }
        } else if (node instanceof JSONArray array) for (int i = 0; i < array.length(); i++) {
            String found = artist(array.opt(i), name, depth + 1, budget);
            if (found != null) return found;
        }
        return null;
    }

    static String album(Object node, String id, int depth, int[] budget) {
        if (depth > 32 || --budget[0] < 0) return "";
        if (node instanceof JSONObject obj) {
            if (id.equals(obj.optString("videoId"))) {
                JSONObject byline = obj.optJSONObject("longBylineText");
                JSONArray runs = byline == null ? null : byline.optJSONArray("runs");
                if (runs != null) for (int i = 0; i < runs.length(); i++) {
                    JSONObject run = runs.optJSONObject(i);
                    JSONObject endpoint = run == null ? null : run.optJSONObject("navigationEndpoint");
                    JSONObject browse = endpoint == null ? null : endpoint.optJSONObject("browseEndpoint");
                    if (browse != null && browse.optString("browseId").startsWith("MPRE")) {
                        String title = run.optString("text").trim();
                        if (!title.isEmpty()) return title;
                    }
                }
            }
            for (var keys = obj.keys(); keys.hasNext();) {
                String value = album(obj.opt(keys.next()), id, depth + 1, budget);
                if (!value.isEmpty()) return value;
            }
        } else if (node instanceof JSONArray array) for (int i = 0; i < array.length(); i++) {
            String value = album(array.opt(i), id, depth + 1, budget);
            if (!value.isEmpty()) return value;
        }
        return "";
    }
}
