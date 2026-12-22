package hybridcache.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RrfTest {

    @Test
    void equalFractionsCompareEqualEvenThoughDoublesDiffer() {
        // 1/140 + 1/63 = 29/1260 = 1/90 + 1/84
        RrfScore x = RrfScore.ZERO.plusRank(80, 60).plusRank(3, 60);
        RrfScore y = RrfScore.ZERO.plusRank(30, 60).plusRank(24, 60);

        assertEquals(0, x.compareTo(y));
        assertNotEquals(1.0 / 140 + 1.0 / 63, 1.0 / 90 + 1.0 / 84, 0.0,
                "if the doubles were equal this test would not show the problem");
    }

    @Test
    void exactTieIsBrokenByLowerProductId() {
        assertTieOrder(500, 900);
        assertTieOrder(900, 500);
    }

    /** x sits at text rank 80 and vector rank 3; y at text rank 30 and vector rank 24. */
    private static void assertTieOrder(long x, long y) {
        List<Long> text = new ArrayList<>();
        List<Long> vector = new ArrayList<>();
        for (long i = 1; i <= 80; i++) {
            text.add(1000 + i);
            vector.add(2000 + i);
        }
        text.set(79, x);
        vector.set(2, x);
        text.set(29, y);
        vector.set(23, y);

        List<Long> fused = Rrf.fuse(text, vector, 80, 160, 60);

        int ix = fused.indexOf(x);
        int iy = fused.indexOf(y);
        assertEquals(1, Math.abs(ix - iy), "x and y tie, so nothing sits between them");
        assertTrue(x < y ? ix < iy : iy < ix, "lower product ID first on an exact tie");
    }

    @Test
    void onlyTheFirstLEntriesCount() {
        // With L = 2, product 9 at text rank 3 must not appear even with K large.
        List<Long> fused = Rrf.fuse(List.of(1L, 2L, 9L), List.of(3L, 4L), 2, 10, 60);
        assertEquals(List.of(1L, 3L, 2L, 4L), fused);
    }

    @Test
    void productInBothListsBeatsOneInOnlyOne() {
        List<Long> fused = Rrf.fuse(List.of(1L, 2L), List.of(2L, 3L), 2, 3, 60);
        assertEquals(List.of(2L, 1L, 3L), fused);
    }

    @Test
    void emptyListsGiveEmptyResult() {
        assertEquals(List.of(), Rrf.fuse(List.of(), List.of(), 5, 3, 60));
    }
}
