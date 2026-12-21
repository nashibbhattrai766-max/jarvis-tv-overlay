package com.home.jarvisoverlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.Settings;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;

/**
 * Keeps the overlay ready and listens for Jarvis on port 47830.
 *   GET  /v1/ping   -> {"ok":true,"paired":..,"overlay":..}   (no secrets, for checking it's up)
 *   POST /v1/event  -> header X-Jarvis-Token must match the paired token; body is one event (see Events)
 *   GET  /v1/now    -> what's playing (MediaWatch);  GET /v1/screen -> the words on screen (ScreenText); both need the token
 */
public final class OverlayService extends Service {
    static final int PORT = 47830;
    static volatile OverlayService instance;
    static volatile String lastError = "";
    static volatile String lastEvent = "";

    private TinyHttp http;
    Overlay overlay;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
    }

    static void start(Context c) {
        c.startForegroundService(new Intent(c, OverlayService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        goForeground();
        overlay = new Overlay(this);
        overlay.prepare();
        http = new TinyHttp(PORT, this::handle);
        new Thread(() -> Listen.fetchGreeting(this), "greet").start();   // the star button's spoken greeting
        try {
            http.start();
            lastError = "";
        } catch (Exception e) {
            lastError = "couldn't listen on port " + PORT + ": " + e.getMessage();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (http != null) http.stop();
        if (overlay != null) overlay.destroy();
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void goForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("jarvis", "Jarvis on TV", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, "jarvis")
                .setSmallIcon(R.drawable.icon)
                .setContentTitle("Jarvis on TV")
                .setContentText("Ready to show Jarvis's replies")
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1, n);
    }

    private TinyHttp.Response handle(String method, String path, Map<String, String> headers, byte[] body, String peer) {
        String token = prefs(this).getString("token", "");
        boolean canDraw = Settings.canDrawOverlays(this);
        if (path.equals("/v1/ping")) {
            return new TinyHttp.Response(200, "{\"ok\":true,\"app\":\"jarvis-tv\",\"version\":\"" + BuildConfig.VERSION_NAME
                    + "\",\"paired\":" + !token.isEmpty() + ",\"overlay\":" + canDraw + "}");
        }
        if (!path.equals("/v1/event") && !path.equals("/v1/now") && !path.equals("/v1/screen") && !path.equals("/v1/mictest")) return null;
        if (token.isEmpty()) return new TinyHttp.Response(403, "{\"ok\":false,\"error\":\"not paired\"}");
        if (!TinyHttp.sameSecret(headers.get("x-jarvis-token"), token)) return new TinyHttp.Response(401, "{\"ok\":false,\"error\":\"wrong token\"}");
        if (peer.matches("\\d+\\.\\d+\\.\\d+\\.\\d+") && !peer.equals(prefs(this).getString("jarvis_host", "")))
        {
            prefs(this).edit().putString("jarvis_host", peer).apply();   // where to send remote-button requests
            new Thread(() -> Listen.fetchGreeting(this), "greet").start();
        }
        if (path.equals("/v1/now")) {   // what's playing (GET)
            try {
                return new TinyHttp.Response(200, MediaWatch.now(this).toString());
            } catch (Exception e) {
                return new TinyHttp.Response(500, "{\"ok\":false,\"error\":" + TinyHttp.quote(String.valueOf(e.getMessage())) + "}");
            }
        }
        if (path.equals("/v1/mictest")) {   // result of the last remote-mic test (GET)
            JSONObject r = MicTest.last;
            return new TinyHttp.Response(200, r == null ? "{\"ok\":false,\"error\":\"no test yet\",\"state\":" + TinyHttp.quote(MicTest.state) + "}" : r.toString());
        }
        if (path.equals("/v1/screen")) {   // the words on screen right now (GET), read only on request
            try {
                return new TinyHttp.Response(200, ScreenText.read().toString());
            } catch (Exception e) {
                return new TinyHttp.Response(500, "{\"ok\":false,\"error\":" + TinyHttp.quote(String.valueOf(e.getMessage())) + "}");
            }
        }
        if (!method.equals("POST")) return new TinyHttp.Response(405, "{\"ok\":false,\"error\":\"use POST\"}");
        if (!canDraw) return new TinyHttp.Response(409, "{\"ok\":false,\"error\":\"overlay permission missing\"}");
        long received = SystemClock.uptimeMillis();
        JSONObject ev;
        try {
            ev = Events.clean(body);
        } catch (JSONException e) {
            return new TinyHttp.Response(400, "{\"ok\":false,\"error\":" + TinyHttp.quote(e.getMessage()) + "}");
        }
        lastEvent = ev.optString("type") + " from " + peer;
        overlay.post(ev, received);
        String err = overlay.lastError;
        return new TinyHttp.Response(200, err.isEmpty() ? "{\"ok\":true}" : "{\"ok\":true,\"warning\":" + TinyHttp.quote(err) + "}");
    }
}
