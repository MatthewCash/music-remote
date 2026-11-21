package app.morphe.extension.music.patches.jam;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Observe native account History without touching Home or playback. */
public final class CarAccountHistory {
    private static final String HISTORY = "FEmusic_history";
    private static final Executor worker = Executors.newSingleThreadExecutor();
    private static volatile String account = "guest";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile Scan scan;
    private static volatile Object browseClient;

    static String accountKey() { return account; }

    static void armScan(boolean playlists) { scan = new Scan(account, playlists); }

    private static boolean playlist(String page) {
        return "LM".equals(page) || (page != null && (page.matches("VL[A-Za-z0-9_-]+")
                || page.startsWith("playlist_tagVL") || page.startsWith("entity_tagVL")));
    }

    private static boolean liked(String page) {
        return page.equals("LM") || page.equals("VLLM") || page.startsWith("playlist_tagVLLM")
                || page.startsWith("entity_tagVLLM");
    }

    /** Drive only the visible native History list, using its normal pagination. */
    private static final class Scan implements Runnable {
        final String key;
        final boolean playlists;
        String page;
        final long deadline = SystemClock.elapsedRealtime() + 20 * 60_000L;
        long lastMovement;
        int advances;
        WeakReference<Object> fragment = new WeakReference<>(null);
        Scan(String key, boolean playlists) { this.key = key; this.playlists = playlists; }

        void bind(Object owner, String page) {
            this.page = page;
            fragment = new WeakReference<>(owner);
            lastMovement = SystemClock.elapsedRealtime();
            main.removeCallbacks(this);
            main.postDelayed(this, 500);
        }

