package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.Product;
import hybridcache.core.Query;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The D9 workload settings, checked by measuring what the generator produces (review item 2b).
 * Tolerances are several standard errors wide for the sample sizes used, with fixed seeds.
 */
class WorkloadTest {
    static final WorkloadConfig CONFIG = new WorkloadConfig(10_000, 5_000, 0.9, 10, ChangeMix.BALANCED, 3);
    static final Workload WORKLOAD = new Workload(CONFIG);

    @Test
    void queryLengthsFilterSharesAndPriceBands() {
        List<Query> queries = WORKLOAD.queries();
        assertEquals(5_000, queries.size());
        double[] lengthShare = new double[5];
        int category = 0;
        int price = 0;
        long[] prices = WORKLOAD.startingCatalogue().stream().mapToLong(Product::priceCents).sorted().toArray();
        for (Query q : queries) {
            lengthShare[q.terms().size()] += 1.0 / queries.size();
            Filter f = q.filter();
            if (f.category() != Filter.ANY_CATEGORY) {
                category++;
                assertTrue(f.category() >= 0 && f.category() < 20);
            }
            if (f.minPriceCents() != Long.MIN_VALUE || f.maxPriceCents() != Long.MAX_VALUE) {
                price++;
                // The band covers a share U(0.1, 0.5) of the starting prices (D9 clarification 9).
                double share = (double) Arrays.stream(prices).filter(p -> p >= f.minPriceCents() && p <= f.maxPriceCents()).count()
                        / prices.length;
                assertTrue(share >= 0.09 && share <= 0.52, "price band share " + share);
            }
        }
        double[] expected = {0, 0.20, 0.35, 0.30, 0.15};
        for (int k = 1; k <= 4; k++) {
            assertEquals(expected[k], lengthShare[k], 0.025, "share of queries with " + k + " terms");
        }
        assertEquals(0.5, category / 5_000.0, 0.025, "category filter share");
        assertEquals(0.3, price / 5_000.0, 0.025, "price filter share");
    }

    @Test
    void productsTextLengthPricesAndCategories() {
        List<Product> products = WORKLOAD.startingCatalogue();
        assertEquals(10_000, products.size());
        int[] lengths = products.stream().mapToInt(Product::length).sorted().toArray();
        long[] prices = products.stream().mapToLong(Product::priceCents).sorted().toArray();
        assertEquals(12, lengths[lengths.length / 2], 1, "median text length");
        assertTrue(lengths[0] >= 3 && lengths[lengths.length - 1] <= 60);
        assertEquals(2_000, prices[prices.length / 2], 120, "median price in cents");
        assertTrue(prices[0] >= 100 && prices[prices.length - 1] <= 1_000_000);
        // log-sigma 1.0: the 84th percentile is about e = 2.72 times the median
        assertEquals(Math.E, (double) prices[(int) (prices.length * 0.8413)] / prices[prices.length / 2], 0.25);
        int[] perCategory = new int[20];
        products.forEach(p -> perCategory[p.category()]++);
        for (int c : perCategory) {
            assertEquals(500, c, 90, "category counts are uniform");
        }
    }

    /**
     * Vector noise sigma = 0.2 per dimension (D9 clarification 4, revised): two products of one cluster have
     * an expected cosine of about 1 / (1 + 64 x 0.04) = 0.28. With sigma = 0.5 it would be about 0.06.
     */
    @Test
    void vectorNoise() {
        TextAndVectorModel model = new TextAndVectorModel(new Random(5));
        Random rnd = new Random(6);
        double sum = 0;
        int n = 4_000;
        for (int i = 0; i < n; i++) {
            int cluster = rnd.nextInt(TextAndVectorModel.CLUSTERS);
            sum += Bm25Scoring.dot(model.vectorNear(rnd, cluster), model.vectorNear(rnd, cluster));
        }
        assertEquals(0.28, sum / n, 0.04, "mean cosine within a cluster");
    }

