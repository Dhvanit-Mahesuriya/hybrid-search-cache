package hybridcache.sim;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * The simulated product and query content of D9 (clarifications 2, 4, 5, 6, 7). All of it is simulated.
 * 50 topic clusters, each with 40 topic terms and a unit centroid in 64 dimensions.
 * A token comes from the cluster's topic terms with probability 0.6, otherwise from a global Zipf over all terms.
 */
final class TextAndVectorModel {
    static final int CLUSTERS = 50;
    static final int TERMS_PER_TOPIC = 40;
    static final int VOCABULARY = CLUSTERS * TERMS_PER_TOPIC; // 2,000
    static final int DIM = 64;
    static final double TOPIC_TOKEN_PROBABILITY = 0.6;
    static final double VECTOR_NOISE_SIGMA = 0.2;
    static final double LENGTH_MEDIAN = 12;
    static final double LENGTH_LOG_SIGMA = 0.5;
    static final int MIN_LENGTH = 3;
    static final int MAX_LENGTH = 60;
    static final double PRICE_MEDIAN_CENTS = 2_000;
    static final double PRICE_LOG_SIGMA = 1.0;
    static final long MIN_PRICE = 100;
    static final long MAX_PRICE = 1_000_000;
    static final double PRICE_CHANGE_LOG_SIGMA = 0.15;

    private final float[][] centroids = new float[CLUSTERS][];
    private final int[] globalRankToTerm = new int[VOCABULARY];
    private final Zipf globalZipf = new Zipf(VOCABULARY, 1.0);
    private final Zipf topicZipf = new Zipf(TERMS_PER_TOPIC, 1.0);
    private final String[] termNames = new String[VOCABULARY];

    TextAndVectorModel(Random rnd) {
        for (int c = 0; c < CLUSTERS; c++) {
            centroids[c] = normalize(gaussian(rnd, 1.0));
        }
        for (int t = 0; t < VOCABULARY; t++) {
            globalRankToTerm[t] = t;
            termNames[t] = "w" + t;
        }
        for (int i = VOCABULARY - 1; i > 0; i--) { // random global ranks, so the most common words are spread over topics
            int j = rnd.nextInt(i + 1);
            int tmp = globalRankToTerm[i];
            globalRankToTerm[i] = globalRankToTerm[j];
            globalRankToTerm[j] = tmp;
        }
    }

    String token(Random rnd, int cluster) {
        int term = rnd.nextDouble() < TOPIC_TOKEN_PROBABILITY
                ? cluster * TERMS_PER_TOPIC + topicZipf.sample(rnd)
                : globalRankToTerm[globalZipf.sample(rnd)];
        return termNames[term];
    }

    /** Term counts of a product text: log-normal length, tokens drawn with replacement. */
    Map<String, Integer> productText(Random rnd, int cluster) {
        long length = Math.round(Math.exp(Math.log(LENGTH_MEDIAN) + LENGTH_LOG_SIGMA * rnd.nextGaussian()));
        int n = (int) Math.max(MIN_LENGTH, Math.min(MAX_LENGTH, length));
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < n; i++) {
            counts.merge(token(rnd, cluster), 1, Integer::sum);
        }
        return counts;
    }

    float[] vectorNear(Random rnd, int cluster) {
        float[] noise = gaussian(rnd, VECTOR_NOISE_SIGMA);
        float[] v = new float[DIM];
        for (int i = 0; i < DIM; i++) {
            v[i] = centroids[cluster][i] + noise[i];
        }
        return normalize(v);
    }

    long price(Random rnd) {
        return clipPrice(Math.round(Math.exp(Math.log(PRICE_MEDIAN_CENTS) + PRICE_LOG_SIGMA * rnd.nextGaussian())));
    }

    long changedPrice(Random rnd, long oldPrice) {
        return clipPrice(Math.round(oldPrice * Math.exp(PRICE_CHANGE_LOG_SIGMA * rnd.nextGaussian())));
    }

    private static long clipPrice(long cents) {
        return Math.max(MIN_PRICE, Math.min(MAX_PRICE, cents));
    }

    private static float[] gaussian(Random rnd, double sigma) {
        float[] v = new float[DIM];
        for (int i = 0; i < DIM; i++) {
            v[i] = (float) (sigma * rnd.nextGaussian());
        }
        return v;
    }

    private static float[] normalize(float[] v) {
        double norm = 0;
        for (float x : v) {
            norm += (double) x * x;
        }
        norm = Math.sqrt(norm);
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = (float) (v[i] / norm);
        }
        return out;
    }
}
