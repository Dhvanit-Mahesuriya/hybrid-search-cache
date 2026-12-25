package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Query;
import hybridcache.core.Rrf;
import hybridcache.core.ScoredId;
import hybridcache.search.EpochDrift.Checkpoint;
import hybridcache.search.EpochDrift.Result;
import hybridcache.search.EpochDrift.ShopChange;
import hybridcache.search.SmallChanges.Mix;
import hybridcache.search.SmallChanges.NewTexts;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.IntStream;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

/** The program of decision B (D16). It uses seeds from 901, not those of the measurement. */
class EpochDriftTest {
    private final TextAnalysis analysis = new TextAnalysis();
    private final List<ShopProduct> catalogue = SmallCatalogue.load();
    private final List<Query> queries = SmallCatalogue.queries(analysis);

    @Test
    void theQueriesAreAsTheRulesSay() {
        assertEquals(40, new HashSet<>(queries.stream().map(Query::key).toList()).size());
        assertEquals(20, queries.stream().filter(q -> q.filter().equals(Filter.ANY)).count());
        assertEquals(10, queries.stream().filter(q -> q.filter().category() != Filter.ANY_CATEGORY).count());
        assertEquals(10, queries.stream().filter(q -> q.filter().minPriceCents() > 0).count());
        assertTrue(queries.stream().allMatch(q -> q.terms().size() >= 1 && q.terms().size() <= 4));
        assertTrue(queries.stream().allMatch(q -> catalogue.stream().anyMatch(p -> q.filter().passes(p.analyzed(analysis)))));
    }

    /** At every checkpoint both answers are computed in another way: two new indexes, each with one statistics epoch. */
    @Test
    void sameResultAsWithSeparateIndexes() throws IOException {
        int differing = 0;
        for (Mix mix : Mix.values()) {
            for (NewTexts newTexts : NewTexts.values()) {
                List<Integer> checkpoints = IntStream.rangeClosed(1, 60).boxed().toList();
                Result result = EpochDrift.measure(new ByteBuffersDirectory(), analysis, catalogue, queries,
                        new SmallChanges(analysis, catalogue, mix, newTexts, 901), checkpoints);
                Result expected = slowly(new SmallChanges(analysis, catalogue, mix, newTexts, 901), checkpoints);
                assertEquals(expected, result, mix + " " + newTexts);
                differing += result.checkpoints().stream().mapToInt(Checkpoint::differing).sum();
            }
        }
        assertTrue(differing > 100, "too few differences to mean anything: " + differing);
    }

    /** With gaps between the checkpoints, the numbers at each checkpoint stay the same. */
    @Test
    void fewerCheckpointsGiveTheSameNumbersThere() throws IOException {
        List<Integer> few = List.of(5, 20, 60);
        Result all = EpochDrift.measure(new ByteBuffersDirectory(), analysis, catalogue, queries,
                new SmallChanges(analysis, catalogue, Mix.BALANCED, NewTexts.SAME, 901), IntStream.rangeClosed(1, 60).boxed().toList());
        Result some = EpochDrift.measure(new ByteBuffersDirectory(), analysis, catalogue, queries,
                new SmallChanges(analysis, catalogue, Mix.BALANCED, NewTexts.SAME, 901), few);
        assertEquals(few.stream().map(n -> all.checkpoints().get(n - 1)).toList(), some.checkpoints());
    }

    private Result slowly(SmallChanges changes, List<Integer> checkpoints) {
        List<Checkpoint> result = new ArrayList<>();
        Map<Integer, Integer> first = new TreeMap<>();
        Map<Long, ShopProduct> live = new TreeMap<>();
        catalogue.forEach(p -> live.put(p.id(), p));
        try (LuceneCatalog frozen = new LuceneCatalog(new ByteBuffersDirectory(), analysis)) {
            long seq = 0;
            for (ShopProduct p : catalogue) {
                frozen.upsert(++seq, p);
            }
            frozen.startEpoch();
            for (int checkpoint : checkpoints) {
                ShopChange change = changes.get();
                if (change.after() == null) {
                    live.remove(change.productId());
                    frozen.delete(++seq, change.productId());
                } else {
                    live.put(change.productId(), change.after());
                    frozen.upsert(++seq, change.after());
                }
                try (LuceneCatalog fresh = new LuceneCatalog(new ByteBuffersDirectory(), analysis)) {
                    long s = 0;
                    for (ShopProduct p : live.values()) {
                        fresh.upsert(++s, p);
                    }
                    fresh.startEpoch();
                    int differing = 0;
                    int products = 0;
                    for (int q = 0; q < queries.size(); q++) {
                        List<Long> a = top10(frozen, queries.get(q));
                        List<Long> b = top10(fresh, queries.get(q));
                        if (!a.equals(b)) {
                            differing++;
                            first.putIfAbsent(q, checkpoint);
                            products += a.stream().sorted().toList().equals(b.stream().sorted().toList()) ? 0 : 1;
                        }
                    }
                    result.add(new Checkpoint(checkpoint, differing, products));
                }
            }
        }
        return new Result(result, IntStream.range(0, queries.size())
                .mapToObj(q -> first.getOrDefault(q, EpochDrift.NEVER)).toList());
    }

