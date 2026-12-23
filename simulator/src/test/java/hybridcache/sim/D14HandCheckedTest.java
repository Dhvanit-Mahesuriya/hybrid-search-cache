package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.Scoring;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The rules of D14 on small catalogues, with numbers worked out by hand. K = 2, L = 2, R = 1, so D = 3.
 *
 * <p>The start catalogue: products 10, 20, 30, 40, 50 with scores 5, 4, 3, 2, 1 in both lists. So a full entry
 * holds [10, 20, 30] twice, the answer is [10, 20], and the key at place L = 2 is (4.0, ID 20).
 *
 * <p>Sizes (1 term, 1 counted vector component, 2 results, 16 bytes per list entry):
 * small = 48 + 8 + 4 + 4 + 20 + 16 + 48 + 8 = 156, full = 156 + 6 x 16 = 252.
 */
class D14HandCheckedTest {
    static final SimParams P = new SimParams(2, 2, 1, 60);
    static final EntrySize SIZE = MemoryModel.counting(1, 16);
    static final long SMALL = 156;
    static final long FULL = 252;
    static final long BIG = 1L << 40;
    static final Query Q1 = ScriptedWorld.query("q1");
    static final Query Q2 = ScriptedWorld.query("q2");
    static final Query Q3 = ScriptedWorld.query("q3");
    static final Query Q4 = ScriptedWorld.query("q4");

    /** One strategy on a hand-written catalogue. Unlike in ScriptedWorld, every version of a product has its own scores. */
    static final class World {
        private final Map<Product, double[]> scores = new IdentityHashMap<>();
        private final Map<Long, Product> live = new HashMap<>();
        final Scoring scoring = (kind, query, product) -> {
            double score = scores.get(product)[kind == ListKind.TEXT ? 0 : 1];
            return Double.isNaN(score) ? OptionalDouble.empty() : OptionalDouble.of(score);
        };
        private SimBackend backend;
        Strategy strategy;
        private long now = 0;
        private long seq = 0;

        static World standard(BiFunction<World, SimBackend, Strategy> strategy) {
            World w = new World();
            for (int i = 1; i <= 5; i++) {
                w.start(10L * i, 6.0 - i, 6.0 - i);
            }
            return w.with(strategy);
        }

        World start(long id, double text, double vector) {
            live.put(id, version(id, text, vector, 0));
            return this;
        }

        World with(BiFunction<World, SimBackend, Strategy> make) {
            backend = new SimBackend(scoring, live.values(), P.capacityD() + 1);
            strategy = make.apply(this, backend);
            return this;
        }

        private Product version(long id, double text, double vector, int category) {
            Product p = new Product(id, Set.of("x"), new float[0], 100, category);
            scores.put(p, new double[]{text, vector});
            return p;
        }

        /** Reads the query, checks the answer against a fresh search, and returns how many list-searches it cost. */
        long read(Query q, Long... expected) {
            List<Long> fresh = backend.freshTopK(q, P.depthL(), P.topK(), P.rrfK());
            assertEquals(List.of(expected), fresh, "the test's own expectation is wrong");
            long before = strategy.listSearches();
            assertEquals(fresh, strategy.read(q, now++), "stale answer for " + q.key());
            return strategy.listSearches() - before;
        }

        /** Inserts a product or replaces its version. */
        World put(long id, double text, double vector) {
            return put(id, text, vector, 0);
        }

        World put(long id, double text, double vector, int category) {
            Product after = version(id, text, vector, category);
            return apply(new Change.Upsert(++seq, after), live.put(id, after));
        }

        World delete(long id) {
            return apply(new Change.Delete(++seq, id), live.remove(id));
        }

        private World apply(Change change, Product before) {
            backend.apply(change);
            strategy.change(change, before);
            return this;
        }

        long searches(SearchCause cause) {
            return strategy.searchesByCause()[cause.ordinal()];
        }

        /** Full entries, small entries and bytes, for example "2 full, 1 small, 660 bytes". */
        String state() {
            int small = strategy.smallEntries();
            return (strategy.entries() - small) + " full, " + small + " small, " + strategy.accountedBytes() + " bytes";
        }
    }

    static World shrink(long budgetBytes) {
        return World.standard((w, backend) -> new ShrinkCache(P, w.scoring, backend, budgetBytes, SIZE));
    }

    static World smallOnly(long budgetBytes) {
        return World.standard((w, backend) -> new SmallOnlyCache(P, w.scoring, backend, budgetBytes, SIZE));
    }

    // ---------------------------------------------------------------- shrink: rules 1 to 4 and 6

