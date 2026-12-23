package hybridcache.sim;

import hybridcache.check.BruteForceOracle;
import hybridcache.core.Change;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.ScoredId;
import org.junit.jupiter.api.Test;

import java.util.Iterator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The speed-ups in SimBackend (inverted index, bounded heap, memo with prefixes) must not change any result.
 * Checked against the independent brute-force oracle from core's test fixtures, through many changes.
 */
class SimBackendTest {

    @Test
    void searchesEqualBruteForceThroughChanges() {
        for (ChangeMix mix : ChangeMix.values()) {
            WorkloadConfig config = new WorkloadConfig(600, 60, 0.9, 300, mix, 7);
            Workload workload = new Workload(config);
            Bm25Scoring scoring = new Bm25Scoring(workload.startingCatalogue());
            SimBackend backend = new SimBackend(scoring, workload.startingCatalogue(), 151);
            BruteForceOracle oracle = new BruteForceOracle(scoring);
            Iterator<Event> events = workload.events(3_000);
            int checked = 0;
            while (events.hasNext()) {
                Event e = events.next();
                if (e instanceof Event.Write w) {
                    backend.apply(w.change());
                    continue;
                }
                Query q = ((Event.Read) e).query();
                for (ListKind kind : ListKind.values()) {
                    List<ScoredId> expected = oracle.freshList(backend.liveProducts(), q, kind);
                    for (int limit : new int[]{151, 1, 100, 151, 400}) { // repeated and growing limits exercise the memo
                        List<ScoredId> got = backend.search(q, kind, limit);
                        assertEquals(expected.subList(0, Math.min(limit, expected.size())), got,
                                "mix=" + mix + " query=" + q.key() + " kind=" + kind + " limit=" + limit);
                    }
                }
                assertEquals(oracle.freshTopK(backend.liveProducts(), q, 100, 10, 60), backend.freshTopK(q, 100, 10, 60));
                checked++;
            }
            assertTrue(checked > 2_000);
        }
    }

    @Test
    void changesMustArriveInOrder() {
        Workload workload = new Workload(new WorkloadConfig(10, 5, 0.9, 0, ChangeMix.BALANCED, 1));
        SimBackend backend = new SimBackend(new Bm25Scoring(workload.startingCatalogue()), workload.startingCatalogue(), 10);
        Change c = workload.nextChange().change();
        backend.apply(c);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> backend.apply(c));
    }

    /** The primitive reject test must agree with RANK_ORDER, including ties, -0.0 and equal IDs. */
    @Test
    void ranksAfterMatchesRankOrder() {
        double[] scores = {-1.5, -0.0, 0.0, 1e-300, 0.25, 0.25 + Math.ulp(0.25), 3};
        long[] ids = {-5, 0, 7, 8, Long.MAX_VALUE};
        for (double s1 : scores) {
            for (long i1 : ids) {
                for (double s2 : scores) {
                    for (long i2 : ids) {
                        ScoredId worst = new ScoredId(i2, s2);
                        boolean expected = ScoredId.RANK_ORDER.compare(new ScoredId(i1, s1), worst) > 0;
                        assertEquals(expected, SimBackend.ranksAfter(s1, i1, worst), s1 + "/" + i1 + " vs " + worst);
                    }
                }
            }
        }
    }

    /** A kept list that is no longer exact must be caught by the periodic full-search check. */
    @Test
    void fullSearchCheckCatchesAStaleKeptList() {
        ScriptedWorld w = new ScriptedWorld().add(1, 2.0, 2).add(2, 1.0, 1);
        SimBackend backend = w.backend(SimParams.DEFAULT);
        Query q = ScriptedWorld.query("q");
        backend.search(q, ListKind.TEXT, 10);
        backend.checkAgainstFullSearch(q); // kept list is exact: no throw
        backend.applyLeavingMemoStaleForTest(new Change.Delete(1, 1));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> backend.checkAgainstFullSearch(q));
    }

    /**
     * Kept lists survive changes that cannot alter them (review item 1b), and are dropped when they can.
     * L-depth lists of 2 with products scored 3, 2, 1: the kept top 2 is [A, B] and does not hold every match.
     */
    @Test
    void keptListsAreDroppedOnlyWhenAChangeCanAlterThem() {
        ScriptedWorld w = new ScriptedWorld().add(1, 3.0, 3).add(2, 2.0, 2).add(3, 1.0, 1);
        SimBackend backend = new SimBackend(w.scoring, w.start, 2);
        Query q = ScriptedWorld.query("q");
        backend.search(q, ListKind.TEXT, 2);
        assertEquals(1, backend.computedSearches());

        w.scoring.set(4, 0.5, 0.5); // new product below the last kept entry
        backend.apply(new Change.Upsert(1, ScriptedWorld.product(4)));
        backend.apply(new Change.Delete(2, 3)); // product outside the kept list
        backend.apply(new Change.Upsert(3, ScriptedWorld.product(2))); // same scores: unchanged
        backend.search(q, ListKind.TEXT, 2);
        assertEquals(1, backend.computedSearches(), "none of these changes can alter the kept top 2");

        w.scoring.set(5, 2.5, 2.5); // new product above the last kept entry
        backend.apply(new Change.Upsert(4, ScriptedWorld.product(5)));
        assertEquals(List.of(1L, 5L), SimBackend.ids(backend.search(q, ListKind.TEXT, 2)));
        assertEquals(2, backend.computedSearches());

        w.scoring.set(2, 2.0, 9); // only the vector score of a kept product changes
        backend.apply(new Change.Upsert(5, ScriptedWorld.product(2)));
        backend.search(q, ListKind.TEXT, 2);
        assertEquals(2, backend.computedSearches(), "product 2 is outside the text top 2 and its text score is the same");

        backend.apply(new Change.Delete(6, 1)); // a kept product is deleted
        assertEquals(List.of(5L, 2L), SimBackend.ids(backend.search(q, ListKind.TEXT, 2)));
        assertEquals(3, backend.computedSearches());
    }
}
