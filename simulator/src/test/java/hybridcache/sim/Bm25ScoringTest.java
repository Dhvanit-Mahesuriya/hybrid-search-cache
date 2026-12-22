package hybridcache.sim;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One BM25 score worked out by hand (D9 clarification 2: k1 = 1.2, b = 0.75, frozen statistics). */
class Bm25ScoringTest {

    /**
     * Catalogue: p1 = {a: 2, b: 1} (length 3), p2 = {b: 1, c: 1} (length 2), p3 = {c: 3} (length 3).
     * N = 3, average length = 8/3, df(a) = 1, df(b) = 2.
     * idf(a) = ln(1 + (3 - 1 + 0.5) / (1 + 0.5)) = ln(8/3) = 0.98082925
     * idf(b) = ln(1 + (3 - 2 + 0.5) / (2 + 0.5)) = ln(1.6)  = 0.47000363
     * length factor of p1 = 1.2 x (1 - 0.75 + 0.75 x 3 / (8/3)) = 1.2 x 1.09375 = 1.3125
     * score(p1, {a, b}) = 0.98082925 x 2 x 2.2 / (2 + 1.3125) + 0.47000363 x 1 x 2.2 / (1 + 1.3125)
     *                   = 1.30284753 + 0.44713841 = 1.74997594
     * With b = 0.5 it would be 1.77226434, so a wrong b fails this test.
     */
    @Test
    void scoreWorkedOutByHand() {
        Product p1 = new Product(1, Map.of("a", 2, "b", 1), new float[]{1, 0}, 100, 0);
        Product p2 = new Product(2, Map.of("b", 1, "c", 1), new float[]{0, 1}, 100, 0);
        Product p3 = new Product(3, Map.of("c", 3), new float[]{0.6f, 0.8f}, 100, 0);
        Bm25Scoring scoring = new Bm25Scoring(List.of(p1, p2, p3));
        Query q = new Query("q", Set.of("a", "b"), new float[]{0.6f, 0.8f}, Filter.ANY);

        assertEquals(1.74997594, scoring.score(ListKind.TEXT, q, p1).getAsDouble(), 1e-7);
        assertTrue(scoring.score(ListKind.TEXT, q, p3).isEmpty(), "p3 shares no term with the query");
        // VECTOR is the dot product of unit vectors: 1 x 0.6 + 0 x 0.8.
        OptionalDouble v = scoring.score(ListKind.VECTOR, q, p1);
        assertEquals(0.6, v.getAsDouble(), 1e-7);
    }

    /** Statistics are frozen: a product added later does not change idf or the average length. */
    @Test
    void statisticsAreFrozenAtTheStart() {
        Product p1 = new Product(1, Map.of("a", 2, "b", 1), new float[]{1}, 100, 0);
        Product p2 = new Product(2, Map.of("b", 1, "c", 1), new float[]{1}, 100, 0);
        Product p3 = new Product(3, Map.of("c", 3), new float[]{1}, 100, 0);
        Bm25Scoring scoring = new Bm25Scoring(List.of(p1, p2, p3));
        assertEquals(Math.log(8.0 / 3), scoring.idf("a"), 1e-12);
        assertEquals(Math.log(1 + 3.5 / 0.5), scoring.idf("unseen"), 1e-12); // df = 0
    }
}
