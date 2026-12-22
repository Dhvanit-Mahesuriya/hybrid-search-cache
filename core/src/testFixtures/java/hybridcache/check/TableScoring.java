package hybridcache.check;

import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.Scoring;

import java.util.HashMap;
import java.util.Map;
import java.util.OptionalDouble;

/** Fixed scores per product, the same for every query. Lets a test spell out exact list orders. */
public final class TableScoring implements Scoring {
    private final Map<Long, Double> text = new HashMap<>();
    private final Map<Long, Double> vector = new HashMap<>();

    public TableScoring set(long productId, Double textScore, double vectorScore) {
        if (textScore == null) {
            text.remove(productId);
        } else {
            text.put(productId, textScore);
        }
        vector.put(productId, vectorScore);
        return this;
    }

    @Override
    public OptionalDouble score(ListKind kind, Query query, Product product) {
        Map<Long, Double> table = kind == ListKind.TEXT ? text : vector;
        Double score = table.get(product.id());
        return score == null ? OptionalDouble.empty() : OptionalDouble.of(score);
    }
}
