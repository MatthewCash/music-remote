package app.morphe.extension.music.patches.jam;

import java.lang.reflect.Method;
import org.json.JSONArray;
import org.json.JSONObject;

/** Optional presentation-only adapter for Morphe's custom lyrics manager. */
public final class RemoteLyricsSession {
    private static boolean checked;
    private static Object manager;
    private static Method update, restore, panelOpen, panelRefresh;
    private static long lastPanelCheck;
    private static String delivered = "";

    private static void discover() {
        if (checked) return;
        checked = true;
        try {
            Class<?> type = Class.forName("app.morphe.extension.music.patches.lyrics.LyricsManager");
            update = type.getMethod("remoteUpdate", String.class, String.class, String.class,
                    long.class, long.class, boolean.class);
            restore = type.getMethod("remoteRestore");
            manager = type.getMethod("getInstance").invoke(null);
            Class<?> installer = Class.forName("app.morphe.extension.music.patches.lyrics.ui.LyricsPanelInstaller");
            panelOpen = installer.getMethod("isLyricsPanelOpen");
            panelRefresh = installer.getMethod("ensureRemoteLyricsPanel");
        } catch (ClassNotFoundException ignored) {
            // The base Morphe build has no custom lyrics manager.
        } catch (Exception error) {
            android.util.Log.w("MusicRemote", "Custom lyrics adapter unavailable", error);
        }
    }

    public static String videoId(String local) {
        JSONObject clock = JamUI.latest.optJSONObject("clock");
        return DesktopRemote.active() && clock != null ? clock.optString("videoId") : local;
    }

    public static long position(long local) {
        return DesktopRemote.active() ? JamClock.position() : local;
    }

    public static long duration(long local) {
        return DesktopRemote.active() ? RemoteNativeUi.duration() : local;
    }

    /** A lyric tap is a desktop seek, never a mutation of the paused local player. */
    public static boolean seekTo(long position) {
        if (DesktopRemote.active()) return JamClock.offerSeek(position);
        return app.morphe.extension.music.shared.VideoInformation.seekTo(position);
    }

    /** This renderer follows the remote identity itself; its native shell can survive a track change. */
    static boolean ownsOpenPanel() {
        discover();
        if (manager == null || update == null || panelOpen == null) return false;
        try { return Boolean.TRUE.equals(panelOpen.invoke(null)); }
        catch (Exception error) { return false; }
    }

    static void refresh() {
        if (!DesktopRemote.active()) return;
        discover();
        if (manager == null || update == null) return;
        long now = System.nanoTime() / 1000000;
        if (panelOpen != null && panelRefresh != null && now - lastPanelCheck >= 1000) {
            lastPanelCheck = now;
            try {
                // Remote watch-next registration can replace the native panel without
                // running the usual local-player component notification.
                if (Boolean.TRUE.equals(panelOpen.invoke(null))) panelRefresh.invoke(null);
            } catch (Exception error) {
                android.util.Log.w("MusicRemote", "Remote lyrics panel refresh failed", error);
            }
        }
        JSONObject clock = JamUI.latest.optJSONObject("clock");
        JSONArray rows = JamUI.latest.optJSONArray("items");
        if (clock == null || rows == null) return;
        String video = clock.optString("videoId");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || !video.equals(row.optString("videoId"))) continue;
            try {
                update.invoke(manager, video, row.optString("title"), row.optString("artist"),
                        clock.optLong("duration"), JamClock.position(), clock.optBoolean("playing"));
                if (!video.equals(delivered)) {
                    delivered = video;
                    android.util.Log.d("MusicRemote", "Custom lyrics track=" + video + " title=" + row.optString("title"));
                }
            } catch (Exception error) {
                android.util.Log.w("MusicRemote", "Custom remote lyrics update failed", error);
            }
            return;
        }
    }

    static void restore() {
        if (manager == null || restore == null) return;
        try { restore.invoke(manager); }
        catch (Exception error) { android.util.Log.w("MusicRemote", "Local lyrics restore failed", error); }
    }

    private RemoteLyricsSession() {}
}
