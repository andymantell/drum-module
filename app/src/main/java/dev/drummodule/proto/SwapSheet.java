package dev.drummodule.proto;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/**
 * Bottom sheet opened by long-pressing a pad on Play: lists every sound in the
 * loaded kit so the player can pick which one the pad plays. Tapping a sound
 * plays it and uses it at once; if another pad had it, the two trade.
 */
final class SwapSheet {
    interface Host {
        /** The kit's own note map (app note -> kit note), without swaps. */
        int[] kitDefaults();

        /** The player's swaps for the loaded kit; edited in place, then swapsChanged(). */
        TreeMap<Integer, Integer> kitSwaps();

        void swapsChanged();

        String kitName();

        /**
         * Synthesised hi-hat models the loaded kit can play (docs/synth-hihat.md):
         * {choice id, label}, the kit's own first when it has them.
         */
        String[][] synthHats();

        /** The model the loaded kit plays its hi-hat with, or null for its own recordings. */
        String synthHat();

        void setSynthHat(String assetName);
    }

    private final Activity activity;
    private final Host host;
    private final PadStageView.Pad pad;
    private final KitSwaps.Slot[] slots;
    private final boolean[] keys;
    private final String[] names;
    private int slot;
    private Dialog sheet;
    private LinearLayout slotRow, list;
    private TextView note;

    private SwapSheet(Activity activity, Host host, PadStageView.Pad pad, boolean[] keys, String[] samples) {
        this.activity = activity;
        this.host = host;
        this.pad = pad;
        this.slots = KitSwaps.slotsFor(pad.id);
        this.keys = keys;
        this.names = new String[128];
        for (int k = 0; k < 128; k++) {
            String n = samples != null ? KitSwaps.soundName(samples[k]) : "";
            names[k] = n.isEmpty() ? "Note " + k : n;
        }
    }

    /** Opens the sheet for a pad; returns null (and shows nothing) when the kit has no separate sounds. */
    static Dialog show(Activity activity, Host host, PadStageView.Pad pad) {
        boolean[] keys = NativeEngine.kitKeys();
        int count = 0;
        for (boolean k : keys) count += k ? 1 : 0;
        if (count == 0 || KitSwaps.slotsFor(pad.id).length == 0) return null;
        SwapSheet s = new SwapSheet(activity, host, pad, keys, NativeEngine.kitKeySamples());
        s.build();
        s.sheet.show();
        return s.sheet;
    }

