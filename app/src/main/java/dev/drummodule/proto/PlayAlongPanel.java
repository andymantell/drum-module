package dev.drummodule.proto;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

/**
 * "Play-along" section: captures what other apps play (YouTube etc.) and mixes
 * it into the drum output, so it comes out of the same interface as the kit.
 * Mainly for the direct USB driver, which takes the interface away from
 * Android (so YouTube would otherwise only play on the phone speaker).
 */
final class PlayAlongPanel {
    static final int REQ_PERMISSIONS = 41;
    static final int REQ_PROJECTION = 42;

    private static final String PREFS = "drum";
    private static final String PREF_GAIN = "playAlongGain";
    private static final String PREF_TARGET = "playAlongBufferMs";
    private static final String PREF_MUTE = "playAlongMuteSpeaker";
    private static final int[] TARGETS_MS = {20, 30, 40, 60, 80, 120};

    private final Activity activity;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final LinearLayout root;
    private final CheckBox muteBox;
    private final Button toggle;
    private final TextView gainLabel, statusView;

    PlayAlongPanel(Activity activity) {
        this.activity = activity;
        prefs = activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE);
        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        TextView help = new TextView(activity);
        help.setText("Mixes what other apps play (YouTube, Spotify...) into the drum output. "
                + "Android asks to start recording or casting; choose the entire screen. "
                + "Nothing is recorded to a file. Apps that block capture (some DRM video) stay silent. "
                + "With normal Android audio, other apps already play on the same output, "
                + "so this is mainly for direct USB.");
        root.addView(help);

        muteBox = new CheckBox(activity);
        muteBox.setText("Silence the phone speaker while capturing (sets media volume to 0, restores it on stop)");
        muteBox.setChecked(prefs.getBoolean(PREF_MUTE, true));
        muteBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(PREF_MUTE, on).apply());
        root.addView(muteBox);

        gainLabel = new TextView(activity);
        root.addView(gainLabel);
        SeekBar gain = new SeekBar(activity);
        gain.setMax(150);
        int g = prefs.getInt(PREF_GAIN, 100);
        gain.setProgress(g);
        applyGain(g);
        gain.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                applyGain(p);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                prefs.edit().putInt(PREF_GAIN, s.getProgress()).apply();
            }
        });
        root.addView(gain);

        LinearLayout bufRow = new LinearLayout(activity);
        bufRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView bufLabel = new TextView(activity);
        bufLabel.setText("Capture buffer: ");
        bufRow.addView(bufLabel);
        Spinner target = new Spinner(activity);
        String[] labels = new String[TARGETS_MS.length];
        int sel = 2;
        int saved = prefs.getInt(PREF_TARGET, 40);
        for (int i = 0; i < TARGETS_MS.length; i++) {
            labels[i] = TARGETS_MS[i] + " ms";
            if (TARGETS_MS[i] == saved) sel = i;
        }
        ArrayAdapter<String> a = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, labels);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        target.setAdapter(a);
        target.setSelection(sel);
        NativeEngine.setCaptureTargetMs(TARGETS_MS[sel]);
        target.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                NativeEngine.setCaptureTargetMs(TARGETS_MS[pos]);
                prefs.edit().putInt(PREF_TARGET, TARGETS_MS[pos]).apply();
            }

            @Override
            public void onNothingSelected(AdapterView<?> p) {}
        });
        bufRow.addView(target);
        root.addView(bufRow);

        toggle = new Button(activity);
        toggle.setAllCaps(false);
        toggle.setOnClickListener(v -> {
            if (DrumService.running) stop();
            else start();
        });
        root.addView(toggle);

        statusView = new TextView(activity);
        statusView.setTypeface(Typeface.MONOSPACE);
        statusView.setTextSize(12);
        statusView.setTextIsSelectable(true);
        root.addView(statusView);

        ui.post(tick);
    }

    View view() {
        return root;
    }

    private void applyGain(int percent) {
        gainLabel.setText("Play-along volume: " + percent + "%");
        NativeEngine.setCaptureGain(percent / 100f);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            boolean on = DrumService.running;
            toggle.setText(on ? "Stop play-along capture" : "Start play-along capture");
            statusView.setText(DrumService.status + "\n" + NativeEngine.captureStats());
            ui.postDelayed(this, 250);
        }
    };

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
        Intent svc = DrumService.intent(activity, DrumService.ACTION_START_CAPTURE)
                .putExtra(DrumService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(DrumService.EXTRA_RESULT_DATA, data)
                .putExtra(DrumService.EXTRA_MUTE_SPEAKER, muteBox.isChecked());
        DrumService.status = "Starting capture...";
        // The service is normally already in the foreground (MainActivity
        // starts it); startForegroundService covers the case where it isn't.
        activity.startForegroundService(svc);
        return true;
    }

    void shutdown() {
        ui.removeCallbacks(tick);
    }
}
