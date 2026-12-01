package com.framel.ibiki;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class SessionActivity extends Activity {

    private File dir;
    private List<Storage.Event> events;
    private Storage.Meta meta;
    private LevelGraphView graph;
    private LinearLayout list;
    private final List<LinearLayout> rows = new ArrayList<>();
    private final List<TextView> playIcons = new ArrayList<>();
    private MediaPlayer player;
    private int playing = -1;
    private boolean sortLoud = false;
    private Button sortBtn;
    private ScrollView sv;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dir = new File(getIntent().getStringExtra("dir"));
        meta = Storage.readMeta(dir);
        events = Storage.readEvents(dir);
        byte[] levels = Storage.readLevels(dir);

        sv = new ScrollView(this);
        sv.setBackgroundColor(MainActivity.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(24), dp(16), dp(24));
        sv.addView(root);

        SimpleDateFormat f = new SimpleDateFormat("M/d(E) H:mm", Locale.JAPAN);
        TextView title = text(f.format(new Date(meta.start)) + " の夜", 22, MainActivity.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        long lenSec = levels.length;
        float totalSnd = 0;
        for (Storage.Event e : events) totalSnd += e.durSec;
        String sum = "記録 " + Storage.hms(lenSec) + " ／ 検出 " + events.size() + "回 ／ 音がしてた合計 " + Storage.hms((long) totalSnd);
        if (lenSec > 0) sum += String.format(Locale.JAPAN, "（%.1f%%）", totalSnd * 100f / lenSec);
        TextView s = text(sum, 13, MainActivity.SUB);
        s.setPadding(0, dp(4), 0, dp(12));
        root.addView(s);

        graph = new LevelGraphView(this);
        graph.setData(levels, events, meta.start);
        graph.setOnPick(this::playFromGraph);
        root.addView(graph, new LinearLayout.LayoutParams(-1, dp(170)));
        TextView gh = text("オレンジ＝録音された音。グラフをタップでその辺を再生", 12, MainActivity.SUB);
        gh.setPadding(0, dp(4), 0, dp(12));
        root.addView(gh);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView lt = text("クリップ一覧", 15, MainActivity.ACCENT);
        lt.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(lt, new LinearLayout.LayoutParams(0, -2, 1f));
        sortBtn = new Button(this);
        sortBtn.setAllCaps(false);
        sortBtn.setTextSize(13);
        sortBtn.setTextColor(MainActivity.TEXT);
        GradientDrawable g = new GradientDrawable();
        g.setColor(MainActivity.CARD);
        g.setCornerRadius(dp(10));
        sortBtn.setBackground(g);
        sortBtn.setOnClickListener(v -> {
            sortLoud = !sortLoud;
            buildList();
        });
        head.addView(sortBtn, new LinearLayout.LayoutParams(dp(110), dp(38)));
        root.addView(head);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(8), 0, 0);
        root.addView(list);

        buildList();
        setContentView(sv);
    }

    private List<Integer> order() {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) idx.add(i);
        if (sortLoud) idx.sort((a, b) -> Float.compare(events.get(b).peakDb, events.get(a).peakDb));
        return idx;
    }

    private void buildList() {
        sortBtn.setText(sortLoud ? "🔊 大きい順" : "🕒 時間順");
        list.removeAllViews();
        rows.clear();
        playIcons.clear();
        for (int i = 0; i < events.size(); i++) {
            rows.add(null);
            playIcons.add(null);
        }
        if (events.isEmpty()) {
            list.addView(text("何も検出されなかったよ。静かな夜だったか、感度が低すぎたかも", 13, MainActivity.SUB));
            return;
        }
        SimpleDateFormat f = new SimpleDateFormat("H:mm:ss", Locale.US);
        for (int i : order()) {
            Storage.Event e = events.get(i);
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(12), dp(10), dp(8), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(6);
            r.setLayoutParams(lp);

            TextView icon = text("▶", 20, MainActivity.ACCENT);
            icon.setPadding(0, 0, dp(12), 0);
            r.addView(icon);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView t1 = text(f.format(new Date(meta.start + e.startSec * 1000L)), 16, MainActivity.TEXT);
            t1.setTypeface(Typeface.DEFAULT_BOLD);
            col.addView(t1);
            col.addView(text(String.format(Locale.JAPAN, "%.0f秒 ・ 最大 %.0f dB", e.durSec, e.peakDb), 12, MainActivity.SUB));
            r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

            Button save = new Button(this);
            save.setText("保存");
            save.setAllCaps(false);
            save.setTextSize(12);
            save.setTextColor(MainActivity.TEXT);
            GradientDrawable sg = new GradientDrawable();
            sg.setColor(0x00000000);
            sg.setStroke(dp(1), 0x55FFFFFF);
            sg.setCornerRadius(dp(8));
            save.setBackground(sg);
            final int idx = i;
            save.setOnClickListener(v -> {
                String name = dir.getName() + "_" + f.format(new Date(meta.start + e.startSec * 1000L)).replace(":", "") + ".wav";
                boolean ok = Storage.exportToDownloads(this, new File(dir, e.file), name);
                Toast.makeText(this, ok ? "ダウンロード/IbikiChecker に保存したよ" : "保存失敗…", Toast.LENGTH_SHORT).show();
            });
            r.addView(save, new LinearLayout.LayoutParams(dp(64), dp(36)));

            r.setOnClickListener(v -> togglePlay(idx));
            rows.set(i, r);
            playIcons.set(i, icon);
            list.addView(r);
        }
        paintRows();
    }

    private void paintRows() {
        for (int i = 0; i < rows.size(); i++) {
            LinearLayout r = rows.get(i);
            if (r == null) continue;
            GradientDrawable g = new GradientDrawable();
            g.setColor(i == playing ? 0xFF3A2F4A : MainActivity.CARD);
            g.setCornerRadius(dp(12));
            r.setBackground(g);
            playIcons.get(i).setText(i == playing ? "■" : "▶");
        }
        graph.setHighlight(playing);
    }

    private void playFromGraph(int i) {
        togglePlay(i);
        LinearLayout r = rows.get(i);
        if (r != null) sv.post(() -> sv.smoothScrollTo(0, r.getTop() + list.getTop() - dp(200)));
    }

    private void togglePlay(int i) {
        boolean same = (i == playing);
        stopPlayer();
        if (same) {
            paintRows();
            return;
        }
        try {
            player = new MediaPlayer();
            player.setDataSource(new File(dir, events.get(i).file).getAbsolutePath());
            player.setOnCompletionListener(mp -> {
                stopPlayer();
                paintRows();
            });
            player.prepare();
            player.start();
            playing = i;
        } catch (Exception ex) {
            Toast.makeText(this, "再生できない: " + ex.getMessage(), Toast.LENGTH_SHORT).show();
            stopPlayer();
        }
        paintRows();
    }

    private void stopPlayer() {
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            player.release();
            player = null;
        }
        playing = -1;
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopPlayer();
        paintRows();
    }
}
