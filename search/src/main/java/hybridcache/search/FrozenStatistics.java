package hybridcache.search;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.CollectionStatistics;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.TermStatistics;
import org.apache.lucene.util.Bits;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.FixedBitSet;

/**
 * The numbers that BM25 needs, copied when a statistics epoch starts (D16). They never change afterwards, so scores of
 * the same epoch can be compared. Search and cache use the same copy.
 */
public final class FrozenStatistics {
    private record Count(long products, long occurrences) {
    }

    /** For a term that no product had at the start: Lucene does not accept 0. */
    private static final Count UNSEEN = new Count(1, 1);

    private final Map<String, Count> terms;
    private final CollectionStatistics collection;

    private FrozenStatistics(Map<String, Count> terms, long productsWithText) {
        this.terms = terms;
        long pairs = 0;
        long words = 0;
        for (Count c : terms.values()) {
            pairs += c.products();
            words += c.occurrences();
        }
        // Lucene does not accept 0 here either, so an empty catalogue counts as one product with one word.
        long products = Math.max(1, productsWithText);
        collection = new CollectionStatistics(TextAnalysis.FIELD, products, products, Math.max(1, words), Math.max(1, pairs));
    }

    /**
     * Counts live products only. Lucene's own numbers still contain deleted products until their segment is merged.
     * O(all pairs of a product and one of its words).
     */
    static FrozenStatistics count(IndexReader reader) throws IOException {
        Map<String, Count> counts = new HashMap<>();
        long productsWithText = 0;
        for (LeafReaderContext leaf : reader.leaves()) {
            Terms terms = leaf.reader().terms(TextAnalysis.FIELD);
            if (terms == null) {
                continue;
            }
            Bits live = leaf.reader().getLiveDocs();
            FixedBitSet withText = new FixedBitSet(leaf.reader().maxDoc());
            PostingsEnum postings = null;
            TermsEnum each = terms.iterator();
            for (BytesRef term = each.next(); term != null; term = each.next()) {
                long products = 0;
                long occurrences = 0;
                postings = each.postings(postings, PostingsEnum.FREQS);
                for (int doc = postings.nextDoc(); doc != DocIdSetIterator.NO_MORE_DOCS; doc = postings.nextDoc()) {
                    if (live == null || live.get(doc)) {
                        products++;
                        occurrences += postings.freq();
                        withText.set(doc);
                    }
                }
                if (products > 0) {
                    counts.merge(term.utf8ToString(), new Count(products, occurrences),
                            (a, b) -> new Count(a.products() + b.products(), a.occurrences() + b.occurrences()));
                }
            }
            productsWithText += withText.cardinality();
        }
        return new FrozenStatistics(counts, productsWithText);
    }

    CollectionStatistics collection() {
        return collection;
    }

    TermStatistics term(BytesRef term) {
        Count c = terms.getOrDefault(term.utf8ToString(), UNSEEN);
        return new TermStatistics(term, c.products(), c.occurrences());
    }
}
