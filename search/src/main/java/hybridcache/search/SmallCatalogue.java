package hybridcache.search;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
        List<ShopProduct> products = new ArrayList<>();
        Map<String, Integer> brands = new TreeMap<>();
        try (var in = SmallCatalogue.class.getResourceAsStream("small-catalogue.tsv");
                var lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            lines.readLine(); // column names
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                String[] f = line.split("\t", -1);
                String brand = f[2].strip().toLowerCase(Locale.ROOT);
                int category = brand.isEmpty() ? ShopProduct.NO_BRAND : brands.computeIfAbsent(brand, b -> brands.size() + 1);
                products.add(new ShopProduct(Long.parseLong(f[0]), (f[1] + " " + f[2]).strip(), unit(f[4].split(" ")),
                        Long.parseLong(f[3]), category));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return products;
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
