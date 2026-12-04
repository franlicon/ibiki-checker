package com.framel.ibiki;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 一晩の音量グラフ。オレンジ帯 = 検出したクリップ。タップで近いクリップを選ぶ */
public class LevelGraphView extends View {

    public interface OnPick {
        void onPick(int eventIndex);
    }

    private byte[] levels = new byte[0];
    private List<Storage.Event> events;
    private long startMillis;
    private int highlight = -1;
    private OnPick listener;

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ev = new Paint();
    private final Paint evHi = new Paint();
    private final Paint evSnore = new Paint();
    private final Paint evMaybe = new Paint();
    private final Paint grid = new Paint();
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    public LevelGraphView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        line.setColor(0xFF7AD7FF);
        line.setStrokeWidth(1.2f * dp);
        ev.setColor(0x40FFFFFF);
        evMaybe.setColor(0x99FFB347);
        evSnore.setColor(0xCCFF5C5C);
        evHi.setColor(0xFFFFFFFF);
        grid.setColor(0x33FFFFFF);
        grid.setStrokeWidth(1);
        text.setColor(0x99FFFFFF);
        text.setTextSize(10 * dp);
    }

    public void setData(byte[] levels, List<Storage.Event> events, long startMillis) {
        this.levels = levels;
        this.events = events;
        this.startMillis = startMillis;
        invalidate();
    }

    public void setHighlight(int i) {
        highlight = i;
        invalidate();
    }

    public void setOnPick(OnPick l) {
        listener = l;
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float top = 6 * dp, bottom = h - 16 * dp;
        float gh = bottom - top;
        c.drawColor(0xFF181C30);

        int n = levels.length;
        if (n < 2) {
            c.drawText("データなし", 10 * dp, h / 2f, text);
            return;
        }

        // 1時間ごとの縦線と時刻
        SimpleDateFormat f = new SimpleDateFormat("H:mm", Locale.US);
        long firstHour = ((startMillis / 3600000L) + 1) * 3600000L;
        for (long t = firstHour; t < startMillis + n * 1000L; t += 3600000L) {
            float x = (t - startMillis) / 1000f / n * w;
            c.drawLine(x, top, x, bottom, grid);
            c.drawText(f.format(new Date(t)), x + 2 * dp, h - 4 * dp, text);
        }

        // イベント帯
        if (events != null) {
            for (int i = 0; i < events.size(); i++) {
                Storage.Event e = events.get(i);
                float x0 = (float) e.startSec / n * w;
                float x1 = Math.max(x0 + 2 * dp, (e.startSec + e.durSec) / n * w);
                Paint pt = i == highlight ? evHi : e.score >= 60 ? evSnore : e.score >= 40 ? evMaybe : e.score < 0 ? evMaybe : ev;
                c.drawRect(x0, top, x1, bottom, pt);
            }
        }

        // 音量 (表示レンジ: -80dBFS 〜 -10dBFS)
        float lo = 20, hi = 90;
        float prevX = -1, prevY = 0;
        for (int px = 0; px < w; px++) {
            int a = (int) ((long) px * n / w);
            int b = (int) ((long) (px + 1) * n / w);
            if (b <= a) b = a + 1;
            int max = 0;
            for (int i = a; i < b && i < n; i++) max = Math.max(max, levels[i] & 0xff);
            float v = Math.max(0, Math.min(1, (max - lo) / (hi - lo)));
            float y = bottom - v * gh;
            if (prevX >= 0) c.drawLine(prevX, prevY, px, y, line);
            prevX = px;
            prevY = y;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP && events != null && !events.isEmpty() && levels.length > 1) {
            float sec = e.getX() / getWidth() * levels.length;
            int best = -1;
            float bestD = Float.MAX_VALUE;
            for (int i = 0; i < events.size(); i++) {
                Storage.Event ev = events.get(i);
                float d;
                if (sec >= ev.startSec && sec <= ev.startSec + ev.durSec) d = 0;
                else d = Math.min(Math.abs(sec - ev.startSec), Math.abs(sec - ev.startSec - ev.durSec));
                if (d < bestD) {
                    bestD = d;
                    best = i;
                }
            }
            // 画面幅の5%以内なら拾う
            if (best >= 0 && bestD <= levels.length * 0.05f && listener != null) listener.onPick(best);
            return true;
        }
        return true;
    }
}
