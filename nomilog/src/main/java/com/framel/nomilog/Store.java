package com.framel.nomilog;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 1回の飲み会 = 1フォルダ
 *   meta.txt   : 開始ms / 終了ms / タイトル
 *   chunks.txt : ファイル名,開始オフセットms（10分ごとの分割ファイル）
 *   levels.bin : 1秒ごとの音量(byte, dBFS+100)
 *   marks.txt  : オフセットms<TAB>メモ
 *   part_000.m4a ...
 */
public class Store {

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

    // ---- meta ----
    public static class Meta {
        public long start, end;
        public String title = "";
    }

    public static Meta readMeta(File dir) {
        Meta m = new Meta();
        try (BufferedReader r = new BufferedReader(new FileReader(new File(dir, "meta.txt")))) {
            String l1 = r.readLine(), l2 = r.readLine(), l3 = r.readLine();
            if (l1 != null) m.start = Long.parseLong(l1.trim());
            if (l2 != null && !l2.trim().isEmpty()) m.end = Long.parseLong(l2.trim());
            if (l3 != null) m.title = l3.trim();
        } catch (Exception ignored) {
        }
        return m;
    }

    public static void writeMeta(File dir, Meta m) {
        try (FileWriter w = new FileWriter(new File(dir, "meta.txt"), false)) {
            w.write(m.start + "\n" + (m.end > 0 ? m.end : "") + "\n" + m.title.replace("\n", " ") + "\n");
        } catch (IOException ignored) {
        }
    }

    // ---- chunks ----
    public static class Chunk {
        public String file;
        public long offsetMs;
        public long durMs; // 次のチャンクまで or 全体の終わりまで
    }

    public static List<Chunk> readChunks(File dir) {
        List<Chunk> list = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader(new File(dir, "chunks.txt")))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split(",");
                if (p.length < 2) continue;
                Chunk c = new Chunk();
                c.file = p[0];
                try {
                    c.offsetMs = Long.parseLong(p[1].trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                if (new File(dir, c.file).exists()) list.add(c);
            }
        } catch (IOException ignored) {
        }
        long total = totalMs(dir);
        for (int i = 0; i < list.size(); i++) {
            long next = i + 1 < list.size() ? list.get(i + 1).offsetMs : Math.max(total, list.get(i).offsetMs);
            list.get(i).durMs = Math.max(0, next - list.get(i).offsetMs);
        }
        return list;
    }

    public static void appendChunk(File dir, String file, long offsetMs) {
        append(new File(dir, "chunks.txt"), file + "," + offsetMs + "\n");
    }

    // ---- marks ----
    public static class Mark {
        public long offsetMs;
        public String memo;
    }

    public static List<Mark> readMarks(File dir) {
        List<Mark> list = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader(new File(dir, "marks.txt")))) {
            String line;
            while ((line = r.readLine()) != null) {
                int t = line.indexOf('\t');
                Mark m = new Mark();
                try {
                    m.offsetMs = Long.parseLong(t >= 0 ? line.substring(0, t) : line);
                } catch (NumberFormatException e) {
                    continue;
                }
                m.memo = t >= 0 ? line.substring(t + 1) : "";
                list.add(m);
            }
        } catch (IOException ignored) {
        }
        return list;
    }

    public static void appendMark(File dir, long offsetMs, String memo) {
        String m = memo == null ? "" : memo.replace("\n", " ").replace("\t", " ");
        append(new File(dir, "marks.txt"), offsetMs + "\t" + m + "\n");
    }

    // ---- levels ----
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

    /** 記録の長さ: 終了時刻があればそれ、なければ levels の秒数 */
    public static long totalMs(File dir) {
        Meta m = readMeta(dir);
        if (m.end > m.start) return m.end - m.start;
        File f = new File(dir, "levels.bin");
        return f.length() * 1000L;
    }

    public static long dirSize(File dir) {
        long s = 0;
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) s += f.length();
        return s;
    }

    public static void deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }

    private static void append(File f, String s) {
        try (FileWriter w = new FileWriter(f, true)) {
            w.write(s);
        } catch (IOException ignored) {
        }
    }

    // ---- ダウンロードへの書き出し ----
    public static Uri exportStream(Context c, String relDir, String name, String mime, InputStream src) {
        ContentResolver cr = c.getContentResolver();
        String rel = "Download/" + relDir + "/";
        Uri col = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        Uri uri = null;
        try (Cursor cur = cr.query(col, new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                new String[]{rel, name}, null)) {
            if (cur != null && cur.moveToFirst()) uri = ContentUris.withAppendedId(col, cur.getLong(0));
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
            byte[] buf = new byte[16384];
            int n;
            while ((n = src.read(buf)) > 0) out.write(buf, 0, n);
            return uri;
        } catch (Exception e) {
            return null;
        }
    }

    public static Uri exportFile(Context c, String relDir, String name, String mime, File f) {
        try (InputStream in = new FileInputStream(f)) {
            return exportStream(c, relDir, name, mime, in);
        } catch (IOException e) {
            return null;
        }
    }

    public static Uri exportText(Context c, String relDir, String name, String text) {
        return exportStream(c, relDir, name, "text/markdown",
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    public static String hms(long sec) {
        return String.format(Locale.US, "%d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60);
    }

    public static String size(long bytes) {
        if (bytes > 1024 * 1024) return String.format(Locale.US, "%.1fMB", bytes / 1048576f);
        return String.format(Locale.US, "%dKB", bytes / 1024);
    }
}
