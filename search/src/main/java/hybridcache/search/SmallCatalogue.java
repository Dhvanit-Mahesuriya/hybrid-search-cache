package hybridcache.search;

import hybridcache.core.Filter;
import hybridcache.core.Query;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * A hand-written catalogue, so tests and the demo need no download. Products, prices and vectors are invented.
 * The four numbers of a vector mean: kitchen, clothing, outdoor, electronics.
 */
public final class SmallCatalogue {
    private SmallCatalogue() {
    }

    public static List<ShopProduct> load() {
        return load(new TreeMap<>());
    }

    private static List<ShopProduct> load(Map<String, Integer> brands) {
        List<ShopProduct> products = new ArrayList<>();
        for (String[] f : rows("small-catalogue.tsv")) {
            String brand = f[2].strip().toLowerCase(Locale.ROOT);
            int category = brand.isEmpty() ? ShopProduct.NO_BRAND : brands.computeIfAbsent(brand, b -> brands.size() + 1);
            products.add(new ShopProduct(Long.parseLong(f[0]), (f[1] + " " + f[2]).strip(), unit(f[4].split(" ")),
                    Long.parseLong(f[3]), category));
        }
        return products;
    }

    /** 40 hand-written queries: 20 without a filter, 10 with a brand, 10 with a price range. */
    public static List<Query> queries(TextAnalysis analysis) {
        Map<String, Integer> brands = new TreeMap<>();
        load(brands);
        List<Query> queries = new ArrayList<>();
        for (String[] f : rows("small-queries.tsv")) {
            int category = f[1].isEmpty() ? Filter.ANY_CATEGORY : brands.get(f[1].toLowerCase(Locale.ROOT));
            Filter filter = new Filter(category, f[2].isEmpty() ? Filter.ANY.minPriceCents() : Long.parseLong(f[2]),
                    f[3].isEmpty() ? Filter.ANY.maxPriceCents() : Long.parseLong(f[3]));
            queries.add(new Query(f[0] + " " + filter, analysis.queryTerms(f[0]), unit(f[4].split(" ")), filter));
        }
        return queries;
    }

    /** The texts of the hand-written queries with their vectors, each text once (the first one), for the demo server. */
    public static Map<String, float[]> queryTexts() {
        Map<String, float[]> out = new LinkedHashMap<>();
        for (String[] f : rows("small-queries.tsv")) {
            out.putIfAbsent(f[0], unit(f[4].split(" ")));
        }
        return out;
    }

    /** Brand names, in lower case, with the numbers that {@link #load} gives them. */
    public static Map<String, Integer> brands() {
        Map<String, Integer> brands = new TreeMap<>();
        load(brands);
        return brands;
    }

    private static List<String[]> rows(String file) {
        try (var in = SmallCatalogue.class.getResourceAsStream(file);
                var lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return lines.lines().skip(1).map(line -> line.split("\t", -1)).toList(); // the first line names the columns
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static float[] unit(String[] numbers) {
        float[] vector = new float[numbers.length];
        double squares = 0;
        for (int i = 0; i < vector.length; i++) {
            vector[i] = Float.parseFloat(numbers[i]);
            squares += vector[i] * vector[i];
        }
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= (float) Math.sqrt(squares);
        }
        return vector;
    }
}
