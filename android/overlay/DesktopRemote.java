package app.morphe.extension.music.patches.jam;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ImageButton;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.widget.Toast;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Transport only. Jam's existing native adapters own the player and queue UI. */
@SuppressWarnings({"deprecation", "unused"})
public final class DesktopRemote {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService commands = Executors.newSingleThreadExecutor();
    private static final RemoteSeek seek = new RemoteSeek();
    private static final RemoteSelection selection = new RemoteSelection();
    private static final RemoteTitles titles = new RemoteTitles();
    private static Context app;
    private static volatile boolean remote;
    private static volatile long epoch;
    private static boolean started;
    private static boolean startupProbe;
    private static final java.util.Set<View> observedDecor = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private static String status = "Local playback";
    private static String volumeError;

    static void volumeStatus(String error) {
        volumeError = error;
    }

    static SharedPreferences prefs() { return app.getSharedPreferences("desktop_remote", 0); }
    static Context context() { return app; }
    public static boolean configured() { return app != null && !prefs().getString("pcUrl", "").isEmpty() && !prefs().getString("pcToken", "").isEmpty(); }
    public static boolean active() { return remote; }
    public static void refresh() {
        final long generation = epoch;
        main.post(() -> {
            if (!remote || generation != epoch) return;
            try { accept(PhoneBridge.view(), generation); } catch (Exception ignored) { }
        });
    }
    public static boolean connected() {
        JSONObject session = JamUI.latest.optJSONObject("session");
        return remote && session != null && session.optBoolean("online");
    }

    public static void install(Activity activity) {
        app = activity.getApplicationContext();
        if (!started) {
            started = true;
            PhoneBridge.observe(value -> {
                final long generation = epoch;
                main.post(() -> {
                    if (startupProbe && generation == epoch) {
                        JSONObject session = value.optJSONObject("session");
                        JSONObject clock = value.optJSONObject("clock");
                        if (session != null && session.optBoolean("online") && clock != null) {
                            boolean playing = clock.optBoolean("playing");
                            stopStartupProbe();
                            if (playing) mode(true);
                        }
                    }
                    accept(value, generation);
                });
            });
            if (configured()) {
                try {
                    startupProbe = true;
                    PhoneBridge.start(prefs().getString("pcUrl", ""), prefs().getString("pcToken", ""), prefs().getString("device", ""));
                    main.postDelayed(() -> stopStartupProbe(), 8000);
                } catch (Exception ignored) { stopStartupProbe(); }
            }
        }
        activity.getWindow().getDecorView().post(() -> attach(activity, 30));
        View decor = activity.getWindow().getDecorView();
        RemoteScreen.attach(decor, remote, JamUI.latest);
        RemoteVolume.install(activity.getWindow());
        if (observedDecor.add(decor)) {
            // YTM replaces its toolbar during navigation. Observe the activity's view tree,
            // not the old toolbar, so removing/replacing our button repairs it on the next layout.
            android.view.ViewTreeObserver.OnGlobalLayoutListener listener = () -> attach(activity, 0);
            decor.getViewTreeObserver().addOnGlobalLayoutListener(listener);
        }
    }

