package com.home.jarvisoverlay;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;

/**
 * Status screen: is it paired, may it draw over other apps, where is it listening, plus a test button.
 * Pairing (once, over adb):  am start -n com.home.jarvisoverlay/.MainActivity --es token <token from Jarvis config>
 */
public final class MainActivity extends Activity {
    private TextView status;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 1500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        takeToken(getIntent());
        OverlayService.start(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(64), dp(40), dp(64), dp(40));
        root.setBackgroundColor(Color.rgb(2, 13, 21));

        TextView title = new TextView(this);
        title.setText("Jarvis on TV");
        title.setTextColor(Color.rgb(73, 215, 255));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        root.addView(title);

        status = new TextView(this);
        status.setTextColor(Color.rgb(234, 252, 255));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        status.setLineSpacing(0, 1.35f);
        status.setPadding(0, dp(16), 0, dp(24));
        root.addView(status);

        LinearLayout row = new LinearLayout(this);
        Button test = new Button(this);
        test.setText("Show test card");
        test.setOnClickListener(v -> {
            OverlayService s = OverlayService.instance;
            if (s != null && s.overlay != null) s.overlay.demo();
        });
        row.addView(test);
        Button rec = new Button(this);
        rec.setText("Test recommendations");
        rec.setOnClickListener(v -> {
            OverlayService s = OverlayService.instance;
            if (s != null && s.overlay != null) s.overlay.demo("stage");
        });
        row.addView(rec);
        Button perm = new Button(this);
        perm.setText("Overlay permission");
        perm.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            } catch (RuntimeException e) {
                status.append("\nThis TV has no screen for that; grant it over adb (see notes).");
            }
        });
        row.addView(perm);
        root.addView(row);
        Button mic = new Button(this);
        mic.setText("Mic test");
        mic.setOnClickListener(v -> micTest());
        row.addView(mic);
        setContentView(root);
        test.requestFocus();
    }

    /** Opened from the home screen or the remote's star button (not by Jarvis pairing it). */
    private static boolean launched(Intent i) {
        return i != null && Intent.ACTION_MAIN.equals(i.getAction()) && i.getStringExtra("token") == null;
    }

    private void micTest() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7);
            return;
        }
        MicTest.start(this);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 7 && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) MicTest.start(this);
        else if (code == 7) MicTest.state = "Mic test: microphone permission was refused";
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        takeToken(i);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(tick);
        super.onPause();
    }

    private void takeToken(Intent i) {
        String t = i == null ? null : i.getStringExtra("token");
        if (t != null && t.length() >= 16 && t.length() <= 200) OverlayService.prefs(this).edit().putString("token", t).apply();
    }

    private void refresh() {
        boolean paired = !OverlayService.prefs(this).getString("token", "").isEmpty();
        boolean canDraw = Settings.canDrawOverlays(this);
        OverlayService s = OverlayService.instance;
        StringBuilder b = new StringBuilder();
        b.append(paired ? "✓ Paired with Jarvis" : "✗ Not paired yet").append('\n');
        b.append(canDraw ? "✓ Allowed to draw over other apps" : "✗ Not allowed to draw over other apps yet").append('\n');
        b.append(s != null ? "✓ Listening on " + String.join(", ", addresses()) + " port " + OverlayService.PORT : "… starting").append('\n');
        if (!OverlayService.lastEvent.isEmpty()) b.append("Last message: ").append(OverlayService.lastEvent).append('\n');
        String err = !OverlayService.lastError.isEmpty() ? OverlayService.lastError : (s != null && s.overlay != null ? s.overlay.lastError : "");
        if (!err.isEmpty()) b.append("Problem: ").append(err).append('\n');
        if (!MicTest.state.isEmpty()) b.append(MicTest.state).append('\n');
        if (!Listen.state.isEmpty()) b.append("Ask Jarvis (star button): ").append(Listen.state).append('\n');
        String jh = OverlayService.prefs(this).getString("jarvis_host", "");
        b.append(jh.isEmpty() ? "✗ Jarvis's address not known yet (it's learnt when Jarvis next talks to the TV)" : "✓ Jarvis is at " + jh).append('\n');
        status.setText(b);
    }

    private static ArrayList<String> addresses() {
        ArrayList<String> out = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) if (a instanceof Inet4Address) out.add(a.getHostAddress());
            }
        } catch (Exception ignored) {
        }
        if (out.isEmpty()) out.add("?");
        return out;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