    @Test
    void whenMemoryIsFullTheEntryReadLongestAgoIsShrunk() {
        World w = shrink(2 * FULL + SMALL);
        assertEquals(2, w.read(Q1, 10L, 20L));
        assertEquals(2, w.read(Q2, 10L, 20L));
        assertEquals("2 full, 0 small, 504 bytes", w.state());
        assertEquals(2, w.read(Q3, 10L, 20L)); // 756 bytes do not fit in 660: q1 becomes small
        assertEquals("2 full, 1 small, 660 bytes", w.state());
        // Rule 6: a small entry answers without a search and stays small.
        assertEquals(0, w.read(Q1, 10L, 20L));
        assertEquals("2 full, 1 small, 660 bytes", w.state());
        assertEquals(6, w.searches(SearchCause.FIRST));
    }

    /**
     * Room for 3 small entries. Read 0: q1 full. Read 1: q2 full, q1 shrinks. Read 2: q1 again.
     * Read 3: q3 full, q2 shrinks, then q3 itself, because no small entry may go while a full one is left.
     * Read 4: q4 shrinks at once, and now a small entry must go. q2 was read longest ago (read 1). It was shrunk
     * after the last read of q1, so if shrinking counted as a read, q1 would go instead.
     */
    @Test
    void shrinkingIsNotAReadAndSmallEntriesGoLast() {
        World w = shrink(3 * SMALL);
        w.read(Q1, 10L, 20L);
        w.read(Q2, 10L, 20L);
        assertEquals("1 full, 1 small, 408 bytes", w.state());
        assertEquals(0, w.read(Q1, 10L, 20L));
        w.read(Q3, 10L, 20L);
        assertEquals("0 full, 3 small, 468 bytes", w.state());
        w.read(Q4, 10L, 20L);
        assertEquals("0 full, 3 small, 468 bytes", w.state());
        assertEquals(0, w.read(Q3, 10L, 20L));
        assertEquals(0, w.read(Q1, 10L, 20L));
        assertEquals(0, w.read(Q4, 10L, 20L));
        assertEquals(2, w.read(Q2, 10L, 20L));
        assertEquals(2, w.searches(SearchCause.EVICTED));
    }

    /** Product 30 rises to the top after q1's last read. q1 must fuse again before it shrinks, or it keeps [10, 20]. */
    @Test
    void anEntryFusesAgainBeforeItShrinks() {
        World w = shrink(FULL + SMALL);
        w.read(Q1, 10L, 20L);
        w.put(30, 9, 9);
        assertEquals("1 full, 0 small, 252 bytes", w.state());
        w.read(Q2, 30L, 10L);
        assertEquals("1 full, 1 small, 408 bytes", w.state());
        assertEquals(0, w.read(Q1, 30L, 10L));
    }

    /**
     * Without 10 and 20, q1's lists hold only [30], and 40 and 50 also match, so q1 needs a refill.
     * It takes 252 - 4 x 16 = 188 bytes. The room for q2 comes from removing q1, not from shrinking it (rule 3).
     */
    @Test
    void anEntryThatNeedsARefillIsRemovedInsteadOfShrunk() {
        World w = shrink(FULL + SMALL);
        w.read(Q1, 10L, 20L);
        w.delete(10).delete(20);
        assertEquals("1 full, 0 small, 188 bytes", w.state());
        w.read(Q2, 30L, 40L);
        assertEquals("1 full, 0 small, 252 bytes", w.state());
        assertEquals(2, w.read(Q1, 30L, 40L));
        assertEquals(2, w.searches(SearchCause.EVICTED));
        assertEquals("1 full, 1 small, 408 bytes", w.state()); // now q2 is shrunk: its lists hold every match
    }

    /** A full entry that is read while a list is too short is refilled: one search per short list. */
    @Test
    void aFullEntryIsRefilledWhenItIsRead() {
        World w = shrink(BIG);
        w.read(Q1, 10L, 20L);
        w.delete(10).delete(20);
        assertEquals(2, w.read(Q1, 30L, 40L));
        assertEquals(2, w.searches(SearchCause.REFILL));
        assertEquals("1 full, 0 small, 252 bytes", w.state());
    }

