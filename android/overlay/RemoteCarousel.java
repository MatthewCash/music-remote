package app.morphe.extension.music.patches.jam;

import android.view.View;
import android.view.ViewParent;
import app.morphe.extension.shared.Logger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Native pager data and selection bridge. Never handles touch events or local audio. */
public final class RemoteCarousel {
    /** Also implemented by the native observable-list interface (not java.util.List). */
    public interface Items {
        Object get(int index);
    }

    public interface Controller {
        void patch_remoteCarousel(int index);
    }

    private static final Set<Controller> controllers = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<Object, Boolean> dragging = new WeakHashMap<>();
    private static final NativeQueueList empty = new NativeQueueList();
    private static boolean rendering;

    public static void capture(Controller controller) {
        controllers.add(controller);
        if (DesktopRemote.active()) refresh();
    }

    public static Object list(Object local) {
        if (!DesktopRemote.active()) return local;
        NativeQueueList remote = JamMirror.carousel();
        return remote == null ? empty : remote;
    }

    public static Object item(Object list, int index) {
        return ((Items) list).get(index);
    }

    public static int count() {
        return ((NativeQueueList) list(null)).size();
    }

    public static void state(Object callback, int state) {
        if (!DesktopRemote.active()) { dragging.remove(callback); return; }
        if (state == 1 && !rendering) dragging.put(callback, true);
        else if (state == 0) dragging.remove(callback);
    }

    public static boolean selected(Object callback, int index) {
        if (!DesktopRemote.active()) return false;
        boolean user = Boolean.TRUE.equals(dragging.remove(callback));
        if (rendering || !user) return true;
        NativeQueueList rows = JamMirror.carousel();
        int current = JamMirror.current(rows);
        if (rows == null || index < 0 || index >= rows.size() || index == current) return true;
        try {
            Object item = rows.get(index);
            YouTubeMusicBridge.QueueAccess access = YouTubeMusicBridge.access();
            JamUI.call(DesktopRemote.context(), JamUI.command("PLAY")
                    .put("item", Long.toString(access.patch_jamItemId(item)))
                    .put("videoId", access.patch_jamVideoId(item)), response -> {
                // Authoritative state wins, including on failure. Never fall through locally.
                refresh();
            });
        } catch (Exception error) {
            Logger.printInfo(() -> "Remote carousel selection failed", error);
            refresh();
        }
        return true;
    }

    static void refresh() {
        if (rendering) return;
        rendering = true;
        dragging.clear();
        try {
            NativeQueueList rows = JamMirror.carousel();
            int index = rows == null ? -1 : JamMirror.current(rows);
            for (Controller controller : new ArrayList<>(controllers)) {
                try { controller.patch_remoteCarousel(index); }
                catch (Exception error) { Logger.printInfo(() -> "Remote carousel refresh failed", error); }
            }
        } finally { rendering = false; }
    }

    /** Page artwork belongs to its row, not the global now-playing cover override. */
    public static boolean page(View view) {
        for (View node = view; node != null;) {
            try {
                String name = node.getResources().getResourceEntryName(node.getId());
                if (name.equals("swipeable_thumbnail_item_container")
                        || name.equals("swipeable_mini_player_item_container")
                        || name.equals("swipeable_thumbnail")
                        || name.equals("swipeable_mini_player_thumbnail")
                        || name.equals("swipeable_thumbnail_aspect_ratio_container")) return true;
            } catch (android.content.res.Resources.NotFoundException ignored) { }
            ViewParent parent = node.getParent();
            node = parent instanceof View ? (View) parent : null;
        }
        return false;
    }
}
