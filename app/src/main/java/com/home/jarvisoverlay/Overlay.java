package com.home.jarvisoverlay;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;

/**
 * The corner window over whatever the TV is showing. It holds a WebView with assets/overlay.html,
 * is only attached while the card is on screen, and never takes focus or touches/keys.
 */
final class Overlay {
    /** Share of the screen the window covers (bottom-right). overlay.html is laid out for this box. */
    static final float WIDTH = 0.46f, HEIGHT = 0.36f;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowManager wm;
    private final ArrayList<Object[]> pending = new ArrayList<>(); // {JSONObject event, Long receivedAt}
    private WebView web;
    private boolean attached, ready;
    private long busyUntil;
    volatile String lastError = "";

    Overlay(Context ctx) {
        this.ctx = ctx;
        this.wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    /** Load the page ahead of time so the first card appears without a loading delay. */
    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    void prepare() {
        main.post(() -> {
            if (web != null) return;
            web = new WebView(ctx);
            web.setBackgroundColor(Color.TRANSPARENT);
            web.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            web.setFocusable(false);
            web.setVerticalScrollBarEnabled(false);
            web.setHorizontalScrollBarEnabled(false);
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setAllowFileAccess(false);
            s.setAllowContentAccess(false);
            s.setDomStorageEnabled(false);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            s.setMediaPlaybackRequiresUserGesture(true);
            web.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                    return true; // the card never navigates anywhere
                }
            });
            web.addJavascriptInterface(new Bridge(), "Android");
            web.loadUrl("file:///android_asset/overlay.html");
        });
    }

    /** Called on any thread with a checked event; receivedAt is SystemClock.uptimeMillis() when it arrived. */
    void post(JSONObject ev, long receivedAt) {
        main.post(() -> {
            busyUntil = SystemClock.uptimeMillis() + 1500;
            pending.add(new Object[]{ev, receivedAt});
            if (web == null) prepare();
            if (!attached) attach();
            if (ready) flush();
        });
    }

    void demo() {
        demo("");
    }

    void demo(String which) {
        try {
            post(new JSONObject().put("type", "demo").put("which", which), SystemClock.uptimeMillis());
        } catch (JSONException ignored) {
        }
    }

    void destroy() {
        main.post(() -> {
            detach(true);
            if (web != null) web.destroy();
            web = null;
            ready = false;
        });
    }

    private void flush() {
        long now = SystemClock.uptimeMillis();
        for (Object[] p : pending) {
            JSONObject ev = (JSONObject) p[0];
            long received = (Long) p[1];
            try {
                // the delay counted from when Jarvis sent it: take off the time it waited here
                double delay = ev.optDouble("delay", 0) - (now - received) / 1000.0;
                ev.put("delay", Math.max(0, delay));
            } catch (JSONException ignored) {
            }
            web.evaluateJavascript("window.J&&J.ev(" + ev + ")", null);
        }
        pending.clear();
    }

    private void attach() {
        if (attached || web == null) return;
        if (!Settings.canDrawOverlays(ctx)) {
            lastError = "no permission to draw over other apps";
            pending.clear();
            return;
        }
        Point screen = screenSize();
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                Math.round(screen.x * WIDTH), Math.round(screen.y * HEIGHT),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.setTitle("Jarvis");
        try {
            wm.addView(web, lp);
            attached = true;
            lastError = "";
        } catch (RuntimeException e) {
            lastError = "couldn't show the card: " + e.getMessage();
            pending.clear();
        }
    }

    private void detach(boolean force) {
        if (!attached) return;
        if (!force && SystemClock.uptimeMillis() < busyUntil) return; // a new event just came in; the page will say idle again later
        try {
            wm.removeView(web);
        } catch (RuntimeException ignored) {
        }
        attached = false;
    }

    private Point screenSize() {
        if (Build.VERSION.SDK_INT >= 30) {
            Rect b = wm.getCurrentWindowMetrics().getBounds();
            return new Point(b.width(), b.height());
        }
        Point p = new Point();
        //noinspection deprecation
        wm.getDefaultDisplay().getRealSize(p);
        return p;
    }

    final class Bridge {
        @JavascriptInterface
        public void ready() {
            main.post(() -> {
                ready = true;
                if (attached) flush();
            });
        }

        /** The page wants a taller window for a long list: ratio = wanted height / normal height (1 = normal, at most 2.2). */
        @JavascriptInterface
        public void height(double ratio) {
            main.post(() -> {
                if (!attached || web == null) return;
                Point screen = screenSize();
                double r = Double.isNaN(ratio) ? 1 : Math.max(1, Math.min(2.2, ratio));
                int h = (int) Math.round(screen.y * HEIGHT * r);
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) web.getLayoutParams();
                if (lp == null || lp.height == h) return;
                lp.height = h;
                try {
                    wm.updateViewLayout(web, lp);
                } catch (RuntimeException ignored) {
                }
            });
        }

        /** The page wants the whole screen (recommendations) or its normal corner back. Still never focusable or touchable. */
        @JavascriptInterface
        public void full(boolean on) {
            main.post(() -> {
                if (!attached || web == null) return;
                Point screen = screenSize();
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) web.getLayoutParams();
                if (lp == null) return;
                int w = on ? screen.x : Math.round(screen.x * WIDTH), h = on ? screen.y : Math.round(screen.y * HEIGHT);
                if (lp.width == w && lp.height == h) return;
                lp.width = w;
                lp.height = h;
                try {
                    wm.updateViewLayout(web, lp);
                } catch (RuntimeException ignored) {
                }
            });
        }

        @JavascriptInterface
        public void idle() {
            main.post(() -> detach(false));
        }
    }
}
