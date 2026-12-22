package hybridcache.sim;

/**
 * Latency histogram in nanoseconds with 32 sub-buckets per power of two (relative bucket width at most 1/32).
 * Percentiles report the bucket's upper edge, so a reported latency is never lower than the true one.
 */
final class LatencyHistogram {
    private static final int SUB_BITS = 5;
    private static final int SUB = 1 << SUB_BITS;
    private final long[] counts = new long[64 * SUB];
    private long total = 0;
    private long sumNanos = 0;

    void record(long nanos) {
        long v = Math.max(0, nanos);
        counts[index(v)]++;
        total++;
        sumNanos += v;
    }

    static int index(long v) {
        if (v < SUB) {
            return (int) v;
        }
        int exponent = 63 - Long.numberOfLeadingZeros(v); // >= SUB_BITS
        int sub = (int) ((v >>> (exponent - SUB_BITS)) & (SUB - 1));
        return (exponent - SUB_BITS + 1) * SUB + sub;
    }

    /** Largest value that falls in bucket {@code index}. */
    static long upperEdge(int index) {
        if (index < SUB) {
            return index;
        }
        int exponent = index / SUB + SUB_BITS - 1;
        int sub = index % SUB;
        long low = ((long) (SUB + sub)) << (exponent - SUB_BITS);
        long width = 1L << (exponent - SUB_BITS);
        return low + width - 1;
    }

    /** The upper edge of the bucket holding the q-th quantile (0 < q <= 1); 0 when empty. */
    long percentile(double q) {
        if (total == 0) {
            return 0;
        }
        long rank = (long) Math.ceil(q * total);
        long seen = 0;
        for (int i = 0; i < counts.length; i++) {
            seen += counts[i];
            if (seen >= rank) {
                return upperEdge(i);
            }
        }
        return upperEdge(counts.length - 1);
    }

    long count() {
        return total;
    }

    long sumNanos() {
        return sumNanos;
    }
}
