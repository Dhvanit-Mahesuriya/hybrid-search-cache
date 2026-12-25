package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.CacheConfig;
import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.RefillPolicy;
import hybridcache.core.ScoredId;
import hybridcache.core.SmallEntryCache;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

/**
 * Written by the separate reviewer of M3, who had only the code and the claim. Extreme IDs, prices, filters, texts and
 * vectors, small limits, merges and short epochs. The expected answers come from {@link AttackOracle}, which shares no
 * logic with the cache, the catalogue or Lucene. More seeds: -Dattack.seeds=300.
 */
class AttackRandomTest {
    static final long[] IDS = {Long.MIN_VALUE, Long.MIN_VALUE + 1, -10, -1, 0, 1, 9, 10, 11, 100, 1L << 53, (1L << 53) + 1,
        Long.MAX_VALUE - 1, Long.MAX_VALUE};
    static final long[] PRICES = {Long.MIN_VALUE, Long.MIN_VALUE + 1, -1, 0, 1, 2, 3, 100, Long.MAX_VALUE - 1, Long.MAX_VALUE};
    static final int[] CATEGORIES = {Integer.MIN_VALUE, -2, -1, 0, 1, 2, Integer.MAX_VALUE};
    long hits;
    long reads;
    long lists;
    long changes;
    long epochs;

    static long id(Random r) {
        return r.nextInt(3) == 0 ? IDS[r.nextInt(IDS.length)] : r.nextInt(60) - 20;
    }

    static float[] unit(Random r) {
        float[] v = new float[16];
        int kind = r.nextInt(3);
        if (kind == 0) {
            v[r.nextInt(4)] = r.nextBoolean() ? 1 : -1;
        } else if (kind == 1) {
            for (int i = 0; i < 4; i++) {
                v[i * 3] = r.nextBoolean() ? .5f : -.5f;
            }
        } else {
            for (int i = 0; i < 16; i++) {
                v[i] = r.nextBoolean() ? .25f : -.25f;
            }
        }
        for (int i = 0; i < 16; i++) {
            if (v[i] == 0 && r.nextInt(4) == 0) {
                v[i] = -0f;
            }
        }
        return v;
    }

    static float[] any(Random r) {
        float[] v = unit(r);
        int kind = r.nextInt(6);
        float f = kind == 0 ? 0 : kind == 1 ? 4096 : kind == 2 ? -3 : kind == 3 ? 0x1p-10f : 1;
        for (int i = 0; i < v.length; i++) {
            v[i] *= f;
        }
        return v;
    }

    static String text(Random r) {
        int n = switch (r.nextInt(12)) {
            case 0 -> 0;
            case 1 -> 200 + r.nextInt(400);
            case 2 -> 20 + r.nextInt(30);
            default -> 1 + r.nextInt(5);
        };
        StringBuilder b = new StringBuilder(r.nextInt(5) == 0 ? "  !! " : "");
        for (int i = 0; i < n; i++) {
            int w = r.nextInt(r.nextInt(3) == 0 ? 40 : 4);
            b.append(r.nextInt(10) == 0 ? "W" : "w").append(w).append(r.nextInt(5) == 0 ? " - \t" : " ");
        }
        return b.toString();
    }

    static Query query(Random r, String key) {
        Set<String> terms = new HashSet<>();
        int n = switch (r.nextInt(8)) {
            case 0 -> 0;
            case 1 -> 45;
            default -> 1 + r.nextInt(4);
        };
        for (int i = 0; i < n; i++) {
            terms.add("w" + r.nextInt(r.nextBoolean() ? 4 : 45));
        }
        long a = PRICES[r.nextInt(PRICES.length)];
        long b = PRICES[r.nextInt(PRICES.length)];
        Filter f = switch (r.nextInt(5)) {
            case 0, 1 -> Filter.ANY;
            case 2 -> new Filter(r.nextInt(3), Long.MIN_VALUE, Long.MAX_VALUE);
            case 3 -> new Filter(-1, Math.min(a, b), Math.max(a, b));
            default -> new Filter(r.nextInt(4) == 0 ? Integer.MAX_VALUE : r.nextInt(3) - 1, a, b); // may be an empty range
        };
        return new Query(key, terms, any(r), f);
    }

    static ShopProduct product(Random r, long id) {
        return new ShopProduct(id, text(r), unit(r), PRICES[r.nextInt(PRICES.length)], CATEGORIES[r.nextInt(CATEGORIES.length)]);
    }

    static ShopProduct vary(Random r, ShopProduct p) {
        return switch (r.nextInt(6)) {
            case 0 -> p;
            case 1 -> new ShopProduct(p.id(), p.text(), p.vector(), PRICES[r.nextInt(PRICES.length)], p.category());
            case 2 -> new ShopProduct(p.id(), p.text(), p.vector(), p.priceCents(), CATEGORIES[r.nextInt(CATEGORIES.length)]);
            case 3 -> new ShopProduct(p.id(), p.text() + " w" + r.nextInt(4), p.vector(), p.priceCents(), p.category());
            case 4 -> new ShopProduct(p.id(), p.text(), unit(r), p.priceCents(), p.category());
            default -> product(r, p.id());
        };
    }

