package hybridcache.core;

import java.util.Comparator;

/** A product and its score in one list. */
public record ScoredId(long productId, double score) {
    /** Higher score first, then lower product ID. Used for every list and for the floor. */
    public static final Comparator<ScoredId> RANK_ORDER = Comparator
            .comparingDouble(ScoredId::score).reversed()
            .thenComparingLong(ScoredId::productId);

    public ScoredId {
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("score must be finite: " + score);
        }
        // Double.compare orders -0.0 below 0.0, so a dot product of -2 * 0 would rank apart from an equal 0.
        score = score + 0.0;
    }
}
