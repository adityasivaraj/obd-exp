package dev.obdexp.drive;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.telecom.TelecomManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Favourites, recent calls, calling a contact by name, answering and ending calls. */
final class Phone {
    private Phone() {
    }

    static boolean has(Context c, String perm) {
        return c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    static final String[] PERMS = {Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALL_LOG, Manifest.permission.ANSWER_PHONE_CALLS};

    static boolean allowed(Context c) {
        for (String p : PERMS) if (!has(c, p)) return false;
        return true;
    }

    /** Starred contacts with their main number and photo. */
    static String favourites(Context c) {
        JSONArray a = new JSONArray();
        if (!has(c, Manifest.permission.READ_CONTACTS)) return a.toString();
        Set<String> seen = new HashSet<>();
        try (Cursor q = c.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI},
                ContactsContract.CommonDataKinds.Phone.STARRED + "=1", null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC, " + ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY + " DESC")) {
            while (q != null && q.moveToNext() && a.length() < 12) {
                if (!seen.add(q.getString(0))) continue;
                a.put(new JSONObject().put("name", q.getString(1)).put("number", q.getString(2)).put("photo", photo(c, q.getString(3))));
            }
        } catch (Exception ignored) {
        }
        return a.toString();
    }

    private static String photo(Context c, String uri) {
        if (uri == null) return "";
        try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(uri))) {
            Bitmap b = BitmapFactory.decodeStream(in);
            return b == null ? "" : MediaListener.dataUrl(b, 96);
        } catch (Exception e) {
            return "";
        }
    }

    static String recents(Context c) {
        JSONArray a = new JSONArray();
        if (!has(c, Manifest.permission.READ_CALL_LOG)) return a.toString();
        Set<String> seen = new HashSet<>();
        try (Cursor q = c.getContentResolver().query(CallLog.Calls.CONTENT_URI,
                new String[]{CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE},
                null, null, CallLog.Calls.DATE + " DESC")) {
            while (q != null && q.moveToNext() && a.length() < 15) {
                String num = q.getString(0);
                if (num == null || num.isEmpty() || !seen.add(num)) continue;
                a.put(new JSONObject().put("number", num).put("name", q.getString(1) == null ? "" : q.getString(1))
                        .put("type", q.getInt(2)).put("date", q.getLong(3)));
            }
        } catch (Exception ignored) {
        }
        return a.toString();
    }

    /** Best match for a spoken name: exact, then starts with, then contains; starred first. */
    static JSONObject find(Context c, String name) {
        if (!has(c, Manifest.permission.READ_CONTACTS)) return null;
        String want = name.toLowerCase(Locale.ROOT).trim();
        JSONObject best = null;
        int bestScore = 0;
        ContentResolver cr = c.getContentResolver();
        try (Cursor q = cr.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.STARRED, ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY},
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?", new String[]{"%" + name.trim() + "%"}, null)) {
            while (q != null && q.moveToNext()) {
                String n = q.getString(0) == null ? "" : q.getString(0).toLowerCase(Locale.ROOT);
                int s = n.equals(want) ? 30 : n.startsWith(want) ? 20 : 10;
                s += q.getInt(2) * 5 + q.getInt(3) * 2;
                if (s > bestScore) {
                    bestScore = s;
                    best = new JSONObject().put("name", q.getString(0)).put("number", q.getString(1));
                }
            }
        } catch (Exception ignored) {
        }
        return best;
    }

    static void dial(Context c, String number) {
        Uri u = Uri.fromParts("tel", number, null);
        Intent i = new Intent(has(c, Manifest.permission.CALL_PHONE) ? Intent.ACTION_CALL : Intent.ACTION_DIAL, u)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    @SuppressWarnings({"deprecation", "MissingPermission"})
    static void answer(Context c) {
        if (has(c, Manifest.permission.ANSWER_PHONE_CALLS)) {
            try {
                c.getSystemService(TelecomManager.class).acceptRingingCall();
                return;
            } catch (Exception ignored) {
            }
        }
        MediaListener.callAction("answer");
    }

    @SuppressWarnings({"deprecation", "MissingPermission"})
    static void end(Context c, boolean ringing) {
        if (has(c, Manifest.permission.ANSWER_PHONE_CALLS)) {
            try {
                if (c.getSystemService(TelecomManager.class).endCall()) return;
            } catch (Exception ignored) {
            }
        }
        MediaListener.callAction(ringing ? "decline" : "hangup");
    }
}
