package com.framel.ibiki;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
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

public class MainActivity extends Activity {

    static final int BG = 0xFF101322, CARD = 0xFF1E2440, ACCENT = 0xFFFFB347, TEXT = 0xFFEDEFF7, SUB = 0xFF9AA3C7;

    private TextView status, live;
    private Button mainBtn;
    private LinearLayout sessionList;
    private final List<Button> sensBtns = new ArrayList<>();
    private final List<Button> delayBtns = new ArrayList<>();
    private SharedPreferences prefs;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean wasRunning = false;

    private static final String[] SENS_LABEL = {"にぶめ", "ふつう", "びんかん"};
    // しきい値 = max(まわりの静けさ + margin, absMin)
    static final float[] SENS_MARGIN = {16f, 12f, 9f};
    static final float[] SENS_ABSMIN = {-38f, -45f, -52f};
    private static final int[] DELAYS = {0, 15, 30, 60};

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
        prefs = getSharedPreferences("p", MODE_PRIVATE);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(18);
        root.setPadding(p, dp(28), p, p);
        sv.addView(root);

        TextView title = text("いびきチェッカー 🌙", 26, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        TextView hint = text("充電しながら枕元に置いて、画面は消してOK。大きめの音がしたときだけ前後を録音するよ。", 13, SUB);
        hint.setPadding(0, dp(4), 0, dp(14));
        root.addView(hint);

        // ステータスカード
        LinearLayout card = card();
        status = text("", 18, TEXT);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(status);
        live = text("", 13, SUB);
        live.setPadding(0, dp(4), 0, dp(10));
        card.addView(live);
        mainBtn = new Button(this);
        mainBtn.setTextSize(18);
        mainBtn.setAllCaps(false);
        mainBtn.setOnClickListener(v -> toggle());
        card.addView(mainBtn, new LinearLayout.LayoutParams(-1, dp(60)));
        root.addView(card);

        // 感度
        root.addView(label("感度"));
        LinearLayout sensRow = row();
        int sens = prefs.getInt("sens", 1);
        for (int i = 0; i < SENS_LABEL.length; i++) {
            final int idx = i;
            Button bt = chip(SENS_LABEL[i]);
            bt.setOnClickListener(v -> {
                prefs.edit().putInt("sens", idx).apply();
                paintChips(sensBtns, idx);
            });
            sensBtns.add(bt);
            sensRow.addView(bt, weight());
        }
        paintChips(sensBtns, sens);
        root.addView(sensRow);
        TextView sensHint = text("拾いすぎ→にぶめ／小さいいびきを逃す→びんかん。録音中は下の「しきい値」より大きい音だけ録るよ", 12, SUB);
        root.addView(sensHint);

        // 開始ディレイ
        root.addView(label("寝付くまで待つ"));
        LinearLayout delayRow = row();
        int delayIdx = prefs.getInt("delay", 1);
        for (int i = 0; i < DELAYS.length; i++) {
            final int idx = i;
            Button bt = chip(DELAYS[i] == 0 ? "すぐ" : DELAYS[i] + "分");
            bt.setOnClickListener(v -> {
                prefs.edit().putInt("delay", idx).apply();
                paintChips(delayBtns, idx);
            });
            delayBtns.add(bt);
            delayRow.addView(bt, weight());
        }
        paintChips(delayBtns, delayIdx);
        root.addView(delayRow);

        // 履歴
        root.addView(label("これまでの記録（長押しで削除）"));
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
        if (RecorderService.running) {
            startService(new Intent(this, RecorderService.class).setAction(RecorderService.ACTION_STOP));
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
        startRec();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startRec();
        } else {
            Toast.makeText(this, "マイクの許可がないと録音できないよ〜", Toast.LENGTH_LONG).show();
        }
    }

    private void startRec() {
        Intent i = new Intent(this, RecorderService.class).setAction(RecorderService.ACTION_START);
        i.putExtra(RecorderService.EXTRA_MARGIN_DB, SENS_MARGIN[prefs.getInt("sens", 1)]);
        i.putExtra(RecorderService.EXTRA_DELAY_MIN, DELAYS[prefs.getInt("delay", 1)]);
        i.putExtra(RecorderService.EXTRA_ABS_MIN, SENS_ABSMIN[prefs.getInt("sens", 1)]);
        startForegroundService(i);
    }

