package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.apache.lucene.search.CollectionStatistics;
import org.apache.lucene.search.TermStatistics;
import org.apache.lucene.search.similarities.Similarity.SimScorer;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.BytesRef;
import org.junit.jupiter.api.Test;

/**
 * Cache and Lucene may add the word scores in another order. This is safe only while every such sum is exact. A review at
 * the end of M3 broke the cache with a query of 990 words on 100,000 products. This is the same query.
 */
class SumOrderTest {
    private static final int PRODUCTS = 100_000;
    private static final float[] EAST = {1, 0};

    @Test
    void aQueryWhoseSumDependsOnTheOrderIsRefused() {
        String common = words("c", 20);
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), new TextAnalysis())) {
            for (int i = 0; i < PRODUCTS; i++) {
                catalog.upsert(i + 1, new ShopProduct(i, common, EAST, 1, 1));
            }
            catalog.startEpoch();
            Query attack = query(common + words("b", 970));
            var e = assertThrows(IllegalArgumentException.class, () -> catalog.search(attack, ListKind.TEXT, 10));
            assertTrue(e.getMessage().contains("990 words"), e.getMessage());
            assertEquals(10, catalog.search(query(common + words("b", 30)), ListKind.TEXT, 10).size(), "50 words are fine");
            assertEquals(10, catalog.search(attack, ListKind.VECTOR, 10).size(), "the vector list does not use words");
        }
    }

    /** The reason behind the rule: a word score is a multiple of half an ulp of its weight, and never above the weight. */
    @Test
    void everyWordScoreIsAMultipleOfTheUnitOfItsWeight() {
        Random random = new Random(1);
        for (int i = 0; i < 200_000; i++) {
            long products = 1 + random.nextInt(1 << (1 + random.nextInt(24)));
            long with = 1 + (long) (random.nextDouble() * products);
            long occurrences = with + random.nextInt(1000);
            long words = Math.max(products, occurrences) + (long) (random.nextDouble() * products * 1000);
            var collection = new CollectionStatistics(TextAnalysis.FIELD, products, products, words, Math.max(products, with));
            var term = new TermStatistics(new BytesRef("w"), with, occurrences);
            float weight = LuceneScoring.weight(collection, term);
            SimScorer scorer = LuceneCatalog.BM25.scorer(1f, collection, term);
            float count = random.nextBoolean() ? 1 + random.nextInt(5) : 1 + random.nextInt(1 << (1 + random.nextInt(30)));
            float score = scorer.score(count, random.nextInt(256));
            String about = "products " + products + ", with the word " + with + ", count " + count;
            assertTrue(score >= 0 && score <= weight, about);
            assertEquals(0, new BigDecimal(score).remainder(new BigDecimal(LuceneScoring.unit(weight))).signum(), about);
        }
    }

    private static Query query(String text) {
        Set<String> terms = new HashSet<>(Set.of(text.strip().split(" ")));
        return new Query(text, terms, EAST, Filter.ANY);
    }

    private static String words(String prefix, int count) {
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < count; i++) {
            all.append(prefix).append(i).append(' ');
        }
        return all.toString();
    }
}
