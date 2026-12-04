package com.framel.nomilog;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.inputmethod.InputMethodManager;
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

public class MainActivity extends Activity {

    private TextView status, live;
    private Button mainBtn, markBtn;
    private EditText memo;
    private LinearLayout recBox, sessionList;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean wasRunning = false;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateStatus();
            h.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(this, 18), dp(this, 28), dp(this, 18), dp(this, 18));
        sv.addView(root);

        root.addView(bold(this, "飲みログ 🍺", 26, TEXT));
        TextView hint = text(this, "飲み会の会話をずっと録っておいて、翌日AIに「昨日なに話した？」を聞くためのアプリ。画面は消してOK、ポケットやテーブルに置いといて。", 13, SUB);
        hint.setPadding(0, dp(this, 4), 0, dp(this, 4));
        root.addView(hint);
        TextView manner = text(this, "※ 一緒にいる人には「録ってるよ」って一言伝えとくのがマナー🙏", 12, SUB);
        manner.setPadding(0, 0, 0, dp(this, 14));
        root.addView(manner);

        LinearLayout card = card(this);
        status = bold(this, "", 18, TEXT);
        card.addView(status);
        live = text(this, "", 13, SUB);
        live.setPadding(0, dp(this, 4), 0, dp(this, 10));
        card.addView(live);
        mainBtn = button(this, "", ACCENT, 0xFF1A1A1A, 18);
        mainBtn.setOnClickListener(v -> toggle());
        card.addView(mainBtn, new LinearLayout.LayoutParams(-1, dp(this, 60)));

        // 録音中だけ出る「しおり」エリア
        recBox = new LinearLayout(this);
        recBox.setOrientation(LinearLayout.VERTICAL);
        recBox.setPadding(0, dp(this, 12), 0, 0);
        memo = new EditText(this);
        memo.setHint("しおりメモ（任意）例: ○○さんと来週ゴルフの約束");
        memo.setHintTextColor(0x88B3A595);
        memo.setTextColor(TEXT);
        memo.setTextSize(14);
        memo.setInputType(InputType.TYPE_CLASS_TEXT);
        memo.setSingleLine(true);
        recBox.addView(memo, new LinearLayout.LayoutParams(-1, -2));
        markBtn = button(this, "📌 しおり（今の大事！）", BLUE, 0xFF1A1A1A, 18);
        markBtn.setOnClickListener(v -> mark());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, dp(this, 64));
        mlp.topMargin = dp(this, 6);
        recBox.addView(markBtn, mlp);
        recBox.addView(text(this, "通知の「📌 しおり」からも押せるよ（メモなし）", 12, SUB));
        card.addView(recBox);
        root.addView(card);

        TextView lt = bold(this, "これまでのログ（長押しで削除）", 14, ACCENT);
        lt.setPadding(0, dp(this, 18), 0, dp(this, 6));
        root.addView(lt);
        sessionList = new LinearLayout(this);
        sessionList.setOrientation(LinearLayout.VERTICAL);
        root.addView(sessionList);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshSessions();
        h.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
    }

    private void toggle() {
        if (LogService.running) {
            new AlertDialog.Builder(this)
                    .setMessage("録音を止める？")
                    .setPositiveButton("止める", (d, w) ->
                            startService(new Intent(this, LogService.class).setAction(LogService.ACTION_STOP)))
                    .setNegativeButton("まだ飲む", null)
                    .show();
            return;
        }
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), 1);
            return;
        }
        startForegroundService(new Intent(this, LogService.class).setAction(LogService.ACTION_START));
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startForegroundService(new Intent(this, LogService.class).setAction(LogService.ACTION_START));
        } else {
            Toast.makeText(this, "マイクの許可がないと録れないよ〜", Toast.LENGTH_LONG).show();
        }
    }

    private void mark() {
        if (!LogService.running) return;
        String m = memo.getText().toString().trim();
        startService(new Intent(this, LogService.class).setAction(LogService.ACTION_MARK).putExtra(LogService.EXTRA_MEMO, m));
        memo.setText("");
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        imm.hideSoftInputFromWindow(memo.getWindowToken(), 0);
        Toast.makeText(this, "📌 しおり付けた！", Toast.LENGTH_SHORT).show();
    }

    private void updateStatus() {
        boolean run = LogService.running;
        if (run) {
            long el = (System.currentTimeMillis() - LogService.startedAt) / 1000;
            status.setText("🔴 録音中  " + Store.hms(el));
            long size = LogService.sessionPath != null ? Store.dirSize(new File(LogService.sessionPath)) : 0;
            live.setText(String.format(Locale.JAPAN, "音量 %.0f dB ／ しおり %d個 ／ %s",
                    LogService.currentDb, LogService.markCount, Store.size(size)));
            mainBtn.setText("止める");
            mainBtn.setBackground(round(this, RED, 12));
            recBox.setVisibility(android.view.View.VISIBLE);
        } else {
            status.setText("待機中");
            String err = LogService.error;
            live.setText(err != null ? "⚠ " + err : "1時間で約14MBくらい");
            mainBtn.setText("🍻 飲み始める（録音スタート）");
            mainBtn.setBackground(round(this, ACCENT, 12));
            recBox.setVisibility(android.view.View.GONE);
        }
        if (wasRunning && !run) refreshSessions();
        wasRunning = run;
    }

    private void refreshSessions() {
        sessionList.removeAllViews();
        List<File> sessions = Store.listSessions(this);
        if (sessions.isEmpty()) {
            sessionList.addView(text(this, "まだログなし。次の飲み会でどうぞ🍻", 13, SUB));
            return;
        }
        SimpleDateFormat f = new SimpleDateFormat("M/d(E) H:mm", Locale.JAPAN);
        for (File dir : sessions) {
            Store.Meta m = Store.readMeta(dir);
            int marks = Store.readMarks(dir).size();
            long len = Store.totalMs(dir) / 1000;
            LinearLayout c = card(this);
            c.addView(bold(this, f.format(new Date(m.start)) + (m.title.isEmpty() ? "" : "  " + m.title), 15, TEXT));
            c.addView(text(this, Store.hms(len) + " ／ しおり " + marks + "個 ／ " + Store.size(Store.dirSize(dir)), 13, SUB));
            boolean isLive = LogService.running && dir.getAbsolutePath().equals(LogService.sessionPath);
            c.setOnClickListener(v -> {
                if (isLive) {
                    Toast.makeText(this, "録音中だよ。止めてから見てね", Toast.LENGTH_SHORT).show();
                    return;
                }
                startActivity(new Intent(this, SessionActivity.class).putExtra("dir", dir.getAbsolutePath()));
            });
            c.setOnLongClickListener(v -> {
                if (isLive) return true;
                new AlertDialog.Builder(this)
                        .setMessage("このログを削除する？（音声も消えるよ）")
                        .setPositiveButton("削除", (d, w) -> {
                            Store.deleteRecursive(dir);
                            refreshSessions();
                        })
                        .setNegativeButton("やめとく", null)
                        .show();
                return true;
            });
            sessionList.addView(c);
        }
    }
}
