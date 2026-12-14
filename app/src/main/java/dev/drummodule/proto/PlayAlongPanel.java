package dev.drummodule.proto;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * Play-along: captures what other apps play (YouTube etc.) and mixes it into
 * the drum output, so it comes out of the same interface as the kit, even
 * with the direct USB driver (which takes the interface away from Android).
 *
 * UI, as in the Daylight chrome mockup: a compact card for the Play tab's
 * quick strip (source, status, start/stop, options) and a bottom sheet with
 * the sources and the capture settings.
 */
final class PlayAlongPanel {
    static final int REQ_PERMISSIONS = 41;
    static final int REQ_PROJECTION = 42;

    private static final String PREFS = "drum";
    private static final String PREF_GAIN = "playAlongGain";
    private static final String PREF_TARGET = "playAlongBufferMs";
    private static final String PREF_MUTE = "playAlongMuteSpeaker";
    private static final String PREF_SOURCE = "playAlongSource";
    private static final String SOURCE_APPS = "apps", SOURCE_LINE_IN = "linein";
    private static final int[] TARGETS_MS = {20, 30, 40, 60, 80, 120};
    private static final int GOOD = 0xFF1E7A3C, BAD = 0xFFB3261E;

    private final Activity activity;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;

    // Strip card.
    private final LinearLayout card;
    private final TextView sourceShort, trackLine;
    private final Skin.Meter stripMeter;
    private final Button toggle;

    // Sheet (built on first open).
    private Dialog sheet;
    private LinearLayout appsCard, lineInCard, captureControls;
    private Button sheetToggle;
    private TextView sheetStatus, readout, gainValue;
    private Skin.Meter sheetMeter;
    private final Button[] targetButtons = new Button[TARGETS_MS.length];
    private CheckBox muteBox;

    private String source;
    private int gainPercent, targetMs;
    private float meterHold; // decaying peak for the meters

    PlayAlongPanel(Activity activity) {
        this.activity = activity;
        prefs = activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE);
        source = prefs.getString(PREF_SOURCE, SOURCE_APPS);
        gainPercent = prefs.getInt(PREF_GAIN, 100);
        targetMs = prefs.getInt(PREF_TARGET, 40);
        NativeEngine.setCaptureGain(gainPercent / 100f);
        NativeEngine.setCaptureTargetMs(targetMs);

        card = Skin.card(activity);
        LinearLayout head = Skin.row(activity, 8);
        head.addView(Skin.label(activity, "Play along"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sourceShort = Skin.text(activity, "", 11, Skin.regular, Skin.MUTED);
        head.addView(sourceShort);
        card.addView(head);

        trackLine = Skin.text(activity, "", 13, Skin.semi, Skin.INK);
        Skin.ellipsize(trackLine);
        card.addView(trackLine);

        stripMeter = new Skin.Meter(activity);
        stripMeter.setContentDescription("Play-along level");
        card.addView(stripMeter, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(6)));

        LinearLayout buttons = Skin.row(activity, 6);
        toggle = Skin.button(activity, "Start", v -> toggleCapture());
        buttons.addView(toggle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button options = Skin.button(activity, "≡", v -> openSheet());
        options.setContentDescription("Play-along options");
        options.setPadding(0, 0, 0, 0);
        options.setTextSize(20);
        buttons.addView(options, new LinearLayout.LayoutParams(Skin.dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(buttons);

        ui.post(tick);
    }

    /** The compact card for the Play tab's quick strip. */
    View view() {
        return card;
    }

    // ------------------------------------------------------------------ live state

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 100);
        }
    };

