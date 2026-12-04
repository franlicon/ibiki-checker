package com.framel.ibiki;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * 一晩中マイクを聞き続けて、
 *  - 1秒ごとの音量を levels.bin に記録
 *  - 周囲の静けさ(ノイズフロア)より一定以上大きい音が来たら、3秒前からクリップ保存
 */
public class RecorderService extends Service {

    public static final String ACTION_START = "com.framel.ibiki.START";
    public static final String ACTION_STOP = "com.framel.ibiki.STOP";
    public static final String EXTRA_MARGIN_DB = "margin";
    public static final String EXTRA_DELAY_MIN = "delay";
    public static final String EXTRA_ABS_MIN = "absmin";

    private static final String CH_ID = "rec";
    private static final int NOTIF_ID = 1;

    private static final int SR = Storage.SAMPLE_RATE;
    private static final int FRAME = SR / 10;            // 100ms
    private static final int PREROLL_FRAMES = 30;        // 3秒
    private static final int HANG_FRAMES = 50;           // 静かになって5秒で区切る（いびきの息継ぎで切れないように）
    private static final int MAX_EVENT_FRAMES = 600;     // 1クリップ最大60秒
    private static final int MIN_LOUD_FRAMES = 5;        // 合計0.5秒未満の「カチッ」は捨てる
    private static final int FLOOR_WINDOW = 3000;        // 直近5分でノイズフロア推定
    private static final int BURST_GAP = 6;              // 0.6秒以上静かなら「次の一発」
    private static final int MAX_CLIPS = 800;

    // UIから覗く用の状態
    public static volatile boolean running = false;
    public static volatile float currentDb = -100f;
    public static volatile float floorDb = -100f;
    public static volatile float thresholdDb = -100f;
    public static volatile int eventCount = 0;
    public static volatile long startedAt = 0;
    public static volatile long activeFrom = 0;
    public static volatile boolean inEvent = false;
    public static volatile String error = null;

    private volatile boolean stopFlag = false;
    private Thread worker;
    private PowerManager.WakeLock wakeLock;
    private float marginDb = 12f;
    private float absMinDb = -48f;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopRecording();
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;

        marginDb = intent != null ? intent.getFloatExtra(EXTRA_MARGIN_DB, 12f) : 12f;
        int delayMin = intent != null ? intent.getIntExtra(EXTRA_DELAY_MIN, 0) : 0;
        absMinDb = intent != null ? intent.getFloatExtra(EXTRA_ABS_MIN, -48f) : -48f;

