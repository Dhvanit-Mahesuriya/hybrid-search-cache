package hybridcache.search;

import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.Scoring;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalDouble;
import org.apache.lucene.index.FieldInvertState;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.search.CollectionStatistics;
import org.apache.lucene.search.TermStatistics;
import org.apache.lucene.search.similarities.Similarity.SimScorer;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.Version;

/**
 * Scores one product without a search, bit for bit as a Lucene search of the same epoch would. The cache uses it for the
 * old and the new version of a changed product. There is no second BM25 formula here: Lucene's own objects do the
 * rounding of the length and the scoring. One object per epoch, for one thread.
 *
 * <p>Lucene may add the word scores in another order than this class. For a query that passes {@link #requireExactSums}
 * every order gives the same sum. {@link LuceneCatalog} searches no other query, so the cache never scores one.
 */
public final class LuceneScoring implements Scoring {
    private final FrozenStatistics statistics;
    /** One scorer per query term seen in this epoch, about 1 KB each. */
    private final Map<String, SimScorer> scorers = new HashMap<>();

    public LuceneScoring(FrozenStatistics statistics) {
        this.statistics = statistics;
    }

    @Override
    public OptionalDouble score(ListKind kind, Query query, Product product) {
        return switch (kind) {
            case TEXT -> textScore(query, product);
            case VECTOR -> OptionalDouble.of(VectorScore.of(query.vector(), product.vector()));
        };
    }

    private OptionalDouble textScore(Query query, Product product) {
        // Lucene adds the float scores of the terms as double and rounds once at the end. We do the same, and the order
        // of adding does not matter (requireExactSums).
        double sum = 0;
        boolean matches = false;
        long length = 0;
        for (String term : query.terms()) {
            Integer count = product.termCounts().get(term);
            if (count == null) {
                continue;
            }
            if (!matches) {
                matches = true;
                length = storedLength(product);
            }
            sum += termScore(term, count, length);
        }
        return matches ? OptionalDouble.of((float) sum) : OptionalDouble.empty();
    }

    /**
     * Refuses a query if the sum of its word scores could depend on the order of adding. Lucene's word score is
     * weight - weight / (1 + x) with x >= 0, computed in float. So it is at most the weight, and a multiple of the unit of the
     * weight: a difference of at least half the weight has no smaller digits, and a smaller one is exact. If the sum of
     * all weights is below 2^53 times the smallest unit, then every partial sum, in every order, for every product, fits
     * into a double without rounding.
     */
    static void requireExactSums(Query query, FrozenStatistics statistics) {
        double weights = 0;
        double unit = Double.POSITIVE_INFINITY;
        for (String term : query.terms()) {
            float weight = weight(statistics.collection(), statistics.term(new BytesRef(term)));
            weights += weight;
            unit = Math.min(unit, unit(weight));
        }
        if (!(weights < 0x1p53 * unit) && !query.terms().isEmpty()) {
            throw new IllegalArgumentException("the text score of query " + query.key() + " with " + query.terms().size()
                    + " words would depend on the order of adding. Use fewer words, or leave out words that nearly every product has.");
        }
    }

    /** The upper limit of the score of one word: its BM25 weight. */
    static float weight(CollectionStatistics collection, TermStatistics term) {
        return LuceneCatalog.BM25.idfExplain(collection, term).getValue().floatValue();
    }

    static double unit(float weight) {
        return Math.ulp(weight) / 2.0;
    }

    float termScore(String term, int count, long storedLength) {
        return scorers.computeIfAbsent(term, t -> LuceneCatalog.BM25.scorer(1f, statistics.collection(),
                statistics.term(new BytesRef(t)))).score(count, storedLength);
    }

    /** The length as the index keeps it: rounded by Lucene to one byte. */
    static long storedLength(Product product) {
        return LuceneCatalog.BM25.computeNorm(new FieldInvertState(Version.LATEST.major, TextAnalysis.FIELD,
                IndexOptions.DOCS_AND_FREQS, 0, product.length(), 0, 0, 0, product.terms().size()));
    }
}
