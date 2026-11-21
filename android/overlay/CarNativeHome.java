package app.morphe.extension.music.patches.jam;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadata;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;
import android.view.View;

import app.morphe.extension.music.patches.downloads.OfflineTrack;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static app.morphe.extension.music.patches.jam.CarAccountHistory.field;
import static app.morphe.extension.music.patches.jam.CarAccountHistory.invoke;

/** Replays filtered Browse responses through the stock Home renderer and stock local-file player. */
public final class CarNativeHome {
    private static final String HOME = "FEmusic_home", LOCAL = "morphe-offline-home:";
    private static final int LIMIT = 6_000_000;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static final ExecutorService presentation = Executors.newSingleThreadExecutor();
    private static final ExecutorService lyricsPresentation = Executors.newSingleThreadExecutor();
    private static final Map<Object, State> pages = new WeakHashMap<>();
    private static final Map<String, Object> snapshots = new HashMap<>();
    private static volatile List<OfflineTrack> playback = Collections.emptyList();
    private static volatile OfflineTrack currentOffline;
    private record LocalClock(WeakReference<Object> owner, String path, android.media.MediaPlayer player) {}
    private static volatile LocalClock localClock;

    public static void captureLocalClock(Object owner, Context context, Uri uri) {
        if (uri == null || !"file".equals(uri.getScheme())) return;
        String path = uri.getPath();
        File directory = CarAutoSaveActivity.directory(context);
        if (path == null || directory == null || !directory.equals(new File(path).getParentFile())) return;
        localClock = new LocalClock(new WeakReference<>(owner), path, null);
    }

    public static void prepareLocalClock(Object owner, android.media.MediaPlayer player) {
        LocalClock clock = localClock;
        if (clock != null && clock.owner().get() == owner) localClock = new LocalClock(clock.owner(), clock.path(), player);
    }

    public static void releaseLocalClock(Object owner) {
        LocalClock clock = localClock;
        if (clock != null && clock.owner().get() == owner) localClock = null;
    }

    public static long localLyricsPosition(Uri uri, String title, String artist) {
        LocalClock clock = localClock;
        OfflineTrack track = lyricsTrack(uri, title, artist);
        if (clock == null || clock.player() == null || track == null
                || !track.audioFile().getAbsolutePath().equals(clock.path())) return -1;
        try { return clock.player().getCurrentPosition(); }
        catch (IllegalStateException ignored) { return -1; }
    }

    static OfflineTrack lyricsTrack(Uri uri, String title, String artist) {
        OfflineTrack track = currentOffline;
        if (uri != null && "file".equals(uri.getScheme())) {
            for (OfflineTrack candidate : playback) {
                if (candidate.audioFile().getAbsolutePath().equals(uri.getPath()) && candidate.audioFile().isFile()) return candidate;
            }
        }
        return track != null && track.audioFile().isFile() && track.displayTitle().equalsIgnoreCase(title)
                && track.displayArtist().equalsIgnoreCase(artist) ? track : null;
    }

    static boolean inOfflineQueue(String id) {
        OfflineTrack current = currentOffline;
        if (current != null && id.equals(current.videoId())) return true;
        for (OfflineTrack track : playback) if (id.equals(track.videoId())) return true;
        return false;
    }
    private static volatile Bitmap activeCover;
    private static final String LYRICS_ACTION = "morphe:car-native-lyrics-action";
    private static final String OFFLINE_ICON = "morphe:car-offline-icon";
    private static WeakReference<Object> actionRenderer = new WeakReference<>(null);
    private static final Map<View, Long> actionAttempts = new WeakHashMap<>();
    private static final Map<View, Object> displayedOnlineActions = new WeakHashMap<>();
    private static final Map<View, Integer> hiddenOfflineActions = new WeakHashMap<>();
    private static final Map<View, Float> offlineActionOffsets = new WeakHashMap<>();
    private static final Map<View, Integer> offlineLyricsLayers = new WeakHashMap<>();
    private static final Map<View, android.graphics.drawable.Drawable> offlineLyricsPills = new WeakHashMap<>();
    private static final Map<View, Object> pendingLyricsReplay = new WeakHashMap<>();
    private static Object savedLyricsActions;
    private static String savedLyricsAccount;
    // Elements draws the label without a TextView. Lift the cached action's foreground
    // colors in its own layer, preserving alpha, the icon, and the native hit target.
    private static final android.graphics.Paint OFFLINE_LYRICS_CONTRAST = offlineLyricsContrast();