    /**
     * A change can make lists longer, and then room is needed without any read. Two full entries lose product 10:
     * 2 x (252 - 32) = 440 bytes. A new product 15 with score 3.5 makes the lists [20, 15, 30] again: 504 bytes.
     * The limit is 503, so q1 is shrunk right after the change. Its answer is fused from the new lists.
     */
    @Test
    void roomIsMadeAfterAChangeThatMakesListsLonger() {
        World w = shrink(2 * FULL - 1);
        w.read(Q1, 10L, 20L);
        assertEquals("1 full, 0 small, 252 bytes", w.state());
        w.delete(10);
        assertEquals("1 full, 0 small, 220 bytes", w.state());
        w.read(Q2, 20L, 30L); // a fresh entry: [20, 30, 40]
        assertEquals("2 full, 0 small, 472 bytes", w.state());
        w.put(15, 3.5, 3.5); // q1: [20, 15, 30]; q2: [20, 15, 30], 40 is dropped
        assertEquals("1 full, 1 small, 408 bytes", w.state());
        assertEquals(0, w.read(Q1, 20L, 15L));
        assertEquals(0, w.read(Q2, 20L, 15L));
    }

    /** An entry that does not even fit as a small one is not kept. The answer is still right. */
    @Test
    void anEntryLargerThanTheMemoryIsNotKept() {
        World w = shrink(SMALL - 1);
        assertEquals(2, w.read(Q1, 10L, 20L));
        assertEquals("0 full, 0 small, 0 bytes", w.state());
        assertEquals(2, w.read(Q1, 10L, 20L));
        assertEquals(2, w.searches(SearchCause.EVICTED));
    }

    // ---------------------------------------------------------------- rule 5, on small entries only

    /** After the change, the small entry must still answer without a search, or cost 2 under "invalidated". */
    private static void afterChange(World w, boolean kept, Long... expected) {
        assertEquals(kept ? 1 : 0, w.strategy.smallEntries());
        assertEquals(kept ? 0 : 2, w.read(Q1, expected));
        assertEquals(kept ? 0 : 2, w.searches(SearchCause.INVALIDATED));
    }

    private static World smallQ1() {
        World w = smallOnly(BIG);
        assertEquals(2, w.read(Q1, 10L, 20L));
        assertEquals("0 full, 1 small, 156 bytes", w.state());
        return w;
    }

    @Test
    void aProductThatLeavesTheFirstLDeletesTheEntry() {
        afterChange(smallQ1().put(10, 0.5, 0.5), false, 20L, 30L); // only the old key ranks above the stored one
    }

    @Test
    void aProductThatEntersTheFirstLDeletesTheEntry() {
        afterChange(smallQ1().put(50, 9, 9), false, 50L, 10L); // only the new key ranks above the stored one
        afterChange(smallQ1().put(60, 4.5, 4.5), false, 10L, 60L); // an insert has no old key
    }

    @Test
    void theProductAtPlaceLItselfCounts() {
        afterChange(smallQ1().delete(20), false, 10L, 30L); // its old key equals the stored key
    }

    /** The example of D14: with equal scores, the lower ID ranks first. */
    @Test
    void equalScoresAreDecidedByTheId() {
        afterChange(smallQ1().put(15, 4, 4), false, 10L, 15L); // (4.0, 15) ranks above (4.0, 20)
        afterChange(smallQ1().put(25, 4, 4), true, 10L, 20L); // (4.0, 25) ranks below it
    }

    @Test
    void changesBelowPlaceLKeepTheEntry() {
        afterChange(smallQ1().put(40, 3.5, 3.5).delete(50).put(60, 1, 1).delete(30), true, 10L, 20L);
    }

    @Test
    void equalKeysKeepTheEntry() {
        afterChange(smallQ1().put(10, 5, 5), true, 10L, 20L); // for example a price change inside the filter
    }

    @Test
    void oneChangedListIsEnough() {
        afterChange(smallQ1().put(50, 9, 1), false, 10L, 50L); // only the text key changes
        afterChange(smallQ1().put(50, 1, 9), false, 10L, 50L); // only the vector key changes
    }

    /** Products outside the filter have no key. Moving into the filter gives a new key, moving out removes the old one. */
    @Test
    void theFilterDecidesWhetherAVersionHasAKey() {
        Query q = new Query("q1", Set.of("x"), new float[0], new Filter(0, Long.MIN_VALUE, Long.MAX_VALUE));
        World w = smallOnly(BIG);
        assertEquals(2, w.read(q, 10L, 20L));
        w.put(60, 9, 9, 1); // another category: no key
        w.put(60, 8, 8, 1);
        assertEquals(0, w.read(q, 10L, 20L));
        w.put(60, 8, 8, 0); // the same scores, but now in the filter
        assertEquals(2, w.read(q, 60L, 10L));
        w.put(60, 8, 8, 1); // and out again
        assertEquals(2, w.read(q, 10L, 20L));
    }

