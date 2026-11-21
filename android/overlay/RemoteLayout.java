package app.morphe.extension.music.patches.jam;

import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Keeps native browsing on the left and the native watch page on the right in a tablet-sized
 * window, for both local and remote playback.
 *
 * <p>The watch page owns both the browse fragment and the player sheet. The wide player
 * strategy normally draws player controls on the left half and the queue on the right half,
 * which hides browse entirely. This adapter constrains the player sheet to the right half and
 * asks the phone-shaped strategy to lay out the sheet inside that half. It never edits playback
 * or queue state.</p>
 */
public final class RemoteLayout {
    private static boolean reported;
    private static final String WATCH = "com.google.android.apps.youtube.music.watchpage.ui.WatchWhileLayout";
    private static final Map<View, Views> cache = new WeakHashMap<>();
    private static volatile int paneWidthDp;
    private static java.util.function.Predicate<View> offlineBrowseRebind;
    static int browsePaneWidthDp() { return paneWidthDp; }
    static void setOfflineBrowseRebind(java.util.function.Predicate<View> callback) { offlineBrowseRebind = callback; }
    public interface BrowseRefresh { boolean patch_remoteRefresh(); }
    /** Elements' local layout environment must describe a column, not the display. */
    public static float elementWidthDp(float windowWidthDp) {
        int pane = paneWidthDp;
        return pane > 0 ? Math.min(windowWidthDp, pane) : windowWidthDp;
    }

    /** A RecyclerBinder's grid span is construction-time state, not a mutable prop. */
    public static String gridKey(String key, int span) {
        String marker = "$remote-grid:";
        int previous = key.indexOf(marker);
        return (previous < 0 ? key : key.substring(0, previous)) + marker + span;
    }

    /** CoordinatorLayout otherwise subtracts the gesture inset from this overlay. */
    public static int panelHeightSpec(Object value, int spec) {
        if (paneWidthDp <= 0 || View.MeasureSpec.getMode(spec) == View.MeasureSpec.UNSPECIFIED) return spec;
        for (Map.Entry<View, Views> entry : cache.entrySet()) {
            Views views = entry.getValue();
            if (views.applied && value == views.engagement) {
                int inset = Math.max(0, Math.round(number(entry.getKey(), "be", 0f)));
                Object parent = views.engagement.getParent();
                if (parent instanceof ViewGroup && parent != views.panelInsetParent) {
                    if (views.panelInsetParent != null) views.panelInsetParent.setClipToPadding(views.panelClipToPadding);
                    views.panelInsetParent = (ViewGroup) parent;
                    views.panelClipToPadding = views.panelInsetParent.getClipToPadding();
                    // Its native bottom padding remains useful for positioning,
                    // but must not clip the overlay restored into the gesture area.
                    views.panelInsetParent.setClipToPadding(false);
                }
                return View.MeasureSpec.makeMeasureSpec(View.MeasureSpec.getSize(spec) + inset,
                        View.MeasureSpec.getMode(spec));
            }
        }
        return spec;
    }

