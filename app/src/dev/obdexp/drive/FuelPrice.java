package dev.obdexp.drive;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Today's petrol price where the phone is. The city comes from Android's geocoder; only that name is
 * sent out, to Business Today's daily city price page (https://www.businesstoday.in/fuel-price/...).
 * Runs at most once a day. The price is kept per date so each drive is costed at its own day's price.
 */
final class FuelPrice {
    private static final Pattern PRICE = Pattern.compile("Petrol price in ([^<.]{2,50}?) (?:stands at|is retailing at) (?:₹|Rs\\.?) ?([0-9]{2,3}\\.[0-9]{1,2})");
    private static volatile boolean busy;

    private FuelPrice() {
    }

    static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    static boolean due(Context c) {
        SharedPreferences p = Store.prefs(c);
        return p.getBoolean("autoPrice", true) && !today().equals(p.getString("priceDate", "")) && !busy;
    }

    /** Look up and save today's price. Returns a short status line. Call off the main thread. */
    static String refresh(Context c, double lat, double lon) {
        if (busy) return "Already updating";
        busy = true;
        try {
            List<String> slugs = new ArrayList<>();
            if (Geocoder.isPresent()) {
                @SuppressWarnings("deprecation")
                List<Address> as = new Geocoder(c, Locale.ENGLISH).getFromLocation(lat, lon, 1);
                if (as != null && !as.isEmpty()) {
                    Address a = as.get(0);
                    LinkedHashSet<String> names = new LinkedHashSet<>();
                    for (String s : new String[]{a.getLocality(), a.getSubAdminArea(), a.getSubLocality()}) {
                        if (s == null || s.trim().isEmpty()) continue;
                        names.add(s);
                        names.add(s.replaceAll("(?i)\\b(urban|district|division|city|corporation)\\b", "").trim());
                    }
                    for (String n : names) {
                        String slug = n.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
                        if (!slug.isEmpty() && !slugs.contains(slug)) slugs.add(slug);
                    }
                }
            }
            if (slugs.isEmpty()) return "Couldn't work out the city from your location";
            for (String slug : slugs) {
                String html = get("https://www.businesstoday.in/fuel-price/petrol-price-in-" + slug + "-today");
                if (html == null) continue;
                Matcher m = PRICE.matcher(html);
                if (!m.find()) continue;
                double price = Double.parseDouble(m.group(2));
                if (price < 50 || price > 250) continue;
                save(c, price, m.group(1).trim());
                return String.format(Locale.US, "%.2f in %s", price, m.group(1).trim());
            }
            return "No price page found for " + slugs.get(0);
        } catch (Exception e) {
            return "Couldn't update the fuel price: " + e.getMessage();
        } finally {
            busy = false;
        }
    }

    private static void save(Context c, double price, String city) {
        SharedPreferences p = Store.prefs(c);
        JSONObject hist;
        try {
            hist = new JSONObject(p.getString("priceHistory", "{}"));
            hist.put(today(), price);
        } catch (Exception e) {
            hist = new JSONObject();
        }
        p.edit().putString("price", String.valueOf(price)).putString("priceCity", city).putString("priceDate", today())
                .putString("priceHistory", hist.toString()).apply();
    }

    private static String get(String url) {
        HttpURLConnection h = null;
        try {
            h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(10000);
            h.setReadTimeout(15000);
            h.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) DriveAssist");
            if (h.getResponseCode() != 200) return null;
            try (InputStream in = h.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0 && bo.size() < 3_000_000) bo.write(buf, 0, n);
                return new String(bo.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (h != null) h.disconnect();
        }
    }
}