    private void refresh() {
        boolean apps = SOURCE_APPS.equals(source);
        boolean on = DrumService.running;
        double[] info = NativeEngine.captureInfo();
        float peak = info != null && info.length >= 7 ? (float) info[5] : 0f;
        meterHold = Math.max(peak, meterHold * 0.8f);
        float level = on ? meterLevel(meterHold) : 0f;

        sourceShort.setText(apps ? "Apps" : "Line in");
        if (!apps) {
            trackLine.setText("Line in 1–2 (direct monitor)");
            toggle.setText("No setup needed");
            toggle.setEnabled(false);
        } else {
            trackLine.setText(on ? "Mixing other apps' audio" : shortStatus());
            toggle.setText(on ? "Stop" : "Start");
            toggle.setEnabled(true);
        }
        stripMeter.set(level);
        stripMeter.setVisibility(apps ? View.VISIBLE : View.INVISIBLE);

        if (sheet != null && sheet.isShowing()) {
            sheetToggle.setText(on ? "Stop play-along" : "Start play-along");
            sheetStatus.setText(DrumService.status);
            sheetMeter.set(level);
            readout.setText(readoutText(info));
        }
    }

    /** dBFS-ish meter: -48 dB .. 0 dB across the bar. */
    private static float meterLevel(float peak) {
        if (peak <= 0f) return 0f;
        double db = 20 * Math.log10(peak);
        return (float) Math.max(0, Math.min(1, (db + 48) / 48));
    }

    private static String shortStatus() {
        String s = DrumService.status;
        if (s == null || s.equals("Off")) return "YouTube and other apps · off";
        return s;
    }

    private static String readoutText(double[] i) {
        if (i == null || i.length < 10 || i[0] == 0) return "Capture: off";
        return String.format(Locale.ROOT,
                "Capture %.0f Hz · buffer %.1f ms (target %.0f) · trim %+.0f ppm%n"
                        + "In peak %.2f · mixed peak %.2f%n"
                        + "Underruns %.0f · skips %.0f · dropped %.0f fr",
                i[1], i[2], i[3], i[4], i[5], i[6], i[7], i[8], i[9]);
    }

    // ------------------------------------------------------------------ sheet

    void openSheet() {
        if (sheet == null) buildSheet();
        updateSheetSelection();
        refresh();
        sheet.show();
        refresh();
    }

    /** For the screenshot test. */
    Dialog sheetDialog() {
        return sheet;
    }

    private void buildSheet() {
        sheet = new Dialog(activity);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout col = Skin.column(activity, 10);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Skin.PAPER);
        float r = Skin.dpf(14);
        bg.setCornerRadii(new float[] { r, r, r, r, 0, 0, 0, 0 });
        bg.setStroke(Math.max(1, Math.round(Skin.dpf(1.5f))), Skin.INK);
        col.setBackground(bg);
        col.setPadding(Skin.dp(16), Skin.dp(10), Skin.dp(16), Skin.dp(22));

        View handle = new View(activity);
        handle.setBackground(Skin.rounded(Skin.DASH, 0, 0, 2));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(Skin.dp(40), Skin.dp(4));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(handle, hp);
        col.addView(Skin.heading(activity, "Play along", 20));

        appsCard = sourceCard("YouTube and other apps",
                "Captures what other apps play and mixes it into the drum output, so it works with USB direct "
                        + "and gets its own level, untouched by drum effects. Android asks to start recording "
                        + "or casting: choose the entire screen. Nothing is saved. Apps that block capture "
                        + "(some DRM video) stay silent.",
                "Works with every output", GOOD, true, v -> pick(SOURCE_APPS));
        col.addView(appsCard);

