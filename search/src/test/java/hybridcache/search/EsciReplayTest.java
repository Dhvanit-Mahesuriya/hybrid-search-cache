package hybridcache.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.Scoring;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The replay of step 6 on small invented files of the same form, so no download is needed. */
class EsciReplayTest {
    static final int PRODUCTS = 300;
    static final int ASIDE = 200;
    static final int QUERIES = 40;

    @TempDir
    Path dir;

    /** Without this test, a replay that compares nothing would look like a perfect one. */
    @Test
    void aWrongAnswerIsReported() throws IOException {
        writeFiles(dir);
        EsciData data = EsciData.load(dir, new TextAnalysis());
        var settings = new EsciReplay.Settings(PRODUCTS, PRODUCTS, 1_000, 200, 1_000, 25, 402);
        assertEquals(List.of(), EsciReplay.run(data, settings, new ByteBuffersDirectory()).differences());
        Scoring blind = (kind, query, product) -> OptionalDouble.empty(); // the cache believes that no product matches
        List<String> differences = EsciReplay.run(data, settings, new ByteBuffersDirectory(), checked -> blind).differences();
        assertTrue(differences.size() > 10, differences.size() + " differences");
        assertTrue(differences.getFirst().startsWith("read "), differences.getFirst());
    }

    @Test
    void theProductsSetAsideAreNotInTheCatalogue() {
        assertThrows(IllegalArgumentException.class, () -> new EsciReplay.Settings(450, 300, 1, 0, 100, 25, 402));
    }

    static void writeFiles(Path dir) throws IOException {
        Random random = new Random(5);
        List<String> products = new ArrayList<>();
        for (int i = 0; i < PRODUCTS + ASIDE; i++) {
            String brand = i % 5 == 0 ? "" : i % 5 == 1 ? "Acme " : i % 5 == 2 ? "ACME" : "Brand" + random.nextInt(4);
            products.add("B" + i + "\t" + brand + "\t" + words(random, 3 + random.nextInt(10)));
        }
        List<String> queries = new ArrayList<>();
        for (int i = 0; i < QUERIES - 2; i++) {
            queries.add(words(random, 1 + random.nextInt(4)) + "\t" + (i % 4 == 0 ? "" : i % 4 == 1 ? "acme" : "Brand1"));
        }
        queries.add("nothing has this\tNobody");
        queries.add("w1 w2 w3 w4 w5 w6 w7 w8 w9 w10 w11 w1 w1\t");
        Files.write(dir.resolve("products.tsv"), products);
        Files.write(dir.resolve("queries.tsv"), queries);
        ByteBuffer vectors = ByteBuffer.allocate((products.size() + queries.size()) * 8 * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < products.size() + queries.size(); i++) {
            float[] v = new float[8];
            double squares = 0;
            for (int d = 0; d < 8; d++) {
                v[d] = (float) random.nextGaussian();
                squares += v[d] * v[d];
            }
            for (float x : v) {
                vectors.putFloat((float) (x / Math.sqrt(squares)));
            }
        }
        Files.write(dir.resolve("vectors.f32"), vectors.array());
    }

