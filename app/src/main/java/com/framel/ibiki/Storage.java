package com.framel.ibiki;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * セッション = 1晩ぶんのフォルダ。
 *   meta.txt    : 1行目 開始時刻(ms) / 2行目 終了時刻(ms)
 *   levels.bin  : 1秒ごとの最大音量 (byte, dBFS+100 を 0..100 にクランプ)
 *   events.txt  : 開始秒,長さ秒,ピークdBFS,ファイル名[,低音%,重心Hz,バースト数,平均間隔,ばらつき,スコア]
 *   clip_*.wav  : 検出した音のクリップ (16kHz mono 16bit)
 */
public class Storage {

    public static final int SAMPLE_RATE = 16000;

    public static File root(Context c) {
        File base = c.getExternalFilesDir(null);
        if (base == null) base = c.getFilesDir();
        File d = new File(base, "sessions");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static List<File> listSessions(Context c) {
        File[] fs = root(c).listFiles(File::isDirectory);
        List<File> out = new ArrayList<>();
        if (fs == null) return out;
        Arrays.sort(fs, (a, b) -> b.getName().compareTo(a.getName()));
        out.addAll(Arrays.asList(fs));
        return out;
    }

    public static class Meta {
        public long start;
        public long end; // 0 = 不明/録音中
        public float margin = Float.NaN;
        public float absMin = Float.NaN;
    }

    public static Meta readMeta(File dir) {
        Meta m = new Meta();
        File f = new File(dir, "meta.txt");
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String l1 = r.readLine();
            String l2 = r.readLine();
            String l3 = r.readLine();
            if (l1 != null) m.start = Long.parseLong(l1.trim());
            if (l2 != null && !l2.trim().isEmpty()) m.end = Long.parseLong(l2.trim());
            if (l3 != null && l3.contains(",")) {
                String[] p = l3.trim().split(",");
                m.margin = Float.parseFloat(p[0]);
                m.absMin = Float.parseFloat(p[1]);
            }
        } catch (Exception ignored) {
        }
        return m;
    }

    public static class Event {
        public int startSec;
        public float durSec;
        public float peakDb;
        public String file;
        public float lowPct = -1, centroid = -1, meanInt = 0, cv = 0;
        public int bursts = 0;
        public int score = -1; // -1 = 旧バージョンの記録で未判定
    }

    public static List<Event> readEvents(File dir) {
        List<Event> list = new ArrayList<>();
        File f = new File(dir, "events.txt");
        if (!f.exists()) return list;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split(",");
                if (p.length < 4) continue;
                Event e = new Event();
                try {
                    e.startSec = Integer.parseInt(p[0]);
                    e.durSec = Float.parseFloat(p[1]);
                    e.peakDb = Float.parseFloat(p[2]);
                } catch (NumberFormatException ex) {
                    continue;
                }
                e.file = p[3];
                if (p.length >= 10) {
                    try {
                        e.lowPct = Float.parseFloat(p[4]);
                        e.centroid = Float.parseFloat(p[5]);
                        e.bursts = Integer.parseInt(p[6]);
                        e.meanInt = Float.parseFloat(p[7]);
                        e.cv = Float.parseFloat(p[8]);
                        e.score = Integer.parseInt(p[9]);
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (new File(dir, e.file).exists()) list.add(e);
            }
        } catch (IOException ignored) {
        }
        return list;
    }

