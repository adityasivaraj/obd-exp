package dev.obdexp.drive;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.ArrayDeque;

/**
 * Speaks without talking over Google Maps: waits while another app is giving spoken directions (or the
 * assistant is talking), lowers the music while it speaks, and if Maps starts an instruction mid-sentence it
 * stops and says that sentence again once Maps has finished.
 */
final class Speaker implements AudioManager.OnAudioFocusChangeListener {
    private static final AudioAttributes ATTR = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private static final long MAX_WAIT_MS = 15_000;

    private final Context app;
    private final AudioManager am;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayDeque<String> queue = new ArrayDeque<>();
    private TextToSpeech tts;
    private boolean ready, starting;
    private String current;
    private long waitingSince;
    private int seq;
    private AudioFocusRequest focus;
    private final Runnable nextLater = this::next;

    Speaker(Context c) {
        app = c.getApplicationContext();
        am = app.getSystemService(AudioManager.class);
    }

    void say(String text) {
        if (text == null || text.trim().isEmpty()) return;
        ui.post(() -> {
            queue.add(text);
            while (queue.size() > 6) queue.poll();
            next();
        });
    }

    void shutdown() {
        ui.removeCallbacksAndMessages(null);
        queue.clear();
        current = null;
        releaseFocus();
        if (tts != null) tts.shutdown();
        tts = null;
        ready = false;
    }

    private void next() {
        if (current != null) return;
        if (tts == null) {
            if (starting) return;
            starting = true;
            tts = new TextToSpeech(app, st -> ui.post(() -> {
                starting = false;
                ready = st == TextToSpeech.SUCCESS;
                if (!ready) { queue.clear(); return; }
                tts.setAudioAttributes(ATTR);
                tts.setOnUtteranceProgressListener(progress);
                next();
            }));
            return;
        }
        if (!ready) return;
        if (queue.isEmpty()) { releaseFocus(); return; }
        if (othersSpeaking()) {
            long now = System.currentTimeMillis();
            if (waitingSince == 0) waitingSince = now;
            if (now - waitingSince < MAX_WAIT_MS) {
                ui.removeCallbacks(nextLater);
                ui.postDelayed(nextLater, 400);
                return;
            }
        }
        waitingSince = 0;
        if (focus == null) {
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(ATTR).setOnAudioFocusChangeListener(this, ui).build();
            am.requestAudioFocus(focus);      // the music is lowered while this is held
        }
        current = queue.poll();
        tts.speak(current, TextToSpeech.QUEUE_FLUSH, null, "say" + (++seq));
    }

    /** Spoken directions or the assistant playing from another app right now. */
    private boolean othersSpeaking() {
        try {
            for (AudioPlaybackConfiguration c : am.getActivePlaybackConfigurations()) {
                int u = c.getAudioAttributes().getUsage();
                if (u == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE || u == AudioAttributes.USAGE_ASSISTANT) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void releaseFocus() {
        if (focus != null) am.abandonAudioFocusRequest(focus);
        focus = null;
    }

    private final UtteranceProgressListener progress = new UtteranceProgressListener() {
        @Override
        public void onStart(String id) {
        }

        @Override
        public void onDone(String id) {
            ui.post(() -> { current = null; next(); });
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onError(String id) {
            ui.post(() -> { current = null; next(); });
        }

        @Override
        public void onStop(String id, boolean interrupted) {
            // stopped by us when Maps started talking; onAudioFocusChange already re-queued it
        }
    };

    @Override
    public void onAudioFocusChange(int change) {
        if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
                || change == AudioManager.AUDIOFOCUS_LOSS) {
            // another app (usually Maps) started speaking: stop, and say this sentence again after it
            if (current != null) {
                queue.addFirst(current);
                current = null;
                if (tts != null) tts.stop();
            }
            releaseFocus();
            ui.removeCallbacks(nextLater);
            ui.postDelayed(nextLater, 700);
        }
    }
}