    /**
     * Only product 10 matches the text query, so the text list has fewer than L = 2 matches. A new match with the
     * lowest score still enters it at place 2. There, 1/62 ties with product 20's 1/62 from the vector list, and the
     * lower ID 15 wins. An entry that ignored this change would answer [10, 20].
     */
    @Test
    void aListWithFewerThanLMatchesIsAlwaysAffected() {
        World w = new World().start(10, 5, 5).start(20, Double.NaN, 4).start(30, Double.NaN, 3)
                .with((world, backend) -> new SmallOnlyCache(P, world.scoring, backend, BIG, SIZE));
        assertEquals(2, w.read(Q1, 10L, 20L));
        afterChange(w.put(15, 0.1, 0.1), false, 10L, 15L);
    }

    /** With exactly L matches there is a key at place L, so a new match below it changes nothing. */
    @Test
    void aListWithExactlyLMatchesHasAKeyAtPlaceL() {
        World w = new World().start(10, 5, 5).start(20, 4, 4).start(30, Double.NaN, 3)
                .with((world, backend) -> new SmallOnlyCache(P, world.scoring, backend, BIG, SIZE));
        assertEquals(2, w.read(Q1, 10L, 20L));
        afterChange(w.put(15, 0.1, 0.1), true, 10L, 20L);
    }

    /** The same flag, but set when a full entry shrinks. Its text list holds every match, so it needs no refill. */
    @Test
    void shrinkingKeepsTheFlagForFewerThanLMatches() {
        World w = new World().start(10, 5, 5).start(20, Double.NaN, 4).start(30, Double.NaN, 3).start(40, Double.NaN, 2)
                .with((world, backend) -> new ShrinkCache(P, world.scoring, backend, 2 * SMALL, SIZE));
        w.read(Q1, 10L, 20L); // text [10], vector [10, 20, 30]: 156 + 4 x 16 = 220 bytes
        assertEquals("1 full, 0 small, 220 bytes", w.state());
        w.read(Q2, 10L, 20L); // 440 bytes do not fit in 312: both shrink
        assertEquals("0 full, 2 small, 312 bytes", w.state());
        w.put(15, 0.1, 0.1);
        assertEquals("0 full, 0 small, 0 bytes", w.state());
        assertEquals(2, w.read(Q1, 10L, 15L));
        assertEquals(2, w.searches(SearchCause.INVALIDATED));
    }

    /** After an eviction the reason is "evicted" again, not the older "invalidated". */
    @Test
    void theLatestReasonCounts() {
        World w = smallOnly(SMALL);
        w.read(Q1, 10L, 20L);
        w.delete(10);
        assertEquals(2, w.read(Q1, 20L, 30L));
        w.read(Q2, 20L, 30L); // evicts q1
        assertEquals(2, w.read(Q1, 20L, 30L));
        assertEquals(4, w.searches(SearchCause.FIRST));
        assertEquals(2, w.searches(SearchCause.INVALIDATED));
        assertEquals(2, w.searches(SearchCause.EVICTED));
    }

    /** Small entries only: the entry read longest ago is evicted. */
    @Test
    void smallEntriesOnlyEvictsTheEntryReadLongestAgo() {
        World w = smallOnly(2 * SMALL);
        w.read(Q1, 10L, 20L);
        w.read(Q2, 10L, 20L);
        assertEquals(0, w.read(Q1, 10L, 20L));
        assertEquals(2, w.read(Q3, 10L, 20L)); // evicts q2
        assertEquals("0 full, 2 small, 312 bytes", w.state());
        assertEquals(0, w.read(Q1, 10L, 20L));
        assertEquals(2, w.read(Q2, 10L, 20L));
        assertEquals(2, w.searches(SearchCause.EVICTED));
    }

    // ---------------------------------------------------------------- sizes

    /** The table in D14: 3 terms, 10 results, full lists. The simulated vector has 64 components in every case. */
    @Test
    void sizesOfTheTableInD14() {
        Query q = new Query("q", Set.of("a", "b", "c"), new float[64], Filter.ANY);
        List<Long> sizes = new ArrayList<>();
        for (EntrySize size : List.of(MemoryModel.counting(384, 16), MemoryModel.counting(384, 8),
                MemoryModel.counting(64, 16))) {
            sizes.add(size.of(q, 10, 110, 110)); // full entry, R = 10
            sizes.add(size.of(q, 10, 100, 100)); // delete-affected
            sizes.add(size.of(q, 10, 0, 0)); // small entry
        }
        assertEquals(List.of(5_280L, 4_960L, 1_760L, 3_520L, 3_360L, 1_760L, 4_000L, 3_680L, 480L), sizes);
    }
}
