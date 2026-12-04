package com.framel.nomilog;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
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

import static com.framel.nomilog.Ui.*;

public class SessionActivity extends Activity {

    private static final long MARK_WINDOW_MS = 5 * 60 * 1000L; // しおり前後5分

    private File dir;
    private Store.Meta meta;
    private List<Store.Chunk> chunks;
    private List<Store.Mark> marks;
    private long total;
    private TimelineView timeline;
    private TextView title, posText;
    private Button playBtn;
    private MediaPlayer player;
    private int playingChunk = -1;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat hms = new SimpleDateFormat("H:mm:ss", Locale.US);

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updatePos();
            h.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dir = new File(getIntent().getStringExtra("dir"));
        meta = Store.readMeta(dir);
        chunks = Store.readChunks(dir);
        marks = Store.readMarks(dir);
        total = Store.totalMs(dir);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(this, 16), dp(this, 24), dp(this, 16), dp(this, 24));
        sv.addView(root);

        title = bold(this, "", 22, TEXT);
        title.setOnClickListener(v -> rename());
        root.addView(title);
        refreshTitle();
        TextView sub = text(this, Store.hms(total / 1000) + " ／ しおり " + marks.size() + "個 ／ "
                + Store.size(Store.dirSize(dir)) + "　（タイトルはタップで変更）", 13, SUB);
        sub.setPadding(0, dp(this, 4), 0, dp(this, 12));
        root.addView(sub);

        // AIに渡す
        Button share = button(this, "🤖 AIに渡す（振り返りメモを作ってもらう）", ACCENT, 0xFF1A1A1A, 15);
        share.setOnClickListener(v -> askShare());
        root.addView(share, new LinearLayout.LayoutParams(-1, dp(this, 54)));
        TextView sh = text(this, "※音声の書き起こしができるAI（音声ファイル対応のもの）に渡してね", 12, SUB);
        sh.setPadding(0, dp(this, 4), 0, dp(this, 14));
        root.addView(sh);

        // タイムライン＋プレイヤー
        timeline = new TimelineView(this);
        timeline.setData(Store.readLevels(dir), marks, meta.start);
        timeline.setOnSeek(this::playAt);
        root.addView(timeline, new LinearLayout.LayoutParams(-1, dp(this, 150)));
        root.addView(text(this, "黄＝音量（盛り上がり）／青＝しおり。タップでそこから再生", 12, SUB));

        LinearLayout ctl = new LinearLayout(this);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        ctl.setPadding(0, dp(this, 8), 0, dp(this, 8));
        Button back = button(this, "⏪10秒", CARD, TEXT, 14);
        back.setOnClickListener(v -> skip(-10000));
        playBtn = button(this, "▶", BLUE, 0xFF1A1A1A, 18);
        playBtn.setOnClickListener(v -> togglePlay());
        Button fwd = button(this, "30秒⏩", CARD, TEXT, 14);
        fwd.setOnClickListener(v -> skip(30000));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(this, 46), 1f);
        lp.rightMargin = dp(this, 6);
        ctl.addView(back, lp);
        ctl.addView(playBtn, new LinearLayout.LayoutParams(0, dp(this, 46), 1f));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(this, 46), 1f);
        lp2.leftMargin = dp(this, 6);
        ctl.addView(fwd, lp2);
        root.addView(ctl);
        posText = text(this, "", 13, SUB);
        root.addView(posText);

        // しおり一覧
        TextView mt = bold(this, "📌 しおり", 15, ACCENT);
        mt.setPadding(0, dp(this, 16), 0, dp(this, 6));
        root.addView(mt);
        if (marks.isEmpty()) root.addView(text(this, "しおりなし", 13, SUB));
        for (Store.Mark m : marks) {
            LinearLayout c = card(this);
            c.addView(bold(this, hms.format(new Date(meta.start + m.offsetMs)), 15, TEXT));
            if (!m.memo.isEmpty()) c.addView(text(this, m.memo, 13, SUB));
            c.setOnClickListener(v -> playAt(Math.max(0, m.offsetMs - 15000)));
            root.addView(c);
        }
        TextView ct = bold(this, "🎧 録音ファイル（10分ごと）", 15, ACCENT);
        ct.setPadding(0, dp(this, 16), 0, dp(this, 6));
        root.addView(ct);
        for (Store.Chunk ch : chunks) {
            LinearLayout c = card(this);
            c.addView(bold(this, hms.format(new Date(meta.start + ch.offsetMs)) + " 〜 "
                    + hms.format(new Date(meta.start + ch.offsetMs + ch.durMs)), 15, TEXT));
            c.addView(text(this, Store.size(new File(dir, ch.file).length()), 12, SUB));
            c.setOnClickListener(v -> playAt(ch.offsetMs));
            root.addView(c);
        }
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        h.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
        if (player != null && player.isPlaying()) player.pause();
        updatePos();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        release();
    }

    private void refreshTitle() {
        SimpleDateFormat f = new SimpleDateFormat("M/d(E) H:mm", Locale.JAPAN);
        title.setText(f.format(new Date(meta.start)) + (meta.title.isEmpty() ? " の飲み" : "  " + meta.title));
    }

    private void rename() {
        EditText e = new EditText(this);
        e.setText(meta.title);
        e.setHint("例: 同期飲み@新橋");
        new AlertDialog.Builder(this)
                .setTitle("タイトル")
                .setView(e)
                .setPositiveButton("OK", (d, w) -> {
                    meta.title = e.getText().toString().trim();
                    Store.writeMeta(dir, meta);
                    refreshTitle();
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    // ---- 再生 ----
    private int chunkAt(long ms) {
        for (int i = chunks.size() - 1; i >= 0; i--) if (ms >= chunks.get(i).offsetMs) return i;
        return chunks.isEmpty() ? -1 : 0;
    }

    private void playAt(long ms) {
        int i = chunkAt(ms);
        if (i < 0) return;
        Store.Chunk ch = chunks.get(i);
        try {
            if (playingChunk != i || player == null) {
                release();
                player = new MediaPlayer();
                player.setDataSource(new File(dir, ch.file).getAbsolutePath());
                player.prepare();
                final int idx = i;
                player.setOnCompletionListener(mp -> {
                    if (idx + 1 < chunks.size()) playAt(chunks.get(idx + 1).offsetMs);
                    else updatePos();
                });
                playingChunk = i;
            }
            player.seekTo((int) Math.max(0, ms - ch.offsetMs));
            player.start();
        } catch (Exception e) {
            Toast.makeText(this, "再生できない: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            release();
        }
        updatePos();
    }

    private void togglePlay() {
        if (player == null) {
            playAt(0);
        } else if (player.isPlaying()) {
            player.pause();
        } else {
            player.start();
        }
        updatePos();
    }

    private void skip(long d) {
        if (player == null) return;
        playAt(Math.max(0, curMs() + d));
    }

    private long curMs() {
        if (player == null || playingChunk < 0) return -1;
        return chunks.get(playingChunk).offsetMs + player.getCurrentPosition();
    }

    private void updatePos() {
        long c = curMs();
        timeline.setCursor(c);
        boolean playing = player != null && player.isPlaying();
        playBtn.setText(playing ? "⏸" : "▶");
        posText.setText(c >= 0 ? "再生位置 " + hms.format(new Date(meta.start + c)) : "");
    }

    private void release() {
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            player.release();
            player = null;
        }
        playingChunk = -1;
    }

    // ---- AIに渡す ----
    private void askShare() {
        List<String> items = new ArrayList<>();
        List<Integer> modes = new ArrayList<>();
        if (!marks.isEmpty()) {
            items.add("しおりの前後5分だけ（おすすめ）");
            modes.add(1);
        }
        long all = 0;
        for (Store.Chunk c : chunks) all += new File(dir, c.file).length();
        items.add("ぜんぶの音声（" + chunks.size() + "ファイル / " + Store.size(all) + "）");
        modes.add(2);
        items.add("概要だけ（テキストをコピー）");
        modes.add(0);
        new AlertDialog.Builder(this)
                .setTitle("AIに渡す内容")
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    int mode = modes.get(which);
                    if (mode == 0) {
                        ClipboardManager cm = getSystemService(ClipboardManager.class);
                        cm.setPrimaryClip(ClipData.newPlainText("飲みログ", Report.build(dir, null, false)));
                        Toast.makeText(this, "コピーしたよ", Toast.LENGTH_SHORT).show();
                    } else {
                        shareAudio(mode == 1);
                    }
                })
                .show();
    }

    /** しおり±5分の範囲を重なりをまとめて作る */
    private List<long[]> markRanges() {
        List<long[]> rs = new ArrayList<>();
        List<Store.Mark> sorted = new ArrayList<>(marks);
        sorted.sort((a, b) -> Long.compare(a.offsetMs, b.offsetMs));
        for (Store.Mark m : sorted) {
            long s = Math.max(0, m.offsetMs - MARK_WINDOW_MS), e = Math.min(total, m.offsetMs + MARK_WINDOW_MS);
            if (!rs.isEmpty() && s <= rs.get(rs.size() - 1)[1]) {
                rs.get(rs.size() - 1)[1] = Math.max(rs.get(rs.size() - 1)[1], e);
            } else {
                rs.add(new long[]{s, e});
            }
        }
        return rs;
    }

    @SuppressWarnings("deprecation")
    private void shareAudio(boolean onlyMarks) {
        release();
        ProgressDialog pd = ProgressDialog.show(this, null, onlyMarks ? "しおり周辺を切り出し中…" : "ファイル準備中…", true, false);
        new Thread(() -> {
            String rel = "NomiLog/" + dir.getName();
            SimpleDateFormat nf = new SimpleDateFormat("HHmm", Locale.US);
            List<Report.Part> parts = new ArrayList<>();
            List<File> files = new ArrayList<>();
            List<File> temps = new ArrayList<>();
            if (onlyMarks) {
                int no = 1;
                for (long[] r : markRanges()) {
                    char suffix = 'a';
                    for (Store.Chunk ch : chunks) {
                        long cs = ch.offsetMs, ce = ch.offsetMs + ch.durMs;
                        long s = Math.max(r[0], cs), e = Math.min(r[1], ce);
                        if (e - s < 1000) continue;
                        String name = String.format(Locale.US, "しおり周辺%02d%s_%s-%s.m4a", no,
                                suffix == 'a' && r[1] <= ce ? "" : String.valueOf(suffix),
                                nf.format(new Date(meta.start + s)), nf.format(new Date(meta.start + e)));
                        File tmp = new File(getCacheDir(), "cut_" + parts.size() + ".m4a");
                        if (Clipper.cut(new File(dir, ch.file), s - cs, e - cs, tmp)) {
                            Report.Part p = new Report.Part();
                            p.name = name;
                            p.fromMs = s;
                            p.toMs = e;
                            parts.add(p);
                            files.add(tmp);
                            temps.add(tmp);
                            suffix++;
                        }
                    }
                    no++;
                }
            } else {
                int no = 1;
                for (Store.Chunk ch : chunks) {
                    Report.Part p = new Report.Part();
                    p.name = String.format(Locale.US, "全体%02d_%s.m4a", no++, nf.format(new Date(meta.start + ch.offsetMs)));
                    p.fromMs = ch.offsetMs;
                    p.toMs = ch.offsetMs + ch.durMs;
                    parts.add(p);
                    files.add(new File(dir, ch.file));
                }
            }

            ArrayList<Uri> uris = new ArrayList<>();
            Uri md = Store.exportText(this, rel, "飲みログ_" + dir.getName() + ".md", Report.build(dir, parts, onlyMarks));
            if (md != null) uris.add(md);
            for (int i = 0; i < parts.size(); i++) {
                Uri u = Store.exportFile(this, rel, parts.get(i).name, "audio/mp4", files.get(i));
                if (u != null) uris.add(u);
            }
            for (File t : temps) t.delete();

            runOnUiThread(() -> {
                pd.dismiss();
                if (uris.size() <= 1 && !parts.isEmpty()) {
                    Toast.makeText(this, "音声を用意できなかった…", Toast.LENGTH_SHORT).show();
                }
                if (uris.isEmpty()) return;
                Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE);
                send.setType("*/*");
                send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                send.putExtra(Intent.EXTRA_TEXT, "飲み会の会話の録音と記録です。レポート(.md)の「AIへのお願い」に沿って、音声を書き起こして翌日用の振り返りメモを作ってください。");
                ClipData cd = ClipData.newRawUri("files", uris.get(0));
                for (int i = 1; i < uris.size(); i++) cd.addItem(new ClipData.Item(uris.get(i)));
                send.setClipData(cd);
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(send, "渡す先"));
                Toast.makeText(this, "ダウンロード/" + rel + " にも保存したよ", Toast.LENGTH_SHORT).show();
            });
        }).start();
    }
}
