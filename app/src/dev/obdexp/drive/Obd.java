package dev.obdexp.drive;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Mode-01 PID table and readers, the same as in obd_logger.py (so CSV columns match). */
final class Obd {
    interface Dec {
        double f(int[] d);
    }

    static final class Pid {
        final int id, len;
        final String name, unit;
        final Dec dec;

        Pid(int id, String name, String unit, int len, Dec dec) {
            this.id = id;
            this.name = name;
            this.unit = unit;
            this.len = len;
            this.dec = dec;
        }

        String column() {
            return name + "(" + unit + ")";
        }
    }

    private static int u16(int[] d) {
        return d[0] * 256 + d[1];
    }

    static final Pid[] PIDS = {
            new Pid(0x04, "LOAD", "%", 1, d -> d[0] * 100 / 255.0),
            new Pid(0x05, "ECT", "C", 1, d -> d[0] - 40),
            new Pid(0x06, "STFT1", "%", 1, d -> (d[0] - 128) * 100 / 128.0),
            new Pid(0x07, "LTFT1", "%", 1, d -> (d[0] - 128) * 100 / 128.0),
            new Pid(0x0B, "MAP", "kPa", 1, d -> d[0]),
            new Pid(0x0C, "RPM", "rpm", 2, d -> u16(d) / 4.0),
            new Pid(0x0D, "SPEED", "km/h", 1, d -> d[0]),
            new Pid(0x0E, "SPARKADV", "deg", 1, d -> d[0] / 2.0 - 64),
            new Pid(0x0F, "IAT", "C", 1, d -> d[0] - 40),
            new Pid(0x10, "MAF", "g/s", 2, d -> u16(d) / 100.0),
            new Pid(0x11, "TP", "%", 1, d -> d[0] * 100 / 255.0),
            new Pid(0x14, "O2S11", "V", 2, d -> d[0] / 200.0),
            new Pid(0x15, "O2S12", "V", 2, d -> d[0] / 200.0),
            new Pid(0x1F, "RUNTIME", "s", 2, Obd::u16),
            new Pid(0x21, "DIST_MIL", "km", 2, Obd::u16),
            new Pid(0x2C, "EGR_CMD", "%", 1, d -> d[0] * 100 / 255.0),
            new Pid(0x2E, "EVAP_PURGE", "%", 1, d -> d[0] * 100 / 255.0),
            new Pid(0x2F, "FUEL_LEVEL", "%", 1, d -> d[0] * 100 / 255.0),
            new Pid(0x30, "WARMUPS", "", 1, d -> d[0]),
            new Pid(0x31, "DIST_CLR", "km", 2, Obd::u16),
            new Pid(0x33, "BARO", "kPa", 1, d -> d[0]),
            new Pid(0x3C, "CAT_TEMP11", "C", 2, d -> u16(d) / 10.0 - 40),
            new Pid(0x42, "MODULE_V", "V", 2, d -> u16(d) / 1000.0),
            new Pid(0x43, "ABS_LOAD", "%", 2, d -> u16(d) * 100 / 255.0),
            new Pid(0x44, "LAMBDA_CMD", "", 2, d -> u16(d) * 2 / 65536.0),
            new Pid(0x45, "TP_REL", "%", 1, d -> d[0] * 100 / 255.0),
            new Pid(0x46, "AMBIENT", "C", 1, d -> d[0] - 40),
            new Pid(0x47, "TP_B", "%", 1, d -> d[0] * 100 / 255.0),
            new Pid(0x49, "APP_D", "%", 1, d -> d[0] * 100 / 255.0),
            new Pid(0x4A, "APP_E", "%", 1, d -> d[0] * 100 / 255.0),
            new Pid(0x4C, "TAC_CMD", "%", 1, d -> d[0] * 100 / 255.0),
            new Pid(0x5C, "OIL_TEMP", "C", 1, d -> d[0] - 40),
    };
    static final Map<Integer, Pid> BY_ID = new HashMap<>();
    /** Slow-changing values: read every 10th cycle so the fast ones update more often. */
    static final Set<Integer> SLOW = new HashSet<>(Arrays.asList(0x1F, 0x21, 0x30, 0x31, 0x33, 0x2F, 0x46, 0x42, 0x2E, 0x2C, 0x3C, 0x5C));
    static final Map<Integer, Integer> EXTRA_LEN = new HashMap<>();

