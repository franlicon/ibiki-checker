package com.framel.navihush;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * ほかのアプリが鳴らしてる音の「種類」を見張って、
 * ナビ案内の音が鳴ってる間だけメディア音量を下げる → 終わったら戻す。
 *
 * Androidはアプリ別音量をいじれないけど、「今どの種類の音が鳴ってるか」は
 * AudioPlaybackCallback で普通のアプリでも見えるので、それを使う。
 */
public class HushService extends Service {

    public static final String ACTION_START = "com.framel.navihush.START";
    public static final String ACTION_STOP = "com.framel.navihush.STOP";

    private static final String CH_ID = "hush";
    private static final int NOTIF_ID = 1;
    /** ナビ音がこれ以上ずっと鳴りっぱなし判定なら「止まったのが見えてない」とみなして戻す */
    private static final long STUCK_MS = 25_000;

    // ---- UIから覗く状態 ----
    public static volatile boolean running = false;
    public static volatile boolean ducking = false;
    public static volatile String nowPlaying = "";
    public static volatile int duckCount = 0;
    private static final ArrayList<String> LOG = new ArrayList<>();

    private AudioManager am;
    private final Handler h = new Handler(Looper.getMainLooper());
    private int savedVol = -1;     // 下げる前の音量（戻す先）
    private int appliedVol = -1;   // こっちが設定した音量
    private boolean stuck = false; // 鳴りっぱなし判定で一旦あきらめ中
    private boolean lastTargetActive = false;

    private static Method getPlayerState;
    private static boolean reflTried = false;

