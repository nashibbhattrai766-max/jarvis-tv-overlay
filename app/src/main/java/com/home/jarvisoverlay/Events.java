package com.home.jarvisoverlay;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Checks an event from Jarvis and copies only the fields the page understands, with sane limits. */
final class Events {
    private Events() {
    }

    static JSONObject clean(byte[] body) throws JSONException {
        JSONObject in = new JSONObject(new String(body, java.nio.charset.StandardCharsets.UTF_8));
        String type = in.optString("type");
        JSONObject out = new JSONObject().put("type", type);
        switch (type) {
            case "say":
                out.put("text", clip(in.optString("text"), 600));
                out.put("dur", range(in.optDouble("dur", 1), 0.2, 60));
                out.put("delay", range(in.optDouble("delay", 0), 0, 30));
                if (in.has("card")) out.put("card", card(in.optJSONObject("card")));
                return out;
            case "card":
                out.put("delay", range(in.optDouble("delay", 0), 0, 30));
                out.put("card", card(in.optJSONObject("card")));
                return out;
            case "end":
                out.put("delay", range(in.optDouble("delay", 0), 0, 60));
                return out;
            case "hide":
                return out;
            case "demo":
                String w = in.optString("which");
                if (w.equals("stage") || w.equals("stage-yt") || w.equals("scan") || w.equals("scan-bad") || w.equals("love")) out.put("which", w);
                return out;
            default:
                throw new JSONException("unknown event type");
        }
    }

    private static JSONObject card(JSONObject c) throws JSONException {
        JSONObject o = new JSONObject();
        if (c == null) return o;
        o.put("kind", clip(c.optString("kind"), 20));
        o.put("title", clip(c.optString("title"), 120));
        o.put("sub", clip(c.optString("sub"), 160));
        o.put("wide", c.optBoolean("wide", false));
        o.put("list", c.optBoolean("list", false));
        String shape = c.optString("shape");
        if ("poster".equals(shape) || "wide".equals(shape)) o.put("shape", shape);
        if (c.optBoolean("stage", false)) o.put("stage", true);   // full-screen recommendations (1.3)
        o.put("label", clip(c.optString("label"), 30));
        JSONArray seeds = c.optJSONArray("seeds");
        if (seeds != null) {
            JSONArray a = new JSONArray();
            for (int i = 0; i < Math.min(4, seeds.length()); i++) {
                JSONObject it = seeds.optJSONObject(i);
                if (it == null) continue;
                JSONObject x = new JSONObject().put("title", clip(it.optString("title"), 60)).put("wide", it.optBoolean("wide", false));
                String u = it.optString("image");
                if (u.startsWith("https://") && u.length() < 500) x.put("image", u);
                a.put(x);
            }
            o.put("seeds", a);
        }
        String img = c.optString("image");
        if (img.startsWith("https://") && img.length() < 500) o.put("image", img);
        JSONArray items = c.optJSONArray("items");
        if (items != null) {
            JSONArray a = new JSONArray();
            for (int i = 0; i < Math.min(5, items.length()); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                JSONObject x = new JSONObject().put("title", clip(it.optString("title"), 120));
                x.put("sub", clip(it.optString("sub"), 120));
                if (it.has("match")) x.put("match", range(it.optDouble("match", 0), 0, 100));
                if (it.has("plot")) x.put("plot", clip(it.optString("plot"), 260));
                if (it.has("why")) x.put("why", clip(it.optString("why"), 70));
                JSONArray g = it.optJSONArray("genres");
                if (g != null) {
                    JSONArray gg = new JSONArray();
                    for (int k = 0; k < Math.min(3, g.length()); k++) gg.put(clip(g.optString(k), 14));
                    x.put("genres", gg);
                }
                JSONArray bc = it.optJSONArray("because");
                if (bc != null) {
                    JSONArray bb = new JSONArray();
                    for (int k = 0; k < Math.min(4, bc.length()); k++) bb.put(Math.max(0, Math.min(3, bc.optInt(k))));
                    x.put("because", bb);
                }
                String u = it.optString("image");
                if (u.startsWith("https://") && u.length() < 500) x.put("image", u);
                a.put(x);
            }
            o.put("items", a);
        }
        JSONObject sc = c.optJSONObject("scan");          // full-screen checks (1.10)
        if (sc != null) {
            JSONObject x = new JSONObject().put("heading", clip(sc.optString("heading"), 40)).put("verdict", clip(sc.optString("verdict"), 40))
                    .put("ok", sc.optBoolean("ok", true));
            JSONArray rows = sc.optJSONArray("rows"), out = new JSONArray();
            if (rows != null) {
                for (int i = 0; i < Math.min(24, rows.length()); i++) {
                    JSONObject r = rows.optJSONObject(i);
                    if (r == null) continue;
                    JSONObject y = new JSONObject().put("label", clip(r.optString("label"), 40)).put("value", clip(r.optString("value"), 40))
                            .put("pct", range(r.optDouble("pct", 100), 0, 100)).put("bad", r.optBoolean("bad", false));
                    if (r.has("ok") && !r.isNull("ok")) y.put("ok", r.optBoolean("ok", true));
                    out.put(y);
                }
            }
            o.put("scan", x.put("rows", out));
        }
        JSONObject lv = c.optJSONObject("love");          // welcome home (1.10)
        if (lv != null) o.put("love", new JSONObject().put("name", clip(lv.optString("name"), 30)).put("title", clip(lv.optString("title"), 30)));
        return o;
    }

    private static String clip(String s, int n) {
        return s == null ? "" : s.length() <= n ? s : s.substring(0, n);
    }

    private static double range(double v, double lo, double hi) {
        return Double.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v));
    }
}
