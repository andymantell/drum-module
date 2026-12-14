package dev.drummodule.proto;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Loops tab: drum loops played through the loaded kit (so kit, mixer and
 * reverb changes are heard on them), at the click's tempo, carrying on while
 * other tabs are open. Loop mode repeats one groove; Song mode plays a song
 * form (sections with bar counts and a groove each). Fills and crashes are
 * added by LoopArranger. Also the Loop card on the Play tab.
 */
final class LoopsTab {
    private static final int CHIP_EDGE = 0xFF8E9299;

    private final Context ctx;
    private final LoopSettings settings;
    private final ClickTab clickTab;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private int seqCounter;
    private final Map<Integer, LoopArranger.Built> built = new HashMap<>();
    private LoopArranger.Built current;

    // Views
    private TextView nowTitle, nowSub, bpmText, dynValue;
    private SeekBar tempoBar;
    private LinearLayout beatDots, barStrip;
    private final List<Button> playButtons = new ArrayList<>();
    private final List<Button> modeChips = new ArrayList<>(), fillChips = new ArrayList<>(), lengthChips = new ArrayList<>();
    private LinearLayout loopPage, songPage, sectionList;
    private final Map<String, LinearLayout> grooveRows = new HashMap<>();
    private View fillIntoRow, crashSectionRow;
    private TextView quickTitle, quickSub;

    private boolean visible, ticking;
    private String shownKey = "";

    LoopsTab(Context ctx, LoopSettings settings, ClickTab clickTab) {
        this.ctx = ctx;
        this.settings = settings;
        this.clickTab = clickTab;
    }

    /** Pushes the saved loop to the engine (call once at start-up). */
    void applyAll() {
        NativeEngine.loopSetDynamics(settings.dynamics / 100f);
        NativeEngine.loopSetClickAlong(settings.clickAlong);
        push(LoopPlayer.NEXT_BAR_FROM_START);
    }

    // ------------------------------------------------------------------ kit notes

    /**
     * Fallbacks when the kit has no sample on a note: same drum first (rim
     * click -> snare, bell -> ride), then a neighbour. -1 ends a list.
     */
    private static final int[][] FALLBACKS = {
            { 36, 35 }, { 38, 40 }, { 37, 38 }, { 39, 38 }, { 40, 38 },
            { 42, 44, 46 }, { 46, 42 }, { 44 }, { 51, 59, 53, 42 }, { 53, 51 }, { 59, 51 },
            { 49, 57, 55 }, { 57, 49, 55 }, { 55, 49, 57 },
            { 48, 50, 47, 45 }, { 45, 47, 48, 43 }, { 43, 41, 45 }, { 41, 43 }, { 47, 45, 48 }, { 50, 48 },
    };

    /**
     * The loop's note table for a kit: app (GM) note -> the kit's own note
     * (kitNoteMap), using a fallback when the kit has no sample there.
     * keys == null means unknown (play the mapped note as is). 255 = silent.
     */
    static byte[] noteMapFor(boolean[] keys, int[] kitNoteMap) {
        byte[] out = new byte[128];
        for (int n = 0; n < 128; n++) out[n] = (byte) mapped(kitNoteMap, n);
        if (keys == null) return out;
        for (int n = 0; n < 128; n++) {
            int[] chain = null;
            for (int[] c : FALLBACKS) if (c[0] == n) chain = c;
            if (chain == null) chain = new int[] { n };
            int pick = 255;
            for (int cand : chain) {
                int k = mapped(kitNoteMap, cand);
                if (k >= 0 && k < keys.length && keys[k]) {
                    pick = k;
                    break;
                }
            }
            out[n] = (byte) pick;
        }
        return out;
    }

    private static int mapped(int[] kitNoteMap, int n) {
        return kitNoteMap != null && n < kitNoteMap.length ? kitNoteMap[n] : n;
    }

    void onKit(boolean[] keys, int[] kitNoteMap) {
        NativeEngine.loopSetNoteMap(noteMapFor(keys, kitNoteMap));
    }

    // ------------------------------------------------------------------ sequence