    private static List<Long> top10(LuceneCatalog catalog, Query query) {
        return Rrf.fuse(catalog.search(query, ListKind.TEXT, 100).stream().map(ScoredId::productId).toList(),
                catalog.search(query, ListKind.VECTOR, 100).stream().map(ScoredId::productId).toList(), 100, 10, 60);
    }

    @Test
    void priceChangesAloneNeverMakeADifference() throws IOException {
        SmallChanges all = new SmallChanges(analysis, catalogue, Mix.PRICE_HEAVY, NewTexts.SAME, 902);
        Map<Long, String> texts = new TreeMap<>();
        catalogue.forEach(p -> texts.put(p.id(), p.text()));
        Result result = EpochDrift.measure(new ByteBuffersDirectory(), analysis, catalogue, queries, () -> {
            while (true) {
                ShopChange c = all.get();
                if (c.after() != null && c.after().text().equals(texts.get(c.productId()))) {
                    return c;
                }
            }
        }, List.of(1, 10, 100));
        assertEquals(List.of(new Checkpoint(1, 0, 0), new Checkpoint(10, 0, 0), new Checkpoint(100, 0, 0)), result.checkpoints());
        assertEquals(100, result.longestGoodEpoch());
        assertEquals(EpochDrift.NEVER, EpochDrift.median(result.firstDifference()));
    }

    /** 40 queries: 2 may differ (5%), 3 may not. A later return below the limit does not help. */
    @Test
    void theLongestGoodEpochEndsBeforeTheFirstCheckpointAboveFivePercent() {
        assertEquals(5, longest(0, 2, 3, 0));
        assertEquals(0, longest(3, 0, 0, 0));
        assertEquals(20, longest(2, 2, 2, 2));
    }

    private static int longest(int... differing) {
        List<Checkpoint> checkpoints = new ArrayList<>();
        int[] changes = {1, 5, 10, 20};
        for (int i = 0; i < 4; i++) {
            checkpoints.add(new Checkpoint(changes[i], differing[i], 0));
        }
        return new Result(checkpoints, java.util.Collections.nCopies(40, 1)).longestGoodEpoch();
    }

    @Test
    void theMedianOfAnEvenNumberIsTheLowerMiddleValue() {
        assertEquals(3, EpochDrift.median(List.of(9, 3, 1, 7)));
        assertEquals(7, EpochDrift.median(List.of(9, 7, 1)));
    }

    @Test
    void changesFollowTheRules() {
        for (Mix mix : Mix.values()) {
            for (NewTexts newTexts : NewTexts.values()) {
                Map<Long, ShopProduct> live = new TreeMap<>();
                catalogue.forEach(p -> live.put(p.id(), p));
                SmallChanges changes = new SmallChanges(analysis, catalogue, mix, newTexts, 903);
                int[] count = new int[4]; // insert, delete, price, text
                HashSet<Integer> newBrands = new HashSet<>();
                for (int i = 0; i < 20_000; i++) {
                    ShopChange c = changes.get();
                    ShopProduct before = live.get(c.productId());
                    if (c.after() == null) {
                        assertTrue(before != null);
                        live.remove(c.productId());
                        count[1]++;
                        continue;
                    }
                    live.put(c.productId(), c.after());
                    if (before == null) {
                        newBrands.add(c.after().category());
                        count[0]++;
                    } else if (before.priceCents() == c.after().priceCents() && !before.text().equals(c.after().text())) {
                        assertArrayEquals(before.vector(), c.after().vector());
                        count[3]++;
                    } else {
                        assertEquals(before.text(), c.after().text());
                        count[2]++;
                    }
                }
                int[] percent = mix == Mix.BALANCED ? new int[] {25, 25, 40, 10} : new int[] {10, 10, 75, 5};
                for (int i = 0; i < 4; i++) {
                    assertEquals(percent[i], count[i] / 200.0, 2.0, mix + " kind " + i);
                }
                assertEquals(newTexts == NewTexts.SAME ? 5 : 1, newBrands.size(), "brands of new products, with no brand as one");
            }
        }
    }
}
