package app.morphe.extension.music.patches.jam;

import android.os.Handler;
import android.os.Looper;
import java.lang.ref.WeakReference;
import org.json.JSONObject;

/** Feeds presentation-only native track/progress streams. Never invokes the local playback engine. */
public final class RemoteNativeUi {
    public interface Tracks { void patch_remoteTrack(Object item); }
    public interface Progress { void patch_remoteProgress(Object previous, long position, long duration); }
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile WeakReference<Tracks> tracks = new WeakReference<>(null);
    private static volatile WeakReference<Progress> progress = new WeakReference<>(null);
    private static volatile Object localItem, localProgress;
    private static Object rendered;
    private static boolean ticking;

    public static void capture(Tracks sink) { tracks = new WeakReference<>(sink); }
    public static void captureProgress(Progress sink) { progress = new WeakReference<>(sink); }
    public static long position() { return JamClock.position(); }
    public static long duration() {
        JSONObject clock = JamUI.latest.optJSONObject("clock");
        return clock == null ? 0 : clock.optLong("duration");
    }
    public static boolean track(Tracks sink, Object item) {
        capture(sink); localItem = item;
        return DesktopRemote.active();
    }
    public static boolean progress(Progress sink, Object event) {
        progress = new WeakReference<>(sink); localProgress = event;
        return DesktopRemote.active();
    }

    static void update() {
        if (!DesktopRemote.active()) return;
        Tracks sink = tracks.get();
        Object item = JamMirror.nativeMetadata() ? JamMirror.now() : null;
        JSONObject clock = JamUI.latest.optJSONObject("clock");
        RemoteLyrics.rememberPanel();
        if (sink != null && item != null && item != rendered) {
            rendered = item;
            android.util.Log.d("MusicRemote", "Publishing native remote UI track; clock ready=" + (progress.get() != null));
            sink.patch_remoteTrack(item);
        }
        // Restore panel state after the native metadata event, including cache hits.
        if (clock != null) RemoteLyrics.update(clock.optString("videoId"), item);
        if (!ticking) { ticking = true; main.post(tick); }
    }
    private static final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!DesktopRemote.active()) { ticking = false; return; }
            RemoteLyricsSession.refresh();
            Progress sink = progress.get();
            JSONObject clock = JamUI.latest.optJSONObject("clock");
            if (sink != null && clock != null) try {
                sink.patch_remoteProgress(localProgress, JamClock.position(), clock.optLong("duration"));
            } catch (Exception error) {
                android.util.Log.w("MusicRemote", "Native remote progress update failed", error);
            }
            main.postDelayed(this, 100);
        }
    };

    static void restore() {
        RemoteControls.restore();
        RemoteLyricsSession.restore();
        RemoteLyrics.restore();
        main.removeCallbacks(tick); ticking = false; rendered = null;
        Tracks sink = tracks.get();
        if (sink != null && localItem != null) sink.patch_remoteTrack(localItem);
    }
    private RemoteNativeUi() {}
}