    private void push(int how) {
        LoopArranger.Built b = settings.mode == LoopSettings.MODE_SONG
                ? LoopArranger.song(settings.sections, settings.options)
                : LoopArranger.loop(Grooves.byIdOrDefault(settings.grooveId), settings.options);
        int id = ++seqCounter;
        built.put(id, b);
        // Keep only the last few (the engine may still be playing the one before).
        built.keySet().removeIf(k -> k < id - 4);
        current = b;
        NativeEngine.loopSetSequence(b.beats, b.notes, b.velocities, b.lengthBeats, b.beatsPerBar, b.repeat, id, how);
        settings.save();
        refresh(true);
    }

    private boolean running() {
        return NativeEngine.loopState()[0] != 0;
    }

    private void toggle() {
        if (running()) {
            NativeEngine.loopStop();
        } else {
            LoopArranger.Built b = current;
            if (settings.clickAlong && b != null) {
                // The click counts the loop's beats: 3/4 or 4/4 (12/8 clicks dotted quarters).
                int want = b.beatsPerBar == 3 ? 1 : 0;
                if (clickTab.settings().beatsPerBar() != b.beatsPerBar) clickTab.settings().setSignature(want);
            }
            NativeEngine.loopSetClickAlong(settings.clickAlong);
            NativeEngine.loopStart();
        }
        clickTab.startTicking();
        startTicking();
    }

    // ------------------------------------------------------------------ page

