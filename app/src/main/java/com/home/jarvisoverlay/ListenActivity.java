package com.home.jarvisoverlay;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.view.KeyEvent;

/**
 * What the app icon and the remote's star button open (1.6): no screen of its own, it just listens through the remote
 * (Listen) over whatever is playing, then gets out of the way. Not set up yet -> the status screen instead.
 * Press BACK while it listens to cancel; press the star again to stop listening early.
 */
public final class ListenActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        OverlayService.start(this);
        go();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (Listen.busy) Listen.stopEarly();
        else go();
    }

    private void go() {
        boolean paired = !OverlayService.prefs(this).getString("token", "").isEmpty();
        if (!paired || !Settings.canDrawOverlays(this)) {
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 8);
            return;
        }
        if (!Listen.start(this)) Listen.stopEarly();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 8 && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) Listen.start(this);
        else finish();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_BACK && Listen.busy) {
            Listen.abort();
            return true;
        }
        return super.onKeyDown(keyCode, e);
    }
}
