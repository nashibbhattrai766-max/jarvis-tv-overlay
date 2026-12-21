package com.home.jarvisoverlay;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Test (1.5): can this app hear through the remote's microphone? Records 5 s when the app is opened (e.g. by the
 * remote's star button), and keeps the result for Jarvis to fetch (GET /v1/mictest, token needed).
 */
final class MicTest {
    static final int RATE = 16000, SECONDS = 5;
    static volatile String state = "";            // shown on the status screen
    static volatile JSONObject last = null;
    private static volatile boolean running = false;

    private MicTest() {
    }

    static synchronized void start(Context ctx) {
        if (running) return;
        running = true;
        state = "Mic test: listening for 5 s — say something";
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                last = record(app);
                state = "Mic test done: " + last.optString("summary");
            } catch (Throwable e) {
                state = "Mic test failed: " + e;
                try {
                    last = new JSONObject().put("ok", false).put("error", String.valueOf(e)).put("at", System.currentTimeMillis());
                } catch (Exception ignored) {
                }
            } finally {
                running = false;
            }
        }, "mictest").start();
    }

    private static JSONObject record(Context ctx) throws Exception {
        JSONObject out = new JSONObject().put("at", System.currentTimeMillis());
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        JSONArray devs = new JSONArray();
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            devs.put(new JSONObject().put("type", d.getType()).put("name", String.valueOf(d.getProductName())).put("id", d.getId()));
        }
        out.put("inputs", devs);
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("recorder didn't start (permission?)");
        short[] pcm = new short[RATE * SECONDS];
        int got = 0;
        rec.startRecording();
        try {
            Thread.sleep(300);
            AudioDeviceInfo r = rec.getRoutedDevice();
            out.put("routed", r == null ? JSONObject.NULL : new JSONObject().put("type", r.getType()).put("name", String.valueOf(r.getProductName())));
            while (got < pcm.length) {
                int n = rec.read(pcm, got, Math.min(1600, pcm.length - got));
                if (n <= 0) break;
                got += n;
            }
        } finally {
            rec.stop();
            rec.release();
        }
        JSONArray levels = new JSONArray();         // loudness every quarter second
        int peak = 0;
        double sum = 0;
        for (int i = 0; i < got; i += RATE / 4) {
            double s = 0;
            int end = Math.min(got, i + RATE / 4);
            for (int j = i; j < end; j++) {
                s += pcm[j] * (double) pcm[j];
                peak = Math.max(peak, Math.abs((int) pcm[j]));
            }
            sum += s;
            levels.put(Math.round(Math.sqrt(s / Math.max(1, end - i))));
        }
        long rms = Math.round(Math.sqrt(sum / Math.max(1, got)));
        byte[] wav = new byte[got * 2];
        for (int i = 0; i < got; i++) {
            wav[2 * i] = (byte) pcm[i];
            wav[2 * i + 1] = (byte) (pcm[i] >> 8);
        }
        out.put("ok", true).put("samples", got).put("rms", rms).put("peak", peak).put("levels", levels)
                .put("pcm16_b64", Base64.encodeToString(wav, Base64.NO_WRAP))
                .put("summary", got == 0 ? "no audio at all" : (peak < 50 ? "silence (mic not reaching the app)" : "sound heard, level " + rms + ", peak " + peak));
        return out;
    }
}
