package hybridcache.core;

import hybridcache.check.BruteForceOracle;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

/**
 * Runs a list of operations against the cache and checks it against brute force after every one.
 * Small vocabularies, 2-dimensional integer vectors and tiny price ranges make ties, empty matches
 * and filter crossings common.
 */
final class OpsRunner {
    static final int TERMS = 6;
    static final int QUERIES = 6;

    /** type: 0 insert, 1 delete, 2 price change, 3 text and vector change, 4 read, 5 replay an old change. */
    record Op(int type, int a, int b, int c, int d) {
    }

    record Outcome(int ops, int readsCompared, long listSearches, long refills) {
    }

    private final CacheConfig config;
    private final OverlapScoring scoring = new OverlapScoring();
    private final InMemoryCatalog catalog = new InMemoryCatalog(scoring);
    private final BruteForceOracle oracle = new BruteForceOracle(scoring);
    private final RepairingCache cache;
    private final List<Query> queries = new ArrayList<>();
    private final List<Change> history = new ArrayList<>();
    private long nextId = 1;
    private long seq = 0;
    private int readsCompared = 0;

    OpsRunner(CacheConfig config, long querySeed) {
        this.config = config;
        this.cache = new RepairingCache(config, catalog, scoring);
        Random rnd = new Random(querySeed);
        for (int i = 0; i < QUERIES; i++) {
            int category = rnd.nextInt(5) - 1; // -1 = any, 3 = matches nothing
            long lo = 1 + rnd.nextInt(5);
            long hi = 1 + rnd.nextInt(5); // lo > hi gives an empty range on purpose
            queries.add(new Query("q" + i, terms(rnd.nextInt(1 << TERMS)),
                    new float[]{rnd.nextInt(5) - 2, rnd.nextInt(5) - 2}, new Filter(category, lo, hi)));
        }
    }

    Outcome run(List<Op> ops) {
        for (int i = 0; i < ops.size(); i++) {
            Op op = ops.get(i);
            apply(op);
            for (CacheEntry entry : cache.entries()) {
                Optional<String> broken = oracle.checkInvariant(entry, catalog.liveProducts(), config.capacityD());
                if (broken.isPresent()) {
                    throw new AssertionError("op #" + i + " " + op + " broke " + entry.query().key() + ": " + broken.get());
                }
            }
        }
        for (Query q : queries) {
            compare(q, null);
        }
        return new Outcome(ops.size(), readsCompared, cache.stats().listSearches(), cache.stats().refills());
    }

    private void apply(Op op) {
        List<Product> live = new ArrayList<>(catalog.liveProducts());
        switch (op.type()) {
            case 0 -> change(new Change.Upsert(++seq, product(nextId++, op.a(), op.b(), op.c(), op.d())));
            case 1 -> {
                if (!live.isEmpty()) {
                    change(new Change.Delete(++seq, live.get(Math.floorMod(op.a(), live.size())).id()));
                }
            }
            case 2 -> {
                if (!live.isEmpty()) {
                    Product p = live.get(Math.floorMod(op.a(), live.size()));
                    change(new Change.Upsert(++seq, new Product(p.id(), p.terms(), p.vector(),
                            1 + Math.floorMod(op.b(), 5), p.category())));
                }
            }
            case 3 -> {
                if (!live.isEmpty()) {
                    Product p = live.get(Math.floorMod(op.a(), live.size()));
                    change(new Change.Upsert(++seq, new Product(p.id(), terms(op.b()),
                            new float[]{Math.floorMod(op.c(), 5) - 2, Math.floorMod(op.d(), 5) - 2},
                            p.priceCents(), p.category())));
                }
            }
            case 4 -> compare(queries.get(Math.floorMod(op.a(), QUERIES)), op);
            case 5 -> {
                if (!history.isEmpty()) {
                    cache.apply(history.get(Math.floorMod(op.a(), history.size())));
                }
            }
            default -> throw new IllegalArgumentException("unknown op type " + op.type());
        }
    }

    private void change(Change c) {
        history.add(c);
        catalog.apply(c);
        cache.apply(c);
    }

    private void compare(Query q, Op op) {
        List<Long> expected = oracle.freshTopK(catalog.liveProducts(), q, config.depthL(), config.topK(), config.rrfK());
        boolean miss = cache.entry(q).isEmpty();
        List<Long> actual = cache.get(q);
        readsCompared++;
        if (!expected.equals(actual)) {
            throw new AssertionError("read " + q.key() + (op == null ? " (final sweep)" : " at " + op)
                    + ": cache " + actual + " but fresh search " + expected);
        }
        if (miss) {
            checkTightAfterBuild(cache.entry(q).orElseThrow());
        }
    }

    /**
     * The invariant alone accepts a list that loses information (floor too high, exhausted never set):
     * reads stay correct, but extra refills inflate the search counts M2 relies on.
     * Right after a build, both flags are fully determined by the fresh search.
     */
    private void checkTightAfterBuild(CacheEntry entry) {
        for (ListKind kind : ListKind.values()) {
            List<ScoredId> fresh = oracle.freshList(catalog.liveProducts(), entry.query(), kind);
            RankedList list = entry.list(kind);
            boolean shouldBeExhausted = fresh.size() <= config.capacityD();
            Optional<ScoredId> expectedFloor = shouldBeExhausted
                    ? Optional.empty() : Optional.of(fresh.get(config.capacityD() - 1));
            if (list.exhausted() != shouldBeExhausted || !list.floor().equals(expectedFloor)) {
                throw new AssertionError("build of " + entry.query().key() + " " + kind + ": exhausted="
                        + list.exhausted() + " floor=" + list.floor() + ", expected exhausted="
                        + shouldBeExhausted + " floor=" + expectedFloor);
            }
        }
    }

    private static Product product(long id, int a, int b, int c, int d) {
        return new Product(id, terms(a), new float[]{Math.floorMod(b, 5) - 2, Math.floorMod(c, 5) - 2},
                1 + Math.floorMod(d, 5), Math.floorMod(a + b, 3));
    }

    private static Set<String> terms(int mask) {
        Set<String> terms = new HashSet<>();
        for (int t = 0; t < TERMS; t++) {
            if ((mask & (1 << t)) != 0) {
                terms.add("t" + t);
            }
        }
        return Set.copyOf(terms);
    }

    /** Random config and ops for one seed. Weights: 20% insert, 15% delete, 20% price, 15% text, 25% read, 5% replay. */
    static Outcome runSeed(long seed, RefillPolicy policy, int opCount) {
        Random rnd = new Random(seed);
        int l = 1 + rnd.nextInt(5);
        int r = rnd.nextInt(4);
        int k = 1 + rnd.nextInt(l);
        int rrfK = new int[]{0, 1, 60}[rnd.nextInt(3)];
        CacheConfig config = new CacheConfig(k, l, r, rrfK, policy);
        List<Op> ops = new ArrayList<>();
        for (int i = 0; i < opCount; i++) {
            int w = rnd.nextInt(100);
            int type = w < 20 ? 0 : w < 35 ? 1 : w < 55 ? 2 : w < 70 ? 3 : w < 95 ? 4 : 5;
            ops.add(new Op(type, rnd.nextInt(1 << 10), rnd.nextInt(1 << 10), rnd.nextInt(1 << 10), rnd.nextInt(1 << 10)));
        }
        try {
            return new OpsRunner(config, seed).run(ops);
        } catch (AssertionError e) {
            throw new AssertionError("seed=" + seed + " policy=" + policy + " config=" + config + ": " + e.getMessage(), e);
        }
    }
}
