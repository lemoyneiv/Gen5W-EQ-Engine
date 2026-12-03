package com.eqengine.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Material 3 navigation rail with large items spread down the left edge (icon in a pill when
 * selected, label below). Icons are drawn, since Android 4.4 has no vector icons. There is no
 * close item: the car's own Back and Home buttons leave the screen.
 */
final class NavRail extends View {
    interface Listener {
        void onRail(int item);
    }

    static final int EQ = 0, POSITION = 1, LOUDNESS = 2, SETTINGS = 3, STATUS = 4;
    /** The rail's width (0.7.3: 100 dp, was 116; labels 15.5 dp, were 17), for more room on the pages. */
    static final int WIDTH_DP = 100;
    private static final float LABEL_DP = 15.5f, PILL_HALF_DP = 32;
    private static final int[] LABELS = {R.string.rail_eq, R.string.rail_position, R.string.rail_loudness, R.string.rail_settings,
            R.string.rail_status};

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private Listener listener;
    private int selected = EQ;
    private int pressed = -1;
    private final boolean[] badge = new boolean[LABELS.length];
    private final String[] labels = new String[LABELS.length];
    private final float[] labelSize = new float[LABELS.length];

    NavRail(Context c) {
        super(c);
        t.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < LABELS.length; i++) labels[i] = L.s(LABELS[i]);
        setBackgroundColor(Ui.RAIL);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void select(int item) {
        selected = item;
        invalidate();
    }

    /** A small dot on an item (for example Status when something needs attention). */
    void setBadge(int item, boolean on) {
        if (badge[item] != on) {
            badge[item] = on;
            invalidate();
        }
    }

    private float d() {
        return getResources().getDisplayMetrics().density;
    }

    /** Item height: up to 104 dp, spread over the rail's height. */
    private float step() {
        return Math.min(104 * d(), (getHeight() - 12 * d()) / LABELS.length);
    }

    private float itemTop(int i) {
        return 6 * d() + i * step();
    }

    /** The labels' size for this rail's height (the space a label takes; a long one is drawn smaller). */
    private float label() {
        return Math.min(LABEL_DP * d(), step() * 0.21f);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        t.setFakeBoldText(true); // (the selected one is drawn so)
        for (int i = 0; i < labels.length; i++) labelSize[i] = Ui.fitSize(t, labels[i], label(), w - 6 * d());
        t.setFakeBoldText(false);
    }

