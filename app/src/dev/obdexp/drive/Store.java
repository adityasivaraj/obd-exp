package dev.obdexp.drive;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

import org.json.JSONObject;

import java.io.File;
import java.util.Iterator;

/** Where drives are saved, and the app settings. */
final class Store {
    private Store() {
    }

    /** Documents/OBD on the phone (same folder the Termux buttons used), else the app's own folder. */
    static File dir(Context ctx) {
        File d = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "OBD");
        try {
            d.mkdirs();
            File probe = new File(d, ".obd-drive-probe");
            if (d.isDirectory() && (probe.exists() || probe.createNewFile())) {
                probe.delete();
                return d;
            }
        } catch (Exception ignored) {
        }
        File f = ctx.getExternalFilesDir("drives");
        if (f == null) f = new File(ctx.getFilesDir(), "drives");
        f.mkdirs();
        return f;
    }

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static final String[] KEYS = {"fuel", "price", "currency", "mass", "autoStart", "musicOnStart", "keepScreen"};

    static JSONObject settings(Context ctx) {
        SharedPreferences p = prefs(ctx);
        JSONObject o = new JSONObject();
        try {
            o.put("fuel", p.getString("fuel", "E20"));
            o.put("price", Double.parseDouble(p.getString("price", "103")));
            o.put("currency", p.getString("currency", "₹"));
            o.put("mass", Double.parseDouble(p.getString("mass", "1350")));
            o.put("autoStart", p.getBoolean("autoStart", true));
            o.put("musicOnStart", p.getBoolean("musicOnStart", false));
            o.put("keepScreen", p.getBoolean("keepScreen", true));
            o.put("home", p.getString("home", ""));
            o.put("work", p.getString("work", ""));
            o.put("speakSummary", p.getBoolean("speakSummary", true));
            o.put("slopeHint", p.getBoolean("slopeHint", true));
            o.put("priceMode", FuelPrice.mode(p));
            o.put("priceCityFixed", p.getString("priceCityFixed", ""));
            o.put("priceStatus", p.getString("priceStatus", ""));
            o.put("priceStatusDate", p.getString("priceStatusDate", ""));
            o.put("priceCity", p.getString("priceCity", ""));
            o.put("priceDate", p.getString("priceDate", ""));
            o.put("priceHistory", p.getString("priceHistory", "{}"));
            o.put("carBt", p.getString("carBt", ""));
            o.put("carBtName", p.getString("carBtName", ""));
            o.put("carAutoOpen", p.getBoolean("carAutoOpen", true));
            o.put("carOnDrive", p.getBoolean("carOnDrive", true));
            o.put("carOrientation", p.getString("carOrientation", "auto"));
            o.put("carMaps", p.getString("carMaps", "panel"));
            o.put("dnd", p.getBoolean("dnd", true));
            o.put("announce", p.getBoolean("announce", true));
            o.put("autoReply", p.getBoolean("autoReply", false));
            o.put("autoReplyText", p.getString("autoReplyText", "I'm driving right now, I'll reply when I stop."));
            o.put("dir", dir(ctx).getAbsolutePath());
        } catch (Exception ignored) {
        }
        return o;
    }

    static void save(Context ctx, JSONObject o) {
        SharedPreferences.Editor e = prefs(ctx).edit();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            Object v = o.opt(k);
            if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
            else if (v != null) e.putString(k, String.valueOf(v));
        }
        e.apply();
    }

    /** Petrol density in g/L for the chosen blend. */
    static double density(Context ctx) {
        String f = prefs(ctx).getString("fuel", "E20");
        return "E0".equals(f) ? 745 : "E10".equals(f) ? 749 : 754;
    }
}
