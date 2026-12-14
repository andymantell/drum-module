package dev.drummodule.proto;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Play-along from a song or video file on the phone: the app plays the file
 * itself (FilePlayer in the engine), so it comes out of the same output as
 * the drums, with USB direct too, at its own level and untouched by the drum
 * effects. No capture permission is involved.
 *
 * Controls (in the play-along sheet): choose file, waveform with seek,
 * play/pause with the metronome count-in in front, skip back/forward 5 s,
 * A-B loop, speed 50-125 % without a pitch change, song tempo (so the count-in
 * clicks at the song's tempo at the chosen speed), and track level.
 *
 * The file is remembered (persistable document permission) with its speed,
 * loop and tempo, and reloaded on the next start.
 */
final class SongPlayer {
    static final int REQ_PICK_SONG = 43;

    private static final String PREFS = "drum";
    private static final String P_URI = "songUri", P_NAME = "songName", P_LEVEL = "songLevel";
    private static final String P_FILE = "song:"; // + uri -> JSON per-file settings
    private static final int MIN_SPEED = 50, MAX_SPEED = 125;

    private final Activity activity;
    private final ClickTab click;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private AtomicBoolean cancelLoad = new AtomicBoolean();

    // Song state.
    private Uri uri;
    private String name;
    private boolean loading, loaded;
    private double loadFraction, duration;
    private String message = "";
    private float[] peaks;

    // Per-file settings.
    private int speedPercent = 100;
    private double loopA = -1, loopB = -1;
    private boolean loopOn;
    private int songBpm; // 0 = not set
    // Global.
    private int levelPercent;

    private boolean clickWasRunning;
    private double[] lastState = {0, 0, 0, 1, 0, 0};

    // Sheet controls (built on demand).
    private TextView titleView, timeView, msgView, speedValue, bpmValue, levelValue;
    private WaveformView wave;
    private Button playButton, aButton, bButton, loopButton;
    private SeekBar speedBar;
    private CheckBox countInBox;
    private LinearLayout transportRows;

    SongPlayer(Activity activity, ClickTab click) {
        this.activity = activity;
        this.click = click;
        prefs = activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE);
        levelPercent = prefs.getInt(P_LEVEL, 100);
        SongNative.setGain(levelPercent / 100f);
        String u = prefs.getString(P_URI, null);
        if (u != null) {
            uri = Uri.parse(u);
            name = prefs.getString(P_NAME, "Song");
        }
        ui.post(tick);
    }

    // ------------------------------------------------------------------ file

    /** Opens Android's file picker for an audio or video file. */
    void choose() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"audio/*", "video/*"});
        activity.startActivityForResult(i, REQ_PICK_SONG);
    }

    /** Forwarded from the activity. Returns true if it was ours. */
    boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_PICK_SONG) return false;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        Uri u = data.getData();
        try {
            activity.getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Not persistable: works now, needs choosing again after a restart.
        }
        load(u, displayName(u));
        return true;
    }

    /** Reloads the remembered file, if any and not loaded yet. */
    void restore() {
        if (uri != null && !loaded && !loading) load(uri, name);
    }

    private String displayName(Uri u) {
        try (Cursor c = activity.getContentResolver().query(u, new String[] {OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (Exception ignored) {
        }
        String s = u.getLastPathSegment();
        return s != null ? s : "Song";
    }

    private void load(Uri u, String displayName) {
        cancelLoad.set(true);
        AtomicBoolean cancel = new AtomicBoolean();
        cancelLoad = cancel;
        uri = u;
        name = displayName;
        loading = true;
        loaded = false;
        loadFraction = 0;
        message = "Loading…";
        peaks = null;
        readFileSettings();
        prefs.edit().putString(P_URI, u.toString()).putString(P_NAME, displayName).apply();
        show();
        loader.execute(() -> {
            if (cancel.get()) return;
            SongDecoder.Result r = SongDecoder.decode(activity, u, f -> ui.post(() -> {
                if (cancel.get()) return;
                loadFraction = f;
                show();
            }), cancel);
            ui.post(() -> {
                if (cancel.get()) return;
                loading = false;
                if (r.error != null) {
                    loaded = false;
                    message = r.error.startsWith("Couldn't") && r.error.contains("ermission")
                            ? "Android no longer lets the app open this file: choose it again."
                            : r.error;
                } else {
                    loaded = true;
                    duration = r.seconds;
                    peaks = SongNative.waveform(800);
                    applyFileSettings();
                    message = r.truncated ? "Only the first 15 minutes were loaded." : "";
                }
                show();
            });
        });
    }

    boolean isLoaded() {
        return loaded;
    }

    // ------------------------------------------------------------------ per-file settings

    private void readFileSettings() {
        speedPercent = 100;
        loopA = loopB = -1;
        loopOn = false;
        songBpm = 0;
        String json = prefs.getString(P_FILE + uri, null);
        if (json == null) return;
        try {
            JSONObject o = new JSONObject(json);
            speedPercent = clamp(o.optInt("speed", 100), MIN_SPEED, MAX_SPEED);
            loopA = o.optDouble("a", -1);
            loopB = o.optDouble("b", -1);
            loopOn = o.optBoolean("loop", false);
            songBpm = o.optInt("bpm", 0);
        } catch (Exception ignored) {
        }
    }

    private void saveFileSettings() {
        if (uri == null) return;
        try {
            JSONObject o = new JSONObject();
            o.put("speed", speedPercent).put("a", loopA).put("b", loopB).put("loop", loopOn).put("bpm", songBpm);
            prefs.edit().putString(P_FILE + uri, o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private void applyFileSettings() {
        if (loopB > duration) loopB = duration;
        if (!(loopA >= 0 && loopB > loopA + 0.2)) loopOn = false;
        SongNative.setSpeed(speedPercent / 100f);
        SongNative.setLoop(loopOn, loopA, loopB);
    }

    // ------------------------------------------------------------------ transport

    int transport() {
        return (int) lastState[0];
    }

    void togglePlay() {
        if (transport() != SongNative.STOPPED) pause();
        else play();
    }

    /** Plays from the playhead, after a one-bar count-in when the Click tab's count-in is on. */
    void play() {
        if (!loaded) {
            if (loading) return;
            if (uri != null) restore();
            else choose();
            return;
        }
        double pos = lastState[1];
        if (loopOn && (pos < loopA || pos >= loopB - 0.05)) SongNative.seek(loopA);
        else if (pos >= duration - 0.05) SongNative.seek(loopOn ? loopA : 0);
        if (click.settings().countIn) {
            if (songBpm > 0) click.applyTempo(Math.round(songBpm * speedPercent / 100f));
            clickWasRunning = ClickSettings.state()[0] != 0;
            SongNative.playAfterCountIn();
            NativeEngine.metronomeCountIn(1, clickWasRunning);
            click.startTicking();
        } else {
            SongNative.play();
        }
        lastState[0] = SongNative.COUNTING_IN; // until the next poll
        show();
    }

    void pause() {
        boolean countingIn = transport() == SongNative.COUNTING_IN;
        SongNative.pause();
        if (countingIn && !clickWasRunning) NativeEngine.metronomeStop();
        lastState[0] = SongNative.STOPPED;
        show();
    }

    /** Stops without touching the click (e.g. when another play-along source is chosen). */
    void stop() {
        if (transport() != SongNative.STOPPED) pause();
    }

    private void seekTo(double s) {
        s = Math.max(0, Math.min(duration, s));
        SongNative.seek(s);
        lastState[1] = s;
        show();
    }

    private void nudge(double by) {
        seekTo(lastState[1] + by);
    }

    // ------------------------------------------------------------------ loop / speed / tempo

    private void setA() {
        loopA = lastState[1];
        if (loopB >= 0 && loopB <= loopA + 0.2) loopB = -1;
        if (loopB < 0) loopOn = false;
        loopChanged();
    }

    private void setB() {
        double b = lastState[1];
        if (loopA < 0) loopA = 0;
        if (b <= loopA + 0.2) {
            message = "B must be after A.";
            show();
            return;
        }
        loopB = b;
        loopOn = true;
        loopChanged();
    }

    private void toggleLoop() {
        if (loopA < 0 || loopB <= loopA) {
            message = "Set A and B first: move the playhead and tap A, then B.";
            show();
            return;
        }
        loopOn = !loopOn;
        loopChanged();
    }

    private void clearLoop() {
        loopA = loopB = -1;
        loopOn = false;
        loopChanged();
    }

    private void loopChanged() {
        message = "";
        SongNative.setLoop(loopOn, loopA, loopB);
        saveFileSettings();
        show();
    }

    private void setSpeed(int percent) {
        speedPercent = clamp(percent, MIN_SPEED, MAX_SPEED);
        SongNative.setSpeed(speedPercent / 100f);
        saveFileSettings();
        show();
    }

    private void setSongBpm(int bpm) {
        songBpm = bpm <= 0 ? 0 : clamp(bpm, 30, 300);
        saveFileSettings();
        show();
    }

    // ------------------------------------------------------------------ state

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (loaded) {
                double[] s = SongNative.state();
                if (s != null && s.length >= 6) lastState = s;
            }
            show();
            ui.postDelayed(this, transport() == SongNative.PLAYING ? 50 : 200);
        }
    };

    /** One line for the Play tab's quick card. */
    String quickStatus() {
        if (loading) return String.format(Locale.ROOT, "Loading %d%%…", Math.round(loadFraction * 100));
        if (!loaded) return uri == null ? "No song chosen" : (message.isEmpty() ? "Not loaded" : message);
        String t = transport() == SongNative.COUNTING_IN ? "Counting in…"
                : time(lastState[1]) + " / " + time(duration);
        if (speedPercent != 100) t += " · " + speedPercent + "%";
        if (loopOn) t += " · loop";
        return t;
    }

    String songName() {
        return name;
    }

    private static String time(double s) {
        int t = (int) Math.max(0, Math.floor(s));
        return String.format(Locale.ROOT, "%d:%02d", t / 60, t % 60);
    }

    // ------------------------------------------------------------------ sheet controls

    /** The file source's controls in the play-along sheet. */
    View buildControls() {
        LinearLayout col = Skin.column(activity, 10);
        col.setPadding(0, Skin.dp(2), 0, Skin.dp(4));

        LinearLayout top = Skin.row(activity, 8);
        titleView = Skin.text(activity, "", 14, Skin.semi, Skin.INK);
        Skin.ellipsize(titleView);
        top.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button chooseButton = Skin.button(activity, "Choose file", v -> choose());
        chooseButton.setTextSize(13);
        top.addView(chooseButton);
        col.addView(top);

        wave = new WaveformView(activity);
        wave.setListener(this::seekTo);
        col.addView(wave, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(72)));

        msgView = Skin.hint(activity, "");
        col.addView(msgView);

        transportRows = Skin.column(activity, 10);
        LinearLayout tr = Skin.row(activity, 6);
        timeView = Skin.text(activity, "", 13, Skin.mono, Skin.INK);
        tr.addView(timeView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button back = small("−5s", "Back 5 seconds", v -> nudge(-5));
        tr.addView(back, new LinearLayout.LayoutParams(Skin.dp(52), Skin.dp(44)));
        playButton = small("▶", "Play the song, after a count-in if it is on", v -> togglePlay());
        Skin.primary(playButton);
        playButton.setPadding(0, 0, 0, 0);
        tr.addView(playButton, new LinearLayout.LayoutParams(Skin.dp(64), Skin.dp(44)));
        Button fwd = small("+5s", "Forward 5 seconds", v -> nudge(5));
        tr.addView(fwd, new LinearLayout.LayoutParams(Skin.dp(52), Skin.dp(44)));
        transportRows.addView(tr);

        // Loop
        LinearLayout loopRow = Skin.row(activity, 6);
        loopRow.addView(Skin.text(activity, "Loop", 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        aButton = small("A", "Set loop start at the playhead", v -> setA());
        loopRow.addView(aButton, new LinearLayout.LayoutParams(0, Skin.dp(40), 1));
        bButton = small("B", "Set loop end at the playhead", v -> setB());
        loopRow.addView(bButton, new LinearLayout.LayoutParams(0, Skin.dp(40), 1));
        loopButton = small("Loop", "Loop between A and B on or off", v -> toggleLoop());
        loopRow.addView(loopButton, new LinearLayout.LayoutParams(0, Skin.dp(40), 1.3f));
        Button clear = small("Clear", "Clear the loop points", v -> clearLoop());
        loopRow.addView(clear, new LinearLayout.LayoutParams(0, Skin.dp(40), 1.3f));
        transportRows.addView(loopRow);

        // Speed
        LinearLayout speedRow = Skin.row(activity, 8);
        speedRow.addView(Skin.text(activity, "Speed", 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        speedBar = new SeekBar(activity);
        Skin.seekBar(speedBar);
        speedBar.setMax((MAX_SPEED - MIN_SPEED) / 5);
        speedBar.setContentDescription("Song speed, pitch unchanged");
        speedBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) setSpeed(MIN_SPEED + p * 5);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {}
        });
        speedRow.addView(speedBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        speedValue = Skin.text(activity, "", 12, Skin.regular, Skin.INK);
        speedValue.setGravity(Gravity.END);
        speedRow.addView(speedValue, new LinearLayout.LayoutParams(Skin.dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        transportRows.addView(speedRow);

        // Song tempo
        LinearLayout bpmRow = Skin.row(activity, 6);
        bpmRow.addView(Skin.text(activity, "Song tempo", 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        Button minus = small("−", "Song tempo down", v -> setSongBpm(songBpm <= 30 ? 0 : songBpm - 1));
        bpmRow.addView(minus, new LinearLayout.LayoutParams(Skin.dp(44), Skin.dp(40)));
        bpmValue = Skin.text(activity, "", 13, Skin.mono, Skin.INK);
        bpmValue.setGravity(Gravity.CENTER);
        bpmRow.addView(bpmValue, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button plus = small("+", "Song tempo up",
                v -> setSongBpm(songBpm == 0 ? click.settings().bpm : songBpm + 1));
        bpmRow.addView(plus, new LinearLayout.LayoutParams(Skin.dp(44), Skin.dp(40)));
        Button fromClick = small("Use click", "Set the song tempo to the click tempo",
                v -> setSongBpm(click.settings().bpm));
        fromClick.setTextSize(12);
        fromClick.setPadding(Skin.dp(10), 0, Skin.dp(10), 0);
        bpmRow.addView(fromClick, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Skin.dp(40)));
        transportRows.addView(bpmRow);

        countInBox = new CheckBox(activity);
        countInBox.setText("Count in one bar of click before the song starts");
        countInBox.setOnCheckedChangeListener((b, on) -> {
            if (click.settings().countIn != on) click.settings().setCountIn(on);
        });
        Skin.styleTree(countInBox);
        countInBox.setTextSize(13);
        transportRows.addView(countInBox);

        // Level
        LinearLayout levelRow = Skin.row(activity, 8);
        levelRow.addView(Skin.text(activity, "Track level", 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar level = new SeekBar(activity);
        Skin.seekBar(level);
        level.setMax(150);
        level.setProgress(levelPercent);
        level.setContentDescription("Song level");
        levelRow.addView(level, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        levelValue = Skin.text(activity, levelPercent + "%", 12, Skin.regular, Skin.INK);
        levelValue.setGravity(Gravity.END);
        levelRow.addView(levelValue, new LinearLayout.LayoutParams(Skin.dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        level.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                levelPercent = p;
                levelValue.setText(p + "%");
                SongNative.setGain(p / 100f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                prefs.edit().putInt(P_LEVEL, s.getProgress()).apply();
            }
        });
        transportRows.addView(levelRow);
        transportRows.addView(Skin.hint(activity,
                "Speed changes the tempo, not the pitch. With a song tempo set, the count-in clicks at that "
                        + "tempo times the speed (and sets the Click tab to it). The song bypasses the drum "
                        + "effects; master volume still applies."));
        col.addView(transportRows);
        show();
        return col;
    }

    private Button small(String text, String description, View.OnClickListener l) {
        Button b = Skin.button(activity, text, l);
        b.setContentDescription(description);
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setTextSize(14);
        return b;
    }

    private void show() {
        if (titleView == null) return;
        titleView.setText(name == null ? "No song chosen" : name);
        String msg = loading ? String.format(Locale.ROOT, "Loading %d%%…", Math.round(loadFraction * 100)) : message;
        if (!loading && !loaded && uri == null)
            msg = "Choose an MP3, AAC/M4A, WAV, FLAC or Ogg file, or a video (its soundtrack is used).";
        msgView.setText(msg);
        msgView.setVisibility(msg.isEmpty() ? View.GONE : View.VISIBLE);
        transportRows.setAlpha(loaded ? 1f : 0.45f);
        if (wave != null) {
            if (loaded && peaks != null) wave.setPeaks(peaks, duration);
            else wave.setPeaks(null, 0);
            wave.setPosition(lastState[1]);
            wave.setLoop(loopA, loopB, loopOn);
        }
        int t = transport();
        timeView.setText(t == SongNative.COUNTING_IN ? "Counting in…" : time(lastState[1]) + " / " + time(duration));
        playButton.setText(t == SongNative.STOPPED ? "▶" : "❚❚");
        playButton.setContentDescription(t == SongNative.STOPPED ? "Play the song, after a count-in if it is on"
                : "Pause the song");
        aButton.setText(loopA >= 0 ? "A " + time(loopA) : "A");
        bButton.setText(loopB >= 0 ? "B " + time(loopB) : "B");
        if (loopOn) Skin.primary(loopButton);
        else Skin.secondary(loopButton);
        loopButton.setPadding(0, 0, 0, 0);
        speedBar.setProgress((speedPercent - MIN_SPEED) / 5);
        speedValue.setText(speedPercent + "%");
        bpmValue.setText(songBpm == 0 ? "Off" : songBpm + " BPM"
                + (speedPercent != 100 ? " → " + Math.round(songBpm * speedPercent / 100f) : ""));
        if (countInBox.isChecked() != click.settings().countIn) countInBox.setChecked(click.settings().countIn);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    void shutdown() {
        ui.removeCallbacks(tick);
        cancelLoad.set(true);
        loader.shutdownNow();
    }

    // ------------------------------------------------------------------ tests

    /** For the screenshot test: pretend a song is loaded (the native side is a stub there). */
    void showLoadedForTest(String songName, double seconds, double position) {
        name = songName;
        uri = Uri.parse("content://test/song");
        loaded = true;
        loading = false;
        duration = seconds;
        peaks = SongNative.waveform(800);
        lastState = new double[] {0, position, seconds, 1, 0, 0};
        loopA = 62;
        loopB = 78.5;
        loopOn = true;
        speedPercent = 80;
        songBpm = 120;
        message = "";
        show();
    }
}
