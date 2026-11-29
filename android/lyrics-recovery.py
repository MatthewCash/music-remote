#!/usr/bin/env python3
"""Keep transient lyrics failures out of the no-match cache."""
from pathlib import Path
import sys


def replace(text, before, after):
    if text.count(before) != 1:
        raise RuntimeError(f'Lyrics recovery anchor changed: {before}')
    return text.replace(before, after)


def patch_manager(text):
    if 'private boolean retryProviderLookup(' in text:
        return text
    text = replace(text, 'runProviderLookup(id, track));', 'runProviderLookup(id, track, 0));')
    text = replace(text, '    private void runProviderLookup(int id, TrackInfo trackParam) {', '''    private static final long[] LYRIC_RETRY_DELAYS_MS = {3_000, 6_000, 10_000, 15_000, 20_000, 25_000};

    private boolean retryProviderLookup(int id, TrackInfo track, int attempt) {
        if (attempt >= LYRIC_RETRY_DELAYS_MS.length) return false;
        final String videoId = preferenceVideoId;
        Utils.runOnMainThreadDelayed(() -> {
            if (id != requestId.get() || !Settings.LYRICS_ENABLED.get()) return;
            if (pendingTrack != null || unconfirmedVideoId != null) return;
            if (!videoId.equals(app.morphe.extension.music.patches.jam.RemoteLyricsSession.videoId(
                    VideoInformation.getVideoId()))) return;
            runOnLookupThread(() -> runProviderLookup(id, track, attempt + 1));
        }, LYRIC_RETRY_DELAYS_MS[attempt]);
        return true;
    }

    private void runProviderLookup(int id, TrackInfo trackParam, int attempt) {''')
    text = replace(text, '''        if (!Utils.isNetworkConnected()) {
            setErrorStateIfCurrent(id);''', '''        if (!Utils.isNetworkConnected()) {
            if (!retryProviderLookup(id, trackParam, attempt)) setErrorStateIfCurrent(id);''')
    text = replace(text, 'failed, providers, !defaultTerms);', 'failed, providers, !defaultTerms, false);')
    text = replace(text, 'failed, providers, false);', 'failed, providers, false, attempt > 0);')
    text = replace(text, '''        boolean validResult = LyricsMatch.isValidLyrics(result, track);
        if (validResult) {''', '''        boolean validResult = LyricsMatch.isValidLyrics(result, track);
        if (!validResult && failed[0] && retryProviderLookup(id, trackParam, attempt)) return;
        if (validResult) {''')
    text = replace(text, '''        // typed terms says nothing about them and leaves the cache untouched.
        if (queryTrack == null) {''', '''        // typed terms or an incomplete lookup must not write a negative cache entry.
        if (queryTrack == null && !failed[0]) {''')
    text = replace(text, '''                                            boolean exhaustive) {
        final boolean wordSync''', '''                                            boolean exhaustive, boolean retrying) {
        final boolean wordSync''')
    text = replace(text, 'final long stage3Deadline = start + 9_000;',
                   'final long stage3Deadline = start + (retrying ? 25_000 : 9_000);')
    return replace(text, '        failed[0] = threadFailed.get();', '''        // Pending jobs have not answered "not found". The caller still uses
        // a valid result immediately, even when other jobs were left unfinished.
        failed[0] = threadFailed.get() || completed < futures.size();''')


def patch_cache(text):
    if '"#notfound-v2"' in text:
        return text
    text = replace(text, '    private static final String NOT_FOUND_MARKER = "#notfound";', '''    private static final String LEGACY_NOT_FOUND_MARKER = "#notfound";
    private static final String NOT_FOUND_MARKER = "#notfound-v2";''')
    text = replace(text, '''            if (header.notFound()) {
                return Lyrics.NOT_FOUND;
            }''', '''            if (header.notFound()) {
                // Old entries may represent a canceled network request, not a miss.
                return lines.get(header.contentStart()).equals(NOT_FOUND_MARKER) ? Lyrics.NOT_FOUND : null;
            }''')
    # The second occurrence is in parseHeaders. Keep recognizing legacy markers
    # so they cannot be parsed as lyric text.
    return replace(text, '\n            if (line.equals(NOT_FOUND_MARKER)) {',
                   '\n            if (line.equals(NOT_FOUND_MARKER) || line.equals(LEGACY_NOT_FOUND_MARKER)) {')