    @Override
    protected void onDraw(Canvas c) {
        float d = d();
        float cx = getWidth() / 2f;
        float st = step();
        float label = label();
        float pillH = Math.min(44 * d, st * 0.52f);
        for (int i = 0; i < LABELS.length; i++) {
            float top = itemTop(i) + (st - (pillH + label * 1.9f)) / 2;
            boolean sel = i == selected;
            r.set(cx - PILL_HALF_DP * d, top, cx + PILL_HALF_DP * d, top + pillH);
            if (sel || i == pressed) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(sel ? Ui.PRIMARY_CONTAINER : Ui.SURFACE_HI);
                c.drawRoundRect(r, pillH / 2, pillH / 2, p);
            }
            int fg = sel ? Ui.ON_PRIMARY_CONTAINER : Ui.ON_SURFACE_VAR;
            float iy = top + pillH / 2;
            float scale = pillH / (44 * d) * 1.3f;
            c.save();
            c.scale(scale, scale, cx, iy);
            drawIcon(c, i, cx, iy, d, fg);
            c.restore();
            if (badge[i]) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.ERROR);
                c.drawCircle(cx + 22 * d, top + 7 * d, 5 * d, p);
            }
            t.setColor(sel ? Ui.ON_SURFACE : Ui.ON_SURFACE_VAR);
            t.setFakeBoldText(sel);
            t.setTextSize(labelSize[i]);
            c.drawText(labels[i], cx, top + pillH + label * 1.35f, t);
        }
    }

    private void stroke(int color, float w) {
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(w);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
    }

    private void fill(int color) {
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
    }

    private void drawIcon(Canvas c, int i, float cx, float cy, float d, int color) {
        stroke(color, 2.2f * d);
        switch (i) {
        case EQ: {
            // three sliders with knobs at different heights
            float[] knob = {-4f, 4f, -1f};
            for (int k = 0; k < 3; k++) {
                float x = cx + (k - 1) * 7.5f * d;
                stroke(color, 2.2f * d);
                c.drawLine(x, cy - 10 * d, x, cy + 10 * d, p);
                fill(color);
                r.set(x - 4 * d, cy + (knob[k] - 2.2f) * d, x + 4 * d, cy + (knob[k] + 2.2f) * d);
                c.drawRoundRect(r, 1.5f * d, 1.5f * d, p);
            }
            break;
        }
        case POSITION: {
            // top-down car with the listener in the left front seat
            r.set(cx - 7.5f * d, cy - 11 * d, cx + 7.5f * d, cy + 11 * d);
            c.drawRoundRect(r, 5 * d, 5 * d, p);
            c.drawLine(cx - 5.5f * d, cy - 4.5f * d, cx + 5.5f * d, cy - 4.5f * d, p);
            fill(color);
            c.drawCircle(cx - 3 * d, cy + 0.5f * d, 2.6f * d, p);
            stroke(color, 1.6f * d);
            c.drawCircle(cx - 3 * d, cy + 0.5f * d, 5.2f * d, p);
            break;
        }
        case LOUDNESS: {
            // (0.8.2) an ear seen from the side with two sound waves, after Material Symbols' "Ear Sound"
            // (drawn here: a 24-unit grid, the ear's centre at 9, 9; one unit u)
            float u = 0.95f * d, ox = cx - 13 * u, oy = cy - 12 * u;
            stroke(color, 2f * u);
            path.reset();
            r.set(ox + 3 * u, oy + 3 * u, ox + 15 * u, oy + 15 * u);
            path.arcTo(r, 180, 180, true);
            path.cubicTo(ox + 15 * u, oy + 12.5f * u, ox + 12.5f * u, oy + 14.2f * u, ox + 11 * u, oy + 15.6f * u);
            path.cubicTo(ox + 9.6f * u, oy + 16.9f * u, ox + 9.2f * u, oy + 18 * u, ox + 8.6f * u, oy + 19.4f * u);
            path.cubicTo(ox + 8.1f * u, oy + 20.5f * u, ox + 7.2f * u, oy + 21 * u, ox + 6 * u, oy + 21 * u);
            r.set(ox + 3 * u, oy + 15 * u, ox + 9 * u, oy + 21 * u);
            path.arcTo(r, 90, 90, false);
            c.drawPath(path, p);
            fill(color);
            c.drawCircle(ox + 9 * u, oy + 9 * u, 2.4f * u, p);
            stroke(color, 2f * u);
            r.set(ox + (9 - 10.5f) * u, oy + (9 - 10.5f) * u, ox + (9 + 10.5f) * u, oy + (9 + 10.5f) * u);
            c.drawArc(r, -30, 60, false, p);
            r.set(ox + (9 - 14) * u, oy + (9 - 14) * u, ox + (9 + 14) * u, oy + (9 + 14) * u);
            c.drawArc(r, -36, 72, false, p);
            break;
        }
        case SETTINGS: {
            // gear: 8 teeth as one outline, with a hole
            path.reset();
            int teeth = 8;
            float ro = 10.5f * d, ri = 7.8f * d;
            for (int k = 0; k < teeth * 4; k++) {
                double a = (k / (double) (teeth * 4)) * 2 * Math.PI - Math.PI / 2;
                int q = k % 4;
                float rad = q == 1 || q == 2 ? ro : ri;
                float x = cx + (float) Math.cos(a) * rad, y = cy + (float) Math.sin(a) * rad;
                if (k == 0) path.moveTo(x, y);
                else path.lineTo(x, y);
            }
            path.close();
            stroke(color, 2f * d);
            c.drawPath(path, p);
            c.drawCircle(cx, cy, 3.3f * d, p);
            break;
        }
        case STATUS: {
            // pulse line in a rounded frame
            r.set(cx - 11 * d, cy - 9 * d, cx + 11 * d, cy + 9 * d);
            stroke(color, 1.8f * d);
            c.drawRoundRect(r, 3.5f * d, 3.5f * d, p);
            path.reset();
            path.moveTo(cx - 8 * d, cy + 1 * d);
            path.lineTo(cx - 4 * d, cy + 1 * d);
            path.lineTo(cx - 1.5f * d, cy - 5 * d);
            path.lineTo(cx + 1.5f * d, cy + 5 * d);
            path.lineTo(cx + 4 * d, cy + 1 * d);
            path.lineTo(cx + 8 * d, cy + 1 * d);
            stroke(color, 2.2f * d);
            c.drawPath(path, p);
            break;
        }
        default:
            break;
        }
    }

    private int hit(float y) {
        float st = step();
        for (int i = 0; i < LABELS.length; i++) {
            float top = itemTop(i);
            if (y >= top && y < top + st) return i;
        }
        return -1;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            pressed = hit(e.getY());
            invalidate();
            return pressed >= 0;
        case MotionEvent.ACTION_UP: {
            int h = hit(e.getY());
            int was = pressed;
            pressed = -1;
            invalidate();
            if (h >= 0 && h == was && listener != null) listener.onRail(h);
            return true;
        }
        case MotionEvent.ACTION_CANCEL:
            pressed = -1;
            invalidate();
            return true;
        default:
            return true;
        }
    }
}
