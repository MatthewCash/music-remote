package app.morphe.extension.music.patches.jam;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.Window;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import org.json.JSONObject;

/** Foreground-window volume keys only. Local mode always delegates unchanged. */
public final class RemoteVolume implements InvocationHandler {
    private final Window.Callback local;
    private static long lastKey;
    private RemoteVolume(Window.Callback local) { this.local = local; }

    public static void install(Window window) {
        Window.Callback callback = window.getCallback();
        if (callback == null || Proxy.isProxyClass(callback.getClass())
                && Proxy.getInvocationHandler(callback) instanceof RemoteVolume) return;
        window.setCallback((Window.Callback) Proxy.newProxyInstance(RemoteVolume.class.getClassLoader(),
                new Class<?>[]{Window.Callback.class}, new RemoteVolume(callback)));
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if ("dispatchKeyEvent".equals(method.getName()) && key((KeyEvent) args[0])) return true;
        try { return method.invoke(local, args); }
        catch (InvocationTargetException error) { throw error.getCause(); }
    }

    public static boolean key(KeyEvent event) {
        int key = event.getKeyCode();
        if (!DesktopRemote.active() || key != KeyEvent.KEYCODE_VOLUME_UP
                && key != KeyEvent.KEYCODE_VOLUME_DOWN && key != KeyEvent.KEYCODE_VOLUME_MUTE) return false;
        // Consume both halves, even offline: never change the tablet's volume in Remote mode.
        if (event.getAction() != KeyEvent.ACTION_DOWN || key == KeyEvent.KEYCODE_VOLUME_MUTE && event.getRepeatCount() > 0) return true;
        long now = SystemClock.elapsedRealtime();
        if (now - lastKey < 80) return true;
        lastKey = now;
        JSONObject state = JamUI.latest.optJSONObject("volume");
        if (!DesktopRemote.connected() || state == null || !state.optBoolean("available")) {
            DesktopRemote.volumeStatus("Desktop system volume unavailable; check the Firefox helper");
            return true;
        }
        try {
            JSONObject command = JamUI.command("VOLUME");
            if (key != KeyEvent.KEYCODE_VOLUME_MUTE) command.put("delta", key == KeyEvent.KEYCODE_VOLUME_UP ? 2 : -2);
            DesktopRemote.call(command, reply -> {
                JSONObject volume = reply.optJSONObject("volume");
                if (reply.optBoolean("ok") && volume != null && volume.optBoolean("available")) {
                    DesktopRemote.volumeStatus(null);
                } else DesktopRemote.volumeStatus(reply.optString("error", "Desktop volume change failed"));
            });
        } catch (Exception error) { DesktopRemote.volumeStatus("Desktop volume change failed"); }
        return true;
    }
}
