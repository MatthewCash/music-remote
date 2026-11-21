package app.morphe.extension.music.patches.jam;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.music.patches.lyrics.ui.LyricsPanelInstaller;
import app.morphe.extension.music.shared.VideoInformation;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.settings.BooleanSetting;

/**
 * Opens the native lyrics panel when the player sheet is shown, including the
 * split layout where the player is always visible.
 *
 * <p>This never invokes playback or panel APIs directly. It clicks the same
 * native Lyrics control the user would, and only once per track/player entry so
 * closing the panel is not fought.</p>
 */
public final class AutoLyrics {
    public static final BooleanSetting ENABLED =
            new BooleanSetting("morphe_music_lyrics_auto_open", false, false);

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final long CHECK_INTERVAL_MS = 400;
    private static final long RETRY_INTERVAL_MS = 250;
    private static final int ATTEMPTS = 12;

    private static long lastCheck;
    private static String attempted = "";
    private static String clicked = "";

    /** Called from WatchWhileLayout.onMeasure before native geometry. */
    public static void onMeasure(Object layout, int widthSpec, int heightSpec) {
        if (!ENABLED.get() || !(layout instanceof View)) return;
        View watch = (View) layout;
        long now = SystemClock.uptimeMillis();
        if (now - lastCheck < CHECK_INTERVAL_MS) return;
        lastCheck = now;
        try {
            if (!watch.isAttachedToWindow() || watch.getWindowVisibility() != View.VISIBLE
                    || !watch.isShown()) {
                attempted = "";
                return;
            }
            if (!playerScreen(watch, widthSpec, heightSpec)) {
                // Leaving the player screen allows the same track to open again.
                attempted = "";
                clicked = "";
                return;
            }
            String video = RemoteLyricsSession.videoId(VideoInformation.getVideoId());
            if (video.isEmpty() || video.equals(attempted)) return;
            attempted = video;
            if (video.equals(clicked)) return;
            watch.post(() -> attempt(watch, video, ATTEMPTS));
        } catch (Throwable error) {
            android.util.Log.w("MusicRemote", "Auto-open lyrics check failed", error);
        }
    }

    private static boolean playerScreen(View watch, int widthSpec, int heightSpec) {
        Object state = field(watch, "bn");
        if (state == null) return false;
        Class<?> type = state.getClass();
        Object maximized = enumConstant(type, "c");
        if (maximized == null) return false;
        if (state == maximized) return true; // Player sheet expanded on a phone.
        // The split layout keeps the player expanded. Cover the first measure
        // before the native expansion callback has set the state.
        Object hidden = enumConstant(type, "a");
        Object closed = enumConstant(type, "g");
        if (hidden == null || closed == null || state == hidden || state == closed) return false;
        float density = watch.getResources().getDisplayMetrics().density;
        int width = View.MeasureSpec.getSize(widthSpec);
        int height = View.MeasureSpec.getSize(heightSpec);
        return width >= Math.round(840 * density) && height >= Math.round(600 * density);
    }

    private static void attempt(View watch, String video, int remaining) {
        if (!ENABLED.get() || !video.equals(attempted)
                || !watch.isAttachedToWindow() || !watch.isShown()) return;
        if (open(watch)) {
            clicked = video;
            return;
        }
        if (remaining > 0) {
            main.postDelayed(() -> attempt(watch, video, remaining - 1), RETRY_INTERVAL_MS);
        } else {
            attempted = "";
        }
    }

    private static boolean open(View watch) {
        try {
            if (LyricsPanelInstaller.isLyricsPanelOpen()) return true;
            LyricsPanelInstaller.enableLyricsButton();
        } catch (Throwable ignored) {
            // The custom lyrics patch may not be selected; the native button still works.
        }
        return tap(watch, lyricsTitle(watch));
    }

    private static String lyricsTitle(View view) {
        try {
            int id = ResourceUtils.getStringIdentifier("lyrics_tab_title");
            if (id != 0) return view.getContext().getResources().getString(id);
        } catch (Throwable ignored) {
            // Fall through to the default label.
        }
        return "Lyrics";
    }

    private static boolean tap(View root, String title) {
        if (root.getVisibility() != View.VISIBLE) return false;
        CharSequence description = root.getContentDescription();
        if (description != null && root.isClickable() && matches(description.toString(), title)) {
            if (!root.isEnabled()) root.setEnabled(true);
            if (root.performClick()) return true;
            return dispatchTap(root);
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (tap(group.getChildAt(i), title)) return true;
            }
        }
        return false;
    }

    private static boolean matches(String description, String title) {
        String lower = description.toLowerCase(Locale.ROOT);
        return description.equalsIgnoreCase(title)
                || (!title.isEmpty() && lower.contains(title.toLowerCase(Locale.ROOT)))
                || lower.contains("lyric");
    }

    /** Some native controls handle clicks through their touch listener only. */
    private static boolean dispatchTap(View view) {
        if (view.getWidth() <= 0 || view.getHeight() <= 0) return false;
        long now = SystemClock.uptimeMillis();
        float x = view.getWidth() / 2f;
        float y = view.getHeight() / 2f;
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(now, now + 40, MotionEvent.ACTION_UP, x, y, 0);
        boolean handled = view.dispatchTouchEvent(down) | view.dispatchTouchEvent(up);
        down.recycle();
        up.recycle();
        return handled;
    }

    private static final Map<Class<?>, Map<String, Field>> fields = new WeakHashMap<>();

    private static Field field(Class<?> type, String name) {
        Map<String, Field> remembered = fields.get(type);
        if (remembered == null) {
            remembered = new HashMap<>();
            fields.put(type, remembered);
        }
        Field cached = remembered.get(name);
        if (cached != null) return cached;
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                remembered.put(name, field);
                return field;
            } catch (NoSuchFieldException ignored) {
                // Try the next class in the hierarchy.
            }
        }
        return null;
    }

    private static Object field(Object owner, String name) {
        try {
            Field field = field(owner.getClass(), name);
            return field == null ? null : field.get(owner);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object enumConstant(Class<?> type, String name) {
        try {
            Field field = field(type, name);
            return field == null ? null : field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private AutoLyrics() {}
}
