package com.home.jarvisoverlay;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;

/**
 * What the TV is playing, for "who's in this?" / "how long is left?" and to check a YouTube link started.
 * Android only lists other apps' media sessions to an enabled notification listener, so this class is one;
 * it ignores notifications. setup_tv.py enables it with: cmd notification allow_listener <this component>.
 */
public final class MediaWatch extends NotificationListenerService {

    /** {"ok":true,"playing":{package,title,artist,state,position,duration}} or playing:null; error if not allowed. */
    static JSONObject now(Context ctx) throws JSONException {
        JSONObject out = new JSONObject().put("ok", true);
        List<MediaController> list;
        try {
            MediaSessionManager m = ctx.getSystemService(MediaSessionManager.class);
            list = m.getActiveSessions(new ComponentName(ctx, MediaWatch.class));
        } catch (SecurityException e) {
            return new JSONObject().put("ok", false).put("error", "media access not allowed (run setup_tv.py again)");
        }
        MediaController best = null;
        for (MediaController c : list) {          // the playing one wins, else the first with a title
            PlaybackState st = c.getPlaybackState();
            if (st != null && st.getState() == PlaybackState.STATE_PLAYING) { best = c; break; }
            if (best == null && c.getMetadata() != null) best = c;
        }
        if (best == null) return out.put("playing", JSONObject.NULL);
        JSONObject p = new JSONObject().put("package", best.getPackageName());
        MediaMetadata md = best.getMetadata();
        if (md != null) {
            String title = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            if (title == null || title.isEmpty()) title = md.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            if (artist == null || artist.isEmpty()) artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
            p.put("title", clip(title)).put("artist", clip(artist));
            long d = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            if (d > 0) p.put("duration", d / 1000.0);
        }
        PlaybackState st = best.getPlaybackState();
        if (st != null) {
            String[] names = {"none", "stopped", "paused", "playing", "fast_forwarding", "rewinding", "buffering", "error",
                    "connecting", "skipping_previous", "skipping_next", "skipping_to_queue_item"};
            int s = st.getState();
            p.put("state", s >= 0 && s < names.length ? names[s] : String.valueOf(s));
            long pos = st.getPosition();
            if (pos >= 0) {
                if (s == PlaybackState.STATE_PLAYING && st.getLastPositionUpdateTime() > 0)
                    pos += (long) ((SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime()) * st.getPlaybackSpeed());
                p.put("position", pos / 1000.0);
            }
        }
        return out.put("playing", p);
    }

    private static String clip(String s) {
        return s == null ? "" : s.length() <= 200 ? s : s.substring(0, 200);
    }
}
