package dev.drummodule.proto;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * Velocity check graph. Across: velocity 1..127, with the kit's layer splits
 * as dashed lines and the ideal soft and loud zones shaded. Down: hits in the
 * order they were played (first at the top), so a good soft-to-hard run reads
 * as a line from the soft zone down to the loud zone. Hollow rings are what
 * the module sent; filled dots are what the kit plays after the app's scaling
 * (only the dot shows where they're the same).
 */
final class VelocityGraphView extends View {
    private static final int ZONE = 0x26D93A12;
    private static final int CLIP = 0xFFB3261E;

    private int[] raw = new int[0], played = new int[0];
    private VelocityCheck.Ideal ideal = VelocityCheck.idealFor(null);

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF plot = new RectF();

    VelocityGraphView(Context c) {
        super(c);
        line.setStyle(Paint.Style.STROKE);
        dash.setStyle(Paint.Style.STROKE);
        dash.setStrokeWidth(Skin.dpf(1));
        dash.setColor(Skin.DASH);
        dash.setPathEffect(new DashPathEffect(new float[] { Skin.dpf(3), Skin.dpf(3) }, 0));
        text.setTypeface(Skin.mono);
        text.setTextSize(Skin.dpf(9));
        setMinimumHeight(Skin.dp(220));
        setContentDescription("Velocity graph");
    }

    void setData(int[] raw, int[] played, VelocityCheck.Ideal ideal) {
        this.raw = raw;
        this.played = played;
        this.ideal = ideal;
        invalidate();
    }

    private float xFor(int v) {
        return plot.left + (v - 1) / 126f * plot.width();
    }

    @Override
    protected void onDraw(Canvas c) {
        float pad = Skin.dpf(10);
        plot.set(pad, Skin.dpf(20), getWidth() - pad, getHeight() - Skin.dpf(22));

        fill.setColor(Skin.WELL);
        c.drawRoundRect(0, 0, getWidth(), getHeight(), Skin.dpf(6), Skin.dpf(6), fill);

        // Ideal zones.
        fill.setColor(ZONE);
        c.drawRect(xFor(1), plot.top, xFor(ideal.softTop), plot.bottom, fill);
        c.drawRect(xFor(ideal.hardFrom), plot.top, xFor(127), plot.bottom, fill);
        text.setColor(Skin.SIGNAL);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText("SOFT 1-" + ideal.softTop, xFor(1) + Skin.dpf(2), plot.top - Skin.dpf(6), text);
        text.setTextAlign(Paint.Align.RIGHT);
        c.drawText("LOUD " + ideal.hardFrom + "+", xFor(127), plot.top - Skin.dpf(6), text);

        // Kit layer splits.
        for (int l : ideal.layers) {
            if (l <= 1) continue;
            float x = xFor(l);
            c.drawLine(x, plot.top, x, plot.bottom, dash);
        }

        // 127 = the module can't go higher.
        line.setColor(CLIP);
        line.setStrokeWidth(Skin.dpf(1.5f));
        c.drawLine(xFor(127), plot.top, xFor(127), plot.bottom, line);

        // Axis.
        line.setColor(Skin.INK);
        line.setStrokeWidth(Skin.dpf(1));
        c.drawLine(plot.left, plot.bottom, plot.right, plot.bottom, line);
        text.setColor(Skin.MUTED);
        text.setTextAlign(Paint.Align.CENTER);
        for (int v : new int[] { 1, 32, 64, 96, 127 }) {
            float x = xFor(v);
            c.drawLine(x, plot.bottom, x, plot.bottom + Skin.dpf(3), line);
            c.drawText(String.valueOf(v), Math.max(plot.left + Skin.dpf(4), Math.min(plot.right - Skin.dpf(8), x)),
                    plot.bottom + Skin.dpf(14), text);
        }

        int n = raw.length;
        if (n == 0) {
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(Skin.dpf(11));
            c.drawText("Hits appear here, softest first", plot.centerX(), plot.centerY(), text);
            text.setTextSize(Skin.dpf(9));
            return;
        }
        int rows = Math.max(n, VelocityCheck.TARGET_HITS);
        float step = plot.height() / rows;
        float r = Math.max(Skin.dpf(2.5f), Math.min(Skin.dpf(5), step * 0.38f));
        for (int i = 0; i < n; i++) {
            float y = plot.top + step * (i + 0.5f);
            int p = i < played.length ? played[i] : raw[i];
            if (p != raw[i]) {
                line.setColor(Skin.MUTED);
                line.setStrokeWidth(Skin.dpf(1));
                c.drawLine(xFor(raw[i]), y, xFor(p), y, line);
                line.setColor(Skin.INK);
                line.setStrokeWidth(Skin.dpf(1.5f));
                c.drawCircle(xFor(raw[i]), y, r, line);
            }
            fill.setColor(raw[i] >= 127 ? CLIP : Skin.SIGNAL);
            c.drawCircle(xFor(p), y, r, fill);
        }
    }
}