    @Test
    void nastyInput() throws Exception {
        for (long seed = 1; seed <= Long.getLong("attack.seeds", 12); seed++) {
            one(seed);
        }
        assertTrue(hits > 5_000 && reads > 2 * hits && lists > 3_000 && epochs > 100,
                "changes %d reads %d hits %d lists %d epochs %d".formatted(changes, reads, hits, lists, epochs));
    }

    void one(long seed) throws Exception {
        Random r = new Random(seed * 7919);
        TextAnalysis analysis = new TextAnalysis();
        TreeMap<Long, ShopProduct> live = new TreeMap<>();
        AttackOracle oracle = new AttackOracle();
        long perEpoch = List.of(Long.MAX_VALUE, 1L, 3L, 50L).get(r.nextInt(4));
        int l = List.of(1, 2, 5, 20, 60, 10_000).get(r.nextInt(6));
        int k = 1 + r.nextInt(Math.min(l, 25));
        int c = List.of(0, 1, 60, 1000).get(r.nextInt(4));
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis, perEpoch)) {
            long seq = 0;
            int start = r.nextInt(4) == 0 ? 0 : r.nextInt(80);
            for (int i = 0; i < start; i++) {
                ShopProduct p = product(r, id(r));
                live.put(p.id(), p);
                seq += 1 + r.nextInt(3);
                catalog.upsert(seq, p);
            }
            catalog.startEpoch();
            oracle.freeze(live.values());
            long expectedEpoch = 1;
            long inEpoch = 0;
            SmallEntryCache cache = new SmallEntryCache(new CacheConfig(k, l, 0, c, RefillPolicy.LAZY), catalog,
                    catalog.scoring(), r.nextInt(3) == 0 ? 4 : 1000, e -> 1, (key, why) -> { });
            List<Query> queries = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                queries.add(query(r, "q" + i));
            }
            for (int step = 0; step < 400; step++) {
                long id = id(r);
                ShopProduct old = live.get(id);
                seq += 1 + (r.nextInt(5) == 0 ? r.nextInt(1000) : 0);
                Change change;
                if (r.nextInt(3) == 0) {
                    catalog.delete(seq, id);
                    live.remove(id);
                    change = new Change.Delete(seq, id);
                } else {
                    ShopProduct p = old == null ? product(r, id) : vary(r, old);
                    catalog.upsert(seq, p);
                    live.put(id, p);
                    change = new Change.Upsert(seq, p.analyzed(analysis));
                }
                changes++;
                if (++inEpoch >= perEpoch) {
                    oracle.freeze(live.values());
                    inEpoch = 0;
                    expectedEpoch++;
                }
                cache.apply(change, old == null ? null : old.analyzed(analysis));
                if (r.nextInt(10) == 0) { // the same change again must do nothing
                    if (change instanceof Change.Delete) {
                        catalog.delete(seq, id);
                    } else {
                        catalog.upsert(seq, live.get(id));
                    }
                    cache.apply(change, old == null ? null : old.analyzed(analysis));
                }
                if (r.nextInt(40) == 0) {
                    catalog.writer.forceMerge(1);
                }
                if (r.nextInt(100) == 0) {
                    catalog.startEpoch();
                    oracle.freeze(live.values());
                    inEpoch = 0;
                    expectedEpoch++;
                }
                assertEquals(expectedEpoch, catalog.epoch());
                for (Query q : queries) {
                    if (r.nextInt(3) == 0) {
                        continue;
                    }
                    long before = cache.stats().hits();
                    List<Long> got = cache.get(q);
                    reads++;
                    hits += cache.stats().hits() - before;
                    assertEquals(oracle.top(live.values(), q, k, l, c), got, "seed " + seed + " step " + step + " " + q + " " + Arrays.toString(q.vector()));
                    if (r.nextInt(8) == 0) {
                        for (ListKind kind : ListKind.values()) {
                            int limit = r.nextBoolean() ? l : 1 + r.nextInt(70);
                            List<AttackOracle.Hit> lucene = new ArrayList<>();
                            for (ScoredId s : catalog.search(q, kind, limit)) {
                                assertEquals((double) (float) s.score(), s.score());
                                lucene.add(new AttackOracle.Hit(s.productId(), (float) s.score()));
                            }
                            assertEquals(oracle.list(live.values(), q, kind == ListKind.TEXT, limit), lucene, kind + " seed " + seed);
                            lists++;
                        }
                    }
                }
            }
            epochs += expectedEpoch;
        }
    }
}
