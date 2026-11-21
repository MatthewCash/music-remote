package app.morphe.extension.music.patches.jam;

import android.view.View;
import android.view.ViewGroup;
import org.json.JSONObject;

/** Own an activity-visible screen-on request; never clear native playback window flags. */
public final class RemoteScreen {
    private static final String TAG = "music-remote-screen-on";

    public static void attach(View decor, boolean remote, JSONObject snapshot) {
        if (!(decor instanceof ViewGroup)) return;
        View anchor = decor.findViewWithTag(TAG);
        if (anchor == null) {
            // Keep this outside the toolbar: full-screen player pages may hide it.
            // A transparent, non-interactive view owns only our screen-on request.
            anchor = new View(decor.getContext());
            anchor.setTag(TAG);
            anchor.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            ((ViewGroup) decor).addView(anchor, new ViewGroup.LayoutParams(1, 1));
        }
        update(anchor, remote, snapshot);
    }

    public static void refresh(View decor, boolean remote, JSONObject snapshot) {
        update(decor.findViewWithTag(TAG), remote, snapshot);
    }

    public static void update(View toggle, boolean remote, JSONObject snapshot) {
        if (toggle == null) return;
        JSONObject session = snapshot == null ? null : snapshot.optJSONObject("session");
        JSONObject clock = snapshot == null ? null : snapshot.optJSONObject("clock");
        boolean keep = remote && session != null && session.optBoolean("online") && clock != null
                && (clock.optBoolean("playing") || clock.optBoolean("buffering"));
        // Android honors this only while the view is visible. No wake lock,
        // permission, forced wake/unlock, or background display ownership.
        if (toggle.getKeepScreenOn() != keep) toggle.setKeepScreenOn(keep);
    }

    private RemoteScreen() {}
}
