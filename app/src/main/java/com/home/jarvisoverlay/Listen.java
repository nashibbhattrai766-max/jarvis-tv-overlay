package com.home.jarvisoverlay;

import android.app.Activity;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.ToneGenerator;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Ask Jarvis with the remote (1.6): the star button opens ListenActivity, this records through the remote's mic,
 * sends the clip to Jarvis on the PC (POST :47815/ask) and plays the spoken reply on the TV itself (out through
 * HDMI ARC to the soundbar), with the words on the overlay in step with the voice.
 *
 * Jarvis answers with frames: 1 byte kind ('J' json, 'A' 16-bit mono audio) + 4 byte length + payload.
 *   J {"heard": text} | J {"say": text, "sr": rate, "card": {...}} then A pcm | J {"end": true} | J {"error": text}
 */
final class Listen {
    static final int RATE = 16000, JARVIS_PORT = 47815;
    static volatile boolean busy = false;
    static volatile String state = "";
    private static volatile boolean cancel = false, aborted = false;
    private static Mic mic;

    private Listen() {
    }

    /** Star pressed again while listening: stop recording now (what was said so far still goes to Jarvis). */
    static void stopEarly() {
        cancel = true;
    }

    /** BACK: forget it, send nothing. */
    static void abort() {
        aborted = true;
        cancel = true;
    }

    static synchronized boolean start(Activity a) {
        if (busy) return false;
        busy = true;
        cancel = aborted = false;
        Context app = a.getApplicationContext();
        new Thread(() -> {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            AudioFocusRequest focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build();
            try {
                am.requestAudioFocus(focus);            // the TV's sound dips while you talk and while Jarvis answers
                // One press = a short conversation: when Jarvis ends on a question ("Which one should I play?") the
                // remote's mic opens again by itself. The (invisible) activity stays up meanwhile: Android only lets an
                // app use the mic while it's on screen.
                long notBefore = 0;
                boolean greet = true;
                mic = new Mic();
                while (true) {
                    short[] pcm = record(mic, app, greet, notBefore);
                    if (greet) new Thread(() -> fetchGreeting(app), "greet").start();   // fresh for next time
                    if (pcm == null) {
                        overlay(new JSONObject().put("type", greet ? "hide" : "end"));
                        state = "Nothing heard";
                        break;
                    }
                    state = "Asking Jarvis…";
                    overlay(card("Thinking…", ""));
                    long again = ask(app, pcm);          // 0, or when Jarvis will have finished asking its question
                    if (again == 0 || aborted) break;
                    notBefore = again;
                    greet = false;
                    cancel = false;
                }
                a.runOnUiThread(a::finish);
            } catch (Throwable e) {
                state = "Ask Jarvis failed: " + e;
                try {
                    overlay(card("Couldn't reach Jarvis", "Is Jarvis running on the PC?"));
                    overlay(new JSONObject().put("type", "end"));
                } catch (Exception ignored) {
                }
                a.runOnUiThread(a::finish);
            } finally {
                if (mic != null) mic.close();
                mic = null;
                am.abandonAudioFocusRequest(focus);
                busy = false;
            }
        }, "listen").start();
        return true;
    }

    // ---- the greeting ("How can I help, love?" in Jarvis's voice), kept on the TV so it plays the moment ★ is pressed
    private static volatile byte[] greetPcm;
    private static volatile int greetRate;
    private static volatile String greetText = "";

