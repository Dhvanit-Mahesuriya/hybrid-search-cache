package hybridcache.pipeline;

import hybridcache.core.Filter;
import hybridcache.core.Query;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;

/** Random queries over the words of {@link Products}, some with a filter on the category. */
final class Queries {
    private static final String[] WORDS = {"red", "blue", "green", "shoe", "boot", "mug", "lamp", "desk", "cup", "sock", "hat", "bag"};

    private Queries() {
    }

    static List<Query> random(int count, SplittableRandom random) {
        List<Query> queries = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Set<String> terms = new HashSet<>();
            for (int w = 1 + random.nextInt(3); w > 0; w--) {
                terms.add(WORDS[random.nextInt(WORDS.length)]);
            }
            float[] v = Products.random(0, random).vector();
            Filter filter = random.nextInt(3) == 0 ? new Filter(random.nextInt(4), 0, 1_000_000) : Filter.ANY;
            queries.add(new Query(terms + " " + Arrays.toString(v) + " " + filter, terms, v, filter));
        }
        return queries;
    }
}
