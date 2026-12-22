package hybridcache.sim;

import java.util.Arrays;
import java.util.Random;

/** Samples ranks 0..n-1 with probability proportional to 1 / (rank + 1)^s. O(log n) per sample. */
final class Zipf {
    private final double[] cdf;

    Zipf(int n, double s) {
        cdf = new double[n];
        double sum = 0;
        for (int i = 0; i < n; i++) {
            sum += 1.0 / Math.pow(i + 1, s);
            cdf[i] = sum;
        }
        for (int i = 0; i < n; i++) {
            cdf[i] /= sum;
        }
        cdf[n - 1] = 1.0;
    }

    int sample(Random rnd) {
        int i = Arrays.binarySearch(cdf, rnd.nextDouble());
        return i >= 0 ? i : -i - 1;
    }
}
