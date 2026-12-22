package hybridcache.check;

import hybridcache.core.CacheEntry;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.RankedList;
import hybridcache.core.ScoredId;
import hybridcache.core.Scoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Fresh search by brute force, written independently of the core.
 * It shares only the scoring function (scores are an input, not part of what is checked).
 * Ordering, filtering and RRF are re-implemented here so that a bug in the core cannot hide in both.
 */
public final class BruteForceOracle {
    private final Scoring scoring;

    public BruteForceOracle(Scoring scoring) {
        this.scoring = scoring;
    }

    /** Every live product that passes the filter and matches, best first. */
    public List<ScoredId> freshList(Collection<Product> live, Query query, ListKind kind) {
        List<ScoredId> matches = new ArrayList<>();
        for (Product p : live) {
            if (!passesFilter(query, p)) {
                continue;
            }
            OptionalDouble score = scoring.score(kind, query, p);
            if (score.isPresent()) {
                matches.add(new ScoredId(p.id(), score.getAsDouble()));
            }
        }
        matches.sort(BruteForceOracle::rankCompare);
        return matches;
    }

    /** Fresh top K after fusing the first L entries of each fresh list. */
    public List<Long> freshTopK(Collection<Product> live, Query query, int depthL, int topK, int rrfK) {
        Map<Long, Fraction> sums = new HashMap<>();
        for (ListKind kind : ListKind.values()) {
            List<ScoredId> list = freshList(live, query, kind);
            for (int i = 0; i < Math.min(depthL, list.size()); i++) {
                Fraction term = new Fraction(BigInteger.ONE, BigInteger.valueOf(rrfK + i + 1L));
                sums.merge(list.get(i).productId(), term, Fraction::plus);
            }
        }
        List<Map.Entry<Long, Fraction>> ranked = new ArrayList<>(sums.entrySet());
        ranked.sort((a, b) -> {
            int byScore = b.getValue().compareTo(a.getValue());
            return byScore != 0 ? byScore : Long.compare(a.getKey(), b.getKey());
        });
        List<Long> result = new ArrayList<>();
        for (int i = 0; i < Math.min(topK, ranked.size()); i++) {
            result.add(ranked.get(i).getKey());
        }
        return result;
    }

    /** Checks the main invariant for both lists of an entry. Returns a description of the first violation. */
    public Optional<String> checkInvariant(CacheEntry entry, Collection<Product> live, int capacityD) {
        for (ListKind kind : ListKind.values()) {
            RankedList list = entry.list(kind);
            List<ScoredId> stored = list.entries();
            if (stored.size() > capacityD) {
                return Optional.of(kind + " list holds " + stored.size() + " > D=" + capacityD);
            }
            List<ScoredId> expected = new ArrayList<>();
            for (ScoredId s : freshList(live, entry.query(), kind)) {
                if (list.exhausted() || rankCompare(s, list.floor().orElseThrow()) <= 0) {
                    expected.add(s);
                }
            }
            if (!sameIdsAndScores(stored, expected)) {
                return Optional.of(kind + " list " + stored + " but expected " + expected
                        + " (exhausted=" + list.exhausted() + ", floor=" + list.floor() + ")");
            }
        }
        return Optional.empty();
    }

    private static boolean sameIdsAndScores(List<ScoredId> a, List<ScoredId> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i).productId() != b.get(i).productId()
                    || Double.compare(a.get(i).score(), b.get(i).score()) != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean passesFilter(Query query, Product p) {
        var f = query.filter();
        if (f.category() >= 0 && f.category() != p.category()) {
            return false;
        }
        return p.priceCents() >= f.minPriceCents() && p.priceCents() <= f.maxPriceCents();
    }

    /** Negative when a ranks before b: higher score first, then lower product ID. */
    private static int rankCompare(ScoredId a, ScoredId b) {
        if (a.score() > b.score()) {
            return -1;
        }
        if (a.score() < b.score()) {
            return 1;
        }
        return Long.compare(a.productId(), b.productId());
    }

    private record Fraction(BigInteger num, BigInteger den) implements Comparable<Fraction> {
        Fraction plus(Fraction o) {
            BigInteger n = num.multiply(o.den).add(o.num.multiply(den));
            BigInteger d = den.multiply(o.den);
            BigInteger g = n.gcd(d);
            return new Fraction(n.divide(g), d.divide(g));
        }

        @Override
        public int compareTo(Fraction o) {
            return num.multiply(o.den).compareTo(o.num.multiply(den));
        }
    }
}
