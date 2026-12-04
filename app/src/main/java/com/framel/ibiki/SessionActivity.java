package com.framel.ibiki;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.net.Uri;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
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
    private boolean onlySnore = false;
    private Button sortBtn, filterBtn;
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
        float totalSnd = 0, snoreSnd = 0;
        int snoreN = 0, maybeN = 0;
        for (Storage.Event e : events) {
            totalSnd += e.durSec;
            if (e.score >= 60) { snoreN++; snoreSnd += e.durSec; }
            else if (e.score >= 40) maybeN++;
        }
        String sum = "記録 " + Storage.hms(lenSec) + " ／ 検出 " + events.size() + "回 ／ 音がしてた合計 " + Storage.hms((long) totalSnd);
        if (lenSec > 0) sum += String.format(Locale.JAPAN, "（%.1f%%）", totalSnd * 100f / lenSec);
        sum += "\nいびきっぽい " + snoreN + "回（" + Storage.hms((long) snoreSnd) + "）／ いびきかも " + maybeN + "回";
        TextView s = text(sum, 13, MainActivity.SUB);
        s.setPadding(0, dp(4), 0, dp(12));
        root.addView(s);

        graph = new LevelGraphView(this);
        graph.setData(levels, events, meta.start);
        graph.setOnPick(this::playFromGraph);
        root.addView(graph, new LinearLayout.LayoutParams(-1, dp(170)));
        TextView gh = text("赤＝いびきっぽい／オレンジ＝いびきかも／グレー＝その他。タップでその辺を再生", 12, MainActivity.SUB);
        gh.setPadding(0, dp(4), 0, dp(12));
        root.addView(gh);

        // AIに渡すボタン
        Button share = bigBtn("🤖 AIに渡す（レポート＋音声）", MainActivity.ACCENT, 0xFF1A1A1A);
        share.setOnClickListener(v -> askShare());
        root.addView(share, new LinearLayout.LayoutParams(-1, dp(54)));
        LinearLayout sub = new LinearLayout(this);
        sub.setPadding(0, dp(6), 0, dp(14));
        Button copy = bigBtn("📋 コピー", MainActivity.CARD, MainActivity.TEXT);
        copy.setOnClickListener(v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newPlainText("睡眠レポート", Report.build(dir)));
            Toast.makeText(this, "レポートをコピーしたよ", Toast.LENGTH_SHORT).show();
        });
        Button saveMd = bigBtn("💾 ファイル保存", MainActivity.CARD, MainActivity.TEXT);
        saveMd.setOnClickListener(v -> {
            boolean ok = Storage.exportText(this, Report.build(dir), "睡眠レポート_" + dir.getName() + ".md");
            Toast.makeText(this, ok ? "ダウンロード/IbikiChecker に保存したよ" : "保存失敗…", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(46), 1f);
        half.rightMargin = dp(6);
        sub.addView(copy, half);
        sub.addView(saveMd, new LinearLayout.LayoutParams(0, dp(46), 1f));
        root.addView(sub);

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
        filterBtn = new Button(this);
        filterBtn.setAllCaps(false);
        filterBtn.setTextSize(13);
        filterBtn.setTextColor(MainActivity.TEXT);
        GradientDrawable g2 = new GradientDrawable();
        g2.setColor(MainActivity.CARD);
        g2.setCornerRadius(dp(10));
        filterBtn.setBackground(g2);
        filterBtn.setOnClickListener(v -> {
            onlySnore = !onlySnore;
            stopPlayer();
            buildList();
        });
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(dp(120), dp(38));
        fl.rightMargin = dp(6);
        head.addView(filterBtn, fl);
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
        for (int i = 0; i < events.size(); i++) {
            if (onlySnore && events.get(i).score < 40) continue;
            idx.add(i);
        }
        if (sortLoud) idx.sort((a, b) -> Float.compare(events.get(b).peakDb, events.get(a).peakDb));
        return idx;
    }

    private void buildList() {
        sortBtn.setText(sortLoud ? "🔊 大きい順" : "🕒 時間順");
        filterBtn.setText(onlySnore ? "💤 候補だけ" : "📃 ぜんぶ");
        list.removeAllViews();
        rows.clear();
        playIcons.clear();
        for (int i = 0; i < events.size(); i++) {
            rows.add(null);
            playIcons.add(null);
        }
        List<Integer> ord = order();
        if (ord.isEmpty()) {
            list.addView(text(events.isEmpty() ? "何も検出されなかったよ。静かな夜だったか、感度が低すぎたかも"
                    : "いびき候補はなかったよ🎉", 13, MainActivity.SUB));
            return;
        }
        SimpleDateFormat f = new SimpleDateFormat("H:mm:ss", Locale.US);
        for (int i : ord) {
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
            String judge = e.score >= 0 ? " ・ " + Features.fullLabel(e) : "";
            col.addView(text(String.format(Locale.JAPAN, "%.0f秒 ・ 最大 %.0f dB", e.durSec, e.peakDb) + judge, 12,
                    e.score >= 60 ? 0xFFFF8A8A : MainActivity.SUB));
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

    private Button bigBtn(String label, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(fg);
        b.setStateListAnimator(null);
        GradientDrawable g = new GradientDrawable();
        g.setColor(bg);
        g.setCornerRadius(dp(12));
        b.setBackground(g);
        return b;
    }

    private static final int[] CLIP_COUNTS = {0, 5, 10, 20};

    private void askShare() {
        String[] items = new String[CLIP_COUNTS.length];
        for (int i = 0; i < items.length; i++) {
            items[i] = CLIP_COUNTS[i] == 0 ? "レポートだけ（テキスト）" : "レポート＋まとめ音声（" + CLIP_COUNTS[i] + "本を結合）";
        }
        new AlertDialog.Builder(this)
                .setTitle("AIに渡す内容（音声はいびき候補・寝言候補を優先）")
                .setItems(items, (d, which) -> {
                    if (CLIP_COUNTS[which] == 0) shareReport();
                    else shareWithClips(CLIP_COUNTS[which]);
                })
                .show();
    }

    @SuppressWarnings("deprecation")
    private void shareWithClips(int count) {
        List<Storage.Event> picked = Report.pickTop(events, count);
        ProgressDialog pd = ProgressDialog.show(this, null, "ファイル準備中…", true, false);
        new Thread(() -> {
            String rel = "IbikiChecker/" + dir.getName();
            ArrayList<Uri> uris = new ArrayList<>();
            Uri md = Storage.exportString(this, rel, "睡眠レポート_" + dir.getName() + ".md", Report.build(dir, picked));
            if (md != null) uris.add(md);
            File merged = new File(getCacheDir(), "merged.wav");
            if (!picked.isEmpty() && Storage.mergeClips(dir, picked, merged)) {
                Uri u = Storage.exportFile(this, rel, "まとめ音声_" + dir.getName() + ".wav", "audio/wav", merged);
                if (u != null) uris.add(u);
                merged.delete();
            }
            runOnUiThread(() -> {
                pd.dismiss();
                if (uris.isEmpty()) {
                    Toast.makeText(this, "ファイルを用意できなかった…", Toast.LENGTH_SHORT).show();
                    return;
                }
                Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE);
                send.setType("*/*");
                send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                send.putExtra(Intent.EXTRA_TEXT, "一晩の睡眠中の音レポートと、検出した音をつないだまとめ音声です。レポート(.md)の「AIへのお願い」に沿って、いびき診断と寝言診断の睡眠レポートを作ってください。");
                ClipData cd = ClipData.newRawUri("files", uris.get(0));
                for (int i = 1; i < uris.size(); i++) cd.addItem(new ClipData.Item(uris.get(i)));
                send.setClipData(cd);
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(send, "レポートと音声を渡す先"));
                Toast.makeText(this, "ダウンロード/" + rel + " にも保存したよ", Toast.LENGTH_SHORT).show();
            });
        }).start();
    }

    private void shareReport() {
        String rep = Report.build(dir);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "睡眠中の音レポート " + dir.getName());
        send.putExtra(Intent.EXTRA_TEXT, rep);
        startActivity(Intent.createChooser(send, "レポートを渡す先"));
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
