package com.framel.nomilog;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 音量のタイムライン＋しおり。タップした位置の秒数を返す */
public class TimelineView extends View {

    public interface OnSeek {
        void onSeek(long offsetMs);
    }

    private byte[] lv = new byte[0];
    private List<Store.Mark> marks;
    private long start;
    private long cursorMs = -1;
    private OnSeek listener;
    private final float dp;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(),
            mark = new Paint(Paint.ANTI_ALIAS_FLAG), grid = new Paint(), text = new Paint(Paint.ANTI_ALIAS_FLAG),
            cur = new Paint();

    public TimelineView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        line.setColor(0xFFFFC233);
        line.setStrokeWidth(1.2f * dp);
        fill.setColor(0x33FFC233);
        mark.setColor(0xFF7AD7FF);
        mark.setStrokeWidth(2 * dp);
        grid.setColor(0x33FFFFFF);
        text.setColor(0x99FFFFFF);
        text.setTextSize(10 * dp);
        cur.setColor(0xFFFFFFFF);
        cur.setStrokeWidth(2 * dp);
    }

    public void setData(byte[] lv, List<Store.Mark> marks, long start) {
        this.lv = lv;
        this.marks = marks;
        this.start = start;
        invalidate();
    }

    public void setCursor(long ms) {
        cursorMs = ms;
        invalidate();
    }

    public void setOnSeek(OnSeek l) {
        listener = l;
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float top = 6 * dp, bottom = h - 16 * dp, gh = bottom - top;
        c.drawColor(0xFF2B2118);
        int n = lv.length;
        if (n < 2) {
            c.drawText("データなし", 10 * dp, h / 2f, text);
            return;
        }
        SimpleDateFormat f = new SimpleDateFormat("H:mm", Locale.US);
        long step = n > 4 * 3600 ? 3600000L : 1800000L;
        long first = ((start / step) + 1) * step;
        for (long t = first; t < start + n * 1000L; t += step) {
            float x = (t - start) / 1000f / n * w;
            c.drawLine(x, top, x, bottom, grid);
            c.drawText(f.format(new Date(t)), x + 2 * dp, h - 4 * dp, text);
        }
        float lo = 30, hi = 95; // -70〜-5 dBFS
        float px0 = -1, py0 = 0;
        for (int px = 0; px < w; px++) {
            int a = (int) ((long) px * n / w), b = Math.max(a + 1, (int) ((long) (px + 1) * n / w));
            int mx = 0;
            for (int i = a; i < b && i < n; i++) mx = Math.max(mx, lv[i] & 0xff);
            float v = Math.max(0, Math.min(1, (mx - lo) / (hi - lo)));
            float y = bottom - v * gh;
            c.drawLine(px, y, px, bottom, fill);
            if (px0 >= 0) c.drawLine(px0, py0, px, y, line);
            px0 = px;
            py0 = y;
        }
        if (marks != null) {
            for (Store.Mark m : marks) {
                float x = m.offsetMs / 1000f / n * w;
                c.drawLine(x, top, x, bottom, mark);
                c.drawCircle(x, top + 4 * dp, 4 * dp, mark);
            }
        }
        if (cursorMs >= 0) {
            float x = cursorMs / 1000f / n * w;
            c.drawLine(x, top, x, bottom, cur);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP && lv.length > 1 && listener != null) {
            listener.onSeek((long) (e.getX() / getWidth() * lv.length * 1000));
        }
        return true;
    }
}
