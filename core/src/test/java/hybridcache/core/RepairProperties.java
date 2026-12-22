package hybridcache.core;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.From;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;

import java.util.List;

/**
 * Same check as RandomOpsTest, but jqwik generates the operations, so a failure shrinks to a short list.
 */
class RepairProperties {

    @Property(tries = 300)
    void repairedResultsEqualFreshSearch(
            @ForAll @IntRange(min = 1, max = 5) int depthL,
            @ForAll @IntRange(min = 0, max = 3) int spareR,
            @ForAll @IntRange(min = 1, max = 5) int topK,
            @ForAll RefillPolicy policy,
            @ForAll long querySeed,
            @ForAll @Size(max = 150) List<OpsRunner.@From("ops") Op> ops) {
        CacheConfig config = new CacheConfig(Math.min(topK, depthL), depthL, spareR, 60, policy);
        new OpsRunner(config, querySeed).run(ops);
    }

    @Provide
    Arbitrary<OpsRunner.Op> ops() {
        Arbitrary<Integer> small = Arbitraries.integers().between(0, 63);
        return Combinators.combine(Arbitraries.integers().between(0, 5), small, small, small, small)
                .as(OpsRunner.Op::new);
    }
}
