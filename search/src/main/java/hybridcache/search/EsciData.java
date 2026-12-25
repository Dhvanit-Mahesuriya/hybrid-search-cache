package hybridcache.search;

import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The files of search/prepare_esci.py: real products and queries, and their vectors. Products are numbered by their row.
 * The vectors stay on disk and are mapped into memory, so they need no heap.
 */
public final class EsciData {
    private final TextAnalysis analysis;
    private final String[] texts;
    private final int[] brands;
    private final String[] queries;
    private final int[] queryBrands;
    private final java.nio.FloatBuffer vectors;
    private final Map<String, Integer> brandNumbers;
    private final int dimensions;

    private EsciData(TextAnalysis analysis, List<String> products, List<String> queries, FileChannel vectors) throws IOException {
        this.analysis = analysis;
        this.texts = new String[products.size()];
        this.brands = new int[products.size()];
        Map<String, Integer> numbers = new HashMap<>();
        for (int i = 0; i < texts.length; i++) {
            String[] f = products.get(i).split("\t", -1); // ESCI ID, brand, title
            texts[i] = (f[2] + " " + f[1]).strip();
            String brand = normalized(f[1]);
            brands[i] = brand.isEmpty() ? ShopProduct.NO_BRAND : numbers.computeIfAbsent(brand, b -> numbers.size() + 1);
        }
        this.brandNumbers = Map.copyOf(numbers);
        this.queries = new String[queries.size()];
        this.queryBrands = new int[queries.size()];
        for (int i = 0; i < queryBrands.length; i++) {
            String[] f = queries.get(i).split("\t", -1); // text, brand of its first judged product that has one
            this.queries[i] = f[0];
            queryBrands[i] = numbers.getOrDefault(normalized(f[1]), ShopProduct.NO_BRAND);
        }
        int rows = texts.length + queryBrands.length;
        if (vectors.size() % (4L * rows) != 0) {
            throw new IOException("the vectors do not fit to " + rows + " texts");
        }
        this.dimensions = (int) (vectors.size() / 4 / rows);
        this.vectors = vectors.map(FileChannel.MapMode.READ_ONLY, 0, vectors.size()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
    }

    public static EsciData load(Path dir, TextAnalysis analysis) throws IOException {
        try (FileChannel vectors = FileChannel.open(dir.resolve("vectors.f32"))) {
            return new EsciData(analysis, Files.readAllLines(dir.resolve("products.tsv")), Files.readAllLines(dir.resolve("queries.tsv")),
                    vectors);
        }
    }

    private static String normalized(String brand) {
        return brand.strip().toLowerCase(Locale.ROOT);
    }

    /** Brand names in lower case, with the numbers the products use as their category. */
    public Map<String, Integer> brands() {
        return brandNumbers;
    }

    /** A simulated price, as in the replay of M3 (D16): ESCI has no prices. */
    public static long simulatedPrice(java.util.SplittableRandom random) {
        return EsciReplay.price(random);
    }

    public int products() {
        return texts.length;
    }

    public int queries() {
        return queries.length;
    }

    /** The product of a row, under any ID and price: ESCI has no prices. */
    public ShopProduct product(int row, long id, long priceCents) {
        return new ShopProduct(id, texts[row], vector(row), priceCents, brands[row]);
    }

    int brand(int row) {
        return brands[row];
    }

    public String queryText(int query) {
        return queries[query];
    }

    Set<String> queryTerms(int query) {
        return analysis.queryTerms(queries[query]);
    }

    /** The brand that a filter of this query may use, or {@link ShopProduct#NO_BRAND}. */
    int queryBrand(int query) {
        return queryBrands[query];
    }

    public float[] queryVector(int query) {
        return vector(texts.length + query);
    }

    private float[] vector(int row) {
        float[] vector = new float[dimensions];
        vectors.get(row * dimensions, vector);
        return vector;
    }
}
