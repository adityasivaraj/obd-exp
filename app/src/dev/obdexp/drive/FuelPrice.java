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
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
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

    /** How often to update: "daily", "weekly", "drive" (at the start of every drive) or "manual". */
    static String mode(SharedPreferences p) {
        String m = p.getString("priceMode", "");
        if (m.isEmpty()) m = p.getBoolean("autoPrice", true) ? "daily" : "manual";   // older setting
        return m;
    }

    /** A city typed in Settings; empty means "use my location". */
    static String fixedCity(Context c) {
        return Store.prefs(c).getString("priceCityFixed", "").trim();
    }

    /** Whether an automatic update is due. driveStart: called once at the start of a drive. */
    static boolean due(Context c, boolean driveStart) {
        if (busy) return false;
        SharedPreferences p = Store.prefs(c);
        String mode = mode(p);
        if ("drive".equals(mode)) return driveStart;
        // after a failed try, wait half an hour before trying again by itself
        if (System.currentTimeMillis() - p.getLong("priceTried", 0) < 30 * 60_000L) return false;
        String last = p.getString("priceDate", "");
        if ("daily".equals(mode)) return !today().equals(last);
        if ("weekly".equals(mode)) return daysSince(last) >= 7;
        return false;
    }

    private static long daysSince(String day) {
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day);
            return (System.currentTimeMillis() - d.getTime()) / 86_400_000L;
        } catch (Exception e) {
            return Long.MAX_VALUE;
        }
    }

    private static String slug(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }

    /** Look up and save today's price, and remember the outcome for Settings. Call off the main thread. */
    static String refresh(Context c, double lat, double lon) {
        if (busy) return "Already updating";
        Store.prefs(c).edit().putLong("priceTried", System.currentTimeMillis()).apply();
        String r = lookup(c, lat, lon);
        Store.prefs(c).edit().putString("priceStatus", r).putString("priceStatusDate", today()).apply();
        return r;
    }

    /** Other spellings and old names, mapped to the name Business Today uses. */
    private static final String[][] ALIASES = {
            {"kochi", "ernakulam"}, {"cochin", "ernakulam"}, {"thiruvananthapuram", "trivandrum"}, {"bangalore", "bengaluru"},
            {"bengaluru-urban", "bengaluru"}, {"gurugram", "gurgaon"}, {"bombay", "mumbai"}, {"calcutta", "kolkata"}, {"madras", "chennai"},
            {"mysuru", "mysore"}, {"prayagraj", "allahabad"}, {"belagavi", "belgaum"}, {"kalaburagi", "gulbarga"}, {"calicut", "kozhikode"},
            {"baroda", "vadodara"}, {"trichur", "thrissur"},
    };

    private static String alias(String slug) {
        for (String[] a : ALIASES) if (a[0].equals(slug)) return a[1];
        return slug;
    }

    /** The places Business Today has a petrol price page for (about 740 cities, districts and states), kept for a week. */
    private static Set<String> places(Context c) {
        SharedPreferences p = Store.prefs(c);
        String cached = p.getString("pricePlaces", "");
        if (!cached.isEmpty() && System.currentTimeMillis() - p.getLong("pricePlacesAt", 0) < 7 * 86_400_000L)
            return new HashSet<>(Arrays.asList(cached.split(",")));
        String html = get("https://www.businesstoday.in/fuel-price");
        Set<String> set = new LinkedHashSet<>();
        if (html != null) {
            Matcher m = Pattern.compile("petrol-price-in-([a-z0-9-]+)-today").matcher(html);
            while (m.find()) set.add(m.group(1));
        }
        if (set.size() < 50) return cached.isEmpty() ? null : new HashSet<>(Arrays.asList(cached.split(",")));
        p.edit().putString("pricePlaces", String.join(",", set)).putLong("pricePlacesAt", System.currentTimeMillis()).apply();
        return set;
    }

    private static void addName(List<String> out, String name) {
        if (name == null || name.trim().isEmpty()) return;
        for (String n : new String[]{name, name.replaceAll("(?i)\\b(urban|rural|district|division|city|corporation|taluk|tehsil)\\b", "")}) {
            String sl = slug(n);
            if (!sl.isEmpty() && !out.contains(sl)) out.add(sl);
        }
    }

    private static String lookup(Context c, double lat, double lon) {
        busy = true;
        try {
            // names to try, most local first: area, town, district, then the state
            List<String> names = new ArrayList<>();
            String fixed = fixedCity(c);
            if (!fixed.isEmpty()) {
                addName(names, fixed);
            } else if (Double.isNaN(lat)) {
                return "No location yet";
            } else if (Geocoder.isPresent()) {
                @SuppressWarnings("deprecation")
                List<Address> as = new Geocoder(c, Locale.ENGLISH).getFromLocation(lat, lon, 5);
                List<String> states = new ArrayList<>();
                if (as != null) {
                    for (Address a : as) {
                        addName(names, a.getSubLocality());
                        addName(names, a.getLocality());
                    }
                    for (Address a : as) addName(names, a.getSubAdminArea());
                    for (Address a : as) addName(states, a.getAdminArea());
                }
                for (String st : states) if (!names.contains(st)) names.add(st);
            }
            if (names.isEmpty()) return fixed.isEmpty() ? "Couldn't work out the city from your location" : "Type a city name";
            List<String> slugs = new ArrayList<>();
            for (String n : names) {
                String a = alias(n);
                if (!slugs.contains(a)) slugs.add(a);
            }
            Set<String> known = places(c);
            if (known != null) {
                List<String> listed = new ArrayList<>();
                for (String sl : slugs) if (known.contains(sl)) listed.add(sl);
                if (listed.isEmpty() && fixed.isEmpty())
                    return "Business Today has no petrol price for " + String.join(", ", names);
                if (!listed.isEmpty()) slugs = listed;
            }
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
            return "No petrol price found for \"" + (fixed.isEmpty() ? names.get(0) : fixed) + "\". Check the city name, or the connection";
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
