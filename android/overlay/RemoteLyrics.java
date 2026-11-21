package app.morphe.extension.music.patches.jam;

import android.view.View;
import app.morphe.extension.shared.Utils;
import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Fetch and publish native watch-next presentation data, never playback/queue mutations. */
public final class RemoteLyrics {
    public interface Requests {
        Future<?> patch_remoteNext(Object item);
        String patch_remoteResponseId(Object response);
    }
    public interface Panels {
        void patch_remotePanels(Object response);
        View patch_remotePanelView();
        String patch_remotePanelId();
        void patch_remoteOpenPanel(String id);
    }
    public interface Actions {
        void patch_remoteActions(Object response);
    }
    private static WeakReference<Requests> requests = new WeakReference<>(null);
    private static WeakReference<Panels> panels = new WeakReference<>(null);
    private static WeakReference<Actions> actions = new WeakReference<>(null);
    private static final ExecutorService loader = Executors.newSingleThreadExecutor();
    private static final Map<String, Object> cache = new LinkedHashMap<>();
    private static String requested = "";
    private static String identity = "";
    private static long generation;
    private static Object local;
    private static boolean applying;
    private static String keepOpen = "";

    /** Called by the native close-button handler, not by automatic track resets. */
    public static void closeRequested() { keepOpen = ""; }

    static void rememberPanel() {
        Panels target = panels.get();
        String open = target == null ? null : target.patch_remotePanelId();
        if (open != null && !open.isEmpty())
            keepOpen = open.toLowerCase(java.util.Locale.ROOT).contains("lyric") ? open : "";
    }

    public static void captureRequests(Requests value) { requests = new WeakReference<>(value); }
    public static void captureActions(Actions value) { actions = new WeakReference<>(value); }
    public static void capturePanels(Panels value) {
        View view = value.patch_remotePanelView();
        if (view != null && "watch_engagement_panel".equals(view.getResources().getResourceEntryName(view.getId())))
            panels = new WeakReference<>(value);
    }
    public static boolean panels(Panels value, Object response) {
        capturePanels(value);
        if (panels.get() != value) return false;
        local = response;
        return DesktopRemote.active();
    }
    public static boolean forceRefresh() { return applying; }

    public static boolean preservePanel() {
        Panels target = panels.get();
        return applying && DesktopRemote.active() && !keepOpen.isEmpty() && target != null
                && keepOpen.equals(target.patch_remotePanelId()) && RemoteLyricsSession.ownsOpenPanel();
    }

    static void update(String video, Object item) {
        if (!DesktopRemote.active() || video.isEmpty()) return;
        Requests source = requests.get();
        Panels target = panels.get();
        if (!video.equals(identity)) {
            rememberPanel();
            identity = video; requested = ""; generation++;
            View view = target == null ? null : target.patch_remotePanelView();
            if (view != null) view.setAlpha(0f);
        }
        if (source == null || target == null || item == null || video.equals(requested)) return;
        requested = video;
        long token = ++generation;
        View view = target.patch_remotePanelView();
        if (view != null) view.setAlpha(0f); // Never leave lyrics from the previous identity visible.
        Object cached = cache.get(video);
        if (cached != null) { publish(target, cached); return; }
        loader.execute(() -> {
            Future<?> future = null;
            try {
                future = source.patch_remoteNext(item);
                Object response = future.get(10, TimeUnit.SECONDS);
                String actual = source.patch_remoteResponseId(response);
                if (!video.equals(actual)) throw new IllegalStateException("Watch-next identity mismatch: expected " + video + ", received " + actual);
                Utils.runOnMainThread(() -> {
                    if (token != generation || !DesktopRemote.active()) return;
                    cache.put(video, response);
                    if (cache.size() > 32) cache.remove(cache.keySet().iterator().next());
                    publish(target, response);
                });
            } catch (Exception error) {
                if (future != null) future.cancel(true);
                android.util.Log.w("MusicRemote", "Remote lyrics watch-next lookup failed", error);
                Utils.runOnMainThread(() -> { if (token == generation) requested = ""; });
            }
        });
    }

    private static void publish(Panels target, Object response) {
        applying = true;
        try {
            Actions buttons = actions.get();
            if (buttons != null) buttons.patch_remoteActions(response);
            target.patch_remotePanels(response);
            if (!keepOpen.isEmpty() && !keepOpen.equals(target.patch_remotePanelId()))
                target.patch_remoteOpenPanel(keepOpen);
            android.util.Log.d("MusicRemote", "Lyrics restore wanted=" + keepOpen + "; actual=" + target.patch_remotePanelId());
            android.util.Log.d("MusicRemote", "Published remote watch-next engagement panels; panel=" + target.patch_remotePanelView().getResources().getResourceEntryName(target.patch_remotePanelView().getId()));
        } finally {
            applying = false;
            View view = target.patch_remotePanelView();
            if (view != null) view.setAlpha(1f);
        }
    }

    static void restore() {
        generation++; requested = ""; identity = "";
        keepOpen = "";
        Panels target = panels.get();
        if (target != null && local != null) publish(target, local);
    }
    private RemoteLyrics() {}
}
