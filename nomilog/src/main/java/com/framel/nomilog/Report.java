package com.framel.nomilog;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** AIにそのまま渡せる飲み会ログのレポート(Markdown) */
public class Report {

    /** 添付する音声ファイル1本ぶんの情報 */
    public static class Part {
        public String name;
        public long fromMs, toMs; // セッション開始からのオフセット
    }

    public static String build(File dir, List<Part> parts, boolean onlyMarks) {
        Store.Meta meta = Store.readMeta(dir);
        List<Store.Mark> marks = Store.readMarks(dir);
        byte[] lv = Store.readLevels(dir);
        long total = Store.totalMs(dir);
        long st = meta.start;

        SimpleDateFormat dt = new SimpleDateFormat("yyyy/M/d(E) H:mm", Locale.JAPAN);
        SimpleDateFormat hm = new SimpleDateFormat("H:mm", Locale.US);
        SimpleDateFormat hms = new SimpleDateFormat("H:mm:ss", Locale.US);

        StringBuilder sb = new StringBuilder();
        sb.append("# 飲み会ログ").append(meta.title.isEmpty() ? "" : "「" + meta.title + "」").append("\n\n");

        sb.append("## AIへのお願い\n");
        sb.append("これは本人(このファイルを渡した人)が飲み会のときに自分のスマホで録った会話の録音です。");
        if (parts != null && !parts.isEmpty()) {
            sb.append(onlyMarks ? "本人が「しおり」を付けた前後だけを切り出した音声を添付しています。\n"
                    : "録音を分割した音声ファイルを全部添付しています。\n");
        } else {
            sb.append("今回は音声なしで、記録の概要だけです。\n");
        }
        sb.append("本人は酔っていて何を話したか覚えていないことがあるので、翌日に読む「振り返りメモ」を作ってください。\n\n");
        sb.append("### 1. ざっくり時系列\n");
        sb.append("- 何時ごろ、どんな話題で盛り上がったか（下の「音声ファイル一覧」で実時刻に変換できます）\n");
        sb.append("### 2. 本人の発言で大事そうなこと\n");
        sb.append("- 約束・予定・頼まれごと・引き受けたこと・貸し借り・連絡先交換・「今度〜しよう」系\n");
        sb.append("- 本人が言ったか他の人が言ったか分かる範囲で区別。話者は名前が出てきたらその名前、わからなければ 話者A/B…\n");
        sb.append("### 3. しおりの所\n");
        sb.append("- 本人が「ここ大事」と思って押した印です。各しおりの前後で何が話されていたかを重点的に。しおりのメモも参考に\n");
        sb.append("### 4. 面白かった発言・名言\n");
        sb.append("### 5. やらかしチェック\n");
        sb.append("- 言いすぎ・失言っぽい所、謝っておいた方がよさそうな所があれば、やさしめに\n");
        sb.append("### 6. 明日やることリスト\n");
        sb.append("- 2〜5から、連絡・お礼・約束の実行などをチェックリストに\n\n");
        sb.append("※ 書き起こしは聞き取れる範囲で、自信がない所は「(不明瞭)」と書いてください。店の雑音が多いと思います。推測で話を作らないでください。\n\n");

        sb.append("## 概要\n");
        sb.append("- 記録: ").append(dt.format(new Date(st))).append(" 〜 ")
                .append(hm.format(new Date(st + total))).append("（").append(Store.hms(total / 1000)).append("）\n");
        sb.append("- しおり: ").append(marks.size()).append("個\n\n");

        if (!marks.isEmpty()) {
            sb.append("## しおり\n| No | 時刻 | 録音開始から | メモ |\n|---|---|---|---|\n");
            int i = 1;
            for (Store.Mark m : marks) {
                sb.append("| ").append(i++).append(" | ").append(hms.format(new Date(st + m.offsetMs)))
                        .append(" | ").append(Store.hms(m.offsetMs / 1000))
                        .append(" | ").append(m.memo.isEmpty() ? "-" : m.memo.replace("|", "／")).append(" |\n");
            }
            sb.append("\n");
        }

        if (parts != null && !parts.isEmpty()) {
            sb.append("## 音声ファイル一覧\n各ファイルの0秒が「実際の開始時刻」です。\n");
            sb.append("| ファイル名 | 実際の開始時刻 | 実際の終了時刻 | 長さ |\n|---|---|---|---|\n");
            for (Part p : parts) {
                sb.append("| ").append(p.name).append(" | ").append(hms.format(new Date(st + p.fromMs)))
                        .append(" | ").append(hms.format(new Date(st + p.toMs)))
                        .append(" | ").append(Store.hms((p.toMs - p.fromMs) / 1000)).append(" |\n");
            }
            sb.append("\n");
        }

        if (lv.length > 0) {
            sb.append("## 盛り上がり度（10分ごとの音量、dBFS。0が最大、-60以下はほぼ静か）\n");
            sb.append("| 時刻 | 平均 | 大きめ(上位10%) |\n|---|---|---|\n");
            for (int b0 = 0; b0 < lv.length; b0 += 600) {
                int b1 = Math.min(lv.length, b0 + 600);
                int[] t = new int[b1 - b0];
                double sum = 0;
                for (int i = b0; i < b1; i++) {
                    t[i - b0] = lv[i] & 0xff;
                    sum += t[i - b0];
                }
                Arrays.sort(t);
                sb.append(String.format(Locale.US, "| %s | %.0f | %d |\n",
                        hm.format(new Date(st + b0 * 1000L)), sum / t.length - 100, t[(int) (t.length * 0.9)] - 100));
            }
        }
        return sb.toString();
    }
}
