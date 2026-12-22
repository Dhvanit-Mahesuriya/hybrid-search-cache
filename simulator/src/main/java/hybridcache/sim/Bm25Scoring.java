package hybridcache.sim;

import hybridcache.core.ListKind;
import hybridcache.core.Product;
import hybridcache.core.Query;
import hybridcache.core.Scoring;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * TEXT: BM25 with statistics frozen from the starting catalogue (one epoch, D9 clarification 2).
 * VECTOR: cosine similarity; vectors are unit length, so it is the dot product.
 * A product matches TEXT only if it shares at least one term with the query.
 */
final class Bm25Scoring implements Scoring {
    static final double K1 = 1.2;
    static final double B = 0.75;

    private final long documentCount;
    private final double averageLength;
    private final Map<String, Integer> documentFrequency = new HashMap<>();
    private final Map<String, Double> idfCache = new HashMap<>(); // same values as idf(), computed once per term

    Bm25Scoring(Collection<Product> startingCatalogue) {
        long totalLength = 0;
        for (Product p : startingCatalogue) {
            totalLength += p.length();
            for (String term : p.terms()) {
                documentFrequency.merge(term, 1, Integer::sum);
            }
        }
        documentCount = startingCatalogue.size();
        averageLength = documentCount == 0 ? 1 : (double) totalLength / documentCount;
    }

    /** ln(1 + (N - df + 0.5) / (df + 0.5)); a term unseen at the start has df = 0. */
    double idf(String term) {
        int df = documentFrequency.getOrDefault(term, 0);
        return Math.log(1 + (documentCount - df + 0.5) / (df + 0.5));
    }

    @Override
    public OptionalDouble score(ListKind kind, Query query, Product product) {
        return kind == ListKind.TEXT ? bm25(query, product) : OptionalDouble.of(dot(query.vector(), product.vector()));
    }

    private OptionalDouble bm25(Query query, Product product) {
        String[] terms = sortedTerms(query);
        double score = textScore(terms, idfs(terms), product.termCounts(), product.length());
        return Double.isNaN(score) ? OptionalDouble.empty() : OptionalDouble.of(score);
    }

    /**
     * Query terms in sorted order. Query keeps its terms in a Set whose iteration order changes between JVM runs,
     * and floating-point addition depends on order. Sorting makes every rerun of a seed give identical scores.
     */
    static String[] sortedTerms(Query query) {
        String[] terms = query.terms().toArray(String[]::new);
        Arrays.sort(terms);
        return terms;
    }

    double[] idfs(String[] terms) {
        double[] out = new double[terms.length];
        for (int i = 0; i < terms.length; i++) {
            out[i] = idfCache.computeIfAbsent(terms[i], this::idf);
        }
        return out;
    }

    /**
     * BM25 of one product; NaN if it shares no term with the query. The only BM25 arithmetic in the simulator:
     * the scoring interface and SimBackend's text search both call it, so their scores are identical.
     */
    double textScore(String[] sortedTerms, double[] idfs, Map<String, Integer> termCounts, int length) {
        double lengthNorm = K1 * (1 - B + B * length / averageLength);
        double sum = 0;
        boolean matched = false;
        for (int i = 0; i < sortedTerms.length; i++) {
            Integer tf = termCounts.get(sortedTerms[i]);
            if (tf != null) {
                matched = true;
                sum += idfs[i] * tf * (K1 + 1) / (tf + lengthNorm);
            }
        }
        return matched ? sum : Double.NaN;
    }

    static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += (double) a[i] * b[i];
        }
        return sum;
    }
}
