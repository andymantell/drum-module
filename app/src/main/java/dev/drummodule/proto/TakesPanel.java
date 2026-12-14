package dev.drummodule.proto;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Recording and playback of takes: the Record card on the Play tab and the
 * Takes sheet (list, player, share / save, MIDI, re-render with another kit).
 *
 * Recording captures what the engine plays (see take/TakeRecorder.h): drums
 * after FX, the click and the play-along as separate stems, before master
 * volume, plus every hit. Playback goes through the same output as the drums,
 * so it works with direct USB too, and you can play along to a take.
 */
final class TakesPanel {
    interface Host {
        /** The loaded kit's .sfz path, or null. */
        String kitPath();

        String kitName();
    }

    static final int REQ_SAVE = 0x7A4E;
    private static final long MIN_FREE_BYTES = 300L * 1024 * 1024;
    private static final String[] FORMAT_NAMES = { "WAV (24-bit)", "FLAC (24-bit, about half the size)",
            "MIDI (the hits as General MIDI drum notes)" };
    private static final int FMT_WAV = 0, FMT_FLAC = 1, FMT_MIDI = 2;

    private final Activity activity;
    private final SharedPreferences prefs;
    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    // Recording
    private Takes.Take recording;
    private TextView cardStatus;
    private Skin.Meter cardMeter;
    private Button recButton;
    private int takeCount = -1; // cached for the card; -1 = count again

    // Sheet
    private Dialog sheet;
    private LinearLayout listView;
    private LinearLayout playerCard;
    private TextView playerTitle, playerSub, playerTime, storageHint;
    private SeekBar playerSeek;
    private Button playButton;
    private final CheckBox[] stemBoxes = new CheckBox[Takes.STEM_FILES.length];
    private boolean seeking;
    private Takes.Take selected;
    private boolean loadedInPlayer;

    // Save to device: export waits for the document picker's answer.
    private Takes.Take pendingSaveTake;
    private int pendingSaveFormat;

    TakesPanel(Activity activity, SharedPreferences prefs, Host host) {
        this.activity = activity;
        this.prefs = prefs;
        this.host = host;
    }

    private static boolean audioRunning() {
        return NativeEngine.usbActive() || NativeEngine.currentDeviceId() >= 0;
    }

    // ------------------------------------------------------------------ Record card

    /** The Record card for the Play tab. */
    View buildCard() {
        LinearLayout card = Skin.row(activity, 10);
        card.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
        card.setPadding(Skin.dp(12), Skin.dp(10), Skin.dp(12), Skin.dp(10));
        LinearLayout texts = Skin.column(activity, 4);
        texts.addView(Skin.label(activity, "Record"));
        cardStatus = Skin.text(activity, "", 13, Skin.semi, Skin.INK);
        Skin.ellipsize(cardStatus);
        texts.addView(cardStatus);
        cardMeter = new Skin.Meter(activity);
        cardMeter.setContentDescription("Recording level");
        texts.addView(cardMeter, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(5)));
        card.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        recButton = new Button(activity);
        Skin.primary(recButton);
        recButton.setOnClickListener(v -> toggleRecording());
        recButton.setMinHeight(Skin.dp(44));
        card.addView(recButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        Button takes = Skin.button(activity, "Takes", v -> openSheet());
        takes.setContentDescription("Recorded takes");
        card.addView(takes, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        showCard(null);
        ui.post(tick);
        return card;
    }

    private void toggleRecording() {
        if (recording != null) {
            finishRecording();
            return;
        }
        if (!audioRunning()) {
            toast("Start the audio output first (Setup): recording captures what the app plays.");
            return;
        }
        File root = Takes.root(activity);
        if (root.getUsableSpace() < MIN_FREE_BYTES) {
            toast("Not enough free storage to record (" + Takes.size(root.getUsableSpace()) + " left).");
            return;
        }
        long[] click = ClickSettings.state();
        double bpm = click[5] > 0 ? click[5] / 100.0 : 120;
        try {
            Takes.Take t = Takes.create(activity, host.kitPath(), host.kitName(), bpm);
            String err = NativeEngine.recStart(t.dir.getAbsolutePath(), 0);
            if (err != null) {
                Takes.delete(t);
                toast(err);
                return;
            }
            recording = t;
        } catch (IOException e) {
            toast("Couldn't start recording: " + e.getMessage());
        }
        showCard(null);
    }

    /** Stops the recording (if it hasn't ended by itself) and saves the take's details. */
    private void finishRecording() {
        if (recording == null) return;
        Takes.Take t = recording;
        recording = null;
        NativeEngine.recStop();
        double[] s = NativeEngine.recStatus();
        String msg = NativeEngine.recMessage();
        t.sampleRate = (int) s[1];
        t.frames = (long) s[2];
        Takes.Take onDisk = Takes.load(t.dir);
        if (t.frames <= 0 || onDisk == null) {
            Takes.delete(t);
            toast(msg.isEmpty() ? "Nothing was recorded." : msg);
        } else {
            try {
                t.save();
            } catch (IOException e) {
                msg += " Couldn't save the take's details: " + e.getMessage();
            }
            StringBuilder b = new StringBuilder("Saved " + t.name + " (" + Takes.time(t.seconds()) + ", "
                    + onDisk.parts().toLowerCase(Locale.ROOT) + ").");
            if (s[3] > 0) b.append(String.format(Locale.ROOT,
                    " %.1f s were lost because storage couldn't keep up.", s[3] / Math.max(1, s[1])));
            if (!msg.isEmpty()) b.append(' ').append(msg);
            toast(b.toString());
        }
        takeCount = -1;
        showCard(null);
        if (sheet != null && sheet.isShowing()) refreshList();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            double[] s = recording != null ? NativeEngine.recStatus() : null;
            if (recording != null && s[0] == 0) {
                // Ended by itself (output changed rate, length limit, write error).
                finishRecording();
            } else {
                showCard(s);
            }
            if (sheet != null && sheet.isShowing()) showPlayer();
            ui.postDelayed(this, 200);
        }
    };

