package com.framel.ibiki;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** AIにそのまま渡せる「睡眠中の音レポート」(Markdown) を作る */
public class Report {

    private static final int BUCKET_SEC = 15 * 60;
    private static final int MAX_EVENT_ROWS = 250;

    public static String build(File dir) {
        return build(dir, null);
    }

    /** 添付するクリップ用のファイル名（時刻_スコア.wav） */
    public static String clipName(long startMillis, Storage.Event e) {
        String t = new SimpleDateFormat("HHmmss", Locale.US).format(new Date(startMillis + e.startSec * 1000L));
        return "clip_" + t + "_s" + Math.max(0, e.score) + ".wav";
    }

    /** いびき候補 と 寝言候補 を半々くらいで上位 n 件（足りなければ大きい音で埋める） */
    public static List<Storage.Event> pickTop(List<Storage.Event> events, int n) {
        List<Storage.Event> bySnore = new ArrayList<>(events);
        bySnore.sort((a, b) -> {
            int c = Integer.compare(b.score, a.score);
            return c != 0 ? c : Float.compare(b.peakDb, a.peakDb);
        });
        List<Storage.Event> byTalk = new ArrayList<>(events);
        byTalk.sort((a, b) -> {
            int c = Integer.compare(Features.talkScore(b), Features.talkScore(a));
            return c != 0 ? c : Float.compare(b.peakDb, a.peakDb);
        });
        List<Storage.Event> out = new ArrayList<>();
        int talkQuota = n / 2;
        for (Storage.Event e : byTalk) {
            if (out.size() >= talkQuota || Features.talkScore(e) < 40) break;
            out.add(e);
        }
        for (Storage.Event e : bySnore) {
            if (out.size() >= n) break;
            if (!out.contains(e)) out.add(e);
        }
        out.sort((a, b) -> Integer.compare(a.startSec, b.startSec));
        return out;
    }