        @Override public void run() {
            if (scan != this) return;
            Object owner = fragment.get();
            long now = SystemClock.elapsedRealtime();
            try {
                if (owner != null && key.equals(account) && now < deadline && now - lastMovement < 15_000
                        && !Boolean.TRUE.equals(invoke(owner, "isHidden"))
                        && invoke(owner, "getView") instanceof View root && root.isShown()) {
                    if (!page.equals(invoke(field(owner, page.contains("_tag") ? "X" : "B"), "f"))) {
                        scan = null;
                        return;
                    }
                    int id = root.getResources().getIdentifier("section_list_content", "id", root.getContext().getPackageName());
                    View list = id == 0 ? null : root.findViewById(id);
                    if (page.contains("_tag") && invoke(owner, "fZ") instanceof Optional<?> tab && tab.isPresent()
                            && field(tab.get(), "g") instanceof View activeList) list = activeList;
                    if (list != null && list.isShown() && list.hasWindowFocus() && list.canScrollVertically(1)) {
                        list.scrollBy(0, Math.max(1, list.getHeight() * 3 / 4));
                        lastMovement = now;
                        if (++advances == 1) Log.i("CarAccountHistory", "Advancing native track list");
                    }
                    main.postDelayed(this, 750);
                    return;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
            Log.i("CarAccountHistory", "Scan stopped after " + advances + " scroll steps");
            scan = null;
        }
    }

    public static void account(Object observer) {
        try {
            account = identityKey(invoke(field(observer, "d"), "e"));
        } catch (ReflectiveOperationException | java.security.NoSuchAlgorithmException | RuntimeException ignored) { }
    }

    private static String identityKey(Object identity)
            throws ReflectiveOperationException, java.security.NoSuchAlgorithmException {
        String id = (String) invoke(identity, "e");
        if (id == null || id.isEmpty()) id = (String) invoke(identity, "b");
        return id == null || id.isEmpty() ? "guest" : Base64.encodeToString(
                MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8)),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    public static void rememberBrowseClient(Object client) { browseClient = client; }

    // Called from the constrained download job, never the UI thread. Use the
    // native transport directly: no navigation and no persistent browse-cache hit.
    static void syncRecent(Context context, BooleanSupplier active) {
        Object client = browseClient;
        if (client == null || !active.getAsBoolean()) return;
        Future<?> requestFuture = null;
        try {
            Object identities = field(client, "a");
            String key = identityKey(invoke(identities, "e"));
            account = key;
            if (key.equals("guest") || !CarAutoSaveActivity.beginHistorySync(context, key)) return;
            Object request = invoke(client, "f");
            request.getClass().getMethod("J", String.class).invoke(request, HISTORY);
            if (!active.getAsBoolean() || !key.equals(identityKey(invoke(request, "i")))) return;
            requestFuture = (Future<?>) client.getClass().getMethod("i", Class.forName("apuh"), Executor.class)
                    .invoke(client, request, (Executor) Runnable::run);
            Object response = requestFuture.get(12, TimeUnit.SECONDS);
            if (response == null || !Boolean.FALSE.equals(invoke(response, "g"))) return;
            Object proto = field(response, "a");
            Set<String> ids = CarBrowseData.tracks((byte[]) invoke(proto, "toByteArray"));
            if (!active.getAsBoolean() || !key.equals(account) || !key.equals(identityKey(invoke(identities, "e")))) return;
            CarAutoSaveActivity.recordHistorySync(context, key, ids);
            Log.i("CarAccountHistory", "Synced recent History: " + ids.size() + " tracks");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            Log.w("CarAccountHistory", "Recent History sync failed: " + failure.getClass().getSimpleName());
        } finally {
            if (requestFuture != null && !requestFuture.isDone()) requestFuture.cancel(true);
        }
    }

    public static void browse(Object fragment, Object model) {
        try {
            String page = (String) invoke(model, "f");
            if (!HISTORY.equals(page) && !playlist(page)) return;
            Object status = field(model, "f");
            if (!(status instanceof Enum<?>) || ((Enum<?>) status).ordinal() != 2) return;
            Object response = field(model, "g");
            if (response != null && (playlist(page) || Boolean.FALSE.equals(invoke(response, "g")))) {
                capture(fragment, field(response, "a"), page);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }

    public static void continuation(Object fragment, Object response) {
        try {
            String page = (String) invoke(field(fragment, "B"), "f");
            if (!HISTORY.equals(page) && !playlist(page)) return;
            Object proto = invoke(response, "b");
            if (proto != null && proto.getClass().getName().equals("apes")) proto = field(proto, "a");
            capture(fragment, proto, page);
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }

    public static void playlistModel(Object fragment, Object model) {
        if (scan == null || !scan.playlists || model == null) return;
        try {
            String page = (String) invoke(model, "f");
            if (!playlist(page)) return;
            Object response = field(model, "g");
            if (response != null && response.getClass().getName().equals("apeh")) capture(fragment, field(response, "a"), page);
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }

    public static void playlistRenderer(Object fragment, Object renderer) {
        if (scan == null || !scan.playlists) return;
        try {
            String page = (String) invoke(field(fragment, "X"), "f");
            if (playlist(page)) capture(fragment, renderer, page);
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }

    private static void capture(Object fragment, Object proto, String page) throws ReflectiveOperationException {
        View root = (View) invoke(fragment, "getView");
        if (root == null || proto == null) return;
        Context context = root.getContext().getApplicationContext();
        Scan active = scan;
        boolean library = playlist(page);
        if (library && (active == null || !active.playlists || !active.key.equals(account))) return;
        if (!CarAutoSaveActivity.configured(context) && active == null) return;
        String key = account;
        worker.execute(() -> {
            try {
                Set<String> ids = CarBrowseData.tracks((byte[]) invoke(proto, "toByteArray"));
                if (!ids.isEmpty()) CarAutoSaveActivity.learnTracks(context, key, ids,
                        !library ? "native_" : liked(page) ? "liked_" : "playlist_");
                if (active != null && active.key.equals(key) && active.playlists == library) {
                    boolean enough = CarAutoSaveActivity.candidateCount(context, key) >= CarHistory.SCAN_TARGET;
                    main.post(() -> {
                        if (scan != active || !key.equals(account)) return;
                        if (enough) scan = null;
                        else active.bind(fragment, page);
                    });
                }
            } catch (ReflectiveOperationException | java.io.IOException | RuntimeException ignored) { }
        });
    }

    static Object field(Object owner, String name) throws ReflectiveOperationException {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }

    static Object invoke(Object owner, String name) throws ReflectiveOperationException {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method.invoke(owner);
            } catch (NoSuchMethodException ignored) { }
        }
        throw new NoSuchMethodException(name);
    }
}
