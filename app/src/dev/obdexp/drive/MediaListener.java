package dev.obdexp.drive;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Notification access, the same way Android Auto gets this information:
 *  - media sessions: now playing, art, play state, direct play/pause/skip
 *  - Google Maps' navigation notification: next turn, ETA
 *  - messages (WhatsApp, SMS, Telegram…): sender and text, and their reply / mark-read actions
 *  - phone calls: who is calling, answer / decline / hang up
 * Kept in memory only; nothing is stored or sent anywhere.
 */
public class MediaListener extends NotificationListenerService {
    static final String YT_MUSIC = "com.google.android.apps.youtube.music", MAPS = "com.google.android.apps.maps";
    private static volatile MediaListener self;
    private static MediaController ctl;
    private static String artId = "", artData = "";

    @Override
    public void onListenerConnected() {
        self = this;
        try {
            StatusBarNotification[] all = getActiveNotifications();
            if (all != null) for (StatusBarNotification n : all) if (isCall(n.getNotification())) onCall(n);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onListenerDisconnected() {
        self = null;
    }

    static boolean granted(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        return nm.isNotificationListenerAccessGranted(new ComponentName(c, MediaListener.class));
    }

    // ================================================================ media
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
        return b == null ? "" : dataUrl(b, 192);
    }

    static String dataUrl(Bitmap b, int side) {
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

    static boolean isPlaying(Context c) {
        MediaController m = granted(c) ? pick(c) : null;
        PlaybackState ps = m == null ? null : m.getPlaybackState();
        return ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
    }

    // ================================================================ Google Maps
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

    // ================================================================ notifications: messages and calls
    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn.getPackageName().equals(getPackageName())) return;
            Notification n = sbn.getNotification();
            if (isCall(n)) {
                onCall(sbn);
                return;
            }
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || sbn.isOngoing()) return;
            String tmpl = n.extras.getString(Notification.EXTRA_TEMPLATE, "");
            if (!tmpl.endsWith("MessagingStyle") && !Notification.CATEGORY_MESSAGE.equals(n.category)) return;
            onMessage(sbn);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        synchronized (INBOX) {
            for (Iterator<Msg> it = INBOX.iterator(); it.hasNext(); ) {
                Msg m = it.next();
                if (m.key.equals(sbn.getKey())) {
                    m.reply = null;     // the app withdrew it (read elsewhere, or replied): keep it in the list, no reply
                    m.unread = false;
                }
            }
        }
        if (sbn.getKey().equals(callKey)) {
            callState = "none";
            callKey = null;
        }
    }

    // ---------------------------------------------------------------- messages
    static final class Msg {
        String key, id, pkg, app, convo, sender, text;
        long when;
        boolean unread = true, group;
        Notification.Action reply, markRead;
    }

    private static final LinkedList<Msg> INBOX = new LinkedList<>();
    private static final Set<String> autoReplied = new HashSet<>();
    static volatile boolean driving;

    private void onMessage(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        Bundle ex = n.extras;
        String sender = "", text = "";
        Parcelable[] msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (msgs != null && msgs.length > 0 && msgs[msgs.length - 1] instanceof Bundle) {
            Bundle last = (Bundle) msgs[msgs.length - 1];
            // a message with no sender is the phone owner's own (for example a reply just sent): not new mail
            if (last.getCharSequence("sender") == null && last.get("sender_person") == null) return;
            text = str(last.getCharSequence("text"));
            sender = str(last.getCharSequence("sender"));
            if (sender.isEmpty() && Build.VERSION.SDK_INT >= 28) {
                Object p = last.get("sender_person");
                if (p instanceof Person && ((Person) p).getName() != null) sender = ((Person) p).getName().toString();
            }
        }
        if (text.isEmpty()) text = str(ex.getCharSequence(Notification.EXTRA_TEXT));
        String title = str(ex.getCharSequence(Notification.EXTRA_TITLE));
        String convo = str(ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        if (convo.isEmpty()) convo = title;
        if (sender.isEmpty()) sender = title;
        if (text.isEmpty()) return;
        Msg m = new Msg();
        m.key = sbn.getKey();
        m.id = Integer.toHexString((m.key + text).hashCode());
        m.pkg = sbn.getPackageName();
        m.app = appLabel(this, m.pkg);
        m.convo = convo;
        m.sender = sender;
        m.text = text;
        m.when = sbn.getPostTime();
        m.group = ex.getBoolean("android.isGroupConversation", false) || !convo.equals(sender) && !convo.isEmpty();
        if (n.actions != null) {
            for (Notification.Action a : n.actions) {
                boolean hasInput = a.getRemoteInputs() != null && a.getRemoteInputs().length > 0;
                int sem = Build.VERSION.SDK_INT >= 28 ? a.getSemanticAction() : 0;
                if (hasInput && (m.reply == null || sem == Notification.Action.SEMANTIC_ACTION_REPLY)) m.reply = a;
                if (sem == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ) m.markRead = a;
            }
        }
        synchronized (INBOX) {
            for (Msg old : INBOX) if (old.id.equals(m.id)) return;      // same message posted again
            for (Iterator<Msg> it = INBOX.iterator(); it.hasNext(); ) if (it.next().key.equals(m.key)) it.remove();
            INBOX.addFirst(m);
            while (INBOX.size() > 30) INBOX.removeLast();
            inboxVersion++;
        }
        // auto-reply while driving: once per chat per drive, never to groups
        if (driving && !m.group && m.reply != null && Store.prefs(this).getBoolean("autoReply", false)) {
            synchronized (autoReplied) {
                if (autoReplied.add(m.pkg + "|" + m.convo))
                    sendReply(this, m, Store.prefs(this).getString("autoReplyText", "I'm driving right now, I'll reply when I stop."), false);
            }
        }
    }

    static volatile int inboxVersion;

    static void startDriving(boolean on) {
        driving = on;
        if (!on) synchronized (autoReplied) {
            autoReplied.clear();
        }
    }

    static String inboxJson() {
        JSONArray a = new JSONArray();
        synchronized (INBOX) {
            for (Msg m : INBOX) {
                try {
                    a.put(new JSONObject().put("id", m.id).put("app", m.app).put("pkg", m.pkg).put("convo", m.convo)
                            .put("sender", m.sender).put("text", m.text).put("when", m.when).put("unread", m.unread)
                            .put("canReply", m.reply != null).put("group", m.group));
                } catch (Exception ignored) {
                }
            }
        }
        return a.toString();
    }

    private static Msg find(String id) {
        synchronized (INBOX) {
            for (Msg m : INBOX) if (m.id.equals(id)) return m;
        }
        return null;
    }

    static boolean reply(Context c, String id, String text) {
        Msg m = find(id);
        return m != null && sendReply(c, m, text, true);
    }

    private static boolean sendReply(Context c, Msg m, String text, boolean markRead) {
        if (m.reply == null) return false;
        try {
            RemoteInput[] ris = m.reply.getRemoteInputs();
            Intent fill = new Intent();
            Bundle res = new Bundle();
            for (RemoteInput ri : ris) res.putCharSequence(ri.getResultKey(), text);
            RemoteInput.addResultsToIntent(ris, fill, res);
            m.reply.actionIntent.send(c, 0, fill);
            if (markRead) markRead(c, m);
            return true;
        } catch (PendingIntent.CanceledException e) {
            m.reply = null;
            return false;
        }
    }

    static void markRead(Context c, String id) {
        Msg m = find(id);
        if (m != null) markRead(c, m);
    }

    private static void markRead(Context c, Msg m) {
        m.unread = false;
        if (m.markRead != null) {
            try {
                m.markRead.actionIntent.send();
            } catch (Exception ignored) {
            }
        }
        inboxVersion++;
    }

    // ---------------------------------------------------------------- calls
    static volatile String callState = "none", callName = "", callKey;
    static volatile long callSince;
    private static volatile PendingIntent answerPi, declinePi, hangupPi;

    private static boolean isCall(Notification n) {
        return Notification.CATEGORY_CALL.equals(n.category);
    }

    private void onCall(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        Bundle ex = n.extras;
        int type = ex.getInt("android.callType", 0);       // CallStyle: 1 incoming, 2 ongoing, 3 screening
        PendingIntent ans = (PendingIntent) ex.getParcelable("android.answerIntent");
        PendingIntent dec = (PendingIntent) ex.getParcelable("android.declineIntent");
        PendingIntent hang = (PendingIntent) ex.getParcelable("android.hangUpIntent");
        if (n.actions != null) {
            for (Notification.Action a : n.actions) {
                String t = a.title == null ? "" : a.title.toString().toLowerCase(Locale.ROOT);
                if (ans == null && (t.contains("answer") || t.contains("accept"))) ans = a.actionIntent;
                else if (dec == null && (t.contains("decline") || t.contains("reject") || t.contains("dismiss"))) dec = a.actionIntent;
                else if (hang == null && (t.contains("hang up") || t.contains("end"))) hang = a.actionIntent;
            }
        }
        boolean ringing = type == 1 || type == 3 || (type == 0 && ans != null);
        String name = str(ex.getCharSequence(Notification.EXTRA_TITLE));
        if (Build.VERSION.SDK_INT >= 28) {
            Object p = ex.get("android.callPerson");
            if (p instanceof Person && ((Person) p).getName() != null) name = ((Person) p).getName().toString();
        }
        String prev = callState;
        callKey = sbn.getKey();
        callName = name;
        answerPi = ans;
        declinePi = dec;
        hangupPi = hang;
        callState = ringing ? "ringing" : "active";
        if (!ringing && !"active".equals(prev)) callSince = System.currentTimeMillis();
    }

    static String callJson() {
        try {
            return new JSONObject().put("state", callState).put("name", callName)
                    .put("since", "active".equals(callState) ? callSince : 0).toString();
        } catch (Exception e) {
            return "{\"state\":\"none\"}";
        }
    }

    /** Tap the call notification's own Answer / Decline / Hang up button. */
    static boolean callAction(String which) {
        PendingIntent pi = "answer".equals(which) ? answerPi : "decline".equals(which) ? declinePi : hangupPi;
        if (pi == null && "hangup".equals(which)) pi = declinePi;
        if (pi == null && "decline".equals(which)) pi = hangupPi;
        if (pi == null) return false;
        try {
            pi.send();
            return true;
        } catch (PendingIntent.CanceledException e) {
            return false;
        }
    }

    static String appLabel(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    private static String str(CharSequence c) {
        return c == null ? "" : c.toString();
    }
}
