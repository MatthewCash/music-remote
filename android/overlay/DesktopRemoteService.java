package app.morphe.extension.music.patches.jam;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Keep the outbound PC connection alive while Remote mode is enabled. */
public final class DesktopRemoteService extends Service {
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
        try { PhoneBridge.start(DesktopRemote.prefs().getString("pcUrl", ""), DesktopRemote.prefs().getString("pcToken", ""), DesktopRemote.prefs().getString("device", "")); }
        catch (Exception error) {
            android.widget.Toast.makeText(this, "Desktop connection failed: " + error.getMessage(), android.widget.Toast.LENGTH_LONG).show();
            stopSelf();
        }
    }
    @Override public int onStartCommand(Intent intent, int flags, int id) { return START_NOT_STICKY; }
    @Override public void onDestroy() { PhoneBridge.stop(); super.onDestroy(); }
    @Override public IBinder onBind(Intent intent) { return null; }
}