    private static ViewGroup toolbar(View view) {
        if (!view.isShown()) return null;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            if (view.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT).contains("toolbar")) return group;
            for (int i = 0; i < group.getChildCount(); i++) {
                ViewGroup result = toolbar(group.getChildAt(i));
                if (result != null) return result;
            }
        }
        return null;
    }

    private static void attach(Activity activity, int attempts) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        // YTM can replace its Window.Callback after onCreate. Re-wrap the current
        // callback whenever the decor is laid out so hardware keys remain routed.
        RemoteVolume.install(activity.getWindow());
        ViewGroup bar = toolbar(activity.getWindow().getDecorView());
        if (bar == null) {
            if (attempts > 0) main.postDelayed(() -> attach(activity, attempts - 1), 300);
            return;
        }
        View existing = bar.findViewWithTag("music-remote-toggle");
        if (existing instanceof ImageButton) { updateToggle((ImageButton) existing); return; }
        ImageButton toggle = new ImageButton(activity);
        toggle.setTag("music-remote-toggle");
        int size = Math.round(48 * activity.getResources().getDisplayMetrics().density);
        int padding = size / 4;
        toggle.setPadding(padding, padding, padding, padding);
        android.util.TypedValue background = new android.util.TypedValue();
        if (activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, background, true))
            toggle.setBackgroundResource(background.resourceId);
        updateToggle(toggle);
        toggle.setOnClickListener(button -> {
            if (!remote && !configured()) {
                configure(activity);
                return;
            }
            mode(!remote);
            updateToggle(toggle);
        });
        toggle.setOnLongClickListener(view -> { configure(activity); return true; });
        bar.addView(toggle, new ViewGroup.LayoutParams(size, size));
    }

    private static void updateToggle(ImageButton toggle) {
        if (toggle.getDrawable() instanceof ModeIcon && ((ModeIcon) toggle.getDrawable()).desktop == remote) return;
        toggle.setImageDrawable(new ModeIcon(remote));
        toggle.setContentDescription(remote
                ? "Remote playback; tap to switch to local; hold for settings"
                : "Local playback; tap to switch to remote; hold for settings");
        toggle.setTooltipText(remote ? "Remote playback" : "Local playback");
    }

    /** Simple 24dp phone/desktop outlines, with no text or switch track. */
    private static final class ModeIcon extends Drawable {
        final boolean desktop;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ModeIcon(boolean desktop) {
            this.desktop = desktop;
            paint.setColor(0xffeeeeee);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.8f);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }
        @Override public void draw(Canvas canvas) {
            int saved = canvas.save();
            canvas.translate(getBounds().left, getBounds().top);
            canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
            if (desktop) {
                canvas.drawRoundRect(2, 3, 22, 17, 2, 2, paint);
                canvas.drawLine(12, 17, 12, 21, paint);
                canvas.drawLine(8, 21, 16, 21, paint);
            } else {
                canvas.drawRoundRect(6, 2, 18, 22, 2, 2, paint);
                canvas.drawLine(10, 18.5f, 14, 18.5f, paint);
            }
            canvas.restoreToCount(saved);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static void mode(boolean value) {
        stopStartupProbe();
        epoch++;
        volumeError = null;
        remote = value;
        updateScreen();
        seek.clear();
        selection.clear();
        titles.clear();
        RemoteMetadata.clear();
        if (!value) RemoteNativeUi.restore();
        status = value ? "Connecting to desktop…" : "Local playback";
        try {
            android.content.Intent service = new android.content.Intent(app, DesktopRemoteService.class);
            if (value) app.startForegroundService(service);
            else app.stopService(service);
            // Joining immediately intercepts native playback and pauses the phone before any network IO.
            JamUI.remotePublish(new JSONObject().put("session", new JSONObject().put("role", value ? "Joining" : "Idle")));
        } catch (Exception error) { toast(error.getMessage()); }
    }

    private static void stopStartupProbe() {
        if (!startupProbe) return;
        startupProbe = false;
        PhoneBridge.stop();
    }

    private static void accept(JSONObject value, long generation) {
        if (!remote || epoch != generation) return;
        try {
            value = titles.project(value);
            JSONObject session = value.optJSONObject("session");
            boolean online = session != null && session.optBoolean("online");
            status = online ? "Connected to desktop" : connectionStatus(session);
            JSONObject clock = value.optJSONObject("clock");
            if (clock != null && !online) {
                // Freeze a disconnected clock rather than pretending the desktop is still advancing.
                clock.put("playing", false).put("generation", "offline-" + generation);
            }
            long now = android.os.SystemClock.elapsedRealtime();
            JamUI.remotePublish(selection.project(seek.project(value, now), now));
            updateScreen();
            RemoteNativeUi.update();
        } catch (Exception error) { toast(error.getMessage()); }
    }

    private static String connectionStatus(JSONObject session) {
        if (session == null || !session.optBoolean("bridgeConnected")) return "PC bridge unreachable — remote mode stays enabled";
        String reason = session.optString("playerStatus");
        if ("choose".equals(reason)) return "Connected to PC — choose a YouTube Music tab in Firefox";
        if ("missing".equals(reason)) return "Connected to PC — open or restore your YouTube Music tab";
        if ("song".equals(reason)) return "Connected to PC — open a song in YouTube Music";
        if ("player".equals(reason)) return "Connected to PC — check the YouTube Music player in Firefox";
        return "Connected to PC — waiting for desktop player";
    }

    private static void updateScreen() {
        for (View decor : observedDecor) {
            View toggle = decor.findViewWithTag("music-remote-toggle");
            if (toggle instanceof ImageButton) updateToggle((ImageButton) toggle);
            RemoteScreen.refresh(decor, remote, JamUI.latest);
            RemoteControls.render(decor);
            RemoteSelectionLoading.render(decor, remote && selection.pending());
        }
    }

    /** Forward native song/playlist playback before Jam's single-song-only path. */
    public static boolean offerPlayback(byte[] bytes) {
        if (!active()) return false;
        RemotePlayback.Target target = RemotePlayback.decode(bytes);
        if (target == null) {
            if (!RemotePlayback.isPlayback(bytes)) return false;
            JamUI.unsupported();
            return true;
        }
        final long generation = epoch;
        main.post(() -> {
            if (!active() || epoch != generation) return;
            try {
                JSONObject command = JamUI.command("PLAY");
                if (target.videoId != null) command.put("videoId", target.videoId);
                if (target.playlistId != null) command.put("playlistId", target.playlistId);
                if (target.params != null) command.put("params", target.params);
                if (target.index != null) command.put("index", target.index);
                JamUI.edit(app, command);
            } catch (Exception error) { toast(error.getMessage()); }
        });
        return true;
    }

    public static void call(JSONObject command, Consumer<JSONObject> done) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> call(command, done));
            return;
        }
        final long generation = epoch;
        final String request = command.optString("id");
        try {
            if (selection.begin(command, PhoneBridge.view(), android.os.SystemClock.elapsedRealtime())) {
                seek.clear();
                accept(PhoneBridge.view(), generation);
            }
        } catch (Exception error) { selection.clear(); }
        if ("SEEK".equals(command.optString("op"))) try {
            seek.begin(command, android.os.SystemClock.elapsedRealtime());
            // Update the native clock synchronously before the gesture's model callback can restore old time.
            accept(PhoneBridge.view(), generation);
        } catch (Exception error) { seek.clear(); }
        commands.execute(() -> {
            JSONObject response;
            try {
                if (!remote || generation != epoch) throw new IllegalStateException("Remote command cancelled");
                response = PhoneBridge.command(command);
            } catch (Exception error) {
                response = new JSONObject();
                try { response.put("ok", false).put("error", error.getMessage()); } catch (Exception ignored) { }
            }
            final JSONObject result = response;
            main.post(() -> {
                if (!remote || generation != epoch) return;
                seek.complete(request);
                selection.complete(request);
                if (result.has("session")) accept(result, generation);
                else try { accept(PhoneBridge.view(), generation); } catch (Exception ignored) { updateScreen(); }
                done.accept(result);
            });
        });
    }

    public static void configure(Context context) {
        if (app == null) app = context.getApplicationContext();
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(32, 8, 32, 8);
        EditText port = new EditText(context), token = new EditText(context);
        port.setSingleLine(true);
        port.setHint("ws://PC-address:9863");
        port.setInputType(17);
        port.setText(prefs().getString("pcUrl", ""));
        token.setSingleLine(true);
        token.setHint("64-character pairing token");
        token.setInputType(129);
        String secret = prefs().getString("pcToken", "");
        token.setText(secret);
        // Select/copy is deliberate: no token is ever sent to the YouTube Music web page.
        token.setInputType(1);
        content.addView(port); content.addView(token);
        android.widget.Button scan = new android.widget.Button(context);
        scan.setText("Scan pairing QR"); content.addView(scan);
        AlertDialog dialog = new AlertDialog.Builder(context).setTitle("Desktop remote")
                .setMessage(status + (volumeError == null ? "" : "\n" + volumeError) + "\nEnter the PC's LAN/VPN address and copy its pairing token from the Firefox extension. Firefox must be running and listening. Only commands and metadata are sent. Use trusted Wi-Fi or a VPN: plain WS is not encrypted.")
                .setView(content).setNegativeButton("Cancel", null).setPositiveButton("Save", null)
                .setNeutralButton("Licenses", (ignored, which) -> new AlertDialog.Builder(context)
                        .setTitle("Desktop remote libraries").setMessage(RemoteLicenses.TEXT).setPositiveButton("Close", null).show()).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(-1).setOnClickListener(view -> {
            try {
                String value = PhoneBridge.address(port.getText().toString()).toString();
                String savedToken = token.getText().toString().trim();
                if (!savedToken.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Token must be 64 lowercase hex characters");
                savePairing(context, value, savedToken);
                dialog.dismiss();
            } catch (Exception error) { port.setError(error.getMessage()); }
        }));
        scan.setOnClickListener(view -> {
            dialog.dismiss();
            android.content.Intent intent = new android.content.Intent(context, RemotePairingActivity.class);
            if (!(context instanceof Activity)) intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        });
        dialog.show();
    }

    static void savePairing(Context context, String url, String token) {
        if (app == null) app = context.getApplicationContext();
        stopStartupProbe();
        if (remote) mode(false);
        prefs().edit().putString("pcUrl", url).putString("pcToken", token)
                .putString("device", prefs().getString("device", java.util.UUID.randomUUID().toString())).apply();
        toast("Pairing saved. Enable Remote in the top bar.");
    }

    private static void toast(String message) { Toast.makeText(app, message == null ? "Remote error" : message, Toast.LENGTH_LONG).show(); }
}
