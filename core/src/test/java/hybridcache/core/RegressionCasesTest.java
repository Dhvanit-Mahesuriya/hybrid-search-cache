package hybridcache.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Cases that once broke the code. Each stays here permanently.
 * Random-test failures go here with their seed. None has occurred so far.
 */
class RegressionCasesTest {

    /** Adversarial review, M1: Filter(-2, ...) meant "category -2" to the core but "any" to the checker. */
    @Test
    void categoryBelowMinusOneIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Filter(-2, 0, 10));
        assertDoesNotThrow(() -> new Filter(Filter.ANY_CATEGORY, 0, 10));
    }

    /** Adversarial review, M1: rrfK = 2,000,000 overflowed the exact RRF comparison in get(). */
    @Test
    void rrfConstantPlusDepthIsBounded() {
        assertThrows(IllegalArgumentException.class,
                () -> new CacheConfig(2, 2, 0, CacheConfig.MAX_RRF_K_PLUS_L, RefillPolicy.LAZY));
        assertDoesNotThrow(() -> new CacheConfig(2, 2, 0, CacheConfig.MAX_RRF_K_PLUS_L - 3, RefillPolicy.LAZY));
    }

    /** Adversarial review, M1: L + R near Integer.MAX_VALUE overflowed capacityD() + 1 on the first miss. */
    @Test
    void depthAndSpareAreBounded() {
        assertThrows(IllegalArgumentException.class,
                () -> new CacheConfig(1, 1, Integer.MAX_VALUE - 1, 60, RefillPolicy.LAZY));
        assertThrows(IllegalArgumentException.class,
                () -> new CacheConfig(1, CacheConfig.MAX_LIST_SIZE + 1, 0, 60, RefillPolicy.LAZY));
    }
}
