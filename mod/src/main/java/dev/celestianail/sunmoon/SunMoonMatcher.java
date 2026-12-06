package dev.celestianail.sunmoon;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 聊天里念的是不是《日月前事》、念了多少（SunMoonServer 用）。
 * <p>
 * 两种参考：
 * <ul>
 * <li>全文（自带转述 + config 里放的原文 / 译本）：消息和参考文本都切成字块（SunMoonText.tokens，繁简、大小写、标点不计），
 *     贪心地找消息里和参考文本连续相同的片段，片段至少 {@link #MIN_RUN} 分量（5 个汉字或 4 个词）才算，免得"的时候"这种常用词也算念对；</li>
 * <li>专有名词表（keywords.txt）：没有原文时兜底——消息里出现一组里任意一种说法，这一组就算念到。</li>
 * </ul>
 * 每个玩家对每篇参考记一张"念到过哪些位置"的覆盖表：同一句话反复念不会再加分，只有念到新的部分才算（{@link Result#newCov}）。
 */
public final class SunMoonMatcher {
    public static final double MIN_RUN = 5.0;

    private static final class Ref {
        final String name;
        final int[] tok;
        final double total;
        final Map<Long, List<Integer>> index = new HashMap<>();

        Ref(String name, int[] tok) {
            this.name = name;
            this.tok = tok;
            double t = 0;
            for (int k : tok) t += SunMoonText.weight(k);
            this.total = t;
            for (int i = 0; i + 3 <= tok.length; i++) index.computeIfAbsent(gram(tok, i), k -> new ArrayList<>(2)).add(i);
        }
    }

    private final List<Ref> refs = new ArrayList<>();
    private final List<List<int[]>> groups = new ArrayList<>();

    /** 一个玩家这段时间（SunMoonServer.RECITE_WINDOW 内）念到的部分。 */
    public static final class Progress {
        final List<BitSet> covered = new ArrayList<>();
        final List<Double> coveredWeight = new ArrayList<>();
        final BitSet groupsHit = new BitSet();
        long lastTick;
    }

    /**
     * 一条消息的结果。best = 算概率时用的那篇参考；matched = 这条消息里对上的分量（字块）；
     * newCov = 这条消息新念到的部分占那篇参考的比例；cov = 加上这条以后累计念到的比例。
     */
    public record Result(String best, double matched, double newCov, double cov) {
        public static final Result NONE = new Result("-", 0, 0, 0);
    }

    public SunMoonMatcher(List<Map.Entry<String, String>> texts, List<List<String>> keywordGroups) {
        for (Map.Entry<String, String> e : texts) {
            int[] tok = SunMoonText.tokens(SunMoonText.stripMarkup(e.getValue()));
            if (tok.length >= 8) refs.add(new Ref(e.getKey(), tok));
        }
        for (List<String> g : keywordGroups) {
            List<int[]> aliases = new ArrayList<>();
            for (String a : g) {
                int[] t = SunMoonText.tokens(a);
                if (t.length > 0) aliases.add(t);
            }
            if (!aliases.isEmpty()) groups.add(aliases);
        }
    }

    public int refCount() {
        return refs.size();
    }

    public int groupCount() {
        return groups.size();
    }

    public List<String> refNames() {
        List<String> out = new ArrayList<>();
        for (Ref r : refs) out.add(r.name + " (" + r.tok.length + ")");
        return out;
    }

    public Progress newProgress() {
        Progress p = new Progress();
        for (Ref r : refs) { p.covered.add(new BitSet(r.tok.length)); p.coveredWeight.add(0.0); }
        return p;
    }

    /**
     * 把一条消息记进覆盖表，返回新念到最多的那篇参考（按 SunMoonServer.chance 的算法挑）。
     * scorer 用来在各篇参考之间比较：同样的新覆盖，累计越全的那篇概率越高。
     */
    public Result recite(Progress pr, String message, java.util.function.ToDoubleBiFunction<Double, Double> scorer) {
        int[] m = SunMoonText.tokens(message);
        if (m.length == 0) return Result.NONE;
        Result best = Result.NONE;
        double bestScore = 0;
        for (int r = 0; r < refs.size(); r++) {
            Ref ref = refs.get(r);
            BitSet cov = pr.covered.get(r);
            double matched = 0, added = 0;
            int i = 0;
            while (i + 3 <= m.length) {
                List<Integer> occ = ref.index.get(gram(m, i));
                int bestLen = 0, bestPos = -1;
                if (occ != null) {
                    for (int p : occ) {
                        int len = 0;
                        while (i + len < m.length && p + len < ref.tok.length && m[i + len] == ref.tok[p + len]) len++;
                        if (len > bestLen) { bestLen = len; bestPos = p; }
                    }
                }
                double w = 0;
                for (int k = 0; k < bestLen; k++) w += SunMoonText.weight(m[i + k]);
                if (bestLen >= 3 && w >= MIN_RUN) {
                    matched += w;
                    for (int k = 0; k < bestLen; k++) {
                        if (!cov.get(bestPos + k)) { cov.set(bestPos + k); added += SunMoonText.weight(ref.tok[bestPos + k]); }
                    }
                    i += bestLen;
                } else {
                    i++;
                }
            }
            if (matched <= 0) continue;
            double cw = pr.coveredWeight.get(r) + added;
            pr.coveredWeight.set(r, cw);
            Result res = new Result(ref.name, matched, added / ref.total, Math.min(1, cw / ref.total));
            double s = scorer.applyAsDouble(res.newCov(), res.cov());
            if (s > bestScore || best == Result.NONE) { best = res; bestScore = s; }
        }
        // 专有名词：一组算一块。只在这条消息和哪篇参考都没逐字对上时才用它算概率（兜底）——念的是原文时，
        // 逐字比对已经算过了，再按名词加一遍就重复了（2026-11-20 导入原文后自测：全文念一遍从 10% 涨到 12%）。
        // 对上了也照样把名词记成"念到过"，免得以后只报名字又加一次分。
        if (!groups.isEmpty()) {
            int hits = 0, fresh = 0;
            for (int g = 0; g < groups.size(); g++) {
                boolean hit = false;
                for (int[] a : groups.get(g)) if (contains(m, a)) { hit = true; break; }
                if (!hit) continue;
                hits++;
                if (!pr.groupsHit.get(g)) { pr.groupsHit.set(g); fresh++; }
            }
            if (hits > 0 && best == Result.NONE) {
                double n = groups.size();
                Result res = new Result("keywords", hits, fresh / n, pr.groupsHit.cardinality() / n);
                double s = scorer.applyAsDouble(res.newCov(), res.cov());
                if (s > bestScore || best == Result.NONE) best = res;
            }
        }
        return best;
    }

    private static boolean contains(int[] hay, int[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int k = 0; k < needle.length; k++) if (hay[i + k] != needle[k]) continue outer;
            return true;
        }
        return false;
    }

    private static long gram(int[] t, int i) {
        long h = 1469598103934665603L;
        for (int k = 0; k < 3; k++) { h ^= t[i + k]; h *= 1099511628211L; }
        return h;
    }
}
