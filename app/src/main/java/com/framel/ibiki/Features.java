package com.framel.ibiki;

/**
 * 100msフレームの音の性質を測る小道具。
 *  - 512点FFTで「低い音(80-500Hz)の割合」と「周波数の重心」
 *  - いびきは低くてリズミカル（2〜8秒ごとにくり返す）なのが特徴
 */
public class Features {

    static final int N = 512;
    private static final float[] WIN = new float[N];
    static {
        for (int i = 0; i < N; i++) WIN[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / (N - 1)));
    }

    private final float[] re = new float[N];
    private final float[] im = new float[N];

    public float lowRatio;   // 0..1
    public float centroid;   // Hz

    /** frame の先頭512サンプルを解析 */
    public void analyze(short[] frame, int sr) {
        double mean = 0;
        for (int i = 0; i < N; i++) mean += frame[i];
        mean /= N;
        for (int i = 0; i < N; i++) {
            re[i] = (float) ((frame[i] - mean) * WIN[i]);
            im[i] = 0;
        }
        fft(re, im);
        float binHz = (float) sr / N;
        int b80 = Math.round(80 / binHz), b500 = Math.round(500 / binHz), b4k = Math.round(4000 / binHz);
        double low = 0, tot = 0, wsum = 0;
        for (int k = b80; k <= b4k; k++) {
            double p = re[k] * re[k] + im[k] * im[k];
            tot += p;
            wsum += p * k * binHz;
            if (k < b500) low += p;
        }
        lowRatio = tot > 0 ? (float) (low / tot) : 0;
        centroid = tot > 0 ? (float) (wsum / tot) : 0;
    }

    private static void fft(float[] re, float[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                float t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            float wr = (float) Math.cos(ang), wi = (float) Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                float cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int a = i + k, b = i + k + len / 2;
                    float xr = re[b] * cr - im[b] * ci;
                    float xi = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi;
                    re[a] += xr; im[a] += xi;
                    float ncr = cr * wr - ci * wi;
                    ci = cr * wi + ci * wr;
                    cr = ncr;
                }
            }
        }
    }

    /**
     * いびきっぽさ 0..100。
     * 低音の割合・重心・くり返しのリズムで判定（ざっくりヒューリスティック）
     */
    public static int snoreScore(float lowPct, float centroid, int bursts, float meanInt, float cv) {
        float s = 0;
        // 低い音か (最大40)
        s += clamp((lowPct - 30f) / 40f) * 40f;
        // 重心が低いか (最大20) 300Hz以下で満点、1200Hzで0
        s += clamp((1200f - centroid) / 900f) * 20f;
        // リズム (最大40)
        if (bursts >= 3 && meanInt >= 1.8f && meanInt <= 8f) {
            // 間隔のばらつき(cv)が0.2以下で満点、0.7以上でも最低10点
            s += Math.max(10f, 40f * clamp((0.7f - cv) / 0.5f));
        } else if (bursts == 2 && meanInt >= 1.8f && meanInt <= 8f) {
            s += 15f;
        }
        // 1発だけの音(咳・物音)はリズムが分からないので「かも」止まり
        if (bursts < 2) s = Math.min(s, 45f);
        return Math.round(Math.max(0, Math.min(100, s)));
    }

    /**
     * 寝言(声)っぽさ 0..100。声はいびきより高め(重心400〜2500Hz)で、
     * リズムが不規則・細かく区切れるのが特徴（ざっくりヒューリスティック）
     */
    public static int talkScore(Storage.Event e) {
        if (e.score < 0) return -1;
        float s = 0;
        float c = e.centroid;
        if (c >= 400 && c <= 2500) s += 40f * (c < 700 ? clamp((c - 400) / 300f) : c > 1800 ? clamp((2500 - c) / 700f) : 1f);
        if (e.lowPct >= 15 && e.lowPct <= 70) s += 20f;
        if (e.bursts >= 3 && (e.meanInt < 1.8f || e.cv > 0.5f)) s += 30f;
        else if (e.bursts == 2 && e.meanInt < 1.8f) s += 15f;
        if (e.durSec >= 1.5f) s += 10f;
        if (e.score >= 60) s -= 25f;
        return Math.round(Math.max(0, Math.min(100, s)));
    }

    public static String talkLabel(int t) {
        if (t >= 60) return "寝言っぽい";
        if (t >= 40) return "声かも";
        return "";
    }

    /** いびき判定と寝言判定をまとめた表示用ラベル */
    public static String fullLabel(Storage.Event e) {
        String l = label(e.score);
        String t = talkLabel(talkScore(e));
        return t.isEmpty() ? l : l + "／" + t;
    }

    public static String label(int score) {
        if (score < 0) return "未判定";
        if (score >= 60) return "いびきっぽい";
        if (score >= 40) return "いびきかも";
        return "ちがいそう";
    }

    static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}
