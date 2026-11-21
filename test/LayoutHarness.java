package app.morphe.extension.music.patches.jam;

import android.view.View;
import android.view.ViewGroup;
import com.google.android.apps.youtube.music.watchpage.ui.WatchWhileLayout;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;

/**
 * Drives RemoteLayout.prepare against a stub watch layout to prove the relayout loop is gone.
 * The strategy stubs live in the default package (as on the real device ABI), so counters are
 * read through reflection.
 */
public final class LayoutHarness {
    public static final class BrowseView extends View implements RemoteLayout.BrowseRefresh {
        boolean ready;
        int calls;
        public boolean patch_remoteRefresh() { calls++; return ready; }
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static long counter(Object owner, String name) {
        try {
            Field field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return ((Number) field.get(owner)).longValue();
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("missing counter " + name, error);
        }
    }

    private static void checkCounters(Object strategy, long l, long m, long p, long o, long n, long k, String message) {
        check(counter(strategy, "l") == l && counter(strategy, "m") == m && counter(strategy, "p") == p
                && counter(strategy, "o") == o && counter(strategy, "n") == n && counter(strategy, "k") == k, message);
    }

    private static int lastWidth = -1, lastHeight = -1;

    private static void prepare(WatchWhileLayout watch, int width, int height) {
        lastWidth = width;
        lastHeight = height;
        RemoteLayout.prepare(watch, View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
    }

    private static void replaySameGeometryTimes(WatchWhileLayout watch, Object strategy, int times) {
        long l = counter(strategy, "l"), m = counter(strategy, "m"), p = counter(strategy, "p"),
                o = counter(strategy, "o"), n = counter(strategy, "n"), k = counter(strategy, "k");
        int j = watch.jCount;
        for (int pass = 0; pass < times; pass++) {
            prepare(watch, lastWidth, lastHeight);
            check(counter(strategy, "l") == l && counter(strategy, "m") == m && counter(strategy, "p") == p
                    && counter(strategy, "o") == o && counter(strategy, "n") == n && counter(strategy, "k") == k
                    && watch.jCount == j, "Unchanged geometry must not re-run native strategy calls (pass " + pass + ")");
        }
    }

    private static Object makeRqx(WatchWhileLayout watch) throws Exception {
        Constructor<?> constructor = Class.forName("rqx").getConstructor(Object.class, Object.class);
        return constructor.newInstance(watch, watch);
    }

    public static void main(String[] args) throws Exception {
        check(RemoteLayout.gridKey("collection", 4).equals(RemoteLayout.gridKey("collection", 4)),
                "An unchanged grid must retain its binder key");
        check(!RemoteLayout.gridKey("collection", 4).equals(RemoteLayout.gridKey("collection", 9)),
                "A grid span change must recreate construction-time binder geometry");
        check(RemoteLayout.gridKey(RemoteLayout.gridKey("collection", 9), 4).equals(RemoteLayout.gridKey("collection", 4)),
                "Repeated builds must not accumulate key suffixes");
        WatchWhileLayout watch = new WatchWhileLayout();
        BrowseView browse = new BrowseView();
        watch.af = browse;
        watch.af.layoutParams = new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 2000);
        watch.ap = new ViewGroup() {};
        watch.ap.layoutParams = new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        watch.ap.parent = watch;
        watch.ah = new View();
        watch.ah.measuredHeight = 120;
        View queue = new View();
        queue.parent = watch.ap;
        queue.layoutParams = new ViewGroup.LayoutParams(3600, 1008);
        Object behavior = Class.forName("hqx").getConstructor().newInstance();
        watch.aF = behavior;

        // Split applies once with the phone strategy and no repeated geometry churn.
        Object initial = Class.forName("rqu").getConstructor(Object.class, Object.class).newInstance(watch, watch);
        watch.bx = initial;
        check(watch.bx.getClass().getName().equals("rqu"), "stub strategy must not trigger replacement");
        watch.bn = WatchWhileLayout.njd.c;
        check(RemoteLayout.measureWidth(watch, 3600, 2400) == 1800,
                "Native geometry must receive the pane width before computing child sizes");
        prepare(watch, 3600, 2400);
        check(RemoteLayout.strategyWidth(watch) == 1800,
                "Pager inset must use the column rather than the full window");
        check(lastWidth == 3600, "prepare recorded geometry");
        checkCounters(initial, 1, 1, 1, 1, 1, 0, "split must apply once without a replacement");
        check(counter(behavior, "last") == watch.bAnswer + watch.be, "PlayerPageBehavior reserve must match native read");
        check(watch.af.getLayoutParams().width == 1800, "browse column must take the left half");
        check(watch.ap.getLayoutParams().width == 1800, "player column must take the right half");
        check(RemoteLayout.elementWidthDp(1200f) == 600f,
                "Elements templates must receive column dp width, not the display width");
        check(RemoteLayout.elementWidthDp(240f) == 240f,
                "Narrow nested Elements roots must retain their smaller width");
        RemoteLayout.sizeQueue(queue, 1800, 1008);
        check(queue.layoutParams.width == 1800 && queue.layoutParams.height == 2227,
                "Queue must fill the column below the compact header, not 42 percent of the window");
        int panelSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY);
        watch.engagement = new View();
        watch.engagement.parent = watch.ap;
        prepare(watch, 3600, 2400);
        check(View.MeasureSpec.getSize(RemoteLayout.panelHeightSpec(watch.engagement, panelSpec)) == 2400 + watch.be,
                "A lazily attached engagement panel must restore the bottom inset to reach the actual edge");
        check(!((ViewGroup) watch.ap).getClipToPadding(),
                "The overlay parent must not clip away the restored bottom gesture area");
        check(RemoteLayout.panelHeightSpec(queue, panelSpec) == panelSpec,
                "Other Coordinator children retain their original inset constraints");
        replaySameGeometryTimes(watch, initial, 50);
        check(View.posted.isEmpty(), "Unchanged measure passes must not republish Elements or rebuild grids");