        captureControls = Skin.column(activity, 8);
        captureControls.setPadding(0, Skin.dp(2), 0, Skin.dp(4));
        sheetStatus = Skin.hint(activity, "");
        captureControls.addView(sheetStatus);
        sheetMeter = new Skin.Meter(activity);
        sheetMeter.setContentDescription("Captured level");
        captureControls.addView(sheetMeter, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(6)));

        // Track level
        LinearLayout gainRow = Skin.row(activity, 8);
        gainRow.addView(Skin.text(activity, "Track level", 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar gain = new SeekBar(activity);
        Skin.seekBar(gain);
        gain.setMax(150);
        gain.setProgress(gainPercent);
        gain.setContentDescription("Play-along track level");
        gainRow.addView(gain, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        gainValue = Skin.text(activity, gainPercent + "%", 12, Skin.regular, Skin.INK);
        gainValue.setGravity(Gravity.END);
        gainRow.addView(gainValue, new LinearLayout.LayoutParams(Skin.dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        gain.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                gainPercent = p;
                gainValue.setText(p + "%");
                NativeEngine.setCaptureGain(p / 100f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                prefs.edit().putInt(PREF_GAIN, s.getProgress()).apply();
            }
        });
        captureControls.addView(gainRow);

        // Buffer
        captureControls.addView(Skin.label(activity, "Capture buffer"));
        LinearLayout chips = Skin.row(activity, 6);
        for (int i = 0; i < TARGETS_MS.length; i++) {
            final int ms = TARGETS_MS[i];
            Button b = new Button(activity);
            b.setText(String.valueOf(ms));
            b.setContentDescription(ms + " milliseconds");
            b.setOnClickListener(v -> {
                targetMs = ms;
                NativeEngine.setCaptureTargetMs(ms);
                prefs.edit().putInt(PREF_TARGET, ms).apply();
                updateSheetSelection();
            });
            targetButtons[i] = b;
            chips.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        captureControls.addView(chips);
        captureControls.addView(Skin.hint(activity,
                "Milliseconds of captured audio kept in hand. Raise it if the stats below show underruns; "
                        + "lower adds less delay to the track."));

        muteBox = new CheckBox(activity);
        muteBox.setText("Silence the phone speaker while capturing (media volume 0, restored on stop)");
        muteBox.setChecked(prefs.getBoolean(PREF_MUTE, true));
        muteBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(PREF_MUTE, on).apply());
        Skin.styleTree(muteBox);
        muteBox.setTextSize(13);
        captureControls.addView(muteBox);

        sheetToggle = new Button(activity);
        sheetToggle.setOnClickListener(v -> toggleCapture());
        Skin.primary(sheetToggle);
        captureControls.addView(sheetToggle);

        readout = Skin.readout(activity);
        captureControls.addView(readout);
        col.addView(captureControls);

        col.addView(sourceCard("Song or video file on the phone",
                "Played by the app and mixed into the drum output, with slow-down and looping.",
                "Not built yet", Skin.MUTED, false, null));

        lineInCard = sourceCard("Another device into the interface",
                "Plug a tablet or laptop playing YouTube into a UMC1820 line input and turn on its direct "
                        + "monitor. No phone setup needed.",
                "Works with USB direct", GOOD, true, v -> pick(SOURCE_LINE_IN));
        col.addView(lineInCard);

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(col);
        sheet.setContentView(scroll);
        sheet.setCanceledOnTouchOutside(true);

        Window w = sheet.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
            w.getDecorView().setPadding(0, 0, 0, 0);
        }
    }

    private LinearLayout sourceCard(String name, String desc, String tag, int tagColor, boolean enabled,
            View.OnClickListener l) {
        LinearLayout c = Skin.row(activity, 12);
        c.setGravity(Gravity.TOP);
        c.setPadding(Skin.dp(14), Skin.dp(12), Skin.dp(14), Skin.dp(12));
        c.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1.5f, 8));
        if (l != null) {
            c.setClickable(true);
            c.setOnClickListener(l);
        }
        c.setEnabled(enabled);

        View radio = new View(activity);
        radio.setTag("radio");
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Skin.dp(18), Skin.dp(18));
        rp.topMargin = Skin.dp(2);
        c.addView(radio, rp);

        LinearLayout texts = Skin.column(activity, 4);
        texts.addView(Skin.text(activity, name, 14, Skin.semi, enabled ? Skin.INK : Skin.MUTED));
        TextView d = Skin.text(activity, desc, 12, Skin.regular, Skin.BODY2);
        d.setLineSpacing(0, 1.2f);
        texts.addView(d);
        texts.addView(Skin.text(activity, tag, 11, Skin.semi, tagColor));
        c.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        setRadio(c, false);
        return c;
    }

    private static void setRadio(LinearLayout card, boolean on) {
        card.setBackground(Skin.rounded(Skin.CARD, on ? Skin.SIGNAL : Skin.RULE, 1.5f, 8));
        View radio = card.findViewWithTag("radio");
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setStroke(Skin.dp(2), on ? Skin.SIGNAL : (card.isEnabled() ? Skin.MUTED : Skin.RULE));
        if (!on) {
            radio.setBackground(ring);
            return;
        }
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(Skin.SIGNAL);
        android.graphics.drawable.LayerDrawable ld =
                new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[] { ring, dot });
        ld.setLayerInset(1, Skin.dp(5), Skin.dp(5), Skin.dp(5), Skin.dp(5));
        radio.setBackground(ld);
    }

    private void pick(String s) {
        source = s;
        prefs.edit().putString(PREF_SOURCE, s).apply();
        if (!SOURCE_APPS.equals(s) && DrumService.running) stop();
        updateSheetSelection();
        refresh();
    }

    private void updateSheetSelection() {
        if (sheet == null) return;
        boolean apps = SOURCE_APPS.equals(source);
        setRadio(appsCard, apps);
        setRadio(lineInCard, !apps);
        captureControls.setVisibility(apps ? View.VISIBLE : View.GONE);
        for (int i = 0; i < TARGETS_MS.length; i++) {
            Button b = targetButtons[i];
            if (TARGETS_MS[i] == targetMs) Skin.primary(b);
            else Skin.outline(b);
            b.setPadding(0, 0, 0, 0);
            b.setTextSize(13);
        }
    }

    // ------------------------------------------------------------------ capture control

    private void toggleCapture() {
        if (DrumService.running) stop();
        else start();
    }

    private void start() {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            String[] perms = Build.VERSION.SDK_INT >= 33
                    ? new String[] {Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[] {Manifest.permission.RECORD_AUDIO};
            activity.requestPermissions(perms, REQ_PERMISSIONS);
            return;
        }
        requestProjection();
    }

    private void requestProjection() {
        MediaProjectionManager mpm = activity.getSystemService(MediaProjectionManager.class);
        Intent consent = Build.VERSION.SDK_INT >= 34
                // Whole screen only: playback capture is about all apps' audio,
                // and the single-app choice adds nothing here.
                ? mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : mpm.createScreenCaptureIntent();
        DrumService.status = "Waiting for Android's capture prompt...";
        activity.startActivityForResult(consent, REQ_PROJECTION);
    }

    void stop() {
        activity.startService(DrumService.intent(activity, DrumService.ACTION_STOP_CAPTURE));
    }

    /** Forwarded from the activity. Returns true if it was ours. */
    boolean onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode != REQ_PERMISSIONS) return false;
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            requestProjection();
        } else {
            DrumService.status = "Needs the microphone/recording permission: Android requires it "
                    + "for capturing other apps' audio (the microphone itself is not used).";
        }
        return true;
    }

    /** Forwarded from the activity. Returns true if it was ours. */
    boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_PROJECTION) return false;
        if (resultCode != Activity.RESULT_OK || data == null) {
            DrumService.status = "Capture prompt was cancelled";
            return true;
        }
        boolean mute = muteBox != null ? muteBox.isChecked() : prefs.getBoolean(PREF_MUTE, true);
        Intent svc = DrumService.intent(activity, DrumService.ACTION_START_CAPTURE)
                .putExtra(DrumService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(DrumService.EXTRA_RESULT_DATA, data)
                .putExtra(DrumService.EXTRA_MUTE_SPEAKER, mute);
        DrumService.status = "Starting capture...";
        // The service is normally already in the foreground (MainActivity
        // starts it); startForegroundService covers the case where it isn't.
        activity.startForegroundService(svc);
        return true;
    }

    void shutdown() {
        ui.removeCallbacks(tick);
        if (sheet != null) sheet.dismiss();
    }
}