    static {
        for (Pid p : PIDS) BY_ID.put(p.id, p);
        EXTRA_LEN.put(0x01, 4);
        EXTRA_LEN.put(0x03, 2);
        EXTRA_LEN.put(0x13, 1);
        EXTRA_LEN.put(0x1C, 1);
        EXTRA_LEN.put(0x41, 4);
    }

    static Set<Integer> supported(Elm elm) throws IOException {
        elm.setEcu("7E0");
        Set<Integer> sup = new HashSet<>();
        for (int base = 0; base <= 0xC0; base += 0x20) {
            int[] p = elm.first(String.format("01%02X", base), 5000);
            if (p == null || p[0] != 0x41 || p.length < 6) break;
            long bits = ((long) p[2] << 24) | (p[3] << 16) | (p[4] << 8) | p[5];
            for (int i = 0; i < 32; i++) if ((bits & (1L << (31 - i))) != 0) sup.add(base + i + 1);
            if ((bits & 1) == 0) break;
        }
        return sup;
    }

    /** False for values no road car can produce: a garbled reply rather than a reading. */
    static boolean plausible(int id, double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return false;
        switch (id) {
            case 0x10: return v >= 0 && v <= 250;        // MAF g/s (this 1.5 L engine peaks under 100)
            case 0x0C: return v >= 0 && v <= 9000;       // RPM
            case 0x0D: return v >= 0 && v <= 220;        // speed km/h
            case 0x05: case 0x0F: case 0x46: return v >= -40 && v <= 150;   // coolant, intake, ambient C
            default: return true;
        }
    }

    /** Read several PIDs per request (CAN allows up to 6). */
    static Map<Integer, int[]> poll(Elm elm, List<Integer> pids, int batch) throws IOException {
        Map<Integer, int[]> vals = new LinkedHashMap<>();
        for (int i = 0; i < pids.size(); i += batch) {
            StringBuilder req = new StringBuilder("01");
            for (int x : pids.subList(i, Math.min(pids.size(), i + batch))) req.append(String.format("%02X", x));
            int[] p = elm.first(req.toString(), 5000);
            if (p == null || p.length == 0 || p[0] != 0x41) continue;
            List<Integer> asked = pids.subList(i, Math.min(pids.size(), i + batch));
            Map<Integer, int[]> got = new LinkedHashMap<>();
            int j = 1;
            boolean ok = true;
            while (j < p.length) {
                int pid = p[j];
                Integer n = BY_ID.containsKey(pid) ? Integer.valueOf(BY_ID.get(pid).len) : EXTRA_LEN.get(pid);
                if (n == null || !asked.contains(pid) || got.containsKey(pid) || j + 1 + n > p.length) {
                    ok = false;         // garbled reply: keep none of it rather than misread values
                    break;
                }
                got.put(pid, Arrays.copyOfRange(p, j + 1, j + 1 + n));
                j += 1 + n;
            }
            if (ok) vals.putAll(got);
        }
        return vals;
    }

    static String dtcText(int b1, int b2) {
        return "PCBU".charAt(b1 >> 6) + String.format("%d%X%02X", (b1 >> 4) & 3, b1 & 0xF, b2);
    }

    /** Fault codes for service 03 / 07 / 0A, or null when the car doesn't answer. */
    static List<String> dtcs(Elm elm, int svc) throws IOException {
        int[] p = elm.first(String.format("%02X", svc), 2000);
        if (p == null || p[0] != svc + 0x40) return null;
        int start = p.length % 2 == 0 ? 2 : 1;      // CAN replies carry a count byte
        List<String> codes = new ArrayList<>();
        for (int i = start; i + 1 < p.length; i += 2)
            if (p[i] != 0 || p[i + 1] != 0) codes.add(dtcText(p[i], p[i + 1]));
        return codes;
    }
}
