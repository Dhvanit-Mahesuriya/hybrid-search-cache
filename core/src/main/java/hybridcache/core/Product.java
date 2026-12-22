package hybridcache.core;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A catalogue item. {@code termCounts} maps each term to how often it occurs in the product text
 * (BM25 needs term frequency and length). The vector is not copied; callers must not change it later.
 */
public record Product(long id, Map<String, Integer> termCounts, float[] vector, long priceCents, int category) {
    public Product {
        termCounts = Map.copyOf(termCounts);
        for (int count : termCounts.values()) {
            if (count < 1) {
                throw new IllegalArgumentException("term count must be >= 1: " + termCounts);
            }
        }
    }

    /** A product whose terms each occur once. */
    public Product(long id, Set<String> terms, float[] vector, long priceCents, int category) {
        this(id, terms.stream().collect(Collectors.toMap(Function.identity(), t -> 1)), vector, priceCents, category);
    }

    public Set<String> terms() {
        return termCounts.keySet();
    }

    /** Number of tokens in the product text. */
    public int length() {
        int sum = 0;
        for (int count : termCounts.values()) {
            sum += count;
        }
        return sum;
    }
}
