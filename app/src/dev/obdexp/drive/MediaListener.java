package dev.obdexp.drive;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Notification access lets the app see the phone's media sessions (song, artist, art, play state, and
 * direct play/pause/skip, the same API Android Auto uses) and Google Maps' navigation notification
 * (next turn, ETA). Nothing is stored or sent anywhere.
 */
public class MediaListener extends NotificationListenerService {
    static final String YT_MUSIC = "com.google.android.apps.youtube.music", MAPS = "com.google.android.apps.maps";
    private static volatile MediaListener self;
    private static MediaController ctl;
    private static String artId = "", artData = "";

    @Override
    public void onListenerConnected() {
        self = this;
    }

    @Override
    public void onListenerDisconnected() {
        self = null;
    }

    static boolean granted(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        return nm.isNotificationListenerAccessGranted(new ComponentName(c, MediaListener.class));
    }

    /** The session to show: YouTube Music if it has one, otherwise whatever is playing, otherwise the first. */
    private static synchronized MediaController pick(Context c) {
        try {
            MediaSessionManager msm = c.getSystemService(MediaSessionManager.class);
            List<MediaController> list = msm.getActiveSessions(new ComponentName(c, MediaListener.class));
            MediaController best = null;
            int bestScore = -1;
            for (MediaController m : list) {
                PlaybackState ps = m.getPlaybackState();
                boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
                int score = (playing ? 2 : 0) + (YT_MUSIC.equals(m.getPackageName()) ? 1 : 0);
                if (score > bestScore) {
                    best = m;
                    bestScore = score;
                }
            }
            ctl = best;
        } catch (SecurityException e) {
            ctl = null;
        }
        return ctl;
    }

    static String nowPlaying(Context c) {
        JSONObject o = new JSONObject();
        try {
            boolean ok = granted(c);
            o.put("access", ok);
            MediaController m = ok ? pick(c) : null;
            if (m == null) return o.toString();
            o.put("pkg", m.getPackageName());
            MediaMetadata md = m.getMetadata();
            if (md != null) {
                o.put("title", str(md.getText(MediaMetadata.METADATA_KEY_TITLE)));
                String artist = str(md.getText(MediaMetadata.METADATA_KEY_ARTIST));
                if (artist.isEmpty()) artist = str(md.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE));
                o.put("artist", artist).put("album", str(md.getText(MediaMetadata.METADATA_KEY_ALBUM)));
                o.put("dur", md.getLong(MediaMetadata.METADATA_KEY_DURATION));
                String id = m.getPackageName() + "|" + o.optString("title") + "|" + artist;
                synchronized (MediaListener.class) {
                    if (!id.equals(artId)) {
                        artId = id;
                        artData = encodeArt(md);
                    }
                }
                o.put("artId", Integer.toHexString(id.hashCode()));
            }
            PlaybackState ps = m.getPlaybackState();
            if (ps != null) {
                boolean playing = ps.getState() == PlaybackState.STATE_PLAYING;
                long pos = ps.getPosition();
                if (playing && ps.getLastPositionUpdateTime() > 0)
                    pos += (long) ((SystemClock.elapsedRealtime() - ps.getLastPositionUpdateTime()) * ps.getPlaybackSpeed());
                o.put("playing", playing).put("buffering", ps.getState() == PlaybackState.STATE_BUFFERING)
                        .put("pos", Math.max(0, pos)).put("speed", ps.getPlaybackSpeed());
            }
        } catch (Exception ignored) {
        }
        return o.toString();
    }

    static synchronized String art() {
        return artData;
    }

    private static String encodeArt(MediaMetadata md) {
        Bitmap b = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        if (b == null) return "";
        int side = 192;
        Bitmap s = Bitmap.createScaledBitmap(b, side, Math.max(1, b.getHeight() * side / Math.max(1, b.getWidth())), true);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        s.compress(Bitmap.CompressFormat.JPEG, 82, bo);
        return "data:image/jpeg;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
    }

    /** Returns false when there is no session to control (the caller then falls back to media keys). */
    static boolean control(Context c, String action, long arg) {
        if (!granted(c)) return false;
        MediaController m = pick(c);
        if (m == null) return false;
        MediaController.TransportControls tc = m.getTransportControls();
        PlaybackState ps = m.getPlaybackState();
        boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        switch (action) {
            case "play": tc.play(); break;
            case "pause": tc.pause(); break;
            case "next": tc.skipToNext(); break;
            case "prev":
                if (ps != null && ps.getPosition() > 5000) tc.seekTo(0); else tc.skipToPrevious();
                break;
            case "seek": tc.seekTo(arg); break;
            default:
                if (playing) tc.pause(); else tc.play();
        }
        return true;
    }

    /** Google Maps' ongoing navigation notification: next instruction, road, ETA. */
    static String navInfo(Context c) {
        JSONObject o = new JSONObject();
        try {
            o.put("access", granted(c));
            MediaListener s = self;
            if (s == null) return o.toString();
            StatusBarNotification[] all = s.getActiveNotifications();
            if (all == null) return o.toString();
            for (StatusBarNotification n : all) {
                if (!MAPS.equals(n.getPackageName())) continue;
                Notification nt = n.getNotification();
                boolean nav = Notification.CATEGORY_NAVIGATION.equals(nt.category) || n.isOngoing();
                if (!nav) continue;
                Bundle ex = nt.extras;
                String title = str(ex.getCharSequence(Notification.EXTRA_TITLE));
                if (title.isEmpty()) continue;
                o.put("active", true).put("title", title).put("text", str(ex.getCharSequence(Notification.EXTRA_TEXT)))
                        .put("sub", str(ex.getCharSequence(Notification.EXTRA_SUB_TEXT)));
                break;
            }
        } catch (Exception ignored) {
        }
        return o.toString();
    }

    private static String str(CharSequence c) {
        return c == null ? "" : c.toString();
    }
}
