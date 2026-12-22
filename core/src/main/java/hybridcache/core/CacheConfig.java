package hybridcache.core;

/**
 * @param topK    results shown to the user (K)
 * @param depthL  entries of each list used in fusion (L), at least K
 * @param spareR  spare entries kept below L (R)
 * @param rrfK    the RRF constant, 60 in the brief
 */
public record CacheConfig(int topK, int depthL, int spareR, int rrfK, RefillPolicy refillPolicy) {
    /** Bound on L and on R, so that D + 1 always fits in an int. */
    public static final int MAX_LIST_SIZE = 100_000;
    /**
     * Exact RRF comparison multiplies values up to about 2 * (rrfK + L)^3 in a long.
     * Below this bound that product stays under Long.MAX_VALUE (overflow starts near 1.66 million).
     */
    public static final int MAX_RRF_K_PLUS_L = 1_000_000;

    public CacheConfig {
        if (topK < 1 || depthL < topK || spareR < 0 || rrfK < 0) {
            throw new IllegalArgumentException("need 1 <= K <= L, R >= 0, rrfK >= 0");
        }
        if (depthL > MAX_LIST_SIZE || spareR > MAX_LIST_SIZE) {
            throw new IllegalArgumentException("L and R must be at most " + MAX_LIST_SIZE);
        }
        if ((long) rrfK + depthL >= MAX_RRF_K_PLUS_L) {
            throw new IllegalArgumentException("rrfK + L must be below " + MAX_RRF_K_PLUS_L);
        }
    }

    /** Maximum stored entries per list (D = L + R). */
    public int capacityD() {
        return depthL + spareR;
    }
}
