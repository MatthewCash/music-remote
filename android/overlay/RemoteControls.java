package app.morphe.extension.music.patches.jam;

import android.view.View;
import java.util.Map;
import java.util.WeakHashMap;
import org.json.JSONObject;

/** Desktop transport owns skip-button affordances, not the paused local queue. */
public final class RemoteControls {
    private static final Map<View, State> originals = new WeakHashMap<>();
    private static final class State {
        final float alpha;
        final boolean enabled;
        final CharSequence description;
        State(View view) { alpha = view.getAlpha(); enabled = view.isEnabled(); description = view.getContentDescription(); }
        void restore(View view) { view.setAlpha(alpha); view.setEnabled(enabled); view.setContentDescription(description); }
    }
    public static void render(View root) {
        if (!DesktopRemote.active()) return;
        JSONObject clock = JamUI.latest.optJSONObject("clock");
        boolean available = DesktopRemote.connected() && clock != null && clock.optBoolean("playbackControl", true);
        for (String name : new String[]{"player_control_next_button", "player_control_previous_button",
                "mini_player_next_button", "mini_player_previous_button"}) {
            int id = root.getResources().getIdentifier(name, "id", root.getContext().getPackageName());
            View button = id == 0 ? null : root.findViewById(id);
            if (button == null) continue;
            if (!originals.containsKey(button)) originals.put(button, new State(button));
            boolean next = name.contains("next");
            String label = "accessibility_" + (next ? "next" : "previous") + "_track_" + (available ? "enabled" : "disabled");
            int resource = root.getResources().getIdentifier(label, "string", root.getContext().getPackageName());
            button.setAlpha(available ? 1f : .38f);
            button.setEnabled(available);
            button.setContentDescription(resource == 0 ? (next ? "Next track" : "Previous track") + (available ? "" : " unavailable")
                    : root.getResources().getString(resource));
        }
    }
    static void restore() {
        for (Map.Entry<View, State> entry : originals.entrySet()) entry.getValue().restore(entry.getKey());
        originals.clear();
    }
    private RemoteControls() {}
}
