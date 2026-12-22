package hybridcache.core;

/**
 * @param topK    results shown to the user (K)
 * @param depthL  entries of each list used in fusion (L), at least K
 * @param spareR  spare entries kept below L (R)
 * @param rrfK    the RRF constant, 60 in the brief
 */
public record CacheConfig(int topK, int depthL, int spareR, int rrfK, RefillPolicy refillPolicy) {
    /** Bound on L and on R. Keeps D + 1 far from int overflow. */
    public static final int MAX_LIST_SIZE = 10_000;
    /**
     * Bound on the RRF constant. Exact RRF comparison multiplies values up to about 2 * (rrfK + L)^3
     * in a long; with both bounds that is below 3e12, far under Long.MAX_VALUE.
     */
    public static final int MAX_RRF_K = 1_000;

    public CacheConfig {
        if (topK < 1 || depthL < topK) {
            throw new IllegalArgumentException("need 1 <= K <= L, got K=" + topK + " L=" + depthL);
        }
        if (depthL > MAX_LIST_SIZE || spareR < 0 || spareR > MAX_LIST_SIZE) {
            throw new IllegalArgumentException("need L <= " + MAX_LIST_SIZE + " and 0 <= R <= " + MAX_LIST_SIZE
                    + ", got L=" + depthL + " R=" + spareR);
        }
        if (rrfK < 0 || rrfK > MAX_RRF_K) {
            throw new IllegalArgumentException("need 0 <= rrfK <= " + MAX_RRF_K + ", got " + rrfK);
        }
        if (refillPolicy == null) {
            throw new IllegalArgumentException("refillPolicy is required");
        }
    }

    /** Maximum stored entries per list (D = L + R). */
    public int capacityD() {
        return depthL + spareR;
    }
}
