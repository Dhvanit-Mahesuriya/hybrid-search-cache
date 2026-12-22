package hybridcache.core;

import hybridcache.check.BruteForceOracle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The production-sized setting K = 10, L = 100, R = 50 on about 2,000 products, so that most lists
 * are not exhausted and the floor, overflow and refill paths run all the time.
 * RandomOpsTest keeps the tiny catalogue, where ties and empty lists are dense.
 *
 * Every read is compared with brute force. The full invariant is checked on every entry every
 * 250 changes (checking after every change would cost about 4e9 score calls).
 */
class LargeRandomOpsTest {
    static final long SEED = 20261222L;
    static final int PRODUCTS = 2_000;
    static final int CHANGES = 50_000;
    static final int READS_PER_CHANGE_INVERSE = 2; // one read every 2 changes
    static final int INVARIANT_EVERY = 250;
    static final int TERMS = 30;
    static final int TERMS_PER_PRODUCT = 6;
    static final int DIM = 8;
    static final int CATEGORIES = 5;
    static final int QUERIES = 24;

    @ParameterizedTest
    @EnumSource(RefillPolicy.class)
    void productionSizedListsMatchBruteForce(RefillPolicy policy) {
        CacheConfig config = new CacheConfig(10, 100, 50, 60, policy);
        Random rnd = new Random(SEED);
        OverlapScoring scoring = new OverlapScoring();
        InMemoryCatalog catalog = new InMemoryCatalog(scoring);
        BruteForceOracle oracle = new BruteForceOracle(scoring);
        RepairingCache cache = new RepairingCache(config, catalog, scoring);
        Set<Long> usedIds = new HashSet<>();
        long seq = 0;

        for (int i = 0; i < PRODUCTS; i++) {
            Change c = new Change.Upsert(++seq, randomProduct(rnd, freshId(rnd, usedIds)));
            catalog.apply(c);
        }
        List<Query> queries = new ArrayList<>();
        for (int i = 0; i < QUERIES; i++) {
            queries.add(randomQuery(rnd, i));
        }

        long reads = 0;
        long listsSeen = 0;
        long listsNotExhausted = 0;
        for (int step = 1; step <= CHANGES; step++) {
            Change change = randomChange(rnd, ++seq, catalog, usedIds);
            catalog.apply(change);
            cache.apply(change);

            if (step % READS_PER_CHANGE_INVERSE == 0) {
                Query q = queries.get(rnd.nextInt(QUERIES));
                List<Long> expected = oracle.freshTopK(catalog.liveProducts(), q, config.depthL(), config.topK(), config.rrfK());
                List<Long> actual = cache.get(q);
                reads++;
                if (!expected.equals(actual)) {
                    throw new AssertionError("seed=" + SEED + " policy=" + policy + " step=" + step + " query=" + q.key()
                            + ": cache " + actual + " but fresh search " + expected);
                }
                CacheEntry entry = cache.entry(q).orElseThrow();
                for (ListKind kind : ListKind.values()) {
                    listsSeen++;
                    if (!entry.list(kind).exhausted()) {
                        listsNotExhausted++;
                    }
                }
            }
            if (step % INVARIANT_EVERY == 0) {
                for (CacheEntry entry : cache.entries()) {
                    Optional<String> broken = oracle.checkInvariant(entry, catalog.liveProducts(), config.capacityD());
                    if (broken.isPresent()) {
                        throw new AssertionError("seed=" + SEED + " policy=" + policy + " step=" + step + ": " + broken.get());
                    }
                }
            }
        }

        CacheStats stats = cache.stats();
        double notExhaustedShare = (double) listsNotExhausted / listsSeen;
        System.out.printf("LargeRandomOpsTest policy=%s seed=%d products~%d live=%d changes=%d readsCompared=%d "
                        + "listsNotExhausted=%.1f%% listSearches=%d refills=%d misses=%d mismatches=0%n",
                policy, SEED, PRODUCTS, catalog.liveProducts().size(), CHANGES, reads,
                100 * notExhaustedShare, stats.listSearches(), stats.refills(), stats.misses());
        assertTrue(notExhaustedShare >= 0.5, "need at least 50% non-exhausted lists, got " + notExhaustedShare);
        assertTrue(stats.refills() > 0, "refills must happen");
    }

    /** Insert 30%, delete 30%, price change 25%, text and vector change 15%. Inserts and deletes balance. */
    private static Change randomChange(Random rnd, long seq, InMemoryCatalog catalog, Set<Long> usedIds) {
        int w = rnd.nextInt(100);
        if (w < 30 || catalog.liveProducts().isEmpty()) {
            return new Change.Upsert(seq, randomProduct(rnd, freshId(rnd, usedIds)));
        }
        Product p = randomLive(rnd, catalog);
        if (w < 60) {
            return new Change.Delete(seq, p.id());
        }
        if (w < 85) {
            return new Change.Upsert(seq, new Product(p.id(), p.terms(), p.vector(), randomPrice(rnd), p.category()));
        }
        return new Change.Upsert(seq, new Product(p.id(), randomTerms(rnd, TERMS_PER_PRODUCT), randomVector(rnd),
                p.priceCents(), p.category()));
    }

    private static Product randomLive(Random rnd, InMemoryCatalog catalog) {
        int index = rnd.nextInt(catalog.liveProducts().size());
        return catalog.liveProducts().stream().skip(index).findFirst().orElseThrow();
    }

    /** Random IDs, so a new product does not always lose ties to older ones. */
    private static long freshId(Random rnd, Set<Long> usedIds) {
        long id;
        do {
            id = 1 + rnd.nextInt(1_000_000_000);
        } while (!usedIds.add(id));
        return id;
    }

    private static Product randomProduct(Random rnd, long id) {
        return new Product(id, randomTerms(rnd, TERMS_PER_PRODUCT), randomVector(rnd), randomPrice(rnd),
                rnd.nextInt(CATEGORIES));
    }

    /** Mostly broad queries, so most lists hold more than D = 150 matches; a few narrow ones stay exhausted. */
    private static Query randomQuery(Random rnd, int i) {
        int category = rnd.nextInt(4) == 0 ? rnd.nextInt(CATEGORIES) : Filter.ANY_CATEGORY;
        long lo = rnd.nextInt(3) == 0 ? 1 + rnd.nextInt(50) : 1;
        long hi = lo + 20 + rnd.nextInt(80);
        return new Query("q" + i, randomTerms(rnd, 1 + rnd.nextInt(3)), randomVector(rnd), new Filter(category, lo, hi));
    }

    private static Set<String> randomTerms(Random rnd, int count) {
        Set<String> terms = new HashSet<>();
        while (terms.size() < count) {
            terms.add("t" + rnd.nextInt(TERMS));
        }
        return terms;
    }

    private static float[] randomVector(Random rnd) {
        float[] v = new float[DIM];
        for (int i = 0; i < DIM; i++) {
            v[i] = rnd.nextInt(5) - 2;
        }
        return v;
    }

    private static long randomPrice(Random rnd) {
        return 1 + rnd.nextInt(100);
    }
}
