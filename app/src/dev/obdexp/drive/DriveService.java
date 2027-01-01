package dev.obdexp.drive;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Records a drive: all supported engine values (same CSV columns as obd_logger.py) plus GPS.
 * Runs as a foreground service so it keeps going with the screen off or YouTube Music in front.
 */
public class DriveService extends Service {
    static final String ACTION_STOP = "dev.obdexp.drive.STOP";
    private static final String CHANNEL = "drive", CHANNEL_DONE = "done";
    private static final int NOTE_ID = 1, NOTE_DONE = 2;
    private static final String[] GPS_COLS = {"LAT(deg)", "LON(deg)", "GPS_ALT(m)", "GPS_SPEED(km/h)", "GPS_ACC(m)"};

    // ---- live state, read by the app screen (all access synchronized on LOCK)
    static final Object LOCK = new Object();
    private static String state = "idle", msg = "", adapter = "", volts = "", file = "", lastDrive = "";
    private static long startedAt, rows;
    private static final double[] cur = new double[256];
    private static double km, fuelG, lph = Double.NaN, ikmpl = Double.NaN, pedal = Double.NaN, idleNow, idleTotal, coastKm, density = 754;
    private static boolean coasting, climbing;
    private static int gear;
    private static long gearAt;
    private static volatile long movingAt;
    /** rpm per km/h in each gear, measured from this car's logs (Dec 2026): 1st..6th. */
    private static final double[] GEAR_RATIO = {97, 64, 44, 33.5, 26.5, 21};
    private Speaker speaker;
    private static Location fix;
    private static final List<double[]> track = new ArrayList<>();

    static boolean busy() {
        synchronized (LOCK) {
            return state.equals("connecting") || state.equals("recording") || state.equals("stopping") || state.equals("reconnecting");
        }
    }

