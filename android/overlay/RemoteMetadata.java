package app.morphe.extension.music.patches.jam;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Resolve the real native song model with the phone's account, without playing/enqueueing it. */
public final class RemoteMetadata {
    private static final Map<String, Object> cache = new LinkedHashMap<>();
    private static final ExecutorService loader = Executors.newSingleThreadExecutor();
    private static String requested = "";
    private static long generation;

    static Object get(String video) { return cache.get(video); }

    static void clear() { generation++; requested = ""; }

    static void resolve(String video) {
        if (!DesktopRemote.active() || video.equals(requested)) return;
        requested = video;
        final long token = ++generation;
        if (cache.containsKey(video)) return;
        final YouTubeMusicBridge.QueueAccess access = YouTubeMusicBridge.access();
        loader.execute(() -> {
            Future<?> request = null;
            Object result = null;
            try {
                request = access.patch_jamRequestMenu(QueueCommand.menuRequest(video));
                for (Object candidate : access.patch_jamMenuItems(request.get(10, TimeUnit.SECONDS))) {
                    if (video.equals(access.patch_jamVideoId(candidate))) {
                        result = candidate;
                        break;
                    }
                }
            } catch (Exception error) {
                if (request != null) request.cancel(true);
                Logger.printInfo(() -> "Remote native metadata lookup failed", error);
                android.util.Log.w("MusicRemote", "Native metadata lookup failed", error);
            }
            final Object ready = result;
            Utils.runOnMainThread(() -> {
                if (ready != null) {
                    android.util.Log.d("MusicRemote", "Resolved native remote song metadata");
                    cache.put(video, ready);
                    if (cache.size() > 32) cache.remove(cache.keySet().iterator().next());
                }
                if (token == generation && DesktopRemote.active() && ready != null) {
                    JamMirror.metadataReady();
                    RemoteNativeUi.update();
                }
            });
        });
    }
    private RemoteMetadata() {}
}
