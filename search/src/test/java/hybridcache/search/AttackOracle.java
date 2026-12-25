package hybridcache.search;

import hybridcache.core.Filter;
import hybridcache.core.Query;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Written by the separate reviewer of M3. Independent of core and of Lucene: own words, counts, BM25, length rounding, dot product, filter, sort, RRF. */
final class AttackOracle {
    record Hit(long id, float score) {
    }

    private final Map<String, long[]> frozen = new HashMap<>();
    private long docs;
    private long words;

    /** The texts of the attack hold only [a-z0-9] words and separators. */
    static Map<String, Integer> count(String text) {
        if (SEEN.size() > 50_000) {
            SEEN.clear();
        }
        return SEEN.computeIfAbsent(text, AttackOracle::split);
    }

    private static final Map<String, Map<String, Integer>> SEEN = new HashMap<>();

    private static Map<String, Integer> split(String text) {
        Map<String, Integer> m = new HashMap<>();
        for (String w : text.toLowerCase(java.util.Locale.ROOT).split("[^a-z0-9]+")) {
            if (!w.isEmpty()) {
                m.merge(w, 1, Integer::sum);
            }
        }
        return m;
    }

    void freeze(Collection<ShopProduct> live) {
        frozen.clear();
        docs = 0;
        words = 0;
        for (ShopProduct p : live) {
            Map<String, Integer> c = count(p.text());
            docs += c.isEmpty() ? 0 : 1;
            c.forEach((w, n) -> {
                long[] f = frozen.computeIfAbsent(w, x -> new long[1]);
                f[0]++;
                words += n;
            });
        }
        docs = Math.max(1, docs);
        words = Math.max(1, words);
    }

    static int roundLength(int n) {
        if (n < 24) {
            return n;
        }
        int v = n - 24;
        int bits = 32 - Integer.numberOfLeadingZeros(v);
        return 24 + (bits < 4 ? v : v >>> (bits - 4) << (bits - 4));
    }

    float word(String w, int tf, int length) {
        long df = frozen.containsKey(w) ? frozen.get(w)[0] : 1;
        float idf = (float) Math.log(1 + (docs - df + 0.5D) / (df + 0.5D));
        float avg = (float) (words / (double) docs);
        float inverse = 1f / (1.2f * ((1 - 0.75f) + 0.75f * roundLength(length) / avg));
        return idf - idf / (1f + tf * inverse);
    }

    private Float text(Query q, ShopProduct p) {
        Map<String, Integer> c = count(p.text());
        int length = c.values().stream().mapToInt(x -> x).sum();
        BigDecimal sum = null;
        for (String w : q.terms()) {
            Integer tf = c.get(w);
            if (tf != null) {
                sum = (sum == null ? BigDecimal.ZERO : sum).add(new BigDecimal(word(w, tf, length)));
            }
        }
        return sum == null ? null : Float.valueOf(sum.floatValue());
    }

    private static float vector(Query q, ShopProduct p) {
        double dot = 0; // exact for the coarse numbers of the attack
        for (int i = 0; i < q.vector().length; i++) {
            dot += (double) q.vector()[i] * p.vector()[i];
        }
        float s = (1 + (float) dot) / 2;
        return s > 0 ? s : 0f;
    }

    static boolean passes(Filter f, ShopProduct p) {
        return (f.category() == -1 || f.category() == p.category()) && f.minPriceCents() <= p.priceCents()
                && p.priceCents() <= f.maxPriceCents();
    }

    List<Hit> list(Collection<ShopProduct> live, Query q, boolean text, int limit) {
        List<Hit> hits = new ArrayList<>();
        for (ShopProduct p : live) {
            if (passes(q.filter(), p)) {
                Float s = text ? text(q, p) : Float.valueOf(vector(q, p));
                if (s != null) {
                    hits.add(new Hit(p.id(), s));
                }
            }
        }
        hits.sort((a, b) -> a.score() != b.score() ? (a.score() > b.score() ? -1 : 1) : a.id() < b.id() ? -1 : 1);
        return hits.subList(0, Math.min(limit, hits.size()));
    }

    List<Long> top(Collection<ShopProduct> live, Query q, int k, int l, int c) {
        Map<Long, BigInteger[]> sums = new HashMap<>();
        for (boolean text : new boolean[] {true, false}) {
            int rank = 1;
            for (Hit h : list(live, q, text, l)) {
                BigInteger m = BigInteger.valueOf(c + rank++);
                BigInteger[] old = sums.get(h.id());
                sums.put(h.id(), old == null ? new BigInteger[] {BigInteger.ONE, m}
                        : new BigInteger[] {old[0].multiply(m).add(old[1]), old[1].multiply(m)});
            }
        }
        List<Long> ids = new ArrayList<>(sums.keySet());
        ids.sort((a, b) -> {
            BigInteger[] x = sums.get(a);
            BigInteger[] y = sums.get(b);
            int r = y[0].multiply(x[1]).compareTo(x[0].multiply(y[1]));
            return r != 0 ? r : Long.compare(a, b);
        });
        return List.copyOf(ids.subList(0, Math.min(k, ids.size())));
    }
}
