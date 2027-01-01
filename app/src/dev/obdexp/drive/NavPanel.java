package dev.obdexp.drive;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.TextUtils;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;

/**
 * Car mode over Google Maps: a floating mic that listens in place, and a panel along the bottom with the music
 * controls, Maps' ETA, and Expand (back to the full dashboard) / Minimize (only the mic stays). Drawn as the
 * app's own windows over Maps ("Display over other apps"), so the buttons always work.
 */
final class NavPanel {
    private static NavPanel inst;

    static NavPanel get(Context c) {
        if (inst == null) inst = new NavPanel(c.getApplicationContext());
        return inst;
    }

    /** Overlay permission given, so the panel can be used. */
    static boolean possible(Context c) {
        return Settings.canDrawOverlays(c);
    }

    private final Context ctx;
    private final WindowManager wm;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final float dp;
    private boolean armed, launchedOutside, minimized, landscape;
    private LinearLayout panel, bubble;
    private TextView labelView;
    private WindowManager.LayoutParams labelLp;
    private boolean labelShown, navNow;
    private WindowManager.LayoutParams panelLp, bubbleLp;
    private ImageView art, playIcon, micIcon;
    private View restore;
    private TextView title, artist, eta, label;
    private String artKey = "";
    private SpeechRecognizer rec;
    private boolean listening;
    private android.app.Activity voiceAct;

    private NavPanel(Context c) {
        ctx = c;
        wm = c.getSystemService(WindowManager.class);
        dp = c.getResources().getDisplayMetrics().density;
    }

    // ---------------------------------------------------------------- when it shows
    /** Car mode is on and Drive Assist went to the background: show over Maps while navigating. */
    void arm() {
        if (!possible(ctx)) return;
        armed = true;
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    /** Drive Assist is in front again, or car mode ended. */
    void disarm() {
        armed = false;
        launchedOutside = false;
        ui.removeCallbacks(tick);
        stopListening();
        removeViews();
    }

    /** Drive Assist itself opened Maps or YouTube Music from car mode. */
    void openedOutside() {
        launchedOutside = true;
    }

    boolean isArmed() {
        return armed;
    }

    static boolean navigating(Context c) {
        try {
            return new JSONObject(MediaListener.navInfo(c)).optBoolean("active");
        } catch (Exception e) {
            return false;
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!armed) return;
            navNow = navigating(ctx);
            boolean show = launchedOutside || navNow;
            if (show && bubble == null) addViews();
            else if (!show && bubble != null && !listening) removeViews();
            if (bubble != null) {
                syncPanel();
                clampBubble();      // also after the screen rotates
                refresh();
            }
            ui.postDelayed(this, 1000);
        }
    };

    // ---------------------------------------------------------------- views
    private int px(float v) {
        return Math.round(v * dp);
    }