    private void showCard(double[] s) {
        if (cardStatus == null) return;
        if (recording != null) {
            recButton.setText("■  Stop");
            recButton.setContentDescription("Stop recording");
            double secs = s != null && s[1] > 0 ? s[2] / s[1] : 0;
            StringBuilder b = new StringBuilder("● ").append(Takes.time(secs));
            if (s != null) {
                if (s[5] > 0) b.append(" · click");
                if (s[6] > 0) b.append(" · play-along");
                if (s[3] > 0) b.append(" · dropouts");
            }
            cardStatus.setText(b);
            cardStatus.setTextColor(Skin.SIGNAL);
            float peak = s != null ? (float) Math.max(s[4], Math.max(s[5], s[6])) : 0f;
            cardMeter.set(peakToMeter(peak));
            cardMeter.setVisibility(View.VISIBLE);
        } else {
            recButton.setText("●  Rec");
            recButton.setContentDescription("Start recording");
            cardStatus.setTextColor(Skin.INK);
            long[] p = NativeEngine.takeStatus();
            if (p[0] != 0 && p[1] != 0 && selected != null) {
                cardStatus.setText("▶ " + selected.name + "  " + Takes.time(p[3] / (double) Math.max(1, p[2])));
            } else {
                int n = takeCount < 0 ? (takeCount = Takes.list(activity).size()) : takeCount;
                cardStatus.setText(n == 0 ? "Ready" : n == 1 ? "Ready · 1 take" : "Ready · " + n + " takes");
            }
            cardMeter.setVisibility(View.GONE);
        }
    }

    /** Peak (linear) to a 0..1 meter over -48..0 dBFS. */
    private static float peakToMeter(float peak) {
        if (peak <= 0) return 0;
        double db = 20 * Math.log10(peak);
        return (float) Math.max(0, Math.min(1, (db + 48) / 48));
    }

    // ------------------------------------------------------------------ Takes sheet

