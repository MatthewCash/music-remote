package app.morphe.extension.music.patches.jam;

import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.method.MovementMethod;
import android.text.style.ClickableSpan;
import android.view.View;
import android.widget.TextView;
import java.util.Map;
import java.util.WeakHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/** Preserve real desktop artist/album browse runs when the native queue response has only an artist. */
public final class RemoteLabels {
    private static final Map<TextView, State> originals = new WeakHashMap<>();
    private static final class State {
        final MovementMethod movement;
        final boolean clickable, longClickable, focusable;
        State(TextView view) {
            movement = view.getMovementMethod(); clickable = view.isClickable();
            longClickable = view.isLongClickable(); focusable = view.isFocusable();
        }
        void restore(TextView view) {
            view.setMovementMethod(movement); view.setClickable(clickable);
            view.setLongClickable(longClickable); view.setFocusable(focusable);
        }
    }

    private static boolean mini(TextView view) {
        try {
            String name = view.getResources().getResourceEntryName(view.getId());
            return name.startsWith("mini_player_") || name.startsWith("swipeable_mini_player_");
        } catch (android.content.res.Resources.NotFoundException ignored) { return false; }
    }

    private static void plainMini(TextView view) {
        if (!originals.containsKey(view)) originals.put(view, new State(view));
        // Let the native mini-player parent own taps and expansion gestures.
        if (view.getMovementMethod() != null) view.setMovementMethod(null);
        if (view.isClickable()) view.setClickable(false);
        if (view.isLongClickable()) view.setLongClickable(false);
        if (view.isFocusable()) view.setFocusable(false);
    }

    /** Pager labels retain their own row's text, not the global current byline. */
    public static void setMiniText(TextView view, CharSequence text) {
        if (DesktopRemote.active()) {
            plainMini(view);
            view.setText(text == null ? null : text.toString());
        } else {
            State original = originals.remove(view);
            if (original != null) original.restore(view);
            view.setText(text);
        }
    }

    static CharSequence text(TextView view, boolean title, CharSequence fallback) {
        if (DesktopRemote.active() && mini(view)) {
            plainMini(view);
            return fallback == null ? null : fallback.toString();
        }
        JSONArray runs = DesktopRemote.active() && JamMirror.active() && !title ? JamMirror.byline() : null;
        SpannableStringBuilder text = new SpannableStringBuilder();
        boolean linked = false;
        if (runs != null) for (int i = 0; i < Math.min(32, runs.length()); i++) {
            JSONObject run = runs.optJSONObject(i);
            if (run == null) continue;
            String value = run.optString("text"), id = run.optString("browseId"), params = run.optString("params");
            if (value.length() > 1024) continue;
            int start = text.length(); text.append(value);
            if (value.isEmpty()) continue;
            try { RemoteBrowse.command(id, params); } catch (IllegalArgumentException ignored) { continue; }
            linked = true;
            text.setSpan(new ClickableSpan() {
                @Override public void onClick(View ignored) { JamPlayback.browse(id, params); }
                @Override public void updateDrawState(TextPaint paint) { paint.setUnderlineText(false); }
            }, start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (linked) {
            if (!originals.containsKey(view)) originals.put(view, new State(view));
            view.setMovementMethod(LinkMovementMethod.getInstance());
            return text;
        }
        State original = originals.remove(view);
        if (original != null) original.restore(view);
        return fallback;
    }
    private RemoteLabels() {}
}
