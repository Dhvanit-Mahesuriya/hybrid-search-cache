package hybridcache.sim;

import hybridcache.core.Change;
import hybridcache.core.Filter;
import hybridcache.core.Product;
import hybridcache.core.Query;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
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
            Change c = w.nextChange().change();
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
            Change c = w.nextChange().change();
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

    /**
     * A product token comes from the product's topic with probability 0.6, otherwise from all 2,000 terms
     * (D9 clarification 4). A token drawn from all terms still falls in that topic now and then, on average once
     * in 50 topics, so the expected share is 0.6 + 0.4 / 50 = 0.608. The topic is read from the product's vector,
     * not from its text, so the choice of topic does not bias the count. About 1% of vectors are nearest to a
     * wrong topic, which lowers the measured share to about 0.60.
     */
    @Test
    void shareOfTopicWords() {
        float[][] centres = topicCentres(CONFIG.seed());
        long own = 0;
        long all = 0;
        for (Product p : WORKLOAD.startingCatalogue()) {
            int topic = nearestTopic(p.vector(), centres);
            for (Map.Entry<String, Integer> term : p.termCounts().entrySet()) {
                all += term.getValue();
                if (topicOfTerm(term.getKey()) == topic) {
                    own += term.getValue();
                }
            }
        }
        assertTrue(all > 100_000, "tokens counted: " + all);
        assertEquals(0.60, (double) own / all, 0.01, "share of a product's words from its own topic");
    }

    /**
     * A query's vector is drawn around the topic of its words with probability 0.8, otherwise around another topic
     * (D9 clarification 4). Only queries with at least three words of one topic are counted, because their topic is
     * clear. This choice looks at the words only, so it does not bias the vectors. About 1% of vectors are nearest
     * to a wrong topic, so the expected share is about 0.8 x 0.99 = 0.79.
     */
    @Test
    void queryVectorsComeFromTheQuerysOwnTopic() {
        WorkloadConfig config = new WorkloadConfig(200, 40_000, 0.9, 10, ChangeMix.BALANCED, 12);
        float[][] centres = topicCentres(config.seed());
        int clear = 0;
        int same = 0;
        for (Query q : new Workload(config).queries()) {
            Map<Integer, Integer> perTopic = new HashMap<>();
            q.terms().forEach(t -> perTopic.merge(topicOfTerm(t), 1, Integer::sum));
            for (Map.Entry<Integer, Integer> e : perTopic.entrySet()) {
                if (e.getValue() >= 3) {
                    clear++;
                    if (nearestTopic(q.vector(), centres) == e.getKey()) {
                        same++;
                    }
                }
            }
        }
        assertTrue(clear > 3_000, "queries with a clear topic: " + clear);
        assertEquals(0.79, (double) same / clear, 0.02, "share of query vectors from the query's own topic");
    }

    /**
     * Product IDs are uniform over a large range and never repeat, for starting and for new products alike
     * (D9 clarification 3). With IDs in creation order, new products would lose every score tie.
     */
    @Test
    void productIdsAreRandom() {
        Workload w = new Workload(new WorkloadConfig(6_000, 50, 0.9, 10, ChangeMix.CHURN, 13));
        List<Long> starting = w.startingCatalogue().stream().map(Product::id).toList();
        Set<Long> everUsed = new HashSet<>(starting);
        assertEquals(starting.size(), everUsed.size(), "starting IDs do not repeat");
        Set<Long> live = new HashSet<>(starting);
        List<Long> inserted = new ArrayList<>();
        for (int i = 0; i < 14_000; i++) {
            switch (w.nextChange().change()) {
                case Change.Delete d -> live.remove(d.productId());
                case Change.Upsert u -> {
                    if (live.add(u.product().id())) {
                        assertTrue(everUsed.add(u.product().id()), "a new product never gets an ID used before");
                        inserted.add(u.product().id());
                    }
                }
            }
        }
        assertTrue(inserted.size() > 5_000, "new products seen: " + inserted.size());
        assertTrue(Workload.MAX_ID >= 1_000_000_000L, "the range is large");
        assertUniformInCreationOrder(starting, "starting products");
        assertUniformInCreationOrder(inserted, "new products");
    }

    /** Every tenth of the ID range holds about 10% of the IDs, and an ID says nothing about creation order. */
    private static void assertUniformInCreationOrder(List<Long> ids, String what) {
        int[] tenths = new int[10];
        int rises = 0;
        for (int i = 0; i < ids.size(); i++) {
            assertTrue(ids.get(i) >= 1 && ids.get(i) <= Workload.MAX_ID, what + ": ID inside the range");
            tenths[(int) Math.min(9, (ids.get(i) - 1) * 10 / Workload.MAX_ID)]++;
            if (i > 0 && ids.get(i) > ids.get(i - 1)) {
                rises++;
            }
        }
        for (int t = 0; t < 10; t++) {
            assertEquals(0.10, tenths[t] / (double) ids.size(), 0.02, what + ": share of IDs in tenth " + t);
        }
        assertEquals(0.50, rises / (double) (ids.size() - 1), 0.03, what + ": share of IDs above the previous one");
    }

    /** The topic centres of a workload, estimated from many sample vectors of the same model. */
    private static float[][] topicCentres(long seed) {
        TextAndVectorModel model = new TextAndVectorModel(new Random(Workload.subSeed(seed, 1)));
        Random rnd = new Random(99);
        float[][] centres = new float[TextAndVectorModel.CLUSTERS][TextAndVectorModel.DIM];
        for (int topic = 0; topic < centres.length; topic++) {
            for (int i = 0; i < 400; i++) {
                float[] v = model.vectorNear(rnd, topic);
                for (int d = 0; d < v.length; d++) {
                    centres[topic][d] += v[d];
                }
            }
        }
        return centres; // all sums have nearly the same length, so they need no normalizing before comparing
    }

    private static int nearestTopic(float[] vector, float[][] centres) {
        int best = 0;
        for (int topic = 1; topic < centres.length; topic++) {
            if (Bm25Scoring.dot(vector, centres[topic]) > Bm25Scoring.dot(vector, centres[best])) {
                best = topic;
            }
        }
        return best;
    }

    /** Term "w123" belongs to topic 3: each topic owns 40 terms in a row. */
    private static int topicOfTerm(String term) {
        return Integer.parseInt(term.substring(1)) / 40;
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

    /** D14 rule 5: every change event carries the live version just before it, or null for a new product. */
    @ParameterizedTest
    @EnumSource(ChangeMix.class)
    void everyChangeCarriesTheVersionItReplaces(ChangeMix mix) {
        Workload w = new Workload(new WorkloadConfig(500, 50, 0.9, 10, mix, 14));
        Map<Long, Product> live = new HashMap<>();
        for (Product p : w.startingCatalogue()) {
            live.put(p.id(), p);
        }
        int replaced = 0;
        for (int i = 0; i < 3_000; i++) {
            Event.Write write = w.nextChange();
            Product expected = switch (write.change()) {
                case Change.Upsert u -> live.put(u.product().id(), u.product());
                case Change.Delete d -> live.remove(d.productId());
            };
            assertSame(expected, write.before(), "change " + write.change().seq());
            replaced += expected == null ? 0 : 1;
        }
        assertTrue(replaced > 1_000 && replaced < 3_000, "inserts and other changes must both occur: " + replaced);
    }
}
