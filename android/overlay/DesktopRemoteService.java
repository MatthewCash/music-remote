package app.morphe.extension.music.patches.jam;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Keep the outbound PC connection alive while Remote mode is enabled. */
public final class DesktopRemoteService extends Service {
    private AudioManager audio;
    private int phoneMediaPlayers;
    private final AudioManager.AudioPlaybackCallback playback = new AudioManager.AudioPlaybackCallback() {
        @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configurations) {
            int players = mediaPlayers(configurations);
            boolean started = players > phoneMediaPlayers;
            phoneMediaPlayers = players;
            if (started) pauseDesktop();
        }
    };

    private static int mediaPlayers(List<AudioPlaybackConfiguration> configurations) {
        int count = 0;
        for (AudioPlaybackConfiguration config : configurations)
            if (config.getAudioAttributes().getUsage() == AudioAttributes.USAGE_MEDIA) count++;
        return count;
    }

    private void pauseDesktop() {
        if (!DesktopRemote.active()) return;
        try {
            JSONObject state = PhoneBridge.view();
            JSONObject session = state.optJSONObject("session"), clock = state.optJSONObject("clock");
            if (session == null || !session.optBoolean("online") || clock == null || !clock.optBoolean("playing")) return;
            JSONArray items = state.optJSONArray("items");
            if (items == null) return;
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item != null && item.optBoolean("current")) {
                    JSONObject command = JamUI.command("PLAY").put("item", item.getString("id"))
                            .put("videoId", item.getString("videoId")).put("playing", false);
                    DesktopRemote.call(command, ignored -> { });
                    return;
                }
            }
        } catch (Exception ignored) { }
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("desktop_remote", "Desktop remote", NotificationManager.IMPORTANCE_LOW));
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        Notification.Builder notification = new Notification.Builder(this, "desktop_remote")
                .setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("YouTube Music desktop remote")
                .setContentText("Desktop connection active. Audio plays only on the desktop.").setOngoing(true);
        if (launch != null) notification.setContentIntent(PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE));
        startForeground(9863, notification.build());
        try {
            PhoneBridge.start(DesktopRemote.prefs().getString("pcUrl", ""), DesktopRemote.prefs().getString("pcToken", ""), DesktopRemote.prefs().getString("device", ""));
            audio = getSystemService(AudioManager.class);
            phoneMediaPlayers = mediaPlayers(audio.getActivePlaybackConfigurations());
            audio.registerAudioPlaybackCallback(playback, new Handler(Looper.getMainLooper()));
        }
        catch (Exception error) {
            android.widget.Toast.makeText(this, "Desktop connection failed: " + error.getMessage(), android.widget.Toast.LENGTH_LONG).show();
            stopSelf();
        }
    }
    @Override public int onStartCommand(Intent intent, int flags, int id) { return START_NOT_STICKY; }
    @Override public void onDestroy() {
        if (audio != null) audio.unregisterAudioPlaybackCallback(playback);
        PhoneBridge.stop();
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
