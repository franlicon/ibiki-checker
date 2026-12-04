package com.framel.nomilog;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 会話をずっと録音（AAC 32kbps モノラル、10分ごとにファイル分割）。
 * 1秒ごとに音量を記録、しおり(マーク)を受け付ける。
 */
public class LogService extends Service {

    public static final String ACTION_START = "com.framel.nomilog.START";
    public static final String ACTION_STOP = "com.framel.nomilog.STOP";
    public static final String ACTION_MARK = "com.framel.nomilog.MARK";
    public static final String EXTRA_MEMO = "memo";

    private static final String CH_ID = "log";
    private static final int NOTIF_ID = 1;
    private static final long CHUNK_MS = 10 * 60 * 1000L;

    // UIから覗く状態
    public static volatile boolean running = false;
    public static volatile long startedAt = 0;
    public static volatile float currentDb = -100f;
    public static volatile int markCount = 0;
    public static volatile String sessionPath = null;
    public static volatile String error = null;

    private HandlerThread thread;
    private Handler h;
    private MediaRecorder rec;
    private File dir;
    private int chunkNo = 0;
    private long chunkStartedAt = 0;
    private FileOutputStream levelsOut;
    private PowerManager.WakeLock wakeLock;
    private long lastNotif = 0;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(a)) {
            if (h != null) h.post(this::shutdown);
            else stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_MARK.equals(a)) {
            if (running && h != null) {
                String memo = intent.getStringExtra(EXTRA_MEMO);
                long off = System.currentTimeMillis() - startedAt;
                h.post(() -> {
                    Store.appendMark(dir, off, memo);
                    markCount++;
                    notifyNow();
                });
            }
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;

        createChannel();
        try {
            Notification n = buildNotification("録音スタート");
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(NOTIF_ID, n);
        } catch (Exception e) {
            error = "録音を開始できなかった: " + e.getMessage();
            stopSelf();
            return START_NOT_STICKY;
        }

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nomilog:rec");
        wakeLock.acquire(12L * 60 * 60 * 1000);

        startedAt = System.currentTimeMillis();
        String name = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(startedAt));
        dir = new File(Store.root(this), name);
        dir.mkdirs();
        sessionPath = dir.getAbsolutePath();
        Store.Meta m = new Store.Meta();
        m.start = startedAt;
        Store.writeMeta(dir, m);
        try {
            levelsOut = new FileOutputStream(new File(dir, "levels.bin"), true);
        } catch (IOException ignored) {
        }

        error = null;
        markCount = 0;
        chunkNo = 0;
        running = true;

        thread = new HandlerThread("nomilog");
        thread.start();
        h = new Handler(thread.getLooper());
        h.post(() -> {
            if (!startChunk()) {
                error = "マイクを開けなかった（他のアプリが使用中かも）";
                shutdown();
                return;
            }
            h.postDelayed(tick, 1000);
        });
        return START_NOT_STICKY;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            int amp = 0;
            try {
                if (rec != null) amp = rec.getMaxAmplitude();
            } catch (Exception ignored) {
            }
            float db = amp > 0 ? (float) (20 * Math.log10(amp / 32768.0)) : -100f;
            currentDb = db;
            try {
                if (levelsOut != null) levelsOut.write(Math.max(0, Math.min(100, Math.round(db + 100))));
            } catch (IOException ignored) {
            }

            long now = System.currentTimeMillis();
            if (now - chunkStartedAt >= CHUNK_MS) {
                stopChunk();
                if (!startChunk()) {
                    // 1回だけ再挑戦
                    if (!startChunk()) error = "録音の切り替えに失敗";
                }
            }
            if (now - lastNotif > 60_000) notifyNow();
            h.postDelayed(this, 1000);
        }
    };

    private boolean startChunk() {
        String file = String.format(Locale.US, "part_%03d.m4a", chunkNo);
        File f = new File(dir, file);
        @SuppressWarnings("deprecation")
        MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            r.setAudioChannels(1);
            r.setAudioSamplingRate(22050);
            r.setAudioEncodingBitRate(32000);
            r.setOutputFile(f.getAbsolutePath());
            r.setOnErrorListener((mr, what, extra) -> error = "録音エラー " + what + "/" + extra);
            r.prepare();
            r.start();
        } catch (Exception e) {
            try {
                r.release();
            } catch (Exception ignored) {
            }
            f.delete();
            return false;
        }
        rec = r;
        chunkStartedAt = System.currentTimeMillis();
        Store.appendChunk(dir, file, chunkStartedAt - startedAt);
        chunkNo++;
        return true;
    }

    private void stopChunk() {
        if (rec == null) return;
        try {
            rec.stop();
        } catch (Exception ignored) {
            // 短すぎて何も録れてない場合など
        }
        try {
            rec.release();
        } catch (Exception ignored) {
        }
        rec = null;
    }

    private void shutdown() {
        running = false;
        stopChunk();
        try {
            if (levelsOut != null) levelsOut.close();
        } catch (IOException ignored) {
        }
        if (dir != null) {
            Store.Meta m = Store.readMeta(dir);
            m.end = System.currentTimeMillis();
            Store.writeMeta(dir, m);
        }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        if (thread != null) thread.quitSafely();
    }

    @Override
    public void onDestroy() {
        if (running) {
            // 強制終了されたときもできるだけ後始末
            running = false;
            stopChunk();
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        }
        super.onDestroy();
    }

    private void notifyNow() {
        lastNotif = System.currentTimeMillis();
        String txt = "録音中 " + Store.hms((lastNotif - startedAt) / 1000) + " ・ しおり " + markCount;
        getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification(txt));
    }

    private void createChannel() {
        NotificationChannel ch = new NotificationChannel(CH_ID, "録音中の通知", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent piOpen = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        PendingIntent piMark = PendingIntent.getService(this, 1,
                new Intent(this, LogService.class).setAction(ACTION_MARK), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent piStop = PendingIntent.getService(this, 2,
                new Intent(this, LogService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH_ID)
                .setSmallIcon(R.drawable.ic_stat_rec)
                .setContentTitle("🍺 飲みログ")
                .setContentText(text)
                .setContentIntent(piOpen)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "📌 しおり", piMark).build())
                .addAction(new Notification.Action.Builder(null, "停止", piStop).build())
                .build();
    }
}
