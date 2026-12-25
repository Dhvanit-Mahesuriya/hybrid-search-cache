package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hybridcache.core.Filter;
import hybridcache.core.Query;
import hybridcache.search.SmallCatalogue;
import java.math.BigInteger;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** /api/search, /api/explain, /api/suggest and /api/brands on the small catalogue. */
class SearchEndpointsTest {
    private static Running running;
    private static Http http;

    @BeforeAll
    static void start() {
        running = Running.start();
        http = running.http;
    }

    @AfterAll
    static void stop() {
        running.close();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static Map<String, Object> ok(Http.Answer a) {
        assertEquals(200, a.status(), a.body());
        return JsonReader.object(a.body());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> m, String key) {
        return (List<Map<String, Object>>) m.get(key);
    }

    private static List<Long> ids(List<Map<String, Object>> list) {
        return list.stream().map(p -> (Long) p.get("id")).toList();
    }

    @Test
    void aSecondSearchComesFromTheCache() {
        String target = "/api/search?q=" + enc("water bottle stainless steel") + "&minPrice=0.07"; // a filter no other test uses
        Map<String, Object> first = ok(http.get(target));
        Map<String, Object> second = ok(http.get(target));
        assertEquals(false, first.get("fromCache"));
        assertEquals(true, second.get("fromCache"));
        assertEquals(ids(list(first, "results")), ids(list(second, "results")));
        assertFalse(list(first, "results").isEmpty());
        Map<String, Object> top = list(first, "results").getFirst();
        assertEquals(1L, top.get("rank"));
        assertNotNull(top.get("title"));
        assertTrue(top.get("priceCents") instanceof Long);
    }

    /** Every query of the small catalogue, without a filter, with each brand and with a price band. */
    private static List<String[]> requests() {
        List<String[]> out = new ArrayList<>();
        for (String q : running.shop.queryTexts()) {
            out.add(new String[] {q, "", "", ""});
            out.add(new String[] {q, "", "10", "30.50"});
            for (String brand : SmallCatalogue.brands().keySet()) {
                out.add(new String[] {q, brand, "", ""});
            }
        }
        return out;
    }

    @Test
    void everyAnswerEqualsAFreshSearch() {
        int compared = 0;
        for (int round = 0; round < 2; round++) { // the second round is answered from the cache
            for (String[] r : requests()) {
                Map<String, Object> a = ok(http.get("/api/search?q=" + enc(r[0]) + "&brand=" + enc(r[1]) + "&minPrice=" + r[2]
                        + "&maxPrice=" + r[3]));
                long min = r[2].isEmpty() ? Filter.ANY.minPriceCents() : Math.round(Double.parseDouble(r[2]) * 100);
                long max = r[3].isEmpty() ? Filter.ANY.maxPriceCents() : Math.round(Double.parseDouble(r[3]) * 100);
                int brand = r[1].isEmpty() ? Filter.ANY_CATEGORY : SmallCatalogue.brands().get(r[1]);
                Query query = running.shop.query(r[0], new Filter(brand, min, max));
                assertEquals(running.pipeline.compare(query).fresh(), ids(list(a, "results")), String.join("|", r));
                for (Map<String, Object> p : list(a, "results")) {
                    long price = (Long) p.get("priceCents");
                    assertTrue(price >= min && price <= max, p + " outside " + min + ".." + max);
                    if (!r[1].isEmpty()) {
                        assertEquals(r[1], p.get("brand"));
                    }
                }
                compared++;
            }
        }
        assertTrue(compared > 400, "compared " + compared);
    }

    @Test
    void explainShowsBothListsAndTheirFusion() {
        for (String q : running.shop.queryTexts()) {
            Map<String, Object> e = ok(http.get("/api/explain?q=" + enc(q)));
            assertEquals(true, e.get("same"), q);
            assertEquals(e.get("cached"), e.get("fresh"));
            assertEquals(60L, e.get("rrfConstant"));
            List<Map<String, Object>> text = list(e, "text");
            List<Map<String, Object>> vector = list(e, "vector");
            List<Map<String, Object>> fused = list(e, "fused");
            assertEquals(e.get("fresh"), ids(fused));
            assertEquals(independentFusion(ids(text), ids(vector), 60, 10), ids(fused), q);
            for (Map<String, Object> p : fused) {
                assertEquals(rankIn(text, (Long) p.get("id")), p.get("textRank"), q);
                assertEquals(rankIn(vector, (Long) p.get("id")), p.get("vectorRank"), q);
                List<String> terms = new ArrayList<>();
                for (String side : new String[] {"textRank", "vectorRank"}) {
                    if (p.get(side) != null) {
                        terms.add("1/(60+" + p.get(side) + ")");
                    }
                }
                assertEquals(String.join(" + ", terms), p.get("arithmetic"));
            }
            for (int i = 1; i < text.size(); i++) { // score descending, then ID ascending
                double a = (Double) text.get(i - 1).get("score");
                double b = (Double) text.get(i).get("score");
                assertTrue(a > b || (a == b && (Long) text.get(i - 1).get("id") < (Long) text.get(i).get("id")), q);
            }
        }
    }

    private static Long rankIn(List<Map<String, Object>> list, long id) {
        for (Map<String, Object> p : list) {
            if ((Long) p.get("id") == id) {
                return (Long) p.get("rank");
            }
        }
        return null;
    }

    /** RRF with exact fractions in BigInteger, written here again and not taken from {@code Rrf}. */
    private static List<Long> independentFusion(List<Long> text, List<Long> vector, int k, int topK) {
        Map<Long, BigInteger[]> sums = new HashMap<>(); // numerator, denominator
        for (List<Long> list : List.of(text, vector)) {
            for (int i = 0; i < list.size(); i++) {
                BigInteger d = BigInteger.valueOf(k + i + 1);
                BigInteger[] s = sums.getOrDefault(list.get(i), new BigInteger[] {BigInteger.ZERO, BigInteger.ONE});
                sums.put(list.get(i), new BigInteger[] {s[0].multiply(d).add(s[1]), s[1].multiply(d)});
            }
        }
        List<Long> ids = new ArrayList<>(sums.keySet());
        ids.sort((x, y) -> {
            BigInteger[] a = sums.get(x);
            BigInteger[] b = sums.get(y);
            int c = b[0].multiply(a[1]).compareTo(a[0].multiply(b[1]));
            return c != 0 ? c : Long.compare(x, y);
        });
        return ids.subList(0, Math.min(topK, ids.size()));
    }

    @Test
    void explainDoesNotCountItsOwnListsAsHitsOrMisses() {
        long before = running.pipeline.cacheStats().hits() + running.pipeline.cacheStats().misses();
        ok(http.get("/api/explain?q=" + enc("mug")));
        long after = running.pipeline.cacheStats().hits() + running.pipeline.cacheStats().misses();
        assertEquals(before + 1, after); // one read of the cache, not three searches
    }

    @Test
    void filtersAreEchoed() {
        Map<String, Object> a = ok(http.get("/api/search?q=mug&brand=" + enc(" HEARTHLINE ") + "&minPrice=1.5&maxPrice=20"));
        assertEquals("hearthline", a.get("brand"));
        assertEquals(150L, a.get("minPriceCents"));
        assertEquals(2000L, a.get("maxPriceCents"));
        Map<String, Object> none = ok(http.get("/api/search?q=mug"));
        assertNull(none.get("brand"));
        assertNull(none.get("minPriceCents"));
    }

    private static void refused(String target, String message) {
        Http.Answer a = http.get(target);
        assertEquals(400, a.status(), target + " " + a.body());
        String error = (String) JsonReader.object(a.body()).get("error");
        assertTrue(error.contains(message), error);
    }

    @Test
    void badSearchesAreRefusedWithAClearMessage() {
        for (String path : new String[] {"/api/search", "/api/explain"}) {
            refused(path, "the parameter q is missing");
            refused(path + "?q=" + enc("flying car"), "\"flying car\" is not one of the");
            refused(path + "?q=" + enc("flying car"), "M5 has no embedding model");
            refused(path + "?q=mug&brand=nobody", "unknown brand: nobody");
            refused(path + "?q=mug&minPrice=abc", "minPrice must be a price in dollars");
            refused(path + "?q=mug&minPrice=-1", "minPrice must be a price in dollars");
            refused(path + "?q=mug&maxPrice=1.234", "maxPrice must be a price in dollars");
            refused(path + "?q=mug&maxPrice=1e3", "maxPrice must be a price in dollars");
            refused(path + "?q=mug&minPrice=20&maxPrice=10", "minPrice must not be above maxPrice");
            refused(path + "?q=mug&maxPrice=9999999999", "maxPrice must be a price in dollars");
        }
        assertEquals(0L, JsonReader.object(http.get("/api/metrics").body()).get("serverErrors"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void suggestionsStartWithThePrefixFirst() {
        List<String> q = (List<String>) ok(http.get("/api/suggest?prefix=MUG")).get("queries");
        assertEquals("mug", q.getFirst());
        assertTrue(q.size() <= Shop.MAX_SUGGESTIONS);
        List<String> contains = (List<String>) ok(http.get("/api/suggest?prefix=" + enc("mug"))).get("queries");
        assertTrue(contains.contains("coffee mug"), contains.toString());
        assertTrue(((List<String>) ok(http.get("/api/suggest?prefix=")).get("queries")).isEmpty());
        List<String> many = (List<String>) ok(http.get("/api/suggest?prefix=e")).get("queries");
        assertTrue(many.size() <= Shop.MAX_SUGGESTIONS);
        refused("/api/suggest", "the parameter prefix is missing");
    }

    @Test
    @SuppressWarnings("unchecked")
    void brandsStartWithThePrefix() {
        List<String> b = (List<String>) ok(http.get("/api/brands?prefix=H")).get("brands");
        assertFalse(b.isEmpty());
        b.forEach(name -> assertTrue(name.startsWith("h"), name));
        List<String> all = (List<String>) ok(http.get("/api/brands?prefix=")).get("brands");
        assertEquals(Math.min(Shop.MAX_SUGGESTIONS, SmallCatalogue.brands().size()), all.size());
        refused("/api/brands", "the parameter prefix is missing");
    }
}