    void openSheet() {
        if (sheet == null) buildSheet();
        refreshList();
        sheet.show();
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
        col.addView(Skin.heading(activity, "Takes", 20));

        // Player for the selected take.
        playerCard = Skin.column(activity, 8);
        playerCard.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1.5f, 8));
        playerCard.setPadding(Skin.dp(14), Skin.dp(12), Skin.dp(14), Skin.dp(12));
        playerTitle = Skin.text(activity, "", 15, Skin.semi, Skin.INK);
        Skin.ellipsize(playerTitle);
        playerCard.addView(playerTitle);
        playerSub = Skin.hint(activity, "");
        playerCard.addView(playerSub);
        LinearLayout transport = Skin.row(activity, 8);
        playButton = Skin.button(activity, "▶", v -> togglePlay());
        playButton.setContentDescription("Play or pause the take");
        transport.addView(playButton, new LinearLayout.LayoutParams(Skin.dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        playerSeek = new SeekBar(activity);
        Skin.seekBar(playerSeek);
        playerSeek.setMax(1000);
        playerSeek.setContentDescription("Position in the take");
        playerSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) showTime(progress / 1000.0);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                seeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                seeking = false;
                long[] p = NativeEngine.takeStatus();
                if (p[0] != 0) NativeEngine.takeSeek(Math.round(p[4] * (sb.getProgress() / 1000.0)));
            }
        });
        transport.addView(playerSeek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        playerTime = Skin.text(activity, "", 12, Skin.mono, Skin.INK);
        transport.addView(playerTime);
        playerCard.addView(transport);
        LinearLayout stems = Skin.row(activity, 4);
        for (int i = 0; i < stemBoxes.length; i++) {
            final int stem = i;
            CheckBox cb = new CheckBox(activity);
            cb.setText(Takes.STEM_NAMES[i]);
            cb.setChecked(true);
            cb.setOnCheckedChangeListener((b, on) -> NativeEngine.takeSetGain(stem, on ? 1f : 0f));
            stemBoxes[i] = cb;
            stems.addView(cb);
        }
        playerCard.addView(stems);
        playerCard.addView(Skin.hint(activity, "Ticked parts are heard, and go into a shared or saved WAV/FLAC."));
        LinearLayout actions = Skin.row(activity, 8);
        actions.addView(Skin.button(activity, "Share", v -> chooseFormat(false)), weight());
        actions.addView(Skin.button(activity, "Save to…", v -> chooseFormat(true)), weight());
        actions.addView(Skin.button(activity, "More", v -> moreActions()), weight());
        playerCard.addView(actions);
        col.addView(playerCard);

        listView = Skin.column(activity, 8);
        col.addView(listView);
        storageHint = Skin.hint(activity, "");
        col.addView(storageHint);

        Skin.styleTree(col);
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

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private void refreshList() {
        takeCount = -1;
        if (listView == null) return;
        listView.removeAllViews();
        List<Takes.Take> takes = Takes.list(activity);
        long total = 0;
        if (selected != null && !selected.dir.isDirectory()) select(null);
        for (Takes.Take t : takes) {
            if (recording != null && t.dir.equals(recording.dir)) continue;
            total += t.bytes();
            String sub = Takes.time(t.seconds()) + " · " + (t.kitName != null ? t.kitName : "no kit") + " · "
                    + t.parts().toLowerCase(Locale.ROOT);
            LinearLayout row = Skin.navRow(activity, (t.equals(selected) || (selected != null && selected.dir.equals(t.dir)) ? "▶ " : "") + t.name,
                    sub, false, v -> select(t));
            listView.addView(row);
        }
        if (takes.isEmpty() || (takes.size() == 1 && recording != null)) {
            listView.addView(Skin.hint(activity, "No takes yet. Press ● Rec on the Play tab, play, then ■ Stop."));
        }
        storageHint.setText(takes.isEmpty() ? "" : "Takes use " + Takes.size(total) + ". Stored in the app's own folder; "
                + "uninstalling the app deletes them, so share or save the ones you want to keep.");
        if (selected == null && !takes.isEmpty() && recording == null) select(takes.get(0));
        else showPlayer();
    }

    private void select(Takes.Take t) {
        if (t != null && selected != null && selected.dir.equals(t.dir)) return;
        NativeEngine.takeClose();
        loadedInPlayer = false;
        selected = t;
        if (t != null) {
            String err = NativeEngine.takeOpen(t.stemPaths());
            loadedInPlayer = err == null;
            if (err != null) toast(err);
            for (int i = 0; i < stemBoxes.length; i++) {
                stemBoxes[i].setVisibility(t.has(i) ? View.VISIBLE : View.GONE);
                NativeEngine.takeSetGain(i, stemBoxes[i].isChecked() ? 1f : 0f);
            }
        }
        if (listView != null) {
            // Redraw the selection marker.
            refreshListMarkersOnly();
        }
        showPlayer();
    }

    private void refreshListMarkersOnly() {
        List<Takes.Take> takes = Takes.list(activity);
        int idx = 0;
        for (Takes.Take t : takes) {
            if (recording != null && t.dir.equals(recording.dir)) continue;
            if (idx >= listView.getChildCount()) break;
            View row = listView.getChildAt(idx++);
            if (!(row instanceof LinearLayout)) continue;
            View texts = ((LinearLayout) row).getChildAt(0);
            if (!(texts instanceof LinearLayout)) continue;
            View title = ((LinearLayout) texts).getChildAt(0);
            if (title instanceof TextView)
                ((TextView) title).setText((selected != null && selected.dir.equals(t.dir) ? "▶ " : "") + t.name);
        }
    }

    private void showPlayer() {
        if (playerCard == null) return;
        if (selected == null) {
            playerCard.setVisibility(View.GONE);
            return;
        }
        playerCard.setVisibility(View.VISIBLE);
        playerTitle.setText(selected.name);
        StringBuilder sub = new StringBuilder();
        sub.append(selected.kitName != null ? selected.kitName : "No kit loaded");
        if (selected.renderedFrom != null) sub.append(" · re-rendered from ").append(selected.renderedFrom);
        sub.append(" · ").append(Takes.size(selected.bytes()));
        if (selected.sampleRate > 0) sub.append(" · ").append(selected.sampleRate / 1000.0).append(" kHz");
        playerSub.setText(sub);
        long[] p = NativeEngine.takeStatus();
        boolean playing = p[0] != 0 && p[1] != 0;
        playButton.setText(playing ? "❚❚" : "▶");
        if (!seeking && p[0] != 0 && p[4] > 0) {
            playerSeek.setProgress((int) Math.round(1000.0 * p[3] / p[4]));
            showTime(p[3] / (double) p[4]);
        } else if (!seeking) {
            playerSeek.setProgress(0);
            showTime(0);
        }
    }

    private void showTime(double fraction) {
        double len = selected != null ? selected.seconds() : 0;
        playerTime.setText(Takes.time(len * fraction) + " / " + Takes.time(len));
    }

    private void togglePlay() {
        if (selected == null) return;
        if (!loadedInPlayer) {
            String err = NativeEngine.takeOpen(selected.stemPaths());
            loadedInPlayer = err == null;
            if (err != null) {
                toast(err);
                return;
            }
        }
        long[] p = NativeEngine.takeStatus();
        if (p[1] != 0) {
            NativeEngine.takePause();
        } else {
            if (!audioRunning()) toast("The audio output is off, so nothing will be heard (start it in Setup).");
            NativeEngine.takePlay();
        }
        showPlayer();
    }

    // ------------------------------------------------------------------ share / save

    private void chooseFormat(boolean save) {
        if (selected == null) return;
        final Takes.Take t = selected;
        String[] names = t.hasEvents() ? FORMAT_NAMES : new String[] { FORMAT_NAMES[0], FORMAT_NAMES[1] };
        new AlertDialog.Builder(activity)
                .setTitle(save ? "Save “" + t.name + "” as" : "Share “" + t.name + "” as")
                .setItems(names, (d, which) -> {
                    if (save) startSave(t, which);
                    else export(t, which, file -> share(file));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private float[] gains() {
        float[] g = new float[3];
        for (int i = 0; i < 3; i++) g[i] = stemBoxes[i].isChecked() ? 1f : 0f;
        return g;
    }

    private interface Done {
        void run(File f);
    }

    /** Exports the take (with the ticked parts) into the share folder, then calls done on the UI thread. */
    private void export(Takes.Take t, int format, Done done) {
        File dir = Takes.shareDir(activity);
        String ext = format == FMT_MIDI ? ".mid" : format == FMT_FLAC ? ".flac" : ".wav";
        File out = new File(dir, t.fileBase() + ext);
        float[] g = gains();
        if (format != FMT_MIDI && g[0] + g[1] + g[2] == 0) {
            toast("Tick at least one part (drums, click or play-along) to export.");
            return;
        }
        Progress progress = new Progress(format == FMT_MIDI ? "Writing MIDI…" : "Exporting…");
        worker.execute(() -> {
            String err;
            if (format == FMT_MIDI) {
                err = NativeEngine.takeWriteMidi(t.dir.getAbsolutePath(), out.getAbsolutePath(),
                        Takes.kitToGm(eventsKit(t)), t.bpm > 0 ? t.bpm : 120, t.sampleRate);
            } else {
                err = NativeEngine.takeExport(t.dir.getAbsolutePath(), out.getAbsolutePath(),
                        format == FMT_FLAC ? 1 : 0, g);
            }
            ui.post(() -> {
                progress.dismiss();
                if (err != null) toast(err);
                else done.run(out);
            });
        });
    }

    /** The kit whose notes the take's events.bin holds. */
    private static String eventsKit(Takes.Take t) {
        File f = new File(t.dir, "events-kit.txt");
        if (f.isFile()) {
            try {
                String s = Takes.readText(f).trim();
                return s.isEmpty() ? null : s;
            } catch (IOException ignored) {
                // Fall back to the take's kit.
            }
        }
        return t.kitPath;
    }

    private void share(File f) {
        Uri uri = TakeShareProvider.uriFor(activity, f);
        String mime = f.getName().endsWith(".mid") ? "audio/midi" : f.getName().endsWith(".flac") ? "audio/flac" : "audio/wav";
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(mime);
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.putExtra(Intent.EXTRA_TITLE, f.getName());
        send.setClipData(ClipData.newRawUri(f.getName(), uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(Intent.createChooser(send, "Share " + f.getName()));
        } catch (Exception e) {
            toast("No app to share with: " + e.getMessage());
        }
    }

    private void startSave(Takes.Take t, int format) {
        pendingSaveTake = t;
        pendingSaveFormat = format;
        String ext = format == FMT_MIDI ? ".mid" : format == FMT_FLAC ? ".flac" : ".wav";
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(format == FMT_MIDI ? "audio/midi" : format == FMT_FLAC ? "audio/flac" : "audio/wav");
        i.putExtra(Intent.EXTRA_TITLE, t.fileBase() + ext);
        try {
            activity.startActivityForResult(i, REQ_SAVE);
        } catch (Exception e) {
            toast("No file picker available: " + e.getMessage());
        }
    }

    /** From MainActivity.onActivityResult. Returns true if it was ours. */
    boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_SAVE) return false;
        Takes.Take t = pendingSaveTake;
        pendingSaveTake = null;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null || t == null) return true;
        Uri dest = data.getData();
        export(t, pendingSaveFormat, file -> worker.execute(() -> {
            String err = null;
            try (InputStream in = new FileInputStream(file);
                 OutputStream out = activity.getContentResolver().openOutputStream(dest, "wt")) {
                if (out == null) throw new IOException("can't open the destination");
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            } catch (IOException e) {
                err = e.getMessage();
            }
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            final String e = err;
            ui.post(() -> toast(e == null ? "Saved " + file.getName() : "Saving failed: " + e));
        }));
        return true;
    }

    // ------------------------------------------------------------------ more

    private void moreActions() {
        if (selected == null) return;
        final Takes.Take t = selected;
        String kit = host.kitName();
        String rerender = "Re-render with " + (kit != null ? kit : "the loaded kit");
        String[] items = t.hasEvents() && host.kitPath() != null
                ? new String[] { rerender, "Rename", "Delete" } : new String[] { "Rename", "Delete" };
        new AlertDialog.Builder(activity)
                .setTitle(t.name)
                .setItems(items, (d, which) -> {
                    String item = items[which];
                    if (item.equals("Rename")) rename(t);
                    else if (item.equals("Delete")) confirmDelete(t);
                    else confirmRerender(t);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void rename(Takes.Take t) {
        EditText e = new EditText(activity);
        e.setText(t.name);
        e.setSelectAllOnFocus(true);
        e.setSingleLine(true);
        new AlertDialog.Builder(activity)
                .setTitle("Rename take")
                .setView(e)
                .setPositiveButton("Rename", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (n.isEmpty()) return;
                    t.name = n;
                    try {
                        t.save();
                    } catch (IOException ex) {
                        toast("Couldn't rename: " + ex.getMessage());
                    }
                    refreshList();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmDelete(Takes.Take t) {
        new AlertDialog.Builder(activity)
                .setTitle("Delete “" + t.name + "”?")
                .setMessage("Its audio and hits are removed from the phone. This can't be undone.")
                .setPositiveButton("Delete", (d, w) -> {
                    if (selected != null && selected.dir.equals(t.dir)) {
                        NativeEngine.takeClose();
                        loadedInPlayer = false;
                        selected = null;
                    }
                    Takes.delete(t);
                    refreshList();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmRerender(Takes.Take t) {
        final String kitPath = host.kitPath();
        final String kitName = host.kitName();
        if (kitPath == null) return;
        new AlertDialog.Builder(activity)
                .setTitle("Re-render “" + t.name + "”?")
                .setMessage("Plays the take's recorded hits through " + kitName + " with that kit's FX settings and "
                        + "saves the result as a new take. The click and play-along parts are kept; the original "
                        + "take stays as it is. Hits on pads this kit has no sound for stay silent.")
                .setPositiveButton("Re-render", (d, w) -> rerender(t, kitPath, kitName))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void rerender(Takes.Take src, String kitPath, String kitName) {
        final Takes.Take dst;
        try {
            dst = Takes.create(activity, kitPath, kitName, src.bpm);
        } catch (IOException e) {
            toast(e.getMessage());
            return;
        }
        dst.name = src.name + " · " + kitName;
        dst.renderedFrom = src.name;
        final String srcKit = eventsKit(src);
        Progress progress = new Progress("Re-rendering with " + kitName + "…");
        worker.execute(() -> {
            String err = NativeEngine.takeRerender(src.dir.getAbsolutePath(),
                    new File(dst.dir, Takes.STEM_FILES[0]).getAbsolutePath(), kitPath,
                    Takes.kitToKit(srcKit, kitPath), FxSettings.rerenderParams(prefs, kitPath),
                    FxSettings.rerenderImpulse(prefs, kitPath));
            if (err == null) {
                try {
                    for (int i = 1; i < Takes.STEM_FILES.length; i++)
                        if (src.has(i)) linkOrCopy(src.stem(i), dst.stem(i));
                    linkOrCopy(new File(src.dir, Takes.EVENTS), new File(dst.dir, Takes.EVENTS));
                    // events.bin still holds the original kit's notes.
                    Takes.writeText(new File(dst.dir, "events-kit.txt"), srcKit != null ? srcKit : "");
                    dst.sampleRate = src.sampleRate;
                    dst.frames = src.frames;
                    dst.save();
                } catch (IOException e) {
                    err = e.getMessage();
                }
            }
            final String e = err;
            ui.post(() -> {
                progress.dismiss();
                if (e != null) {
                    Takes.delete(dst);
                    toast("Re-render failed: " + e);
                } else {
                    toast("Saved " + dst.name);
                    selected = null;
                    refreshList();
                    select(Takes.load(dst.dir));
                }
            });
        });
    }

    private static void linkOrCopy(File from, File to) throws IOException {
        try {
            android.system.Os.link(from.getAbsolutePath(), to.getAbsolutePath());
            return;
        } catch (Exception ignored) {
            // Not supported on this storage: copy.
        }
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** A small modal progress dialog for exports and re-renders, with Cancel. */
    private final class Progress {
        private final AlertDialog dialog;
        private final Runnable update;

        Progress(String title) {
            TextView text = Skin.text(activity, "0%", 14, Skin.regular, Skin.INK);
            text.setPadding(Skin.dp(24), Skin.dp(12), Skin.dp(24), Skin.dp(4));
            dialog = new AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setView(text)
                    .setCancelable(false)
                    .setNegativeButton("Cancel", (d, w) -> NativeEngine.takeJobCancel())
                    .show();
            update = new Runnable() {
                @Override
                public void run() {
                    text.setText(Math.round(NativeEngine.takeJobProgress() * 100) + "%");
                    ui.postDelayed(this, 150);
                }
            };
            ui.post(update);
        }

        void dismiss() {
            ui.removeCallbacks(update);
            if (dialog.isShowing()) dialog.dismiss();
        }
    }

    private void toast(String s) {
        Toast.makeText(activity, s, Toast.LENGTH_LONG).show();
    }

    /** Called when the activity goes away: finishes a recording and stops playback. */
    void shutdown() {
        ui.removeCallbacks(tick);
        if (recording != null) finishRecording();
        NativeEngine.takeClose();
        worker.shutdown();
    }
}
