package dev.obdexp.drive;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * The info and mode06 commands of obd_logger.py in one go. Saves info-<date>-<time>.txt and
 * mode06-<date>-<time>.txt in the same format, and returns a JSON summary for the app screen.
 */
final class HealthCheck {
    private static final String[] MID_KEYS = {"01", "02", "21", "31", "35", "39", "3A", "3B", "3C", "3D", "41", "42", "81", "A1", "A2", "A3", "A4", "A5"};
    private static final String[] MID_VALS = {"O2 sensor B1S1", "O2 sensor B1S2", "Catalyst B1", "EGR", "VVT B1", "EVAP 0.150in",
            "EVAP 0.090in", "EVAP 0.040in", "EVAP 0.020in", "Purge flow", "O2 heater B1S1", "O2 heater B1S2",
            "Fuel system B1", "Misfire general", "Misfire cyl 1", "Misfire cyl 2", "Misfire cyl 3", "Misfire cyl 4"};

    static String midName(int mid) {
        String k = String.format("%02X", mid);
        for (int i = 0; i < MID_KEYS.length; i++) if (MID_KEYS[i].equals(k)) return MID_VALS[i];
        return "";
    }

    static JSONObject run(UsbManager mgr, UsbDevice dev, File dir) throws Exception {
        JSONObject res = new JSONObject();
        Date now = new Date();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now);
        String nice = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now);
        StringBuilder info = new StringBuilder("info report, " + nice + "\n");
        StringBuilder m6 = new StringBuilder("mode06 report, " + nice + "\n");
        Elm elm = Elm.connect(mgr, dev);
        try {
            String head = "USB device: " + elm.adapterName() + "\nAdapter on USB @ 115200: " + elm.ident + "   battery " + elm.volts + "\n";
            info.append(head);
            m6.append(head);
            res.put("adapter", elm.ident).put("volts", elm.volts);

            elm.setEcu("7E0");
            int[] vin = elm.first("0902", 2000);
            if (vin != null && vin[0] == 0x49) {
                StringBuilder v = new StringBuilder();
                for (int i = 3; i < vin.length; i++) if (vin[i] >= 32 && vin[i] < 127) v.append((char) vin[i]);
                info.append("VIN: ").append(v).append('\n');
                res.put("vin", v.toString());
            }
            Set<Integer> sup = new TreeSet<>(Obd.supported(elm));
            StringBuilder ids = new StringBuilder(), names = new StringBuilder();
            for (int x : sup) {
                ids.append(ids.length() > 0 ? " " : "").append(String.format("%02X", x));
                if (Obd.BY_ID.containsKey(x)) names.append(names.length() > 0 ? ", " : "").append(Obd.BY_ID.get(x).name);
            }
            info.append("Supported mode-01 PIDs: ").append(ids).append("\n  known names: ").append(names).append('\n');

            JSONArray mons = new JSONArray();
            int[] p = elm.first("0101", 5000);
            if (p != null && p[0] == 0x41 && p.length >= 6) {
                int a = p[2], b = p[3], c = p[4], d = p[5];
                boolean mil = (a & 0x80) != 0;
                info.append(String.format("\nCheck-engine light: %s   stored emission codes: %d\n", mil ? "ON" : "off", a & 0x7F));
                info.append("Readiness monitors (spark-ignition):\n");
                res.put("mil", mil).put("emissionCodes", a & 0x7F);
                String[] n1 = {"Misfire", "Fuel system", "Components"};
                for (int bit = 0; bit < 3; bit++)
                    if ((b & (1 << bit)) != 0) {
                        boolean done = (b & (1 << (bit + 4))) == 0;
                        info.append(String.format("  %-22s %s\n", n1[bit], done ? "complete" : "NOT complete"));
                        mons.put(new JSONObject().put("name", n1[bit]).put("complete", done));
                    }
                String[] n2 = {"Catalyst", "Heated catalyst", "EVAP system", "Secondary air", "A/C refrigerant", "O2 sensor", "O2 sensor heater", "EGR/VVT"};
                for (int bit = 0; bit < 8; bit++)
                    if ((c & (1 << bit)) != 0) {
                        boolean done = (d & (1 << bit)) == 0;
                        info.append(String.format("  %-22s %s\n", n2[bit], done ? "complete" : "NOT complete"));
                        mons.put(new JSONObject().put("name", n2[bit]).put("complete", done));
                    }
            }
            res.put("monitors", mons);
            String[] labels = {"Stored", "Pending", "Permanent"};
            int[] svcs = {0x03, 0x07, 0x0A};
            for (int i = 0; i < 3; i++) {
                List<String> codes = Obd.dtcs(elm, svcs[i]);
                String txt = codes == null ? "no reply" : codes.isEmpty() ? "none" : pyList(codes);
                info.append(labels[i]).append(" codes (engine): ").append(txt).append('\n');
                res.put(labels[i].toLowerCase(Locale.US), codes == null ? JSONObject.NULL : new JSONArray(codes));
            }

            // mode 06
            List<Integer> mids = new ArrayList<>();
            for (int base = 0; base < 0x100; base += 0x20) {
                int[] q = elm.first(String.format("06%02X", base), 2000);
                if (q == null || q[0] != 0x46 || q.length < 5) break;
                int off = q.length >= 6 ? 2 : 1;
                long bits = ((long) q[off] << 24) | (q[off + 1] << 16) | (q[off + 2] << 8) | q[off + 3];
                for (int i = 0; i < 32; i++)
                    if ((bits & (1L << (31 - i))) != 0 && (base + i + 1) % 0x20 != 0) mids.add(base + i + 1);
                if ((bits & 1) == 0) break;
            }
            m6.append("On-board test results (raw units; PASS = min <= value <= max;\n");
            m6.append("  'not run' = value and limits all 0, 'no range' = min above max: the test hasn't run since codes were cleared)\n");
            m6.append(String.format("%-4s %-20s %-4s %-5s %7s %7s %7s  result\n", "MID", "test", "TID", "unit", "value", "min", "max"));
            JSONArray tests = new JSONArray();
            for (int mid : mids) {
                int[] q = elm.first(String.format("06%02X", mid), 2000);
                if (q == null || q[0] != 0x46) continue;
                for (int k = 1; k + 9 <= q.length; k += 9) {
                    if (q[k] != mid) continue;
                    int v = q[k + 3] * 256 + q[k + 4], lo = q[k + 5] * 256 + q[k + 6], hi = q[k + 7] * 256 + q[k + 8];
                    String ok = v == 0 && lo == 0 && hi == 0 ? "not run" : lo > hi ? "no range" : (lo <= v && v <= hi ? "PASS" : "FAIL");
                    m6.append(String.format("%02X   %-20s %02X   %02X    %7d %7d %7d  %s\n", mid, midName(mid), q[k + 1], q[k + 2], v, lo, hi, ok));
                    tests.put(new JSONObject().put("mid", String.format("%02X", mid)).put("name", midName(mid))
                            .put("tid", String.format("%02X", q[k + 1])).put("value", v).put("min", lo).put("max", hi).put("result", ok));
                }
            }
            res.put("mode06", tests);
        } finally {
            elm.close();
        }
        File fi = new File(dir, "info-" + stamp + ".txt"), fm = new File(dir, "mode06-" + stamp + ".txt");
        save(fi, info.toString());
        save(fm, m6.toString());
        res.put("files", new JSONArray().put(fi.getName()).put(fm.getName()));
        res.put("text", info + "\n" + m6);
        res.put("time", nice);
        return res;
    }

    private static String pyList(List<String> codes) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < codes.size(); i++) sb.append(i > 0 ? ", " : "").append('\'').append(codes.get(i)).append('\'');
        return sb.append(']').toString();
    }

    private static void save(File f, String text) throws Exception {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(text);
        }
    }
}