    private final AudioManager.AudioPlaybackCallback cb = new AudioManager.AudioPlaybackCallback() {
        @Override
        public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
            handle(configs);
        }
    };

    private final Runnable restoreTask = this::restore;

    private final Runnable stuckTask = () -> {
        if (ducking) {
            log("⚠ ナビ音が" + (STUCK_MS / 1000) + "秒以上つづいてる判定 → いったん音量を戻す（止まったのが見えない機種かも）");
            stuck = true;
            restore();
        }
    };

    // ================= 設定 =================

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("p", MODE_PRIVATE);
    }

    /** ナビ中の音量（-1 = 未設定 → 最大の1/3） */
    public static int navVolume(Context c, int max) {
        int v = prefs(c).getInt("navVol", -1);
        if (v < 0) v = Math.max(1, max / 3);
        return Math.min(v, max);
    }

    public static int holdMs(Context c) {
        return prefs(c).getInt("holdMs", 1200);
    }

    /** 反応する音の種類 */
    public static final int[] TARGET_USAGES = {
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
            AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
            AudioAttributes.USAGE_ASSISTANT,
            AudioAttributes.USAGE_NOTIFICATION,
    };

    public static boolean isTarget(Context c, int usage) {
        boolean def = usage == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE;
        return prefs(c).getBoolean("u" + usage, def);
    }

    public static String usageName(int u) {
        switch (u) {
            case AudioAttributes.USAGE_MEDIA: return "メディア(動画/音楽)";
            case AudioAttributes.USAGE_GAME: return "ゲーム";
            case AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE: return "ナビ案内";
            case AudioAttributes.USAGE_ASSISTANCE_SONIFICATION: return "操作音・効果音";
            case AudioAttributes.USAGE_ASSISTANT: return "アシスタント";
            case AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY: return "読み上げ";
            case AudioAttributes.USAGE_NOTIFICATION: return "通知";
            case AudioAttributes.USAGE_NOTIFICATION_RINGTONE: return "着信音";
            case AudioAttributes.USAGE_ALARM: return "アラーム";
            case AudioAttributes.USAGE_VOICE_COMMUNICATION: return "通話";
            case AudioAttributes.USAGE_UNKNOWN: return "不明";
            default: return "その他(" + u + ")";
        }
    }

    // ================= ログ =================

    public static void log(String s) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (LOG) {
            LOG.add(0, t + "  " + s);
            while (LOG.size() > 80) LOG.remove(LOG.size() - 1);
        }
    }

    public static String logText() {
        synchronized (LOG) {
            if (LOG.isEmpty()) return "（まだなにもない）";
            return String.join("\n", LOG);
        }
    }

    public static void clearLog() {
        synchronized (LOG) {
            LOG.clear();
        }
    }

    // ================= ライフサイクル =================

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(a)) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) return START_STICKY;

        createChannel();
        try {
            Notification n = buildNotification();
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(NOTIF_ID, n);
        } catch (Exception e) {
            log("❌ 開始できなかった: " + e.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }

        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        am.registerAudioPlaybackCallback(cb, h);
        running = true;
        log("▶ 見張りスタート（メディア音量 " + am.getStreamVolume(AudioManager.STREAM_MUSIC)
                + "/" + am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) + "）");
        handle(am.getActivePlaybackConfigurations());
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        h.removeCallbacksAndMessages(null);
        running = false;
        if (am != null) {
            am.unregisterAudioPlaybackCallback(cb);
            if (ducking) restore();
        }
        ducking = false;
        nowPlaying = "";
        log("■ 見張りストップ");
        super.onDestroy();
    }

    // ================= 本体 =================

    /** プレイヤーが本当に「再生中」か。隠しAPIなので読めなければ「再生中」扱い */
    private static boolean isPlaying(AudioPlaybackConfiguration c) {
        if (!reflTried) {
            reflTried = true;
            try {
                getPlayerState = AudioPlaybackConfiguration.class.getMethod("getPlayerState");
            } catch (Throwable t) {
                getPlayerState = null;
            }
        }
        if (getPlayerState == null) return true;
        try {
            int st = (Integer) getPlayerState.invoke(c);
            // 2 = STARTED。-1(UNKNOWN) は判断できないので再生中扱い
            return st == 2 || st == -1;
        } catch (Throwable t) {
            return true;
        }
    }

    private void handle(List<AudioPlaybackConfiguration> configs) {
        if (!running || configs == null) return;
        boolean targetActive = false;
        TreeSet<String> names = new TreeSet<>();
        for (AudioPlaybackConfiguration c : configs) {
            if (!isPlaying(c)) continue;
            AudioAttributes aa = c.getAudioAttributes();
            if (aa == null) continue;
            int u = aa.getUsage();
            names.add(usageName(u));
            if (isTarget(this, u)) targetActive = true;
        }
        String now = String.join(" + ", names);
        if (!now.equals(nowPlaying)) {
            nowPlaying = now;
            log("🎧 " + (now.isEmpty() ? "（なにも鳴ってない）" : now));
        }

        if (!targetActive) stuck = false; // 一回止まったら次からまた反応する
        if (targetActive && !lastTargetActive) duckCount++;
        lastTargetActive = targetActive;

        if (targetActive && !stuck) {
            h.removeCallbacks(restoreTask);
            duck();
        } else if (ducking) {
            h.removeCallbacks(restoreTask);
            h.postDelayed(restoreTask, holdMs(this));
        }
    }

    private void duck() {
        if (ducking) return;
        ducking = true;
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int target = navVolume(this, max);
        if (cur <= target) {
            savedVol = -1;
            appliedVol = -1;
            log("🔈 ナビ音きた（もともと " + cur + " で設定値以下なので触らない）");
        } else {
            savedVol = cur;
            setVol(target);
            appliedVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            log("🔉 ナビ音きた → 音量 " + cur + " → " + target);
        }
        h.removeCallbacks(stuckTask);
        h.postDelayed(stuckTask, STUCK_MS);
        updateNotification();
    }

    private void restore() {
        h.removeCallbacks(restoreTask);
        h.removeCallbacks(stuckTask);
        if (!ducking) return;
        ducking = false;
        if (savedVol >= 0) {
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (cur == appliedVol) {
                setVol(savedVol);
                log("🔊 ナビ音おわり → 音量 " + savedVol + " に戻した");
            } else {
                log("✋ ナビ中に音量が手で変えられてたので戻さない（今 " + cur + "）");
            }
        }
        savedVol = -1;
        appliedVol = -1;
        updateNotification();
    }

    private void setVol(int v) {
        try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0); // 0 = 音量バーを出さない
        } catch (Exception e) {
            log("❌ 音量を変えられなかった: " + e.getMessage());
        }
    }

    // ================= 通知 =================

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CH_ID, "見張り中", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, HushService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        String text = ducking ? "🔉 ナビがしゃべってる → 音量下げ中" : "ナビ音を見張り中";
        return new Notification.Builder(this, CH_ID)
                .setSmallIcon(R.drawable.ic_stat_vol)
                .setContentTitle("ナビしずか")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, "停止", stop).build())
                .build();
    }

    private void updateNotification() {
        if (!running) return;
        try {
            getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification());
        } catch (Exception ignored) {
        }
    }
}