    public static String build(File dir, List<Storage.Event> attached) {
        Storage.Meta meta = Storage.readMeta(dir);
        List<Storage.Event> events = Storage.readEvents(dir);
        byte[] lv = Storage.readLevels(dir);
        int n = lv.length;

        SimpleDateFormat dt = new SimpleDateFormat("yyyy/M/d(E) H:mm", Locale.JAPAN);
        SimpleDateFormat tm = new SimpleDateFormat("H:mm:ss", Locale.US);
        SimpleDateFormat hm = new SimpleDateFormat("H:mm", Locale.US);
        long start = meta.start;
        long end = start + n * 1000L;

        // 全体の静けさ(1秒ごと最大音量の下位10%)
        float floor = -100;
        float median = -100;
        if (n > 0) {
            int[] tmp = new int[n];
            for (int i = 0; i < n; i++) tmp[i] = lv[i] & 0xff;
            Arrays.sort(tmp);
            floor = tmp[(int) (n * 0.1)] - 100;
            median = tmp[n / 2] - 100;
        }

        int snore = 0, maybe = 0, other = 0, unknown = 0, talk = 0;
        float snoreSec = 0, maybeSec = 0, allSec = 0;
        Storage.Event loudest = null;
        for (Storage.Event e : events) {
            allSec += e.durSec;
            if (e.score < 0) unknown++;
            else if (e.score >= 60) { snore++; snoreSec += e.durSec; }
            else if (e.score >= 40) { maybe++; maybeSec += e.durSec; }
            else other++;
            if (loudest == null || e.peakDb > loudest.peakDb) loudest = e;
            if (Features.talkScore(e) >= 60) talk++;
        }

        // いびき期間: いびきっぽい/かも のイベントを、2分以内の間隔ならつなげる
        List<int[]> periods = new ArrayList<>(); // [開始秒, 終了秒, イベント数]
        for (Storage.Event e : events) {
            if (e.score < 40) continue;
            int s = e.startSec, t = (int) (e.startSec + e.durSec);
            if (!periods.isEmpty() && s - periods.get(periods.size() - 1)[1] <= 120) {
                int[] p = periods.get(periods.size() - 1);
                p[1] = Math.max(p[1], t);
                p[2]++;
            } else {
                periods.add(new int[]{s, t, 1});
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("# 睡眠中の音レポート（いびきチェッカー）\n\n");
        boolean hasAudio = attached != null && !attached.isEmpty();
        sb.append("## AIへのお願い\n");
        sb.append("スマホを枕元に置いて一晩録った「睡眠中の音」の記録です。");
        sb.append(hasAudio ? "このレポート(数値データ)と、検出した音をつないだ「まとめ音声」(WAV)を渡します。\n"
                : "音声そのものは含まず、数値データのみです。\n");
        sb.append("本人向けに、楽しく読めてわかりやすい「睡眠レポート」を作ってください。\n\n");
        sb.append("### 1. いびき診断\n");
        sb.append("- いびきをかいていたか、回数・合計時間・多かった時間帯\n");
        sb.append("- いびきの強さや続き方の傾向（長く続くタイプか、ときどきか）\n");
        sb.append("- いびきが途切れて10秒以上静かになり、大きな音で再開する、のようなパターンが目立つか（参考として）\n");
        sb.append("### 2. 寝言診断\n");
        sb.append("- 寝言（声・つぶやき・笑い声・うめき声など）っぽい音があったか、時刻・長さ・回数\n");
        if (hasAudio) {
            sb.append("- 聞き取れる言葉があれば書き起こし（自信がない部分は「(不明瞭)」と書く）。言葉にならなければ声のトーンや雰囲気を説明\n");
        }
        sb.append("- 寝言っぽい時間帯の傾向（明け方に多い、など）\n");
        sb.append("### 3. その他の音\n");
        sb.append("- 寝返り・咳・歯ぎしり・環境音（エアコン、外の音など）っぽいものの傾向\n");
        if (hasAudio) {
            sb.append("### 4. 音声の確認\n");
            sb.append("- まとめ音声は各クリップの前に「ピッ」(1kHz 0.3秒)＋無音0.5秒の区切りがあります。下の「まとめ音声の目次」で何秒目が何時の音か対応できます\n");
            sb.append("- 音声を聞くか、波形・周波数・リズムを解析して、各クリップが本当は何の音か判定し、アプリの判定(いびき/寝言)の当たり外れを表にしてください\n");
        }
        sb.append("### ").append(hasAudio ? 5 : 4).append(". まとめ\n");
        sb.append("- 一晩の総評をひとことで、気づいたこと、次に試すと良さそうなこと。前の晩のレポートがあれば比較\n\n");
        sb.append("※アプリのスコアは簡易判定で誤判定も多いので、各指標や音声を見て補正してください。医療的な診断ではなく参考としてお願いします。\n\n");

        sb.append("## 概要\n");
        sb.append("- 記録: ").append(dt.format(new Date(start))).append(" 〜 ").append(hm.format(new Date(end)))
                .append("（").append(dur(n)).append("）\n");
        if (!Float.isNaN(meta.margin)) {
            sb.append(String.format(Locale.JAPAN, "- 検出設定: まわりの音 +%.0fdB 以上、かつ %.0fdBFS 以上の音を録音\n", meta.margin, meta.absMin));
        }
        sb.append(String.format(Locale.JAPAN, "- 部屋の静けさ: 静かなとき %.0f dBFS ／ 中央値 %.0f dBFS\n", floor, median));
        sb.append(String.format(Locale.JAPAN, "- 検出した音: %d回（合計 %s、記録時間の %.1f%%）\n",
                events.size(), dur((int) allSec), n > 0 ? allSec * 100 / n : 0));
        sb.append(String.format(Locale.JAPAN, "- 判定内訳: いびきっぽい %d回（%s）／ いびきかも %d回（%s）／ ちがいそう %d回",
                snore, dur((int) snoreSec), maybe, dur((int) maybeSec), other));
        if (unknown > 0) sb.append(" ／ 未判定 ").append(unknown).append("回");
        sb.append("\n");
        sb.append("- 寝言っぽい音（簡易判定）: ").append(talk).append("回\n");
        if (loudest != null) {
            sb.append(String.format(Locale.JAPAN, "- いちばん大きい音: %s（最大 %.0f dBFS、%s）\n",
                    tm.format(new Date(start + loudest.startSec * 1000L)), loudest.peakDb, Features.fullLabel(loudest)));
        }
        sb.append("\n");

        sb.append("## いびき期間（いびきっぽい/かも の音を2分以内の間隔でつないだもの）\n");
        if (periods.isEmpty()) {
            sb.append("- なし\n");
        } else {
            sb.append("| 開始 | 終了 | 長さ | 音の回数 | 期間中の10秒以上の静かな切れ目 |\n|---|---|---|---|---|\n");
            for (int[] p : periods) {
                int gaps = countQuietGaps(lv, p[0], p[1], floor + 6, 10);
                sb.append("| ").append(hm.format(new Date(start + p[0] * 1000L)))
                        .append(" | ").append(hm.format(new Date(start + p[1] * 1000L)))
                        .append(" | ").append(dur(p[1] - p[0]))
                        .append(" | ").append(p[2])
                        .append(" | ").append(gaps).append(" |\n");
            }
        }
        sb.append("\n");

        sb.append("## 15分ごとの様子\n");
        sb.append("| 時刻 | 平均音量 | 大きめ(上位10%) | 検出数 | いびきっぽい秒数 |\n|---|---|---|---|---|\n");
        for (int b0 = 0; b0 < n; b0 += BUCKET_SEC) {
            int b1 = Math.min(n, b0 + BUCKET_SEC);
            int[] tmp = new int[b1 - b0];
            double sum = 0;
            for (int i = b0; i < b1; i++) {
                tmp[i - b0] = lv[i] & 0xff;
                sum += tmp[i - b0];
            }
            Arrays.sort(tmp);
            int cnt = 0;
            float sn = 0;
            for (Storage.Event e : events) {
                if (e.startSec >= b0 && e.startSec < b1) {
                    cnt++;
                    if (e.score >= 60) sn += e.durSec;
                }
            }
            sb.append(String.format(Locale.JAPAN, "| %s | %.0f | %d | %d | %.0f |\n",
                    hm.format(new Date(start + b0 * 1000L)), sum / tmp.length - 100,
                    tmp[(int) (tmp.length * 0.9)] - 100, cnt, sn));
        }
        sb.append("\n");

        sb.append("## 検出した音の一覧\n");
        List<Storage.Event> rows = events;
        if (events.size() > MAX_EVENT_ROWS) {
            // 多すぎるときは いびき候補 + 大きい音 を優先して時刻順に
            List<Storage.Event> sorted = new ArrayList<>(events);
            sorted.sort((a, b) -> {
                int c = Integer.compare(b.score, a.score);
                return c != 0 ? c : Float.compare(b.peakDb, a.peakDb);
            });
            rows = new ArrayList<>(sorted.subList(0, MAX_EVENT_ROWS));
            rows.sort((a, b) -> Integer.compare(a.startSec, b.startSec));
            sb.append("（").append(events.size()).append("件中、いびき候補と大きい音を優先して").append(MAX_EVENT_ROWS).append("件）\n");
        }
        sb.append("| 時刻 | 長さ秒 | 最大dBFS | 低音% | 重心Hz | 一発の数 | 間隔秒 | 間隔ばらつき | いびき度 | 寝言度 | 判定 |\n");
        sb.append("|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (Storage.Event e : rows) {
            sb.append("| ").append(tm.format(new Date(start + e.startSec * 1000L)));
            sb.append(String.format(Locale.US, " | %.0f | %.0f | ", e.durSec, e.peakDb));
            if (e.score >= 0) {
                sb.append(String.format(Locale.US, "%.0f | %.0f | %d | %s | %s | %d | %d | ",
                        e.lowPct, e.centroid, e.bursts,
                        e.bursts >= 2 ? String.format(Locale.US, "%.1f", e.meanInt) : "-",
                        e.bursts >= 3 ? String.format(Locale.US, "%.2f", e.cv) : "-",
                        e.score, Features.talkScore(e)));
            } else {
                sb.append("- | - | - | - | - | - | - | ");
            }
            sb.append(Features.fullLabel(e)).append(" |\n");
        }
        sb.append("\n");

        if (hasAudio) {
            sb.append("## まとめ音声の目次\n");
            sb.append("各クリップは「ピッ＋無音0.5秒」のあとに始まり、検出の約3秒前からの音が入っています。\n");
            sb.append("| No | まとめ音声内の位置 | 実際の時刻 | 長さ秒 | 最大dBFS | いびき度 | 寝言度 | アプリ判定 |\n|---|---|---|---|---|---|---|---|\n");
            float pos = 0;
            int no = 1;
            for (Storage.Event e : attached) {
                pos += Storage.SEP_SEC;
                float len = Storage.wavSec(new File(dir, e.file));
                sb.append("| ").append(no++).append(" | ").append(mmss(pos)).append("〜").append(mmss(pos + len))
                        .append(" | ").append(tm.format(new Date(start + e.startSec * 1000L)))
                        .append(String.format(Locale.US, " | %.0f | %.0f | %s | %s | ", len, e.peakDb,
                                e.score >= 0 ? String.valueOf(e.score) : "-",
                                e.score >= 0 ? String.valueOf(Features.talkScore(e)) : "-"))
                        .append(Features.fullLabel(e)).append(" |\n");
                pos += len;
            }
            sb.append("\n");
        }

        sb.append("## 用語\n");
        sb.append("- dBFS: マイクの最大値を0とした音量。-90付近が無音、-20くらいはかなり大きい。スマホや置き場所で変わる相対値\n");
        sb.append("- 低音%: 80〜4000Hzのうち80〜500Hzが占めるエネルギー割合。いびきは高くなりやすい\n");
        sb.append("- 重心Hz: 音の高さの目安。いびきは低め（〜500Hz前後）、ガサガサ音や声は高め\n");
        sb.append("- 一発の数/間隔秒/間隔ばらつき: 0.6秒以上の静けさで区切った音のかたまりの数と、その間隔の平均・変動係数。いびきは2〜6秒くらいの一定リズムになりやすい\n");
        sb.append("- いびき度: 低音%・重心・リズムからの簡易判定(0〜100)。60以上=いびきっぽい、40〜59=いびきかも\n");
        sb.append("- 寝言度: 重心が声の高さ(400〜2500Hz)か、リズムが不規則かからの簡易判定(0〜100)。60以上=寝言っぽい、40〜59=声かも\n");
        sb.append("- 1クリップは最大60秒。5秒静かになると区切る。長いいびきは連続した複数クリップになる\n");
        return sb.toString();
    }

    /** [s,t) の範囲で、level が thr 以下の状態が minSec 秒以上続いた回数 */
    private static int countQuietGaps(byte[] lv, int s, int t, float thr, int minSec) {
        int cnt = 0, run = 0;
        int th = Math.round(thr + 100);
        for (int i = Math.max(0, s); i < Math.min(lv.length, t); i++) {
            if ((lv[i] & 0xff) <= th) {
                run++;
            } else {
                if (run >= minSec) cnt++;
                run = 0;
            }
        }
        return cnt;
    }

    private static String mmss(float sec) {
        int s = Math.round(sec);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private static String dur(int sec) {
        int h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return h + "時間" + m + "分";
        if (m > 0) return m + "分" + s + "秒";
        return s + "秒";
    }
}
