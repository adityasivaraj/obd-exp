package dev.obdexp.drive;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Insets;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String ACTION_USB_PERMISSION = "dev.obdexp.drive.USB_PERMISSION";
    private static final String YT_MUSIC = "com.google.android.apps.youtube.music";
    private static final int REQ_PERMS = 1, REQ_IMPORT = 2;

    private WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean startPending, healthPending, pageReady;
    private String pendingReport;

    private final BroadcastReceiver usbPerm = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            continuePending();
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        FrameLayout root = new FrameLayout(this);
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        root.setBackgroundColor(night ? 0xFF0E1013 : 0xFFF4F5F7);
        web = new WebView(this);
        web.setBackgroundColor(night ? 0xFF0E1013 : 0xFFF4F5F7);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, ins) -> {
                Insets i = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        }

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient());      // shows the page's confirm() dialogs
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                return serve(u.getPath() == null ? "/" : u.getPath());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (ActivityNotFoundException ignored) {
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                if (pendingReport != null) {
                    js("app.openReport(" + JSONObject.quote(pendingReport) + ")");
                    pendingReport = null;
                }
            }
        });
        web.loadUrl("https://" + HOST + "/index.html");

        IntentFilter f = new IntentFilter(ACTION_USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbPerm, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(usbPerm, f);

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
        }
        handleIntent(getIntent(), true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent, false);
    }

    private void handleIntent(Intent i, boolean fresh) {
        if (i == null) return;
        String report = i.getStringExtra("report");
        if (report != null) {
            i.removeExtra("report");
            if (pageReady) js("app.openReport(" + JSONObject.quote(report) + ")");
            else pendingReport = report;
        }
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) {
            i.setAction(Intent.ACTION_MAIN);
            if (Store.prefs(this).getBoolean("autoStart", true) && !DriveService.busy()) {
                ui.postDelayed(this::beginStart, fresh ? 1200 : 300);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (startPending || healthPending) ui.postDelayed(this::continuePending, 300);
        if (pageReady) js("app.onResume && app.onResume()");
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(usbPerm);
        } catch (Exception ignored) {
        }
        web.destroy();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        goBack();
    }

    private void goBack() {
        web.evaluateJavascript("window.app ? app.back() : false", r -> {
            if (!"true".equals(r)) moveTaskToBack(true);
        });
    }

    private void js(String code) {
        ui.post(() -> web.evaluateJavascript(code, null));
    }

    private void event(String name, Object payload) {
        js("app.onNative(" + JSONObject.quote(name) + "," + JSONObject.quote(String.valueOf(payload)) + ")");
    }

    // ---------------------------------------------------------------- files for the web page
    private WebResourceResponse serve(String path) {
        try {
            Map<String, String> h = new HashMap<>();
            h.put("Cache-Control", "no-store");
            if (path.startsWith("/drives/")) {
                File f = new File(Store.dir(this), new File(Uri.decode(path.substring(8))).getName());
                if (!f.isFile()) return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", h, null);
                return new WebResourceResponse("text/csv", "utf-8", 200, "OK", h, new FileInputStream(f));
            }
            if (path.equals("/")) path = "/index.html";
            String p = path.substring(1);
            if (p.contains("..")) return null;
            String ext = p.substring(p.lastIndexOf('.') + 1).toLowerCase(Locale.US);
            String mime = ext.equals("html") ? "text/html" : ext.equals("js") ? "application/javascript" : ext.equals("css") ? "text/css"
                    : ext.equals("svg") ? "image/svg+xml" : ext.equals("png") ? "image/png" : "application/octet-stream";
            return new WebResourceResponse(mime, "utf-8", 200, "OK", h, getAssets().open(p));
        } catch (Exception e) {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, null);
        }
    }

    // ---------------------------------------------------------------- start / permissions / USB
    private UsbDevice findAdapter() {
        UsbManager um = (UsbManager) getSystemService(USB_SERVICE);
        UsbDevice best = null;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (d.getVendorId() == Ftdi.FTDI_VENDOR) return d;
            if (best == null) best = d;
        }
        return best;
    }

    private void beginStart() {
        if (DriveService.busy()) return;
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        startPending = true;
        if (!need.isEmpty()) {      // Android itself stops asking after two refusals; recording then runs without GPS
            requestPermissions(need.toArray(new String[0]), REQ_PERMS);
            return;
        }
        continuePending();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code == REQ_PERMS) continuePending();
    }

    private boolean usbPermitted(UsbDevice d) {
        UsbManager um = (UsbManager) getSystemService(USB_SERVICE);
        if (um.hasPermission(d)) return true;
        Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
        int fl = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        um.requestPermission(d, PendingIntent.getBroadcast(this, 0, i, fl));
        return false;
    }

    private long lastAsk;

    private void continuePending() {
        if (!startPending && !healthPending) return;
        UsbDevice d = findAdapter();
        if (d == null) {
            String m = "No adapter found. Plug the vLinker into the phone (USB-C OTG) and the car.";
            if (startPending) event("startFailed", m);
            if (healthPending) event("health", errJson(m));
            startPending = healthPending = false;
            return;
        }
        UsbManager um = (UsbManager) getSystemService(USB_SERVICE);
        if (!um.hasPermission(d)) {
            if (SystemClock.elapsedRealtime() - lastAsk > 1500) {   // ask once; onResume calls back here
                lastAsk = SystemClock.elapsedRealtime();
                usbPermitted(d);
            }
            return;
        }
        if (startPending) {
            startPending = false;
            Intent si = new Intent(this, DriveService.class).putExtra(UsbManager.EXTRA_DEVICE, d);
            try {
                startForegroundService(si);
                event("started", "");
                if (Store.prefs(this).getBoolean("musicOnStart", false)) ui.postDelayed(this::openMusic, 2500);
            } catch (Exception e) {
                event("startFailed", "Could not start recording: " + e.getMessage());
            }
        }
        if (healthPending) {
            healthPending = false;
            final UsbDevice dev = d;
            new Thread(() -> {
                String r;
                try {
                    r = HealthCheck.run(um, dev, Store.dir(this)).put("ok", true).toString();
                } catch (Exception e) {
                    r = errJson(e.getMessage() == null ? e.toString() : e.getMessage());
                }
                event("health", r);
            }, "health").start();
        }
    }

    private static String errJson(String m) {
        try {
            return new JSONObject().put("ok", false).put("error", m).toString();
        } catch (Exception e) {
            return "{\"ok\":false}";
        }
    }

    // ---------------------------------------------------------------- music
    private void openMusic() {
        Intent i = getPackageManager().getLaunchIntentForPackage(YT_MUSIC);
        if (i == null) i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com"));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            event("toast", "YouTube Music isn't installed.");
        }
    }

    private void mediaKey(int code) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        long t = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
    }

    // ---------------------------------------------------------------- import
    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req != REQ_IMPORT || res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        new Thread(() -> {
            int ok = 0;
            File dir = Store.dir(this);
            for (Uri u : uris) {
                String name = "imported.csv";
                try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (c != null && c.moveToFirst()) name = c.getString(0);
                } catch (Exception ignored) {
                }
                name = new File(name).getName();
                if (!name.toLowerCase(Locale.US).endsWith(".csv")) name += ".csv";
                File dst = new File(dir, name);
                for (int k = 2; dst.exists(); k++) dst = new File(dir, name.replace(".csv", "-" + k + ".csv"));
                try (InputStream in = getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(dst)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    ok++;
                } catch (Exception e) {
                    // a file with this name exists but belongs to another app: try another name
                    try (InputStream in = getContentResolver().openInputStream(u);
                         OutputStream out = new FileOutputStream(new File(dir, "imported-" + System.currentTimeMillis() + "-" + name))) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        ok++;
                    } catch (Exception ignored) {
                    }
                }
            }
            event("imported", ok);
        }).start();
    }

    // ---------------------------------------------------------------- bridge for the web page
    final class Bridge {
        @JavascriptInterface
        public String status() {
            return DriveService.statusJson();
        }

        @JavascriptInterface
        public String track(int since) {
            return DriveService.trackJson(since);
        }

        @JavascriptInterface
        public void startDrive() {
            ui.post(MainActivity.this::beginStart);
        }

        @JavascriptInterface
        public void stopDrive() {
            ui.post(() -> startService(new Intent(MainActivity.this, DriveService.class).setAction(DriveService.ACTION_STOP)));
        }

        @JavascriptInterface
        public String listDrives() {
            JSONArray a = new JSONArray();
            File[] fs = Store.dir(MainActivity.this).listFiles();
            if (fs == null) return "[]";
            List<File> list = new ArrayList<>();
            for (File f : fs) if (f.isFile() && f.getName().toLowerCase(Locale.US).endsWith(".csv")) list.add(f);
            Collections.sort(list, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
            for (File f : list) {
                try {
                    a.put(new JSONObject().put("name", f.getName()).put("size", f.length()).put("mtime", f.lastModified()));
                } catch (Exception ignored) {
                }
            }
            return a.toString();
        }

        @JavascriptInterface
        public boolean deleteDrive(String name) {
            File f = new File(Store.dir(MainActivity.this), new File(name).getName());
            return f.isFile() && f.delete();
        }

        @JavascriptInterface
        public void importDrives() {
            ui.post(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                        .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/csv", "text/comma-separated-values", "text/plain", "application/octet-stream"})
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(i, REQ_IMPORT);
                } catch (ActivityNotFoundException e) {
                    event("toast", "No file picker available.");
                }
            });
        }

        @JavascriptInterface
        public void runHealth() {
            ui.post(() -> {
                if (DriveService.busy()) {
                    event("health", errJson("A drive is being recorded. Stop it first: only one thing can use the adapter at a time."));
                    return;
                }
                healthPending = true;
                continuePending();
            });
        }

        @JavascriptInterface
        public String getSettings() {
            return Store.settings(MainActivity.this).toString();
        }

        @JavascriptInterface
        public void setSettings(String json) {
            try {
                Store.save(MainActivity.this, new JSONObject(json));
            } catch (Exception ignored) {
            }
        }

        @JavascriptInterface
        public void openMusic() {
            ui.post(MainActivity.this::openMusic);
        }

        @JavascriptInterface
        public void media(String action) {
            int code = "next".equals(action) ? KeyEvent.KEYCODE_MEDIA_NEXT
                    : "prev".equals(action) ? KeyEvent.KEYCODE_MEDIA_PREVIOUS : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            ui.post(() -> mediaKey(code));
        }

        @JavascriptInterface
        public void keepScreenOn(boolean on) {
            ui.post(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public boolean musicInstalled() {
            return getPackageManager().getLaunchIntentForPackage(YT_MUSIC) != null;
        }
    }
}