    private void updateStatus() {
        boolean run = RecorderService.running;
        if (run) {
            long now = System.currentTimeMillis();
            long el = (now - RecorderService.startedAt) / 1000;
            if (now < RecorderService.activeFrom) {
                status.setText("おやすみ待機中… あと" + ((RecorderService.activeFrom - now) / 60000 + 1) + "分");
            } else {
                status.setText((RecorderService.inEvent ? "🔴 録音中！" : "🎧 聞いてるよ") + "  " + Storage.hms(el));
            }
            live.setText(String.format(Locale.JAPAN, "今 %.0f dB ／ しきい値 %.0f dB ／ まわり %.0f dB ／ 検出 %d回",
                    RecorderService.currentDb, RecorderService.thresholdDb, RecorderService.floorDb, RecorderService.eventCount));
            mainBtn.setText("停止して結果を見る");
            styleBtn(mainBtn, 0xFFFF6B6B, true);
        } else {
            status.setText("待機中");
            String err = RecorderService.error;
            live.setText(err != null ? "⚠ " + err : "スタートしたら画面消して寝てOK");
            mainBtn.setText("おやすみ（録音スタート）");
            styleBtn(mainBtn, ACCENT, true);
        }
        if (wasRunning && !run) {
            refreshSessions();
            List<File> s = Storage.listSessions(this);
            if (!s.isEmpty()) openSession(s.get(0));
        }
        wasRunning = run;
    }

    private void refreshSessions() {
        sessionList.removeAllViews();
        List<File> sessions = Storage.listSessions(this);
        if (sessions.isEmpty()) {
            sessionList.addView(text("まだ記録なし。今夜さっそく試そ〜", 13, SUB));
            return;
        }
        SimpleDateFormat f = new SimpleDateFormat("M/d(E) H:mm", Locale.JAPAN);
        for (File dir : sessions) {
            Storage.Meta m = Storage.readMeta(dir);
            List<Storage.Event> evList = Storage.readEvents(dir);
            int evs = evList.size();
            int snores = 0;
            for (Storage.Event e : evList) if (e.score >= 60) snores++;
            long lenSec = Storage.readLevels(dir).length;
            LinearLayout c = card();
            c.setPadding(dp(14), dp(10), dp(14), dp(10));
            TextView t1 = text(f.format(new Date(m.start)) + " 〜", 15, TEXT);
            t1.setTypeface(Typeface.DEFAULT_BOLD);
            c.addView(t1);
            float perHour = lenSec > 0 ? evs / (lenSec / 3600f) : 0;
            c.addView(text("記録 " + Storage.hms(lenSec) + " ／ 検出 " + evs + "回 ／ いびきっぽい " + snores + "回"
                    + (lenSec > 1800 ? String.format(Locale.JAPAN, "（1時間あたり %.1f回）", perHour) : ""), 13, SUB));
            c.setOnClickListener(v -> openSession(dir));
            c.setOnLongClickListener(v -> {
                if (RecorderService.running && sessions.indexOf(dir) == 0) return true;
                new AlertDialog.Builder(this)
                        .setMessage("この記録を削除する？")
                        .setPositiveButton("削除", (d, w) -> {
                            Storage.deleteRecursive(dir);
                            refreshSessions();
                        })
                        .setNegativeButton("やめとく", null)
                        .show();
                return true;
            });
            sessionList.addView(c);
        }
    }

    private void openSession(File dir) {
        Intent i = new Intent(this, SessionActivity.class);
        i.putExtra("dir", dir.getAbsolutePath());
        startActivity(i);
    }

    // ---- 見た目ヘルパー ----
    int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    TextView label(String s) {
        TextView t = text(s, 14, ACCENT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(18), 0, dp(6));
        return t;
    }

    LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(16));
        c.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        c.setLayoutParams(lp);
        return c;
    }

    LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        lp.rightMargin = dp(6);
        return lp;
    }

    Button chip(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setStateListAnimator(null);
        return b;
    }

    void paintChips(List<Button> list, int sel) {
        for (int i = 0; i < list.size(); i++) styleBtn(list.get(i), i == sel ? ACCENT : CARD, i == sel);
    }

    void styleBtn(Button b, int color, boolean filled) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(12));
        if (!filled) g.setStroke(dp(1), 0x55FFFFFF);
        b.setBackground(g);
        b.setTextColor(filled ? 0xFF1A1A1A : TEXT);
    }
}