        createChannel();
        Notification n = buildNotification("録音スタンバイ中…");
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            error = "録音を開始できなかった: " + e.getMessage();
            stopSelf();
            return START_NOT_STICKY;
        }

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ibiki:rec");
        wakeLock.acquire(14L * 60 * 60 * 1000); // 最大14時間

        error = null;
        eventCount = 0;
        startedAt = System.currentTimeMillis();
        activeFrom = startedAt + delayMin * 60_000L;
        stopFlag = false;
        running = true;

        worker = new Thread(this::loop, "ibiki-rec");
        worker.start();
        return START_NOT_STICKY;
    }

    private void stopRecording() {
        stopFlag = true;
        Thread t = worker;
        if (t != null) {
            try {
                t.join(3000);
            } catch (InterruptedException ignored) {
            }
        }
        running = false;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopFlag = true;
        running = false;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @SuppressLint("MissingPermission")
    private void loop() {
        String name = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(startedAt));
        File dir = new File(Storage.root(this), name);
        dir.mkdirs();
        writeMeta(dir, startedAt, 0, marginDb, absMinDb);

        int minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.MIC, SR,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf, FRAME * 2 * 4));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("AudioRecord init失敗");
            rec.startRecording();
        } catch (Exception e) {
            error = "マイクが使えない: " + e.getMessage();
            mainStop();
            return;
        }

        short[] frame = new short[FRAME];
        short[] ring = new short[FRAME * PREROLL_FRAMES]; // プリロール用リングバッファ
        int ringPos = 0;
        boolean ringFull = false;

        float[] hist = new float[FLOOR_WINDOW];
        int histN = 0, histPos = 0;
        float floor = -60f;
        float[] sortBuf = new float[FLOOR_WINDOW];
        Features feat = new Features();
        // イベント中の特徴量
        double fLowSum = 0, fCenSum = 0, fW = 0;
        int bursts = 0;
        long lastBurstStart = 0;
        long[] burstStarts = new long[64];

        BufferedOutputStream levelsOut = null;
        FileWriter eventsOut = null;
        try {
            levelsOut = new BufferedOutputStream(new FileOutputStream(new File(dir, "levels.bin"), true));
            eventsOut = new FileWriter(new File(dir, "events.txt"), true);
        } catch (IOException e) {
            error = "保存先を作れない: " + e.getMessage();
        }

        long frameIdx = 0;
        float secMax = -100f;

        Storage.WavWriter clip = null;
        File clipFile = null;
        long evStartFrame = 0, lastLoud = 0;
        int loudFrames = 0;
        float evPeak = -100f;
        int clips = 0;
        long lastNotif = 0;

        while (!stopFlag) {
            int got = 0;
            while (got < FRAME && !stopFlag) {
                int n = rec.read(frame, got, FRAME - got);
                if (n <= 0) break;
                got += n;
            }
            if (got < FRAME) {
                if (stopFlag) break;
                continue;
            }

            // 音量 (dBFS)
            double sum = 0;
            for (short s : frame) sum += (double) s * s;
            double rms = Math.sqrt(sum / FRAME);
            float db = (float) (20 * Math.log10(Math.max(rms, 1) / 32768.0));
            currentDb = db;
            if (db > secMax) secMax = db;

            // ノイズフロア = 直近60秒の下位20%の音量
            hist[histPos] = db;
            histPos = (histPos + 1) % FLOOR_WINDOW;
            if (histN < FLOOR_WINDOW) histN++;
            if (frameIdx % 10 == 0 && histN >= 20) {
                System.arraycopy(hist, 0, sortBuf, 0, histN);
                Arrays.sort(sortBuf, 0, histN);
                floor = sortBuf[(int) (histN * 0.1f)];
                floorDb = floor;
            }
            float threshold = Math.max(floor + marginDb, absMinDb);
            thresholdDb = threshold;
            boolean loud = db > threshold;
            boolean active = System.currentTimeMillis() >= activeFrom && histN >= 50;

            try {
                if (clip == null) {
                    if (loud && active && clips < MAX_CLIPS) {
                        // イベント開始：プリロール書き込み
                        long startSecInSession = Math.max(0, (frameIdx - (ringFull ? PREROLL_FRAMES : ringPos / FRAME)) / 10);
                        clipFile = new File(dir, "clip_" + startSecInSession + ".wav");
                        clip = new Storage.WavWriter(clipFile);
                        if (ringFull) {
                            clip.write(ring, ringPos, ring.length - ringPos);
                            clip.write(ring, 0, ringPos);
                        } else {
                            clip.write(ring, 0, ringPos);
                        }
                        evStartFrame = frameIdx - (ringFull ? PREROLL_FRAMES : ringPos / FRAME);
                        lastLoud = frameIdx;
                        loudFrames = 0;
                        evPeak = -100f;
                        inEvent = true;
                        fLowSum = 0; fCenSum = 0; fW = 0;
                        bursts = 0;
                        lastBurstStart = -1000;
                    }
                }
                if (clip != null) {
                    clip.write(frame, 0, FRAME);
                    if (loud) {
                        // 0.6秒以上の静けさを挟んだら新しい「一発」
                        if (loudFrames == 0 || frameIdx - lastLoud > BURST_GAP) {
                            if (bursts < burstStarts.length) burstStarts[bursts] = frameIdx;
                            bursts++;
                            lastBurstStart = frameIdx;
                        }
                        lastLoud = frameIdx;
                        loudFrames++;
                        feat.analyze(frame, SR);
                        double w = Math.pow(10, db / 20.0); // 大きい音ほど重く
                        fLowSum += feat.lowRatio * w;
                        fCenSum += feat.centroid * w;
                        fW += w;
                    }
                    if (db > evPeak) evPeak = db;
                    long len = frameIdx - evStartFrame;
                    if (frameIdx - lastLoud > HANG_FRAMES || len > MAX_EVENT_FRAMES || stopFlag) {
                        clip.close();
                        clip = null;
                        inEvent = false;
                        if (loudFrames >= MIN_LOUD_FRAMES) {
                            clips++;
                            eventCount = clips;
                            float dur = (len + 1) / 10f;
                            if (eventsOut != null) {
                                eventsOut.write(eventLine(evStartFrame, dur, evPeak, clipFile.getName(),
                                        fLowSum, fCenSum, fW, burstStarts, bursts));
                                eventsOut.flush();
                            }
                        } else {
                            clipFile.delete();
                        }
                    }
                }
            } catch (IOException e) {
                error = "書き込みエラー: " + e.getMessage();
                clip = null;
                inEvent = false;
            }

            // リングバッファ更新
            System.arraycopy(frame, 0, ring, ringPos, FRAME);
            ringPos += FRAME;
            if (ringPos >= ring.length) {
                ringPos = 0;
                ringFull = true;
            }

            frameIdx++;
            if (frameIdx % 10 == 0) {
                int v = Math.round(secMax + 100);
                v = Math.max(0, Math.min(100, v));
                try {
                    if (levelsOut != null) {
                        levelsOut.write(v);
                        if (frameIdx % 600 == 0) levelsOut.flush();
                    }
                } catch (IOException ignored) {
                }
                secMax = -100f;
            }

            long now = System.currentTimeMillis();
            if (now - lastNotif > 60_000) {
                lastNotif = now;
                String txt = now < activeFrom
                        ? "開始待ち（あと" + ((activeFrom - now) / 60000 + 1) + "分）"
                        : "録音中 " + Storage.hms((now - startedAt) / 1000) + " ・ 検出 " + clips + "回";
                NotificationManager nm = getSystemService(NotificationManager.class);
                nm.notify(NOTIF_ID, buildNotification(txt));
            }
        }

        // 後始末
        try {
            if (clip != null) {
                clip.close();
                if (loudFrames >= MIN_LOUD_FRAMES && eventsOut != null) {
                    float dur = (frameIdx - evStartFrame) / 10f;
                    eventsOut.write(eventLine(evStartFrame, dur, evPeak, clipFile.getName(),
                            fLowSum, fCenSum, fW, burstStarts, bursts));
                } else if (clipFile != null) {
                    clipFile.delete();
                }
            }
            if (levelsOut != null) levelsOut.close();
            if (eventsOut != null) eventsOut.close();
        } catch (IOException ignored) {
        }
        try {
            rec.stop();
        } catch (Exception ignored) {
        }
        rec.release();
        inEvent = false;
        writeMeta(dir, startedAt, System.currentTimeMillis(), marginDb, absMinDb);
    }

    /** events.txt の1行: 開始秒,長さ,ピーク,ファイル,低音%,重心Hz,バースト数,平均間隔秒,間隔ばらつき,スコア */
    private static String eventLine(long startFrame, float dur, float peak, String file,
                                    double lowSum, double cenSum, double w, long[] bs, int bursts) {
        float lowPct = w > 0 ? (float) (lowSum / w * 100) : 0;
        float cen = w > 0 ? (float) (cenSum / w) : 0;
        int nb = Math.min(bursts, bs.length);
        float meanInt = 0, cv = 0;
        if (nb >= 2) {
            float[] iv = new float[nb - 1];
            float sum = 0;
            for (int i = 1; i < nb; i++) {
                iv[i - 1] = (bs[i] - bs[i - 1]) / 10f;
                sum += iv[i - 1];
            }
            meanInt = sum / iv.length;
            float var = 0;
            for (float v : iv) var += (v - meanInt) * (v - meanInt);
            cv = meanInt > 0 ? (float) Math.sqrt(var / iv.length) / meanInt : 0;
        }
        int score = Features.snoreScore(lowPct, cen, bursts, meanInt, cv);
        return String.format(Locale.US, "%d,%.1f,%.1f,%s,%.0f,%.0f,%d,%.1f,%.2f,%d\n",
                startFrame / 10, dur, peak, file, lowPct, cen, bursts, meanInt, cv, score);
    }

    private void mainStop() {
        running = false;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private static void writeMeta(File dir, long start, long end, float margin, float absMin) {
        try (FileWriter w = new FileWriter(new File(dir, "meta.txt"), false)) {
            w.write(start + "\n" + (end > 0 ? String.valueOf(end) : "") + "\n" + margin + "," + absMin + "\n");
        } catch (IOException ignored) {
        }
    }

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CH_ID, "録音中の通知", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent piOpen = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);

        Intent stop = new Intent(this, RecorderService.class).setAction(ACTION_STOP);
        PendingIntent piStop = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);

        Notification.Action act = new Notification.Action.Builder(null, "停止", piStop).build();

        return new Notification.Builder(this, CH_ID)
                .setSmallIcon(R.drawable.ic_stat_mic)
                .setContentTitle("いびきチェッカー")
                .setContentText(text)
                .setContentIntent(piOpen)
                .setOngoing(true)
                .addAction(act)
                .build();
    }
}
