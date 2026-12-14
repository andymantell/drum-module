package dev.drummodule.proto;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

/**
 * Temporary metronome controls in the plain prototype UI, until the Click tab
 * and the Play tab's quick strip of the new app shell take over. All state is in
 * ClickSettings and the native engine, so this view can be dropped cleanly.
 */
final class ClickPanel {
    private final Context ctx;
    private final ClickSettings settings;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinearLayout root;
    private TextView bpmView, beatView;
    private SeekBar bpmBar;
    private Button startButton;
    private boolean ticking;

    ClickPanel(Context ctx, ClickSettings settings) {
        this.ctx = ctx;
        this.settings = settings;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        build();
    }

    View view() {
        return root;
    }

    private void build() {
        TextView h = new TextView(ctx);
        h.setText("Click (metronome)");
        h.setTextSize(16);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        h.setPadding(0, dp(12), 0, dp(4));
        root.addView(h);

        LinearLayout tempoRow = row();
        tempoRow.addView(button("−", v -> setBpm(settings.bpm - 1)));
        bpmView = new TextView(ctx);
        bpmView.setTextSize(28);
        bpmView.setTypeface(Typeface.DEFAULT_BOLD);
        bpmView.setPadding(dp(12), 0, dp(12), 0);
        tempoRow.addView(bpmView);
        tempoRow.addView(button("+", v -> setBpm(settings.bpm + 1)));
        beatView = new TextView(ctx);
        beatView.setTypeface(Typeface.MONOSPACE);
        beatView.setTextSize(20);
        beatView.setPadding(dp(12), 0, 0, 0);
        tempoRow.addView(beatView);
        root.addView(tempoRow);

        bpmBar = new SeekBar(ctx);
        bpmBar.setMax(ClickSettings.MAX_BPM - ClickSettings.MIN_BPM);
        bpmBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) setBpm(ClickSettings.MIN_BPM + p);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(bpmBar);

        LinearLayout transport = row();
        startButton = button("Start click", v -> {
            if (ClickSettings.state()[0] != 0) NativeEngine.metronomeStop();
            else NativeEngine.metronomeStart();
            startTicking();
        });
        transport.addView(startButton);
        transport.addView(button("Tap tempo", v -> {
            if (settings.tap()) showBpm();
        }));
        transport.addView(button("Count-in test", v -> {
            // One bar, then stop. The play-along start will use the same call
            // once it is wired in.
            NativeEngine.metronomeCountIn(1, false);
            startTicking();
        }));
        root.addView(transport);

        LinearLayout choices = row();
        Spinner sig = spinner(ClickSettings.SIGNATURES, settings.signature, settings::setSignature);
        choices.addView(sig);
        Spinner sound = spinner(ClickSettings.SOUNDS, settings.sound, settings::setSound);
        choices.addView(sound);
        root.addView(choices);

        LinearLayout levelRow = row();
        TextView levelLabel = new TextView(ctx);
        levelLabel.setText("Click level ");
        levelRow.addView(levelLabel);
        SeekBar level = new SeekBar(ctx);
        level.setMax(100);
        level.setProgress(settings.level);
        level.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView levelValue = new TextView(ctx);
        levelValue.setText(String.valueOf(settings.level));
        level.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (!fromUser) return;
                settings.setLevel(p);
                levelValue.setText(String.valueOf(p));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {}
        });
        levelRow.addView(level);
        levelRow.addView(levelValue);
        root.addView(levelRow);

        CheckBox countIn = new CheckBox(ctx);
        countIn.setText("Count-in: one bar before the play-along track starts (not wired to play-along yet)");
        countIn.setChecked(settings.countIn);
        countIn.setOnCheckedChangeListener((b, on) -> settings.setCountIn(on));
        root.addView(countIn);

        showBpm();
        showState();
    }

    private void setBpm(int bpm) {
        settings.setBpm(bpm);
        showBpm();
    }

    private void showBpm() {
        bpmView.setText(settings.bpm + " BPM");
        bpmBar.setProgress(settings.bpm - ClickSettings.MIN_BPM);
    }

    // Beat display: polled every 30 ms while the click runs (the main stats
    // tick is 250 ms, too slow to follow beats).
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            boolean running = showState();
            if (running) {
                ui.postDelayed(this, 30);
            } else {
                ticking = false;
            }
        }
    };

    private void startTicking() {
        if (ticking) return;
        ticking = true;
        // The engine applies start/stop at its next buffer; look shortly after.
        ui.postDelayed(tick, 30);
    }

    private boolean showState() {
        long[] s = ClickSettings.state();
        boolean running = s[0] != 0;
        StringBuilder b = new StringBuilder();
        if (running) {
            int beat = (int) s[1];
            for (int i = 0; i < settings.beatsPerBar(); i++) b.append(i == beat ? (i == 0 ? '#' : '*') : '.');
            if (s[3] > 0) b.append("  count-in ").append(s[3]);
        }
        beatView.setText(b);
        startButton.setText(running ? "Stop click" : "Start click");
        return running;
    }

    void shutdown() {
        ui.removeCallbacks(tick);
    }

    private interface IntSetter {
        void set(int value);
    }

    private Spinner spinner(String[] items, int selected, IntSetter onPick) {
        Spinner s = new Spinner(ctx);
        ArrayAdapter<String> a = new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(a);
        s.setSelection(selected);
        s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                onPick.set(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        return s;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(android.view.Gravity.CENTER_VERTICAL);
        return r;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
