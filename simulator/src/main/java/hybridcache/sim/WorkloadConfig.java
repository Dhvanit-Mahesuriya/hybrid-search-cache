package hybridcache.sim;

/**
 * One simulated workload (D9). All values are simulated, not measured from a real shop.
 *
 * @param products       starting catalogue size
 * @param queries        distinct queries
 * @param zipfAlpha      query popularity skew
 * @param changesPer1000 expected product changes per 1,000 requests
 */
public record WorkloadConfig(int products, int queries, double zipfAlpha, int changesPer1000, ChangeMix mix, long seed) {
    public WorkloadConfig {
        if (products < 1 || queries < 1 || zipfAlpha <= 0 || changesPer1000 < 0 || changesPer1000 > 1000) {
            throw new IllegalArgumentException("bad workload: " + products + " products, " + queries
                    + " queries, alpha " + zipfAlpha + ", rate " + changesPer1000);
        }
    }
}
