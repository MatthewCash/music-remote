package app.morphe.extension.music.patches.jam;

import android.content.Context;
import android.preference.Preference;
import android.util.AttributeSet;

@SuppressWarnings("deprecation")
public final class CarAutoSavePreference extends Preference {
    public CarAutoSavePreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        setPersistent(false);
    }

    @Override protected void onClick() { CarAutoSaveActivity.open(getContext()); }
}
