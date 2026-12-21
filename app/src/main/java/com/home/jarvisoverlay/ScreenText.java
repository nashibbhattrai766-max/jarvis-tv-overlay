package com.home.jarvisoverlay;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Reads the words on the TV screen, only when Jarvis asks (GET /v1/screen): the app in front, the item the remote has
 * highlighted, and the visible text (titles, descriptions, buttons). Nothing is kept or sent anywhere else.
 * Turned on by setup_tv.py (Settings > Accessibility). Our own card window is skipped.
 */
public final class ScreenText extends AccessibilityService {
    static volatile ScreenText instance;

    @Override
    protected void onServiceConnected() {
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // nothing to do: the screen is only read on request
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    static JSONObject read() throws Exception {
        ScreenText s = instance;
        JSONObject out = new JSONObject();
        if (s == null) {
            out.put("ok", false).put("error", "screen reading not allowed (turn on Jarvis on TV in Settings > Accessibility)");
            return out;
        }
        AccessibilityNodeInfo root = null;
        List<AccessibilityWindowInfo> windows = s.getWindows();
        if (windows != null) {
            for (AccessibilityWindowInfo w : windows) {   // the app's own window, not our card or the system bars
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                CharSequence pkg = r.getPackageName();
                if (pkg != null && pkg.toString().equals(s.getPackageName())) continue;
                if (root == null || w.isActive() || w.isFocused()) root = r;
            }
        }
        if (root == null) root = s.getRootInActiveWindow();
        if (root == null) {
            out.put("ok", false).put("error", "nothing readable on screen");
            return out;
        }
        LinkedHashSet<String> texts = new LinkedHashSet<>();
        String focused = "";
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int seen = 0, chars = 0;
        while (!q.isEmpty() && seen < 1500 && chars < 6000) {
            AccessibilityNodeInfo n = q.poll();
            seen++;
            if (n == null || !n.isVisibleToUser()) continue;
            String t = label(n);
            if (!t.isEmpty() && texts.add(t)) chars += t.length();
            if (n.isFocused() || n.isAccessibilityFocused()) {   // what the remote has highlighted
                String f = deepLabel(n, 3);
                if (!f.isEmpty()) focused = f;
            }
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        out.put("ok", true);
        out.put("package", String.valueOf(root.getPackageName()));
        out.put("focused", focused);
        out.put("texts", new JSONArray(texts));
        return out;
    }

    private static String label(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t == null || t.toString().trim().isEmpty()) t = n.getContentDescription();
        if (t == null) return "";
        String s = t.toString().replaceAll("\\s+", " ").trim();
        return s.length() > 400 ? s.substring(0, 400) : s;
    }

    /** a highlighted tile's own text is often in its children: gather a little of it */
    private static String deepLabel(AccessibilityNodeInfo n, int depth) {
        StringBuilder b = new StringBuilder(label(n));
        if (depth > 0) {
            for (int i = 0; i < n.getChildCount() && b.length() < 200; i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c == null) continue;
                String t = deepLabel(c, depth - 1);
                if (!t.isEmpty() && b.indexOf(t) < 0) b.append(b.length() > 0 ? " | " : "").append(t);
            }
        }
        return b.toString();
    }
}
