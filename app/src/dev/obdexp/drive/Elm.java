package dev.obdexp.drive;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * ELM327 adapter protocol, ported from obd_logger.py. SAFETY: only read services
 * (01, 03, 06, 07, 09, 0A, 22) and adapter AT commands are ever sent.
 */
final class Elm {
    static final Set<Integer> ALLOWED = new HashSet<>(Arrays.asList(0x01, 0x03, 0x06, 0x07, 0x09, 0x0A, 0x22));
    private static final Pattern FRAME = Pattern.compile("[0-9A-F]{3}[0-9A-F]+");
    private static final Pattern NL = Pattern.compile("[\\r\\n]+");

    private final Ftdi link;
    private String header;
    String ident = "", volts = "";

    private Elm(Ftdi link) {
        this.link = link;
    }

    /** Open the adapter and find its baud rate, as connect_usb() does. */
    static Elm connect(UsbManager mgr, UsbDevice dev) throws IOException {
        Ftdi link = new Ftdi(mgr, dev);
        for (int baud : new int[]{115200, 38400, 500000, 2000000}) {
            link.setBaud(baud);
            Elm elm = new Elm(link);
            elm.init();
            if (elm.ident.toUpperCase().contains("ELM") || elm.volts.toUpperCase().contains("V")) return elm;
        }
        link.close();
        throw new IOException("No ELM327 reply over USB. Is the adapter plugged into the car?");
    }

    int purgeFails() {
        return link.purgeFails;
    }

    String adapterName() {
        return link.name;
    }

    void close() {
        link.close();
    }

    /** Send one line and wait for the '>' prompt. */
    /** The last command and what the adapter answered, for the drive's event log. */
    volatile String lastCmd = "", lastReply = "";

    String raw(String cmd, int timeoutMs) throws IOException {
        lastCmd = cmd;
        lastReply = "(no reply)";
        link.purge();
        link.write((cmd + "\r").getBytes(StandardCharsets.US_ASCII));
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[512];
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            int n = link.read(buf, 50);
            if (n > 0) {
                sb.append(new String(buf, 0, n, StandardCharsets.US_ASCII));
                if (sb.indexOf(">") >= 0) break;
            }
        }
        String r = sb.toString().replace(">", "");
        lastReply = r.trim().isEmpty() ? "(no reply in " + timeoutMs + " ms)" : r.trim().replaceAll("\\s+", " ");
        return r;
    }

    List<String> lines(String cmd, int timeoutMs) throws IOException {
        List<String> out = new ArrayList<>();
        String echo = cmd.toUpperCase().replace(" ", "");
        for (String ln : NL.split(raw(cmd, timeoutMs))) {
            ln = ln.trim().replace(" ", "").toUpperCase();
            if (!ln.isEmpty() && !ln.equals(echo)) out.add(ln);
        }
        return out;
    }

    private void init() throws IOException {
        raw("ATZ", 3000);
        sleep(500);
        for (String c : new String[]{"ATE0", "ATL0", "ATS0", "ATH1", "ATCAF1", "ATAT1", "ATSP6"}) raw(c, 5000);
        raw("0100", 10000);
        ident = String.join(" ", lines("ATI", 5000));
        volts = String.join(" ", lines("ATRV", 5000));
    }

    /** Address requests to one module (7E0 engine, 7E1 gearbox) and only listen to it. */
    void setEcu(String tx) throws IOException {
        tx = tx.toUpperCase();
        if (tx.equals(header)) return;
        String rx = String.format("%03X", Integer.parseInt(tx, 16) + 8);
        raw("ATSH" + tx, 5000);
        raw("ATCRA" + rx, 5000);
        header = tx;
    }

    /** Send a diagnostic request; returns sender -> payload (unsigned bytes), ISO-TP frames joined. */
    Map<String, int[]> request(String hex, int timeoutMs) throws IOException {
        int svc = Integer.parseInt(hex.substring(0, 2), 16);
        if (!ALLOWED.contains(svc)) throw new IOException("refusing to send service " + hex.substring(0, 2) + ": not read-only");
        Map<String, List<int[]>> frames = new LinkedHashMap<>();
        for (String ln : lines(hex, timeoutMs)) {
            if (ln.length() < 5 || !FRAME.matcher(ln).matches()) continue;
            String data = ln.substring(3);
            if (data.length() % 2 != 0) data = data.substring(0, data.length() - 1);
            int[] b = new int[data.length() / 2];
            for (int i = 0; i < b.length; i++) b[i] = Integer.parseInt(data.substring(2 * i, 2 * i + 2), 16);
            List<int[]> l = frames.get(ln.substring(0, 3));
            if (l == null) frames.put(ln.substring(0, 3), l = new ArrayList<>());
            l.add(b);
        }
        Map<String, int[]> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<int[]>> e : frames.entrySet()) {
            int[] p = joinIsoTp(e.getValue());
            if (p.length > 0) out.put(e.getKey(), p);
        }
        return out;
    }

    int[] first(String hex, int timeoutMs) throws IOException {
        Map<String, int[]> r = request(hex, timeoutMs);
        return r.isEmpty() ? null : r.values().iterator().next();
    }

    private static int[] joinIsoTp(List<int[]> frames) {
        if (frames.isEmpty() || frames.get(0).length == 0) return new int[0];
        int[] f0 = frames.get(0);
        int pci = f0[0] >> 4;
        if (pci == 0) {
            int n = Math.min(f0[0] & 0x0F, f0.length - 1);
            return Arrays.copyOfRange(f0, 1, 1 + n);
        }
        if (pci == 1 && f0.length >= 2) {
            int n = ((f0[0] & 0x0F) << 8) | f0[1];
            List<int[]> rest = new ArrayList<>(frames.subList(1, frames.size()));
            if (rest.size() <= 15) rest.sort((a, b) -> (a.length > 0 ? a[0] & 0x0F : 0) - (b.length > 0 ? b[0] & 0x0F : 0));
            int[] data = new int[Math.max(n, 0) + 8 * frames.size()];
            int len = 0, seq = 1;
            for (int i = 2; i < f0.length; i++) data[len++] = f0[i];
            for (int[] f : rest) {
                // a missing or repeated frame would shift every later byte into the wrong value
                if (f.length == 0 || f[0] >> 4 != 2 || (f[0] & 0x0F) != (seq & 0x0F)) return new int[0];
                seq++;
                for (int i = 1; i < f.length && len < data.length; i++) data[len++] = f[i];
            }
            if (len < n) return new int[0];     // incomplete reply
            return Arrays.copyOf(data, n);
        }
        return new int[0];
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