    private boolean night() {
        return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private int cCard() { return night() ? 0xF2171A1F : 0xF7FFFFFF; }
    private int cText() { return night() ? 0xFFE9ECF1 : 0xFF14171C; }
    private int cMuted() { return night() ? 0xFF9AA3AF : 0xFF5D6673; }
    private int cSoft() { return night() ? 0xFF1F232A : 0xFFEEF0F3; }
    private int cAccent() { return night() ? 0xFF6EA8FE : 0xFF2563EB; }
    private int cAccentInk() { return night() ? 0xFF0B1220 : 0xFFFFFFFF; }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusDp * dp);
        return g;
    }

    private ImageView icon(int res, int sizeDp, int padDp, int bg, int tint, Runnable click) {
        ImageView v = new ImageView(ctx);
        v.setImageResource(res);
        v.setImageTintList(ColorStateList.valueOf(tint));
        v.setPadding(px(padDp), px(padDp), px(padDp), px(padDp));
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(bg);
        v.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(sizeDp), px(sizeDp));
        lp.setMarginStart(px(6));
        v.setLayoutParams(lp);
        if (click != null) v.setOnClickListener(x -> click.run());
        return v;
    }

    private TextView pillButton(int res, String text, Runnable click) {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTextColor(cText());
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(px(12), 0, px(14), 0);
        b.setMinHeight(px(44));
        b.setBackground(round(cSoft(), 22));
        android.graphics.drawable.Drawable d = ctx.getDrawable(res);
        if (d != null) {
            d = d.mutate();
            d.setTint(cText());
            d.setBounds(0, 0, px(20), px(20));
            b.setCompoundDrawables(d, null, null, null);
            b.setCompoundDrawablePadding(px(6));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(44));
        lp.setMarginStart(px(8));
        b.setLayoutParams(lp);
        b.setOnClickListener(x -> click.run());
        return b;
    }

    private WindowManager.LayoutParams overlayParams(int w, int h) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);
        return lp;
    }

    private void addViews() {
        landscape = ctx.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        minimized = landscape || Store.prefs(ctx).getBoolean("panelMinimized", false);
        navNow = navigating(ctx);
        buildPanel();
        buildBubble();
        buildLabel();
        try {
            wm.addView(bubble, bubbleLp);
        } catch (Exception e) {      // permission withdrawn
            panel = null;
            bubble = null;
            armed = false;
            return;
        }
        syncPanel();
        clampBubble();
        artKey = "";
        refresh();
    }

    private void removeViews() {
        for (View v : new View[]{panel, bubble, labelView}) {
            if (v != null && v.isAttachedToWindow()) {
                try {
                    wm.removeView(v);
                } catch (Exception ignored) {
                }
            }
        }
        panel = null;
        bubble = null;
        labelView = null;
        labelShown = false;
    }

    /** The music panel is attached only while Maps navigates and it isn't minimized. */
    private void syncPanel() {
        if (panel == null || bubble == null) return;
        boolean want = navNow && !minimized;
        try {
            if (want && !panel.isAttachedToWindow()) wm.addView(panel, panelLp);
            if (!want && panel.isAttachedToWindow()) wm.removeView(panel);
        } catch (Exception ignored) {
        }
        restore.setVisibility(navNow && minimized ? View.VISIBLE : View.GONE);
    }

    private int[] screen() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.graphics.Rect b = wm.getCurrentWindowMetrics().getBounds();
            return new int[]{b.width(), b.height()};
        }
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        return new int[]{m.widthPixels, m.heightPixels};
    }

    /** Keep the whole mic (and the button under it) on screen. */
    private void clampBubble() {
        if (bubble == null) return;
        int[] s = screen();
        int w = px(BUBBLE_W), h = bubble.getHeight() > 0 ? bubble.getHeight() : px(124);
        int x = Math.max(0, Math.min(s[0] - w, bubbleLp.x)), y = Math.max(px(28), Math.min(s[1] - h - px(12), bubbleLp.y));
        if (x != bubbleLp.x || y != bubbleLp.y) {
            bubbleLp.x = x;
            bubbleLp.y = y;
            try { wm.updateViewLayout(bubble, bubbleLp); } catch (Exception ignored) { }
        }
    }

    private static final int BUBBLE_W = 76;

    private void buildPanel() {
        panel = new LinearLayout(ctx);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(px(10), px(8), px(8), px(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cCard());
        float r = 22 * dp;
        bg.setCornerRadii(landscape ? new float[]{r, r, r, r, 0, 0, 0, 0} : new float[]{r, r, r, r, 0, 0, 0, 0});
        panel.setBackground(bg);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        art = new ImageView(ctx);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackground(round(0xFFFF0033, 10));
        art.setClipToOutline(true);
        art.setLayoutParams(new LinearLayout.LayoutParams(px(44), px(44)));
        row.addView(art);
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(px(10), 0, px(2), 0);
        title = new TextView(ctx);
        title.setTextColor(cText());
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        artist = new TextView(ctx);
        artist.setTextColor(cMuted());
        artist.setTextSize(12);
        artist.setSingleLine();
        artist.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(title);
        col.addView(artist);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        eta = new TextView(ctx);
        eta.setTextColor(cAccent());
        eta.setTextSize(12);
        eta.setTypeface(Typeface.DEFAULT_BOLD);
        eta.setSingleLine();
        eta.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(eta);
        row.addView(icon(R.drawable.ic_prev, 42, 11, cSoft(), cText(), () -> media("prev")));
        playIcon = icon(R.drawable.ic_play, 48, 12, cText(), night() ? 0xFF0E1013 : 0xFFFFFFFF, () -> media("toggle"));
        row.addView(playIcon);
        row.addView(icon(R.drawable.ic_next, 42, 11, cSoft(), cText(), () -> media("next")));
        ImageView ex = icon(R.drawable.ic_expand, 40, 10, cSoft(), cText(), this::expand);
        ex.setContentDescription("Back to the full dashboard");
        row.addView(ex);
        ImageView mn = icon(R.drawable.ic_down, 40, 10, cSoft(), cText(), () -> setMinimized(true));
        mn.setContentDescription("Hide the music panel");
        row.addView(mn);
        panel.addView(row);

        DisplayMetrics m = ctx.getResources().getDisplayMetrics();
        int w = landscape ? Math.min(m.widthPixels, px(480)) : ViewGroup.LayoutParams.MATCH_PARENT;
        panelLp = overlayParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        panelLp.gravity = Gravity.BOTTOM | Gravity.END;
    }

    private void buildBubble() {
        bubble = new LinearLayout(ctx);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout micWrap = new FrameLayout(ctx);
        micIcon = new ImageView(ctx);
        micIcon.setImageResource(R.drawable.ic_mic);
        micIcon.setPadding(px(16), px(16), px(16), px(16));
        micIcon.setElevation(px(6));
        styleMic(false);
        micWrap.addView(micIcon, new FrameLayout.LayoutParams(px(64), px(64)));
        micWrap.setPadding(px(4), px(4), px(4), px(8));
        bubble.addView(micWrap);
        ImageView up = icon(R.drawable.ic_up, 40, 8, cCard(), cText(), () -> setMinimized(false));
        ((LinearLayout.LayoutParams) up.getLayoutParams()).setMarginStart(0);
        up.setContentDescription("Show the music panel");
        restore = up;
        restore.setVisibility(minimized ? View.VISIBLE : View.GONE);
        bubble.addView(up);

        SharedPreferences p = Store.prefs(ctx);
        int[] s = screen();
        bubbleLp = overlayParams(px(BUBBLE_W), ViewGroup.LayoutParams.WRAP_CONTENT);
        bubbleLp.gravity = Gravity.TOP | Gravity.START;
        bubbleLp.x = p.getInt("micX", px(8));
        bubbleLp.y = p.getInt("micY", (int) (s[1] * 0.42f));
        micIcon.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy;
            int ox, oy;
            boolean drag;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX(); sy = e.getRawY(); ox = bubbleLp.x; oy = bubbleLp.y; drag = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!drag && Math.hypot(e.getRawX() - sx, e.getRawY() - sy) > px(10)) drag = true;
                        if (drag && bubble != null) {
                            bubbleLp.x = ox + Math.round(e.getRawX() - sx);
                            bubbleLp.y = oy + Math.round(e.getRawY() - sy);
                            try { wm.updateViewLayout(bubble, bubbleLp); } catch (Exception ignored) { }
                            clampBubble();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (drag) Store.prefs(ctx).edit().putInt("micX", bubbleLp.x).putInt("micY", bubbleLp.y).apply();
                        else toggleListening();
                        return true;
                    default:
                        return true;
                }
            }
        });
    }

    private void styleMic(boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(on ? 0xFFE5484D : cAccent());
        g.setStroke(px(3), on ? 0x66E5484D : 0x33FFFFFF);
        micIcon.setBackground(g);
        micIcon.setImageTintList(ColorStateList.valueOf(on ? Color.WHITE : cAccentInk()));
        micIcon.setContentDescription(on ? "Listening" : "Voice command");
    }

    private void setMinimized(boolean m) {
        if (panel == null || bubble == null) return;
        minimized = m;
        if (!landscape) Store.prefs(ctx).edit().putBoolean("panelMinimized", m).apply();
        syncPanel();
        ui.postDelayed(this::clampBubble, 60);     // the bubble got taller or shorter
        refresh();
    }

    private void buildLabel() {
        labelView = new TextView(ctx);
        labelView.setTextColor(cText());
        labelView.setTextSize(14);
        labelView.setMaxWidth(px(300));
        labelView.setMaxLines(3);
        labelView.setPadding(px(14), px(8), px(14), px(8));
        labelView.setBackground(round(cCard(), 14));
        labelView.setElevation(px(4));
        labelLp = overlayParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        labelLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        labelLp.y = px(84);       // just above the music panel
        label = labelView;
    }

    private void expand() {
        Intent i = new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            ctx.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(ctx, "Open Drive Assist from the home screen", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------- music and ETA
    private void media(String a) {
        if (!MediaListener.control(ctx, a, 0)) {
            AudioManager am = ctx.getSystemService(AudioManager.class);
            int code = "next".equals(a) ? KeyEvent.KEYCODE_MEDIA_NEXT : "prev".equals(a) ? KeyEvent.KEYCODE_MEDIA_PREVIOUS : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            long t = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
        }
        if ("toggle".equals(a) && playIcon != null) {      // show the new state at once
            boolean was = MediaListener.isPlaying(ctx);
            playIcon.setImageResource(was ? R.drawable.ic_play : R.drawable.ic_pause);
        }
        ui.postDelayed(this::refresh, 500);
    }

    private void refresh() {
        if (panel == null) return;
        try {
            JSONObject np = new JSONObject(MediaListener.nowPlaying(ctx));
            String t = np.optString("title");
            title.setText(t.isEmpty() ? "YouTube Music" : t);
            String sub = TextUtils.join(" · ", nonEmpty(np.optString("artist"), np.optString("album")));
            artist.setText(t.isEmpty() ? (np.optBoolean("access") ? "Nothing playing" : "Allow notification access in Drive Assist") : sub);
            playIcon.setImageResource(np.optBoolean("playing") ? R.drawable.ic_pause : R.drawable.ic_play);
            String key = np.optString("artId");
            if (!key.equals(artKey)) {
                artKey = key;
                Bitmap b = null;
                String data = key.isEmpty() ? "" : MediaListener.art();
                int comma = data.indexOf(',');
                if (comma > 0) {
                    byte[] raw = Base64.decode(data.substring(comma + 1), Base64.DEFAULT);
                    b = BitmapFactory.decodeByteArray(raw, 0, raw.length);
                }
                if (b != null) {
                    art.setImageBitmap(b);
                    art.setPadding(0, 0, 0, 0);
                    art.setImageTintList(null);
                } else {
                    art.setImageResource(R.drawable.ic_play);
                    art.setPadding(px(14), px(14), px(14), px(14));
                    art.setImageTintList(ColorStateList.valueOf(Color.WHITE));
                }
            }
            JSONObject nav = new JSONObject(MediaListener.navInfo(ctx));
            String e = nav.optBoolean("active") ? nav.optString("sub") : "";
            eta.setText(e);
            eta.setVisibility(e.isEmpty() ? View.GONE : View.VISIBLE);
        } catch (Exception ignored) {
        }
    }

    private static ArrayList<String> nonEmpty(String... s) {
        ArrayList<String> a = new ArrayList<>();
        for (String x : s) if (x != null && !x.isEmpty()) a.add(x);
        return a;
    }

    // ---------------------------------------------------------------- the floating mic
    private void toggleListening() {
        if (listening || voiceAct != null) { stopListening(); return; }
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                || !SpeechRecognizer.isRecognitionAvailable(ctx)) {
            // no microphone permission yet: use the usual voice screen in Drive Assist
            Intent i = new Intent(ctx, MainActivity.class).putExtra("voice", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            try { ctx.startActivity(i); } catch (Exception ignored) { }
            return;
        }
        // listening happens while VoiceActivity (invisible) is in front; it calls listenFrom()
        Intent v = new Intent(ctx, VoiceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            ctx.startActivity(v);
            styleMic(true);
            showLabel("Listening…", 0);
            ui.postDelayed(() -> {       // the invisible screen never opened (Android refused): undo
                if (!listening && voiceAct == null && micIcon != null) { styleMic(false); showLabel("Couldn't start the microphone", 3000); }
            }, 2500);
        } catch (Exception e) {
            showLabel("Couldn't start the microphone", 3000);
        }
    }

    void listenFrom(android.app.Activity a) {
        voiceAct = a;
        if (listening) return;
        if (rec == null) {
            rec = SpeechRecognizer.createSpeechRecognizer(ctx);
            rec.setRecognitionListener(listener);
        }
        listening = true;
        styleMic(true);
        showLabel("Listening…", 0);
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.getPackageName());
        try {
            rec.startListening(i);
        } catch (Exception e) {
            listening = false;
            if (micIcon != null) styleMic(false);
            showLabel("Couldn't start the microphone", 3000);
            closeVoice();
        }
    }

    void closedBy(android.app.Activity a) {
        if (voiceAct == a) {
            voiceAct = null;
            stopListening();
            hideLabel.run();
        }
    }

    private void closeVoice() {
        if (voiceAct != null) {
            voiceAct.finishAndRemoveTask();
            voiceAct.overridePendingTransition(0, 0);
        }
        voiceAct = null;
    }

    private void stopListening() {
        if (rec != null) {
            try { rec.cancel(); } catch (Exception ignored) { }
        }
        if (micIcon != null) styleMic(false);
        listening = false;
        closeVoice();
    }

    private final Runnable hideLabel = this::hideLabelNow;

    private void hideLabelNow() {
        if (labelView != null && labelShown) {
            try { wm.removeView(labelView); } catch (Exception ignored) { }
        }
        labelShown = false;
    }

    private void showLabel(String text, long ms) {
        if (labelView == null) return;
        labelView.setText(text);
        if (!labelShown) {
            try {
                wm.addView(labelView, labelLp);
                labelShown = true;
            } catch (Exception ignored) {
            }
        }
        ui.removeCallbacks(hideLabel);
        if (ms > 0) ui.postDelayed(hideLabel, ms);
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle b) { }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float v) { }
        @Override public void onBufferReceived(byte[] b) { }
        @Override public void onEndOfSpeech() { }
        @Override public void onEvent(int t, Bundle b) { }

        @Override
        public void onPartialResults(Bundle b) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (r != null && !r.isEmpty() && !r.get(0).isEmpty()) showLabel(r.get(0), 0);
        }

        @Override
        public void onResults(Bundle b) {
            listening = false;
            closeVoice();
            if (micIcon != null) styleMic(false);
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            String text = r == null || r.isEmpty() ? "" : r.get(0).trim();
            if (text.isEmpty()) { showLabel("Didn't catch that", 2500); return; }
            showLabel("\u201C" + text + "\u201D", 4000);
            MainActivity a = MainActivity.live;
            if (a != null) a.voiceResult(text);
            else {
                Intent i = new Intent(ctx, MainActivity.class).putExtra("voiceText", text).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { ctx.startActivity(i); } catch (Exception ignored) { }
            }
        }

        @Override
        public void onError(int error) {
            listening = false;
            closeVoice();
            if (micIcon != null) styleMic(false);
            showLabel(error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ? "Didn't catch that"
                    : error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ? "No connection for voice"
                    : "Voice didn't work, try again", 2500);
        }
    };
}
