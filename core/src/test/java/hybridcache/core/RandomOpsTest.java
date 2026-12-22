package hybridcache.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Seeded random operations, checked against brute force after every operation.
 * 300 seeds x 250 operations per refill policy = 150,000 operations in total.
 * A failure message starts with "seed=". Keep that case as a permanent test (RegressionCasesTest).
 */
class RandomOpsTest {
    static final int SEEDS = 300;
    static final int OPS_PER_SEED = 250;

    @ParameterizedTest
    @EnumSource(RefillPolicy.class)
    void randomOperationsMatchBruteForce(RefillPolicy policy) {
        long ops = 0;
        long reads = 0;
        long searches = 0;
        long refills = 0;
        for (long seed = 1; seed <= SEEDS; seed++) {
            OpsRunner.Outcome o = OpsRunner.runSeed(seed, policy, OPS_PER_SEED);
            ops += o.ops();
            reads += o.readsCompared();
            searches += o.listSearches();
            refills += o.refills();
        }
        System.out.printf("RandomOpsTest policy=%s seeds=1..%d ops=%d readsCompared=%d listSearches=%d refills=%d mismatches=0%n",
                policy, SEEDS, ops, reads, searches, refills);
        assertTrue(refills > 0, "the workload must exercise refills");
    }
}
