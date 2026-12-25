package hybridcache.server;

import hybridcache.core.Filter;
import hybridcache.core.Query;
import hybridcache.search.EsciData;
import hybridcache.search.ShopProduct;
import hybridcache.search.SmallCatalogue;
import hybridcache.search.TextAnalysis;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * What the server knows besides the engine: the queries that can be searched (each with its vector, since M5 runs no
 * embedding model), the brand names, the products of the first load, and the products set aside that may be added.
 */
public final class Shop {
    static final int MAX_SUGGESTIONS = 10;

    /** The real catalogue: rows 0 to 99,999 are loaded, the rows after them are set aside (as in M3, D16). */
    public static final int REAL_PRODUCTS = 100_000;
    /** The seed of the simulated prices, the one of the replay of M3, so every start gives the same prices. */
    static final long PRICE_SEED = 402;

    private final TextAnalysis analysis = new TextAnalysis();
    private final Supplier<List<ShopProduct>> firstLoad;
    private final Map<Long, ShopProduct> setAside;
    private final Map<String, float[]> queries;
    private final List<String> queryTexts;
    private final TreeMap<String, Integer> brands;
    private final Map<Integer, String> brandNames = new HashMap<>();
    private final int dimensions;

    /**
     * {@code firstLoad} makes the products of the first load only when they are needed: 100,000 vectors are about 154 MB,
     * and a later start does not need them. {@code brands}: lower-case names with the numbers the products use as their
     * category.
     */
    public Shop(Supplier<List<ShopProduct>> firstLoad, int dimensions, List<ShopProduct> setAside, Map<String, float[]> queries,
                Map<String, Integer> brands) {
        this.firstLoad = firstLoad;
        this.setAside = new LinkedHashMap<>();
        setAside.forEach(p -> this.setAside.put(p.id(), p));
        this.queries = new LinkedHashMap<>(queries);
        this.queryTexts = List.copyOf(queries.keySet());
        this.brands = new TreeMap<>(brands);
        brands.forEach((name, number) -> brandNames.put(number, name));
        this.dimensions = dimensions;
    }

    /** The hand-written catalogue: the last 4 products are set aside. For tests, and a demo without the real data. */
    public static Shop small() {
        List<ShopProduct> all = SmallCatalogue.load();
        return new Shop(() -> all.subList(0, all.size() - 4), all.getFirst().vector().length, all.subList(all.size() - 4, all.size()),
                SmallCatalogue.queryTexts(), SmallCatalogue.brands());
    }

    /**
     * The real ESCI products and queries of M3, from the files of search/prepare_esci.py. Product IDs are row + 1. Prices
     * and changes are simulated (D16).
     */
    public static Shop esci(Path dir) throws IOException {
        EsciData data = EsciData.load(dir, new TextAnalysis());
        if (data.products() <= REAL_PRODUCTS) {
            throw new IOException(dir + " has " + data.products() + " products; the demo needs more than " + REAL_PRODUCTS);
        }
        long[] prices = new long[data.products()];
        SplittableRandom random = new SplittableRandom(PRICE_SEED);
        for (int row = 0; row < prices.length; row++) {
            prices[row] = EsciData.simulatedPrice(random);
        }
        List<ShopProduct> setAside = new ArrayList<>();
        for (int row = REAL_PRODUCTS; row < data.products(); row++) {
            setAside.add(data.product(row, row + 1, prices[row]));
        }
        Map<String, float[]> queries = new LinkedHashMap<>();
        for (int q = 0; q < data.queries(); q++) {
            queries.putIfAbsent(data.queryText(q), data.queryVector(q));
        }
        Supplier<List<ShopProduct>> first = () -> {
            List<ShopProduct> out = new ArrayList<>(REAL_PRODUCTS);
            for (int row = 0; row < REAL_PRODUCTS; row++) {
                out.add(data.product(row, row + 1, prices[row]));
            }
            return out;
        };
        return new Shop(first, setAside.getFirst().vector().length, setAside, queries, data.brands());
    }

    /** The products of the first load, made now. */
    public List<ShopProduct> firstLoad() {
        return firstLoad.get();
    }

    public int dimensions() {
        return dimensions;
    }

    public int queryCount() {
        return queries.size();
    }

    List<String> queryTexts() {
        return queryTexts;
    }

    ShopProduct setAside(long id) {
        return setAside.get(id);
    }

    List<ShopProduct> setAsideProducts() {
        return List.copyOf(setAside.values());
    }

    /** The query for a text that is one of the known queries, or null. The key includes the filter (D9). */
    Query query(String text, Filter filter) {
        float[] vector = queries.get(text);
        return vector == null ? null : new Query(text + " " + filter, analysis.queryTerms(text), vector, filter);
    }

    /** Queries that start with the prefix, then queries that contain it; at most 10, case ignored. */
    List<String> suggest(String prefix) {
        String p = prefix.strip().toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (p.isEmpty()) {
            return out;
        }
        for (String q : queryTexts) {
            if (q.toLowerCase(Locale.ROOT).startsWith(p) && out.size() < MAX_SUGGESTIONS) {
                out.add(q);
            }
        }
        for (String q : queryTexts) {
            if (out.size() >= MAX_SUGGESTIONS) {
                break;
            }
            if (!q.toLowerCase(Locale.ROOT).startsWith(p) && q.toLowerCase(Locale.ROOT).contains(p)) {
                out.add(q);
            }
        }
        return out;
    }

    /** Brand names that start with the prefix, at most 10, in order. */
    List<String> brands(String prefix) {
        String p = prefix.strip().toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String name : brands.tailMap(p).keySet()) {
            if (!name.startsWith(p) || out.size() >= MAX_SUGGESTIONS) {
                break;
            }
            out.add(name);
        }
        return Collections.unmodifiableList(out);
    }

    /** The number of a brand name, or null. Case and outer spaces are ignored, as when the products were read. */
    Integer brand(String name) {
        return brands.get(name.strip().toLowerCase(Locale.ROOT));
    }

    /** The name of a brand number, or null for a product without a brand. */
    String brandName(int number) {
        return brandNames.get(number);
    }
}