    private static android.graphics.Paint offlineLyricsContrast() {
        var paint = new android.graphics.Paint();
        paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[]{
                .14f, 0, 0, 0, 219,
                0, .14f, 0, 0, 219,
                0, 0, .14f, 0, 219,
                0, 0, 0, 1, 0
        }));
        return paint;
    }

    private static void brightenOfflineLyrics(View button) {
        if (button == null || offlineLyricsLayers.containsKey(button)) return;
        offlineLyricsLayers.put(button, button.getLayerType());
        if (button.getBackground() == null) {
            // The cached Elements action can omit the online chip's tinted surface.
            // Match that surface on the actual hit target, not its wider list cell.
            var pill = new android.graphics.drawable.GradientDrawable();
            pill.setColor(0x1affffff);
            pill.setCornerRadius(100 * button.getResources().getDisplayMetrics().density);
            offlineLyricsPills.put(button, pill);
            button.setBackground(pill);
        }
        button.setLayerType(View.LAYER_TYPE_HARDWARE, OFFLINE_LYRICS_CONTRAST);
    }

    private static void clearOfflineLyricsContrast(View view) {
        Integer layer = offlineLyricsLayers.remove(view);
        if (layer != null) view.setLayerType(layer, null);
        var pill = offlineLyricsPills.remove(view);
        if (pill != null && pill == view.getBackground()) view.setBackground(null);
    }
    private static boolean replayingActions;
    private static Object offlinePanel;
    private static String offlinePanelAccount;
    private static String loadingPanelAccount;
    private static WeakReference<Object> panelOwner = new WeakReference<>(null);
    private static WeakReference<Object> watchNext = new WeakReference<>(null);
    private static OfflineTrack onlineTrack;
    private static OfflineTrack loadingTrack;
    private static Object onlineActions;
    private static String onlineArtist;
    private static String onlineAccount;
    private static long nextPresentationAttempt;
    private static int presentationFailures;
    private static final String ARTIST_LINK = "morphe:car-artist-link";

    public static void captureWatchNext(Object source) { watchNext = new WeakReference<>(source); }

    private static boolean canHydrate() {
        return app.morphe.extension.shared.Utils.isNetworkConnected();
    }

    private static final Runnable checkPresentation = CarNativeHome::refreshNativeLyricsAction;

    private static void hydrate(android.widget.FrameLayout bar) {
        OfflineTrack track = currentOffline;
        if (track == null || !bar.isAttachedToWindow() || !bar.hasWindowFocus()) return;
        String account = CarAccountHistory.accountKey();
        if (!track.equals(onlineTrack) || !account.equals(onlineAccount)) clearOnlinePresentation();
        if (!canHydrate()) {
            clearOnlinePresentation();
            nextPresentationAttempt = 0;
            presentationFailures = 0;
            main.removeCallbacks(checkPresentation);
            main.postDelayed(checkPresentation, 3_000);
            return;
        }
        if ((onlineActions != null && onlineArtist != null) || loadingTrack != null) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now < nextPresentationAttempt) return;
        Object source = watchNext.get();
        if (source == null) return;
        loadingTrack = track;
        boolean needActions = onlineActions == null;
        boolean needArtist = onlineArtist == null;
        presentation.execute(() -> {
            Object actions = null;
            String artist = null;
            java.util.concurrent.Future<?> future = null;
            if (needActions) try {
                Class<?> optional = type("j$.util.Optional");
                Object none = optional.getMethod("empty").invoke(null);
                Object callback = type("awfm").getConstructor().newInstance();
                future = (java.util.concurrent.Future<?>) callback;
                method(source.getClass(), "e", String.class, String.class, String.class, int.class, String.class,
                        byte[].class, type("awfn"), type("arnv"), optional, optional, optional)
                        .invoke(source, track.videoId(), "", "", 0, "", new byte[0], callback, null, none, none, none);
                Object result = future.get(8, java.util.concurrent.TimeUnit.SECONDS);
                if (result != null && track.videoId().equals(field(result, "b"))) {
                    Object header = field(result, "h");
                    if (header != null) actions = actionPayload(field(header, "k"));
                }
            } catch (Exception failure) { if (future != null) future.cancel(true); }
            if (needArtist && track.equals(currentOffline)) try {
                artist = CarTrackLyrics.findArtist(track.videoId(), track.displayArtist());
            } catch (RuntimeException ignored) { }
            Object buttons = actions;
            String artistId = artist;
            main.post(() -> {
                if (track.equals(loadingTrack)) loadingTrack = null;
                if (!track.equals(currentOffline) || !account.equals(CarAccountHistory.accountKey()) || !canHydrate()) {
                    refreshNativeLyricsAction();
                    return;
                }
                if (buttons != null || artistId != null) {
                    onlineTrack = track;
                    onlineAccount = account;
                    if (buttons != null) onlineActions = buttons;
                    if (artistId != null) onlineArtist = artistId;
                }
                if (onlineActions == null || onlineArtist == null) {
                    int delay = Math.min(60_000, 3_000 << Math.min(5, presentationFailures++));
                    nextPresentationAttempt = android.os.SystemClock.uptimeMillis() + delay;
                    main.removeCallbacks(checkPresentation);
                    main.postDelayed(checkPresentation, delay);
                }
                refreshNativeLyricsAction();
            });
        });
    }

    private static void clearOnlinePresentation() {
        onlineTrack = null;
        onlineAccount = null;
        onlineActions = null;
        onlineArtist = null;
    }

    private static Object actionPayload(Object container) throws ReflectiveOperationException {
        if (container == null) return null;
        Object extension = type("bqlc").getField("a").get(null);
        Object fields = field(container, "j"), descriptor = field(extension, "d");
        Object value = method(fields.getClass(), "l", type("blvu")).invoke(fields, descriptor);
        return value == null ? null : method(extension.getClass(), "c", Object.class).invoke(extension, value);
    }

    private static String panelId(Object payload) throws ReflectiveOperationException {
        return (String) type("aodi").getMethod("c", type("bqri")).invoke(null, payload);
    }

    public static Object nativePanel(Object owner, Object payload) {
        try {
            String id = panelId(payload);
            if (id == null || !id.toLowerCase(java.util.Locale.ROOT).contains("lyrics")) return payload;
            if (currentOffline != null) {
                if (offlinePanel != null && CarAccountHistory.accountKey().equals(offlinePanelAccount)
                        && id.equals(panelId(offlinePanel))) {
                    main.post(app.morphe.extension.music.patches.lyrics.ui.LyricsPanelInstaller::onLyricsPanelDetected);
                    return offlinePanel;
                }
                return payload;
            }
            if (!(field(owner, "c") instanceof android.app.Activity activity) || !CarAutoSaveActivity.configured(activity)) return payload;
            offlinePanel = payload;
            offlinePanelAccount = CarAccountHistory.accountKey();
            persist(activity.getApplicationContext(), CarAccountHistory.accountKey() + "-lyrics-panel", payload);
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
        return payload;
    }

    public static void capturePanelOwner(Object owner, Object container) {
        if (container instanceof View view && view.getId() != 0 && view.getId() == view.getResources()
                .getIdentifier("watch_engagement_panel", "id", view.getContext().getPackageName())) {
            panelOwner = new WeakReference<>(owner);
        }
    }

    private static void bindSavedLyrics(View button) {
        if (button == null || currentOffline == null || panelOwner.get() == null || offlinePanel == null
                || !CarAccountHistory.accountKey().equals(offlinePanelAccount)
                || LYRICS_ACTION.equals(button.getTag())) return;
        button.setTag(LYRICS_ACTION);
        button.setOnClickListener(view -> {
            Object owner = panelOwner.get(), panel = offlinePanel;
            if (owner == null || panel == null || currentOffline == null
                    || !CarAccountHistory.accountKey().equals(offlinePanelAccount)) return;
            try {
                String id = panelId(panel);
                method(owner.getClass(), "s", type("bqri")).invoke(owner, panel);
                Object command = draft("cauv");
                set(command, "d", 1);
                set(command, "e", id);
                Object builder = invoke(type("bowo").getField("a").get(null), "createBuilder");
                method(builder.getClass(), "e", type("blve"), Object.class).invoke(builder,
                        type("cauv").getField("b").get(null), freeze(command));
                method(owner.getClass(), "e", type("bowo"), type("ankj"))
                        .invoke(owner, invoke(builder, "build"), null);
                main.post(app.morphe.extension.music.patches.lyrics.ui.LyricsPanelInstaller::onLyricsPanelDetected);
            } catch (ReflectiveOperationException | RuntimeException e) { Log.w("CarNativeHome", "Open saved lyrics panel", e); }
        });
    }

    private static void loadSavedLyricsPanel(Context context) {
        String account = CarAccountHistory.accountKey();
        if ((account.equals(offlinePanelAccount) && account.equals(savedLyricsAccount)) || account.equals(loadingPanelAccount)) return;
        loadingPanelAccount = account;
        lyricsPresentation.execute(() -> {
            Object panel = null;
            Object actions = null;
            try { panel = restore(context, account + "-lyrics-panel", "bqri"); }
            catch (Exception ignored) { }
            try { actions = restore(context, account + "-native-actions", "bqkt"); }
            catch (Exception ignored) { }
            Object cached = panel;
            Object cachedActions = actions;
            main.post(() -> {
                if (!account.equals(CarAccountHistory.accountKey())) return;
                if (cached != null && !account.equals(offlinePanelAccount)) {
                    offlinePanel = cached;
                    offlinePanelAccount = account;
                }
                if (cachedActions != null && !account.equals(savedLyricsAccount)) {
                    savedLyricsActions = cachedActions;
                    savedLyricsAccount = account;
                }
                refreshNativeLyricsAction();
            });
        });
    }

    public static boolean useSavedPanel(String id) {
        if (currentOffline == null || offlinePanel == null || id == null
                || !CarAccountHistory.accountKey().equals(offlinePanelAccount)) return false;
        try { return id.equals(panelId(offlinePanel)); }
        catch (ReflectiveOperationException | RuntimeException e) { return false; }
    }

    public static void rememberNativeRenderer(Object renderer) {
        try {
            if (field(renderer, "a") instanceof android.widget.FrameLayout bar && bar.getId() != 0
                    && bar.getId() == bar.getResources().getIdentifier("video_action_bar", "id", bar.getContext().getPackageName())) {
                actionRenderer = new WeakReference<>(renderer);
                loadSavedLyricsPanel(bar.getContext().getApplicationContext());
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }

    public static void nativeActions(Object renderer, Object payload) {
        if (replayingActions || payload == null) return;
        try {
            if (!(field(renderer, "a") instanceof android.widget.FrameLayout bar)
                    || bar.getId() != bar.getResources().getIdentifier("video_action_bar", "id", bar.getContext().getPackageName())
                    || !CarAutoSaveActivity.configured(bar.getContext())) return;
            actionRenderer = new WeakReference<>(renderer);
            if (currentOffline != null) return;
            Context context = bar.getContext().getApplicationContext();
            String key = CarAccountHistory.accountKey() + "-native-actions";
            // Commit only a native renderer actually observed displaying Lyrics.
            bar.postDelayed(() -> {
                View lyrics = findLyricsAction(bar, lyricsLabel(bar));
                if (currentOffline == null && bar.isShown() && lyrics != null) {
                    savedLyricsActions = payload;
                    savedLyricsAccount = CarAccountHistory.accountKey();
                    persist(context, key, payload);
                }
            }, 450);
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }
    private static WeakReference<State> active = new WeakReference<>(null);
    private static boolean replay;

    public static MediaMetadata enrichMetadata(MediaMetadata metadata) {
        OfflineTrack previous = currentOffline;
        currentOffline = null;
        if (metadata == null) return null;
        String uri = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_URI);
        State state = active.get();
        boolean offlineHome = state != null && state.fallback;
        String title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
        OfflineTrack match = null;
        for (OfflineTrack track : playback) {
            if (uri != null && uri.equals(Uri.fromFile(track.audioFile()).toString())) { match = track; break; }
            // Device-file metadata does not always carry the file URI, so while the offline
            // Home replacement is on screen match the track the player names instead.
            if ((offlineHome || track.equals(previous)) && (uri == null || !uri.startsWith("http")) && title != null && artist != null
                    && title.equalsIgnoreCase(track.displayTitle())
                    && artist.equalsIgnoreCase(track.displayArtist())) { match = track; break; }
        }
        if (match == null) return metadata;
        currentOffline = match;
        if (!match.equals(previous)) {
            CarAutoSaveActivity.noteOfflinePlay(app.morphe.extension.shared.Utils.getContext(), match.videoId());
            main.post(() -> {
                nextPresentationAttempt = 0;
                presentationFailures = 0;
                refreshNativeLyricsAction();
            });
        }
        MediaMetadata.Builder builder = new MediaMetadata.Builder(metadata)
                .putString(MediaMetadata.METADATA_KEY_MEDIA_URI, Uri.fromFile(match.audioFile()).toString());
        if (match.album() != null && !match.album().isBlank()) builder.putString(MediaMetadata.METADATA_KEY_ALBUM, match.album());
        if (match.artworkFile().isFile()) {
            Bitmap cover = match.equals(previous) ? activeCover : null;
            if (cover == null) {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = 2;
                cover = BitmapFactory.decodeFile(match.artworkFile().getAbsolutePath(), options);
            }
            activeCover = cover;
            if (cover != null) builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover);
        }
        return builder.build();
    }

    /** Replay the original Elements action, never manufacture a lookalike button. */
    public static void lyricsControl(Object view) {
        if (!(view instanceof View root)) return;
        int id = root.getResources().getIdentifier("video_action_bar", "id", root.getContext().getPackageName());
        if (id == 0 || !(root.findViewById(id) instanceof android.widget.FrameLayout bar)) return;
        ensureLyricsAction(bar);
        int songId = root.getResources().getIdentifier("current_song_view", "id", root.getContext().getPackageName());
        int artistId = root.getResources().getIdentifier("artist", "id", root.getContext().getPackageName());
        View song = songId == 0 ? null : root.findViewById(songId);
        View artist = song == null || artistId == 0 ? null : song.findViewById(artistId);
        if (artist != null) bindArtist(artist);
    }

    private static void bindArtist(View view) {
        boolean ours = ARTIST_LINK.equals(view.getTag());
        if (onlineTrack == null || !onlineTrack.equals(currentOffline) || onlineArtist == null) {
            if (ours) { view.setOnClickListener(null); view.setClickable(false); view.setTag(null); }
            return;
        }
        if (ours) return;
        view.setTag(ARTIST_LINK);
        view.setOnClickListener(v -> {
            if (onlineTrack == null || !onlineTrack.equals(currentOffline) || onlineArtist == null
                    || !CarAccountHistory.accountKey().equals(onlineAccount) || !canHydrate()) return;
            var intent = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                    Uri.parse("https://music.youtube.com/channel/" + onlineArtist)).setPackage(v.getContext().getPackageName());
            try { v.getContext().startActivity(intent); }
            catch (android.content.ActivityNotFoundException ignored) { }
        });
    }

    private static void refreshOfflineIcon(State page) {
        View root = page.root;
        int id = root.getResources().getIdentifier("toolbar", "id", root.getContext().getPackageName());
        if (id == 0 || !(root.findViewById(id) instanceof android.view.ViewGroup toolbar)) return;
        View existing = toolbar.findViewWithTag(OFFLINE_ICON);
        boolean offline = page.fallback;
        if ((existing != null) == offline) return;
        toolbar.post(() -> {
            View icon = toolbar.findViewWithTag(OFFLINE_ICON);
            if (!page.fallback || active.get() != page) {
                if (icon != null) toolbar.removeView(icon);
                return;
            }
            if (icon != null || !toolbar.isAttachedToWindow()) return;
            var image = new android.widget.ImageView(toolbar.getContext());
            int size = Math.round(48 * toolbar.getResources().getDisplayMetrics().density);
            int padding = size / 4;
            image.setPadding(padding, padding, padding, padding);
            image.setImageDrawable(new OfflineCloud());
            image.setTag(OFFLINE_ICON);
            image.setContentDescription("Offline mode · saved songs only");
            image.setTooltipText("Offline mode");
            toolbar.addView(image, new android.view.ViewGroup.LayoutParams(size, size));
        });
    }

    private static final class OfflineCloud extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint stroke = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path cloud = new android.graphics.Path();

        OfflineCloud() {
            stroke.setColor(0xffeeeeee);
            stroke.setStyle(android.graphics.Paint.Style.STROKE);
            stroke.setStrokeWidth(1.65f);
            stroke.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            stroke.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            cloud.moveTo(6, 19);
            cloud.cubicTo(0, 19, 0, 10.5f, 5.6f, 10.1f);
            cloud.cubicTo(6.6f, 3, 16.8f, 3, 18.2f, 10.1f);
            cloud.cubicTo(23.8f, 10.4f, 24, 19, 18, 19);
            cloud.close();
        }

        @Override public void draw(android.graphics.Canvas canvas) {
            int layer = canvas.save();
            canvas.translate(getBounds().left, getBounds().top);
            canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
            canvas.drawPath(cloud, stroke);
            canvas.drawLine(10, 11, 14, 15, stroke);
            canvas.drawLine(14, 11, 10, 15, stroke);
            canvas.restoreToCount(layer);
        }

        @Override public void setAlpha(int alpha) { stroke.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { stroke.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private static void refreshNativeLyricsAction() {
        Object renderer = actionRenderer.get();
        try {
            if (renderer != null && field(renderer, "a") instanceof android.widget.FrameLayout bar) { ensureLyricsAction(bar); bar.requestLayout(); }
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }

    // YouTube clears/rebinds its action strip when a local queue advances. Recheck
    // the actual button, rather than treating the lifetime of the bar as one render.
    private static void ensureLyricsAction(android.widget.FrameLayout bar) {
        View button = bar.findViewWithTag(LYRICS_ACTION);
        if (currentOffline == null) {
            if (button != null) clearOfflineLyricsContrast(button);
            clearOnlinePresentation();
            main.removeCallbacks(checkPresentation);
            actionAttempts.remove(bar);
            displayedOnlineActions.remove(bar);
            if (button != null) {
                bar.post(() -> {
                    if (currentOffline != null || bar.findViewWithTag(LYRICS_ACTION) == null) return;
                    Object renderer = actionRenderer.get();
                    try { if (renderer != null && field(renderer, "a") == bar) invoke(renderer, "c"); }
                    catch (ReflectiveOperationException | RuntimeException ignored) { }
                });
            }
            return;
        }
        loadSavedLyricsPanel(bar.getContext().getApplicationContext());
        bindSavedLyrics(findLyricsAction(bar, lyricsLabel(bar)));
        hydrate(bar);
        if (currentOffline.equals(onlineTrack) && onlineActions != null) {
            if (displayedOnlineActions.get(bar) != onlineActions || bar.getChildCount() == 0) {
                Object payload = onlineActions;
                bar.post(() -> {
                    if (onlineTrack == null || !onlineTrack.equals(currentOffline) || onlineActions != payload
                            || !CarAccountHistory.accountKey().equals(onlineAccount) || !canHydrate()
                            || (displayedOnlineActions.get(bar) == payload && bar.getChildCount() > 0)) return;
                    Object renderer = actionRenderer.get();
                    try {
                        if (renderer == null || field(renderer, "a") != bar) return;
                        restoreOfflineActionVisibility(bar);
                        invoke(renderer, "c");
                        displayedOnlineActions.put(bar, payload);
                        bar.setAlpha(1f);
                        bar.setVisibility(View.VISIBLE);
                        method(renderer.getClass(), "b", type("bqkt"), boolean.class).invoke(renderer, payload, false);
                        String account = onlineAccount;
                        bar.postDelayed(() -> {
                            if (displayedOnlineActions.get(bar) != payload || !account.equals(CarAccountHistory.accountKey())
                                    || findLyricsAction(bar, lyricsLabel(bar)) == null) return;
                            savedLyricsActions = payload;
                            savedLyricsAccount = account;
                            persist(bar.getContext().getApplicationContext(), account + "-native-actions", payload);
                        }, 200);
                        Log.i("CarNativeHome", "Restored online actions for saved track");
                    } catch (ReflectiveOperationException | RuntimeException failure) { displayedOnlineActions.remove(bar); }
                });
            }
            return;
        }
        if (displayedOnlineActions.remove(bar) != null) actionAttempts.remove(bar);
        brightenOfflineLyrics(findLyricsAction(bar, lyricsLabel(bar)));
        if (button != null && button.getVisibility() == View.VISIBLE && bar.getVisibility() == View.VISIBLE
                && bar.getAlpha() == 1f) {
            bindLyricsAction(bar, actionRenderer.get(), 0);
            return;
        }
        if (!bar.isAttachedToWindow()) return;
        long now = android.os.SystemClock.uptimeMillis();
        Long last = actionAttempts.get(bar);
        if ((last != null && now - last < 250) || pendingLyricsReplay.containsKey(bar)) return;
        String account = CarAccountHistory.accountKey();
        if (!account.equals(savedLyricsAccount) || savedLyricsActions == null || !account.equals(offlinePanelAccount)) return;
        Object rendererData = savedLyricsActions;
        actionAttempts.put(bar, now);
        pendingLyricsReplay.put(bar, rendererData);
        bar.post(() -> {
            pendingLyricsReplay.remove(bar);
            replayLyricsAction(bar, rendererData, account);
        });
    }

    private static void replayLyricsAction(android.widget.FrameLayout bar, Object payload, String account) {
        if (currentOffline == null || (currentOffline.equals(onlineTrack) && onlineActions != null)
                || !bar.isAttachedToWindow() || !account.equals(CarAccountHistory.accountKey())) return;
        Object renderer = actionRenderer.get();
        try {
            if (renderer == null || field(renderer, "a") != bar) return;
            replayingActions = true;
            bar.setAlpha(0f);
            bar.setVisibility(View.VISIBLE);
            method(renderer.getClass(), "b", type("bqkt"), boolean.class).invoke(renderer, payload, false);
            bindLyricsAction(bar, renderer, 10);
        } catch (ReflectiveOperationException | RuntimeException e) {
            discardLyricsAction(bar, renderer);
        } finally { replayingActions = false; }
    }

    private static void bindLyricsAction(android.widget.FrameLayout bar, Object renderer, int remaining) {
        if (displayedOnlineActions.containsKey(bar)) return;
        if (currentOffline == null || !bar.isAttachedToWindow()) { discardLyricsAction(bar, renderer); return; }
        View button = findLyricsAction(bar, lyricsLabel(bar));
        if (button == null) {
            if (remaining > 0) bar.postDelayed(() -> bindLyricsAction(bar, renderer, remaining - 1), 150);
            else discardLyricsAction(bar, renderer);
            return;
        }
        // Hide cached commands and align the only remaining cell with the normal
        // start inset. The native recycler retains its item widths even when hidden.
        for (View node = button; node != bar && node.getParent() instanceof android.view.ViewGroup parent; node = parent) {
            boolean actionList = isActionList(parent);
            if (actionList) {
                View cell = node;
                if (offlineActionOffsets.putIfAbsent(cell, cell.getTranslationX()) == null) {
                    cell.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> alignOfflineLyrics(bar, parent, cell));
                    cell.post(() -> alignOfflineLyrics(bar, parent, cell));
                }
            }
            for (int i = 0; i < parent.getChildCount(); i++) {
                View sibling = parent.getChildAt(i);
                if (sibling != node && sibling.getVisibility() != View.GONE) {
                    hiddenOfflineActions.putIfAbsent(sibling, sibling.getVisibility());
                    sibling.setVisibility(View.GONE);
                }
            }
        }
        bindSavedLyrics(button);
        brightenOfflineLyrics(button);
        button.setEnabled(true);
        bar.setAlpha(1f);
    }

    private static void alignOfflineLyrics(View bar, android.view.ViewGroup list, View cell) {
        Float original = offlineActionOffsets.get(cell);
        if (original == null || displayedOnlineActions.containsKey(bar) || currentOffline == null
                || cell.getParent() != list || cell.getWidth() == 0) return;
        boolean rtl = list.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int padding = rtl ? list.getPaddingRight() : list.getPaddingLeft();
        int inset = Integer.MAX_VALUE;
        int stockInset = Math.round(21 * list.getResources().getDisplayMetrics().density);
        for (int i = 0; i < list.getChildCount(); i++) {
            View sibling = list.getChildAt(i);
            if (sibling.getWidth() <= 0) continue;
            int offset = rtl ? list.getWidth() - sibling.getRight() : sibling.getLeft();
            if (offset >= Math.max(1, padding) && offset <= 2 * stockInset) inset = Math.min(inset, offset);
        }
        if (inset == Integer.MAX_VALUE) inset = Math.max(padding, stockInset);
        int start = rtl ? list.getWidth() - inset : inset;
        cell.setTranslationX(original + start - (rtl ? cell.getRight() : cell.getLeft()));
    }

    private static boolean isActionList(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().equals("android.support.v7.widget.RecyclerView")) return true;
        }
        return false;
    }

    private static void restoreOfflineActionVisibility(View view) {
        clearOfflineLyricsContrast(view);
        Float offset = offlineActionOffsets.remove(view);
        if (offset != null) view.setTranslationX(offset);
        Integer visibility = hiddenOfflineActions.remove(view);
        if (visibility != null) view.setVisibility(visibility);
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) restoreOfflineActionVisibility(group.getChildAt(i));
        }
        if (LYRICS_ACTION.equals(view.getTag())) view.setTag(null);
    }

    private static void discardLyricsAction(View bar, Object renderer) {
        try { if (renderer != null) invoke(renderer, "c"); }
        catch (ReflectiveOperationException | RuntimeException ignored) { }
        bar.setAlpha(1f);
    }

    private static String lyricsLabel(View view) {
        int id = view.getResources().getIdentifier("lyrics_tab_title", "string", view.getContext().getPackageName());
        return id == 0 ? "Lyrics" : view.getResources().getString(id);
    }

    private static View findLyricsAction(View view, String label) {
        if (view.getVisibility() != View.VISIBLE) return null;
        CharSequence description = view.getContentDescription();
        if (view.isClickable() && (description != null && label.equalsIgnoreCase(description.toString())
                || view instanceof android.widget.TextView text && label.equalsIgnoreCase(text.getText().toString()))) return view;
        if (view instanceof android.view.ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View found = findLyricsAction(group.getChildAt(i), label);
            if (found != null) return found;
        }
        return null;
    }

    private static class State {
        final WeakReference<Object> fragment;
        final View root;
        final String account;
        Object model;
        int generation;
        boolean fallback, waiting, pending;
        Runnable onlineRetry;
        long onlineRetryMs;
        Object offlineProto;
        int renderedPaneWidth;
        Set<String> ids = Collections.emptySet();
        List<OfflineTrack> queue = Collections.emptyList();
        State(Object fragment, View root, String account) {
            this.fragment = new WeakReference<>(fragment);
            this.root = root;
            this.account = account;
        }
        boolean current() {
            Object f = fragment.get();
            if (f == null || !root.isAttachedToWindow() || !root.isShown() || !account.equals(CarAccountHistory.accountKey())) return false;
            try { return root == invoke(f, "getView") && Boolean.FALSE.equals(invoke(f, "isHidden")); }
            catch (ReflectiveOperationException | RuntimeException e) { return false; }
        }
    }

    private static void retryOnlineHome(State page, long delayMs) {
        if (page.onlineRetry != null) return;
        WeakReference<State> reference = new WeakReference<>(page);
        page.onlineRetry = () -> {
            State state = reference.get();
            if (state == null) return;
            state.onlineRetry = null;
            Object fragment = state.fragment.get();
            if (!state.fallback || fragment == null || pages.get(fragment) != state
                    || !state.account.equals(CarAccountHistory.accountKey())) return;
            long next = 5_000;
            if (state.current() && state.root.hasWindowFocus()) {
                ConnectivityManager manager = state.root.getContext().getSystemService(ConnectivityManager.class);
                NetworkCapabilities caps = manager == null ? null : manager.getNetworkCapabilities(manager.getActiveNetwork());
                if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    state.onlineRetryMs = 0;
                } else if (RemoteLayout.requestBrowseRefresh(state.root)) {
                    state.onlineRetryMs = Math.min(30_000, Math.max(5_000, state.onlineRetryMs * 2));
                    next = state.onlineRetryMs;
                }
            }
            if (state.fallback) retryOnlineHome(state, next);
        };
        main.postDelayed(page.onlineRetry, delayMs);
    }

    public static Object browse(Object fragment, Object model) {
        if (replay) return model;
        try {
            View root = (View) invoke(fragment, "getView");
            if (root == null || !HOME.equals(invoke(model, "f")) || !CarAutoSaveActivity.configured(root.getContext())) return model;
            String account = CarAccountHistory.accountKey();
            State state = pages.get(fragment);
            if (state == null || state.root != root || !state.account.equals(account)) {
                state = new State(fragment, root, account);
                pages.put(fragment, state);
            }
            state.model = model;
            Object response = field(model, "g");
            Object status = field(model, "f");
            if (!(status instanceof Enum<?>)) return model;
            int ordinal = ((Enum<?>) status).ordinal();
            boolean usable = ordinal == 2 && response != null && Boolean.FALSE.equals(invoke(response, "g"));
            Object meta = field(model, "a");
            boolean live = usable && meta != null && Boolean.FALSE.equals(invoke(meta, "c")) && Boolean.FALSE.equals(invoke(meta, "b"));
            if (live) {
                state.generation++;
                if (state.fallback) set(fragment, "E", null);
                state.fallback = state.waiting = false;
                if (state.onlineRetry != null) main.removeCallbacks(state.onlineRetry);
                state.onlineRetry = null;
                state.onlineRetryMs = 0;
                state.offlineProto = null;
                refreshOfflineIcon(state);
                if (active.get() == state) active = new WeakReference<>(null);
                Object proto = field(response, "a");
                snapshots.put(account, proto);
                Context context = root.getContext().getApplicationContext();
                persist(context, account, proto);
                io.execute(() -> {
                    try {
                        CarAutoSaveActivity.learnHome(context, account,
                                CarBrowseData.suggestedSongs((byte[]) invoke(proto, "toByteArray")));
                        Set<String> playable = new LinkedHashSet<>();
                        Object filtered = filter(proto, saved(context).keySet(), playable, 0, new int[]{12000});
                        if (!playable.isEmpty()) persist(context, account + "-playable", filtered);
                    } catch (ReflectiveOperationException | RuntimeException e) { Log.w("CarNativeHome", "Playable Home backup", e); }
                });
                return model;
            }
            if (usable && !snapshots.containsKey(account)) snapshots.put(account, field(response, "a"));
            // Once replayed, loading/error/disk-cache callbacks must not rebuild
            // the same feed or reset its scroll. A successful live response above
            // still restores the regular feed (including after pull-to-refresh).
            if (state.fallback) return null;
            if (ordinal != 4 && !state.waiting) {
                state.waiting = true;
                State page = state;
                int generation = page.generation;
                main.postDelayed(() -> {
                    if (page.generation != generation || !page.current()) { page.waiting = false; return; }
                    show(page);
                }, ordinal == 3 ? 0 : 2_000);
            }
        } catch (ReflectiveOperationException | RuntimeException e) { Log.w("CarNativeHome", "Browse", e); }
        return model;
    }

    private static void show(State state) {
        if (state.pending) return;
        state.pending = true;
        Context context = state.root.getContext().getApplicationContext();
        Object memory = snapshots.get(state.account);
        int generation = state.generation;
        io.execute(() -> {
            try {
                Object proto = memory == null ? restore(context, state.account) : memory;
                Map<String, OfflineTrack> saved = saved(context);
                Set<String> displayed = new LinkedHashSet<>();
                Object candidate = proto == null ? null : filter(proto, saved.keySet(), displayed, 0, new int[]{12000});
                Object prior = restore(context, state.account + "-playable");
                if (prior != null) {
                    Set<String> retained = new LinkedHashSet<>();
                    Object backup = filter(prior, saved.keySet(), retained, 0, new int[]{12000});
                    if (retained.size() > displayed.size()) {
                        candidate = backup;
                        displayed.clear();
                        displayed.addAll(retained);
                    }
                }
                if (!displayed.isEmpty()) persist(context, state.account + "-playable", candidate);
                Object filtered = withLocalArtwork(candidate, displayed, saved);
                List<OfflineTrack> queue = new ArrayList<>();
                for (String id : displayed) if (saved.containsKey(id)) queue.add(saved.get(id));
                main.post(() -> {
                    state.pending = false;
                    state.waiting = false;
                    if (state.generation != generation || !state.current()) return;
                    Object fragment = state.fragment.get();
                    if (fragment == null) return;
                    try {
                        if (filtered != null) {
                            state.ids = displayed;
                            state.queue = queue;
                            state.fallback = true;
                            active = new WeakReference<>(state);
                            RemoteLayout.setOfflineBrowseRebind(CarNativeHome::resizeOfflineHome);
                            refreshOfflineIcon(state);
                            state.offlineProto = filtered;
                             renderOfflineHome(state, fragment);
                             retryOnlineHome(state, 5_000);
                            Log.i("CarNativeHome", "Native offline Home tracks=" + displayed.size());
                        }
                    } catch (ReflectiveOperationException | RuntimeException e) { Log.w("CarNativeHome", "Render", e); }
                });
            } catch (Exception e) {
                Log.w("CarNativeHome", "Cache", e);
                main.post(() -> { state.pending = false; state.waiting = false; });
            }
        });
    }

    private static void renderOfflineHome(State state, Object fragment) throws ReflectiveOperationException {
        set(fragment, "E", null);
        Object model = renderModel(state.model, state.offlineProto);
        replay = true;
        try { method(fragment.getClass(), "p", type("kte")).invoke(fragment, model); }
        finally { replay = false; }
        state.renderedPaneWidth = RemoteLayout.browsePaneWidthDp();
    }

    /** Rebind cached Home once per pane width, not via a network refresh. */
    static boolean resizeOfflineHome(View container) {
        State state = active.get();
        if (state == null || !state.fallback || state.offlineProto == null || !state.current()) return false;
        Object node = state.root;
        while (node instanceof View view && node != container) node = view.getParent();
        if (node != container) return false;
        Object fragment = state.fragment.get();
        if (fragment != null && state.renderedPaneWidth != RemoteLayout.browsePaneWidthDp()) try {
            renderOfflineHome(state, fragment);
        } catch (ReflectiveOperationException | RuntimeException e) { Log.w("CarNativeHome", "Resize offline Home", e); }
        return true;
    }

    private static Object withLocalArtwork(Object candidate, Set<String> ids, Map<String, OfflineTrack> saved) {
        if (candidate == null) return null;
        try {
            Map<String, String> covers = new HashMap<>();
            for (String id : ids) {
                OfflineTrack track = saved.get(id);
                if (track != null && track.artworkFile().isFile() && track.artworkFile().length() > 0) {
                    covers.put(id, Uri.fromFile(track.artworkFile()).toString());
                }
            }
            byte[] raw = (byte[]) invoke(candidate, "toByteArray");
            byte[] local = CarBrowseData.localArtwork(raw, covers);
            return local == raw ? candidate : parse(candidate.getClass(), local);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w("CarNativeHome", "Local Home artwork", e);
            return candidate;
        }
    }

    private static Object renderModel(Object model, Object proto) throws ReflectiveOperationException {
        Object copy = invoke(model, "a");
        set(copy, "c", field(model, "c"));
        set(copy, "a", field(model, "a"));
        set(copy, "f", type("ktf").getField("c").get(null));
        set(copy, "g", type("apeh").getConstructor(type("bsct")).newInstance(proto));
        return copy;
    }

    private static Object draft(String name) throws ReflectiveOperationException {
        return field(invoke(type(name).getField("a").get(null), "createBuilder"), "instance");
    }

    private static Object freeze(Object proto) throws ReflectiveOperationException {
        invoke(proto, "makeImmutable");
        return proto;
    }

    private static void setList(Object owner, String name, List<?> items) throws ReflectiveOperationException {
        Object original = field(owner, name);
        @SuppressWarnings("unchecked") List<Object> copy = (List<Object>) method(original.getClass(), "e", int.class)
                .invoke(original, items.size());
        copy.addAll(items);
        set(owner, name, copy);
    }

    // Copy only the browse-layout branches. All retained YTM renderer messages, titles,
    // artwork, layouts and tap handlers stay native. No View overlay is installed.
    private static Object filter(Object source, Set<String> saved, Set<String> shown, int depth, int[] budget) throws ReflectiveOperationException {
        if (depth > 16 || --budget[0] < 0) return source;
        String cls = source.getClass().getName();
        if (cls.equals("bqkt")) {
            byte[] raw = (byte[]) invoke(source, "toByteArray");
            Set<String> original = CarBrowseData.tracks(raw);
            if (original.isEmpty()) return source;
            byte[] filtered = CarBrowseData.filterElements(raw, saved);
            Set<String> ids = CarBrowseData.tracks(filtered);
            // A shelf whose every track was pruned must not fall back to the unfiltered
            // payload: that exposes uncached tiles, and tapping them cannot be served offline.
            if (ids.isEmpty() || !saved.containsAll(ids)) return parse(source.getClass(), new byte[0]);
            shown.addAll(ids);
            return filtered == raw ? source : parse(source.getClass(), filtered);
        }
        Object builder = null, copy = source;
        for (Field f : source.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
            f.setAccessible(true);
            Object child = f.get(source), changed = child;
            if (child instanceof List<?> && f.getType().getName().equals("blwo")) {
                List<?> old = (List<?>) child;
                if (old.isEmpty()) continue;
                List<Object> keep = new ArrayList<>();
                boolean handled = false;
                for (Object item : old) {
                    if (!type("blvx").isInstance(item)) { keep.add(item); continue; }
                    String name = item.getClass().getName();
                    if (name.equals("cadi") || depth >= 5) {
                        Set<String> ids = CarBrowseData.tracks((byte[]) invoke(item, "toByteArray"));
                        if (!ids.isEmpty()) {
                            handled = true;
                            Set<String> retained = new LinkedHashSet<>();
                            Object inner = filter(item, saved, retained, depth + 1, budget);
                            if (retained.isEmpty() && saved.containsAll(ids)) retained.addAll(ids);
                            if (retained.isEmpty() && !Collections.disjoint(ids, saved)) {
                                byte[] raw = (byte[]) invoke(item, "toByteArray");
                                byte[] pruned = CarBrowseData.filterElements(raw, saved);
                                Set<String> remaining = CarBrowseData.tracks(pruned);
                                if (!remaining.isEmpty() && saved.containsAll(remaining)) {
                                    inner = parse(item.getClass(), pruned);
                                    retained.addAll(remaining);
                                }
                            }
                            if (!retained.isEmpty()) { keep.add(inner); shown.addAll(retained); }
                            continue;
                        }
                        // Do not expose live-only tiles, continuation rows or Play all on cached shelves.
                        if (name.equals("cadi") || name.equals("cacw")) { handled = true; continue; }
                    }
                    keep.add(filter(item, saved, shown, depth + 1, budget));
                }
                if (handled || !keep.equals(old)) {
                    @SuppressWarnings("unchecked") List<Object> list = (List<Object>) method(child.getClass(), "e", int.class).invoke(child, Math.max(old.size(), keep.size()));
                    list.clear(); list.addAll(keep); changed = list;
                }
            } else if (child != null && type("blvx").isInstance(child)
                    && !Set.of("bowo", "brfb", "cbxj", "bzse", "buss", "bzsc").contains(child.getClass().getName())) {
                changed = filter(child, saved, shown, depth + 1, budget);
            }
            if (changed != child) {
                if (builder == null) { builder = invoke(source, "toBuilder"); copy = field(builder, "instance"); }
                f.set(copy, changed);
            }
        }
        return builder == null ? source : invoke(builder, "buildPartial");
    }

    public static Object command(Object command, Map<?, ?> map) {
        State state = active.get();
        if (state == null || !state.fallback || !state.current()) return command;
        try {
            RemotePlayback.Target target = RemotePlayback.decode((byte[]) invoke(command, "toByteArray"));
            if (target == null || !state.ids.contains(target.videoId)) return command;
            Object sender = map == null ? null : map.get("com.google.android.libraries.youtube.rendering.elements.sender_view");
            if (sender instanceof View) {
                Object node = sender;
                while (node instanceof View && node != state.root) node = ((View) node).getParent();
                if (node != state.root) return command;
            }
            List<OfflineTrack> queue = new ArrayList<>();
            OfflineTrack track = null;
            for (OfflineTrack candidate : state.queue) {
                if (!candidate.audioFile().isFile() || candidate.audioFile().length() == 0) continue;
                queue.add(candidate);
                if (candidate.videoId().equals(target.videoId)) track = candidate;
            }
            if (track == null) return command;
            playback = queue;
            String uri = Uri.fromFile(track.audioFile()).toString();
            Log.i("CarNativeHome", "Opening saved track in native player: " + track.videoId());
            return type("pmg").getMethod("a", String.class, String.class, int.class, boolean.class)
                    .invoke(null, uri, LOCAL, queue.indexOf(track), false);
        } catch (ReflectiveOperationException | RuntimeException e) { Log.w("CarNativeHome", "Watch command", e); return command; }
    }

    /** Feed the native device-file model provider, not a second media session. */
    public static Object localQueue(Object endpoint) {
        try {
            String uri = (String) field(endpoint, "d");
            boolean carQueue = LOCAL.equals(field(endpoint, "e"));
            if (!carQueue && !uri.startsWith("file:")) return null;
            Map<String, OfflineTrack> local = saved(app.morphe.extension.shared.Utils.getContext());
            OfflineTrack selected = null;
            for (OfflineTrack track : local.values()) {
                if (Uri.fromFile(track.audioFile()).toString().equals(uri)) { selected = track; break; }
            }
            if (selected == null) return null;
            List<OfflineTrack> queued = playback;
            File selectedAudio = selected.audioFile();
            if (!carQueue || queued.stream().noneMatch(row -> row.audioFile().equals(selectedAudio))) queued = List.of(selected);
            else {
                List<OfflineTrack> refreshed = new ArrayList<>(queued.size());
                for (OfflineTrack row : queued) {
                    OfflineTrack latest = local.get(row.videoId());
                    refreshed.add(latest != null && row.audioFile().equals(latest.audioFile()) ? latest : row);
                }
                queued = refreshed;
            }
            playback = queued;
            List<Object> rows = new ArrayList<>();
            for (OfflineTrack track : queued) {
                if (!track.audioFile().isFile() || track.audioFile().length() == 0) continue;
                Object builder = invoke(type("bwyl").getField("a").get(null), "createBuilder");
                Object row = field(builder, "instance");
                int flags = (1 << 2) | (1 << 5) | (1 << 6) | (1 << 15) | (1 << 17);
                if (track.album() != null && !track.album().isBlank()) {
                    set(row, "r", track.album()); flags |= 1 << 22;
                }
                if (track.artworkFile().isFile() && track.artworkFile().length() > 0) {
                    Object image = draft("cbxi");
                    set(image, "b", 7);
                    set(image, "c", Uri.fromFile(track.artworkFile()).toString());
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(track.artworkFile().getAbsolutePath(), bounds);
                    set(image, "d", Math.max(1, bounds.outWidth));
                    set(image, "e", Math.max(1, bounds.outHeight));
                    Object thumbnails = draft("cbxj");
                    setList(thumbnails, "c", List.of(freeze(image)));
                    set(row, "g", freeze(thumbnails)); flags |= 1 << 4;
                }
                set(row, "b", flags);
                set(row, "e", track.displayTitle()); set(row, "i", track.displayArtist());
                set(row, "j", track.videoId()); set(row, "s", Uri.fromFile(track.audioFile()).toString());
                set(row, "u", 1000L * track.durationSeconds());
                rows.add(type("bwyc").getConstructor(type("bwyl")).newInstance(invoke(builder, "buildPartial")));
            }
            Object list = type("bivr").getMethod("n", Collection.class).invoke(null, rows);
            Object model = type("koc").getMethod("l", type("bivr"), String.class, String.class).invoke(null, list, "Saved songs", LOCAL);
            return type("bjxp").getMethod("j", Object.class).invoke(null, model);
        } catch (ReflectiveOperationException | RuntimeException e) { Log.w("CarNativeHome", "Local queue", e); return null; }
    }

    private static Map<String, OfflineTrack> saved(Context c) {
        Map<String, OfflineTrack> result = new LinkedHashMap<>();
        File dir = CarAutoSaveActivity.directory(c);
        File[] files = dir == null ? null : dir.listFiles();
        if (files != null) for (File f : files) {
            if (!f.isFile() || f.length() == 0 || !(f.getName().endsWith(".webm") || f.getName().endsWith(".m4a"))) continue;
            OfflineTrack track = OfflineTrack.load(f);
            result.put(track.videoId(), track);
        }
        return result;
    }

    private static AtomicFile cache(Context c, String key) { return new AtomicFile(new File(c.getFilesDir(), "car-native-home-" + key)); }
    private static void persist(Context c, String key, Object proto) {
        io.execute(() -> {
            AtomicFile file = cache(c, key);
            FileOutputStream out = null;
            try {
                byte[] bytes = (byte[]) invoke(proto, "toByteArray");
                if (bytes.length == 0 || bytes.length > LIMIT) return;
                out = file.startWrite(); out.write(bytes); file.finishWrite(out);
            } catch (Exception e) { if (out != null) file.failWrite(out); Log.w("CarNativeHome", "Save cache", e); }
        });
    }

    private static Object restore(Context c, String key) throws Exception {
        return restore(c, key, "bsct");
    }

    private static Object restore(Context c, String key, String message) throws Exception {
        AtomicFile file = cache(c, key);
        if (!file.getBaseFile().isFile()) return null;
        try (InputStream in = file.openRead(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) { if (bytes.size() + count > LIMIT) return null; bytes.write(buffer, 0, count); }
            return parse(type(message), bytes.toByteArray());
        }
    }

    private static Object parse(Class<?> message, byte[] bytes) throws ReflectiveOperationException {
        Class<?> registry = type("com.google.protobuf.ExtensionRegistryLite");
        return type("blvx").getMethod("parseFrom", type("blvx"), byte[].class, registry).invoke(null,
                message.getField(message.getName().equals("bqri") ? "b" : "a").get(null), bytes,
                registry.getMethod("getGeneratedRegistry").invoke(null));
    }

    private static final Map<String, Class<?>> types = new java.util.concurrent.ConcurrentHashMap<>();
    private static Class<?> type(String name) throws ClassNotFoundException {
        Class<?> found = types.get(name);
        if (found == null) { found = Class.forName(name); types.put(name, found); }
        return found;
    }
    private static Method method(Class<?> type, String name, Class<?>... args) throws NoSuchMethodException {
        for (; type != null; type = type.getSuperclass()) {
            try { Method m = type.getDeclaredMethod(name, args); m.setAccessible(true); return m; }
            catch (NoSuchMethodException ignored) { }
        }
        throw new NoSuchMethodException(name);
    }
    private static void set(Object owner, String key, Object value) throws ReflectiveOperationException {
        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass()) {
            try { Field f = c.getDeclaredField(key); f.setAccessible(true); f.set(owner, value); return; }
            catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(key);
    }
}