def patch_ytmusic(text):
    if 'private static JSONObject requestTrackContext(' in text:
        return text
    start = text.index('    @Nullable\n    private static String fetchLyricsBrowseId(')
    end = text.index('    @Nullable\n    private static String extractLyricsBrowseId(', start)
    text = text[:start] + '''    @Nullable
    public static JSONObject fetchTrackContext(String videoId) {
        try {
            return requestTrackContext(videoId);
        } catch (Exception ex) {
            Logger.printDebug(() -> "Could not fetch YTMusic track context", ex);
            return null;
        }
    }

    private static JSONObject requestTrackContext(String videoId) throws Exception {
        JSONObject body = new JSONObject();
        body.put("context", buildContext("WEB_REMIX", WEB_REMIX_VERSION));
        body.put("videoId", videoId);
        body.put("playlistId", "RDAMVM" + videoId);

        final HttpURLConnection conn = postInnertube(NEXT_URL, body.toString(),
                WEB_REMIX_VERSION, true);
        try {
            return readLyricsResponse(conn);
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject readLyricsResponse(HttpURLConnection conn) throws Exception {
        final int code = conn.getResponseCode();
        if (code == 200) return Requester.parseJSONObject(conn);
        if (code == 404 || code == 410) return null;
        throw new java.io.IOException("YTMusic lyrics HTTP " + code);
    }

''' + text[end:]
    signature = '    public FetchResult fetchForVideoId(String videoId)'
    if signature not in text:
        text = replace(text, '        final String browseId = fetchLyricsBrowseId(videoId);',
                       '''        return fetchForVideoId(videoId);
    }

    @Nullable
''' + signature + ''' {
        final String browseId = fetchLyricsBrowseId(videoId);''')
    start = text.index(signature)
    end = text.rindex('\n}')
    return text[:start] + '''    public FetchResult fetchForVideoId(String videoId) throws Exception {
        final JSONObject context = requestTrackContext(videoId);
        final String browseId = context == null ? null : extractLyricsBrowseId(context);
        if (browseId == null) return null;

        Lyrics plainResult = null;
        Exception webFailure = null;
        try {
            plainResult = fetchLyrics(browseId, false);
            if (plainResult != null && plainResult.synced() && !plainResult.isEmpty()) {
                return FetchResult.of(plainResult);
            }
        } catch (Exception ex) {
            if (Thread.currentThread().isInterrupted()) throw ex;
            webFailure = ex;
        }

        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        try {
            final Lyrics androidResult = fetchLyrics(browseId, true);
            if (androidResult != null && !androidResult.isEmpty()
                    && (androidResult.synced() || plainResult == null || plainResult.isEmpty())) {
                return FetchResult.of(androidResult);
            }
        } catch (Exception ex) {
            if (plainResult == null || plainResult.isEmpty()) throw ex;
        }
        if (plainResult != null && !plainResult.isEmpty()) return FetchResult.of(plainResult);
        if (webFailure != null) throw webFailure;
        return null;
    }

    @Nullable
    private Lyrics fetchLyrics(String browseId, boolean useAndroidClient) throws Exception {
        final String clientVersion = useAndroidClient ? ANDROID_MUSIC_VERSION : WEB_REMIX_VERSION;
        JSONObject body = new JSONObject();
        body.put("context", buildContext(
                useAndroidClient ? "ANDROID_MUSIC" : "WEB_REMIX", clientVersion));
        body.put("browseId", browseId);

        final HttpURLConnection conn = postInnertube(BROWSE_URL, body.toString(), clientVersion, false);
        try {
            JSONObject response = readLyricsResponse(conn);
            return response == null ? null : parseLyricsResponse(response);
        } finally {
            conn.disconnect();
        }
    }''' + text[end:]


def install(target):
    lyrics = Path(target) / 'extensions/music/src/main/java/app/morphe/extension/music/patches/lyrics'
    manager = lyrics / 'LyricsManager.java'
    if not manager.exists():
        return
    ytmusic = lyrics / 'requests/YouTubeMusicProvider.java'
    cache = lyrics / 'storage/LyricsCache.java'
    manager_text = patch_manager(manager.read_text())
    provider_text = patch_ytmusic(ytmusic.read_text())
    cache_text = patch_cache(cache.read_text())
    manager.write_text(manager_text)
    ytmusic.write_text(provider_text)
    cache.write_text(cache_text)


if __name__ == '__main__':
    install(sys.argv[1])