    void buildPage(LinearLayout col) {
        // Now playing + transport.
        LinearLayout now = Skin.card(ctx);
        now.addView(Skin.label(ctx, "Now playing"));
        nowTitle = Skin.heading(ctx, "", 20);
        Skin.ellipsize(nowTitle);
        now.addView(nowTitle);
        nowSub = Skin.hint(ctx, "");
        now.addView(nowSub);
        barStrip = Skin.row(ctx, 3);
        now.addView(barStrip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(6)));
        beatDots = Skin.row(ctx, 8);
        beatDots.setMinimumHeight(Skin.dp(20));
        now.addView(beatDots);
        LinearLayout actions = Skin.row(ctx, 10);
        Button play = Skin.primary(new Button(ctx));
        play.setMinHeight(Skin.dp(52));
        play.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        play.setOnClickListener(v -> toggle());
        playButtons.add(play);
        actions.addView(play, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        now.addView(actions);
        col.addView(now);

        // Tempo (shared with the click).
        LinearLayout tempo = Skin.row(ctx, 8);
        tempo.addView(smallButton("−", "Slower", v -> setBpm(clickTab.settings().bpm - 1)));
        LinearLayout mid = Skin.column(ctx, 0);
        mid.setGravity(Gravity.CENTER_HORIZONTAL);
        bpmText = Skin.text(ctx, "", 40, Skin.heavy, Skin.INK);
        bpmText.setIncludeFontPadding(false);
        bpmText.setGravity(Gravity.CENTER);
        mid.addView(bpmText);
        TextView bpmLabel = Skin.label(ctx, "BPM · same as the click");
        bpmLabel.setGravity(Gravity.CENTER);
        mid.addView(bpmLabel);
        tempo.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tempo.addView(smallButton("+", "Faster", v -> setBpm(clickTab.settings().bpm + 1)));
        col.addView(tempo);
        tempoBar = new SeekBar(ctx);
        tempoBar.setContentDescription("Tempo");
        tempoBar.setMax(ClickSettings.MAX_BPM - ClickSettings.MIN_BPM);
        Skin.seekBar(tempoBar);
        tempoBar.setOnSeekBarChangeListener(new Seek() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) setBpm(ClickSettings.MIN_BPM + p);
            }
        });
        col.addView(tempoBar);

        col.addView(switchRow("Click along", "The click starts and stops with the loop", settings.clickAlong, on -> {
            settings.clickAlong = on;
            NativeEngine.loopSetClickAlong(on);
            settings.save();
        }));

        LinearLayout dyn = Skin.row(ctx, 8);
        dyn.addView(Skin.text(ctx, "Dynamics", 13, Skin.regular, Skin.BODY2),
                new LinearLayout.LayoutParams(Skin.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar dynBar = new SeekBar(ctx);
        dynBar.setContentDescription("Loop dynamics, soft to hard");
        dynBar.setMax(80);
        dynBar.setProgress(settings.dynamics - 50);
        Skin.seekBar(dynBar);
        dynValue = Skin.text(ctx, dynLabel(settings.dynamics), 12, Skin.regular, Skin.INK);
        dynValue.setGravity(Gravity.END);
        dynBar.setOnSeekBarChangeListener(new Seek() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (!fromUser) return;
                settings.dynamics = 50 + p;
                NativeEngine.loopSetDynamics(settings.dynamics / 100f);
                dynValue.setText(dynLabel(settings.dynamics));
                settings.save();
            }
        });
        dyn.addView(dynBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        dyn.addView(dynValue, new LinearLayout.LayoutParams(Skin.dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(dyn);

        // Loop | Song
        col.addView(chipRow("Mode", new String[] { "Loop one groove", "Song form" }, modeChips, i -> {
            if (settings.mode == i) return;
            settings.mode = i;
            showMode();
            push(LoopPlayer.NEXT_BAR_FROM_START);
        }));

        loopPage = Skin.column(ctx, 14);
        buildGrooveList(loopPage);
        col.addView(loopPage);
        songPage = Skin.column(ctx, 10);
        buildSongPage(songPage);
        col.addView(songPage);

        col.addView(buildFillsCard());
        col.addView(Skin.hint(ctx, "Loops play through the loaded kit, mixer and effects, so changing any of "
                + "them is heard straight away. They keep going on other tabs and in the background. "
                + "Grooves and fills were written for this app."));
        showMode();
        refresh(true);
    }

    private void buildGrooveList(LinearLayout parent) {
        for (String style : Grooves.styles()) {
            LinearLayout group = Skin.column(ctx, 6);
            group.addView(Skin.label(ctx, style));
            for (Grooves.Groove g : Grooves.ALL) {
                if (!g.style.equals(style)) continue;
                LinearLayout r = Skin.row(ctx, 10);
                r.setPadding(Skin.dp(14), Skin.dp(10), Skin.dp(14), Skin.dp(10));
                r.setMinimumHeight(Skin.dp(52));
                r.setClickable(true);
                r.setContentDescription(g.title());
                LinearLayout texts = Skin.column(ctx, 2);
                texts.addView(Skin.text(ctx, g.name, 14, Skin.semi, Skin.INK));
                texts.addView(Skin.hint(ctx, g.feel));
                r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView bpm = Skin.text(ctx, meter(g) + "\n~" + g.bpm, 11, Skin.mono, Skin.MUTED);
                bpm.setGravity(Gravity.END);
                bpm.setContentDescription("Suggested " + g.bpm + " BPM. Tap twice to use it.");
                r.addView(bpm);
                r.setOnClickListener(v -> {
                    if (g.id.equals(settings.grooveId)) {
                        setBpm(g.bpm); // second tap on the chosen groove: its usual tempo
                        return;
                    }
                    settings.grooveId = g.id;
                    push(LoopPlayer.NEXT_BAR_FROM_START);
                });
                grooveRows.put(g.id, r);
                group.addView(r);
            }
            parent.addView(group);
        }
        parent.addView(Skin.hint(ctx, "Tap a groove to switch at the next bar line. Tap it again to use its "
                + "usual tempo."));
    }

    private static String meter(Grooves.Groove g) {
        if (g.beatsPerBar == 3) return g.stepsPerBeat == 3 ? "3/4 swing" : "3/4";
        return g.stepsPerBeat == 3 ? "12/8" : "4/4";
    }

    private void buildSongPage(LinearLayout parent) {
        LinearLayout templates = Skin.column(ctx, 6);
        templates.addView(Skin.label(ctx, "Start from"));
        LinearLayout r1 = Skin.row(ctx, 6), r2 = Skin.row(ctx, 6);
        for (int i = 0; i < LoopArranger.TEMPLATE_NAMES.length; i++) {
            final int idx = i;
            Button b = chip(LoopArranger.TEMPLATE_NAMES[i], v -> {
                settings.sections = LoopArranger.template(idx);
                rebuildSections();
                push(LoopPlayer.NEXT_BAR_FROM_START);
            });
            chipState(b, false);
            (i < 2 ? r1 : r2).addView(b);
        }
        templates.addView(r1);
        templates.addView(r2);
        parent.addView(templates);

        parent.addView(Skin.label(ctx, "Sections, in order"));
        sectionList = Skin.column(ctx, 8);
        parent.addView(sectionList);
        Button add = Skin.button(ctx, "+ Add section", v -> {
            LoopArranger.Section last = settings.sections.isEmpty() ? null
                    : settings.sections.get(settings.sections.size() - 1);
            settings.sections.add(last != null ? last.copy() : new LoopArranger.Section("Verse", 8, settings.grooveId));
            rebuildSections();
            push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
        });
        parent.addView(add);
        parent.addView(switchRow("Repeat the song", "Off: ends with a final hit after the last section",
                settings.options.repeat, on -> {
                    settings.options.repeat = on;
                    push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
                }));
        rebuildSections();
    }

    private void rebuildSections() {
        sectionList.removeAllViews();
        List<LoopArranger.Section> list = settings.sections;
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            LoopArranger.Section s = list.get(i);
            LinearLayout card = Skin.column(ctx, 6);
            card.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
            card.setPadding(Skin.dp(12), Skin.dp(10), Skin.dp(12), Skin.dp(10));
            card.setTag("section" + i);

            LinearLayout top = Skin.row(ctx, 6);
            TextView num = Skin.text(ctx, String.format(Locale.ROOT, "%02d", i + 1), 11, Skin.mono, Skin.MUTED);
            top.addView(num);
            Button name = pickButton(s.name, v -> pick("Section", LoopArranger.SECTION_NAMES, n -> {
                s.name = LoopArranger.SECTION_NAMES[n];
                rebuildSections();
                push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
            }));
            top.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            top.addView(tinyButton("−", "Fewer bars", v -> setBars(s, s.bars - (s.bars > 4 ? 2 : 1))));
            TextView bars = Skin.text(ctx, s.bars + (s.bars == 1 ? " bar" : " bars"), 13, Skin.semi, Skin.INK);
            bars.setGravity(Gravity.CENTER);
            top.addView(bars, new LinearLayout.LayoutParams(Skin.dp(58), ViewGroup.LayoutParams.WRAP_CONTENT));
            top.addView(tinyButton("+", "More bars", v -> setBars(s, s.bars + (s.bars >= 4 ? 2 : 1))));
            card.addView(top);

            LinearLayout bottom = Skin.row(ctx, 6);
            Grooves.Groove g = Grooves.byIdOrDefault(s.grooveId);
            Button groove = pickButton(g.title(), v -> {
                String[] names = new String[Grooves.ALL.size()];
                for (int k = 0; k < names.length; k++) names[k] = Grooves.ALL.get(k).title();
                pick("Groove for " + s.name, names, n -> {
                    s.grooveId = Grooves.ALL.get(n).id;
                    rebuildSections();
                    push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
                });
            });
            bottom.addView(groove, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            Button up = tinyButton("↑", "Move up", v -> {
                if (idx == 0) return;
                list.add(idx - 1, list.remove(idx));
                rebuildSections();
                push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
            });
            up.setEnabled(idx > 0);
            bottom.addView(up);
            Button del = tinyButton("✕", "Remove section", v -> {
                if (list.size() <= 1) return;
                list.remove(idx);
                rebuildSections();
                push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
            });
            del.setEnabled(list.size() > 1);
            bottom.addView(del);
            card.addView(bottom);
            sectionList.addView(card);
        }
        int total = 0;
        for (LoopArranger.Section s : list) total += s.bars;
        TextView sum = Skin.hint(ctx, list.size() + " sections · " + total + " bars");
        sectionList.addView(sum);
    }

    private void setBars(LoopArranger.Section s, int bars) {
        s.bars = Math.max(1, Math.min(64, bars));
        rebuildSections();
        push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
    }

    private View buildFillsCard() {
        LinearLayout card = Skin.card(ctx);
        card.addView(Skin.heading(ctx, "Fills and crashes", 17));
        String[] every = new String[LoopSettings.FILL_EVERY.length];
        for (int i = 0; i < every.length; i++) every[i] = LoopSettings.FILL_EVERY[i] == 0 ? "Off" : String.valueOf(LoopSettings.FILL_EVERY[i]);
        card.addView(chipRow("Fill every (bars)", every, fillChips, i -> {
            settings.options.fillEvery = LoopSettings.FILL_EVERY[i];
            showChoices();
            push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
        }));
        card.addView(chipRow("Fill length", new String[] { "Short", "Whole bar", "Mixed" }, lengthChips, i -> {
            settings.options.fillLength = i;
            showChoices();
            push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
        }));
        fillIntoRow = switchRow("Fill into each new section", "Song form: the last bar of a section is a fill",
                settings.options.fillIntoSection, on -> {
                    settings.options.fillIntoSection = on;
                    push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
                });
        card.addView(fillIntoRow);
        crashSectionRow = switchRow("Crash on each new section", "Song form: crash and kick on beat 1",
                settings.options.crashOnSection, on -> {
                    settings.options.crashOnSection = on;
                    push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
                });
        card.addView(crashSectionRow);
        card.addView(switchRow("Crash after each fill", null, settings.options.crashAfterFill, on -> {
            settings.options.crashAfterFill = on;
            push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
        }));
        card.addView(switchRow("Humanise", "Tiny timing and velocity changes, less like a machine",
                settings.options.humanize, on -> {
                    settings.options.humanize = on;
                    push(LoopPlayer.NEXT_BAR_KEEP_PLACE);
                }));
        showChoices();
        return card;
    }

    private void showMode() {
        for (int i = 0; i < modeChips.size(); i++) chipState(modeChips.get(i), i == settings.mode);
        boolean song = settings.mode == LoopSettings.MODE_SONG;
        if (loopPage != null) loopPage.setVisibility(song ? View.GONE : View.VISIBLE);
        if (songPage != null) songPage.setVisibility(song ? View.VISIBLE : View.GONE);
        if (fillIntoRow != null) fillIntoRow.setVisibility(song ? View.VISIBLE : View.GONE);
        if (crashSectionRow != null) crashSectionRow.setVisibility(song ? View.VISIBLE : View.GONE);
    }

    private void showChoices() {
        for (int i = 0; i < fillChips.size(); i++)
            chipState(fillChips.get(i), LoopSettings.FILL_EVERY[i] == settings.options.fillEvery);
        for (int i = 0; i < lengthChips.size(); i++) chipState(lengthChips.get(i), i == settings.options.fillLength);
    }

    // ------------------------------------------------------------------ Play tab card

    /** The Loop card on the Play tab: what is playing, and start/stop. */
    View buildQuickCard(Runnable openTab) {
        LinearLayout card = Skin.row(ctx, 12);
        card.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
        card.setPadding(Skin.dp(12), Skin.dp(10), Skin.dp(12), Skin.dp(10));
        LinearLayout texts = Skin.column(ctx, 1);
        texts.addView(Skin.label(ctx, "Loop"));
        quickTitle = Skin.text(ctx, "", 14, Skin.semi, Skin.INK);
        Skin.ellipsize(quickTitle);
        texts.addView(quickTitle);
        quickSub = Skin.hint(ctx, "");
        Skin.ellipsize(quickSub);
        texts.addView(quickSub);
        texts.setClickable(true);
        texts.setContentDescription("Drum loop. Opens the Loops tab.");
        texts.setOnClickListener(v -> openTab.run());
        card.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button play = Skin.primary(new Button(ctx));
        play.setMinHeight(Skin.dp(40));
        play.setMinimumHeight(Skin.dp(40));
        play.setOnClickListener(v -> toggle());
        playButtons.add(play);
        card.addView(play, new LinearLayout.LayoutParams(Skin.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));
        refresh(true);
        return card;
    }

    // ------------------------------------------------------------------ live state

    void setVisible(boolean on) {
        visible = on;
        if (on) {
            refresh(true);
            startTicking();
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            boolean run = refresh(false);
            if (run || visible) {
                ui.postDelayed(this, 40);
            } else {
                ticking = false;
            }
        }
    };

    void startTicking() {
        if (ticking) return;
        ticking = true;
        ui.postDelayed(tick, 40);
    }

    void shutdown() {
        ui.removeCallbacks(tick);
        ticking = false;
    }

    /** Updates the display. Returns true while the loop runs. */
    private boolean refresh(boolean force) {
        double[] st = NativeEngine.loopState();
        boolean running = st[0] != 0;
        LoopArranger.Built b = built.get((int) st[2]);
        if (b == null) b = current;
        double beat = running ? st[1] : -1;
        String title, sub;
        int bpb = b != null ? b.beatsPerBar : 4, beatInBar = -1, barInSpan = 0, spanBars = 1;
        LoopArranger.Span span = b != null ? b.spanAt(Math.max(0, beat)) : null;
        if (span != null) bpb = span.beatsPerBar;
        if (running && span != null) {
            double rel = beat - span.startBeat;
            barInSpan = (int) Math.floor(rel / span.beatsPerBar + 1e-6);
            barInSpan = Math.max(0, Math.min(span.bars - 1, barInSpan));
            beatInBar = (int) Math.floor(rel - barInSpan * span.beatsPerBar + 1e-6);
            spanBars = span.bars;
        } else if (span != null) {
            spanBars = span.bars;
        }
        if (settings.mode == LoopSettings.MODE_SONG && span != null) {
            title = span.name + " · " + span.grooveTitle;
            sub = running ? String.format(Locale.ROOT, "Bar %d of %d · %d sections", barInSpan + 1, span.bars,
                    settings.sections.size()) : settings.sections.size() + " sections · stopped";
        } else {
            Grooves.Groove g = Grooves.byIdOrDefault(settings.grooveId);
            title = g.title();
            sub = running ? String.format(Locale.ROOT, "Bar %d of %d%s", barInSpan + 1, spanBars,
                    settings.options.fillEvery > 0 ? " · fill on the last" : "") : "Stopped";
        }
        int bpm = clickTab.settings().bpm;
        String key = running + "|" + title + "|" + sub + "|" + beatInBar + "|" + bpm + "|" + bpb;
        if (!force && key.equals(shownKey)) return running;
        shownKey = key;
        if (nowTitle != null) {
            nowTitle.setText(title);
            nowSub.setText(sub);
            bpmText.setText(String.valueOf(bpm));
            tempoBar.setProgress(bpm - ClickSettings.MIN_BPM);
            showDots(bpb, beatInBar);
            showBarStrip(spanBars, running ? barInSpan : -1);
            for (Map.Entry<String, LinearLayout> e : grooveRows.entrySet()) {
                boolean on = e.getKey().equals(settings.grooveId);
                e.getValue().setBackground(on ? Skin.rounded(Skin.CARD, Skin.INK, 2, 8) : Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
                e.getValue().setSelected(on);
            }
        }
        if (quickTitle != null) {
            quickTitle.setText(title);
            quickSub.setText(running ? sub + " · " + bpm + " BPM" : "Stopped · " + bpm + " BPM");
        }
        for (Button p : playButtons) {
            p.setText(running ? "Stop" : "Play");
            if (running) p.setBackground(Skin.rounded(Skin.SIGNAL, 0, 0, 6));
            else Skin.primary(p);
            p.setTextColor(running ? 0xFFFFFFFF : Skin.PAPER);
        }
        return running;
    }

    private void showDots(int beats, int lit) {
        if (beatDots.getChildCount() != beats) {
            beatDots.removeAllViews();
            for (int i = 0; i < beats; i++) {
                View dot = new View(ctx);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setStroke(Skin.dp(2), i == 0 ? Skin.SIGNAL : CHIP_EDGE);
                dot.setBackground(d);
                int size = Skin.dp(i == 0 ? 18 : 14);
                beatDots.addView(dot, new LinearLayout.LayoutParams(size, size));
            }
        }
        for (int i = 0; i < beats; i++) {
            GradientDrawable d = (GradientDrawable) beatDots.getChildAt(i).getBackground();
            d.setColor(i == lit ? (i == 0 ? Skin.SIGNAL : Skin.INK) : 0);
        }
    }

    private void showBarStrip(int bars, int at) {
        int n = Math.min(bars, 32);
        if (barStrip.getChildCount() != n) {
            barStrip.removeAllViews();
            for (int i = 0; i < n; i++) {
                View v = new View(ctx);
                v.setBackground(Skin.rounded(Skin.TRACK, 0, 0, 2));
                barStrip.addView(v, new LinearLayout.LayoutParams(0, Skin.dp(6), 1));
            }
        }
        int litTo = bars > 32 && at >= 0 ? at * 32 / bars : at;
        for (int i = 0; i < n; i++) {
            ((GradientDrawable) barStrip.getChildAt(i).getBackground())
                    .setColor(at >= 0 && i <= litTo ? (i == litTo ? Skin.SIGNAL : Skin.INK) : Skin.TRACK);
        }
    }

    private void setBpm(int bpm) {
        clickTab.applyTempo(bpm);
        refresh(true);
    }

    private static String dynLabel(int pct) {
        return pct < 80 ? "Soft" : pct > 115 ? "Hard" : "Medium";
    }

    // ------------------------------------------------------------------ widgets

    private interface IntPick {
        void pick(int i);
    }

    private interface BoolSet {
        void set(boolean on);
    }

    private void pick(String title, String[] items, IntPick p) {
        new AlertDialog.Builder(ctx).setTitle(title).setItems(items, (d, which) -> p.pick(which)).show();
    }

    private View chipRow(String label, String[] items, List<Button> out, IntPick pick) {
        LinearLayout l = Skin.column(ctx, 6);
        l.addView(Skin.label(ctx, label));
        LinearLayout r = Skin.row(ctx, 6);
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            Button b = chip(items[i], v -> pick.pick(idx));
            out.add(b);
            r.addView(b);
        }
        l.addView(r);
        return l;
    }

    private Button chip(String text, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTypeface(Skin.semi);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setMinHeight(Skin.dp(40));
        b.setMinimumHeight(Skin.dp(40));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(Skin.dp(12), 0, Skin.dp(12), 0);
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        return b;
    }

    private static void chipState(Button b, boolean on) {
        b.setBackground(on ? Skin.rounded(Skin.INK, Skin.INK, 1.5f, 6) : Skin.rounded(0, CHIP_EDGE, 1.5f, 6));
        b.setTextColor(on ? Skin.PAPER : Skin.INK);
        b.setSelected(on);
    }

    private Button pickButton(String text, View.OnClickListener l) {
        Button b = Skin.outline(new Button(ctx));
        b.setText(text + "  ▾");
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setMinHeight(Skin.dp(40));
        b.setMinimumHeight(Skin.dp(40));
        b.setOnClickListener(l);
        return b;
    }

    private Button tinyButton(String text, String description, View.OnClickListener l) {
        Button b = Skin.button(ctx, text, l);
        b.setContentDescription(description);
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(Skin.dp(40));
        b.setMinimumHeight(Skin.dp(40));
        b.setLayoutParams(new LinearLayout.LayoutParams(Skin.dp(40), Skin.dp(40)));
        return b;
    }

    private Button smallButton(String text, String description, View.OnClickListener l) {
        Button b = Skin.button(ctx, text, l);
        b.setContentDescription(description);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        b.setPadding(0, 0, 0, 0);
        b.setLayoutParams(new LinearLayout.LayoutParams(Skin.dp(52), Skin.dp(52)));
        return b;
    }

    private View switchRow(String title, String sub, boolean checked, BoolSet set) {
        LinearLayout row = Skin.row(ctx, 12);
        row.setPadding(0, Skin.dp(4), 0, Skin.dp(4));
        LinearLayout texts = Skin.column(ctx, 1);
        texts.addView(Skin.text(ctx, title, 14, Skin.semi, Skin.INK));
        if (sub != null) texts.addView(Skin.hint(ctx, sub));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(ctx);
        sw.setContentDescription(title);
        sw.setChecked(checked);
        sw.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFE4E6E9));
        sw.setTrackTintList(new android.content.res.ColorStateList(
                new int[][] { { android.R.attr.state_checked }, {} }, new int[] { Skin.SIGNAL, 0xFFB9BBBF }));
        sw.setOnCheckedChangeListener((b, on) -> set.set(on));
        row.addView(sw);
        return row;
    }

    private abstract static class Seek implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onStartTrackingTouch(SeekBar s) {}

        @Override
        public void onStopTrackingTouch(SeekBar s) {}
    }

    /** Switch modes of NativeEngine.loopSetSequence. */
    static final class LoopPlayer {
        static final int NEXT_BAR_FROM_START = 0, NEXT_BAR_KEEP_PLACE = 1, NOW = 2;
    }
}