    private void build() {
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

        LinearLayout top = Skin.row(activity, 8);
        LinearLayout titles = Skin.column(activity, 2);
        titles.addView(Skin.label(activity, "Sound for this pad"));
        titles.addView(Skin.heading(activity, pad.name, 20));
        top.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button reset = Skin.outline(new Button(activity));
        reset.setText("Kit default");
        reset.setOnClickListener(v -> {
            KitSwaps.reset(host.kitSwaps(), pad.id);
            host.swapsChanged();
            note.setText("Back to the kit's own sound.");
            refresh();
        });
        top.addView(reset);
        Button done = Skin.primary(new Button(activity));
        done.setText("Done");
        done.setOnClickListener(v -> sheet.dismiss());
        top.addView(done);
        col.addView(top);

        col.addView(Skin.hint(activity, "Tap a sound to hear it and use it. If another pad has it, the two swap. "
                + "Saved for " + host.kitName() + "."));

        if ("hh".equals(pad.id) && host.synthHats().length > 0) {
            LinearLayout synth = Skin.card(activity);
            synth.addView(Skin.hint(activity, "A synthesised hi-hat is rebuilt from measurements of a kit's hi-hat, so "
                    + "every pedal position is its own hat, from tight to fully open. Any kit can use any of them. "
                    + "A hybrid plays this kit's own recordings, reshaped the same way. "
                    + "The foot chick still plays the kit's sample."));
            android.widget.RadioGroup group = new android.widget.RadioGroup(activity);
            final String[][] hats = host.synthHats();
            final String current = host.synthHat();
            android.widget.RadioButton own = new android.widget.RadioButton(activity);
            own.setText("Kit's own hi-hat recordings");
            own.setId(View.generateViewId());
            group.addView(own);
            int checked = own.getId();
            final int[] ids = new int[hats.length];
            for (int i = 0; i < hats.length; i++) {
                android.widget.RadioButton rb = new android.widget.RadioButton(activity);
                rb.setText(hats[i][1]);
                rb.setId(ids[i] = View.generateViewId());
                group.addView(rb);
                if (hats[i][0].equals(current)) checked = ids[i];
            }
            group.check(checked);
            group.setOnCheckedChangeListener((g, id) -> {
                String pick = null, label = null;
                for (int i = 0; i < hats.length; i++) if (ids[i] == id) { pick = hats[i][0]; label = hats[i][1]; }
                host.setSynthHat(pick);
                note.setText(pick != null ? label + ": the sounds below are not used while it is on."
                        : "Back to the kit's hi-hat samples below.");
            });
            Skin.styleTree(group);
            synth.addView(group);
            col.addView(synth);
        }

        if (slots.length > 1) {
            slotRow = Skin.row(activity, 6);
            col.addView(slotRow);
        }
        note = Skin.text(activity, "", 12, Skin.mono, Skin.SIGNAL);
        col.addView(note);
        list = Skin.column(activity, 6);
        col.addView(list);
        refresh();

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(col);
        sheet.setContentView(scroll);
        sheet.setCanceledOnTouchOutside(true);
        Window w = sheet.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            w.setGravity(Gravity.BOTTOM);
            int maxH = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.8f);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            scroll.post(() -> {
                if (scroll.getHeight() > maxH) w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, maxH);
            });
        }
    }

    private int[] current() {
        return KitSwaps.apply(host.kitDefaults(), host.kitSwaps());
    }

    private void refresh() {
        note.setVisibility(note.getText().length() == 0 ? View.GONE : View.VISIBLE);
        int[] now = current();
        if (slotRow != null) {
            slotRow.removeAllViews();
            for (int i = 0; i < slots.length; i++) {
                final int idx = i;
                Button b = new Button(activity);
                b.setText(slots[i].name);
                if (i == slot) Skin.primary(b);
                else Skin.secondary(b);
                b.setOnClickListener(v -> {
                    slot = idx;
                    note.setText("");
                    refresh();
                });
                slotRow.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
        }
        list.removeAllViews();
        int playing = now[slots[slot].appNote];
        List<Integer> likely = new ArrayList<>(), other = new ArrayList<>();
        for (int k = 0; k < 128; k++) {
            if (!keys[k]) continue;
            if (looksLike(pad.id, names[k]) || k == playing) likely.add(k);
            else other.add(k);
        }
        if (likely.isEmpty() || other.isEmpty()) {
            likely.addAll(other);
            other.clear();
            java.util.Collections.sort(likely);
            for (int k : likely) list.addView(row(k, playing, now));
        } else {
            list.addView(Skin.label(activity, "Likely " + pad.name.toLowerCase(Locale.ROOT) + " sounds"));
            for (int k : likely) list.addView(row(k, playing, now));
            list.addView(Skin.label(activity, "Everything else in the kit"));
            for (int k : other) list.addView(row(k, playing, now));
        }
    }

    private View row(int key, int playing, int[] now) {
        boolean on = key == playing;
        LinearLayout r = Skin.row(activity, 10);
        r.setPadding(Skin.dp(14), Skin.dp(10), Skin.dp(14), Skin.dp(10));
        r.setMinimumHeight(Skin.dp(52));
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        bg.addState(new int[] { android.R.attr.state_pressed }, Skin.rounded(Skin.WELL, Skin.RULE, 1.5f, 8));
        bg.addState(new int[] {}, Skin.rounded(Skin.CARD, on ? Skin.SIGNAL : Skin.RULE, on ? 2.5f : 1, 8));
        r.setBackground(bg);
        r.setClickable(true);
        LinearLayout texts = Skin.column(activity, 2);
        TextView n = Skin.text(activity, names[key], 14, Skin.semi, Skin.INK);
        Skin.ellipsize(n);
        texts.addView(n);
        String where = usedBy(key, now);
        texts.addView(Skin.text(activity, "NOTE " + key + (where.isEmpty() ? "" : " · " + where), 10,
                Skin.mono, Skin.MUTED));
        r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (on) r.addView(Skin.text(activity, "PLAYING", 10, Skin.mono, Skin.SIGNAL));
        r.setContentDescription(names[key] + ", note " + key + (on ? ", playing on this pad" : ""));
        r.setOnClickListener(v -> pick(key));
        return r;
    }

    private void pick(int key) {
        NativeEngine.testHit(key, 100);
        KitSwaps.Slot s = slots[slot];
        KitSwaps.Slot traded = KitSwaps.choose(host.kitSwaps(), host.kitDefaults(), s.appNote, key);
        host.swapsChanged();
        note.setText(traded == null ? "" : "Swapped: " + padName(traded) + " has this pad's old sound now.");
        refresh();
    }

    /** Which other slots play this kit note, e.g. "ON CRASH 2". */
    private String usedBy(int key, int[] now) {
        StringBuilder sb = new StringBuilder();
        KitSwaps.Slot mine = slots[slot];
        for (KitSwaps.Slot s : KitSwaps.SLOTS) {
            if (s == mine || now[s.appNote] != key) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(padName(s).toUpperCase(Locale.ROOT));
        }
        return sb.length() == 0 ? "" : "ON " + sb;
    }

    private static String padName(KitSwaps.Slot s) {
        String padName = s.padId;
        for (PadStageView.Pad p : PadStageView.PADS) if (p.id.equals(s.padId)) padName = p.name;
        if (KitSwaps.slotsFor(s.padId).length == 1 || s.name.equals(padName)) return padName;
        return padName + " " + s.name.toLowerCase(Locale.ROOT);
    }

    // Words in sample names that suggest each pad's kind of sound.
    private static final String[][] WORDS = {
            { "kick", "kick", "bass", "bd", "kik", "bassdrum" },
            { "snare", "snare", "snr", "sn", "rim", "rimshot", "stick", "xstick", "ss", "side" },
            { "tom1", "tom", "toms", "floor", "ft", "tm" },
            { "tom2", "tom", "toms", "floor", "ft", "tm" },
            { "floor", "tom", "toms", "floor", "ft", "tm" },
            { "hh", "hat", "hats", "hh", "hihat", "chh", "ohh" },
            { "pedal", "hat", "hh", "hihat", "foot", "pedal", "chick", "phh" },
            { "crash", "crash", "china", "splash", "cr", "stack", "cymbal", "cym" },
            { "crash2", "crash", "china", "splash", "cr", "stack", "cymbal", "cym" },
            { "ride", "ride", "bell", "rd", "cymbal", "cym" },
    };

    static boolean looksLike(String padId, String name) {
        String l = name.toLowerCase(Locale.ROOT);
        String[] tokens = l.split("[^a-z]+");
        for (String[] w : WORDS) {
            if (!w[0].equals(padId)) continue;
            for (int i = 1; i < w.length; i++) {
                String word = w[i];
                if (word.length() >= 4 ? l.contains(word) : java.util.Arrays.asList(tokens).contains(word)) return true;
            }
        }
        return false;
    }
}
