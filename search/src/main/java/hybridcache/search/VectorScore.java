package hybridcache.search;

import org.apache.lucene.index.VectorSimilarityFunction;

/** The one place that compares two vectors. Search and cache both call it, so equal vectors give equal scores. */
final class VectorScore {
    private VectorScore() {
    }

    /** (1 + dot product) / 2, as Lucene computes it for vectors of length 1. */
    static float of(float[] query, float[] product) {
        return VectorSimilarityFunction.DOT_PRODUCT.compare(query, product);
    }
}