        // Expansion must wait until native strategy/behavior layout has finished.
        watch.bn = WatchWhileLayout.njd.b;
        prepare(watch, 3600, 2400);
        check(watch.jCount == 0, "must not expand using stale onMeasure offsets");
        watch.width = 3600;
        watch.height = 2400;
        RemoteLayout.place(watch);
        RemoteLayout.place(watch);
        check(View.posted.size() == 2, "one expansion and one browse refresh must be queued");
        View.posted.remove(0).run();
        View.posted.remove(0).run();
        check(watch.jCount == 1 && watch.lastJ == WatchWhileLayout.njd.c, "minimized player must expand after layout");
        for (int pass = 0; pass < 50; pass++) RemoteLayout.place(watch);
        // Discard the unready browse refresh, not a player expansion.
        check(View.posted.size() == 1, "settling player must not restart its expansion");
        View.posted.remove(0).run();
        replaySameGeometryTimes(watch, initial, 50);
        check(watch.jCount == 1, "minimized override must not loop");
        // A native resize can leave the sheet collapsed without changing bn or
        // geometry. Reconcile from place(), not only prepare()'s changed branch.
        watch.aE.D = 4;
        RemoteLayout.place(watch);
        View.posted.remove(0).run();
        View.posted.remove(0).run();
        check(watch.jCount == 2, "unchanged cached state must not suppress a lost expansion");

        // A queued expansion must not run after returning to a narrow window.
        watch.aE.D = 4;
        RemoteLayout.place(watch);

        // Narrow windows restore and stop calling the adapter.
        watch.bn = WatchWhileLayout.njd.c;
        prepare(watch, 1200, 2400);
        while (!View.posted.isEmpty()) View.posted.remove(0).run();
        check(watch.jCount == 2, "leaving split must cancel deferred expansion");
        check(RemoteLayout.measureWidth(watch, 1200, 2400) == 1200,
                "Narrow windows must retain native geometry");
        check(watch.pCount == 1, "restore must reselect the native strategy");
        check(watch.af.getLayoutParams().width == ViewGroup.LayoutParams.MATCH_PARENT, "restore returns browse to full width");
        check(RemoteLayout.elementWidthDp(1200f) == 1200f, "Leaving split restores the full Elements viewport");
        RemoteLayout.sizeQueue(queue, 1200, 1008);
        check(queue.layoutParams.height == 1008 && RemoteLayout.panelHeightSpec(watch.engagement, panelSpec) == panelSpec,
                "Outside split, native queue height and engagement insets must remain unchanged");
        check(((ViewGroup) watch.ap).getClipToPadding(), "Leaving split restores the native parent's clipping policy");
        long o = counter(initial, "o");
        prepare(watch, 1200, 2400);
        check(counter(initial, "o") == o, "restore must not loop");

        // Native strategy replacement still happens when the strategy object changes identity.
        watch.bx = makeRqx(watch);
        watch.bn = WatchWhileLayout.njd.c;
        prepare(watch, 3600, 2400);
        check(watch.bx != initial && watch.bx.getClass().getName().equals("rqu"), "native strategy must be replaced");
        Object replacement = watch.bx;
        checkCounters(replacement, 1, 1, 1, 1, 1, 1, "replacement must be constructed once and driven once");
        replaySameGeometryTimes(watch, replacement, 50);

        // A native step can reset both panes to full width without any state change;
        // place() must detect the drift and re-stamp.
        browse.calls = 0;
        watch.width = 3600;
        watch.height = 2400;
        watch.af.layoutParams.width = 3600;
        watch.ap.layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT;
        RemoteLayout.place(watch);
        check(watch.af.layoutParams.width == 1800, "place() must re-stamp a drifted browse pane");
        check(watch.ap.layoutParams.width == 1800, "place() must re-stamp a drifted player pane");
        check(View.posted.size() == 1, "First split content must schedule one native refresh");
        View.posted.remove(0).run();
        check(browse.calls == 1, "Native refresh must wait for browse readiness");
        browse.ready = true;
        RemoteLayout.place(watch);
        View.posted.remove(0).run();
        check(browse.calls == 2, "Newly attached cached content must refresh at pane width");
        for (int i = 0; i < 100; i++) RemoteLayout.place(watch);
        check(View.posted.isEmpty() && browse.calls == 2,
                "Ordinary scrolling/layout must never repeatedly refresh browse content");

        System.out.println("PASS: split layout replays native strategy only on geometry or state changes");
        System.exit(0);
    }
}
