package hybridcache.sim;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.core.Query;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class M6SystemTest {
    @Test
    void percentilesAreNearestRankOfAllValues() {
        M6System.Times t = new M6System.Times();
        for (int i = 100; i >= 1; i--) { // added out of order, and more than the first array holds after growing
            t.add(i * 1_000L);
        }
        for (int i = 0; i < 5_000; i++) {
            t.add(1_000_000L);
        }
        assertEquals(5_100, t.count());
        assertEquals(1_000_000L, t.quantile(0.50));
        assertEquals(1_000L, t.quantile(0.0));
        M6System.Times small = new M6System.Times();
        for (int i = 1; i <= 100; i++) {
            small.add(i);
        }
        assertEquals(50, small.quantile(0.50));
        assertEquals(95, small.quantile(0.95));
        assertEquals(99, small.quantile(0.99));
        assertEquals(100, small.quantile(1.0));
        assertTrue(small.json("{\"x\":1").contains("\"p95Micros\":0.1"));
        assertEquals(0, new M6System.Times().quantile(0.5));
    }

    @Test
    void addAllKeepsEveryValue() {
        M6System.Times a = new M6System.Times();
        M6System.Times b = new M6System.Times();
        for (int i = 0; i < 10_000; i++) {
            (i % 2 == 0 ? a : b).add(i);
        }
        M6System.Times all = new M6System.Times();
        all.addAll(a);
        all.addAll(b);
        assertEquals(10_000, all.count());
        assertEquals(9_999, all.quantile(1.0));
        assertEquals(4_999, all.quantile(0.5));
    }

    @Test
    void aCopySharesNothingAndIsEqual() {
        Set<String> terms = new LinkedHashSet<>(List.of("red", "shoe"));
        Query q = new Query("red shoe|brand=x", terms, new float[] {0.5f, -1f, 2f}, new Filter(3, 100, 900));
        Query c = M6System.copy(q);
        assertNotSame(q.key(), c.key());
        assertEquals(q.key(), c.key());
        assertNotSame(q.vector(), c.vector());
        assertArrayEquals(q.vector(), c.vector());
        assertEquals(q.terms(), c.terms());
        for (String t : c.terms()) {
            assertTrue(q.terms().stream().noneMatch(o -> o == t));
        }
        assertEquals(q.filter(), c.filter());
    }
}
