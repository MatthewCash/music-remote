package app.morphe.extension.music.patches.jam;

import android.content.Context;
import android.preference.Preference;
import android.util.AttributeSet;

@SuppressWarnings({"deprecation", "unused"})
public final class DesktopRemotePreference extends Preference {
    public DesktopRemotePreference(Context context, AttributeSet attributes) {
        super(context, attributes);
        setPersistent(false);
    }
    @Override protected void onClick() { DesktopRemote.configure(getContext()); }
}
