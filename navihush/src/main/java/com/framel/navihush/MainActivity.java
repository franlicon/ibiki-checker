package com.framel.navihush;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import static com.framel.navihush.Ui.*;

public class MainActivity extends Activity {

    private TextView status, live, navVolLabel, holdLabel, logView;
    private Button mainBtn;
    private SeekBar navVolBar;
    private AudioManager am;
    private final Handler h = new Handler(Looper.getMainLooper());

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            h.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(this, 18), dp(this, 28), dp(this, 18), dp(this, 18));
        sv.addView(root);

        root.addView(bold(this, "ナビしずか 🗺️🔉", 26, TEXT));
        TextView hint = text(this, "Googleマップがしゃべる瞬間だけメディア音量を下げて、終わったら戻すアプリ。"
                + "普段のメディア音量は動画がちゃんと聞こえる大きさにしといてOK。", 13, SUB);
        hint.setPadding(0, dp(this, 4), 0, dp(this, 14));
        root.addView(hint);

        // ---- ON/OFF ----
        LinearLayout card = card(this);
        status = bold(this, "", 18, TEXT);
        card.addView(status);
        live = text(this, "", 13, SUB);
        live.setPadding(0, dp(this, 4), 0, dp(this, 10));
        card.addView(live);
        mainBtn = button(this, "", ACCENT, 0xFF0F1620, 18);
        mainBtn.setOnClickListener(v -> toggle());
        card.addView(mainBtn, new LinearLayout.LayoutParams(-1, dp(this, 60)));
        root.addView(card);

        // ---- ナビ中の音量 ----
        LinearLayout c2 = card(this);
        c2.addView(bold(this, "ナビがしゃべる時の音量", 16, TEXT));
        TextView d2 = text(this, "ナビ中はメディア音量をこの値まで下げる（動画もこの間だけ小さくなる）。"
                + "普段の音量がこれ以下なら何もしない。", 12, SUB);
        d2.setPadding(0, dp(this, 2), 0, dp(this, 6));
        c2.addView(d2);
        navVolLabel = bold(this, "", 22, ACCENT);
        c2.addView(navVolLabel);
        navVolBar = new SeekBar(this);
        navVolBar.setMax(max);
        navVolBar.setProgress(HushService.navVolume(this, max));
        navVolBar.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) HushService.prefs(MainActivity.this).edit().putInt("navVol", p).apply();
                refresh();
            }
        });
        c2.addView(navVolBar);
        Button now = button(this, "今のメディア音量をナビ用にする", CARD, ACCENT, 13);
        now.setBackground(round(this, 0xFF24323F, 10));
        now.setOnClickListener(v -> {
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            navVolBar.setProgress(cur);
            HushService.prefs(this).edit().putInt("navVol", cur).apply();
            refresh();
        });
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, dp(this, 44));
        nlp.topMargin = dp(this, 6);
        c2.addView(now, nlp);
        root.addView(c2);

        // ---- 戻すまでの待ち ----
        LinearLayout c3 = card(this);
        c3.addView(bold(this, "戻すまでの待ち時間", 16, TEXT));
        TextView d3 = text(this, "ナビの声が止まってから音量を戻すまで。短いと「次の案内」の頭でまた大きくなりがち。", 12, SUB);
        d3.setPadding(0, dp(this, 2), 0, dp(this, 6));
        c3.addView(d3);
        holdLabel = bold(this, "", 18, ACCENT);
        c3.addView(holdLabel);
        SeekBar hold = new SeekBar(this);
        hold.setMax(27); // 0.3〜3.0秒（0.1刻み）
        hold.setProgress(Math.max(0, Math.min(27, HushService.holdMs(this) / 100 - 3)));
        hold.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) HushService.prefs(MainActivity.this).edit().putInt("holdMs", (p + 3) * 100).apply();
                refresh();
            }
        });
        c3.addView(hold);
        root.addView(c3);

        // ---- 反応する音の種類 ----
        LinearLayout c4 = card(this);
        c4.addView(bold(this, "反応する音の種類", 16, TEXT));
        TextView d4 = text(this, "ふつうは「ナビ案内」だけでOK。下のログで、マップがしゃべった時に何が出てるか見て調整してね。", 12, SUB);
        d4.setPadding(0, dp(this, 2), 0, dp(this, 4));
        c4.addView(d4);
        for (int u : HushService.TARGET_USAGES) {
            CheckBox cb = new CheckBox(this);
            cb.setText(HushService.usageName(u));
            cb.setTextColor(TEXT);
            cb.setTextSize(15);
            cb.setChecked(HushService.isTarget(this, u));
            cb.setOnCheckedChangeListener((v, on) ->
                    HushService.prefs(this).edit().putBoolean("u" + u, on).apply());
            c4.addView(cb);
        }
        root.addView(c4);

        // ---- モニター ----
        LinearLayout c5 = card(this);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView lt = bold(this, "モニター（いま鳴ってる音）", 16, TEXT);
        row.addView(lt, new LinearLayout.LayoutParams(0, -2, 1));
        Button clr = button(this, "クリア", 0xFF24323F, SUB, 12);
        clr.setOnClickListener(v -> {
            HushService.clearLog();
            refresh();
        });
        row.addView(clr, new LinearLayout.LayoutParams(dp(this, 72), dp(this, 34)));
        c5.addView(row);
        logView = text(this, "", 12, SUB);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setPadding(0, dp(this, 8), 0, 0);
        c5.addView(logView);
        root.addView(c5);

        TextView tip = text(this, "うまく動かない時は、設定 → アプリ → ナビしずか → バッテリー →「制限なし」にしてね。", 12, SUB);
        tip.setPadding(0, dp(this, 6), 0, 0);
        root.addView(tip);

        setContentView(sv);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        h.post(tick);
    }

    @Override
    protected void onPause() {
        h.removeCallbacks(tick);
        super.onPause();
    }

    private void toggle() {
        Intent i = new Intent(this, HushService.class);
        if (HushService.running) {
            i.setAction(HushService.ACTION_STOP);
            startService(i);
        } else {
            i.setAction(HushService.ACTION_START);
            startForegroundService(i);
        }
        h.postDelayed(this::refresh, 300);
    }

    private void refresh() {
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        boolean on = HushService.running;
        if (!on) {
            status.setText("⏸ 止まってる");
            status.setTextColor(SUB);
        } else if (HushService.ducking) {
            status.setText("🔉 ナビ中 → 音量下げてる");
            status.setTextColor(ACCENT);
        } else {
            status.setText("👀 見張り中");
            status.setTextColor(TEXT);
        }
        String np = HushService.nowPlaying;
        live.setText("メディア音量 " + cur + " / " + max
                + (on ? "\nいま鳴ってる: " + (np.isEmpty() ? "なし" : np)
                + "\nナビで下げた回数: " + HushService.duckCount : ""));
        mainBtn.setText(on ? "止める" : "見張りスタート");
        mainBtn.setBackground(round(this, on ? 0xFF3A4A5A : ACCENT, 12));
        mainBtn.setTextColor(on ? TEXT : 0xFF0F1620);

        navVolLabel.setText(navVolBar.getProgress() + " / " + max
                + (cur <= navVolBar.getProgress() ? "  （今の音量以上だから下がらない）" : ""));
        holdLabel.setText(String.format(java.util.Locale.US, "%.1f 秒", HushService.holdMs(this) / 1000f));
        logView.setText(HushService.logText());
    }

    /** SeekBarのリスナー省略用 */
    abstract static class SimpleSeek implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onStartTrackingTouch(SeekBar s) {
        }

        @Override
        public void onStopTrackingTouch(SeekBar s) {
        }
    }
}