    /** Replace only the queue's native size input, before it is measured. */
    public static void sizeQueue(Object value, int width, int nativeHeight) {
        if (!(value instanceof View)) return;
        View queue = (View) value;
        int height = nativeHeight;
        for (View current = queue; current != null;) {
            Views views = cache.get(current);
            if (views != null && views.applied) {
                Object inset = invoke(current, "C", new Class<?>[0]);
                View header = object(current, "ah");
                if (inset instanceof Number && header != null) {
                    int available = views.height - ((Number) inset).intValue() - header.getMeasuredHeight();
                    if (available > 0) height = available;
                }
                break;
            }
            Object parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        ViewGroup.LayoutParams params = queue.getLayoutParams();
        if (params == null || params.width == width && params.height == height) return;
        params.width = width;
        params.height = height;
        queue.setLayoutParams(params);
    }

    /** Width supplied to native strategy geometry on every native measure pass. */
    public static int measureWidth(Object layout, int width, int heightSpec) {
        if (!(layout instanceof ViewGroup)) return width;
        ViewGroup watch = (ViewGroup) layout;
        float density = watch.getResources().getDisplayMetrics().density;
        Object state = field(watch, "bn");
        Field stateField = field(watch.getClass(), "bn");
        if (stateField == null || state == null) return width;
        Class<?> type = stateField.getType();
        return width >= Math.round(840 * density)
                && View.MeasureSpec.getSize(heightSpec) >= Math.round(600 * density)
                && state != enumConstant(type, "a") && state != enumConstant(type, "g")
                ? width / 2 : width;
    }

    public static int strategyWidth(Object layout) {
        View watch = (View) layout;
        Views views = cache.get(watch);
        return views != null && views.applied ? views.width / 2 : watch.getMeasuredWidth();
    }

    private static final class Views {
        final View fragment, player, panel;
        View engagement;
        ViewGroup panelInsetParent;
        boolean panelClipToPadding;
        int peek = -1;
        View navigation;
        int playerGravity, panelGravity;
        boolean applied;
        int refreshedWidth;
        boolean refreshPending;
        boolean expansionPending;
        // Measure and layout passes are hot; replay the adapter only on real changes.
        Object state, strategy;
        int width = -1, height = -1, reserve = Integer.MIN_VALUE, browseHeight;
        Views(View fragment, View player, View panel) {
            this.fragment = fragment;
            this.player = player;
            this.panel = panel;
            playerGravity = gravity(player);
            panelGravity = panel == null ? 0 : gravity(panel);
        }
    }

    public static void prepare(Object layout, int widthSpec, int heightSpec) {
        try {
            if (!(layout instanceof ViewGroup)) return;
            ViewGroup watch = (ViewGroup) layout;
            if (!watch.getClass().getName().equals(WATCH)) return;
            int width = View.MeasureSpec.getSize(widthSpec);
            int height = View.MeasureSpec.getSize(heightSpec);
            Views views = views(watch);
            if (views == null || width <= 0 || height <= 0) return;
            // The native engagement controller can attach its panel after the
            // first watch-page measure. Do not permanently cache a missing view.
            if (views.engagement == null || views.engagement.getParent() == null)
                views.engagement = named(watch, "watch_engagement_panel");
            Resources resources = watch.getResources();
            DisplayMetrics metrics = resources.getDisplayMetrics();
            Object state = field(watch, "bn");
            Object strategy = field(watch, "bx");
            Class<?> stateType = field(watch.getClass(), "bn").getType();
            boolean split = width >= Math.round(840 * metrics.density)
                    && height >= Math.round(600 * metrics.density)
                    && state != null && state != enumConstant(stateType, "a")
                    && state != enumConstant(stateType, "g");
            // The heavy native strategy replay only matters on real changes, but the
            // native onMeasure itself re-stamps the fragment full-width and feeds the
            // strategy the full window before this hook, so the pane params must be
            // re-stamped on every pass before super.onMeasure measures the children.
            boolean changed = state != views.state || width != views.width
                    || height != views.height || strategy != views.strategy;
            views.state = state;
            views.width = width;
            views.height = height;
            views.strategy = strategy;
            if (!split) {
                paneWidthDp = 0;
                restore(watch, views, width, height);
                return;
            }
            views.applied = true;
            int pane = width / 2;
            paneWidthDp = Math.round(pane / metrics.density);
            {
                ViewGroup.LayoutParams fragmentParams = views.fragment.getLayoutParams();
                int browseHeight = fragmentParams == null ? height : fragmentParams.height;
                if (views.navigation != null) {
                    int navigationHeight = views.navigation.getMeasuredHeight();
                    browseHeight = height - (navigationHeight > 0 ? navigationHeight : Math.round(64 * metrics.density));
                }
                views.browseHeight = browseHeight;
            }
            size(views.fragment, pane, views.browseHeight, Gravity.TOP | Gravity.START);
            size(views.player, pane, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.END);
            if (views.panel != null) size(views.panel, pane, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.END);
            if (!changed) return;
            if (strategy == null) return;
            if (!strategy.getClass().getName().equals("rqu")) {
                strategy = replace(watch, strategy);
                if (strategy == null) return;
                views.strategy = strategy;
            }
            Field peekField = field(watch.getClass(), "aH");
            if (peekField == null) return;
            if (views.peek < 0) views.peek = peekField.getInt(watch);
            int peek = Math.max(views.peek, Math.round(96 * metrics.density));
            if (peekField.getInt(watch) != peek) peekField.setInt(watch, peek);
            Object behavior = field(watch, "aF");
            Object reserve = invoke(watch, "B", new Class<?>[0]);
            if (reserve instanceof Integer && behavior != null) {
                int desired = (Integer) reserve + ((Number) field(watch, "be")).intValue();
                if (views.reserve != desired) {
                    views.reserve = desired;
                    invoke(behavior, "t", new Class<?>[]{int.class}, desired);
                }
            }
            // Re-run the phone-shaped geometry with the width of the right column only.
            invoke(strategy, "l", new Class<?>[]{int.class, int.class}, pane, height);
            invoke(strategy, "m", new Class<?>[]{int.class}, height);
            invoke(strategy, "p", new Class<?>[]{float.class}, number(watch, "bo", 0f));
            invoke(strategy, "o", new Class<?>[0]);
            invoke(strategy, "n", new Class<?>[0]);
            ViewGroup.LayoutParams fragmentParams = views.fragment.getLayoutParams();
            int browseHeight = fragmentParams == null ? height : fragmentParams.height;
            if (views.navigation != null) {
                int navigationHeight = views.navigation.getMeasuredHeight();
                browseHeight = height - (navigationHeight > 0 ? navigationHeight : Math.round(64 * metrics.density));
            }
            views.browseHeight = browseHeight;
            size(views.fragment, pane, browseHeight, Gravity.TOP | Gravity.START);
            size(views.player, pane, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.END);
            if (views.panel != null) size(views.panel, pane, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.END);
            views.applied = true;
        } catch (Throwable error) {
            report(error);
        }
    }

    private static Views views(ViewGroup watch) {
        Views cached = cache.get(watch);
        if (cached != null) return cached;
        View fragment = named(watch, "fragment_container");
        if (fragment == null) fragment = object(watch, "af");
        View player = named(watch, "player_page");
        if (player == null) player = object(watch, "ap");
        if (fragment == null || player == null) return null;
        Views result = new Views(fragment, player, named(watch, "watch_engagement_panel_wrapper"));
        result.engagement = named(watch, "watch_engagement_panel");
        result.navigation = named(watch.getRootView(), "pivot_bar");
        cache.put(watch, result);
        watch.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {}
            @Override public void onViewDetachedFromWindow(View view) {
                Views detached = cache.remove(view);
                if (detached != null) try { restore((ViewGroup) view, detached, view.getWidth(), view.getHeight()); }
                catch (Exception error) { report(error); }
                view.removeOnAttachStateChangeListener(this);
            }
        });
        return result;
    }

    private static View named(View root, String name) {
        try {
            int id = root.getResources().getIdentifier(name, "id", root.getContext().getPackageName());
            return id == 0 ? null : root.findViewById(id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T object(Object owner, String name) {
        try {
            Field field = field(owner.getClass(), name);
            return field == null ? null : (T) field.get(owner);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static float number(Object owner, String name, float fallback) {
        Object value = object(owner, name);
        return value instanceof Number ? ((Number) value).floatValue() : fallback;
    }

    private static Object enumConstant(Class<?> type, String name) {
        try {
            Field field = field(type, name);
            return field == null ? null : field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object field(Object owner, String name) {
        try {
            Field field = field(owner.getClass(), name);
            return field == null ? null : field.get(owner);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // Measure passes run several times a second; field lookups must not walk the
    // hierarchy and regain access on each one.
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

    /** Construct the phone-shaped strategy with the existing strategy's native owner. */
    private static Object replace(ViewGroup watch, Object strategy) {
        try {
            Object owner = object(strategy, "b");
            if (owner == null) return null;
            Class<?> type = Class.forName("rqu", true, watch.getClass().getClassLoader());
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                Class<?>[] parameters = constructor.getParameterTypes();
                if (parameters.length != 2 || !parameters[0].isInstance(watch) || !parameters[1].isInstance(owner)) continue;
                constructor.setAccessible(true);
                Object replacement = constructor.newInstance(watch, owner);
                Field field = field(watch.getClass(), "bx");
                if (field == null) return null;
                field.set(watch, replacement);
                invoke(replacement, "k", new Class<?>[0]);
                return replacement;
            }
            report(new IllegalStateException("No phone strategy constructor: " + java.util.Arrays.toString(type.getDeclaredConstructors())));
        } catch (Throwable error) {
            report(error);
            // Fall through to the existing strategy.
        }
        return null;
    }

    private static Object invoke(Object target, String name, Class<?>[] parameters, Object... arguments) {
        try {
            Method method = method(target.getClass(), name, parameters);
            method.setAccessible(true);
            return method.invoke(target, arguments);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final Map<Class<?>, Map<String, Method>> methods = new WeakHashMap<>();

    private static Method method(Class<?> type, String name, Class<?>[] parameters) throws NoSuchMethodException {
        Map<String, Method> remembered = methods.get(type);
        if (remembered == null) {
            remembered = new HashMap<>();
            methods.put(type, remembered);
        }
        String key = name + Arrays.toString(parameters);
        Method cached = remembered.get(key);
        if (cached == null) {
            cached = type.getMethod(name, parameters);
            remembered.put(key, cached);
        }
        return cached;
    }

    private static void report(Throwable error) {
        if (!reported) { reported = true; android.util.Log.w("MusicRemoteLayout", "Native split layout unavailable", error); }
    }

    public static void place(Object layout) {
        if (!(layout instanceof ViewGroup)) return;
        ViewGroup watch = (ViewGroup) layout;
        Views views = cache.get(watch);
        if (views == null) return;
        if (!views.applied) {
            if (offlineBrowseRebind != null && views.refreshedWidth != -1) {
                views.refreshedWidth = -1;
                watch.post(() -> { if (!views.applied) offlineBrowseRebind.test(views.fragment); });
            }
            return;
        }
        expandPlayer(watch, views);
        refreshBrowse(watch, views);
        views.player.setTranslationX(watch.getWidth() / 2f - views.player.getLeft());
        // Native steps (fragment transactions and watch-layout resets) can move both panes
        // back to full width without changing the watched state, so re-stamp on drift.
        int pane = watch.getWidth() / 2;
        if (views.browseHeight != 0 && (views.fragment.getLayoutParams().width != pane
                || views.player.getLayoutParams().width != pane)) {
            size(views.fragment, pane, views.browseHeight, Gravity.TOP | Gravity.START);
            size(views.player, pane, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.END);
            if (views.panel != null) size(views.panel, pane, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.END);
        }
        if (views.engagement != null && views.engagement.getVisibility() == View.VISIBLE) {
            View panel = views.engagement;
            int width = watch.getWidth() / 2;
            // Native modal sizing uses the whole window and can exceed the column width.
            if (panel.getMeasuredWidth() != width || panel.getLeft() != 0) {
                int top = panel.getTop(), height = panel.getMeasuredHeight();
                panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                panel.layout(0, top, width, top + height);
            }
        }
        if (views.fragment.getImportantForAccessibility() != View.IMPORTANT_FOR_ACCESSIBILITY_YES) {
            views.fragment.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        }
        if (views.navigation != null) {
            size(views.navigation, watch.getWidth() / 2, views.navigation.getLayoutParams().height, Gravity.BOTTOM | Gravity.START);
            views.navigation.setVisibility(View.VISIBLE);
            views.navigation.setTranslationY(0f);
            views.navigation.setAlpha(1f);
        }
    }


    /** Reject a native minimize request before it updates the sheet or starts its animator. */
    public static boolean blockPlayerMinimize(Object layout, Object target) {
        if (!(layout instanceof ViewGroup watch)) return false;
        Views views = cache.get(watch);
        return views != null && views.applied && target instanceof Enum<?> state
                && "MINIMIZED".equals(state.name());
    }

    private static boolean minimized(View watch) {
        Field stateField = field(watch.getClass(), "bn");
        Object behavior = field(watch, "aE");
        // Do not restart a drag/settle animation on every frame. The native state
        // can still say MINIMIZED until that animation completes.
        return stateField != null && field(watch, "bn") == enumConstant(stateField.getType(), "b")
                && number(behavior, "D", 4f) == 4f;
    }

    private static void expandPlayer(ViewGroup watch, Views views) {
        if (views.expansionPending || !minimized(watch)) return;
        views.expansionPending = true;
        // Resizing rebuilds strategy geometry and bottom-sheet offsets during
        // measure/layout. An expansion requested from onMeasure can be overwritten
        // by that work, with no subsequent state change to trigger another attempt.
        watch.post(() -> {
            views.expansionPending = false;
            if (cache.get(watch) != views || !views.applied || !minimized(watch)) return;
            Field stateField = field(watch.getClass(), "bn");
            Class<?> stateType = stateField.getType();
            invoke(watch, "J", new Class<?>[]{stateType}, enumConstant(stateType, "c"));
            android.util.Log.d("MusicRemoteLayout", "Expanded persistent player after split layout");
        });
    }

    private static void restore(ViewGroup watch, Views views, int width, int height) throws Exception {
        if (!views.applied) return;
        paneWidthDp = 0;
        views.refreshedWidth = 0;
        if (views.panelInsetParent != null) {
            views.panelInsetParent.setClipToPadding(views.panelClipToPadding);
            views.panelInsetParent = null;
        }
        views.reserve = Integer.MIN_VALUE;
        if (views.peek >= 0) {
            Field peekField = field(watch.getClass(), "aH");
            if (peekField != null && peekField.getInt(watch) != views.peek) peekField.setInt(watch, views.peek);
        }
        // Re-select for the current window, not the size/orientation that entered split mode.
        invoke(watch, "P", new Class<?>[0]);
        Object strategy = field(watch, "bx");
        Object state = field(watch, "bn");
        Class<?> stateType = field(watch.getClass(), "bn").getType();
        if (state != field(stateType, "g").get(null)) {
            invoke(strategy, "l", new Class<?>[]{int.class, int.class}, width, height);
            invoke(strategy, "m", new Class<?>[]{int.class}, height);
            invoke(strategy, "p", new Class<?>[]{float.class}, number(watch, "bo", 0f));
            invoke(strategy, "o", new Class<?>[0]);
        }
        size(views.fragment, ViewGroup.LayoutParams.MATCH_PARENT, views.fragment.getLayoutParams().height, Gravity.TOP | Gravity.START);
        size(views.player, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, views.playerGravity);
        views.player.setTranslationX(0f);
        if (views.panel != null) size(views.panel, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, views.panelGravity);
        views.applied = false;
        if (views.navigation != null) size(views.navigation, ViewGroup.LayoutParams.MATCH_PARENT, views.navigation.getLayoutParams().height, Gravity.BOTTOM | Gravity.START);
    }

    private static BrowseRefresh browseRefresh(View view) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (view instanceof BrowseRefresh) return (BrowseRefresh) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                BrowseRefresh refresh = browseRefresh(group.getChildAt(i));
                if (refresh != null) return refresh;
            }
        }
        return null;
    }

    static boolean requestBrowseRefresh(View root) {
        BrowseRefresh refresh = browseRefresh(root);
        return refresh != null && refresh.patch_remoteRefresh();
    }

    private static void refreshBrowse(View watch, Views views) {
        int width = views.width;
        if (views.refreshedWidth == width || views.refreshPending) return;
        BrowseRefresh refresh = browseRefresh(views.fragment);
        if (refresh == null) return;
        views.refreshPending = true;
        watch.post(() -> {
            views.refreshPending = false;
            if (!views.applied || views.width != width) return;
            // Cached Home materializations predate the split. Use the native
            // refresh once, after content has attached, rather than repeatedly
            // measuring/rebuilding stale card trees on every scroll frame.
            if ((offlineBrowseRebind != null && offlineBrowseRebind.test(views.fragment)) || refresh.patch_remoteRefresh()) {
                views.refreshedWidth = width;
                android.util.Log.d("MusicRemoteLayout", "Refreshed cached browse content for pane width=" + width / 2);
            }
        });
    }

    private static int gravity(View view) {
        try { return view.getLayoutParams().getClass().getField("gravity").getInt(view.getLayoutParams()); }
        catch (Exception ignored) { return 0; }
    }

    private static void size(View view, int width, int height, int gravity) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params == null) return;
        if (params.width == width && params.height == height && gravity(view) == gravity) return;
        params.width = width;
        params.height = height;
        try {
            Field field = params.getClass().getField("gravity");
            field.setInt(params, gravity);
        } catch (Throwable ignored) {
            // Some layout params have no gravity field.
        }
        view.setLayoutParams(params);
    }

    private RemoteLayout() {}
}