    private static String words(Random random, int n) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < n; i++) {
            text.append(i == 0 ? "" : " ").append("w").append(1 + random.nextInt(30));
        }
        return text.toString();
    }

    @Test
    void filesAreReadAsTheRulesSay() throws IOException {
        writeFiles(dir);
        EsciData data = EsciData.load(dir, new TextAnalysis());
        assertEquals(PRODUCTS + ASIDE, data.products());
        assertEquals(QUERIES, data.queries());
        ShopProduct none = data.product(0, 77, 500);
        assertEquals(new ShopProduct(77, none.text(), none.vector(), 500, ShopProduct.NO_BRAND), none);
        ShopProduct one = data.product(1, 1, 1);
        assertTrue(one.text().endsWith(" Acme"), "title, then brand: " + one.text());
        assertEquals(one.category(), data.product(2, 2, 1).category(), "Acme and ACME are one brand");
        assertEquals(data.product(1, 1, 1).category(), data.queryBrand(1));
        assertEquals(ShopProduct.NO_BRAND, data.queryBrand(0));
        ByteBuffer file = ByteBuffer.wrap(Files.readAllBytes(dir.resolve("vectors.f32"))).order(ByteOrder.LITTLE_ENDIAN);
        for (int d = 0; d < 8; d++) { // products first, then queries
            assertEquals(file.getFloat((7 * 8 + d) * 4), data.product(7, 1, 1).vector()[d]);
            assertEquals(file.getFloat(((PRODUCTS + ASIDE + 3) * 8 + d) * 4), data.queryVector(3)[d]);
        }
    }

    @Test
    void everyAnswerEqualsAFreshSearchAndEveryScoreIsExact() throws IOException {
        writeFiles(dir);
        EsciData data = EsciData.load(dir, new TextAnalysis());
        EsciReplay.Settings settings = new EsciReplay.Settings(PRODUCTS, PRODUCTS, 4_000, 400, 100, 25, 402);
        EsciReplay.Result r = EsciReplay.run(data, settings, new ByteBuffersDirectory());
        assertEquals(List.of(), r.differences());
        assertEquals(4_000, r.reads());
        assertEquals(r.reads(), r.hits() + r.misses());
        assertEquals(400, r.changes());
        assertEquals(5, r.epochs(), "one at the start, one after every 100 changes");
        assertTrue(r.hits() > 1_000 && r.deleted() > 100 && r.evicted() > 30 && r.outdated() > 20, r.toString());
        assertTrue(r.scoresChecked() > 100_000, r.toString());
        assertTrue(r.mostWordsScored() > 4 && r.mostWordsScored() <= 11, "words of one query found in one product: " + r);
        assertEquals(r.withoutTimes(), EsciReplay.run(data, settings, new ByteBuffersDirectory()).withoutTimes(), "same seed");
    }

    /** The facts are counted here in another way: product by product, without the index. */
    @Test
    void factsAreCountedCorrectly() throws IOException {
        writeFiles(dir);
        TextAnalysis analysis = new TextAnalysis();
        EsciData data = EsciData.load(dir, analysis);
        EsciReplay.Settings settings = new EsciReplay.Settings(PRODUCTS, PRODUCTS, 1, 0, 100, 25, 402);
        EsciReplay.Facts facts = EsciReplay.facts(data, settings, new ByteBuffersDirectory());
        EsciReplay.Start start = EsciReplay.start(data, settings);
        List<Product> products = start.products().stream().map(p -> p.analyzed(analysis)).toList();
        assertEquals(PRODUCTS, products.stream().map(Product::id).distinct().count());
        int matching = 0;
        int matchingAndPassing = 0;
        int filtered = 0;
        int shortText = 0;
        int shortVector = 0;
        int brandFilters = 0;
        for (Query q : start.queries()) {
            long match = products.stream().filter(p -> q.terms().stream().anyMatch(p.termCounts()::containsKey)).count();
            long pass = products.stream().filter(q.filter()::passes).count();
            long both = products.stream().filter(q.filter()::passes)
                    .filter(p -> q.terms().stream().anyMatch(p.termCounts()::containsKey)).count();
            matching += match > 0 ? 1 : 0;
            matchingAndPassing += both > 0 ? 1 : 0;
            if (!q.filter().equals(Filter.ANY)) {
                filtered++;
                shortText += both < 100 ? 1 : 0;
                shortVector += pass < 100 ? 1 : 0;
                assertTrue(pass > 0 || q.filter().category() == Filter.ANY_CATEGORY || q.filter().minPriceCents() > 0);
            }
            assertTrue(q.filter().category() != ShopProduct.NO_BRAND);
            brandFilters += q.filter().category() != Filter.ANY_CATEGORY ? 1 : 0;
        }
        assertTrue(brandFilters > 5 && filtered > brandFilters);
        assertEquals(new EsciReplay.Facts(PRODUCTS, 60, QUERIES, matching, matchingAndPassing, filtered, shortText, shortVector,
                11, "w1 w2 w3 w4 w5 w6 w7 w8 w9 w10 w11 w1 w1"), facts);
    }

    @Test
    void anInexactSumIsNoticed() {
        EsciReplay.requireExact(new float[] {1.5f, 0.1f, 7.25f}, "ok");
        EsciReplay.requireExact(new float[] {0f, 0x1p-52f, 0.5f}, "just fits");
        EsciReplay.requireExact(new float[0], "no word");
        for (float[] words : new float[][] {{1f, 0x1p-53f, 0x1p-53f}, {0x1p-53f, 0x1p-53f, 1f}}) {
            assertThrows(IllegalStateException.class, () -> EsciReplay.requireExact(words, "exact in one order only"));
        }
        assertThrows(IllegalStateException.class, () -> EsciReplay.requireExact(new float[] {1e30f, 1f}, "lost digits"));
    }

    @Test
    void aProductWithAnotherScoreIsNoticed() {
        TextAnalysis analysis = new TextAnalysis();
        Query query = new Query("q", Set.of("w1"), new float[] {1, 0}, Filter.ANY);
        try (LuceneCatalog catalog = new LuceneCatalog(new ByteBuffersDirectory(), analysis)) {
            catalog.upsert(1, new ShopProduct(1, "w1 w2", new float[] {1, 0}, 1, 0));
            catalog.startEpoch();
            EsciReplay.CheckedScoring checked = new EsciReplay.CheckedScoring(catalog);
            Product same = new ShopProduct(1, "w1 w2", new float[] {1, 0}, 1, 0).analyzed(analysis);
            Product longer = new Product(1, Map.of("w1", 1, "w2", 9), new float[] {1, 0}, 1, 0);
            double score = catalog.search(query, hybridcache.core.ListKind.TEXT, 5).getFirst().score();
            checked.requireSame(ListKind.TEXT, query, same, score);
            assertThrows(IllegalStateException.class, () -> checked.requireSame(ListKind.TEXT, query, longer, score));
        }
    }
}