    private static void loadGreeting(Context ctx) {
        if (greetPcm != null) return;
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(), "greet.pcm");
            int rate = OverlayService.prefs(ctx).getInt("greet_rate", 0);
            if (!f.exists() || rate <= 0) return;
            byte[] b = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                new DataInputStream(in).readFully(b);
            }
            greetText = OverlayService.prefs(ctx).getString("greet_text", "");
            greetRate = rate;
            greetPcm = b;
        } catch (Exception ignored) {
        }
    }

    /** Ask Jarvis for the greeting's audio (GET :47815/greet) and keep it. */
    static void fetchGreeting(Context ctx) {
        try {
            String host = OverlayService.prefs(ctx).getString("jarvis_host", "");
            String token = OverlayService.prefs(ctx).getString("token", "");
            if (host.isEmpty() || token.isEmpty()) return;
            HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + JARVIS_PORT + "/greet").openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(30000);
            c.setRequestProperty("X-Jarvis-Token", token);
            if (c.getResponseCode() != 200) return;
            int rate = Integer.parseInt(c.getHeaderField("X-Rate"));
            String text = java.net.URLDecoder.decode(String.valueOf(c.getHeaderField("X-Text")), "UTF-8");
            int len = c.getContentLength();
            if (len <= 0 || len > 2_000_000) return;
            byte[] b = new byte[len];
            try (DataInputStream in = new DataInputStream(c.getInputStream())) {
                in.readFully(b);
            }
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(new java.io.File(ctx.getFilesDir(), "greet.pcm"))) {
                o.write(b);
            }
            OverlayService.prefs(ctx).edit().putInt("greet_rate", rate).putString("greet_text", text).apply();
            greetPcm = b;
            greetRate = rate;
            greetText = text;
        } catch (Exception ignored) {
        }
    }

    /** Starts the greeting; returns when it will have finished (uptime ms), or 0 if there's none yet. */
    private static long playGreeting() {
        byte[] b = greetPcm;
        int rate = greetRate;
        if (b == null || rate <= 0) return 0;
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(b.length).build();
        t.write(b, 0, b.length);
        t.play();
        long ms = b.length / 2 * 1000L / rate;
        try {
            overlay(new JSONObject().put("type", "say").put("text", greetText.isEmpty() ? "How can I help?" : greetText)
                    .put("dur", ms / 1000.0).put("delay", 0.05).put("card", new JSONObject().put("kind", "").put("title", "").put("sub", "")));
        } catch (Exception ignored) {
        }
        new Thread(() -> {
            SystemClock.sleep(ms + 500);
            t.release();
        }, "greet").start();
        return SystemClock.uptimeMillis() + ms + 120;
    }

    /** The remote's mic sends a flat placeholder (one repeated value) for ~2 s while it connects. Jarvis greets you over
     *  that wait (or beeps, the first time), then records until a pause after speech. null if nothing was said. */
    /** One recording for the whole conversation: Google's remote service only connects the remote's mic when the
     *  recording starts right after ★ is pressed. If it stops, a second one gets the box's dead input instead. So a
     *  reader keeps it running (the mic light stays on while Jarvis talks) and each turn takes what came after. */
    private static final class Mic {
        final AudioRecord rec;
        final java.util.concurrent.LinkedBlockingDeque<long[]> times = new java.util.concurrent.LinkedBlockingDeque<>();
        final java.util.concurrent.LinkedBlockingDeque<short[]> blocks = new java.util.concurrent.LinkedBlockingDeque<>();
        volatile boolean on = true;
        final Thread reader;

        Mic() {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("microphone unavailable");
            rec.startRecording();
            reader = new Thread(() -> {
                while (on) {
                    short[] b = new short[RATE / 20];   // 50 ms
                    int n = rec.read(b, 0, b.length);
                    if (n <= 0) break;
                    synchronized (this) {
                        blocks.add(n == b.length ? b : java.util.Arrays.copyOf(b, n));
                        times.add(new long[]{SystemClock.uptimeMillis()});
                        while (blocks.size() > 400) {   // keep the last 20 s
                            blocks.poll();
                            times.poll();
                        }
                    }
                }
            }, "mic");
            reader.start();
        }

        /** next block (waits up to 1 s); its time in t[0]. null if the mic stopped. */
        short[] next(long[] t) throws InterruptedException {
            long end = SystemClock.uptimeMillis() + 1000;
            while (SystemClock.uptimeMillis() < end) {
                synchronized (this) {
                    short[] b = blocks.poll();
                    if (b != null) {
                        t[0] = times.poll()[0];
                        return b;
                    }
                }
                Thread.sleep(10);
            }
            return null;
        }

        void close() {
            on = false;
            try {
                rec.stop();
            } catch (Exception ignored) {
            }
            try {
                reader.join(500);
            } catch (InterruptedException ignored) {
            }
            rec.release();
        }
    }

    private static short[] record(Mic mic, Context ctx, boolean greet, long notBefore) throws Exception {
        long greetEnd = 0;
        if (greet) {
            loadGreeting(ctx);
            greetEnd = playGreeting();
        }
        ShortBuf out = new ShortBuf();
        long[] t = new long[1];
        short[] block;
        if (greet) {
            long t0 = SystemClock.uptimeMillis();
            state = "Connecting to the remote's mic…";
            while (true) {                               // 1) the placeholder while the remote's mic connects
                block = mic.next(t);
                if (block == null) throw new IllegalStateException("microphone stopped");
                if (distinct(block) > 20) break;
                if (SystemClock.uptimeMillis() - t0 > 4000) throw new IllegalStateException("the remote's mic didn't open");
                if (cancel) return null;
            }
        }
        // Jarvis's voice reaches the soundbar late (HDMI ARC): skip everything until a moment after it
        long from = Math.max(greetEnd, notBefore) + 650;
        while (!cancel) {
            long wait = from - SystemClock.uptimeMillis();
            if (wait > 0) {
                Thread.sleep(Math.min(wait, 50));
                continue;
            }
            synchronized (mic) {                         // drop what was heard while Jarvis was talking
                while (!mic.times.isEmpty() && mic.times.peek()[0] < from) {
                    mic.times.poll();
                    mic.blocks.poll();
                }
            }
            break;
        }
        if (cancel) return null;
        if (!greet || greetEnd == 0)                     // a follow-up, or no greeting yet: a short tone instead
            new ToneGenerator(AudioManager.STREAM_MUSIC, 45).startTone(ToneGenerator.TONE_PROP_ACK, 150);
        overlay(card("Listening…", greet ? "Ask me anything" : "Go ahead"));
        state = "Listening…";
        long live = SystemClock.uptimeMillis(), lastLoud = 0, firstLoud = 0, loudMs = 0, flatMs = 0;
        while (!cancel) {                                // 2) the request
            block = mic.next(t);
            if (block == null) break;
            long now = t[0];
            if (now - live < 300) continue;              // the tone itself
            out.add(block, block.length);
            flatMs = distinct(block) <= 2 ? flatMs + 50 : 0;
            if (flatMs >= 2500) {                        // the remote's mic was disconnected after all
                overlay(card("Press ★ to answer", "The remote's mic closed"));
                return null;
            }
            if (rms(block, block.length) > 350) {
                lastLoud = now;
                loudMs += 50;
                if (firstLoud == 0) firstLoud = now;
            }
            if (firstLoud != 0 && now - lastLoud > 1000) {
                if (loudMs >= 300) break;                // finished talking
                firstLoud = 0;                           // just a knock or a blip: keep listening
                loudMs = 0;
            }
            if (firstLoud == 0 && now - live > 7000) return null;            // said nothing
            if (now - live > 15000) break;
        }
        return loudMs < 300 || aborted ? null : out.get();
    }

    private static long ask(Context ctx, short[] pcm) throws Exception {
        String host = OverlayService.prefs(ctx).getString("jarvis_host", "");
        String token = OverlayService.prefs(ctx).getString("token", "");
        if (host.isEmpty() || token.isEmpty()) throw new IllegalStateException("not paired with Jarvis yet");
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + JARVIS_PORT + "/ask").openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(60000);
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("X-Jarvis-Token", token);
        c.setRequestProperty("Content-Type", "application/octet-stream");
        byte[] body = new byte[pcm.length * 2];
        for (int i = 0; i < pcm.length; i++) {
            body[2 * i] = (byte) pcm[i];
            body[2 * i + 1] = (byte) (pcm[i] >> 8);
        }
        c.setFixedLengthStreamingMode(body.length);
        try (OutputStream o = c.getOutputStream()) {
            o.write(body);
        }
        if (c.getResponseCode() != 200) throw new IllegalStateException("Jarvis said HTTP " + c.getResponseCode());
        AudioTrack track = null;
        int sr = 0;
        long written = 0;
        boolean first = true;
        long again = 0;
        JSONObject pending = null;
        try (DataInputStream in = new DataInputStream(c.getInputStream())) {
            while (true) {
                int kind;
                try {
                    kind = in.readUnsignedByte();
                } catch (EOFException e) {
                    break;
                }
                int len = in.readInt();
                if (len < 0 || len > 8_000_000) throw new IllegalStateException("bad frame");
                byte[] data = new byte[len];
                in.readFully(data);
                if (kind == 'J') {
                    JSONObject j = new JSONObject(new String(data, StandardCharsets.UTF_8));
                    if (j.has("heard")) {
                        state = "Heard: " + j.optString("heard");
                        overlay(card("“" + j.optString("heard") + "”", "Thinking…"));
                    } else if (j.has("say")) {
                        pending = j;
                    } else if (j.has("end") || j.has("error")) {
                        double left = track == null ? 0 : Math.max(0, (written - track.getPlaybackHeadPosition()) / (double) sr);
                        if (j.optBoolean("listen") && !aborted) again = SystemClock.uptimeMillis() + (long) (left * 1000);
                        else overlay(new JSONObject().put("type", "end").put("delay", left));
                        break;
                    }
                } else if (kind == 'A' && pending != null) {
                    int rate = pending.optInt("sr", 24000);
                    if (track == null || rate != sr) {
                        if (track != null) drain(track, written, sr);
                        sr = rate;
                        written = 0;
                        track = new AudioTrack.Builder()
                                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr)
                                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                                .setTransferMode(AudioTrack.MODE_STREAM)
                                .setBufferSizeInBytes(Math.max(AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), sr * 2))
                                .build();
                        track.play();
                    }
                    int samples = data.length / 2;
                    double wait = Math.max(0, (written - track.getPlaybackHeadPosition()) / (double) sr);
                    JSONObject say = new JSONObject().put("type", "say").put("text", pending.optString("say"))
                            .put("dur", samples / (double) sr).put("delay", wait + 0.05);
                    if (first && pending.has("card")) say.put("card", pending.getJSONObject("card"));
                    first = false;
                    overlay(say);
                    track.write(data, 0, data.length);
                    written += samples;
                    pending = null;
                }
            }
            if (track != null && again == 0) {          // last answer: the video's sound stays down until Jarvis is done
                drain(track, written, sr);
            } else if (track != null) {                  // a question: let the voice finish while the mic reopens
                final AudioTrack t = track;
                final long w = written;
                final int r = sr;
                track = null;
                new Thread(() -> {
                    try {
                        drain(t, w, r);
                    } catch (InterruptedException ignored) {
                    } finally {
                        t.release();
                    }
                }, "voice").start();
            }
        } finally {
            if (track != null) track.release();
            c.disconnect();
        }
        state = again == 0 ? "Done" : "Listening for your answer";
        return again;
    }

    private static void drain(AudioTrack t, long written, int sr) throws InterruptedException {
        long end = SystemClock.uptimeMillis() + 2000 + written * 1000L / Math.max(1, sr);
        while (t.getPlaybackHeadPosition() < written && SystemClock.uptimeMillis() < end) Thread.sleep(50);
        t.stop();
    }

    private static JSONObject card(String title, String sub) throws Exception {
        return new JSONObject().put("type", "card").put("card", new JSONObject().put("kind", "").put("title", title).put("sub", sub));
    }

    private static void overlay(JSONObject ev) {
        OverlayService s = OverlayService.instance;
        if (s == null || s.overlay == null) return;
        try {
            s.overlay.post(Events.clean(ev.toString().getBytes(StandardCharsets.UTF_8)), SystemClock.uptimeMillis());
        } catch (Exception ignored) {
        }
    }

    private static int distinct(short[] b) {
        java.util.HashSet<Short> s = new java.util.HashSet<>();
        for (short x : b) {
            s.add(x);
            if (s.size() > 20) break;
        }
        return s.size();
    }

    private static double rms(short[] b, int n) {
        double s = 0;
        for (int i = 0; i < n; i++) s += b[i] * (double) b[i];
        return Math.sqrt(s / Math.max(1, n));
    }

    private static final class ShortBuf {
        private short[] a = new short[RATE * 4];
        private int n = 0;

        void add(short[] b, int len) {
            if (n + len > a.length) a = java.util.Arrays.copyOf(a, Math.max(a.length * 2, n + len));
            System.arraycopy(b, 0, a, n, len);
            n += len;
        }

        short[] get() {
            return java.util.Arrays.copyOf(a, n);
        }
    }
}
