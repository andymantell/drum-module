package dev.drummodule.proto;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Play / pause for the play-along source (YouTube or any other player) via
 * media keys, with the metronome's count-in in front of Play.
 *
 * The app does not own the track: it only captures other apps' audio. So
 * "count-in, then the track starts" is done by pausing the player, playing one
 * bar of click, and sending Play at the frame the count-in ends (as seen by a
 * 5 ms poll). How fast the player reacts to the media key is not known (not
 * measured on any device), so the track may start a little after the bar line.
 */
final class PlayAlongTransport {
    private final Context ctx;
    private final ClickTab click;
    private final AudioManager audio;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SongPlayer song;
    private TextView statusView, sourceView;
    private Button playButton;
    private long waitingFor = -1;
    private long waitStartedMs;
    private boolean clickWasRunning;

    PlayAlongTransport(Context ctx, ClickTab click, SongPlayer song) {
        this.ctx = ctx;
        this.click = click;
        this.song = song;
        this.audio = ctx.getSystemService(AudioManager.class);
    }

    /** Pauses the player, plays the count-in bar, then sends Play on the next bar line. */
    void playWithCountIn() {
        if (PlayAlongPanel.fileSource(ctx)) {
            if (song.transport() == SongNative.STOPPED) song.play();
            return;
        }
        if (!click.settings().countIn) {
            mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY);
            return;
        }
        long[] s = ClickSettings.state();
        clickWasRunning = s[0] != 0;
        waitingFor = s[4] + 1;
        waitStartedMs = SystemClock.uptimeMillis();
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE);
        NativeEngine.metronomeCountIn(1, clickWasRunning);
        click.startTicking();
        ui.removeCallbacks(waitForBar);
        ui.postDelayed(waitForBar, 5);
        show();
    }

    void pause() {
        if (PlayAlongPanel.fileSource(ctx)) {
            song.pause();
            return;
        }
        cancel();
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE);
    }

    private void cancel() {
        if (waitingFor < 0) return;
        waitingFor = -1;
        ui.removeCallbacks(waitForBar);
        if (!clickWasRunning) NativeEngine.metronomeStop();
        show();
    }

    private final Runnable waitForBar = new Runnable() {
        @Override
        public void run() {
            if (waitingFor < 0) return;
            long[] s = ClickSettings.state();
            if (s[4] >= waitingFor) {
                waitingFor = -1;
                mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY);
                show();
            } else if (SystemClock.uptimeMillis() - waitStartedMs > 20000) {
                // No audio running (engine stopped), so the count-in never ends.
                waitingFor = -1;
                show();
            } else {
                ui.postDelayed(this, 5);
            }
        }
    };

    private void mediaKey(int code) {
        if (audio == null) return;
        long t = SystemClock.uptimeMillis();
        audio.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
        audio.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
    }

    // ------------------------------------------------------------------ quick strip

    /** The Play along card of the Play tab's quick strip. openOptions shows the full panel. */
    View buildQuickCard(Runnable openOptions) {
        LinearLayout card = Skin.column(ctx, 8);
        card.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
        card.setPadding(Skin.dp(12), Skin.dp(12), Skin.dp(12), Skin.dp(12));
        LinearLayout top = Skin.row(ctx, 0);
        top.addView(Skin.label(ctx, "Play along"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sourceView = Skin.text(ctx, "YouTube", 11, Skin.regular, Skin.MUTED);
        top.addView(sourceView);
        card.addView(top);
        statusView = Skin.text(ctx, "", 13, Skin.semi, Skin.INK);
        Skin.ellipsize(statusView);
        card.addView(statusView);
        LinearLayout buttons = Skin.row(ctx, 6);
        playButton = Skin.button(ctx, "▶", v -> playWithCountIn());
        playButton.setPadding(0, 0, 0, 0);
        playButton.setContentDescription("Play the track, after a count-in if it is on");
        playButton.setMinHeight(Skin.dp(40));
        buttons.addView(playButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button pause = Skin.button(ctx, "❚❚", v -> pause());
        pause.setContentDescription("Pause the track");
        pause.setMinHeight(Skin.dp(40));
        pause.setPadding(0, 0, 0, 0);
        buttons.addView(pause, new LinearLayout.LayoutParams(Skin.dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        Button opts = Skin.button(ctx, "≡", v -> openOptions.run());
        opts.setContentDescription("Play-along options");
        opts.setMinHeight(Skin.dp(40));
        opts.setPadding(0, 0, 0, 0);
        buttons.addView(opts, new LinearLayout.LayoutParams(Skin.dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(buttons);
        ui.post(statusTick);
        return card;
    }

    private final Runnable statusTick = new Runnable() {
        @Override
        public void run() {
            show();
            ui.postDelayed(this, PlayAlongPanel.fileSource(ctx) ? 250 : 500);
        }
    };

    private void show() {
        if (statusView == null) return;
        if (PlayAlongPanel.fileSource(ctx)) {
            sourceView.setText("File");
            String n = song.songName();
            statusView.setText(song.isLoaded() && n != null ? song.quickStatus() + " · " + n : song.quickStatus());
            return;
        }
        sourceView.setText("YouTube");
        if (waitingFor >= 0) statusView.setText("Counting in…");
        else statusView.setText((DrumService.running ? "Capturing" : "Capture off")
                + (click.settings().countIn ? " · count-in on" : ""));
    }

    void shutdown() {
        ui.removeCallbacks(waitForBar);
        ui.removeCallbacks(statusTick);
    }
}
