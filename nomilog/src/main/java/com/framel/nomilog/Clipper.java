package com.framel.nomilog;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.nio.ByteBuffer;

/** m4a から時間範囲を再エンコードなしで切り出す */
public class Clipper {

    /** src の [fromMs, toMs) を out(m4a) に書く。成功で true */
    public static boolean cut(File src, long fromMs, long toMs, File out) {
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mux = null;
        boolean started = false;
        try {
            ex.setDataSource(src.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0) return false;
            ex.selectTrack(track);

            mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outTrack = mux.addTrack(fmt);
            mux.start();
            started = true;

            long fromUs = fromMs * 1000, toUs = toMs * 1000;
            ex.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            int cap = fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) ? fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) : 64 * 1024;
            ByteBuffer buf = ByteBuffer.allocate(Math.max(cap, 16 * 1024));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long base = -1;
            int written = 0;
            while (true) {
                int n = ex.readSampleData(buf, 0);
                if (n < 0) break;
                long t = ex.getSampleTime();
                if (t >= toUs) break;
                if (t >= fromUs || base >= 0) {
                    if (base < 0) base = t;
                    info.offset = 0;
                    info.size = n;
                    info.presentationTimeUs = t - base;
                    info.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    mux.writeSampleData(outTrack, buf, info);
                    written++;
                }
                ex.advance();
            }
            return written > 0;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                if (mux != null) {
                    if (started) mux.stop();
                    mux.release();
                }
            } catch (Exception ignored) {
            }
            ex.release();
        }
    }
}
