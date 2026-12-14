package dev.drummodule.proto;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Overview of the loaded song: peak bars, the played part in ink, the A-B
 * loop shaded, and the playhead. Tap or drag to seek (the seek happens when
 * the finger lifts, the playhead follows the finger meanwhile).
 */
final class WaveformView extends View {
    interface SeekListener {
        void onSeek(double seconds);
    }

    private final Paint played = new Paint(Paint.ANTI_ALIAS_FLAG), rest = new Paint(Paint.ANTI_ALIAS_FLAG),
            loopFill = new Paint(), marker = new Paint(), head = new Paint(), well = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private float[] peaks;
    private double duration, position, loopA = -1, loopB = -1;
    private boolean loopOn;
    private float dragX = -1;
    private SeekListener listener;

    WaveformView(Context c) {
        super(c);
        played.setColor(Skin.INK);
        rest.setColor(Skin.DASH);
        loopFill.setColor(0x26D93A12);
        marker.setColor(Skin.SIGNAL);
        marker.setStrokeWidth(Skin.dpf(1.5f));
        head.setColor(Skin.SIGNAL);
        head.setStrokeWidth(Skin.dpf(2));
        well.setColor(Skin.WELL);
        setContentDescription("Song waveform. Tap or drag to move the playhead.");
    }

    void setListener(SeekListener l) {
        listener = l;
    }

    void setPeaks(float[] p, double durationSeconds) {
        peaks = p;
        duration = durationSeconds;
        invalidate();
    }

    void setPosition(double seconds) {
        if (seconds != position) {
            position = seconds;
            invalidate();
        }
    }

    void setLoop(double a, double b, boolean on) {
        loopA = a;
        loopB = b;
        loopOn = on;
        invalidate();
    }

    private float xOf(double seconds) {
        return duration <= 0 ? 0 : (float) (seconds / duration * getWidth());
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        r.set(0, 0, w, h);
        c.drawRoundRect(r, Skin.dpf(6), Skin.dpf(6), well);
        if (peaks == null || peaks.length == 0 || duration <= 0) return;

        if (loopA >= 0 && loopB > loopA) {
            loopFill.setAlpha(loopOn ? 0x40 : 0x18);
            c.drawRect(xOf(loopA), 0, xOf(loopB), h, loopFill);
        }
        float headX = dragX >= 0 ? dragX : xOf(position);
        float bar = Skin.dpf(2), gap = Skin.dpf(1);
        int n = (int) (w / (bar + gap));
        float mid = h / 2f, maxH = h / 2f - Skin.dpf(4);
        for (int i = 0; i < n; i++) {
            int from = (int) ((long) peaks.length * i / n);
            int to = Math.max(from + 1, (int) ((long) peaks.length * (i + 1) / n));
            float p = 0;
            for (int k = from; k < to && k < peaks.length; k++) p = Math.max(p, peaks[k]);
            float bh = Math.max(Skin.dpf(1), p * maxH);
            float x = i * (bar + gap);
            r.set(x, mid - bh, x + bar, mid + bh);
            c.drawRect(r, x + bar <= headX ? played : rest);
        }
        if (loopA >= 0) c.drawLine(xOf(loopA), 0, xOf(loopA), h, marker);
        if (loopB >= 0) c.drawLine(xOf(loopB), 0, xOf(loopB), h, marker);
        c.drawLine(headX, 0, headX, h, head);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (duration <= 0) return false;
        float x = Math.max(0, Math.min(getWidth(), e.getX()));
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                dragX = x;
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                dragX = x;
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                dragX = -1;
                position = x / Math.max(1, getWidth()) * duration;
                if (listener != null) listener.onSeek(position);
                invalidate();
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragX = -1;
                invalidate();
                return true;
            default:
                return false;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
