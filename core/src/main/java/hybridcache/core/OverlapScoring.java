package hybridcache.core;

import java.util.OptionalDouble;

/**
 * Simple stand-in scoring for tests and the simulator, until Lucene arrives in M3.
 * Text: number of shared terms (no match if zero). Vector: dot product (every product matches).
 */
public final class OverlapScoring implements Scoring {

    @Override
    public OptionalDouble score(ListKind kind, Query query, Product product) {
        return switch (kind) {
            case TEXT -> {
                long shared = query.terms().stream().filter(product.terms()::contains).count();
                yield shared == 0 ? OptionalDouble.empty() : OptionalDouble.of(shared);
            }
            case VECTOR -> OptionalDouble.of(dot(query.vector(), product.vector()));
        };
    }

    private static double dot(float[] a, float[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("vector length " + a.length + " != " + b.length);
        }
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += (double) a[i] * b[i];
        }
        return sum;
    }
}