    public static byte[] readLevels(File dir) {
        File f = new File(dir, "levels.bin");
        if (!f.exists()) return new byte[0];
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
        } catch (IOException ignored) {
        }
        return b;
    }

    public static void deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }

    /** クリップを「ダウンロード/IbikiChecker」にコピー（LINE等で送れるように） */
    public static boolean exportToDownloads(Context c, File src, String displayName) {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/IbikiChecker");
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) return false;
        try (InputStream in = new FileInputStream(src);
             OutputStream out = cr.openOutputStream(uri)) {
            if (out == null) return false;
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * ダウンロード/<relDir> にファイルを書き出してUriを返す。
     * 同名ファイル(このアプリが作ったもの)があれば上書きして使い回す。失敗時 null
     */
    public static Uri exportBytes(Context c, String relDir, String name, String mime, InputStream src) {
        ContentResolver cr = c.getContentResolver();
        String rel = "Download/" + relDir + "/";
        Uri col = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        Uri uri = null;
        try (android.database.Cursor cur = cr.query(col, new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                new String[]{rel, name}, null)) {
            if (cur != null && cur.moveToFirst()) {
                uri = android.content.ContentUris.withAppendedId(col, cur.getLong(0));
            }
        } catch (Exception ignored) {
        }
        if (uri == null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
            uri = cr.insert(col, v);
            if (uri == null) return null;
        }
        try (OutputStream out = cr.openOutputStream(uri, "wt")) {
            if (out == null) return null;
            byte[] buf = new byte[8192];
            int n;
            while ((n = src.read(buf)) > 0) out.write(buf, 0, n);
            return uri;
        } catch (Exception e) {
            return null;
        }
    }

    /** まとめ音声の区切り: ピッ(0.3秒) + 無音(0.5秒) */
    public static final float SEP_SEC = 0.8f;

    /** クリップ(WAV)の長さ秒 */
    public static float wavSec(File f) {
        return Math.max(0, f.length() - 44) / (SAMPLE_RATE * 2f);
    }

    /** 複数クリップを区切り音つきで1本のWAVに結合 */
    public static boolean mergeClips(File dir, List<Event> evs, File out) {
        try {
            WavWriter w = new WavWriter(out);
            int beepN = (int) (SAMPLE_RATE * 0.3f), gapN = (int) (SAMPLE_RATE * 0.5f);
            short[] sep = new short[beepN + gapN];
            for (int i = 0; i < beepN; i++) {
                double env = Math.min(1, Math.min(i, beepN - i) / 400.0); // プチノイズ防止
                sep[i] = (short) (6000 * env * Math.sin(2 * Math.PI * 1000 * i / SAMPLE_RATE));
            }
            byte[] buf = new byte[16384];
            short[] sb = new short[buf.length / 2];
            for (Event e : evs) {
                w.write(sep, 0, sep.length);
                try (InputStream in = new FileInputStream(new File(dir, e.file))) {
                    long skip = 44;
                    while (skip > 0) {
                        long k = in.skip(skip);
                        if (k <= 0) break;
                        skip -= k;
                    }
                    int carry = -1, n;
                    while ((n = in.read(buf)) > 0) {
                        int cnt = 0, i = 0;
                        if (carry >= 0) {
                            sb[cnt++] = (short) ((carry & 0xff) | (buf[0] << 8));
                            i = 1;
                            carry = -1;
                        }
                        for (; i + 1 < n; i += 2) sb[cnt++] = (short) ((buf[i] & 0xff) | (buf[i + 1] << 8));
                        if (i < n) carry = buf[i] & 0xff;
                        w.write(sb, 0, cnt);
                    }
                }
            }
            w.close();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public static Uri exportFile(Context c, String relDir, String name, String mime, File f) {
        try (InputStream in = new FileInputStream(f)) {
            return exportBytes(c, relDir, name, mime, in);
        } catch (IOException e) {
            return null;
        }
    }

    public static Uri exportString(Context c, String relDir, String name, String text) {
        return exportBytes(c, relDir, name, "text/markdown",
                new java.io.ByteArrayInputStream(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    /** テキストを「ダウンロード/IbikiChecker」に保存 */
    public static boolean exportText(Context c, String text, String displayName) {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/IbikiChecker");
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) return false;
        try (OutputStream out = cr.openOutputStream(uri)) {
            if (out == null) return false;
            out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** シンプルなWAV書き出し。close時にヘッダのサイズを書き戻す */
    public static class WavWriter {
        private final File file;
        private final FileOutputStream out;
        private long dataBytes = 0;
        private final byte[] tmp = new byte[SAMPLE_RATE * 2];

        public WavWriter(File file) throws IOException {
            this.file = file;
            this.out = new FileOutputStream(file);
            out.write(new byte[44]); // 仮ヘッダ
        }

        public void write(short[] s, int off, int len) throws IOException {
            while (len > 0) {
                int n = Math.min(len, tmp.length / 2);
                for (int i = 0; i < n; i++) {
                    short v = s[off + i];
                    tmp[i * 2] = (byte) (v & 0xff);
                    tmp[i * 2 + 1] = (byte) ((v >> 8) & 0xff);
                }
                out.write(tmp, 0, n * 2);
                dataBytes += n * 2L;
                off += n;
                len -= n;
            }
        }

        public void close() throws IOException {
            out.close();
            try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                raf.seek(0);
                raf.write(header(dataBytes));
            }
        }

        private static byte[] header(long dataLen) {
            int sr = SAMPLE_RATE;
            int byteRate = sr * 2;
            long riff = dataLen + 36;
            byte[] h = new byte[44];
            putStr(h, 0, "RIFF");
            putInt(h, 4, (int) riff);
            putStr(h, 8, "WAVE");
            putStr(h, 12, "fmt ");
            putInt(h, 16, 16);
            putShort(h, 20, 1);  // PCM
            putShort(h, 22, 1);  // mono
            putInt(h, 24, sr);
            putInt(h, 28, byteRate);
            putShort(h, 32, 2);
            putShort(h, 34, 16);
            putStr(h, 36, "data");
            putInt(h, 40, (int) dataLen);
            return h;
        }

        private static void putStr(byte[] b, int o, String s) {
            for (int i = 0; i < 4; i++) b[o + i] = (byte) s.charAt(i);
        }

        private static void putInt(byte[] b, int o, int v) {
            b[o] = (byte) v;
            b[o + 1] = (byte) (v >> 8);
            b[o + 2] = (byte) (v >> 16);
            b[o + 3] = (byte) (v >> 24);
        }

        private static void putShort(byte[] b, int o, int v) {
            b[o] = (byte) v;
            b[o + 1] = (byte) (v >> 8);
        }
    }

    public static String hms(long sec) {
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s);
    }
}
