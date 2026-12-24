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
import org.apache.lucene.search.similarities.Similarity.SimScorer;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.Version;

/**
 * Scores one product without a search, bit for bit as a Lucene search of the same epoch would. The cache uses it for the
 * old and the new version of a changed product. There is no second BM25 formula here: Lucene's own objects do the
 * rounding of the length and the scoring. One object per epoch, for one thread.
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
        // Lucene adds the float scores of the terms as double and rounds once at the end. We do the same.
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
