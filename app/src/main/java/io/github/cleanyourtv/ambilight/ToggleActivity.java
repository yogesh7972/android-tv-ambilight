package io.github.cleanyourtv.ambilight;

import android.app.Activity;
import android.os.Bundle;

/**
 * Translucent zero-UI fallback entrypoint invoked by CleanYourTV's AccessibilityService only if
 * Android 14 restricts direct background startForegroundService when waking Ambilight from OFF.
 */
public final class ToggleActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AmbilightService.toggleFromShortcut(this);
        finish();
        overridePendingTransition(0, 0);
    }
}
