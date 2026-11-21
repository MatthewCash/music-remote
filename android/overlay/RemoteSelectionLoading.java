package app.morphe.extension.music.patches.jam;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Theme-native loading indicators over the existing play controls while a selection is pending. */
public final class RemoteSelectionLoading {
    private static final Map<View, List<Indicator>> indicators = new WeakHashMap<>();
    private static final class Indicator {
        final WeakReference<View> button;
        final WeakReference<ProgressBar> spinner;
        final float alpha;
        Indicator(View button, ProgressBar spinner) {
            this.button = new WeakReference<>(button); this.spinner = new WeakReference<>(spinner); alpha = button.getAlpha();
        }
    }

    private static View find(View root, String name) {
        try {
            if (name.equals(root.getResources().getResourceEntryName(root.getId()))) return root;
        } catch (android.content.res.Resources.NotFoundException ignored) { }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), name);
                if (found != null) return found;
            }
        }
        return null;
    }

    static void render(View root, boolean pending) {
        if (!(root instanceof FrameLayout)) return;
        List<Indicator> existing = indicators.get(root);
        if (!pending) {
            if (existing != null) for (Indicator indicator : existing) {
                View button = indicator.button.get(); ProgressBar spinner = indicator.spinner.get();
                if (button != null) button.setAlpha(indicator.alpha);
                if (spinner != null) ((FrameLayout) root).removeView(spinner);
            }
            indicators.remove(root);
            return;
        }
        if (existing == null) { existing = new ArrayList<>(); indicators.put(root, existing); }
        for (String name : new String[]{"player_control_play_pause_replay_button", "mini_player_play_pause_replay_button"}) {
            View button = find(root, name);
            if (button == null || !button.isShown() || button.getWidth() == 0) continue;
            ProgressBar spinner = null;
            for (Indicator indicator : existing) if (indicator.button.get() == button) spinner = indicator.spinner.get();
            if (spinner == null) {
                spinner = new ProgressBar(root.getContext());
                spinner.setIndeterminate(true); spinner.setClickable(false);
                spinner.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                existing.add(new Indicator(button, spinner));
                ((FrameLayout) root).addView(spinner);
            }
            int[] origin = new int[2], target = new int[2];
            root.getLocationOnScreen(origin); button.getLocationOnScreen(target);
            int size = Math.max(1, Math.min(button.getWidth(), button.getHeight()) / 2);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.LEFT);
            params.leftMargin = target[0] - origin[0] + (button.getWidth() - size) / 2;
            params.topMargin = target[1] - origin[1] + (button.getHeight() - size) / 2;
            spinner.setLayoutParams(params); button.setAlpha(0f);
        }
    }

    private RemoteSelectionLoading() {}
}