    static String statusJson() {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            try {
                o.put("state", state).put("msg", msg).put("adapter", adapter).put("volts", volts).put("file", file)
                        .put("lastDrive", lastDrive).put("rows", rows);
                long el = startedAt > 0 ? System.currentTimeMillis() - startedAt : 0;
                o.put("elapsed", el / 1000.0).put("rate", el > 0 ? rows * 1000.0 / el : 0);
                JSONObject v = new JSONObject();
                for (Obd.Pid p : Obd.PIDS) if (!Double.isNaN(cur[p.id])) v.put(p.name, round(cur[p.id], 2));
                o.put("v", v);
                o.put("km", round(km, 3)).put("fuelL", round(fuelG / density, 4))
                        .put("kmpl", fuelG > 1 ? round(km / (fuelG / density), 2) : JSONObject.NULL)
                        .put("lph", Double.isNaN(lph) ? JSONObject.NULL : round(lph, 2))
                        .put("ikmpl", Double.isNaN(ikmpl) ? JSONObject.NULL : round(ikmpl, 1))
                        .put("pedal", Double.isNaN(pedal) ? JSONObject.NULL : round(pedal, 0))
                        .put("idleNow", round(idleNow, 0)).put("idleTotal", round(idleTotal, 0))
                        .put("coasting", coasting).put("climb", climbing).put("gear", gear > 0 ? gear : JSONObject.NULL)
                        .put("coastKm", round(coastKm, 2)).put("trackLen", track.size());
                if (fix != null) {
                    o.put("gps", new JSONObject().put("lat", fix.getLatitude()).put("lon", fix.getLongitude())
                            .put("acc", round(fix.getAccuracy(), 0))
                            .put("age", round((System.currentTimeMillis() - fix.getTime()) / 1000.0, 0)));
                }
            } catch (Exception ignored) {
            }
            return o.toString();
        }
    }

    static String trackJson(int since) {
        synchronized (LOCK) {
            JSONArray a = new JSONArray();
            for (int i = Math.max(0, since); i < track.size(); i++) {
                double[] p = track.get(i);
                JSONArray q = new JSONArray();
                for (double x : p) {
                    try {
                        q.put(Double.isNaN(x) ? 0 : x);
                    } catch (Exception ignored) {
                    }
                }
                a.put(q);
            }
            return a.toString();
        }
    }

    // ---- service
    private volatile boolean stopFlag;
    private Thread worker;
    private PowerManager.WakeLock wake;
    private LocationManager lm;
    private volatile Location newFix;
    private final LocationListener gpsListener = new LocationListener() {
        @Override
        public void onLocationChanged(Location l) {
            newFix = l;
            if (l.hasSpeed() && l.getSpeed() > 2) movingAt = System.currentTimeMillis();
            synchronized (LOCK) {
                fix = l;
            }
        }

        @Override
        public void onStatusChanged(String p, int s, Bundle b) {
        }

        @Override
        public void onProviderEnabled(String p) {
        }

        @Override
        public void onProviderDisabled(String p) {
        }
    };
    private final BroadcastReceiver detach = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            synchronized (LOCK) {      // the read loop notices and waits for the adapter to come back
                if (state.equals("recording")) msg = "Adapter disconnected";
            }
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopFlag = true;
            synchronized (LOCK) {
                if (state.equals("recording") || state.equals("connecting")) {
                    state = "stopping";
                    msg = "Saving the drive…";
                }
            }
            if (worker == null) stopSelf();
            return START_NOT_STICKY;
        }
        if (worker != null) return START_NOT_STICKY;
        UsbDevice dev = intent == null ? null : usbExtra(intent);
        channels();
        boolean loc = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        Notification n = note("Connecting to the adapter…");
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
                if (loc) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
                startForeground(NOTE_ID, n, type);
            } else {
                startForeground(NOTE_ID, n);
            }
        } catch (Exception e) {
            setState("error", "Android refused to start recording: " + e.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }
        if (dev == null) {
            setState("error", "No adapter found.");
            stopSelf();
            return START_NOT_STICKY;
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "obddrive:record");
        wake.acquire(6 * 3600 * 1000L);
        if (loc) {
            lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, gpsListener, Looper.getMainLooper());
            } catch (Exception e) {
                lm = null;
            }
        }
        IntentFilter f = new IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(detach, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(detach, f);
        synchronized (LOCK) {
            state = "connecting";
            msg = "Connecting to the adapter…";
            file = "";
            rows = 0;
            startedAt = 0;
            km = fuelG = idleNow = idleTotal = coastKm = 0;
            climbing = false;
            gear = 0;
            lph = ikmpl = pedal = Double.NaN;
            coasting = false;
            fix = null;
            track.clear();
            java.util.Arrays.fill(cur, Double.NaN);
            density = Store.density(this);
        }
        final UsbDevice d = dev;
        worker = new Thread(() -> record(d), "drive");
        worker.start();
        return START_NOT_STICKY;
    }

    @SuppressWarnings("deprecation")
    static UsbDevice usbExtra(Intent i) {
        if (Build.VERSION.SDK_INT >= 33) return i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        return i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    }

    private static void setState(String s, String m) {
        synchronized (LOCK) {
            state = s;
            msg = m;
        }
    }

    private void record(UsbDevice dev) {
        UsbManager usb = (UsbManager) getSystemService(USB_SERVICE);
        Elm elm = null;
        Writer w = null;
        File out = null;
        long n = 0;
        String end = "Stopped.";
        boolean failed = false;
        double kmEnd = 0, fuelEnd = 0;
        try {
            elm = Elm.connect(usb, dev);
            synchronized (LOCK) {
                adapter = elm.ident;
                volts = elm.volts;
                msg = "Reading what the car supports…";
            }
            Set<Integer> sup = Obd.supported(elm);
            List<Integer> pids = new ArrayList<>();
            for (Obd.Pid p : Obd.PIDS) if (sup.contains(p.id)) pids.add(p.id);
            if (pids.isEmpty()) throw new IOException("The car didn't answer. Is the ignition on?");
            int batch = 6;
            if (pids.size() > 1 && Obd.poll(elm, pids.subList(0, 2), 2).size() < 2) batch = 1;

            out = new File(Store.dir(this), "obd-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".csv");
            w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8));
            openEvents(new File(out.getParentFile(), out.getName().replace(".csv", "-events.txt")));
            StringBuilder head = new StringBuilder("timestamp,t(s)");
            for (int id : pids) head.append(',').append(Obd.BY_ID.get(id).column());
            for (String c : GPS_COLS) head.append(',').append(c);
            w.write(head.append('\n').toString());

            SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US);
            long pauseSince = 0;
            // climbing in a high gear: same rule as the report's "climb" events (analysis.js)
            long climbSince = 0, climbOffSince = 0, lastClimbSay = 0;
            List<double[]> altPts = new ArrayList<>();
            int purgeSeen = 0;
            boolean priceTried = false, fixedCity = !FuelPrice.fixedCity(this).isEmpty();
            long t0 = System.currentTimeMillis(), lastReply = t0, lastNote = 0, prevT = 0, engineOffSince = 0;
            boolean engineSeen = false;
            double appRest = 100, lphEma = Double.NaN, kmplEmaD = 0, kmplEmaF = 0;
            synchronized (LOCK) {
                startedAt = t0;
                file = out.getName();
                state = "recording";
                msg = "Recording";
            }
            while (!stopFlag) {
                List<Integer> cycle = new ArrayList<>();
                for (int id : pids) if (!Obd.SLOW.contains(id) || n % 10 == 0) cycle.add(id);
                Map<Integer, int[]> raw;
                try {
                    raw = Obd.poll(elm, cycle, batch);
                } catch (IOException e) {
                    // unplugged, or a USB splitter re-connected when a charger was plugged in: wait for it
                    long lost = System.currentTimeMillis();
                    event(t0, "USB link lost: " + e.getMessage() + " (last: " + elm.lastCmd + " -> " + elm.lastReply + ")");
                    elm.close();
                    elm = waitForAdapter(usb);
                    event(t0, elm == null ? "adapter did not come back within a minute; drive ended"
                            : String.format(Locale.US, "adapter back after %.1f s", (System.currentTimeMillis() - lost) / 1000.0));
                    if (elm == null) {
                        end = "Adapter disconnected. Drive saved.";
                        break;
                    }
                    lastReply = System.currentTimeMillis();
                    prevT = 0;
                    continue;
                }
                long now = System.currentTimeMillis();
                int pf = elm.purgeFails();
                if (pf < purgeSeen) purgeSeen = 0;          // a new connection starts counting again
                if (pf > purgeSeen) {
                    if (pf <= 30) event(t0, "buffer-clear request failed, retried; adapter still connected (" + pf + " so far)");
                    purgeSeen = pf;
                }
                if (raw.isEmpty()) {
                    if (pauseSince == 0) {
                        pauseSince = now;
                        event(t0, "no answer from the car: " + elm.lastCmd + " -> " + elm.lastReply);
                    }
                    if (now - lastReply > 12000) {
                        end = "The car stopped answering (ignition off?). Drive saved.";
                        break;
                    }
                    Elm.sleep(200);
                    continue;
                }
                if (pauseSince != 0) {
                    event(t0, String.format(Locale.US, "answers back after %.1f s", (now - pauseSince) / 1000.0));
                    pauseSince = 0;
                }
                lastReply = now;
                StringBuilder row = new StringBuilder(iso.format(new Date(now))).append(',').append(num((now - t0) / 1000.0));
                synchronized (LOCK) {
                    for (int id : pids) {
                        row.append(',');
                        int[] b = raw.get(id);
                        if (b == null) continue;
                        try {
                            double v = Obd.BY_ID.get(id).dec.f(b);
                            if (!Obd.plausible(id, v)) continue;
                            cur[id] = v;
                            row.append(num(v));
                        } catch (Exception ignored) {
                        }
                    }
                }
                Location g = newFix;
                newFix = null;
                if (!priceTried && (g != null || fixedCity) && FuelPrice.due(this, true)) {
                    priceTried = true;          // at most one try per drive
                    final double la = g != null ? g.getLatitude() : Double.NaN, lo = g != null ? g.getLongitude() : Double.NaN;
                    new Thread(() -> FuelPrice.refresh(this, la, lo), "fuel-price").start();
                }
                if (g != null) {
                    row.append(String.format(Locale.US, ",%.6f,%.6f,%s,%s,%s", g.getLatitude(), g.getLongitude(),
                            g.hasAltitude() ? num(g.getAltitude()) : "", g.hasSpeed() ? num(g.getSpeed() * 3.6) : "", num(g.getAccuracy())));
                } else {
                    row.append(",,,,,");
                }
                w.write(row.append('\n').toString());
                n++;
                if (n % 20 == 0) w.flush();

                // ---- live trip numbers (same fuel model as the analysis screen)
                double gap = prevT == 0 ? 0 : (now - prevT) / 1000.0;
                double dt = gap > 5 ? 0 : Math.min(gap, 2.0);
                prevT = now;
                synchronized (LOCK) {
                    rows = n;
                    double spd = val(0x0D, 0), rpm = val(0x0C, 0), maf = val(0x10, Double.NaN);
                    double st = val(0x06, 0), lt = val(0x07, 0), lam = val(0x44, 1), o2 = val(0x14, 0.5), app = cur[0x49];
                    if (!Double.isNaN(app)) {
                        appRest = Math.min(appRest, app);
                        pedal = Math.max(0, Math.min(100, (app - appRest) / (80 - appRest) * 100));
                    }
                    boolean rest = Double.isNaN(app) || app <= appRest + 1.5;
                    coasting = st == 0 && o2 < 0.12 && rest && rpm > 900 && spd > 5;
                    double gs = Double.isNaN(maf) || coasting || rpm < 300 ? 0 : Math.max(0, maf / 14.7 * (1 + (st + lt) / 100) / (lam > 0.5 ? lam : 1));
                    double dkm = spd * dt / 3600;
                    km += dkm;
                    fuelG += gs * dt;
                    if (coasting) coastKm += dkm;
                    double instLph = gs * 3600 / density;
                    lphEma = Double.isNaN(lphEma) ? instLph : lphEma + (instLph - lphEma) * Math.min(1, dt / 2);
                    lph = lphEma;
                    kmplEmaD = kmplEmaD * Math.max(0, 1 - dt / 4) + dkm;
                    kmplEmaF = kmplEmaF * Math.max(0, 1 - dt / 4) + gs * dt / density;
                    ikmpl = spd > 3 ? (kmplEmaF > 1e-6 ? Math.min(99, kmplEmaD / kmplEmaF) : 99) : Double.NaN;
                    if (g != null && g.hasAltitude() && g.getAccuracy() < 15) altPts.add(new double[]{km, g.getAltitude()});
                    while (altPts.size() > 2 && altPts.get(1)[0] < km - 0.3) altPts.remove(0);
                    double grade = Double.NaN;
                    if (!altPts.isEmpty() && altPts.get(altPts.size() - 1)[0] > km - 0.05) {
                        double[] last = altPts.get(altPts.size() - 1);
                        for (double[] pt : altPts) if (pt[0] <= last[0] - 0.15) grade = (last[1] - pt[1]) / ((last[0] - pt[0]) * 1000);
                    }
                    double absLoad = val(0x43, 0), ect = val(0x05, 0);
                    // A real slope (GPS height: 4 %+ over the last 150 m) with the engine working at low revs.
                    // Without GPS height there's no hint: load and revs alone can't tell a climb from flat road.
                    boolean climb = !Double.isNaN(grade) && grade >= 0.04 && ect >= 60 && spd >= 10 && spd <= 80 && rpm < 1700 && absLoad >= 30;
                    if (climb) {
                        if (climbSince == 0) climbSince = now;
                        climbOffSince = 0;
                    } else if (climbSince != 0) {
                        if (climbOffSince == 0) climbOffSince = now;
                        if (now - climbOffSince > 1500) {
                            climbSince = 0;
                            climbing = false;
                        }
                    }
                    if (climb && !climbing && now - climbSince >= 4000) {
                        climbing = true;
                        event(t0, String.format(Locale.US, "climbing in a high gear: %.0f%% slope, %.0f km/h, %.0f rpm, load %.0f%%", grade * 100, spd, rpm, absLoad));
                        if (now - lastClimbSay > 120000 && Store.prefs(this).getBoolean("slopeHint", true)) {
                            lastClimbSay = now;
                            if (speaker == null) speaker = new Speaker(this);
                            speaker.say("Climbing in a high gear. Move the lever to S.");
                        }
                    }
                    int g0 = 0;
                    if (spd >= 6 && rpm >= 700) {
                        double ratio = rpm / spd, best = 9;
                        for (int k = 0; k < GEAR_RATIO.length; k++) {
                            double e = Math.abs(ratio / GEAR_RATIO[k] - 1);
                            if (e < best) { best = e; g0 = k + 1; }
                        }
                        if (best > 0.09) g0 = 0;        // changing gear, clutch slipping or coasting
                    }
                    if (g0 > 0) {
                        gear = g0;
                        gearAt = now;
                    } else if (spd < 3 || now - gearAt > 1500) gear = 0;
                    if (spd < 1) {
                        idleNow += dt;
                        idleTotal += dt;
                    } else idleNow = 0;
                    if (g != null && g.getAccuracy() < 50)
                        track.add(new double[]{g.getLatitude(), g.getLongitude(), Double.isNaN(ikmpl) ? -1 : ikmpl});
                    kmEnd = km;
                    fuelEnd = fuelG / density;
                    if (rpm > 400) {
                        engineSeen = true;
                        engineOffSince = 0;
                    } else if (engineSeen && spd < 1) {
                        if (engineOffSince == 0) engineOffSince = now;
                        else if (now - engineOffSince > 20000) {
                            end = "Engine switched off. Drive saved.";
                            break;
                        }
                    }
                }
                if (now - lastNote > 5000) {
                    lastNote = now;
                    String t = String.format(Locale.US, "%.1f km · %s · %d min", kmEnd,
                            fuelEnd > 0.001 ? String.format(Locale.US, "%.1f km/L trip average", kmEnd / fuelEnd) : "–", (now - t0) / 60000);
                    ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTE_ID, note(t));
                }
            }
            if (stopFlag && end.equals("Stopped.")) end = "Drive saved.";
        } catch (Exception e) {
            if (n > 0) end = "Adapter disconnected. Drive saved.";
            else {
                failed = true;
                end = e.getMessage() == null ? e.toString() : e.getMessage();
            }
        } finally {
            if (w != null) try {
                w.close();
                closeEvents();
            } catch (IOException ignored) {
            }
            if (elm != null) elm.close();
            if (out != null && n == 0) out.delete();
            if (lm != null) lm.removeUpdates(gpsListener);
            try {
                unregisterReceiver(detach);
            } catch (Exception ignored) {
            }
            if (wake != null && wake.isHeld()) wake.release();
            synchronized (LOCK) {
                if (n > 0 && out != null) lastDrive = out.getName();
                state = failed ? "error" : "idle";
                msg = end;
                startedAt = 0;
            }
            if (n > 0 && out != null) doneNote(out.getName(), kmEnd, fuelEnd, end);
            stopForeground(STOP_FOREGROUND_REMOVE);
            worker = null;
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        if (speaker != null) speaker.shutdown();
        speaker = null;
        super.onDestroy();
    }

    // ---------------------------------------------------------------- event log next to each drive
    // obd-<time>-events.txt: adapter pauses, what it answered, USB drop-outs and reconnects
    private BufferedWriter events;

    private void openEvents(File f) {
        try {
            events = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8));
        } catch (IOException e) {
            events = null;
        }
    }

    private void event(long t0, String text) {
        if (events == null) return;
        try {
            events.write(String.format(Locale.US, "%s  t=%.1f s  %s%n",
                    new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()), (System.currentTimeMillis() - t0) / 1000.0, text));
            events.flush();
        } catch (IOException ignored) {
        }
    }

    private void closeEvents() {
        try {
            if (events != null) events.close();
        } catch (IOException ignored) {
        }
        events = null;
    }

    private Elm waitForAdapter(UsbManager usb) {
        setState("reconnecting", "Adapter disconnected. Reconnecting… the trip carries on while you drive.");
        long start = System.currentTimeMillis();
        boolean asked = false;
        Elm.sleep(400);
        while (!stopFlag) {
            long now = System.currentTimeMillis();
            // give up only after a minute without the adapter and two minutes standing still (GPS)
            if (now - start > 60000 && now - movingAt > 120000) break;
            for (UsbDevice d : usb.getDeviceList().values()) {
                if (!usb.hasPermission(d)) {
                    if (!asked && d.getVendorId() == 0x0403) {         // FTDI chip: the vLinker came back as a new device
                        asked = true;
                        try {
                            usb.requestPermission(d, PendingIntent.getBroadcast(this, 7,
                                    new Intent("dev.obdexp.drive.USB_PERMISSION").setPackage(getPackageName()), PendingIntent.FLAG_MUTABLE));
                        } catch (Exception ignored) {
                        }
                    }
                    continue;
                }
                try {
                    Elm e = Elm.connect(usb, d);
                    setState("recording", "Recording (reconnected)");
                    return e;
                } catch (Exception ignored) {
                }
            }
            Elm.sleep(now - start < 10000 ? 300 : 1000);
        }
        return null;
    }

    private static double val(int id, double dflt) {
        return Double.isNaN(cur[id]) ? dflt : cur[id];
    }

    static String num(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "";
        return BigDecimal.valueOf(Math.round(v * 1000), 3).stripTrailingZeros().toPlainString();
    }

    private static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }

    // ---- notifications
    private void channels() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Recording a drive", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_DONE, "Drive finished", NotificationManager.IMPORTANCE_DEFAULT));
    }

    private Notification note(String text) {
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, DriveService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat).setContentTitle("Recording drive").setContentText(text)
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(pi)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stat), "Stop and save", stop).build())
                .build();
    }

    private void doneNote(String name, double kmD, double litres, String why) {
        Intent open = new Intent(this, MainActivity.class).putExtra("report", name).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String t = String.format(Locale.US, "%.1f km%s. Tap for the full analysis.", kmD,
                litres > 0.001 ? String.format(Locale.US, " at %.1f km/L", kmD / litres) : "");
        Notification n = new Notification.Builder(this, CHANNEL_DONE).setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(why).setContentText(t).setAutoCancel(true).setContentIntent(pi).build();
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTE_DONE, n);
    }
}