    /** A price change multiplies the old price by exp(N(0, 0.15^2)) (D9 clarification 8); it is not drawn fresh. */
    @Test
    void priceChangesAreSmallStepsFromTheOldPrice() {
        Workload w = new Workload(new WorkloadConfig(2_000, 50, 0.9, 10, ChangeMix.PRICE_HEAVY, 4));
        Map<Long, Product> live = new HashMap<>();
        w.startingCatalogue().forEach(p -> live.put(p.id(), p));
        double sum = 0;
        double sumSq = 0;
        int n = 0;
        for (int i = 0; i < 20_000; i++) {
            Change c = w.nextChange();
            if (c instanceof Change.Upsert u) {
                Product old = live.get(u.product().id());
                if (old != null && old.termCounts().equals(u.product().termCounts()) && old.priceCents() >= 200
                        && old.priceCents() <= 500_000) { // away from the clipping limits
                    double r = Math.log((double) u.product().priceCents() / old.priceCents());
                    sum += r;
                    sumSq += r * r;
                    n++;
                }
                live.put(u.product().id(), u.product());
            } else {
                live.remove(((Change.Delete) c).productId());
            }
        }
        double mean = sum / n;
        double sd = Math.sqrt(sumSq / n - mean * mean);
        assertTrue(n > 10_000, "price changes seen: " + n);
        assertEquals(0, mean, 0.01, "log price ratio mean");
        assertEquals(0.15, sd, 0.01, "log price ratio standard deviation");
    }

    /**
     * Each mix produces inserts, deletes, price changes and text changes in its D9 shares. Deletes and updates
     * pick a live product; inserts bring a new ID; a text change keeps price and category, a price change keeps
     * text, vector and category.
     */
    @ParameterizedTest
    @EnumSource(ChangeMix.class)
    void changeMixAndTargets(ChangeMix mix) {
        Workload w = new Workload(new WorkloadConfig(2_000, 50, 0.9, 10, mix, 5));
        Map<Long, Product> live = new HashMap<>();
        w.startingCatalogue().forEach(p -> live.put(p.id(), p));
        int[] kinds = new int[4]; // insert, delete, price, text
        Map<Long, Integer> picked = new HashMap<>();
        int n = 40_000;
        for (int i = 0; i < n; i++) {
            Change c = w.nextChange();
            switch (c) {
                case Change.Delete d -> {
                    assertTrue(live.remove(d.productId()) != null, "deletes pick a live product");
                    kinds[1]++;
                    picked.merge(d.productId(), 1, Integer::sum);
                }
                case Change.Upsert u -> {
                    Product old = live.put(u.product().id(), u.product());
                    if (old == null) {
                        kinds[0]++;
                    } else {
                        assertEquals(old.category(), u.product().category(), "updates keep the category");
                        picked.merge(old.id(), 1, Integer::sum);
                        if (old.termCounts().equals(u.product().termCounts())) {
                            assertTrue(Arrays.equals(old.vector(), u.product().vector()), "price change keeps the vector");
                            kinds[2]++;
                        } else {
                            assertEquals(old.priceCents(), u.product().priceCents(), "text change keeps the price");
                            kinds[3]++;
                        }
                    }
                }
            }
        }
        // The D9 shares written out, so a wrong ChangeMix constant fails too (insert/delete/price/text, percent).
        double[] expected = switch (mix) {
            case BALANCED -> new double[]{25, 25, 40, 10};
            case PRICE_HEAVY -> new double[]{10, 10, 75, 5};
            case CHURN -> new double[]{45, 45, 5, 5};
        };
        for (int k = 0; k < 4; k++) {
            assertEquals(expected[k] / 100, kinds[k] / (double) n, 0.012, mix + " share of change kind " + k);
        }
        // Uniform picks: no product is picked far more often than an even spread would allow.
        int max = picked.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        assertTrue(max < 40, "most picks of one product: " + max);
    }

    /** A change comes before a read with probability rate / 1000, and reads follow Zipf(alpha) popularity. */
    @Test
    void changeRateAndPopularity() {
        Workload w = new Workload(new WorkloadConfig(1_000, 5_000, 0.9, 10, ChangeMix.BALANCED, 6));
        int reads = 0;
        int writes = 0;
        Map<String, Integer> perQuery = new HashMap<>();
        for (Iterator<Event> it = w.events(200_000); it.hasNext(); ) {
            Event e = it.next();
            if (e instanceof Event.Read r) {
                reads++;
                perQuery.merge(r.query().key(), 1, Integer::sum);
            } else {
                writes++;
            }
        }
        assertEquals(200_000, reads);
        assertEquals(2_000, writes, 140, "about 10 changes per 1,000 requests");
        // Rank 1 of Zipf(0.9) over 5,000 queries has probability 1 / H(5000, 0.9) = 1 / 14.0068.
        int top = perQuery.values().stream().mapToInt(Integer::intValue).max().orElseThrow();
        assertEquals(200_000 / 14.0068, top, 400, "reads of the most popular query");
    }
}
